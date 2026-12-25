package com.storyanalyser.parser.renpy

import com.storyanalyser.core.model.ProfileNode

/**
 * Finds descriptions of people in Python code — codex / encyclopedia / wiki / journal / phone
 * contact entries, bio objects, dict literals — without knowing the game's framework.
 *
 * An entry is recognised by its shape: a call (or dict) with a short title-like string and at least
 * one sentence-like description, e.g.
 * ```
 * add_codex_entry(Codex, _("Characters"), _("Calista Szuzume"), [_("Commander Calista ... mother of Céline and Kit.")], "images/codex/Calista.webp")
 * EncEntry(parent=enc, name="Lisa", subject="People", text=["Lisa lives next door..."], image="lisa.png")
 * contacts.append({"name": "Mia", "bio": "Your best friend since kindergarten."})
 * define lisa_info = Bio("Lisa", "Your stepsister. Studies law.")
 * update_entry(codex_lisa, None, ["Lisa is now your girlfriend."])
 * ```
 * Inside a code block, `if cond:` / `else:` guards are recorded so content patches can be applied.
 */
object ProfileExtractor {

    private val FIELD = Regex("""(?<![A-Za-z])(?:VariableInputValue\(\s*|FieldInputValue\(\s*\w+\s*,\s*)["']([\w.]+)["']""")
    private val FIELD_BY_NAME = Regex("""(?<![A-Za-z])VariableInputValue\(\s*[A-Za-z_]""")
    private val LABELLED = Regex("""\(\s*_?\(?\s*(["'])((?:\\.|(?!\1).){1,80})\1\s*\)?\s*,\s*(["'])([A-Za-z_]\w*)\3\s*\)""")

