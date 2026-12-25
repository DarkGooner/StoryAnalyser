package com.storyanalyser.data.reading

import com.storyanalyser.core.model.ChoiceNode
import com.storyanalyser.core.model.MenuNode
import com.storyanalyser.core.model.PythonNode
import com.storyanalyser.core.model.SayNode
import com.storyanalyser.core.model.ParsedScript
import com.storyanalyser.core.model.StoryNode
import com.storyanalyser.core.model.StoryNodes
import org.json.JSONObject

/**
 * What the person playing decided about their own version of a story before it is read: the words
 * the game lets the player choose ("What is Mia to you?"). Relationships they set are rows of the
 * character tree whose evidence is [MARK].
 */
class StorySetup(val words: Map<String, String> = emptyMap(), val seen: Boolean = false, /** What the game asked for each word. */ val asked: Map<String, String> = emptyMap(),
    /** The game's own text for words that stand in the lines as they are (RPG Maker names), so they can be found there. */ val was: Map<String, String> = emptyMap()) {
    fun toJson(): String = JSONObject().put("seen", seen).put("words", JSONObject().apply { words.forEach { (k, v) -> put(k, v) } }).put("asked", JSONObject().apply { asked.forEach { (k, v) -> put(k, v) } }).put("was", JSONObject().apply { was.forEach { (k, v) -> put(k, v) } }).toString()

    /** For [WordFiller]: the words by the variable that holds them, and the game's names they replace. */
    fun vars(): Map<String, String> = words + words.mapNotNull { (k, v) -> was[k]?.takeIf { it.isNotBlank() && it != v }?.let { WordFiller.NAME + it to v } }

    /** A word of the story the player chooses. */
    class Blank(
        val name: String,
        /** What the game asks, when it asks in words. */
        val question: String,
        /** What the game puts there when nothing is typed. */
        val default: String,
        /** The answers on offer, when it is picked from a menu. */
        val options: List<String>,
        /** How many lines say it, and one of them. */
        val uses: Int,
        val sample: String,
        /** The word is somebody's name on screen, not what they are. */
        val isName: Boolean = false,
    )

    companion object {
        /** Evidence of a relationship set before reading: the AI takes it as given, and may find other kinds of ties beside it. */
        const val MARK = "Set before reading"

        fun fromJson(s: String?): StorySetup = runCatching {
            val o = JSONObject(s!!)
            fun map(k: String) = o.optJSONObject(k)?.let { w -> w.keys().asSequence().associateWith { w.optString(it) } }.orEmpty()
            StorySetup(map("words"), o.optBoolean("seen"), map("asked"), map("was"))
        }.getOrDefault(StorySetup())

        /** `[name]` in a line, the engine's own way to put a variable into text. */
        val SLOT = Regex("""\[([A-Za-z_][\w.]*)(?:![a-z]+)?\]""")
        private val INPUT = Regex("""([A-Za-z_][\w.]*)\s*=\s*renpy\.input\s*\(""")
        private val STRING = Regex("""(?:_\(\s*)?(["'])((?:\\.|(?!\1).)*)\1""")
        private val DEFAULT = Regex("""\bdefault\s*=\s*(?:_\(\s*)?(["'])((?:\\.|(?!\1).)*)\1""")
        private val SET = Regex("""^\s*\$?\s*([A-Za-z_][\w.]*)\s*=\s*(?:_\()?\s*(["'])(.*?)\2\s*\)?\s*$""")
        private fun short(n: String) = n.substringAfterLast('.')
        private fun plain(s: String) = s.replace("\\\"", "\"").replace("\\'", "'").replace("\\n", " ").replace(Regex("""\{[^}]*\}"""), "").trim()

        /**
         * The blanks of a story, by how the scripts are built, not by what the words mean: a variable
         * that is said in the text ([SLOT]) and that the player types, picks from a menu, or can only
         * change on a settings screen (it has a starting text and the story itself never sets it).
         */
        fun blanks(scripts: Sequence<ParsedScript>): List<Blank> {
            val uses = HashMap<String, Int>(); val sample = HashMap<String, String>()
            val typed = LinkedHashMap<String, Pair<String, String>>()
            val start = LinkedHashMap<String, String>()
            val picked = LinkedHashMap<String, Pair<String, LinkedHashSet<String>>>()
            val set = HashSet<String>()
            fun text(t: String) = SLOT.findAll(t).map { short(it.groupValues[1]) }.toSet().forEach { v -> uses.merge(v, 1, Int::plus); if ((sample[v]?.length ?: 0) < 25) sample[v] = plain(t).take(160) }
            fun code(n: PythonNode, act: (String, String) -> Unit) = n.source.split(';', '\n').forEach { st -> SET.matchEntire(st)?.let { act(short(it.groupValues[1]), it.groupValues[3]) } }
            for (s in scripts) {
                val top = HashSet<StoryNode>().apply { s.nodes.forEach { if (it is PythonNode) add(it) } }
                StoryNodes.walk(s.nodes) { n ->
                    when (n) {
                        is SayNode -> text(n.rawText)
                        is ChoiceNode -> text(n.text)
                        is PythonNode -> {
                            INPUT.findAll(n.source).forEach { m ->
                                val rest = n.source.substring(m.range.last + 1)
                                val q = STRING.find(rest)?.takeIf { rest.substring(0, it.range.first).isBlank() || rest.substring(0, it.range.first).trim() == "prompt=" }?.groupValues?.get(2).orEmpty()
                                typed.putIfAbsent(short(m.groupValues[1]), plain(q) to plain(DEFAULT.find(rest)?.groupValues?.get(2).orEmpty()))
                            }
                            code(n) { k, v -> if (n in top) start.putIfAbsent(k, v) else set += k }
                        }
                        is MenuNode -> {
                            // the same variable given another text by at least two options of one menu
                            val by = HashMap<String, LinkedHashSet<String>>(); val inOptions = HashMap<String, Int>()
                            for (c in n.choices) {
                                val here = HashSet<String>()
                                StoryNodes.walk(c.body) { x -> if (x is PythonNode) code(x) { k, v -> if (v.isNotBlank()) { by.getOrPut(k) { LinkedHashSet() } += v; here += k } } }
                                here.forEach { inOptions.merge(it, 1, Int::plus) }
                            }
                            by.filter { (k, v) -> v.size >= 2 && (inOptions[k] ?: 0) >= 2 }.forEach { (k, v) -> picked.putIfAbsent(k, plain(n.caption?.rawText.orEmpty()) to v) }
                        }
                        else -> Unit
                    }
                }
            }
            val names = LinkedHashSet<String>().apply {
                addAll(typed.keys); addAll(picked.keys)
                addAll(start.filter { (k, v) -> k !in set && v.isNotBlank() && v.length <= 40 && v.any { it.isLetter() } && '/' !in v && '[' !in v }.keys)
            }
            return names.filter { (uses[it] ?: 0) > 0 }.map { k ->
                val def = typed[k]?.second?.ifEmpty { null } ?: start[k]?.let(::plain)?.ifEmpty { null } ?: picked[k]?.second?.first().orEmpty()
                Blank(k, typed[k]?.first?.ifEmpty { null } ?: picked[k]?.first.orEmpty(), def, picked[k]?.second?.toList().orEmpty(), uses.getValue(k), sample[k].orEmpty())
            }.sortedWith(compareBy({ it.name !in typed && it.name !in picked }, { -it.uses })).take(MAX)
        }

        private val ACTOR = Regex("""\\N\[(\d+)\]""", RegexOption.IGNORE_CASE)
        private val RM_SET = Regex("""^\s*(?:\[([^\[\]]+)\]|(variable #\d+)|(.{1,60}?)\.(?:name|setName\())\s*=?\s*["'](.*?)["']\s*\)?;?\s*$""")

        /**
         * The same for RPG Maker, where names of actors do the work of such variables: a line says
         * `\N[3]` and the game (or the player) changes what actor 3 is called. [also]: words to list
         * even when no line shows them that way. Keys are `actor:3` and the names of variables.
         */
        fun actorBlanks(scripts: Sequence<ParsedScript>, also: Set<String>): List<Blank> {
            val uses = HashMap<String, Int>(); val sample = HashMap<String, String>(); val names = LinkedHashMap<String, String>()
            val picked = LinkedHashMap<String, Pair<String, LinkedHashSet<String>>>()
            fun met(k: String, t: String) { uses.merge(k, 1, Int::plus); if ((sample[k]?.length ?: 0) < 25) sample[k] = t.replace('\n', ' ').take(160) }
            val slot = Regex("""\[([^\[\]]{1,60})\]|(variable #\d+)""")
            fun key(m: MatchResult) = m.groupValues[1].ifEmpty { m.groupValues[2] }.ifEmpty { "=" + m.groupValues[3] }
            for (s in scripts) {
                s.characters.forEach { c -> c.name?.let { if (c.id.startsWith("actor:")) names.putIfAbsent(c.id, it) } }
                StoryNodes.walk(s.nodes) { n ->
                    when (n) {
                        is SayNode -> {
                            ACTOR.findAll(n.rawText).map { "actor:" + it.groupValues[1] }.toSet().forEach { met(it, n.text) }
                            slot.findAll(n.text).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toSet().forEach { met(it, n.text) }
                        }
                        is MenuNode -> {
                            val by = HashMap<String, LinkedHashSet<String>>()
                            for (c in n.choices) StoryNodes.walk(c.body) { x -> if (x is PythonNode) x.source.split("; ", "\n").forEach { st -> RM_SET.matchEntire(st)?.let { m -> if (m.groupValues[4].isNotBlank()) by.getOrPut(key(m)) { LinkedHashSet() } += m.groupValues[4] } } }
                            by.filter { it.value.size >= 2 }.forEach { (k, v) -> picked.putIfAbsent(k, plain(n.caption?.text.orEmpty()) to v) }
                        }
                        else -> Unit
                    }
                }
            }
            // `Harold.name = "..."` tells the actor by the name the game starts with
            val choice = picked.entries.mapNotNull { (k, v) -> (if (k.startsWith("=")) names.entries.singleOrNull { it.value == k.drop(1) }?.key else k)?.let { it to v } }.toMap()
            val keys = (uses.keys.filter { it.startsWith("actor:") && !names[it].isNullOrBlank() } + choice.keys.filter { it in uses } + also.filter { it.startsWith("actor:") || it in uses }).toSet()
            return keys.map { k ->
                val c = choice[k]
                Blank(k, c?.first.orEmpty(), names[k] ?: c?.second?.first().orEmpty(), c?.second?.toList().orEmpty(), uses[k] ?: 0, sample[k].orEmpty(), k.startsWith("actor:") && c == null)
            }.sortedWith(compareBy({ it.name !in also }, { it.isName }, { -it.uses })).take(MAX)
        }

        /** Starting texts of variables (`default mia_rel = "landlady"`), for lines that say them. */
        fun starts(scripts: Sequence<ParsedScript>): Map<String, String> {
            val out = HashMap<String, String>()
            for (s in scripts) for (n in s.nodes) if (n is PythonNode) SET.matchEntire(n.source)?.let { m -> m.groupValues[3].takeIf { it.isNotBlank() && it.length <= 40 }?.let { out.putIfAbsent(short(m.groupValues[1]), it) } }
            return out
        }

        private const val MAX = 40
    }
}
