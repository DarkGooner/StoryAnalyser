package com.storyanalyser.parser.rpgmaker.marshal

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

class MarshalException(message: String) : IOException(message)

/**
 * Reader for Ruby's Marshal format 4.8 (RPG Maker XP / VX / VX Ace `.rxdata/.rvdata/.rvdata2`).
 *
 * Values are normalised to the same shapes the JSON reader produces, so one interpreter handles
 * every RPG Maker version:
 * * Ruby objects / structs → `LinkedHashMap<String, Any?>` with instance variables minus the `@`
 *   (`@list` → `list`) and the class name under [CLASS_KEY];
 * * String → Kotlin String (UTF-8, falling back to Shift-JIS for old Japanese games);
 * * Symbol → String, Integer → Long (or BigInteger), Float → Double, Array → ArrayList, Hash → LinkedHashMap;
 * * `_dump` data (Table, Color, Tone) → a map holding only the class name (the bytes are skipped).
 *
 * Nothing is evaluated; class names are just strings.
 */
class MarshalReader(input: InputStream, private val maxDepth: Int = 1000) {
    private val ins = if (input is java.io.BufferedInputStream) input else input.buffered(64 * 1024)
    private val symbols = ArrayList<String>()
    private val objects = ArrayList<Any?>()

    fun read(): Any? {
        val major = u8()
        val minor = u8()
        if (major != 4 || minor > 8) throw MarshalException("Unsupported Marshal version $major.$minor")
        return obj(0)
    }

    private fun obj(depth: Int): Any? {
        if (depth > maxDepth) throw MarshalException("Marshal data nested too deeply")
        return when (val t = u8().toChar()) {
            '0' -> null
            'T' -> true
            'F' -> false
            'i' -> long()
            ':' -> symbolBody()
            ';' -> symbols.getOrNull(long().toInt()) ?: throw MarshalException("Bad symbol link")
            '@' -> {
                val idx = long().toInt()
                if (idx !in objects.indices) throw MarshalException("Bad object link $idx")
                objects[idx]
            }
            'I' -> {
                val v = obj(depth + 1)
                val n = count()
                repeat(n) { symbol(); obj(depth + 1) } // encoding ivars (E / encoding) and others: dropped
                v
            }
            '"' -> register(decodeString(bytes()))
            'f' -> {
                val s = String(bytes(), Charsets.ISO_8859_1)
                register(when (s) { "inf" -> Double.POSITIVE_INFINITY; "-inf" -> Double.NEGATIVE_INFINITY; "nan" -> Double.NaN; else -> s.toDoubleOrNull() ?: 0.0 })
            }
            'l' -> {
                val sign = u8().toChar()
                val shorts = count()
                val raw = readN(checkLen(shorts.toLong() * 2))
                var bi = BigInteger(1, raw.reversedArray())
                if (sign == '-') bi = bi.negate()
                register(if (bi.bitLength() < 64) bi.toLong() else bi)
            }
            '[' -> {
                val n = count()
                val list = ArrayList<Any?>(minOf(n, 4096))
                register(list)
                repeat(n) { list += obj(depth + 1) }
                list
            }
            '{', '}' -> {
                val n = count()
                val map = LinkedHashMap<Any?, Any?>()
                register(map)
                repeat(n) {
                    val k = obj(depth + 1)
                    map[k] = obj(depth + 1)
                }
                if (t == '}') obj(depth + 1) // default value
                map
            }
            'o' -> {
                val cls = symbol()
                val map = LinkedHashMap<String, Any?>()
                map[CLASS_KEY] = cls
                register(map)
                repeat(count()) {
                    val k = symbol().removePrefix("@")
                    map[k] = obj(depth + 1)
                }
                map
            }
            'S' -> {
                val cls = symbol()
                val map = LinkedHashMap<String, Any?>()
                map[CLASS_KEY] = cls
                register(map)
                repeat(count()) { map[symbol()] = obj(depth + 1) }
                map
            }
            'u' -> {
                val cls = symbol()
                val n = checkLen(long())
                skipN(n.toLong()) // Table / Color / Tone payloads are not needed
                register(linkedMapOf<String, Any?>(CLASS_KEY to cls))
            }
            'U' -> {
                val cls = symbol()
                val map = LinkedHashMap<String, Any?>()
                map[CLASS_KEY] = cls
                register(map)
                map[DATA_KEY] = obj(depth + 1)
                map
            }
            'C' -> { symbol(); obj(depth + 1) }
            'e' -> { symbol(); obj(depth + 1) }
            '/' -> {
                val src = decodeString(bytes())
                u8() // options
                register(src)
            }
            'c', 'm', 'M' -> register(String(bytes(), Charsets.UTF_8))
            'd' -> throw MarshalException("Marshal 'data' objects are not supported")
            else -> throw MarshalException("Unknown Marshal type '${t}' (0x${t.code.toString(16)})")
        }
    }

