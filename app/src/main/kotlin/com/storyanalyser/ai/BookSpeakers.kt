package com.storyanalyser.ai

import com.storyanalyser.StoryApp
import com.storyanalyser.data.ai.SpeakerCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Books: asks the connected AI model who says the lines the book reader only guessed, a stretch of
 * a chapter at a time, then reads the book again with its answers (kept across re-analysis).
 */
class BookSpeakers(private val app: StoryApp) {
    companion object {
        fun jobKey(gameId: Long) = -2_000_000L - gameId
        private const val PER_REQUEST = 24
    }

    suspend fun run(gameId: Long, status: (String) -> Unit) = withContext(Dispatchers.IO) {
        val ep = app.prefs.ai.value.active ?: error("No AI model is connected")
        val dao = app.db.scanDao()
        val game = dao.game(gameId) ?: return@withContext
        val chars = dao.charactersOf(gameId).filter { !it.hidden }
        val nameOf = chars.associate { it.charKey to it.displayName }
        val cast = chars.sortedByDescending { it.lineCount }.take(60).map { it.displayName }
        val byName = HashMap<String, String>()
        for (c in chars) { byName[c.displayName.lowercase()] = c.charKey; byName.putIfAbsent(c.name.lowercase(), c.charKey) }
        fun resolve(answer: String): String? {
            val a = answer.trim().trim('"', '.', ' ').lowercase()
            if (a.isEmpty() || a == "unknown") return null
            byName[a]?.let { return it }
            // "Mr. Darcy" for "Darcy", "Elizabeth Bennet" for "Elizabeth"
            val hits = byName.entries.filter { (n, _) -> n.split(' ').any { it == a } || a.split(' ').any { it == n } }.map { it.value }.distinct()
            return hits.singleOrNull()
        }
        val done = app.irStore.readSpeakerFixes(gameId)
        val files = dao.fingerprints(gameId).sortedBy { it.path }
        // what is left to check
        val work = files.mapNotNull { f ->
            val script = runCatching { app.irStore.read(f.irFile) }.getOrNull() ?: return@mapNotNull null
            val says = script.sayNodes()
            val guessed = says.indices.filter { "guess" in says[it].attributes && done[f.path]?.containsKey(it) != true }
            if (guessed.isEmpty()) null else Triple(f, says, guessed)
        }
        val total = work.sumOf { it.third.size }
        if (total == 0) { status("Nothing left to check"); return@withContext }
        val checked = java.util.concurrent.atomic.AtomicInteger()
        val changed = java.util.concurrent.atomic.AtomicInteger()
        val failed = java.util.concurrent.atomic.AtomicInteger()
        // a few requests at a time: hosted models answer each in seconds
        val gate = kotlinx.coroutines.sync.Semaphore(if (ep.deepSeekWeb) 1 else 4)
        for ((f, says, guessed) in work) {
            val fixes = java.util.Collections.synchronizedList(ArrayList<Triple<String, Int, String>>())
            kotlinx.coroutines.coroutineScope {
                for (group in guessed.chunked(PER_REQUEST)) launch {
                    gate.acquire()
                    try {
                        coroutineContext.ensureActive()
                        val from = maxOf(0, group.first() - 12)
                        val to = minOf(says.size - 1, group.last() + 4)
                        val ask = group.withIndex().associate { (i, o) -> o to i + 1 }
                        val lines = (from..to).map { i ->
                            val n = says[i]
                            SpeakerCheck.Line(n.text, if (n.isNarration || i in ask) null else nameOf[n.speakerId] ?: n.speakerId, ask[i])
                        }
                        val answer = SpeakerCheck.check(ep, cast, lines)
                        if (answer == null) failed.addAndGet(group.size)
                        else for ((q, name) in answer) {
                            val ordinal = group.getOrNull(q - 1) ?: continue
                            val id = resolve(name) ?: continue
                            fixes += Triple(f.path, ordinal, id)
                            if (id != says[ordinal].speakerId) changed.incrementAndGet()
                        }
                        status("Checking unsure speakers · ${checked.addAndGet(group.size)} of $total")
                    } finally { gate.release() }
                }
            }
            // even confirmed guesses are stored: they are no longer marked as guesses
            app.irStore.appendSpeakerFixes(gameId, fixes.toList())
        }
        status("Reading the book again with the answers")
        app.scanner.scan(StoryApp.sourceOf(game)) { }
        status("Checked ${checked.get()} lines: ${changed.get()} speakers changed" + if (failed.get() > 0) ", ${failed.get()} not answered" else "")
    }
}
