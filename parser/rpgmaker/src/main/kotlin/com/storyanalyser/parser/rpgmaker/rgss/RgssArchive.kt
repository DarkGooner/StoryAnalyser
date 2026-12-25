package com.storyanalyser.parser.rpgmaker.rgss

import com.storyanalyser.core.io.LE
import com.storyanalyser.core.io.RandomAccessSource
import com.storyanalyser.core.io.UnsupportedFormatException
import java.io.InputStream

class RgssEntry(
    /** `/`-separated path, e.g. `Data/Map001.rvdata2`. */
    val path: String,
    val offset: Long,
    val size: Long,
    /** Initial XOR key for the file data. */
    val key: Int,
)

/**
 * RPG Maker encrypted archives:
 * * v1 — `Game.rgssad` (XP) and `Game.rgss2a` (VX): header `RGSSAD\0\1`, entries interleaved with data,
 *   names and sizes XOR-ed with a rolling key starting at 0xDEADCAFE.
 * * v3 — `Game.rgss3a` (VX Ace): header `RGSSAD\0\3`, a seed key, then a separate encrypted index.
 *
 * File data is XOR-ed 4 bytes at a time with a key that advances as `key = key * 7 + 3`.
 * Only headers are read when indexing; data is decrypted on the fly while streaming a member.
 */
class RgssArchive private constructor(
    private val source: RandomAccessSource,
    val version: Int,
    val entries: List<RgssEntry>,
) {
    val byPath: Map<String, RgssEntry> by lazy { entries.associateBy { it.path.lowercase() } }

    fun openStream(entry: RgssEntry): InputStream =
        RgssDecryptingStream(source.openStream(entry.offset, entry.size), entry.key)

    companion object {
        private val MAGIC = "RGSSAD\u0000".toByteArray(Charsets.ISO_8859_1)
        private const val MAX_ENTRIES = 2_000_000
        private const val MAX_NAME = 4096

        fun isRgss(source: RandomAccessSource): Boolean = runCatching {
            source.size >= 8 && source.readBytes(0, 7).contentEquals(MAGIC)
        }.getOrDefault(false)

        fun open(source: RandomAccessSource): RgssArchive {
            if (!isRgss(source)) throw UnsupportedFormatException("Not an RGSS archive")
            return when (val v = source.readBytes(7, 1)[0].toInt()) {
                1 -> RgssArchive(source, 1, readV1(source))
                3 -> RgssArchive(source, 3, readV3(source))
                else -> throw UnsupportedFormatException("Unsupported RGSSAD version $v")
            }
        }

        private fun advance(key: Int): Int = key * 7 + 3

        private fun readV1(src: RandomAccessSource): List<RgssEntry> {
            val out = ArrayList<RgssEntry>()
            var key = 0xDEADCAFE.toInt()
            var pos = 8L
            val word = ByteArray(4)
            while (pos + 4 <= src.size && out.size < MAX_ENTRIES) {
                src.readFully(pos, word); pos += 4
                val nameLen = LE.i32(word, 0) xor key
                key = advance(key)
                if (nameLen <= 0 || nameLen > MAX_NAME || pos + nameLen > src.size) {
                    throw UnsupportedFormatException("Corrupt RGSSAD index at ${pos - 4}")
                }
                val name = src.readBytes(pos, nameLen); pos += nameLen
                for (i in name.indices) {
                    name[i] = (name[i].toInt() xor (key and 0xFF)).toByte()
                    key = advance(key)
                }
                if (pos + 4 > src.size) break
                src.readFully(pos, word); pos += 4
                val size = (LE.i32(word, 0) xor key).toLong() and 0xFFFFFFFFL
                key = advance(key)
                if (pos + size > src.size) throw UnsupportedFormatException("RGSSAD entry exceeds archive size")
                out += RgssEntry(normalize(name), pos, size, key)
                pos += size
            }
            return out
        }

        private fun readV3(src: RandomAccessSource): List<RgssEntry> {
            val out = ArrayList<RgssEntry>()
            val word = ByteArray(16)
            src.readFully(8, word, 0, 4)
            val key = LE.i32(word, 0) * 9 + 3
            var pos = 12L
            while (pos + 16 <= src.size && out.size < MAX_ENTRIES) {
                src.readFully(pos, word); pos += 16
                val offset = (LE.i32(word, 0) xor key).toLong() and 0xFFFFFFFFL
                if (offset == 0L) break
                val size = (LE.i32(word, 4) xor key).toLong() and 0xFFFFFFFFL
                val fileKey = LE.i32(word, 8) xor key
                val nameLen = LE.i32(word, 12) xor key
                if (nameLen <= 0 || nameLen > MAX_NAME || pos + nameLen > src.size) {
                    throw UnsupportedFormatException("Corrupt RGSS3A index")
                }
                val name = src.readBytes(pos, nameLen); pos += nameLen
                for (i in name.indices) name[i] = (name[i].toInt() xor ((key ushr (8 * (i % 4))) and 0xFF)).toByte()
                if (offset + size > src.size) throw UnsupportedFormatException("RGSS3A entry exceeds archive size")
                out += RgssEntry(normalize(name), offset, size, fileKey)
            }
            return out
        }

        private fun normalize(name: ByteArray): String =
            com.storyanalyser.parser.rpgmaker.marshal.MarshalReader.decodeString(name).replace('\\', '/').trimStart('/')
    }
}

/** Decrypts RGSS file data: each little-endian 32-bit word is XOR-ed with a key advancing by `k*7+3`. */
class RgssDecryptingStream(private val input: InputStream, private var key: Int) : InputStream() {
    private var offset = 0L

    private fun keyByte(): Int = (key ushr (8 * (offset % 4).toInt())) and 0xFF

    private fun step() {
        offset++
        if (offset % 4 == 0L) key = key * 7 + 3
    }

    override fun read(): Int {
        val b = input.read()
        if (b < 0) return -1
        val out = b xor keyByte()
        step()
        return out
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = input.read(b, off, len)
        if (n <= 0) return n
        for (i in off until off + n) {
            b[i] = (b[i].toInt() xor keyByte()).toByte()
            step()
        }
        return n
    }

    override fun close() = input.close()
}
