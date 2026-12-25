package com.storyanalyser.data.reading

import com.storyanalyser.data.AdultScene
import com.storyanalyser.data.ai.ChatMessage
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.data.scan.IrStore
import com.storyanalyser.domain.TimelineKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.TreeSet

/**
 * Finds the adult scenes of a game or book by having the AI read the story: every part side by side,
 * then each scene a second time next to its own lines.
 */
class AdultReader(private val db: StoryDatabase, private val ir: IrStore, private val pool: ModelPool, contextChars: Int = 0) {
    private val dao = db.scanDao()
    private val reader = StoryReader(db, ir, pool, contextChars)

    suspend fun run(gameId: Long, status: (String) -> Unit, changed: suspend (AdultNotes) -> Unit): AdultNotes = withContext(Dispatchers.IO) {
        val game = dao.game(gameId) ?: error("The game is gone")
        if (pool.readers.isEmpty()) error("No AI model is connected")
        val (cast, castList) = reader.cast(gameId)
        status("Preparing the story")
        val lines = reader.transcript(gameId, cast)
        if (lines.none { !it.scene }) error("There is no text to read")
        val hash = reader.textHash(lines); val own = reader.own(gameId)
        val ranges = reader.split(lines)
        val n = AdultNotes.fromJson(ir.readAdultNotes(gameId))?.takeIf { it.hash == hash && it.own == own && it.parts.size == ranges.size }
            ?: AdultNotes(hash, own).apply { ranges.indices.forEach { parts += AdultNotes.Part(it) } }
        var clock = System.currentTimeMillis()
        val lock = Mutex()
        suspend fun save() {
            val now = System.currentTimeMillis(); n.elapsedMs += now - clock; clock = now
            ir.writeAdultNotes(gameId, n.toJson()); changed(n)
        }
        try {
            read(game.displayName, n, cast, castList, lines, ranges, status, lock, ::save)
            candidates(gameId, n)
            n.stage = AdultNotes.Stage.CHECKING
            check(gameId, game.displayName, n, cast, lines, status, lock, ::save)
            n.stage = AdultNotes.Stage.DONE
        } finally { withContext(NonCancellable) { lock.withLock { save() } } }
        n
    }

    private suspend fun read(
        story: String, n: AdultNotes, cast: Cast, castList: String, lines: List<StoryReader.Line>, ranges: List<IntRange>, status: (String) -> Unit, lock: Mutex, save: suspend () -> Unit,
    ) {
        n.parts.filter { it.status == "unread" }.forEach { it.status = "" }
        val todo = n.parts.filter { it.status != "read" }
        if (todo.isEmpty()) return
        n.stage = AdultNotes.Stage.READING
        fun say() = status("Looking for scenes · ${n.partsDone} of ${n.parts.size} parts")
        say()
        var busy: ModelPool.NoAnswer? = null
        reader.inParallel(todo) { p ->
            if (busy != null) return@inParallel
            val r = ranges[p.index]
            val valid = TreeSet<Long>().apply { for (i in r) if (lines[i].text.first().isDigit()) add(lines[i].seq) }
            val before = StringBuilder()
            var i = r.first - 1
            while (i >= 0 && before.length < LEAD_IN) { before.insert(0, lines[i].text + "\n"); i-- }
            val q = AdultPrompts.find(story, castList, before.toString(), r.joinToString("\n") { lines[it].text }, p.index, n.parts.size)
            try {
                val a = pool.ask(messages(q), StoryReader.ANSWER_TOKENS, {}, spill = true) { t -> ReaderPrompts.json(t)?.optJSONArray("scenes") != null }
                lock.withLock { AdultPrompts.takeFound(n, p, ReaderPrompts.json(a.text)!!, cast, valid); p.status = "read"; p.model = a.model; p.error = ""; save() }
            } catch (e: ModelPool.NoAnswer) {
                if (e.refused) lock.withLock { p.status = "unread"; p.error = e.message.orEmpty(); save() } else busy = e
            }
            say()
        }
        busy?.let { throw it }
        join(n, lines)
    }

    /** One occasion cut in two by the end of a part is one scene; the same lines given twice too. */
    internal fun join(n: AdultNotes, lines: List<StoryReader.Line>) {
        val at = reader.places(lines)
        val out = ArrayList<AdultNotes.Found>()
        for (f in n.found.filter { !it.quick }.sortedBy { it.start }) {
            val l = out.lastOrNull()
            val gap = if (l == null) Int.MAX_VALUE else (at[f.start] ?: 0) - (at[l.end] ?: 0)
            val same = l != null && (l.people.any { it in f.people } || l.people.isEmpty() || f.people.isEmpty())
            if (l != null && (f.start <= l.end || (l.part != f.part && gap <= 3 && same)))
                out[out.size - 1] = AdultNotes.Found(f.part, l.start, maxOf(l.end, f.end), l.title, l.what, l.kinds + f.kinds, (l.people + f.people).distinct(), l.implied && f.implied)
            else out += f
        }
        val quick = n.found.filter { it.quick }
        n.found.clear(); n.found += out; n.found += quick
    }

    /** What the phone found by itself (pictures, the game's own scene gallery, words) and no reader mentioned: the second reading decides on it too. */
    private fun candidates(gameId: Long, n: AdultNotes) {
        n.found.removeAll { it.quick && it.id !in n.settled }
        for (s in ir.readAdultScenes(gameId)) {
            if (n.found.any { s.start <= it.end && s.end >= it.start }) continue
            n.found += AdultNotes.Found(-1, s.start, s.end, "", "", s.categories, s.people, false, quick = true)
        }
    }

