package com.storyanalyser.core.io

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32

/** The compressed bytes of a zip entry, for [InflateSource]. */
class DeflatedData(val raw: RandomAccessSource, val size: Long, val crc: Long)

/**
 * Reads anywhere inside deflate-compressed data without unpacking it to a file.
 *
 * Going through the data once, it notes a restart point every few megabytes: where it was and the
 * 32 KB before it. A read then starts at the nearest point. For an archive of 4 GB the points take
 * about 32 MB, where a copy would take the whole 4 GB. The first pass also checks the data's CRC, so
 * what is read later is what the zip says it holds.
 */
class InflateSource private constructor(private val raw: RandomAccessSource, override val size: Long, private val index: Index) : RandomAccessSource {

    /** Readers left where they stopped: a file is usually read on from the same place. */
    private val idle = ArrayList<Decoder>()

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position >= size) return -1
        if (length == 0) return 0
        val best = index.pointFor(position)
        var d: Decoder? = null
        synchronized(idle) {
            var at = -1
            for (i in idle.indices) { val o = idle[i].out; if (o in index.outAt(best)..position && (at < 0 || o > idle[at].out)) at = i }
            if (at >= 0) d = idle.removeAt(at)
        }
        val dec = d ?: Decoder(raw).also { index.restore(best, it) }
        dec.skip(position - dec.out)
        val n = dec.read(buffer, offset, minOf(length.toLong(), size - position).toInt())
        synchronized(idle) { idle.add(dec); if (idle.size > MAX_IDLE) idle.removeAt(0) }
        return if (n <= 0) -1 else n
    }

    override fun close() { synchronized(idle) { idle.clear() }; index.close(); raw.close() }

    /** The restart points, in a file. */
    private class Index(file: File, private val points: LongArray) {
        private val f = RandomAccessFile(file, "r")
        private val count = points.size / 2
        fun outAt(i: Int) = points[i * 2]
        fun pointFor(pos: Long): Int { var lo = 0; var hi = count - 1; while (lo < hi) { val m = (lo + hi + 1) ushr 1; if (points[m * 2] <= pos) lo = m else hi = m - 1 }; return lo }
        fun restore(i: Int, d: Decoder) {
            val next = points[i * 2 + 1]
            val b = synchronized(f) { f.seek(next); val n = f.readInt(); if (n !in 0..MAX_POINT) throw IOException("Bad restart point"); ByteArray(n).also { f.readFully(it) } }
            d.load(DataInputStream(b.inputStream()))
        }
        fun close() = f.close()
    }

    companion object {
        private const val MAX_IDLE = 3
        private const val MAGIC = 0x53415A49
        private const val VERSION = 1
        private const val MAX_POINT = 40_000
        private const val SPACING = 4L shl 20
        /** Restart-point files kept, the oldest dropped first. */
        private const val MAX_FILES = 400L * 1024 * 1024
        private val locks = ConcurrentHashMap<String, Any>()

        /** Opens [data]; [key] names it, [dir] keeps its restart points for next time. Throws when the data is damaged. */
        fun open(data: DeflatedData, key: String, dir: File, onProgress: (Long, Long) -> Unit = { _, _ -> }): InflateSource {
            dir.mkdirs()
            val name = Integer.toHexString(key.hashCode()) + "-" + java.lang.Long.toHexString(data.crc) + "-" + java.lang.Long.toHexString(data.size) + "-" + java.lang.Long.toHexString(data.raw.size)
            val file = File(dir, "$name.pts")
            // the scanner and the pictures may ask for the same archive at the same time: one pass serves both
            synchronized(locks.getOrPut(file.path) { Any() }) {
                val points = load(file, data) ?: run { build(data, file, onProgress); trim(dir, file); load(file, data) ?: throw IOException("Restart points can't be read") }
                file.setLastModified(System.currentTimeMillis())
                return InflateSource(data.raw, data.size, Index(file, points))
            }
        }

        /** Drops the points of archives not opened for [days] days. */
        fun forgetUnused(dir: File, days: Int) {
            val before = System.currentTimeMillis() - days * 24L * 3600 * 1000
            dir.listFiles()?.forEach { if (it.lastModified() < before) it.delete() }
        }

        private fun trim(dir: File, keep: File) {
            val l = dir.listFiles { f -> f.name.endsWith(".pts") }?.sortedByDescending { it.lastModified() } ?: return
            var sum = 0L
            for (f in l) { sum += f.length(); if (sum > MAX_FILES && f != keep) f.delete() }
        }

        /** Layout: header, points one after another (length + state), then the table (position in the data, in the file) and its size. */
        private fun load(file: File, data: DeflatedData): LongArray? = runCatching {
            if (!file.isFile) return null
            RandomAccessFile(file, "r").use { f ->
                if (f.readInt() != MAGIC || f.readInt() != VERSION || f.readLong() != data.size || f.readLong() != data.crc) return null
                f.seek(f.length() - 4); val n = f.readInt()
                if (n < 1 || n > 10_000_000) return null
                val b = ByteArray(n * 16); f.seek(f.length() - 4 - b.size); f.readFully(b)
                val t = DataInputStream(b.inputStream()); LongArray(n * 2) { t.readLong() }
            }
        }.getOrNull()

        private fun build(data: DeflatedData, file: File, onProgress: (Long, Long) -> Unit) {
            val tmp = File(file.path + ".part")
            try {
                val table = ArrayList<Long>(); var at = 24L
                val crc = CRC32(); val buf = ByteArray(WINDOW * 2); val d = Decoder(data.raw)
                DataOutputStream(tmp.outputStream().buffered(256 * 1024)).use { o ->
                    o.writeInt(MAGIC); o.writeInt(VERSION); o.writeLong(data.size); o.writeLong(data.crc)
                    var next = 0L
                    while (true) {
                        if (d.out >= next) { val p = d.save(); table += d.out; table += at; o.writeInt(p.size); o.write(p); at += 4 + p.size; next = d.out + SPACING; onProgress(d.out, data.size) }
                        if (Thread.interrupted()) throw java.io.InterruptedIOException()
                        val n = d.chunk(buf); if (n <= 0) break
                        crc.update(buf, 0, n)
                    }
                    if (d.out != data.size || crc.value != data.crc) throw IOException("Compressed data is damaged")
                    table.forEach { o.writeLong(it) }; o.writeInt(table.size / 2)
                }
                if (!tmp.renameTo(file)) throw IOException("Can't keep restart points")
            } finally { tmp.delete() }
        }
    }

    /** A deflate decoder (RFC 1951) that can stop after any byte, and be saved and restored there. */
    private class Decoder(private val raw: RandomAccessSource) {
        /** Bytes given out so far. */
        var out = 0L; private set

        private val win = ByteArray(WINDOW * 2)
        private var wpos = 0 // where the next byte goes
        private var given = 0 // bytes before this are already given out
        private val inp = ByteArray(64 * 1024); private var ip = 0; private var iend = 0
        private var inAt = 0L // position in [raw] after [inp]
        private var bits = 0L; private var nbits = 0
        private var mode = HEAD; private var last = false
        private var stored = 0
        private var len = 0; private var dist = 0 // a copy not finished yet
        private val lens = ByteArray(320); private var nlit = 0; private var ndist = 0
        private val lit = Table(10, 288); private val dst = Table(9, 32)

        private fun fill(): Boolean {
            val n = raw.readAt(inAt, inp, 0, inp.size)
            if (n <= 0) return false
            ip = 0; iend = n; inAt += n; return true
        }
        private fun need(n: Int) {
            while (nbits < n) {
                if (ip >= iend && !fill()) throw IOException("Compressed data ends too early")
                bits = bits or ((inp[ip++].toLong() and 0xFF) shl nbits); nbits += 8
            }
        }
        private fun take(n: Int): Int { if (n == 0) return 0; need(n); val v = (bits and ((1L shl n) - 1)).toInt(); bits = bits ushr n; nbits -= n; return v }

        fun skip(n: Long) { var left = n; while (left > 0) { val k = step(minOf(left, Int.MAX_VALUE.toLong()).toInt(), null, 0); if (k <= 0) return; left -= k } }
        fun read(b: ByteArray, off: Int, n: Int): Int { var done = 0; while (done < n) { val k = step(n - done, b, off + done); if (k <= 0) break; done += k }; return done }

        /** Gives out all that is decoded, so that a point saved next holds only the window. [b] is twice the window. */
        fun chunk(b: ByteArray): Int = step(b.size, b, 0)

        /** Gives out up to [want] bytes; 0 at the end. */
        private fun step(want: Int, to: ByteArray?, off: Int): Int {
            if (given == wpos) {
                if (wpos >= WINDOW * 2 - SLACK) { System.arraycopy(win, wpos - WINDOW, win, 0, WINDOW); wpos = WINDOW; given = WINDOW }
                run()
                if (given == wpos) return 0
            }
            val n = minOf(want, wpos - given)
            if (to != null) System.arraycopy(win, given, to, off, n)
            given += n; out += n
            return n
        }

        /** Decodes until the window is nearly full or the data ends. */
        private fun run() {
            val limit = WINDOW * 2 - SLACK
            while (wpos < limit) {
                when (mode) {
                    HEAD -> if (last) { mode = DONE } else head()
                    STORED -> {
                        if (stored == 0) { mode = HEAD; continue }
                        while (nbits >= 8 && stored > 0 && wpos < limit) { win[wpos++] = bits.toByte(); bits = bits ushr 8; nbits -= 8; stored-- }
                        if (stored > 0 && wpos < limit) {
                            if (ip >= iend && !fill()) throw IOException("Compressed data ends too early")
                            val n = minOf(stored, iend - ip, limit - wpos)
                            System.arraycopy(inp, ip, win, wpos, n); ip += n; wpos += n; stored -= n
                        }
                    }
                    CODES -> codes(limit)
                    else -> return
                }
            }
        }

        private fun head() {
            last = take(1) == 1
            when (take(2)) {
                0 -> { take(nbits and 7); val n = take(16); if (n xor take(16) != 0xFFFF) throw IOException("Bad stored block"); stored = n; mode = STORED }
                1 -> { nlit = 288; ndist = 32; for (i in 0 until 288) lens[i] = if (i < 144) 8 else if (i < 256) 9 else if (i < 280) 7 else 8; for (i in 288 until 320) lens[i] = 5; tables() }
                2 -> {
                    nlit = take(5) + 257; ndist = take(5) + 1; val nc = take(4) + 4
                    if (nlit > 286) throw IOException("Bad code lengths")
                    lens.fill(0); for (i in 0 until nc) lens[ORDER[i]] = take(3).toByte()
                    val t = lit; t.build(lens, 0, 19); val l = ByteArray(320); var i = 0
                    while (i < nlit + ndist) {
                        val s = symbol(t)
                        if (s < 16) { l[i++] = s.toByte(); continue }
                        val v: Byte; val rep: Int
                        when (s) { 16 -> { if (i == 0) throw IOException("Bad code lengths"); v = l[i - 1]; rep = 3 + take(2) } 17 -> { v = 0; rep = 3 + take(3) } else -> { v = 0; rep = 11 + take(7) } }
                        if (i + rep > nlit + ndist) throw IOException("Bad code lengths")
                        for (k in 0 until rep) l[i++] = v
                    }
                    System.arraycopy(l, 0, lens, 0, 320); tables()
                }
                else -> throw IOException("Bad block type")
            }
        }
        private fun tables() { lit.build(lens, 0, nlit); dst.build(lens, nlit, ndist); mode = CODES }

        private fun symbol(t: Table): Int {
            // near the end of the data there may be fewer bits than the longest code
            while (nbits < 15) { if (ip >= iend && !fill()) break; bits = bits or ((inp[ip++].toLong() and 0xFF) shl nbits); nbits += 8 }
            val e = t.find(bits); val n = e and 15
            if (n == 0 || n > nbits) throw IOException("Bad code")
            bits = bits ushr n; nbits -= n; return e ushr 4
        }

        private fun codes(limit: Int) {
            val win = win; val inp = inp; val lt = lit.t; val lm = lit.mask; val dt = dst.t; val dm = dst.mask
            var w = wpos; var b = bits; var nb = nbits; var p = ip; var len = len; var dist = dist
            while (true) {
                if (len > 0) { // the rest of a copy
                    if (dist > w) throw IOException("Copy from before the start")
                    val n = minOf(len, WINDOW * 2 - w)
                    if (dist >= n) System.arraycopy(win, w - dist, win, w, n) else for (i in 0 until n) win[w + i] = win[w + i - dist]
                    w += n; len -= n
                }
                if (w >= limit) break
                if (iend - p < 8) { // slowly, near the end of what was read
                    while (nb < 48) { if (p >= iend) { ip = p; if (!fill()) break; p = ip }; b = b or ((inp[p++].toLong() and 0xFF) shl nb); nb += 8 }
                } else while (nb < 48) { b = b or ((inp[p++].toLong() and 0xFF) shl nb); nb += 8 }
                var e = lt[(b and lm).toInt()]; if (e < 0) e = lt[-e + ((b ushr lit.root) and lit.sub).toInt()]
                var n = e and 15; if (n == 0 || n > nb) throw IOException("Bad code")
                b = b ushr n; nb -= n
                var s = e ushr 4
                if (s < 256) {
                    win[w++] = s.toByte()
                    // a second one fits in the bits at hand
                    if (nb >= 15 + 28 && w < limit) {
                        e = lt[(b and lm).toInt()]; if (e < 0) e = lt[-e + ((b ushr lit.root) and lit.sub).toInt()]
                        n = e and 15; if (n == 0) throw IOException("Bad code")
                        if (e ushr 4 < 256) { b = b ushr n; nb -= n; win[w++] = (e ushr 4).toByte() }
                    }
                    continue
                }
                if (s == 256) { mode = HEAD; break }
                s -= 257; if (s > 28) throw IOException("Bad length")
                n = LEN_BITS[s]; len = LEN[s] + (b and ((1L shl n) - 1)).toInt(); b = b ushr n; nb -= n
                e = dt[(b and dm).toInt()]; if (e < 0) e = dt[-e + ((b ushr dst.root) and dst.sub).toInt()]
                n = e and 15; if (n == 0) throw IOException("Bad code")
                b = b ushr n; nb -= n; s = e ushr 4; if (s > 29) throw IOException("Bad distance")
                n = DIST_BITS[s]; dist = DIST[s] + (b and ((1L shl n) - 1)).toInt(); b = b ushr n; nb -= n
                if (nb < 0) throw IOException("Compressed data ends too early")
            }
            wpos = w; bits = b; nbits = nb; ip = p; this.len = len; this.dist = dist
        }

        /** Everything needed to go on from here. */
        fun save(): ByteArray {
            val o = java.io.ByteArrayOutputStream(WINDOW + 400); val d = DataOutputStream(o)
            // bytes decoded but not given out yet belong to the window too
            val from = maxOf(0, given - WINDOW)
            d.writeLong(out); d.writeLong(inAt - (iend - ip)); d.writeLong(bits and if (nbits >= 64) -1L else (1L shl nbits) - 1); d.writeByte(nbits)
            d.writeByte(mode); d.writeBoolean(last); d.writeInt(stored); d.writeInt(len); d.writeInt(dist); d.writeShort(nlit); d.writeShort(ndist); d.write(lens)
            d.writeInt(given - from); d.writeInt(wpos - from)
            d.write(win, from, wpos - from)
            return o.toByteArray()
        }

        fun load(d: DataInputStream) {
            out = d.readLong(); inAt = d.readLong(); bits = d.readLong(); nbits = d.readUnsignedByte(); ip = 0; iend = 0
            mode = d.readUnsignedByte(); last = d.readBoolean(); stored = d.readInt(); len = d.readInt(); dist = d.readInt(); nlit = d.readUnsignedShort(); ndist = d.readUnsignedShort(); d.readFully(lens)
            given = d.readInt(); wpos = d.readInt(); d.readFully(win, 0, wpos)
            if (mode == CODES) { lit.build(lens, 0, nlit); dst.build(lens, nlit, ndist) }
        }
    }

    /** Decoding table: a direct look-up for short codes, a second one for longer codes. Entries are symbol·16 + length. */
    private class Table(rootBits: Int, symbols: Int) {
        val root = rootBits
        val sub = (1L shl (15 - rootBits)) - 1
        val mask = (1L shl rootBits) - 1
        val t = IntArray((1 shl rootBits) + symbols * (1 shl (15 - rootBits)))
        private val count = IntArray(16); private val next = IntArray(16)

        fun find(b: Long): Int { val e = t[(b and mask).toInt()]; return if (e < 0) t[-e + ((b ushr root) and sub).toInt()] else e }

        fun build(l: ByteArray, off: Int, n: Int) {
            count.fill(0); for (i in 0 until n) count[l[off + i].toInt()]++
            count[0] = 0; var code = 0; var left = 1
            for (k in 1..15) { left = (left shl 1) - count[k]; if (left < 0) throw IOException("Bad code lengths"); code = (code + count[k - 1]) shl 1; next[k] = code }
            t.fill(0, 0, 1 shl root); var end = 1 shl root
            for (s in 0 until n) {
                val k = l[off + s].toInt(); if (k == 0) continue
                val r = Integer.reverse(next[k]++) ushr (32 - k); val e = (s shl 4) or k
                if (k <= root) { var i = r; while (i < (1 shl root)) { t[i] = e; i += 1 shl k } }
                else {
                    val at = r and ((1 shl root) - 1)
                    if (t[at] == 0) { t.fill(0, end, end + (1 shl (15 - root))); t[at] = -end; end += 1 shl (15 - root) }
                    val base = -t[at]; var i = r ushr root; while (i < (1 shl (15 - root))) { t[base + i] = e; i += 1 shl (k - root) }
                }
            }
        }
    }
}

private const val WINDOW = 32 * 1024
private const val SLACK = 300 // room for the longest copy
private const val HEAD = 0
private const val STORED = 1
private const val CODES = 2
private const val DONE = 3
private val ORDER = intArrayOf(16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15)
private val LEN = intArrayOf(3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258)
private val LEN_BITS = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0)
private val DIST = intArrayOf(1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577)
private val DIST_BITS = intArrayOf(0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13)
