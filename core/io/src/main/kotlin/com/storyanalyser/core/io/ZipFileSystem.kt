package com.storyanalyser.core.io

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * Zip / APK reader working on a [RandomAccessSource].
 *
 * Only the central directory is read up front (zip64 supported, so 20 GB+ archives work).
 * Stored entries are exposed as zero-copy slices; deflated entries are streamed.
 * `java.util.zip.ZipFile` is not used because it needs a real file path, which SAF does not give.
 */
class ZipFileSystem(
    private val source: RandomAccessSource,
    override val name: String,
) : VirtualFileSystem {

    private val entries: List<ZipEntryImpl> = readCentralDirectory()
    private val byPath: Map<String, ZipEntryImpl> by lazy { entries.associateBy { it.path } }

    override fun entries(): Sequence<VirtualEntry> = entries.asSequence()

    override fun find(path: String): VirtualEntry? = byPath[path]

    override fun close() = source.close()

    private fun readCentralDirectory(): List<ZipEntryImpl> {
        val size = source.size
        if (size < 22) throw UnsupportedFormatException("Not a zip file (too small)")
        val tailLen = minOf(size, 22L + 65535L).toInt()
        val tail = source.readBytes(size - tailLen, tailLen)
        var eocd = -1
        for (i in tailLen - 22 downTo 0) {
            if (LE.i32(tail, i) == EOCD_SIG) { eocd = i; break }
        }
        if (eocd < 0) throw UnsupportedFormatException("Not a zip file (no end of central directory)")

        var count = LE.u16(tail, eocd + 10).toLong()
        var cdSize = LE.u32(tail, eocd + 12)
        var cdOffset = LE.u32(tail, eocd + 16)
        val eocdAbs = size - tailLen + eocd

        if (count == 0xFFFFL || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) {
            if (eocdAbs >= 20) {
                val loc = source.readBytes(eocdAbs - 20, 20)
                if (LE.i32(loc, 0) == ZIP64_LOCATOR_SIG) {
                    val z64Off = LE.i64(loc, 8)
                    val z64 = source.readBytes(z64Off, 56)
                    if (LE.i32(z64, 0) != ZIP64_EOCD_SIG) throw UnsupportedFormatException("Bad zip64 record")
                    count = LE.i64(z64, 32)
                    cdSize = LE.i64(z64, 40)
                    cdOffset = LE.i64(z64, 48)
                }
            }
        }
        if (cdOffset + cdSize > size) throw UnsupportedFormatException("Central directory out of range")

        val out = ArrayList<ZipEntryImpl>(minOf(count, 1_000_000L).toInt())
        source.openStream(cdOffset, cdSize).use { input ->
            val header = ByteArray(46)
            for (i in 0 until count) {
                if (input.readNBytesCompat(header) < 46) break
                if (LE.i32(header, 0) != CEN_SIG) break
                val flags = LE.u16(header, 8)
                val method = LE.u16(header, 10)
                val dosTime = LE.u16(header, 12)
                val dosDate = LE.u16(header, 14)
                val crc = LE.u32(header, 16)
                var compSize = LE.u32(header, 20)
                var uncompSize = LE.u32(header, 24)
                val nameLen = LE.u16(header, 28)
                val extraLen = LE.u16(header, 30)
                val commentLen = LE.u16(header, 32)
                var localOffset = LE.u32(header, 42)
                val nameBytes = input.readExactly(nameLen)
                val extra = input.readExactly(extraLen)
                input.skipFully(commentLen.toLong())

                // zip64 extended information
                var p = 0
                while (p + 4 <= extra.size) {
                    val id = LE.u16(extra, p)
                    val len = LE.u16(extra, p + 2)
                    if (id == 0x0001) {
                        var q = p + 4
                        if (uncompSize == 0xFFFFFFFFL && q + 8 <= p + 4 + len) { uncompSize = LE.i64(extra, q); q += 8 }
                        if (compSize == 0xFFFFFFFFL && q + 8 <= p + 4 + len) { compSize = LE.i64(extra, q); q += 8 }
                        if (localOffset == 0xFFFFFFFFL && q + 8 <= p + 4 + len) { localOffset = LE.i64(extra, q) }
                    }
                    p += 4 + len
                }

                val name = decodeName(nameBytes, utf8 = flags and 0x800 != 0)
                if (name.endsWith("/")) continue
                out += ZipEntryImpl(
                    path = name.trimStart('/'),
                    size = uncompSize,
                    compressedSize = compSize,
                    method = method,
                    encrypted = flags and 1 != 0,
                    localHeaderOffset = localOffset,
                    lastModified = dosToEpoch(dosDate, dosTime),
                    crc = crc,
                )
            }
        }
        return out
    }

    private inner class ZipEntryImpl(
        override val path: String,
        override val size: Long,
        val compressedSize: Long,
        val method: Int,
        val encrypted: Boolean,
        val localHeaderOffset: Long,
        override val lastModified: Long,
        private val crc: Long,
    ) : VirtualEntry {
        @Volatile private var dataOffset = -1L

        private fun dataOffset(): Long {
            if (dataOffset < 0) {
                val lh = source.readBytes(localHeaderOffset, 30)
                if (LE.i32(lh, 0) != LOC_SIG) throw IOException("Bad local header for $path")
                dataOffset = localHeaderOffset + 30 + LE.u16(lh, 26) + LE.u16(lh, 28)
            }
            return dataOffset
        }

        override val isRandomAccess: Boolean get() = method == STORED && !encrypted

        override fun openSource(): RandomAccessSource {
            if (!isRandomAccess) throw UnsupportedOperationException("$path is compressed; use openStream()")
            return source.slice(dataOffset(), size)
        }

        override fun deflated(): DeflatedData? =
            if (method == DEFLATED && !encrypted) DeflatedData(source.slice(dataOffset(), compressedSize), size, crc) else null

        override fun openStream(): InputStream {
            if (encrypted) throw UnsupportedFormatException("$path is encrypted")
            val raw = source.openStream(dataOffset(), compressedSize)
            return when (method) {
                STORED -> raw
                DEFLATED -> {
                    val inflater = Inflater(true)
                    val stream = object : InflaterInputStream(raw, inflater, 64 * 1024) {
                        override fun close() {
                            super.close()
                            inflater.end()
                        }
                    }
                    BoundedInputStream(stream, size)
                }
                else -> throw UnsupportedFormatException("$path uses unsupported compression method $method")
            }
        }
    }

    companion object {
        private const val EOCD_SIG = 0x06054b50
        private const val ZIP64_LOCATOR_SIG = 0x07064b50
        private const val ZIP64_EOCD_SIG = 0x06064b50
        private const val CEN_SIG = 0x02014b50
        private const val LOC_SIG = 0x04034b50
        private const val STORED = 0
        private const val DEFLATED = 8

        private fun decodeName(bytes: ByteArray, utf8: Boolean): String {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return try {
                decoder.decode(ByteBuffer.wrap(bytes)).toString()
            } catch (e: CharacterCodingException) {
                if (utf8) String(bytes, Charsets.UTF_8) else String(bytes, Charsets.ISO_8859_1)
            }
        }

        private fun dosToEpoch(date: Int, time: Int): Long = try {
            LocalDateTime.of(
                ((date shr 9) and 0x7F) + 1980, ((date shr 5) and 0x0F).coerceIn(1, 12),
                (date and 0x1F).coerceIn(1, 31), ((time shr 11) and 0x1F).coerceIn(0, 23),
                ((time shr 5) and 0x3F).coerceIn(0, 59), ((time and 0x1F) * 2).coerceIn(0, 59),
            ).toEpochSecond(ZoneOffset.UTC) * 1000
        } catch (e: Exception) {
            0L
        }
    }
}

/** Stops after [limit] bytes; protects against lying size fields. */
class BoundedInputStream(input: InputStream, private var remaining: Long) : FilterInputStream(input) {
    override fun read(): Int {
        if (remaining <= 0) return -1
        val b = super.read()
        if (b >= 0) remaining--
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (remaining <= 0) return -1
        val n = super.read(b, off, minOf(len.toLong(), remaining).toInt())
        if (n > 0) remaining -= n
        return n
    }
}

internal fun InputStream.readNBytesCompat(buf: ByteArray): Int {
    var done = 0
    while (done < buf.size) {
        val n = read(buf, done, buf.size - done)
        if (n < 0) break
        done += n
    }
    return done
}

internal fun InputStream.skipFully(n: Long) {
    var left = n
    while (left > 0) {
        val s = skip(left)
        if (s <= 0) { if (read() < 0) return; left-- } else left -= s
    }
}
