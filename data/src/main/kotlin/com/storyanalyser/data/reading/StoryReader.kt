package com.storyanalyser.data.reading

import com.storyanalyser.data.ai.AiProvider
import com.storyanalyser.data.ai.ChatMessage
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.data.db.TimelineEntity
import com.storyanalyser.data.scan.IrStore
import com.storyanalyser.domain.PatchBranchFilter
import com.storyanalyser.domain.TimelineKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Reads a whole story with an AI model, the way a person would: from the first line to the last, in
 * order, part by part, keeping notes ([StoryNotes]) that go along with every next part. Every line
 * is sent; nothing is picked by keywords. Then each relationship is checked in a second reading of
 * its own lines, and the whole is summed up. Saved after every step, so a stopped reading goes on
 * where it was.
 */
class StoryReader(private val db: StoryDatabase, private val ir: IrStore, private val pool: ModelPool, private val contextChars: Int = 0, private val oneByOne: Boolean = false) {
    private val dao = db.scanDao()

    /** One line of the transcript as sent. */
    class Line(val seq: Long, val text: String, val scene: Boolean, val said: Int = 0)

    /** Big hosted models take a long part and all notes; a local one gets what its context setting allows. */
    private val local = pool.readers.any { it.provider in setOf(AiProvider.LM_STUDIO, AiProvider.OLLAMA, AiProvider.CUSTOM, AiProvider.DEEPSEEK_WEB) }
    /** The first model answers in seconds: the others only step in when it stalls. */
    private val quick = pool.readers.firstOrNull()?.provider == AiProvider.FREEPI
    internal val partChars = if (local) (contextChars * 6 / 10).coerceIn(4_000, PART_CHARS) else PART_CHARS
    private val notesChars = if (local) (contextChars * 3 / 10).coerceAtLeast(2_000) else NOTES_CHARS

    /** The story as text, in reading order: speech, narration, choices and their options, scene starts. */
    suspend fun transcript(gameId: Long, cast: Cast): List<Line> {
        val vars = ir.readVars(gameId)
        val filler = WordFiller(vars)
        fun clean(raw: String) = com.storyanalyser.data.scan.RenPyTextTags.strip(filler.fill(raw)).replace('\n', ' ').trim()
        val filter = PatchBranchFilter(dao.game(gameId)?.patch())
        val kinds = listOf(TimelineKind.LABEL, TimelineKind.SAY, TimelineKind.NARRATION, TimelineKind.MENU, TimelineKind.OPTION, TimelineKind.IF, TimelineKind.BRANCH).map { it.ordinal }
        val out = ArrayList<Line>()
        val quiet = ArrayDeque<Long>() // ends of `if` blocks the story doesn't branch on
        val menus = ArrayDeque<Long>()
        var from = 0L
        while (true) {
            coroutineContext.ensureActive()
            val rows = dao.timelineChunk(gameId, from, kinds, 5000)
            if (rows.isEmpty()) break
            for (r in rows) {
                val kind = TimelineKind.entries[r.kind]
                if (filter.skip(r.seq, kind, r.text, r.endSeq)) continue
                while (menus.isNotEmpty() && r.seq >= menus.last()) { menus.removeLast(); out += Line(r.seq, "[end of choice]", false) }
                while (quiet.isNotEmpty() && r.seq >= quiet.last()) quiet.removeLast()
                val t = clean(r.text)
                when (kind) {
                    TimelineKind.LABEL -> out += Line(r.seq, "=== $t", true)
                    TimelineKind.SAY -> if (t.isNotEmpty()) out += Line(r.seq, "${r.seq} ${r.speakerKey?.let { cast.name(it) } ?: "?"}${if (guessed(r)) " (?)" else ""}: $t", false, r.text.hashCode())
                    TimelineKind.NARRATION -> if (t.isNotEmpty()) out += Line(r.seq, "${r.seq} $t", false, r.text.hashCode())
                    TimelineKind.MENU -> { out += Line(r.seq, "[choice]${if (t.isNotEmpty()) " $t" else ""}", false); r.endSeq?.let { menus.addLast(it) } }
                    TimelineKind.OPTION -> out += Line(r.seq, "[option] $t", false)
                    TimelineKind.IF -> if (r.attrs?.startsWith("auto=") == true && r.endSeq != null) quiet.addLast(r.endSeq)
                    TimelineKind.BRANCH -> if (quiet.isEmpty()) out += Line(r.seq, if (t == "else") "[otherwise]" else "[if ${t.take(70)}]", false)
                    else -> Unit
                }
            }
            from = rows.last().seq + 1
        }
        return out
    }

