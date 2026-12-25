package com.storyanalyser.parser.renpy.rpyc

import com.storyanalyser.core.io.LE
import com.storyanalyser.core.io.RandomAccessSource
import com.storyanalyser.core.io.UnsupportedFormatException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** Ren'Py specifics on top of the default factory. */
class RenPyPickleFactory : DefaultPickleFactory() {
    override fun newObj(cls: Any?, args: PyTuple, kwargs: Map<*, *>?): Any? {
        val c = cls as? PyClass ?: return super.newObj(cls, args, kwargs)
        return when {
            // PyExpr is a str subclass: (text, filename, linenumber[, py]) -> just the text.
            c.name == "PyExpr" && c.module.startsWith("renpy") -> Py.str(args.getOrNull(0)) ?: ""
            c.name == "RevertableList" -> ArrayList(Py.list(args.getOrNull(0)))
            c.name == "RevertableDict" -> LinkedHashMap<Any?, Any?>().also { m ->
                (args.getOrNull(0) as? Map<*, *>)?.let { m.putAll(it) }
            }
            c.name == "RevertableSet" -> LinkedHashSet(Py.list(args.getOrNull(0)))
            else -> super.newObj(cls, args, kwargs)
        }
    }

    override fun build(obj: Any?, state: Any?): Any? {
        // RevertableSet pickles its contents as state: ({items: True}, None) or a dict.
        if (obj is MutableSet<*>) {
            @Suppress("UNCHECKED_CAST")
            val set = obj as MutableSet<Any?>
            val m = (state as? Map<*, *>) ?: ((state as? PyTuple)?.getOrNull(0) as? Map<*, *>)
            m?.keys?.let(set::addAll)
            return obj
        }
        return super.build(obj, state)
    }
}

/**
 * Reads the container of a compiled Ren'Py script.
 *
 * * `RENPY RPC2` files: a slot table of (slot, start, length) little-endian int32 triples ending
 *   with slot 0. Slot 1 holds a zlib-compressed pickle of `(data, statements)`.
 * * Older files (Ren'Py 6.x): the whole file is one zlib stream.
 */
object RpycReader {
    private const val HEADER = "RENPY RPC2"
    private const val MAX_DECOMPRESSED = 512L * 1024 * 1024

    /** @return the top-level statement list (Python list of `renpy.ast` nodes). */
    fun readStatements(source: RandomAccessSource): List<Any?> {
        val root = PickleReader(openPickleStream(source), RenPyPickleFactory()).load()
        val stmts = when (root) {
            is PyTuple -> root.getOrNull(1)
            is List<*> -> root
            else -> null
        }
        if (stmts == null) throw UnsupportedFormatException("rpyc does not contain a statement list")
        return Py.list(stmts)
    }

    fun openPickleStream(source: RandomAccessSource): InputStream {
        if (source.size < 2) throw UnsupportedFormatException("rpyc too small")
        val head = source.readBytes(0, minOf(source.size, HEADER.length.toLong()).toInt())
        val raw: InputStream = if (String(head, Charsets.ISO_8859_1) == HEADER) {
            var pos = HEADER.length.toLong()
            var slice: Pair<Long, Long>? = null
            val entry = ByteArray(12)
            while (pos + 12 <= source.size) {
                source.readFully(pos, entry)
                val slot = LE.i32(entry, 0)
                if (slot == 0) break
                val start = LE.u32(entry, 4)
                val len = LE.u32(entry, 8)
                if (slot == 1) slice = start to len
                pos += 12
            }
            val (start, len) = slice ?: throw UnsupportedFormatException("rpyc has no script slot")
            if (start + len > source.size) throw UnsupportedFormatException("rpyc slot out of range")
            source.openStream(start, len)
        } else {
            if ((head[0].toInt() and 0xFF) != 0x78) throw UnsupportedFormatException("Unknown or obfuscated rpyc format")
            source.openStream(0, source.size)
        }
        val inflater = Inflater()
        val inflated = object : InflaterInputStream(raw, inflater, 64 * 1024) {
            override fun close() { super.close(); inflater.end() }
        }
        return LimitedInputStream(inflated, MAX_DECOMPRESSED)
    }
}

/** Throws once more than [limit] bytes are read (decompression-bomb guard). */
class LimitedInputStream(input: InputStream, private val limit: Long) : FilterInputStream(input) {
    private var count = 0L
    override fun read(): Int {
        val b = super.read()
        if (b >= 0 && ++count > limit) throw IOException("Decompressed data exceeds $limit bytes")
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = super.read(b, off, len)
        if (n > 0) { count += n; if (count > limit) throw IOException("Decompressed data exceeds $limit bytes") }
        return n
    }
}
