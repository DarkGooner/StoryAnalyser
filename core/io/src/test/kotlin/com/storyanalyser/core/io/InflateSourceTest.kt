package com.storyanalyser.core.io

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.Deflater

class InflateSourceTest {
    private fun deflate(b: ByteArray, level: Int, strategy: Int): ByteArray {
        val d = Deflater(level, true); d.setStrategy(strategy); d.setInput(b); d.finish()
        val o = java.io.ByteArrayOutputStream(); val buf = ByteArray(65536); while (!d.finished()) o.write(buf, 0, d.deflate(buf)); d.end(); return o.toByteArray()
    }
    private fun crc(b: ByteArray) = CRC32().apply { update(b) }.value
    private fun dir() = kotlin.io.path.createTempDirectory("pts").toFile()

    /** Text, noise, runs and long repeats, the kinds of data an archive mixes. */
    private fun sample(n: Int, seed: Long): ByteArray {
        val r = Random(seed); val b = ByteArray(n); var i = 0
        while (i < n) {
            val k = minOf(n - i, 1 + r.nextInt(90_000))
            when (r.nextInt(4)) {
                0 -> { val x = ByteArray(k); r.nextBytes(x); x.copyInto(b, i) }
                1 -> for (j in 0 until k) b[i + j] = "the quick brown fox jumps "[(j * 7 + r.nextInt(3)) % 26].code.toByte()
                2 -> b.fill(r.nextInt().toByte(), i, i + k)
                else -> if (i > 0) { val from = r.nextInt(i); for (j in 0 until k) b[i + j] = b[from + j % minOf(i - from, 32_000)] }
            }
            i += k
        }
        return b
    }

    @Test fun readsAnywhereWhateverTheCompression() {
        for (level in listOf(0, 1, 6, 9)) for (st in listOf(Deflater.DEFAULT_STRATEGY, Deflater.HUFFMAN_ONLY, Deflater.FILTERED)) {
            val b = sample(6_000_000, level * 10L + st); val z = deflate(b, level, st)
            InflateSource.open(DeflatedData(ByteArraySource(z), b.size.toLong(), crc(b)), "k", dir()).use { s ->
                assertArrayEquals(b, s.openStream().use { it.readBytes() })
                val r = Random(5)
                repeat(150) { val at = r.nextInt(b.size); val n = 1 + r.nextInt(minOf(100_000, b.size - at)); assertArrayEquals(b.copyOfRange(at, at + n), s.readBytes(at.toLong(), n)) }
                assertEquals(-1, s.readAt(b.size.toLong(), ByteArray(4), 0, 4))
            }
        }
    }

    @Test fun smallOnes() { for (n in listOf(0, 1, 2, 300, 40_000)) { val b = sample(n, n.toLong()); InflateSource.open(DeflatedData(ByteArraySource(deflate(b, 6, 0)), n.toLong(), crc(b)), "k", dir()).use { s -> assertArrayEquals(b, s.openStream().use { it.readBytes() }) } } }

    @Test fun manyReadersAtOnceAndPointsAreKept() {
        val b = sample(9_000_000, 3); val z = deflate(b, 6, 0); val d = dir()
        InflateSource.open(DeflatedData(ByteArraySource(z), b.size.toLong(), crc(b)), "k", d).close()
        val made = d.listFiles()!!.single(); assertTrue(made.length() < b.size / 20)
        // opened again: nothing is gone through a second time
        var read = 0L
        val counting = object : RandomAccessSource { override val size = z.size.toLong(); override fun close() = Unit
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int { val n = minOf(length.toLong(), size - position).toInt(); if (n <= 0) return -1; synchronized(this) { read += n }; z.copyInto(buffer, offset, position.toInt(), position.toInt() + n); return n } }
        InflateSource.open(DeflatedData(counting, b.size.toLong(), crc(b)), "k", d).use { s ->
            assertEquals(0L, read)
            val bad = java.util.concurrent.atomic.AtomicInteger()
            (1..8).map { t -> Thread { val r = Random(t.toLong()); repeat(60) { val at = r.nextInt(b.size - 70_000); if (!b.copyOfRange(at, at + 70_000).contentEquals(s.readBytes(at.toLong(), 70_000))) bad.incrementAndGet() } }.apply { start() } }.forEach { it.join() }
            assertEquals(0, bad.get())
        }
    }

