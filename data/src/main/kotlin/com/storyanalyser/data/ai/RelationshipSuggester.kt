package com.storyanalyser.data.ai

import androidx.sqlite.db.SimpleSQLiteQuery
import com.storyanalyser.data.GameRepository
import com.storyanalyser.data.db.CharacterEntity
import com.storyanalyser.data.db.GameEntity
import com.storyanalyser.data.db.RelationshipEntity
import com.storyanalyser.data.db.StoryDao
import com.storyanalyser.domain.TimelineKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A relationship the model proposes: "[from] is the [label] of [to]". */
data class RelationSuggestion(
    val fromKey: String, val toKey: String, val fromName: String, val toName: String,
    val label: String, val type: String, val evidence: String,
    /** The tree already has a relationship between these two (this would change it). */
    val replaces: RelationshipEntity? = null,
)

/**
 * Asks the model to read the cast's profiles and the lines where characters address or mention
 * each other, and to propose relationships for the tree. Nothing is saved until the user accepts.
 */
class RelationshipSuggester(private val repo: GameRepository, private val story: StoryDao) {

    suspend fun suggest(game: GameEntity, ep: AiEndpoint, budget: Int, onProgress: (String) -> Unit = {}): List<RelationSuggestion> {
        onProgress("Reading the cast")
        val (prompt, cast) = withContext(Dispatchers.IO) { evidence(game, budget) }
        if (cast.size < 2) return emptyList()
        onProgress("Asking ${ep.model}")
        val answer = AiClient.complete(
            ep,
            listOf(
                ChatMessage("system", "You extract character relationships from visual-novel scripts. Reply with JSON only, no prose."),
                ChatMessage("user", prompt),
            ),
            temperature = 0.1f, maxTokens = 4096,
        )
        onProgress("Checking the answer")
        val rels = repo.allRelationships(game.id)
        return Companion.parse(answer, cast, rels)
    }

    /**
     * A whole tree: the cast (up to 48 by amount of dialogue) is read in groups of speakers, each
     * request seeing everyone's names but only its group's lines, and the answers are merged.
     */
    suspend fun buildTree(game: GameEntity, ep: AiEndpoint, budget: Int, onProgress: (String) -> Unit = {}): List<RelationSuggestion> {
        val all = withContext(Dispatchers.IO) { repo.allCharacters(game.id).filter { !it.hidden && it.lineCount >= 5 }.sortedByDescending { it.lineCount }.take(48) }
        if (all.size < 2) return emptyList()
        val groups = all.chunked(12)
        val out = LinkedHashMap<Pair<Pair<String, String>, String>, RelationSuggestion>()
        for ((i, g) in groups.withIndex()) {
            onProgress("Reading group ${i + 1} of ${groups.size}")
            val (prompt, _) = withContext(Dispatchers.IO) { evidence(game, budget, all, g, whole = true) }
            System.getProperty("story.dumpTreePrompt")?.let { File(it + i).writeText(prompt) }
            onProgress("Asking ${ep.model} · group ${i + 1} of ${groups.size}")
            val answer = AiClient.complete(
                ep,
                listOf(ChatMessage("system", "You extract character relationships from visual-novel scripts. Reply with JSON only, no prose."), ChatMessage("user", prompt)),
                temperature = 0.1f, maxTokens = 4096,
            )
            for (x in parse(answer, all, emptyList())) {
                val k = (if (x.fromKey < x.toKey) x.fromKey to x.toKey else x.toKey to x.fromKey) to (x.type.takeIf { it in BOTH_KINDS } ?: "")
                out.putIfAbsent(k, x)
            }
        }
        return out.values.toList()
    }

