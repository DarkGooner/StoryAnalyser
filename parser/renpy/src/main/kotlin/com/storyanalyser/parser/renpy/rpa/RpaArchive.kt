package com.storyanalyser.parser.renpy.rpa

import com.storyanalyser.core.io.ByteArraySource
import com.storyanalyser.core.io.ConcatInputStream
import com.storyanalyser.core.io.RandomAccessSource
import com.storyanalyser.core.io.UnsupportedFormatException
import com.storyanalyser.parser.renpy.rpyc.LimitedInputStream
import com.storyanalyser.parser.renpy.rpyc.PickleReader
import com.storyanalyser.parser.renpy.rpyc.Py
import com.storyanalyser.parser.renpy.rpyc.RenPyPickleFactory
import java.io.InputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

data class RpaSegment(val offset: Long, val length: Long)

class RpaEntry(
    val path: String,
    val segments: List<RpaSegment>,
    /** Bytes stored in the index that precede the file data (RPA-3 "prefix"). Usually empty. */
    val prefix: ByteArray,
) {
    val size: Long get() = prefix.size + segments.sumOf { it.length }

    /** True when the member is a single contiguous byte range with no prefix (zero-copy slice). */
    val isContiguous: Boolean get() = prefix.isEmpty() && segments.size == 1
}

/**
 * Ren'Py archive reader: RPA-1.0 (index in a separate `.rpi`), RPA-2.0, RPA-3.0, RPA-3.2, RPA-4.0,
 * ALT-1.0, and archives whose header was renamed but keep the RPA-3 layout (`XYZ-3.0 <offset> <key>`).
 *
 * Only the header line and the zlib-compressed pickled index are read. Members are then
 * served as slices of the underlying [RandomAccessSource], so a 20 GB archive costs a few
 * megabytes of index memory at most.
 */
class RpaArchive private constructor(
    private val source: RandomAccessSource,
    val version: String,
    val entries: Map<String, RpaEntry>,
) {
    fun openStream(entry: RpaEntry): InputStream {
        val parts = ArrayList<() -> InputStream>()
        if (entry.prefix.isNotEmpty()) parts += { entry.prefix.inputStream() }
        entry.segments.forEach { s -> parts += { source.openStream(s.offset, s.length) } }
        return ConcatInputStream(parts.iterator())
    }

    /** Random access to a member; contiguous members are zero-copy, others are read into memory (bounded). */
    fun openSource(entry: RpaEntry, maxInMemory: Long = 64L * 1024 * 1024): RandomAccessSource {
        if (entry.isContiguous) return source.slice(entry.segments[0].offset, entry.segments[0].length)
        if (entry.size > maxInMemory) throw UnsupportedFormatException("${entry.path}: fragmented member too large")
        return ByteArraySource(openStream(entry).use { it.readBytes() })
    }

    companion object {
        private const val MAX_INDEX = 256L * 1024 * 1024

        fun isRpa(source: RandomAccessSource): Boolean = runCatching {
            val h = String(source.readBytes(0, minOf(8L, source.size).toInt()), Charsets.ISO_8859_1)
            h.startsWith("RPA-") || h.startsWith("ALT-") || Regex("""^[A-Za-z]{2,4}-\d""").containsMatchIn(h)
        }.getOrDefault(false)

        /** RPA-1.0: the `.rpa` is raw data and the zlib-compressed pickle index lives in the `.rpi` next to it. */
        fun openV1(data: RandomAccessSource, index: RandomAccessSource): RpaArchive =
            build(data, "RPA-1.0", readIndex(index, 0), 0L)

        fun open(source: RandomAccessSource): RpaArchive {
            val headLen = minOf(source.size, 256L).toInt()
            val head = String(source.readBytes(0, headLen), Charsets.ISO_8859_1)
            val firstLine = head.substringBefore('\n').trim()
            val parts = firstLine.split(Regex("\\s+"))
            val version = parts.firstOrNull() ?: ""
            fun hex(i: Int): Long = parts.getOrNull(i)?.toLongOrNull(16)
                ?: throw UnsupportedFormatException("Bad $version header")

            var offset: Long
            var key = 0L
            when {
                version == "RPA-3.0" || version == "RPA-4.0" -> { offset = hex(1); for (i in 2 until parts.size) key = key xor hex(i) }
                version == "RPA-3.2" -> { offset = hex(1); for (i in 3 until parts.size) key = key xor hex(i) }
                version == "RPA-2.0" -> offset = hex(1)
                // ALT-1.0 <key> <offset>: key obfuscated with a fixed constant
                version == "ALT-1.0" -> { key = hex(1) xor 0xDABE8DF0L; offset = hex(2) }
                version.startsWith("RPA-1") -> throw UnsupportedFormatException("RPA-1.0 archive without its .rpi index")
                // renamed headers that keep the RPA-3 layout: try it, the index check below decides
                parts.size >= 3 && parts.drop(1).all { it.matches(Regex("[0-9a-fA-F]+")) } -> { offset = hex(1); for (i in 2 until parts.size) key = key xor hex(i) }
                parts.size == 2 && parts[1].matches(Regex("[0-9a-fA-F]+")) -> offset = hex(1)
                else -> throw UnsupportedFormatException("Unknown or obfuscated archive format '${version.take(16)}'")
            }
            if (offset <= 0 || offset >= source.size) throw UnsupportedFormatException("Index offset out of range")
            val map = try {
                readIndex(source, offset)
            } catch (e: Exception) {
                if (version.startsWith("RPA-") || version.startsWith("ALT-")) throw e
                throw UnsupportedFormatException("Unknown or obfuscated archive format '${version.take(16)}'")
            }
            return build(source, version, map, key)
        }

        private fun readIndex(source: RandomAccessSource, offset: Long): Map<*, *> {
            val inflater = Inflater()
            val index = try {
                val stream = LimitedInputStream(InflaterInputStream(source.openStream(offset, source.size - offset), inflater, 64 * 1024), MAX_INDEX)
                PickleReader(stream, RenPyPickleFactory()).load()
            } finally {
                inflater.end()
            }
            return index as? Map<*, *> ?: throw UnsupportedFormatException("RPA index is not a dictionary")
        }

        private fun build(source: RandomAccessSource, version: String, map: Map<*, *>, key: Long): RpaArchive {
            val entries = LinkedHashMap<String, RpaEntry>(map.size * 2)
            for ((k, v) in map) {
                val name = Py.str(k)?.replace('\\', '/')?.trimStart('/') ?: continue
                var prefix = ByteArray(0)
                val segments = ArrayList<RpaSegment>(1)
                var ok = true
                for (t in Py.list(v)) {
                    val tuple = Py.list(t)
                    val off = Py.long(tuple.getOrNull(0))
                    val len = Py.long(tuple.getOrNull(1))
                    if (off == null || len == null) { ok = false; break }
                    val realOff = off xor key
                    var realLen = len xor key
                    if (segments.isEmpty()) {
                        // Ren'Py's SubFile: the stored length includes the prefix bytes.
                        prefix = Py.bytes(tuple.getOrNull(2))
                        realLen -= prefix.size
                    }
                    if (realOff < 0 || realLen < 0 || realOff + realLen > source.size) { ok = false; break }
                    segments += RpaSegment(realOff, realLen)
                }
                if (ok && segments.isNotEmpty()) entries[name] = RpaEntry(name, segments, prefix)
            }
            if (map.isNotEmpty() && entries.isEmpty()) throw UnsupportedFormatException("Archive index does not match its data (wrong key?)")
            return RpaArchive(source, version, entries)
        }
    }
}
