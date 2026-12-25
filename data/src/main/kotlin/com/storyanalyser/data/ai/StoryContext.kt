package com.storyanalyser.data.ai

import androidx.sqlite.db.SimpleSQLiteQuery
import com.storyanalyser.data.GameRepository
import com.storyanalyser.data.StoryEvent
import com.storyanalyser.data.db.CharacterEntity
import com.storyanalyser.data.db.GameEntity
import com.storyanalyser.data.db.RelationshipEntity
import com.storyanalyser.data.db.StoryDao
import com.storyanalyser.data.db.TimelineEntity
import com.storyanalyser.domain.TimelineKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Something the user pinned to a question: a character or a scene. */
/** What a question was given: the text, and the line tags it contains (seq -> scene title) for citations. */
class BuiltContext(val text: String, val sources: Map<Long, String>, val lines: Map<Long, String> = emptyMap())

private const val SEP = '\u001F'


sealed interface ContextPin {
    val title: String
    data class Character(val key: String, override val title: String) : ContextPin
    data class Scene(val event: StoryEvent) : ContextPin { override val title get() = event.title }
}

/**
 * Builds what the model is told about the game, within a character budget: an overview (cast,
 * relationships), then pinned or mentioned characters and scenes, then lines matching the question.
 * Everything comes from the analysed scripts; the model is asked to stay within it.
 */
class StoryContext(private val repo: GameRepository, private val story: StoryDao, private val trace: (String) -> Unit = {}) {
    private inline fun <T> timed(what: String, f: () -> T): T { val t = System.currentTimeMillis(); val r = f(); trace("$what ${System.currentTimeMillis() - t} ms"); return r }

    /** The system prompt: [template] (the user's own, from settings) or the built-in one, with {game} and {engine} filled in. */
    fun systemPrompt(game: GameEntity, template: String? = null): String =
        (template?.takeIf { it.isNotBlank() } ?: DEFAULT_PROMPT)
            .replace("{game}", game.displayName).replace("{engine}", game.engine.lowercase())