    private suspend fun evidence(
        game: GameEntity, budget: Int, castIn: List<CharacterEntity>? = null, speakers: List<CharacterEntity>? = null, whole: Boolean = false,
    ): Pair<String, List<CharacterEntity>> {
        val id = game.id
        val cast = castIn ?: repo.allCharacters(id).filter { !it.hidden && it.lineCount >= 5 }.sortedByDescending { it.lineCount }.take(30)
        val names = cast.associate { it.charKey to it.displayName }
        val rels = repo.allRelationships(id)
        val sb = StringBuilder()
        sb.append("Game: ${game.displayName}\n")
        game.protagonistKey?.let { names[it] }?.let { sb.append("Protagonist: $it\n") }
        sb.append("\nCAST (exact names to use):\n")
        for (c in cast) {
            sb.append("- ${c.displayName}")
            c.profile?.takeIf { it.isNotBlank() }?.let { sb.append(": ").append(it.replace('\n', ' ').take(300)) }
            sb.append('\n')
        }
        if (rels.isNotEmpty() && !whole) {
            sb.append("\nALREADY KNOWN (check, correct if the lines contradict):\n")
            rels.take(80).forEach { r -> sb.append("- ${names[r.fromKey] ?: r.fromKey} is ${r.label} of ${names[r.toKey] ?: r.toKey}\n") }
        }
        // lines where someone names another cast member or uses a family / romance word
        val kin = listOf("mom", "mother", "dad", "father", "sister", "brother", "sis", "bro", "aunt", "uncle", "cousin", "daughter", "son", "wife", "husband",
            "girlfriend", "boyfriend", "babe", "honey", "darling", "love", "friend", "boss", "teacher", "grandma", "grandpa", "niece", "nephew", "step")
        val nameRx = cast.flatMap { c -> c.displayName.split(' ').filter { it.length >= 3 } }.distinct()
        val words = (kin + nameRx.map { it.lowercase() })
        // Exchanges, not lone lines: "Dick: Mom?" only says who Mom is with the reply next to it.
        sb.append("\nEXCHANGES (each block is consecutive dialogue from one scene; the line marked > is the one that mentions the relationship):\n")
        val readers = speakers ?: cast
        val perSpeaker = maxOf(4, (budget * 2 / 3) / maxOf(1, readers.size) / 330)
        val usedSeqs = HashSet<Long>()
        outer@ for (c in readers) {
            val rows = story.timelineRaw(SimpleSQLiteQuery(
                "SELECT * FROM timeline WHERE game_id = ? AND kind = ? AND speaker_key = ? ORDER BY seq LIMIT 4000",
                arrayOf<Any>(id, TimelineKind.SAY.ordinal, c.charKey),
            ))
            val picked = rows.filter { r -> val t = r.text.lowercase(); words.any { w -> Regex("""\b${Regex.escape(w)}\b""").containsMatchIn(t) } }
            val step = maxOf(1, picked.size / perSpeaker)
            for (i in picked.indices step step) {
                val r = picked[i]
                if (r.seq in usedSeqs) continue
                val around = story.timelineRaw(SimpleSQLiteQuery(
                    "SELECT * FROM timeline WHERE game_id = ? AND seq BETWEEN ? AND ? AND kind IN (?,?) ORDER BY seq",
                    arrayOf<Any>(id, r.seq - 6, r.seq + 6, TimelineKind.SAY.ordinal, TimelineKind.NARRATION.ordinal),
                )).filter { it.label == r.label }
                val at = around.indexOfFirst { it.seq == r.seq }.coerceAtLeast(0)
                val block = around.subList(maxOf(0, at - 2), minOf(around.size, at + 3))
                val text = StringBuilder("---\n")
                for (b in block) {
                    usedSeqs += b.seq
                    val who = if (b.kind == TimelineKind.NARRATION.ordinal) "(narration)" else names[b.speakerKey] ?: b.speakerKey ?: "?"
                    text.append(if (b.seq == r.seq) "> " else "  ").append(who).append(": ").append(b.text.take(180)).append('\n')
                }
                if (sb.length + text.length > budget - 1200) break@outer
                sb.append(text)
            }
        }
        sb.append(
            """
            |
            |TASK: ${if (whole) "Build the relationship tree: list every relationship involving the speakers of the LINES above that the material supports (family, romance, friendship, rivalry, work/school), with any CAST member." else "List the relationships between CAST members that the material supports (family, romance, friendship, rivalry, work/school)."}
            |Use the protagonist too. Write each relationship as: PERSON is OF's ROLE. If Mark calls Lisa "sis", Lisa is Mark's sister:
            |{"person":"Lisa","role":"sister","of":"Mark","type":"family"}. If Mark says "Mom?" and Evelyn answers, Evelyn is Mark's mother: {"person":"Evelyn","role":"mother","of":"Mark","type":"family"}.
            |Check the direction: the PERSON holds the ROLE ("Dick is Evelyn's son" is {"person":"Dick","role":"son","of":"Evelyn"}).
            |type is one of: family, romance, friend, acquaintance (boss, coworker, neighbour, teacher...), rival, neutral (only knows them). role is one or two lowercase words (mother, step-sister, girlfriend, boss, classmate...).
            |Some stories have romance inside a family: when relatives are also lovers, give two entries, one with type family (their kinship) and one with type romance (lover).
            |Add "evidence": the short quote it rests on. Skip anything you'd have to guess. At most 40 items.
            |Answer with a JSON array only.
            """.trimMargin(),
        )
        return sb.toString() to cast
    }

