package com.storyanalyser.parser.renpy

import com.storyanalyser.core.model.CharacterDef
import com.storyanalyser.core.model.ChoiceNode
import com.storyanalyser.core.model.IfNode
import com.storyanalyser.core.model.LabelNode
import com.storyanalyser.core.model.MenuNode
import com.storyanalyser.core.model.ParsedScript
import com.storyanalyser.core.model.SayNode
import com.storyanalyser.core.model.StoryNode
import com.storyanalyser.core.model.WhileNode
import com.storyanalyser.parser.renpy.rpy.RpyParser
import com.storyanalyser.parser.renpy.rpyc.PyInstance
import com.storyanalyser.parser.renpy.rpyc.Py
import com.storyanalyser.parser.renpy.rpyc.RpycAstConverter
import java.util.IdentityHashMap

/**
 * One language of a Ren'Py game's `tl/<language>/` translation, applied over the original scripts.
 *
 * Ren'Py translates dialogue with `translate <language> <id>:` blocks, one per original line, and
 * menu choices / names / interface text with `translate <language> strings:` (`old` → `new`).
 * A translated line is matched to its original by, in order:
 * 1. the translation id (compiled `.rpyc` originals keep it on their `Translate` nodes);
 * 2. the `# game/script.rpy:123` comment Ren'Py writes above each block, checked against the
 *    original text commented inside the block when there is one (the script may have changed since);
 * 3. that commented original text alone.
 * Blocks left empty by the translator (`e ""`) keep the original line.
 */
class Translations(val language: String) {
    private class Entry(val says: List<SayNode>, val original: String?)

    private val byId = HashMap<String, Entry>()
    private val byLoc = HashMap<String, Entry>()
    private val byText = HashMap<String, Entry>()
    private val strings = HashMap<String, String>()

    val lineCount: Int get() = byId.size + byLoc.size
    val stringCount: Int get() = strings.size
    val isEmpty: Boolean get() = byId.isEmpty() && byLoc.isEmpty() && byText.isEmpty() && strings.isEmpty()

    /** The folder name and the language named in its `translate` statements can differ ("en" / "english"). */
    private fun accepts(lang: String) = lang.equals(language, ignoreCase = true) || (isEnglish(language) && isEnglish(lang))

    // ---- reading tl files -------------------------------------------------------------------------

