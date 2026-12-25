package com.storyanalyser.ai

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.storyanalyser.StoryApp
import com.storyanalyser.data.ai.AiChunk
import com.storyanalyser.data.ai.AiClient
import com.storyanalyser.data.ai.ChatMessage
import com.storyanalyser.data.ai.ContextPin
import com.storyanalyser.data.ai.RelationSuggestion
import com.storyanalyser.data.ai.RelationshipSuggester
import com.storyanalyser.data.ai.StoryContext
import com.storyanalyser.data.db.GameEntity
import com.storyanalyser.data.db.RelationshipEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One message in the AI chat. Fields change while an answer streams in. */
class AiMessage(val user: Boolean, text: String = "", val pins: List<String> = emptyList(), val id: Long = System.nanoTime()) {
    var text by mutableStateOf(text)
    var thinking by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
    var streaming by mutableStateOf(false)
    var bridgeId by mutableStateOf("")
    var archiveId by mutableStateOf("")
    var archiveState by mutableStateOf("")
    fun mergeSaved(saved: com.storyanalyser.data.ai.DeepSeek.Record) {
        require(!streaming && saved.id == archiveId && saved.text.startsWith(text)) {
            "The saved text differs. Your current answer was kept."
        }
        text = saved.text
        archiveState = saved.state
        error = null
    }
    var status by mutableStateOf<String?>(null)
    /** When the request went out, for the "waiting 12 s" counter. */
    var startedAt by mutableLongStateOf(0L)
    /** Relationship proposals for the tree, when the message is the answer to "suggest relationships". */
    var suggestions by mutableStateOf<List<RelationSuggestion>?>(null)
    /** "suggest" (additions) or "build" (a whole tree) for suggestion answers. */
    var kind by mutableStateOf<String?>(null)
    val decided = mutableStateListOf<String>()
    /** Lines the answer may cite: timeline seq -> scene title. */
    var sources by mutableStateOf<Map<Long, String>>(emptyMap())
    /** The cited lines' text ("Speaker: line"), to check a citation says what the sentence claims. */
    var lines by mutableStateOf<Map<Long, String>>(emptyMap())
}

/**
 * The open conversation of a game. The same object stays on screen for the whole session; starting
 * a new chat or opening an old one replaces its contents (so the screen never holds a stale copy).
 */
class AiChat(val gameId: Long) {
    var id by mutableStateOf(newId())
    var title by mutableStateOf("")
    var createdAt by mutableLongStateOf(System.currentTimeMillis())
    val messages = mutableStateListOf<AiMessage>()
    val pins = mutableStateListOf<ContextPin>()
    var job: Job? = null
    val busy: Boolean get() = job?.isActive == true

    companion object { fun newId() = "c" + System.currentTimeMillis().toString(36) }
}

/** A saved conversation in the history list. */
data class ChatSummary(val id: String, val title: String, val updatedAt: Long, val messages: Int)

/** Something the AI is doing right now, for the background notification. */
class AiTask(val gameId: Long, val title: String, val answer: AiMessage) {
    val startedAt: Long = System.currentTimeMillis()
    fun progress(): String = answer.status?.let { "$it…" }
        ?: if (answer.text.isNotEmpty()) "Writing the answer · ${answer.text.length} characters" else if (answer.thinking.isNotEmpty()) "Thinking…" else "Waiting for the model…"
}

class AiHub(private val app: StoryApp) {
    /** Running answers by chat (game); the foreground service stays up while this isn't empty. */
    val running = java.util.concurrent.ConcurrentHashMap<Long, AiTask>()

    fun stopAll() { chats.values.forEach { it.job?.cancel() }; background.values.forEach { it.cancel() } }

    /** Long jobs that aren't chats (the picture check), kept alive by the same service. */
    private val background = java.util.concurrent.ConcurrentHashMap<Long, Job>()

    /**
     * Runs [work] in the background with the service's notification showing [title] and the status
     * it reports; one job per [key]. Returns null when one is already running for it.
     */
    fun backgroundJob(key: Long, gameId: Long, title: String, work: suspend (status: (String) -> Unit) -> Unit): Job? {
        if (background[key]?.isActive == true) return null
        val msg = AiMessage(false).apply { streaming = true; status = "Starting" }
        val task = AiTask(gameId, title, msg)
        running[key] = task
        AiService.start(app)
        val job = app.appScope.launch { work { msg.status = it } }
        background[key] = job
        job.invokeOnCompletion { running.remove(key, task); background.remove(key, job) }
        return job
    }

    fun stopBackground(key: Long) { background[key]?.cancel() }

    fun backgroundRunning(key: Long): Boolean = background[key]?.isActive == true