    /** The context block for a question. */
    suspend fun build(game: GameEntity, question: String, pins: List<ContextPin>, budget: Int): BuiltContext = withContext(Dispatchers.IO) {
        val id = game.id
        val sources = HashMap<Long, String>()
        val chars = timed("characters") { repo.allCharacters(id) }.filter { !it.hidden && it.lineCount > 0 }.sortedByDescending { it.lineCount }
        val rels = timed("relationships") { repo.allRelationships(id) }
        val names = chars.associate { it.charKey to it.displayName }
        val contents = timed("contents") { repo.contents(id) }
        val out = StringBuilder()
        fun room() = budget - out.length

        // what "she" / "this scene" in the question refers to
        if (pins.isNotEmpty()) out.append("## The user is asking about: ").append(pins.joinToString(", ") { p -> if (p is ContextPin.Scene) "the scene \"${p.title}\"" else p.title }).append("\n\n")
        // 1. overview
        out.append("## Game overview\n")
        game.protagonistKey?.let { names[it] }?.let { out.append("Protagonist (the player): $it\n") }
        out.append("Main characters by amount of dialogue: ")
        out.append(chars.take(30).joinToString(", ") { "${it.displayName} (${it.lineCount} lines)" }).append('\n')
        val (confirmed, read) = rels.partition { !it.isAuto }
        fun relText(r: RelationshipEntity) = "${names[r.fromKey] ?: r.fromKey} is ${r.label} of ${names[r.toKey] ?: r.toKey}"
        if (confirmed.isNotEmpty()) out.append("Relationships confirmed by the user: ").append(confirmed.take(60).joinToString("; ") { relText(it) }).append('\n')
        if (read.isNotEmpty()) out.append("Relationships found by reading the story: ").append(read.take(80).joinToString("; ") { relText(it) }).append('\n')
        if (contents.groups.isNotEmpty()) {
            out.append("Story sections: ").append(contents.groups.take(40).joinToString(", ") { "${it.title} (${it.events.size} scenes)" }).append('\n')
        }

        // 1b. what was noted when the whole story was read: the model knows all of it, not only the lines below
        val notes = repo.storyNotes(id)
        if (notes != null && notes.partsDone > 0) out.append(storyNotes(notes, names, question, pins, budget * 45 / 100, sources))

        // 2. pinned, then mentioned, characters and scenes
        val q = question.lowercase()
        val mentioned = chars.filter { c -> nameWords(c.displayName).any { w -> Regex("""\b${Regex.escape(w)}\b""").containsMatchIn(q) } }
        val pinnedChars = pins.filterIsInstance<ContextPin.Character>().mapNotNull { p -> chars.firstOrNull { it.charKey == p.key } ?: repo.character(id, p.key) }
        val pinnedScenes = pins.filterIsInstance<ContextPin.Scene>().map { it.event }
        val mentionedScenes = if (pinnedScenes.isEmpty()) contents.events.filter { e -> e.title.length >= 4 && q.contains(e.title.lowercase()) }.take(2) else emptyList()

        for (s in (pinnedScenes + mentionedScenes).distinct()) {
            if (room() < 2000) break
            out.append("\n## Scene \"${s.title}\" (${contents.groups.getOrNull(s.group)?.title ?: ""})\n")
            out.append(transcript(id, s, names, minOf(room() - 1000, budget / 2), sources))
        }
        // 2b. two or more characters in question: what passes between them
        val focus = (pinnedChars + mentioned).distinctBy { it.charKey }.distinctBy { it.displayName.lowercase() }.take(4)
        if (focus.size >= 2 && room() > 2500) {
            for (i in focus.indices) for (j in i + 1 until focus.size) {
                if (room() < 2000) break
                val between = timed("between") { betweenLines(id, focus[i], focus[j], names, contents, minOf(room() - 1500, budget / 4), sources) }
                if (between.isNotBlank()) out.append("\n## Between ${focus[i].displayName} and ${focus[j].displayName}\n").append(between)
            }
        }

        val briefShare = if (focus.size >= 2) budget / (focus.size + 2) else budget / 3
        for (c in focus) {
            if (room() < 1500) break
            out.append('\n').append(timed("brief ${c.displayName}") { characterBrief(id, c, rels, names, contents, minOf(room() - 800, briefShare), sources) })
        }

        // 3. lines matching the question's words
        if (room() > 1500) {
            val hits = timed("search") { searchLines(id, question, names, room() - 200, sources, contents) }
            if (hits.isNotBlank()) out.append("\n## Lines matching the question\n").append(hits)
        }
        val text = out.toString().take(budget)
        val kept = sources.filterKeys { "[#$it]" in text }
        BuiltContext(text, kept.mapValues { it.value.substringBefore(SEP) }, kept.mapValues { it.value.substringAfter(SEP, "") })
    }