    /** Which version of the story notes belong to. Not the names: renaming someone keeps the notes. */
    internal fun hash(gameId: Long, lines: List<Line>): Int = textHash(lines) + own(gameId)
    internal fun textHash(lines: List<Line>): Int = lines.size * 31 + lines.fold(7) { h, l -> h * 31 + l.said + l.seq.toInt() }

    /** Changes when the player's own words or relationships do: notes taken for another version of the story don't fit. 0 without any. */
    internal fun own(gameId: Long): Int =
        ir.readSetup(gameId).words.toSortedMap().toString().takeIf { it != "{}" }.hashCode() +
            dao.relationshipsOf(gameId).filter { it.evidence == StorySetup.MARK }.map { "${it.fromKey}|${it.label}|${it.toKey}" }.sorted().joinToString().let { if (it.isEmpty()) 0 else it.hashCode() }

    /** Books mark the speakers their reader wasn't sure of. */
    private fun guessed(r: TimelineEntity) = r.attrs?.substringBefore(';')?.split(' ')?.contains("guess") == true

    /** Cuts the transcript into parts of about [partChars], at scene starts where there is one near the end. */
    fun split(lines: List<Line>): List<IntRange> {
        val out = ArrayList<IntRange>()
        var start = 0
        while (start < lines.size) {
            var size = 0
            var i = start
            var scene = -1
            while (i < lines.size && size < partChars) {
                if (lines[i].scene && i > start && size > partChars * 6 / 10) scene = i
                size += lines[i].text.length + 1; i++
            }
            // the last bit of the story isn't left as a tiny part of its own
            if (i < lines.size && lines.subList(i, lines.size).sumOf { it.text.length + 1 } < partChars / 5) i = lines.size
            val end = if (i < lines.size && scene > 0) scene else i
            out += start until end
            start = end
        }
        return out
    }

    fun cast(gameId: Long): Pair<Cast, String> {
        val chars = dao.charactersOf(gameId).filter { !it.hidden && (it.lineCount > 0 || it.userCreated) }.sortedByDescending { it.lineCount }
        val cast = Cast(chars.map { it.charKey to it.displayName })
        val hero = dao.game(gameId)?.protagonistKey
        val vars = ir.readVars(gameId)
        val text = chars.take(MAX_CAST).joinToString("\n") { "- ${cast.name(it.charKey)} (${it.lineCount})" + if (it.charKey == hero) " — the player's character" else "" } +
            chars.filter { !it.profile.isNullOrBlank() }.take(40).joinToString("") { "\nThe game's own description of ${cast.name(it.charKey)}: ${StorySetup.SLOT.replace(it.profile!!) { m -> vars[m.groupValues[1].substringAfterLast('.')] ?: m.value }.replace('\n', ' ').take(500)}" }
        val set = dao.relationshipsOf(gameId).filter { !it.isAuto && it.fromKey in cast.names && it.toKey in cast.names }
        val setup = ir.readSetup(gameId)
        val said = setup.words.filterKeys { !setup.asked[it].isNullOrBlank() }
        if (set.isNotEmpty() || said.isNotEmpty()) cast.given = "SET BY THE PERSON PLAYING. In their version of the story these are facts; where the text says something else about the same tie, it means their version. " +
            "Read everything with them in mind, and don't note them again under other words:" + set.joinToString("") { "\n- ${cast.name(it.fromKey)} is the ${it.label} of ${cast.name(it.toKey)}" } +
            said.entries.joinToString("") { (k, v) -> "\n- asked by the game: \"${setup.asked[k]!!.trim()}\" → \"$v\" (kept as $k)" }
        if (dao.game(gameId)?.engine == com.storyanalyser.core.model.Engine.BOOK.name)
            cast.note = "This is a book. The name before a line of speech was put there by a program and can be wrong, and one person can be in the cast under two names: go by what the text itself says about who speaks and acts, and use the name of the cast that is most used for that person."
        return cast to listOf(text, cast.note, cast.given).filter { it.isNotEmpty() }.joinToString("\n\n")
    }