    /**
     * Runs [work] for [answer] so it keeps going when the app is left: a foreground service holds
     * the process, the chat is saved as the answer grows, and a notification says when it's done.
     */
    private fun runInBackground(chat: AiChat, game: GameEntity, title: String, answer: AiMessage, work: suspend () -> Unit): Job {
        val task = AiTask(chat.gameId, title, answer)
        running[chat.gameId] = task
        AiService.start(app)
        val job = app.appScope.launch {
            val saver = launch { while (true) { kotlinx.coroutines.delay(5000); if (answer.streaming) save(chat) } }
            try { work() } finally { saver.cancel() }
        }
        job.invokeOnCompletion { e ->
            running.remove(chat.gameId, task)
            if (!app.inForeground && e !is CancellationException) {
                val partial = answer.archiveState.isNotEmpty() && answer.archiveState != "complete"
                val body = if (partial) com.storyanalyser.data.ai.DeepSeek.description(answer.archiveState, answer.text.isNotEmpty())
                    else answer.error?.let { "Couldn't finish: $it" }
                    ?: answer.text.replace(Regex("""\[\s*#[^\]]*\]|[*_#`>]"""), "").replace(Regex("""\s+"""), " ").trim().take(300)
                AiService.finished(app, chat.gameId, if (partial) "DeepSeek reply interrupted · ${game.displayName}" else if (answer.error != null) "AI reply failed · ${game.displayName}" else "AI reply ready · ${game.displayName}", body.ifBlank { "Tap to open the chat" })
            }
        }
        return job
    }

    val context by lazy { StoryContext(app.repository, app.db.storyDao()) }
    private val suggester by lazy { RelationshipSuggester(app.repository, app.db.storyDao()) }
    private val chats = HashMap<Long, AiChat>()
    private val store by lazy { ChatStore(File(app.filesDir, "ai_chats")) }
    /** Bumped when the saved list changes, so the history sheet reloads. */
    var historyVersion by mutableLongStateOf(0L)
        private set

    fun chat(gameId: Long): AiChat = chats.getOrPut(gameId) { AiChat(gameId) }

    fun stop(gameId: Long) { chats[gameId]?.job?.cancel() }

    /** Saves the current conversation and starts an empty one. */
    fun newChat(gameId: Long) {
        val c = chat(gameId)
        c.job?.cancel()
        save(c)
        c.id = AiChat.newId(); c.title = ""; c.createdAt = System.currentTimeMillis()
        c.messages.clear(); c.pins.clear()
    }

    suspend fun history(gameId: Long): List<ChatSummary> = withContext(Dispatchers.IO) { store.list(gameId) }

    /** Opens a saved conversation in place of the current one. */
    suspend fun open(gameId: Long, id: String) {
        val c = chat(gameId)
        if (c.id == id) return
        c.job?.cancel()
        save(c)
        val loaded = withContext(Dispatchers.IO) { store.load(gameId, id) } ?: return
        c.id = id; c.title = loaded.title; c.createdAt = loaded.createdAt
        c.messages.clear(); c.messages.addAll(loaded.messages)
        c.pins.clear()
    }

    suspend fun delete(gameId: Long, id: String) {
        withContext(Dispatchers.IO) { store.delete(gameId, id) }
        val c = chat(gameId)
        if (c.id == id) { c.job?.cancel(); c.id = AiChat.newId(); c.title = ""; c.messages.clear(); c.pins.clear() }
        historyVersion++
    }

    fun save(c: AiChat) {
        if (c.messages.none { it.user }) return
        if (c.title.isBlank()) c.title = c.messages.first { it.user }.text.lines().first().take(80)
        val snapshot = ChatStore.Saved(c.id, c.title, c.createdAt, System.currentTimeMillis(), c.messages.toList())
        app.appScope.launch(Dispatchers.IO) { runCatching { store.save(c.gameId, snapshot) }; historyVersion++ }
    }