    /** Reads a a `.rpy` source under `tl/<language>/` source file. Blocks for other languages are ignored. */
    fun addSource(path: String, text: String) {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var loc: String? = null
        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val t = raw.trim()
            if (raw.isNotEmpty() && !raw[0].isWhitespace()) {
                val lm = LOC.matchEntire(t)
                if (lm != null) { loc = lm.groupValues[1] + ":" + lm.groupValues[2]; i++; continue }
                val m = HEAD.matchEntire(t)
                if (m != null) {
                    val lang = m.groupValues[1]
                    val id = m.groupValues[2]
                    // the block: following lines that are indented or blank
                    val body = ArrayList<String>()
                    var j = i + 1
                    while (j < lines.size && (lines[j].isBlank() || lines[j][0].isWhitespace())) { body += lines[j]; j++ }
                    if (accepts(lang)) when (id) {
                        "strings" -> readStrings(body)
                        "python", "style" -> Unit
                        else -> readBlock(path, id, loc, body)
                    }
                    loc = null
                    i = j
                    continue
                }
                if (t.isNotEmpty() && !t.startsWith("#")) loc = null
            }
            i++
        }
    }

    private fun readBlock(path: String, id: String, loc: String?, body: List<String>) {
        val comments = ArrayList<String>()
        val code = StringBuilder()
        for (l in body) {
            val t = l.trim()
            when {
                t.isEmpty() -> Unit
                t.startsWith("#") -> comments += t.removePrefix("#").trim()
                else -> code.append(t).append('\n')
            }
        }
        val original = comments.asSequence().mapNotNull { firstSay(it) }.firstOrNull()?.rawText
        val isPass = code.trim() == "pass"
        val says = if (isPass) emptyList() else sayNodes(RpyParser(path).parse(code.toString()).nodes)
        put(id, loc, original, says, isPass)
    }

    private fun readStrings(body: List<String>) {
        var old: String? = null
        for (l in body) {
            val t = l.trim()
            when {
                t.startsWith("old ") -> old = literal(t.removePrefix("old "))
                t.startsWith("new ") -> {
                    val new = literal(t.removePrefix("new "))
                    val o = old
                    if (o != null && new != null) putString(o, new)
                    old = null
                }
            }
        }
    }

    /** Reads a compiled a `.rpyc` under `tl/<language>/` (its unpickled statements). */
    fun addCompiled(path: String, statements: List<Any?>) {
        val stack = ArrayDeque<Any?>()
        stack.addAll(statements)
        var guard = 0
        while (stack.isNotEmpty() && guard++ < 2_000_000) {
            val n = stack.removeFirst() as? PyInstance ?: continue
            when (n.cls.name) {
                "Translate" -> {
                    val lang = Py.str(n["language"]) ?: continue
                    if (!accepts(lang)) continue
                    val id = Py.str(n["identifier"]) ?: continue
                    val block = Py.list(n["block"])
                    val isPass = block.all { (it as? PyInstance)?.cls?.name == "Pass" } && block.isNotEmpty()
                    val says = compiledSays(path, block)
                    put(id, null, null, says, isPass)
                    Py.str(n["alternate"])?.takeIf { it.isNotEmpty() && it != id }?.let { alt -> put(alt, null, null, says, isPass) }
                }
                "TranslateSay" -> {
                    val lang = Py.str(n["language"]) ?: continue
                    if (!accepts(lang)) continue
                    val id = Py.str(n["identifier"]) ?: continue
                    val says = listOf(RpycAstConverter(path).sayOf(n))
                    put(id, null, null, says, false)
                    Py.str(n["alternate"])?.takeIf { it.isNotEmpty() && it != id }?.let { alt -> put(alt, null, null, says, false) }
                }
                "TranslateString" -> {
                    val lang = Py.str(n["language"]) ?: continue
                    if (!accepts(lang)) continue
                    val o = Py.str(n["old"]); val nw = Py.str(n["new"])
                    if (o != null && nw != null) putString(o, nw)
                }
                else -> (n["block"] as? List<*>)?.let { stack.addAll(it) }
            }
        }
    }

    /**
     * Dialogue lines of a compiled translation block. Read directly rather than through the
     * converter: inside tl files newer Ren'Py stores them as `TranslateSay` nodes with a language,
     * which the converter (reading the original game) leaves out.
     */
    private fun compiledSays(path: String, block: List<Any?>): List<SayNode> {
        val conv = RpycAstConverter(path)
        val out = ArrayList<SayNode>()
        val stack = ArrayDeque<Any?>(block)
        while (stack.isNotEmpty()) {
            val n = stack.removeFirst() as? PyInstance ?: continue
            when (n.cls.name) {
                "Say", "TranslateSay" -> runCatching { conv.sayOf(n) }.getOrNull()?.let(out::add)
                else -> (n["block"] as? List<*>)?.let { stack.addAll(0, it) }
            }
        }
        return out
    }

    private val used = java.util.concurrent.atomic.AtomicInteger()
    private val seen = java.util.concurrent.atomic.AtomicInteger()

    /** Lines of the game that were looked up / that got a translation (for the scan log). */
    val stats: String get() = "${used.get()} of ${seen.get()} lines translated"

    private fun put(id: String, loc: String?, original: String?, says: List<SayNode>, isPass: Boolean) {
        // an untranslated placeholder (`e ""`) leaves the original line alone
        if (!isPass && says.none { it.text.isNotBlank() }) return
        val e = Entry(says, original)
        byId[id] = e
        loc?.let { byLoc[locKey(it)] = e }
        original?.let { norm(it) }?.takeIf { it.isNotEmpty() }?.let { byText.putIfAbsent(it, e) }
    }

    private fun putString(old: String, new: String) {
        if (new.isBlank()) return
        strings[norm(old)] = new
        strings.putIfAbsent(norm(RenPyText.display(old)), new)
    }

    // ---- applying ---------------------------------------------------------------------------------

    /**
     * Returns [script] with its lines, menu choices and character names in this language.
     * [ids] holds the translation id of lines read from a compiled script.
     */
    fun apply(script: ParsedScript, ids: Map<SayNode, String> = emptyMap()): ParsedScript {
        if (isEmpty) return script
        val file = RenPyPaths.scriptKey(script.path)
        val nodes = tree(script.nodes, file, ids)
        val chars = script.characters.map { c ->
            val n = c.name ?: return@map c
            if (c.isDynamicName) c else string(n)?.let { c.copy(name = RenPyText.display(it)) } ?: c
        }
        return script.copy(nodes = nodes, characters = chars)
    }

    private fun tree(nodes: List<StoryNode>, file: String, ids: Map<SayNode, String>): List<StoryNode> {
        val out = ArrayList<StoryNode>(nodes.size)
        for (n in nodes) when (n) {
            is SayNode -> out += say(n, file, ids)
            is LabelNode -> out += n.copy(body = tree(n.body, file, ids))
            is MenuNode -> out += n.copy(
                caption = n.caption?.let { c -> say(c, file, ids).firstOrNull() as? SayNode },
                choices = n.choices.map { ch ->
                    ch.copy(text = string(ch.text)?.let(RenPyText::display) ?: ch.text, body = tree(ch.body, file, ids))
                },
            )
            is ChoiceNode -> out += n.copy(body = tree(n.body, file, ids))
            is IfNode -> out += n.copy(branches = n.branches.map { b -> b.copy(body = tree(b.body, file, ids)) })
            is WhileNode -> out += n.copy(body = tree(n.body, file, ids))
            // what the game asks the player to type, and texts it keeps in variables
            is com.storyanalyser.core.model.PythonNode -> out += if ("renpy.input" in n.source || TEXT_SET.matches(n.source))
                n.copy(source = LITERAL.replace(n.source) { m -> string(m.groupValues[2])?.let { m.groupValues[1] + it.replace("\\", "\\\\").replace(m.groupValues[1], "\\" + m.groupValues[1]) + m.groupValues[1] } ?: m.value }) else n
            else -> out += n
        }
        return out
    }

    private fun say(s: SayNode, file: String, ids: Map<SayNode, String>): List<StoryNode> {
        seen.incrementAndGet()
        val e = ids[s]?.let { k -> k.split('\u0000').firstNotNullOfOrNull { byId[it] } }
            ?: byLoc["$file:${s.line}"]?.takeIf { it.original == null || same(it.original, s) }
            ?: byText[norm(s.rawText)]
        if (e != null) used.incrementAndGet()
        if (e == null) {
            val str = string(s.rawText) ?: return listOf(s)
            return listOf(s.copy(text = RenPyText.display(str), rawText = str))
        }
        return e.says.map { t ->
            if (t.isNarration && !s.isNarration) s.copy(text = t.text, rawText = t.rawText)
            else t.copy(line = s.line, kind = if (t.kind == s.kind) t.kind else s.kind)
        }
    }

    private fun same(original: String, s: SayNode) = norm(original) == norm(s.rawText) || norm(original) == norm(s.text)

    private fun string(s: String): String? = strings[norm(s)]

    companion object {
        private val HEAD = Regex("""translate\s+(\w+)\s+([\w.]+)\s*:\s*""")
        private val LOC = Regex("""#\s*(\S+?\.rpym?):(\d+)\s*""")
        private val LITERAL = Regex("""(["'])((?:\\.|(?!\1).)*)\1""")
        private val TEXT_SET = Regex("""^\s*\$?\s*[A-Za-z_][\w.]*\s*=\s*(?:_\(\s*)?(["'])(?:\\.|(?!\1).)*\1\s*\)?\s*$""")
        private val WS = Regex("""\s+""")

        fun norm(s: String): String = WS.replace(s, " ").trim()

        /** "game/Script.rpy:12" → key comparable with [RenPyPaths.scriptKey] of a logical path + line. */
        private fun locKey(loc: String): String {
            val file = loc.substringBeforeLast(':')
            val line = loc.substringAfterLast(':')
            return RenPyPaths.scriptKey(file.replace('\\', '/').trimStart('/')) + ":" + line
        }

        private fun sayNodes(nodes: List<StoryNode>): List<SayNode> {
            val out = ArrayList<SayNode>()
            com.storyanalyser.core.model.StoryNodes.walk(nodes) { if (it is SayNode) out += it }
            return out
        }

        private fun firstSay(code: String): SayNode? =
            runCatching { sayNodes(RpyParser("tl").parse(code).nodes).firstOrNull() }.getOrNull()

        /** The value of a string literal statement argument (`"Yes"`, `_("Yes")`). */
        private fun literal(src: String): String? {
            val toks = runCatching { com.storyanalyser.parser.renpy.rpy.PyTokenizer.tokenize(src) }.getOrNull() ?: return null
            return toks.firstOrNull { it.type == com.storyanalyser.parser.renpy.rpy.TokType.STRING }?.value
        }

        private val ENGLISH = Regex("""(?i)^(english|eng|en)([_\- ].*)?$|english""")

        /** True for folder / language names that mean English ("english", "en_US", "English_patch"...). */
        fun isEnglish(name: String): Boolean = ENGLISH.containsMatchIn(name)
    }
}