    /**
     * Starts or goes on with the reading of [gameId]. [status] gets a line to show; [changed] is
     * called when the notes changed (after every part and every check).
     */
    suspend fun run(gameId: Long, status: (String) -> Unit, changed: suspend (StoryNotes) -> Unit): StoryNotes = withContext(Dispatchers.IO) {
        val game = dao.game(gameId) ?: error("The game is gone")
        if (pool.readers.isEmpty()) error("No AI model is connected")
        val (cast, castList) = cast(gameId)
        status("Preparing the story")
        val lines = transcript(gameId, cast)
        if (lines.none { !it.scene }) error("There is no text to read")
        val hash = hash(gameId, lines)
        val ranges = split(lines)
        var clock = System.currentTimeMillis()
        val n = ir.readStoryNotes(gameId)?.let { StoryNotes.fromJson(it) }?.takeIf { it.hash == hash && it.parts.size == ranges.size } ?: StoryNotes().apply {
            this.hash = hash
            ranges.forEachIndexed { i, r -> parts += StoryNotes.Part(i, lines[r.first].seq, lines[r.last].seq) }
        }
        suspend fun save() {
            val now = System.currentTimeMillis(); n.elapsedMs += now - clock; clock = now
            ir.writeStoryNotes(gameId, n.toJson()); changed(n)
        }
        // a reading that was begun one way goes on that way
        if (n.partsDone == 0) n.sideBySide = !local && !oneByOne
        if (!local && n.sideBySide) {
            try { sideBySide(gameId, game.displayName, n, cast, castList, lines, ranges, status, ::save) } finally { withContext(kotlinx.coroutines.NonCancellable) { save() } }
            return@withContext n
        }
        try {
            // 1. every part, in order; parts no model would read are tried once more on the next run
            n.parts.filter { it.status == "unread" }.forEach { it.status = "" }
            for (p in n.parts) {
                if (p.status == "read") continue
                coroutineContext.ensureActive()
                n.stage = StoryNotes.Stage.READING
                val label = "Reading part ${p.index + 1} of ${n.parts.size}"
                status(label)
                val r = ranges[p.index]
                val text = r.joinToString("\n") { lines[it].text }
                val seqs = HashSet<Long>().apply { for (i in r) if (lines[i].text.first().isDigit()) add(lines[i].seq) }
                val msgs = listOf(ChatMessage("system", ReaderPrompts.SYSTEM), ChatMessage("user", ReaderPrompts.part(game.displayName, n, cast, castList, text, p.index, n.parts.size, notesChars)))
                try {
                    val a = pool.ask(msgs, ANSWER_TOKENS, { status("$label · $it") }, spill = quick) { t -> ReaderPrompts.json(t)?.let { (it.opt("summary") as? String).orEmpty().length >= 40 } == true }
                    ReaderPrompts.takePart(n, p, ReaderPrompts.json(a.text)!!, cast) { it in seqs }
                    p.status = "read"; p.model = a.model; p.error = ""
                } catch (e: ModelPool.NoAnswer) {
                    // busy servers: stop here and go on later. Nobody would read this part: leave a gap that is shown.
                    if (!e.refused) { save(); throw e }
                    p.status = "unread"; p.error = e.message.orEmpty()
                }
                save()
            }
            // 2. every tie read again next to its own lines, by another model than the first when there is one
            check(gameId, game.displayName, n, cast, lines, status, ::save)
            // 3. the whole story
            n.stage = StoryNotes.Stage.SUMMING
            status("Writing the summary")
            summary(game.displayName, n, cast) { status("Writing the summary · $it") }
            n.stage = StoryNotes.Stage.DONE
        } finally {
            withContext(kotlinx.coroutines.NonCancellable) { save() }
        }
        n
    }