    /**
     * Sends [question] with the game's context and streams the answer into the chat. Returns false
     * (and leaves the input alone) only when no model is set up.
     */
    fun ask(game: GameEntity, question: String, retryOf: AiMessage? = null): Boolean {
        val chat = chat(game.id)
        val cfg = app.prefs.ai.value
        val ep = cfg.active ?: return false
        if (question.isBlank()) return false
        chat.job?.cancel() // a new question replaces one still running
        if (retryOf != null && retryOf.archiveId.isEmpty()) chat.messages.remove(retryOf)
        val history = chat.messages.filter { (it.archiveState.isEmpty() || it.archiveState == "complete") && it.error == null && it.suggestions == null && it.text.isNotBlank() && !it.streaming }.takeLast(8)
        if (retryOf == null) chat.messages += AiMessage(true, question.trim(), chat.pins.map { it.title })
        val answer = AiMessage(false).apply { streaming = true; status = "Reading the game"; startedAt = System.currentTimeMillis() }
        chat.messages += answer
        chat.job = runInBackground(chat, game, question.trim().lines().first().take(60), answer) {
            try {
                val built = context.build(game, question, chat.pins.toList(), cfg.contextChars)
                answer.sources = built.sources
                answer.lines = built.lines
                val system = context.systemPrompt(game, cfg.systemPrompt) + "\n\n# GAME MATERIAL\n" + built.text
                val msgs = listOf(ChatMessage("system", system)) +
                    history.dropLastWhile { it.user && it.text == question.trim() }.map { ChatMessage(if (it.user) "user" else "assistant", it.text) } +
                    ChatMessage("user", question.trim() + StoryContext.reminder(built.sources.keys.minOrNull()))
                answer.status = "Waiting for ${ep.model}"
                AiClient.chat(ep, msgs, cfg.temperature, maxTokens = cfg.maxTokens, onRetry = { answer.status = it }).collect { c ->
                    answer.status = null
                    when (c) {
                        is AiChunk.Text -> answer.text += c.text
                        is AiChunk.Thinking -> answer.thinking += c.text
                        is AiChunk.Archive -> {
                            answer.bridgeId = ep.id
                            answer.archiveId = c.id
                            answer.archiveState = c.state
                            if (c.state == "recording") save(chat)
                        }
                    }
                }
            } catch (e: CancellationException) {
                if (answer.text.isBlank() && answer.archiveId.isEmpty()) answer.error = "Stopped"
            } catch (e: Throwable) {
                answer.error = e.message ?: e.javaClass.simpleName
                com.storyanalyser.core.io.Problems.report("AI", "Chat", com.storyanalyser.core.io.Problems.Kind.UNREAD, "No answer", e, game = game.id)
            } finally {
                if (answer.archiveState == "recording") answer.archiveState = "interrupted"
                answer.streaming = false
                answer.status = null
                save(chat)
            }
        }
        return true
    }

    /**
     * Relationship proposals: [build] = a whole tree for the cast (in batches), otherwise additions
     * to the current tree. The answer is a list to accept or skip.
     */
    fun suggestRelationships(game: GameEntity, build: Boolean = false) {
        val chat = chat(game.id)
        val cfg = app.prefs.ai.value
        val ep = cfg.active ?: return
        chat.job?.cancel()
        chat.messages += AiMessage(true, if (build) "Build the character tree" else "Suggest relationships for the character tree")
        val answer = AiMessage(false).apply { streaming = true; status = "Reading the cast"; startedAt = System.currentTimeMillis(); kind = if (build) "build" else "suggest" }
        chat.messages += answer
        chat.job = runInBackground(chat, game, if (build) "Building the character tree" else "Suggesting relationships", answer) {
            try {
                val list = if (build) suggester.buildTree(game, ep, cfg.contextChars) { answer.status = it }
                else suggester.suggest(game, ep, cfg.contextChars) { answer.status = it }
                answer.suggestions = list
                answer.text = when {
                    list.isEmpty() -> "I couldn't find relationships the lines clearly support beyond what the tree already has."
                    build -> "Here is a tree of ${list.size} relationships for the cast. Apply it to replace the app's guesses (your own edits are kept), or add them one by one."
                    else -> "Here are ${list.size} relationships the dialogue supports. Accept the ones that look right — they're added to the tree as your own edits."
                }
            } catch (e: CancellationException) {
                answer.error = "Stopped"
            } catch (e: Throwable) {
                answer.error = e.message ?: e.javaClass.simpleName
                com.storyanalyser.core.io.Problems.report("AI", "Chat", com.storyanalyser.core.io.Problems.Kind.UNREAD, "No answer", e, game = game.id)
            } finally {
                answer.streaming = false
                answer.status = null
                save(chat)
            }
        }
    }

    suspend fun accept(gameId: Long, s: RelationSuggestion) {
        app.repository.saveRelationship(
            RelationshipEntity(
                id = s.replaces?.id ?: 0, gameId = gameId, fromKey = s.fromKey, toKey = s.toKey, label = s.label, type = s.type,
                isAuto = false, confidence = 0.8f, evidence = "AI: " + s.evidence,
            ),
        )
    }

    /** Applies a whole AI tree: the app's guessed relationships go, the user's own edits stay. */
    suspend fun applyTree(gameId: Long, list: List<RelationSuggestion>) {
        val existing = app.repository.allRelationships(gameId)
        val mine = existing.filter { !it.isAuto && it.evidence?.startsWith("AI:") != true }
        existing.filter { it !in mine }.forEach { app.repository.deleteRelationship(it.id) }
        for (s in list) {
            if (mine.any { (it.fromKey == s.fromKey && it.toKey == s.toKey) || (it.fromKey == s.toKey && it.toKey == s.fromKey) }) continue
            accept(gameId, s.copy(replaces = null))
        }
    }

    fun decided(gameId: Long) { save(chat(gameId)) }
}