    /** The notes from reading the story, within [budget]: the summary, the people asked about, then every part, the ones that matter for the question in full. */
    private fun storyNotes(n: com.storyanalyser.data.reading.StoryNotes, names: Map<String, String>, question: String, pins: List<ContextPin>, budget: Int, sources: MutableMap<Long, String>): String {
        val sb = StringBuilder("\n## The story (notes from reading all of it in order)\n")
        if (n.overview.isNotEmpty()) sb.append(n.overview.take(budget / 3)).append('\n')
        val q = question.lowercase()
        fun name(k: String) = names[k] ?: k.removePrefix("~")
        val asked = n.people.keys.filter { k -> pins.any { it is ContextPin.Character && it.key == k } || name(k).lowercase().split(' ').any { it.length >= 3 && it in q } }
        for (k in asked.take(4)) {
            sb.append("What is known about ").append(name(k)).append(": ").append(n.who[k].orEmpty()).append('\n')
            for (f in n.people.getValue(k)) {
                if (sb.length > budget * 2 / 3) break
                if (f.seq != null) { sb.append("[#${f.seq}] ").append(f.text).append('\n'); sources[f.seq] = "Notes" + SEP + f.text } else sb.append("- ").append(f.text).append('\n')
            }
        }
        val parts = n.parts.filter { it.summary.isNotEmpty() }
        val room = (budget - sb.length).coerceAtLeast(0)
        val each = if (parts.isEmpty()) 0 else room / parts.size
        val words = q.split(' ', ',', '?', '.', '!', '\'').filter { it.length >= 4 && it !in STOP }.toSet()
        for (p in parts) {
            val hit = words.any { it in p.summary.lowercase() || it in p.title.lowercase() }
            val t = if (hit) p.summary.take(maxOf(each, 900)) else p.summary.take(maxOf(each * 2 / 3, 160))
            if (sb.length + t.length > budget) break
            sb.append("Part ${p.index + 1}, ${p.title}: ").append(t).append('\n')
        }
        return sb.toString()
    }

    /** A scene as a script: "Name: line", choices as options. */
    suspend fun transcript(gameId: Long, e: StoryEvent, names: Map<String, String>, budget: Int, sources: MutableMap<Long, String> = HashMap()): String {
        val rows = story.timelineRaw(SimpleSQLiteQuery(
            "SELECT * FROM timeline WHERE game_id = ? AND seq >= ? AND seq < ? AND kind IN (?,?,?,?) ORDER BY seq LIMIT 4000",
            arrayOf<Any>(gameId, e.seq, e.end, TimelineKind.SAY.ordinal, TimelineKind.NARRATION.ordinal, TimelineKind.MENU.ordinal, TimelineKind.OPTION.ordinal),
        ))
        val sb = StringBuilder()
        for (r in rows) {
            val line = when (r.kind) {
                TimelineKind.SAY.ordinal -> "[#${r.seq}] ${names[r.speakerKey] ?: r.speakerKey ?: "?"}: ${r.text}".also { sources[r.seq] = e.title + SEP + it.substringAfter("] ") }
                TimelineKind.NARRATION.ordinal -> "[#${r.seq}] (${r.text})".also { sources[r.seq] = e.title + SEP + r.text }
                TimelineKind.MENU.ordinal -> "[Choice${if (r.text.isNotBlank()) ": " + r.text else ""}]"
                else -> "  - option: ${r.text}"
            }
            if (sb.length + line.length + 1 > budget) { sb.append("…(scene continues)\n"); break }
            sb.append(line).append('\n')
        }
        return sb.toString()
    }

