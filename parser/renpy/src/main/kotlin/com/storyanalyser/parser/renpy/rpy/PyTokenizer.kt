package com.storyanalyser.parser.renpy.rpy

import com.storyanalyser.parser.renpy.RenPyText

enum class TokType { NAME, STRING, NUMBER, OP, NEWLINE }

/**
 * @property start offset of the token in the source text (for slicing raw expressions)
 * @property value processed string value for [TokType.STRING], the token text otherwise
 * @property line 0-based line offset inside a multi-line source
 */
data class Token(
    val type: TokType,
    val text: String,
    val value: String,
    val start: Int,
    val end: Int,
    val line: Int = 0,
) {
    fun isName(n: String) = type == TokType.NAME && text == n
    fun isOp(o: String) = type == TokType.OP && text == o
}

/**
 * Small, forgiving tokenizer for Ren'Py statement lines and embedded Python.
 * It never throws: malformed input yields best-effort tokens.
 *
 * In [multiline] mode, newlines outside brackets produce [TokType.NEWLINE] tokens and `#` comments
 * are skipped (used to scan `python:` blocks). Single-line mode treats newlines as whitespace.
 */
object PyTokenizer {
    private val threeCharOps = setOf("**=", "//=", ">>=", "<<=", "...")
    private val twoCharOps = setOf(
        "==", "!=", "<=", ">=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "**", "//", "<<", ">>", "->", ":=",
    )

    fun tokenize(src: String, multiline: Boolean = false): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        var line = 0
        var depth = 0
        val n = src.length
        while (i < n) {
            val c = src[i]
            when {
                c == '\n' -> {
                    if (multiline && depth == 0 && out.isNotEmpty() && out.last().type != TokType.NEWLINE) {
                        out += Token(TokType.NEWLINE, "\n", "\n", i, i + 1, line)
                    }
                    line++; i++
                }
                c == ' ' || c == '\t' || c == '\r' || c == '\u000c' -> i++
                c == '\\' && i + 1 < n && (src[i + 1] == '\n' || src[i + 1] == '\r') -> i += 1 // line continuation
                c == '#' -> while (i < n && src[i] != '\n') i++
                c == '"' || c == '\'' || c == '`' -> {
                    val tok = readString(src, i, "", line)
                    line += src.substring(tok.start, tok.end).count { it == '\n' }
                    out += tok; i = tok.end
                }
                c.isLetter() || c == '_' -> {
                    var j = i + 1
                    while (j < n && (src[j].isLetterOrDigit() || src[j] == '_')) j++
                    val word = src.substring(i, j)
                    if (j < n && (src[j] == '"' || src[j] == '\'' || src[j] == '`') && isStringPrefix(word)) {
                        val tok = readString(src, j, word, line).copy(start = i)
                        line += src.substring(tok.start, tok.end).count { it == '\n' }
                        out += tok; i = tok.end
                    } else {
                        out += Token(TokType.NAME, word, word, i, j, line); i = j
                    }
                }
                c.isDigit() || (c == '.' && i + 1 < n && src[i + 1].isDigit()) -> {
                    var j = i + 1
                    while (j < n && (src[j].isLetterOrDigit() || src[j] == '.' || src[j] == '_' ||
                            ((src[j] == '+' || src[j] == '-') && (src[j - 1] == 'e' || src[j - 1] == 'E')))
                    ) j++
                    out += Token(TokType.NUMBER, src.substring(i, j), src.substring(i, j), i, j, line); i = j
                }
                else -> {
                    val op = when {
                        i + 3 <= n && src.substring(i, i + 3) in threeCharOps -> src.substring(i, i + 3)
                        i + 2 <= n && src.substring(i, i + 2) in twoCharOps -> src.substring(i, i + 2)
                        else -> c.toString()
                    }
                    when (op) {
                        "(", "[", "{" -> depth++
                        ")", "]", "}" -> depth = (depth - 1).coerceAtLeast(0)
                    }
                    out += Token(TokType.OP, op, op, i, i + op.length, line); i += op.length
                }
            }
        }
        return out
    }

    private fun isStringPrefix(w: String): Boolean =
        w.length <= 2 && w.all { it in "rRuUbBfF" } && w.lowercase().let { it.count { c -> c == 'r' } <= 1 }

    /** Reads a string literal whose opening quote is at [q]. Unterminated strings run to the end. */
    private fun readString(src: String, q: Int, prefix: String, line: Int): Token {
        val quote = src[q]
        val triple = q + 2 < src.length && src[q + 1] == quote && src[q + 2] == quote
        val bodyStart = if (triple) q + 3 else q + 1
        val n = src.length
        var j = bodyStart
        // Unterminated literal: the body runs to the end of the input.
        var bodyEnd = n
        var end = n
        while (j < n) {
            val c = src[j]
            if (c == '\\') { j += 2; continue }
            if (c == quote && (!triple || (j + 2 < n && src[j + 1] == quote && src[j + 2] == quote))) {
                bodyEnd = j
                end = if (triple) j + 3 else j + 1
                break
            }
            j++
        }
        val body = src.substring(bodyStart.coerceAtMost(n), bodyEnd.coerceIn(bodyStart.coerceAtMost(n), n))
        val raw = prefix.contains('r', ignoreCase = true)
        val value = RenPyText.processLiteral(body, raw = raw, triple = triple)
        return Token(TokType.STRING, src.substring(q, end), value, q, end, line)
    }
}