    private fun register(v: Any?): Any? { objects += v; return v }

    private fun symbol(): String = when (val t = u8().toChar()) {
        ':' -> symbolBody()
        ';' -> symbols.getOrNull(long().toInt()) ?: throw MarshalException("Bad symbol link")
        'I' -> { // symbol with encoding ivar
            val s = symbol()
            repeat(count()) { symbol(); obj(1) }
            s
        }
        else -> throw MarshalException("Expected symbol, found '$t'")
    }

    private fun symbolBody(): String {
        val s = String(bytes(), Charsets.UTF_8)
        symbols += s
        return s
    }

    private fun count(): Int {
        val n = long()
        if (n < 0 || n > 50_000_000) throw MarshalException("Bad element count $n")
        return n.toInt()
    }

    /** Marshal's packed integer encoding. */
    private fun long(): Long {
        val c = u8().toByte().toInt()
        if (c == 0) return 0
        if (c > 4) return (c - 5).toLong()
        if (c < -4) return (c + 5).toLong()
        if (c > 0) {
            var x = 0L
            for (i in 0 until c) x = x or (u8().toLong() shl (8 * i))
            return x
        }
        val n = -c
        var x = -1L
        for (i in 0 until n) {
            x = x and (0xFFL shl (8 * i)).inv()
            x = x or (u8().toLong() shl (8 * i))
        }
        return x
    }

    private fun bytes(): ByteArray = readN(checkLen(long()))

    private fun checkLen(n: Long): Int {
        if (n < 0 || n > MAX_BYTES) throw MarshalException("Length $n out of range")
        return n.toInt()
    }

    private fun u8(): Int {
        val b = ins.read()
        if (b < 0) throw EOFException("Truncated Marshal data")
        return b
    }

    private fun readN(n: Int): ByteArray {
        val out = ByteArray(n)
        var done = 0
        while (done < n) {
            val r = ins.read(out, done, n - done)
            if (r < 0) throw EOFException("Truncated Marshal data")
            done += r
        }
        return out
    }

    private fun skipN(n: Long) {
        var left = n
        while (left > 0) {
            val s = ins.skip(left)
            if (s <= 0) { if (ins.read() < 0) throw EOFException("Truncated Marshal data"); left-- } else left -= s
        }
    }

    companion object {
        const val CLASS_KEY = "__class"
        const val DATA_KEY = "__data"
        private const val MAX_BYTES = 256L * 1024 * 1024
        private val shiftJis: Charset? = runCatching { Charset.forName("windows-31j") }.getOrNull()

        fun decodeString(b: ByteArray): String {
            strict(b, Charsets.UTF_8)?.let { return it }
            shiftJis?.let { cs -> strict(b, cs)?.let { return it } }
            return String(b, Charsets.ISO_8859_1)
        }

        private fun strict(b: ByteArray, cs: Charset): String? = try {
            cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(b)).toString()
        } catch (e: CharacterCodingException) {
            null
        }
    }
}