    companion object {
        private val FEMALE = Regex("""\b(mother|mom|mum|step-?mother|sister|step-?sister|daughter|wife|girlfriend|aunt|niece|grandmother|grandma|granddaughter|stepdaughter|mistress|fiancee|ex-wife|ex-girlfriend)\b""")
        private val MALE = Regex("""\b(father|dad|step-?father|brother|step-?brother|son|husband|boyfriend|uncle|nephew|grandfather|grandpa|grandson|stepson|fiance|ex-husband|ex-boyfriend)\b""")

        /**
         * Drops answers that contradict the rest: a character the model mostly calls mother / sister /
         * girlfriend can't also be someone's father or brother (a reversed pair is the usual cause).
         */
        fun consistent(list: List<RelationSuggestion>): List<RelationSuggestion> {
            fun g(l: String) = when { FEMALE.containsMatchIn(l) -> 1; MALE.containsMatchIn(l) -> -1; else -> 0 }
            val vote = HashMap<String, Int>()
            list.forEach { vote.merge(it.fromKey, g(it.label), Int::plus) }
            return list.filter { s -> val v = vote[s.fromKey] ?: 0; val x = g(s.label); x == 0 || v == 0 || (x > 0) == (v > 0) }
        }

        val TYPES = setOf("family", "romance", "friend", "acquaintance", "rival", "neutral")
        /** Kinds two characters can be at once (relatives who are also lovers). */
        private val BOTH_KINDS = setOf("family", "romance")

        /** Every complete top-level `{...}` in [text] that parses as JSON. */
        internal fun objectsIn(text: String): JSONArray {
            val out = JSONArray()
            var depth = 0; var from = -1; var inStr = false; var esc = false
            for ((i, ch) in text.withIndex()) {
                if (inStr) { if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inStr = false; continue }
                when (ch) {
                    '"' -> inStr = true
                    '{' -> { if (depth == 0) from = i; depth++ }
                    '}' -> if (depth > 0) { depth--; if (depth == 0 && from >= 0) runCatching { out.put(JSONObject(text.substring(from, i + 1))) } }
                }
            }
            return out
        }

        fun parse(answer: String, cast: List<CharacterEntity>, existing: List<RelationshipEntity>): List<RelationSuggestion> {
            val start = answer.indexOf('[')
            val end = answer.lastIndexOf(']')
            val arr = (if (start >= 0 && end > start) runCatching { JSONArray(answer.substring(start, end + 1)) }.getOrNull() else null)
                ?: runCatching { JSONObject(answer).optJSONArray("relationships") }.getOrNull()
                ?: objectsIn(answer) // cut off at the output limit, or not quite JSON: take every complete {...}
            if (arr.length() == 0) return emptyList()
            fun keyOf(name: String): CharacterEntity? {
                val n = name.trim().lowercase()
                return cast.firstOrNull { it.displayName.lowercase() == n } ?: cast.firstOrNull { it.name.lowercase() == n }
                    ?: cast.firstOrNull { it.displayName.lowercase().split(' ').firstOrNull() == n.split(' ').firstOrNull() }
            }
            val out = ArrayList<RelationSuggestion>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val from = keyOf(o.optString("person").ifEmpty { o.optString("from") }) ?: continue
                val to = keyOf(o.optString("of").ifEmpty { o.optString("to") }) ?: continue
                if (from.charKey == to.charKey) continue
                val label = o.optString("role").ifEmpty { o.optString("label") }.trim().lowercase().take(30)
                if (label.isEmpty()) continue
                val type = o.optString("type").trim().lowercase().takeIf { it in TYPES } ?: "neutral"
                val pair = existing.filter { (it.fromKey == from.charKey && it.toKey == to.charKey) || (it.fromKey == to.charKey && it.toKey == from.charKey) }
                if (pair.any { it.fromKey == from.charKey && it.label.equals(label, true) }) continue // already in the tree
                // kinship and romance between the same two are separate relations: one never replaces the other
                val same = pair.firstOrNull { it.type == type } ?: pair.firstOrNull { it.type !in BOTH_KINDS || type !in BOTH_KINDS }
                if (out.any { it.fromKey == from.charKey && it.toKey == to.charKey && (it.type == type || it.type !in BOTH_KINDS || type !in BOTH_KINDS) }) continue
                out += RelationSuggestion(from.charKey, to.charKey, from.displayName, to.displayName, label, type, o.optString("evidence").take(240), same)
            }
            return consistent(out)
        }
    }
}