    /** Who a character is: profile, relationships, scenes, and lines spread across the story. */
    suspend fun characterBrief(gameId: Long, c: CharacterEntity, rels: List<RelationshipEntity>, names: Map<String, String>, contents: com.storyanalyser.data.StoryContents, budget: Int, sources: MutableMap<Long, String> = HashMap()): String {
        val sb = StringBuilder("## Character: ${c.displayName}\n")
        c.profile?.takeIf { it.isNotBlank() }?.let { sb.append("Profile from the game: ").append(it.take(1500)).append('\n') }
        val mine = rels.filter { it.fromKey == c.charKey || it.toKey == c.charKey }
        fun rt(r: RelationshipEntity) = "${names[r.fromKey] ?: r.fromKey} is ${r.label} of ${names[r.toKey] ?: r.toKey}"
        val (sure, guess) = mine.distinctBy { rt(it) }.partition { !it.isAuto }
        if (sure.isNotEmpty()) sb.append("Relationships confirmed by the user: ").append(sure.joinToString("; ") { rt(it) }).append('\n')
        if (guess.isNotEmpty()) sb.append("Found by reading the story: ").append(guess.joinToString("; ") { rt(it) }).append('\n')
        sb.append("Lines: ${c.lineCount}\n")
        val scenes = timed("  scenes") { story.countsRaw(SimpleSQLiteQuery(
            "SELECT label AS k, COUNT(*) AS n FROM timeline WHERE game_id = ? AND kind = ? AND speaker_key = ? GROUP BY label ORDER BY n DESC LIMIT 12",
            arrayOf<Any>(gameId, TimelineKind.SAY.ordinal, c.charKey),
        )) }
        if (scenes.isNotEmpty()) sb.append("Talks most in: ").append(scenes.joinToString(", ") { k -> "${contents.byLabel(k.k)?.title ?: k.k} (${k.n})" }).append('\n')
        val talksWith = timed("  talksWith") { repo.talksMostWith(gameId, c.charKey) }
        if (talksWith.isNotEmpty()) sb.append("Talks most with: ").append(talksWith.joinToString(", ") { names[it.k] ?: it.k ?: "?" }).append('\n')
        // lines spread over the story, in order
        val lines = timed("  lines") { story.timelineRaw(SimpleSQLiteQuery(
            "SELECT * FROM timeline WHERE game_id = ? AND kind = ? AND speaker_key = ? ORDER BY seq",
            arrayOf<Any>(gameId, TimelineKind.SAY.ordinal, c.charKey),
        )) }
        if (lines.isNotEmpty()) {
            sb.append("Sample lines in story order:\n")
            val step = maxOf(1, lines.size / 60)
            for (i in lines.indices step step) {
                val scene = contents.byLabel(lines[i].label)?.title ?: lines[i].label ?: "?"
                val l = "[#${lines[i].seq}] ($scene) ${lines[i].text}\n"
                if (sb.length + l.length > budget) break
                sources[lines[i].seq] = scene + SEP + c.displayName + ": " + lines[i].text
                sb.append(l)
            }
        }
        return sb.toString()
    }

    /**
     * Lines where one of the two speaks about the other (by name), and exchanges where they talk to
     * each other: what decides how two characters are related.
     */
    private suspend fun betweenLines(
        gameId: Long, a: CharacterEntity, b: CharacterEntity, names: Map<String, String>, contents: com.storyanalyser.data.StoryContents,
        budget: Int, sources: MutableMap<Long, String>,
    ): String {
        val sb = StringBuilder()
        fun first(c: CharacterEntity) = c.displayName.split(' ').firstOrNull { it.length >= 3 } ?: c.displayName
        val picked = LinkedHashMap<Long, TimelineEntity>()
        for ((x, y) in listOf(a to b, b to a)) {
            story.timelineRaw(SimpleSQLiteQuery(
                "SELECT * FROM timeline WHERE game_id = ? AND kind = ? AND speaker_key = ? AND text LIKE ? ORDER BY seq LIMIT 40",
                arrayOf<Any>(gameId, TimelineKind.SAY.ordinal, x.charKey, "%${first(y)}%"),
            )).forEach { picked[it.seq] = it }
        }
        // exchanges: a line by one answered by the other within two lines
        val aLines = story.timelineRaw(SimpleSQLiteQuery(
            "SELECT * FROM timeline WHERE game_id = ? AND kind = ? AND speaker_key = ? ORDER BY seq LIMIT 6000",
            arrayOf<Any>(gameId, TimelineKind.SAY.ordinal, a.charKey),
        ))
        val bSeqs = story.labelAttrsRaw(SimpleSQLiteQuery(
            "SELECT speaker_key AS label, NULL AS attrs, seq FROM timeline WHERE game_id = ? AND kind = ? AND speaker_key = ? ORDER BY seq LIMIT 6000",
            arrayOf<Any>(gameId, TimelineKind.SAY.ordinal, b.charKey),
        )).map { it.seq }.toSortedSet()
        val near = aLines.filter { l -> bSeqs.subSet(l.seq - 3, l.seq + 4).isNotEmpty() }
        val step = maxOf(1, near.size / 30)
        for (k in near.indices step step) picked[near[k].seq] = near[k]
        for (r in picked.values.sortedBy { it.seq }) {
            val scene = contents.byLabel(r.label)?.title ?: r.label ?: "?"
            val who = names[r.speakerKey] ?: r.speakerKey ?: "?"
            val l = "[#${r.seq}] ($scene) $who: ${r.text}\n"
            if (sb.length + l.length > budget) break
            sb.append(l)
            sources[r.seq] = scene + SEP + who + ": " + r.text
        }
        return sb.toString()
    }

