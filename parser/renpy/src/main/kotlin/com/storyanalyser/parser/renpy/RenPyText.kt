package com.storyanalyser.parser.renpy

/** Ren'Py string literal and text-tag handling. */
object RenPyText {
    private val wsRun = Regex("[ \\t\\r\\n]+")
    private val paragraphBreak = Regex("[ \\t\\r]*\\n[ \\t\\r]*\\n[ \\t\\r\\n]*")
    private val lineBreak = Regex("[ \\t\\r]*\\n[ \\t\\r]*")

    /**
     * Mirrors Ren'Py's lexer: runs of whitespace (including newlines) collapse to one space,
     * then backslash escapes are resolved. `\{`, `\[` and `\%` become doubled forms, which
     * [display] later turns into the literal character.
     * Triple-quoted strings keep blank-line paragraph breaks as newlines.
     */
    fun processLiteral(body: String, raw: Boolean = false, triple: Boolean = false): String {
        if (raw) return body
        val collapsed = if (triple) {
            body.trim('\n', '\r').replace(paragraphBreak, "\u0000").replace(lineBreak, " ")
                .replace(wsRun, " ").replace('\u0000', '\n')
        } else {
            body.replace(wsRun, " ")
        }
        if (collapsed.indexOf('\\') < 0) return collapsed
        val sb = StringBuilder(collapsed.length)
        var i = 0
        while (i < collapsed.length) {
            val c = collapsed[i]
            if (c != '\\' || i + 1 >= collapsed.length) { sb.append(c); i++; continue }
            val e = collapsed[i + 1]
            i += 2
            when (e) {
                'n' -> sb.append('\n')
                't' -> sb.append('\t')
                '{' -> sb.append("{{")
                '[' -> sb.append("[[")
                '%' -> sb.append("%%")
                'u' -> {
                    var j = i
                    while (j < collapsed.length && j < i + 4 && collapsed[j].isHexDigit()) j++
                    if (j > i) { sb.append(collapsed.substring(i, j).toInt(16).toChar()); i = j } else sb.append('u')
                }
                else -> sb.append(e)
            }
        }
        return sb.toString()
    }

    /**
     * Display form of dialogue text: text tags removed (`{b}`, `{w}`, `{color=..}`...),
     * `{p}` becomes a line break, `{{`/`[[` become literal braces. `[var]` interpolations are kept.
     */
    fun display(s: String): String {
        if (s.indexOf('{') < 0 && s.indexOf('[') < 0 && s.indexOf('%') < 0) return s.trim()
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '{' && i + 1 < s.length && s[i + 1] == '{' -> { sb.append('{'); i += 2 }
                c == '[' && i + 1 < s.length && s[i + 1] == '[' -> { sb.append('['); i += 2 }
                c == '%' && i + 1 < s.length && s[i + 1] == '%' -> { sb.append('%'); i += 2 }
                c == '{' -> {
                    val close = s.indexOf('}', i + 1)
                    if (close < 0) { sb.append(s, i, s.length); i = s.length } else {
                        val tag = s.substring(i + 1, close)
                        if (tag == "p" || tag.startsWith("p=")) sb.append('\n')
                        i = close + 1
                    }
                }
                else -> { sb.append(c); i++ }
            }
        }
        return sb.toString().trim()
    }

    private fun Char.isHexDigit() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}