    @Test fun damagedDataIsNoticed() {
        val b = sample(3_000_000, 8); val z = deflate(b, 6, 0)
        for (at in listOf(10, z.size / 2, z.size - 20)) { val x = z.copyOf(); x[at] = (x[at].toInt() xor 0x55).toByte(); val d = dir()
            assertThrows(IOException::class.java) { InflateSource.open(DeflatedData(ByteArraySource(x), b.size.toLong(), crc(b)), "k", d) }; assertEquals(0, d.listFiles()!!.size) }
        assertThrows(IOException::class.java) { InflateSource.open(DeflatedData(ByteArraySource(z.copyOf(z.size / 2)), b.size.toLong(), crc(b)), "k", dir()) }
    }

    @Test fun aCompressedArchiveInAZipIsNotCopied() {
        val b = sample(5_000_000, 12); val zip = File(dir(), "g.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { z -> z.putNextEntry(java.util.zip.ZipEntry("game/archive.rpa")); z.write(b); z.closeEntry() }
        val tmp = dir(); File(tmp, "spool123.bin").writeBytes(ByteArray(100)); Spooler.cleanUp(tmp, System.currentTimeMillis() + 5000); assertEquals(0, tmp.listFiles()!!.size)
        ZipFileSystem(FileChannelSource.open(zip), "g").use { fs ->
            Spooler.randomAccess(fs.find("game/archive.rpa")!!, tmp).use { s -> assertArrayEquals(b.copyOfRange(4_000_000, 4_100_000), s.readBytes(4_000_000, 100_000)) }
        }
        assertTrue(tmp.walkTopDown().filter { it.isFile }.sumOf { it.length() } < 400_000)
    }

    /** Only a copy has a size limit; an archive read in place may be any size, and tells how far it is. */
    @Test fun noLimitWithoutACopy() {
        val b = sample(9_000_000, 4); val zip = File(dir(), "g.zip"); val tmp = dir(); val keep = dir()
        java.util.zip.ZipOutputStream(zip.outputStream()).use { z -> z.putNextEntry(java.util.zip.ZipEntry("a.rpa")); z.write(b); z.closeEntry() }
        Spooler.pointsDir = keep
        try {
            ZipFileSystem(FileChannelSource.open(zip), "g").use { fs ->
                val seen = ArrayList<Long>()
                Spooler.randomAccess(fs.find("a.rpa")!!, tmp, maxBytes = 1000) { done, all -> assertEquals(b.size.toLong(), all); seen += done }.use { s -> assertArrayEquals(b.copyOfRange(8_000_000, 8_000_100), s.readBytes(8_000_000, 100)) }
                assertTrue(seen.size >= 3 && seen == seen.sorted()); assertEquals(1, keep.listFiles()!!.size); assertEquals(0, tmp.listFiles()!!.size)
                // stopped half-way: an interruption, not a fault, and nothing half-made stays
                keep.listFiles()!!.forEach { it.delete() }
                assertThrows(java.io.InterruptedIOException::class.java) { try { Spooler.randomAccess(fs.find("a.rpa")!!, tmp) { d, _ -> if (d > 0) Thread.currentThread().interrupt() } } finally { Thread.interrupted() } }
                assertEquals(0, keep.listFiles()!!.size)
            }
        } finally { Spooler.pointsDir = null }
    }

    /** By hand: ZIP=big.zip ENTRY=path */
    @Test fun speed() {
        val zip = System.getenv("ZIP"); Assume.assumeTrue(zip != null)
        ZipFileSystem(FileChannelSource.open(File(zip!!)), "g").use { fs ->
            val e = fs.find(System.getenv("ENTRY"))!!; val d = dir()
            var t = System.nanoTime(); val tmp = File(d, "copy"); e.openStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }; println("SPEED copy ${(System.nanoTime() - t) / 1_000_000} ms ${tmp.length() shr 20} MB")
            t = System.nanoTime(); val s = Spooler.randomAccess(e, d); println("SPEED points ${(System.nanoTime() - t) / 1_000_000} ms " + (File(d, "points").listFiles()!!.sumOf { it.length() } shr 10) + " KB")
            t = System.nanoTime(); val r = Random(1); repeat(200) { s.readBytes((r.nextDouble() * (s.size - 1_000_000)).toLong(), 800_000) }; println("SPEED random 800 KB: ${(System.nanoTime() - t) / 200_000_000.0} ms")
        }
    }
}