/** Conversations as JSON files: `ai_chats/<game>/<chat>.json`. */
class ChatStore(private val root: File) {
    class Saved(val id: String, val title: String, val createdAt: Long, val updatedAt: Long, val messages: List<AiMessage>)

    private fun dir(gameId: Long) = File(root, gameId.toString()).apply { mkdirs() }

    fun list(gameId: Long): List<ChatSummary> = dir(gameId).listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull { f ->
        runCatching {
            val o = JSONObject(f.readText())
            ChatSummary(o.getString("id"), o.optString("title"), o.optLong("updated"), o.optJSONArray("messages")?.length() ?: 0)
        }.getOrNull()
    }.sortedByDescending { it.updatedAt }

    @Synchronized fun save(gameId: Long, s: Saved) {
        val o = JSONObject().put("id", s.id).put("title", s.title).put("created", s.createdAt).put("updated", s.updatedAt)
        o.put("messages", JSONArray().apply {
            s.messages.filter { !it.streaming || it.text.isNotEmpty() || it.archiveId.isNotEmpty() }.forEach { m ->
                put(JSONObject().put("user", m.user).put("text", m.text)
                    .put("bridge", m.bridgeId).put("archive", m.archiveId).put("archiveState", m.archiveState)
                    .put("sources", JSONObject().apply { m.sources.forEach { (k, v) -> put(k.toString(), v) } })
                    .put("lines", JSONObject().apply { m.lines.filterKeys { "#$it" in m.text }.forEach { (k, v) -> put(k.toString(), v) } }).put("thinking", m.thinking).put("error", m.error).put("kind", m.kind)
                    .put("pins", JSONArray(m.pins)).put("decided", JSONArray(m.decided.toList()))
                    .put("suggestions", m.suggestions?.let { list -> JSONArray().apply { list.forEach { put(sugJson(it)) } } }))
            }
        })
        val f = File(dir(gameId), "${s.id}.json")
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(o.toString()); tmp.renameTo(f)
    }

    fun load(gameId: Long, id: String): Saved? = runCatching {
        val o = JSONObject(File(dir(gameId), "$id.json").readText())
        val a = o.getJSONArray("messages")
        val msgs = (0 until a.length()).map { i ->
            val m = a.getJSONObject(i)
            val pins = m.optJSONArray("pins")?.let { p -> (0 until p.length()).map { p.getString(it) } }.orEmpty()
            AiMessage(m.getBoolean("user"), m.optString("text"), pins, System.nanoTime() + i).apply {
                thinking = m.optString("thinking")
                bridgeId = m.optString("bridge")
                archiveId = m.optString("archive")
                archiveState = m.optString("archiveState").let { if (it == "recording") "interrupted" else it }
                error = m.optString("error").takeIf { it.isNotEmpty() && it != "null" }
                kind = m.optString("kind").takeIf { it.isNotEmpty() && it != "null" }
                lines = m.optJSONObject("lines")?.let { o -> o.keys().asSequence().mapNotNull { k -> k.toLongOrNull()?.let { it to o.getString(k) } }.toMap() }.orEmpty()
                sources = m.optJSONObject("sources")?.let { o -> o.keys().asSequence().mapNotNull { k -> k.toLongOrNull()?.let { it to o.getString(k) } }.toMap() }.orEmpty()
                m.optJSONArray("decided")?.let { d -> (0 until d.length()).forEach { decided += d.getString(it) } }
                suggestions = m.optJSONArray("suggestions")?.let { s -> (0 until s.length()).map { sugOf(s.getJSONObject(it)) } }
            }
        }
        Saved(o.getString("id"), o.optString("title"), o.optLong("created"), o.optLong("updated"), msgs)
    }.getOrNull()

    fun delete(gameId: Long, id: String) { File(dir(gameId), "$id.json").delete() }

    private fun sugJson(s: RelationSuggestion) = JSONObject().put("from", s.fromKey).put("to", s.toKey).put("fromName", s.fromName).put("toName", s.toName)
        .put("label", s.label).put("type", s.type).put("evidence", s.evidence)
        .put("replaces", s.replaces?.let { r -> JSONObject().put("id", r.id).put("game", r.gameId).put("from", r.fromKey).put("to", r.toKey).put("label", r.label).put("type", r.type).put("auto", r.isAuto) })

    private fun sugOf(o: JSONObject) = RelationSuggestion(
        o.getString("from"), o.getString("to"), o.optString("fromName"), o.optString("toName"), o.optString("label"), o.optString("type"), o.optString("evidence"),
        o.optJSONObject("replaces")?.let { r -> RelationshipEntity(r.getLong("id"), r.getLong("game"), r.getString("from"), r.getString("to"), r.getString("label"), r.optString("type", "neutral"), r.optBoolean("auto")) },
    )
}