    /**
     * The quick way, for hosted models that answer several questions at once: all parts are read side
     * by side, then their notes are joined in story order by a model that sees all of them, and the
     * checks and the summary run together.
     */
    private suspend fun sideBySide(
        gameId: Long, story: String, n: StoryNotes, cast: Cast, castList: String, lines: List<Line>, ranges: List<IntRange>, status: (String) -> Unit, save: suspend () -> Unit,
    ) {
        val lock = Mutex()
        n.stage = StoryNotes.Stage.READING
        n.parts.filter { it.status == "unread" }.forEach { it.status = "" }
        val todo = n.parts.filter { it.status != "read" }
        if (todo.isNotEmpty()) n.joined = false
        fun say() = status("Reading the story · ${n.partsDone} of ${n.parts.size} parts")
        say()
        var busy: ModelPool.NoAnswer? = null
        inParallel(todo) { p ->
            if (busy != null) return@inParallel // every model is busy: what is under way may finish, nothing new starts
            val r = ranges[p.index]
            val seqs = HashSet<Long>().apply { for (i in r) if (lines[i].text.first().isDigit()) add(lines[i].seq) }
            val before = StringBuilder()
            var i = r.first - 1
            while (i >= 0 && before.length < LEAD_IN) { before.insert(0, lines[i].text + "\n"); i-- }
            val q = ReaderPrompts.alone(story, castList, before.toString(), r.joinToString("\n") { lines[it].text }, p.index, n.parts.size)
            try {
                val a = pool.ask(messages(q), ANSWER_TOKENS, {}, spill = true) { t -> ReaderPrompts.json(t)?.let { (it.opt("summary") as? String).orEmpty().length >= 40 } == true }
                lock.withLock { ReaderPrompts.takeAlone(n, p, ReaderPrompts.json(a.text)!!, cast) { it in seqs }; p.status = "read"; p.model = a.model; p.error = ""; save() }
            } catch (e: ModelPool.NoAnswer) {
                if (e.refused) lock.withLock { p.status = "unread"; p.error = e.message.orEmpty(); save() } else busy = e
            }
            say()
        }
        busy?.let { throw it }
        // facts and events arrived in any order
        n.events.sortBy { it.seq }
        n.people.values.forEach { f -> f.sortBy { it.seq ?: Long.MAX_VALUE } }

        n.stage = StoryNotes.Stage.CHECKING
        coroutineScope {
            if (!n.joined) launch { settle(story, n, cast, lines, status, save, lock) }
            launch { if (n.overview.isEmpty()) { summary(story, n, cast) {}; lock.withLock { save() } } }
            launch { dropRepeats(n, cast, lock) }
        }
        n.stage = StoryNotes.Stage.DONE
    }