    /** Lines containing the question's rarer words, with the speaker and scene. */
    private suspend fun searchLines(gameId: Long, question: String, names: Map<String, String>, budget: Int, sources: MutableMap<Long, String>, contents: com.storyanalyser.data.StoryContents): String {
        val words = Regex("""[\p{L}\p{N}']{4,}""").findAll(question.lowercase()).map { it.value }.filter { it !in STOP }.distinct().take(5).toList()
        if (words.isEmpty()) return ""
        val seen = HashSet<Long>()
        val sb = StringBuilder()
        for (w in words) {
            val rows: List<TimelineEntity> = story.timelineRaw(SimpleSQLiteQuery(
                "SELECT * FROM timeline WHERE game_id = ? AND kind IN (?,?) AND text LIKE ? ORDER BY seq LIMIT 25",
                arrayOf<Any>(gameId, TimelineKind.SAY.ordinal, TimelineKind.NARRATION.ordinal, "%$w%"),
            ))
            for (r in rows) {
                if (!seen.add(r.seq)) continue
                val scene = contents.byLabel(r.label)?.title ?: r.label ?: "?"
                val l = "[#${r.seq}] ($scene) ${names[r.speakerKey] ?: r.speakerKey ?: "narration"}: ${r.text}\n"
                if (sb.length + l.length > budget) return sb.toString()
                sources[r.seq] = scene + SEP + (names[r.speakerKey] ?: r.speakerKey ?: "narration") + ": " + r.text
                sb.append(l)
            }
        }
        return sb.toString()
    }

    private fun nameWords(n: String) = n.lowercase().split(' ', '.', '-').filter { it.length >= 3 && it !in setOf("the", "mrs", "miss", "aunt", "uncle", "lady", "lord") }

    companion object {
        /** The built-in system prompt, shown (and editable) in Settings. */
        val DEFAULT_PROMPT: String =
        "You are a story analyst for the visual novel / RPG \"{game}\" ({engine}). You answer questions about the story, its characters, relationships and events. " +
            "Base answers only on the game material below; when it doesn't say, say so instead of guessing. " +
            "Refer to scenes by their names. Keep answers well organised and reasonably short unless asked for detail. " +
            "SOURCES: every line in the material starts with a tag: # and its number in square brackets. After each statement based on a line, " +
            "cite it by copying that line's tag exactly as it appears, at the end of the sentence. Cite only the lines that actually support the statement " +
            "(one to three per statement), and only tags that appear in the material. Cite at most three lines per statement, never a list of every line where a name appears. Never cite a line that doesn't itself say what you claim; " +
            "if nothing in the material supports a statement, say it isn't confirmed by the lines instead of citing something."
        /** Added to the question sent (not shown in the chat): small models follow a reminder next to the question best. */
        fun reminder(firstTag: Long?) = "\n\n(Answer from the game material" + (firstTag?.let { " and cite the line tags you rely on, e.g. [#$it]" } ?: "") + ".)"
        const val DEFAULT_TASK = "You answer questions about the story, its characters, relationships and events."
        private val STOP = setOf(
            "what", "when", "where", "which", "while", "who's", "whom", "whose", "with", "from", "that", "this", "there", "their", "they", "them",
            "about", "does", "doing", "have", "into", "would", "could", "should", "story", "game", "character", "characters", "scene", "scenes",
            "happen", "happens", "happened", "tell", "explain", "give", "between", "relationship", "relationships", "summary", "summarise", "summarize",
        )
    }
}