    private suspend fun check(
        gameId: Long, story: String, n: AdultNotes, cast: Cast, lines: List<StoryReader.Line>, status: (String) -> Unit, lock: Mutex, save: suspend () -> Unit,
    ) {
        val at = reader.places(lines)
        val notes = StoryNotes.fromJson(ir.readStoryNotes(gameId))
        val facts: (String) -> List<String> = { k -> listOfNotNull(notes?.who?.get(k)) + notes?.people?.get(k).orEmpty().take(6).map { it.text } }
        fun open() = n.found.filter { it.id !in n.settled }
        val total = n.found.size
        fun say() = status("Checking scenes · ${n.settled.size.coerceAtMost(total)} of $total")
        for (round in 0 until 3) {
            val todo = open()
            if (todo.isEmpty()) break
            val batches = ArrayList<ArrayList<AdultPrompts.Item>>()
            var size = 0
            for (f in todo) {
                val e = excerpt(gameId, f, lines, at)
                if (batches.isEmpty() || size + e.length > reader.partChars * 3 / 4 || batches.last().size >= BATCH) { batches += ArrayList<AdultPrompts.Item>(); size = 0 }
                batches.last() += AdultPrompts.Item("S${batches.last().size + 1}", f, e); size += e.length
            }
            say()
            reader.inParallel(batches) { batch ->
                val q = AdultPrompts.check(story, batch, cast, facts)
                val a = try {
                    pool.ask(messages(q), StoryReader.ANSWER_TOKENS, {}, prefer = round % pool.readers.size, spill = true) { t -> ReaderPrompts.json(t)?.optJSONArray("checks")?.let { it.length() > 0 } == true }
                } catch (e: ModelPool.NoAnswer) { if (!e.refused) throw e else null }
                lock.withLock {
                    val v = a?.let { AdultPrompts.takeChecks(ReaderPrompts.json(it.text)!!, cast) }.orEmpty()
                    for (x in batch) settle(n, x.found, v[x.id] ?: continue, lines, at)
                    save()
                }
                say()
            }
        }
        lock.withLock {
            // nobody would judge it: not listed
            n.unjudged = open().size
            n.scenes.sortBy { it.start }
            save()
        }
    }

    private fun settle(n: AdultNotes, f: AdultNotes.Found, v: AdultPrompts.Verdict, lines: List<StoryReader.Line>, at: Map<Long, Int>) {
        if (!n.settled.add(f.id) || v.sexual == "no") return
        val people = v.people.ifEmpty { f.people }
        val a = at[f.start] ?: return; val b = at[f.end] ?: return
        n.scenes.removeAll { it.start <= f.end && it.end >= f.start }
        n.scenes += AdultScene(
            f.start, f.end, 0f, v.sexual == "yes", setOf("ai"), v.kinds.ifEmpty { f.kinds }, people, (a..b).count { !lines[it].scene && lines[it].text.first().isDigit() },
            v.title.ifEmpty { f.title }, v.what.ifEmpty { f.what },
        )
    }

    /** The scene's lines with a few before and after; of a long one its beginning, middle and end. */
    private fun excerpt(gameId: Long, f: AdultNotes.Found, lines: List<StoryReader.Line>, at: Map<Long, Int>): String {
        val a = at[f.start] ?: return ""; val b = at[f.end] ?: return ""
        val pictures = dao.timelineChunk(gameId, f.start, listOf(TimelineKind.SCENE.ordinal, TimelineKind.SHOW.ordinal), 40).filter { it.seq <= f.end }
            .mapNotNull { r -> r.attrs?.takeIf { it.startsWith("img=") && ";sprite" !in it }?.removePrefix("img=")?.substringBefore(';')?.substringAfterLast('/') }.distinct().take(8)
        val all = (a..b).map { lines[it].text.take(MAX_LINE) }
        val max = minOf(MAX_EXCERPT, reader.partChars / 2)
        val sb = StringBuilder()
        for (i in maxOf(0, a - 6) until a) sb.append("(before) ").append(lines[i].text.take(300)).append('\n')
        if (pictures.isNotEmpty()) sb.append("[picture: ").append(pictures.joinToString(", ")).append("]\n")
        if (all.sumOf { it.length + 1 } <= max) all.forEach { sb.append(it).append('\n') }
        else {
            fun take(from: Int, step: Int, room: Int): IntRange { var i = from; var used = 0; while (i in all.indices && used + all[i].length < room) { used += all[i].length + 1; i += step }; return if (step > 0) from until i else (i + 1)..from }
            val head = take(0, 1, max * 4 / 10); val tail = take(all.lastIndex, -1, max * 3 / 10)
            val mid = take((head.last + tail.first) / 2, 1, max * 3 / 10).let { m -> maxOf(m.first, head.last + 1)..minOf(m.last, tail.first - 1) }
            for (r in listOf(head, mid, tail)) { r.forEach { sb.append(all[it]).append('\n') }; if (r !== tail) sb.append("[…]\n") }
        }
        for (i in b + 1..minOf(lines.lastIndex, b + 3)) sb.append("(after) ").append(lines[i].text.take(300)).append('\n')
        return sb.toString()
    }

    private fun messages(q: String) = listOf(ChatMessage("system", AdultPrompts.SYSTEM), ChatMessage("user", q))

    companion object {
        private const val LEAD_IN = 3_000
        private const val BATCH = 4
        private const val MAX_EXCERPT = 9_000
        private const val MAX_LINE = 1_500
    }
}