    /** Decides every pair of people the parts took notes on, many at a time. */
    private suspend fun settle(story: String, n: StoryNotes, cast: Cast, lines: List<Line>, status: (String) -> Unit, save: suspend () -> Unit, lock: Mutex) {
        val at = places(lines)
        val pairs = n.parts.flatMap { it.ties }.groupBy { setOf(it.a, it.b) }.values.mapIndexed { i, t ->
            // a few lines from every stretch of the story, not only its start
            val seqs = t.flatMap { it.lines.take(2) }.distinct().sorted().let { l -> if (l.size <= 12) l else List(12) { k -> l[k * (l.size - 1) / 11] }.distinct() }
            ReaderPrompts.Pair2("P${i + 1}", t.first().a, t.first().b, t, excerpt(seqs, lines, at, 3))
        }
        n.links.clear()
        val open = LinkedHashMap(pairs.associateBy { it.id })
        val doubted = HashSet<String>()
        fun say() = status("Working out relationships · ${pairs.size - open.size} of ${pairs.size} pairs")
        for (round in 0 until 4) {
            if (open.isEmpty()) break
            val batches = ArrayList<ArrayList<ReaderPrompts.Pair2>>()
            var size = 0
            for (p in open.values.toList()) {
                val len = p.excerpt.length + p.notes.sumOf { it.why.length + 60 }
                if (batches.isEmpty() || size + len > partChars * 3 / 4 || batches.last().size >= SETTLE_BATCH) { batches += ArrayList<ReaderPrompts.Pair2>(); size = 0 }
                batches.last() += p; size += len
            }
            say()
            inParallel(batches) { batch ->
                val a = try {
                    pool.ask(messages(ReaderPrompts.settle(story, batch, n, cast, SUMMARIES_CHARS)), ANSWER_TOKENS, {}, prefer = round % pool.readers.size, spill = true) { t -> ReaderPrompts.json(t)?.optJSONArray("pairs")?.let { it.length() > 0 } == true }
                } catch (e: ModelPool.NoAnswer) { if (!e.refused) throw e else null } ?: return@inParallel
                lock.withLock {
                    for ((id, nothing) in ReaderPrompts.takeSettled(n, ReaderPrompts.json(a.text)!!, batch, cast)) {
                        val p = open[id] ?: continue
                        // several parts saw something here: one "nothing" isn't enough to throw it out
                        if (nothing != null && p.notes.size >= 2 && p.notes.any { it.kind != com.storyanalyser.domain.RelationType.ACQUAINTANCE.key } && doubted.add(id)) continue
                        if (nothing != null) n.dropped += "${cast.name(p.a)} – ${cast.name(p.b)} (${p.notes.last().aIs}): $nothing"
                        open.remove(id)
                    }
                    save()
                }
                say()
            }
        }
        lock.withLock {
            // nobody would judge these: not shown as fact
            open.values.forEach { n.dropped += "${cast.name(it.a)} – ${cast.name(it.b)} (${it.notes.last().aIs}): could not be settled" }
            n.joined = true
            save()
        }
    }

    /** Line number to its place in the transcript. */
    internal fun places(lines: List<Line>): Map<Long, Int> = HashMap<Long, Int>().apply { lines.forEachIndexed { i, l -> if (l.text.first().isDigit()) put(l.seq, i) } }

    private fun messages(q: String) = listOf(ChatMessage("system", ReaderPrompts.SYSTEM), ChatMessage("user", q))

    /** Works through [items] in order, as many at a time as the models take. */
    internal suspend fun <T> inParallel(items: List<T>, work: suspend (T) -> Unit) = coroutineScope {
        val next = java.util.concurrent.atomic.AtomicInteger()
        repeat(minOf(pool.width, items.size)) { launch { while (true) { val i = next.getAndIncrement(); if (i >= items.size) break; work(items[i]) } } }
    }

    private suspend fun summary(story: String, n: StoryNotes, cast: Cast, status: (String) -> Unit) {
        val a = pool.ask(messages(ReaderPrompts.overview(story, n, cast, notesChars * 2)), ANSWER_TOKENS, status, spill = n.sideBySide) { t -> ReaderPrompts.json(t)?.let { (it.opt("overview") as? String).orEmpty().length >= 80 } == true }
        ReaderPrompts.takeOverview(n, ReaderPrompts.json(a.text)!!, cast)
    }

    /** Readers who didn't see each other's notes write some facts twice; a model points out which. Nice to have: a failure changes nothing. */
    private suspend fun dropRepeats(n: StoryNotes, cast: Cast, lock: Mutex) {
        val all = ArrayList<Pair<String, StoryNotes.Fact>>()
        n.people.forEach { (k, f) -> if (f.size >= 5) f.forEach { all += k to it } }
        val groups = ArrayList<IntRange>()
        var at = 0
        while (at < all.size) { // a person's facts stay together
            var end = minOf(at + 220, all.size)
            while (end < all.size && all[end].first == all[end - 1].first) end++
            groups += at until end; at = end
        }
        inParallel(groups) { g ->
            val people = g.groupBy { all[it].first }.map { (k, l) -> cast.name(k) to l.map { it + 1 to all[it].second.text } }
            try {
                val a = pool.ask(messages(ReaderPrompts.repeats(people)), ANSWER_TOKENS / 2, {}, spill = true) { t -> ReaderPrompts.json(t)?.has("drop") == true }
                val drop = ReaderPrompts.numbers(ReaderPrompts.json(a.text)!!, "drop").map { it - 1 }.filter { it in g }
                // an answer that would throw most away misread the question
                if (drop.size * 10 <= g.count() * 7) lock.withLock { drop.forEach { val (k, f) = all[it]; val l = n.people[k]; if (l != null && l.size > 1) l.remove(f) } }
            } catch (e: ModelPool.NoAnswer) { }
        }
    }