    /** Variables typed into a field in [code], a line of a screen. */
    fun fields(code: String): List<String> = FIELD.findAll(code).map { it.groupValues[1].substringAfterLast('.') }.toList()
    /** True when a screen's fields get their variables from a list (`for label, var in FIELDS`). */
    fun fieldsFromList(code: String) = FIELD_BY_NAME.containsMatchIn(code)
    /** `("Laura is my ", "laura_rel")` in such a list: what stands before the field, and its variable. */
    fun labelled(code: String): List<Pair<String, String>> = LABELLED.findAll(code).map { it.groupValues[2] to it.groupValues[4] }.toList()
    /** A field on a screen, written as the statement that asks the same. */
    fun ask(label: String, variable: String, line: Int) = com.storyanalyser.core.model.PythonNode(line, "$variable = renpy.input(\"${label.replace("\\n", " ").replace("\\", "").replace("\"", "'").replace('\n', ' ').trimEnd()}\")")

    private val TEXT_VALUE = Regex("""^(?:_\(\s*)?(["'])(?:\\.|(?!\1).){0,60}\1\s*\)?$""")
    /** `default mia_rel = "landlady"`: a variable's starting text, kept as the statement it is. */
    fun startingText(id: String, value: String, line: Int): List<com.storyanalyser.core.model.StoryNode> =
        if (TEXT_VALUE.matches(value.trim())) listOf(com.storyanalyser.core.model.PythonNode(line, "$id = ${value.trim()}")) else emptyList()

    private val NAME_KW = setOf("name", "title", "char", "character", "who", "person", "label", "fullname", "full_name", "display_name")
    private val CATEGORY_KW = setOf("subject", "category", "cat", "section", "group", "tab", "type", "kind", "folder")
    private val TEXT_KW = setOf("text", "texts", "content", "contents", "desc", "description", "bio", "biography", "info", "body",
        "entry", "details", "profile", "notes", "note", "summary", "about", "lore", "pages")
    private val IMAGE_KW = setOf("image", "img", "picture", "pic", "portrait", "icon", "photo", "avatar", "thumb", "thumbnail")
    private val IMAGE_EXT = Regex("""(?i)\.(png|jpe?g|webp|gif|bmp|avif)$""")
    private const val MAX_SOURCE = 400_000
    private const val MAX_ENTRIES = 2_000

    fun scan(source: String, baseLine: Int): List<ProfileNode> {
        if (source.length > MAX_SOURCE) return emptyList()
        if (!source.contains('"') && !source.contains('\'')) return emptyList()
        val guards = guardsByLine(source)
        val out = ArrayList<ProfileNode>()
        var i = 0
        val n = source.length
        while (i < n && out.size < MAX_ENTRIES) {
            val c = source[i]
            if (c == '#') { i = source.indexOf('\n', i).let { if (it < 0) n else it }; continue }
            if (c == '"' || c == '\'') { i = skipString(source, i); continue }
            if (c == '(' || c == '{') {
                val end = matching(source, i)
                if (end > i) {
                    val callee = if (c == '(') calleeBefore(source, i) else null
                    if (c == '{' || (callee != null && callee !in SKIP_CALLEES)) {
                        entry(source, i, end, callee, c == '{', baseLine, guards)?.let { out += it }
                    }
                }
            }
            i++
        }
        return out
    }

    private val SKIP_CALLEES = setOf("_", "__", "renpy.notify", "print", "len", "str", "int", "float", "renpy.say", "narrator", "Text", "renpy.input")

    private fun entry(src: String, open: Int, close: Int, callee: String?, isDict: Boolean, baseLine: Int, guards: Map<Int, String>): ProfileNode? {
        val args = splitTop(src.substring(open + 1, close))
        if (args.isEmpty() || args.size > 12) return null
        var name: String? = null; var category: String? = null; var image: String? = null; var targetVar: String? = null
        val texts = ArrayList<String>()
        val shorts = ArrayList<String>()
        var firstPositionalIdent: String? = null
        var sawText = false
        for ((idx, raw) in args.withIndex()) {
            val a = raw.trim()
            val (key, value) = if (isDict) {
                val k = a.substringBefore(':', "").trim().let { stringValue(it) ?: it }
                k.lowercase() to a.substringAfter(':', "").trim()
            } else {
                val m = Regex("""^([A-Za-z_]\w*)\s*=(?!=)\s*(.*)$""", RegexOption.DOT_MATCHES_ALL).find(a)
                if (m != null) m.groupValues[1].lowercase() to m.groupValues[2] else null to a
            }
            val strings = stringsOf(value)
            when {
                key != null && key in NAME_KW -> name = strings.firstOrNull() ?: name
                key != null && key in CATEGORY_KW -> category = strings.firstOrNull() ?: category
                key != null && key in IMAGE_KW -> image = strings.firstOrNull { IMAGE_EXT.containsMatchIn(it) || '/' in it } ?: strings.firstOrNull() ?: image
                key != null && key in TEXT_KW -> { texts += strings.filter { it.isNotBlank() }; sawText = true }
                key != null -> Unit
                else -> {
                    if (idx == 0 && Regex("""^[A-Za-z_][\w.]*$""").matches(value)) firstPositionalIdent = value
                    for (s in strings) {
                        when {
                            IMAGE_EXT.containsMatchIn(s) -> image = image ?: s
                            !sawText && isTitle(s) -> shorts += s
                            isLongText(s) -> { texts += s; sawText = true }
                        }
                    }
                }
            }
        }
        if (texts.none { isLongText(it) }) return null
        if (name == null && shorts.isNotEmpty()) {
            name = shorts.last()
            if (category == null && shorts.size >= 2) category = shorts[shorts.size - 2]
        }
        // An update of an entry held in a variable: update_entry(codex_lisa, None, [...]) — a name given
        // there is a rename of that entry, which keeps its section.
        targetVar = firstPositionalIdent?.takeIf { callee != null && !it[0].isUpperCase() && it != "None" && it != "self" }
        if (name == null && targetVar == null) return null
        val before = src.substring(lineStart(src, open), open).trimEnd().removeSuffix(callee ?: "").trimEnd()
        val assigned = Regex("""([A-Za-z_][\w.]*)\s*=$""").find(before)?.groupValues?.get(1)
        val line = src.substring(0, open).count { it == '\n' }
        return ProfileNode(
            baseLine + line, name?.let(RenPyText::display), category?.let(RenPyText::display),
            texts.map(RenPyText::display), image, assignedTo = assigned?.substringAfterLast('.'),
            targetVar = targetVar?.substringAfterLast('.'), guard = guards[line],
        )
    }

    /**
     * "Calista Szuzume", "Dr. Moora", "His Eternal Holy Light That Graces..." — a title, not a
     * sentence: no closing full stop, and (for longer ones) Title Case.
     */
    private fun isTitle(s: String): Boolean {
        val t = s.trim()
        if (t.isEmpty() || t.length > 100 || (t.endsWith('.') && t.count { it == ' ' } > 1) || t.endsWith('!') || t.endsWith('?')) return false
        if (!(t.first().isLetter() && t.first().isUpperCase()) && !t.startsWith("[")) return false
        val words = t.split(Regex("""\s+"""))
        if (words.size <= 4) return true
        if (words.size > 14) return false
        val caps = words.count { w -> w.first().isUpperCase() || w.first() == '[' }
        return caps >= words.size * 0.6
    }

    private fun isLongText(s: String): Boolean = s.length >= 30 && s.trim().count { it == ' ' } >= 4

    /**
     * Strings an argument value directly holds: `"x"`, `_("x")`, `__("x")`, or a list/tuple of those.
     * Nested calls and dicts are entries of their own and are not looked into here.
     */
    private fun stringsOf(value: String): List<String> {
        val v = value.trim()
        if (v.isEmpty()) return emptyList()
        if ((v.startsWith("[") && v.endsWith("]")) || (v.startsWith("(") && v.endsWith(")"))) {
            return splitTop(v.substring(1, v.length - 1)).flatMap { stringsOf(it) }
        }
        Regex("""^_{1,2}\(\s*(.*?)\s*\)$""", RegexOption.DOT_MATCHES_ALL).find(v)?.let { return stringsOf(it.groupValues[1]) }
        if (v.first() == '"' || v.first() == '\'' ) {
            // adjacent literals concatenate: "a" "b"
            val parts = ArrayList<String>()
            var i = 0
            while (i < v.length) {
                if (v[i] == '"' || v[i] == '\'') { val e = skipString(v, i); stringValue(v.substring(i, e))?.let { parts += it }; i = e } else i++
            }
            return listOf(parts.joinToString(""))
        }
        return emptyList()
    }

    /** The value of a Python string literal (handles triple quotes and simple escapes). */
    private fun stringValue(lit: String): String? {
        val t = lit.trim()
        val q = when {
            t.startsWith("\"\"\"") || t.startsWith("'''") -> t.substring(0, 3)
            t.startsWith("\"") || t.startsWith("'") -> t.substring(0, 1)
            else -> return null
        }
        if (!t.endsWith(q) || t.length < 2 * q.length) return null
        val body = t.substring(q.length, t.length - q.length)
        return body.replace("\\n", "\n").replace("\\\"", "\"").replace("\\'", "'").replace("\\\\", "\\")
    }

    private fun skipString(s: String, start: Int): Int {
        val q = s[start]
        val triple = s.startsWith("$q$q$q", start)
        var i = start + if (triple) 3 else 1
        while (i < s.length) {
            val c = s[i]
            if (c == '\\') { i += 2; continue }
            if (triple) { if (s.startsWith("$q$q$q", i)) return i + 3 }
            else if (c == q) return i + 1
            else if (c == '\n') return i // unterminated: stop at line end
            i++
        }
        return s.length
    }

    /** Index of the bracket closing the one at [open], or -1. */
    private fun matching(s: String, open: Int): Int {
        var depth = 0
        var i = open
        while (i < s.length) {
            when (s[i]) {
                '"', '\'' -> { i = skipString(s, i); continue }
                '#' -> { i = s.indexOf('\n', i).let { if (it < 0) s.length else it }; continue }
                '(', '[', '{' -> depth++
                ')', ']', '}' -> { depth--; if (depth == 0) return i }
            }
            i++
        }
        return -1
    }

    private fun splitTop(s: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0; var start = 0; var i = 0
        while (i < s.length) {
            when (s[i]) {
                '"', '\'' -> { i = skipString(s, i); continue }
                '(', '[', '{' -> depth++
                ')', ']', '}' -> depth--
                ',' -> if (depth == 0) { out += s.substring(start, i); start = i + 1 }
            }
            i++
        }
        if (s.substring(start).isNotBlank()) out += s.substring(start)
        return out
    }

    private fun calleeBefore(s: String, open: Int): String? {
        var j = open - 1
        while (j >= 0 && s[j] == ' ') j--
        val end = j + 1
        while (j >= 0 && (s[j].isLetterOrDigit() || s[j] == '_' || s[j] == '.')) j--
        val name = s.substring(j + 1, end)
        return name.takeIf { it.isNotEmpty() && !it[0].isDigit() }
    }

    private fun lineStart(s: String, at: Int): Int = s.lastIndexOf('\n', at - 1) + 1

    /**
     * For each line, the innermost `if`/`elif`/`else` condition it sits under ("not (c)" for else),
     * so `if game.is_special: add(...) else: add(...)` can follow content patches.
     */
    private fun guardsByLine(src: String): Map<Int, String> {
        val out = HashMap<Int, String>()
        data class Frame(val indent: Int, val cond: String)
        val stack = ArrayList<Frame>()
        var lastIfCond: String? = null
        var lastIfIndent = -1
        src.lines().forEachIndexed { ln, line ->
            if (line.isBlank() || line.trimStart().startsWith("#")) return@forEachIndexed
            val indent = line.length - line.trimStart().length
            while (stack.isNotEmpty() && indent <= stack.last().indent) stack.removeAt(stack.lastIndex)
            stack.lastOrNull()?.let { out[ln] = it.cond }
            val t = line.trim()
            val m = Regex("""^(if|elif)\s+(.+):\s*$""").find(t)
            when {
                m != null -> {
                    val cond = m.groupValues[2].trim()
                    val full = if (m.groupValues[1] == "elif" && lastIfCond != null && indent == lastIfIndent) "not ($lastIfCond) and ($cond)" else cond
                    if (m.groupValues[1] == "if") { lastIfCond = cond; lastIfIndent = indent }
                    stack += Frame(indent, full)
                }
                t == "else:" && lastIfCond != null && indent == lastIfIndent -> stack += Frame(indent, "not ($lastIfCond)")
            }
        }
        return out
    }
}
