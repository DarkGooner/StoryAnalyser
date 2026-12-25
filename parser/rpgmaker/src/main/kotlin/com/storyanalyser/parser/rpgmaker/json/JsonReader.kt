package com.storyanalyser.parser.rpgmaker.json

import java.io.IOException
import java.io.Reader

class JsonException(message: String) : IOException(message)

/**
 * Small streaming JSON reader producing plain Kotlin values:
 * object → LinkedHashMap<String, Any?>, array → ArrayList, number → Long or Double,
 * string → String, true/false → Boolean, null → null.
 *
 * Values under keys in [skipKeys] are scanned but not materialised (`null` is stored instead).
 * RPG Maker maps keep megabytes of tile data in `"data"`; skipping it keeps memory flat.
 */
class JsonReader(
    private val reader: Reader,
    private val skipKeys: Set<String> = emptySet(),
    private val maxDepth: Int = 512,
) {
    private val buf = CharArray(64 * 1024)
    private var len = 0
    private var pos = 0
    private var peeked = -2

    fun read(): Any? {
        val v = value(0, materialize = true)
        skipWs()
        if (peek() != -1) throw JsonException("Trailing data after JSON value")
        return v
    }

    private fun fill(): Boolean {
        len = reader.read(buf, 0, buf.size)
        pos = 0
        return len > 0
    }

    private fun peek(): Int {
        if (pos >= len && !fill()) return -1
        return buf[pos].code
    }

    private fun next(): Int {
        if (pos >= len && !fill()) return -1
        return buf[pos++].code
    }

    private fun skipWs() {
        while (true) {
            val c = peek()
            if (c == ' '.code || c == '\n'.code || c == '\r'.code || c == '\t'.code || c == 0xFEFF) pos++ else return
        }
    }

    private fun expect(ch: Char) {
        skipWs()
        val c = next()
        if (c != ch.code) throw JsonException("Expected '$ch' but found ${if (c < 0) "EOF" else "'${c.toChar()}'"}")
    }

    private fun value(depth: Int, materialize: Boolean): Any? {
        if (depth > maxDepth) throw JsonException("JSON nested too deeply")
        skipWs()
        return when (val c = peek()) {
            '{'.code -> obj(depth, materialize)
            '['.code -> arr(depth, materialize)
            '"'.code -> str(materialize)
            't'.code -> { word("true"); true }
            'f'.code -> { word("false"); false }
            'n'.code -> { word("null"); null }
            -1 -> throw JsonException("Unexpected end of JSON")
            else -> if (c == '-'.code || c in '0'.code..'9'.code) num(materialize) else throw JsonException("Unexpected '${c.toChar()}'")
        }
    }

    private fun word(w: String) {
        for (ch in w) if (next() != ch.code) throw JsonException("Bad literal, expected $w")
    }

    private fun obj(depth: Int, materialize: Boolean): Any? {
        next() // {
        val map = if (materialize) LinkedHashMap<String, Any?>() else null
        skipWs()
        if (peek() == '}'.code) { pos++; return map }
        while (true) {
            skipWs()
            if (peek() != '"'.code) throw JsonException("Expected object key")
            val key = str(true) as String
            expect(':')
            val keep = materialize && key !in skipKeys
            val v = value(depth + 1, keep)
            map?.put(key, if (keep) v else null)
            skipWs()
            when (next()) {
                ','.code -> continue
                '}'.code -> return map
                else -> throw JsonException("Expected ',' or '}' in object")
            }
        }
    }

    private fun arr(depth: Int, materialize: Boolean): Any? {
        next() // [
        val list = if (materialize) ArrayList<Any?>() else null
        skipWs()
        if (peek() == ']'.code) { pos++; return list }
        while (true) {
            val v = value(depth + 1, materialize)
            list?.add(v)
            skipWs()
            when (next()) {
                ','.code -> continue
                ']'.code -> return list
                else -> throw JsonException("Expected ',' or ']' in array")
            }
        }
    }

    private fun str(materialize: Boolean): Any? {
        next() // opening quote
        val sb = if (materialize) StringBuilder() else null
        while (true) {
            val c = next()
            when (c) {
                -1 -> throw JsonException("Unterminated string")
                '"'.code -> return sb?.toString()
                '\\'.code -> {
                    val e = next()
                    val ch = when (e) {
                        'n'.code -> '\n'; 't'.code -> '\t'; 'r'.code -> '\r'; 'b'.code -> '\b'; 'f'.code -> '\u000c'
                        'u'.code -> {
                            var v = 0
                            repeat(4) {
                                val h = next()
                                val d = Character.digit(h, 16)
                                if (d < 0) throw JsonException("Bad \\u escape")
                                v = v * 16 + d
                            }
                            v.toChar()
                        }
                        -1 -> throw JsonException("Unterminated escape")
                        else -> e.toChar()
                    }
                    sb?.append(ch)
                }
                else -> sb?.append(c.toChar())
            }
        }
    }

    private fun num(materialize: Boolean): Any? {
        val sb = StringBuilder()
        while (true) {
            val c = peek()
            if (c == -1) break
            val ch = c.toChar()
            if (ch.isDigit() || ch == '-' || ch == '+' || ch == '.' || ch == 'e' || ch == 'E') { sb.append(ch); pos++ } else break
        }
        if (!materialize) return null
        val s = sb.toString()
        return s.toLongOrNull() ?: s.toDoubleOrNull() ?: throw JsonException("Bad number '$s'")
    }

    companion object {
        fun parse(text: String, skipKeys: Set<String> = emptySet()): Any? = JsonReader(text.reader(), skipKeys).read()
    }
}