    private suspend fun check(gameId: Long, story: String, n: StoryNotes, cast: Cast, lines: List<Line>, status: (String) -> Unit, save: suspend () -> Unit, lock: Mutex = Mutex()) {
        n.stage = StoryNotes.Stage.CHECKING
        val at = places(lines)
        fun open(l: StoryNotes.Link) = l.checked.isEmpty() || l.checked == "doubt"
        val total = n.links.count(::open)
        // most are settled in one round; the rest are ones a model skipped or doubted
        for (round in 0 until 4) {
            val todo = n.links.filter(::open)
            if (todo.isEmpty()) break
            val batches = ArrayList<ArrayList<Pair<StoryNotes.Link, String>>>()
            var size = 0
            for (l in todo) {
                val e = excerpt(l, lines, at, if (l.checked == "doubt") 16 else 8)
                if (batches.isEmpty() || size + e.length > partChars || batches.last().size >= CHECK_BATCH) { batches += ArrayList<Pair<StoryNotes.Link, String>>(); size = 0 }
                batches.last() += l to e; size += e.length
            }
            val one: suspend (List<Pair<StoryNotes.Link, String>>) -> Unit = { batch ->
                coroutineContext.ensureActive()
                fun label() = if (round > 0) "Checking relationships · looking again at ${n.links.count(::open)}" else "Checking relationships · ${total - n.links.count(::open)} of $total"
                status(label())
                val q = lock.withLock { ReaderPrompts.check(story, batch, cast, n) }
                val a = try {
                    pool.ask(messages(q), ANSWER_TOKENS, { if (local) status("${label()} · $it") }, prefer = if (pool.readers.size > 1 && !quick) 1 else 0, spill = !local) { t -> ReaderPrompts.json(t)?.optJSONArray("checks")?.let { it.length() > 0 } == true }
                } catch (e: ModelPool.NoAnswer) { if (!e.refused) throw e else null }
                lock.withLock {
                    a?.let { ReaderPrompts.takeChecks(n, ReaderPrompts.json(it.text)!!, cast) }
                    save()
                }
                status(label())
            }
            if (!local) inParallel(batches) { one(it) } else for (b in batches) one(b)
        }
        // a tie the second reader wouldn't judge isn't shown as fact: it goes too
        lock.withLock {
            n.links.filter(::open).forEach { l -> n.links.remove(l); n.dropped += "${cast.name(l.a)} – ${cast.name(l.b)} (${l.aIs}): could not be checked" }
            save()
        }
    }

    /** The lines a tie rests on, the first ones and the latest: how it was found and where it stands. */
    private fun excerpt(l: StoryNotes.Link, lines: List<Line>, at: Map<Long, Int>, most: Int): String =
        excerpt(l.lines.sorted().let { if (it.size <= most) it else it.take(most / 2) + it.takeLast(most / 2) }, lines, at, 4)

    /** [seqs] with [around] lines before and after each. */
    internal fun excerpt(seqs: List<Long>, lines: List<Line>, at: Map<Long, Int>, around: Int): String {
        val idx = java.util.TreeSet<Int>()
        for (s in seqs) at[s]?.let { i -> for (k in (i - around)..(i + around)) if (k in lines.indices) idx += k }
        val sb = StringBuilder()
        var last = -2
        for (i in idx) { if (i != last + 1 && last >= 0) sb.append("…\n"); sb.append(lines[i].text.take(300)).append('\n'); last = i }
        return sb.toString()
    }

    companion object {
        const val PART_CHARS = 48_000
        const val NOTES_CHARS = 160_000
        const val ANSWER_TOKENS = 16_000
        /** How much of the previous part goes along when parts are read side by side. */
        private const val LEAD_IN = 3_000
        /** The parts' summaries that go with every question about pairs. */
        private const val SUMMARIES_CHARS = 60_000
        private const val SETTLE_BATCH = 6
        private const val CHECK_BATCH = 14
        private const val MAX_CAST = 150
    }
}
