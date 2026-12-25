package com.storyanalyser.core.io

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Positional, thread-safe read access to a (possibly huge) byte container.
 *
 * Implementations never hold the whole content in memory. On Android a SAF document is wrapped by
 * opening a `ParcelFileDescriptor` and passing `FileInputStream(pfd.fileDescriptor).channel`
 * to [FileChannelSource].
 */
interface RandomAccessSource : Closeable {
    val size: Long

    /** Reads up to [length] bytes starting at [position]. Returns -1 at end of data. */
    fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int

    fun readFully(position: Long, buffer: ByteArray, offset: Int = 0, length: Int = buffer.size) {
        var done = 0
        while (done < length) {
            val n = readAt(position + done, buffer, offset + done, length - done)
            if (n <= 0) throw EOFException("Unexpected end of data at ${position + done} (size $size)")
            done += n
        }
    }

    fun readBytes(position: Long, length: Int): ByteArray = ByteArray(length).also { readFully(position, it) }

    /** A view of a sub-range. Closing the slice does not close this source. */
    fun slice(offset: Long, length: Long): RandomAccessSource = SliceSource(this, offset, length)

    /** Sequential, buffered stream over a range. Closing the stream does not close this source. */
    fun openStream(offset: Long = 0, length: Long = size - offset): InputStream =
        SourceInputStream(this, offset, length)
}

/** Backed by a [FileChannel]; positional reads are safe from many threads at once. */
class FileChannelSource(
    private val channel: FileChannel,
    private val onClose: () -> Unit = { channel.close() },
) : RandomAccessSource {
    override val size: Long get() = channel.size()

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position >= size) return -1
        return channel.read(ByteBuffer.wrap(buffer, offset, length), position)
    }

    override fun close() = onClose()

    companion object {
        fun open(file: File): FileChannelSource {
            val raf = RandomAccessFile(file, "r")
            return FileChannelSource(raf.channel) { raf.close() }
        }
    }
}

/** In-memory source; used for small data and tests. */
class ByteArraySource(private val data: ByteArray) : RandomAccessSource {
    override val size: Long get() = data.size.toLong()

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position >= data.size) return -1
        val n = minOf(length.toLong(), data.size - position).toInt()
        System.arraycopy(data, position.toInt(), buffer, offset, n)
        return n
    }

    override fun close() = Unit
}

class SliceSource(
    private val parent: RandomAccessSource,
    private val start: Long,
    private val length: Long,
) : RandomAccessSource {
    init {
        require(start >= 0 && length >= 0) { "Bad slice $start+$length" }
    }

    override val size: Long get() = length

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position >= this.length) return -1
        val n = minOf(length.toLong(), this.length - position).toInt()
        return parent.readAt(start + position, buffer, offset, n)
    }

    override fun slice(offset: Long, length: Long): RandomAccessSource {
        require(offset + length <= this.length) { "Slice out of range" }
        return SliceSource(parent, start + offset, length)
    }

    override fun close() = Unit
}

/** Buffered sequential reader over a [RandomAccessSource] range. */
class SourceInputStream(
    private val source: RandomAccessSource,
    start: Long,
    length: Long,
    bufferSize: Int = 64 * 1024,
) : InputStream() {
    private var pos = start
    private val end = start + length
    private val buf = ByteArray(bufferSize)
    private var bufStart = 0L
    private var bufLen = 0

    private fun fill(): Boolean {
        if (pos >= end) return false
        val want = minOf(buf.size.toLong(), end - pos).toInt()
        val n = source.readAt(pos, buf, 0, want)
        if (n <= 0) return false
        bufStart = pos
        bufLen = n
        return true
    }

    private fun available0(): Int {
        val idx = pos - bufStart
        return if (idx in 0 until bufLen) (bufLen - idx).toInt() else 0
    }

    override fun read(): Int {
        if (available0() == 0 && !fill()) return -1
        val b = buf[(pos - bufStart).toInt()].toInt() and 0xFF
        pos++
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (available0() == 0 && !fill()) return -1
        val n = minOf(len, available0())
        System.arraycopy(buf, (pos - bufStart).toInt(), b, off, n)
        pos += n
        return n
    }

    override fun skip(n: Long): Long {
        if (n <= 0) return 0
        val k = minOf(n, end - pos)
        pos += k
        return k
    }

    override fun available(): Int = minOf(Int.MAX_VALUE.toLong(), end - pos).toInt()
}

/** Concatenates several streams; used for archive members stored in several chunks. */
class ConcatInputStream(private val parts: Iterator<() -> InputStream>) : InputStream() {
    private var current: InputStream? = null

    private fun advance(): Boolean {
        current?.close()
        current = if (parts.hasNext()) parts.next()() else null
        return current != null
    }

    override fun read(): Int {
        while (true) {
            val c = current ?: if (advance()) current!! else return -1
            val b = c.read()
            if (b >= 0) return b
            if (!advance()) return -1
        }
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        while (true) {
            val c = current ?: if (advance()) current!! else return -1
            val n = c.read(b, off, len)
            if (n > 0) return n
            if (!advance()) return -1
        }
    }

    override fun close() {
        current?.close()
        current = null
    }
}

/** Little-endian helpers. */
object LE {
    fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    fun i32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)
    fun u32(b: ByteArray, o: Int): Long = i32(b, o).toLong() and 0xFFFFFFFFL
    fun i64(b: ByteArray, o: Int): Long = u32(b, o) or (u32(b, o + 4) shl 32)
}

/** Reads exactly [n] bytes from a stream or throws. */
fun InputStream.readExactly(n: Int): ByteArray {
    val out = ByteArray(n)
    var done = 0
    while (done < n) {
        val r = read(out, done, n - done)
        if (r < 0) throw EOFException("Expected $n bytes, got $done")
        done += r
    }
    return out
}

class UnsupportedFormatException(message: String) : IOException(message)
