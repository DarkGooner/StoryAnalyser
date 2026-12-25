package com.storyanalyser.core.io

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipFileSystemTest {
    private val stored = ByteArray(5000) { (it % 251).toByte() }
    private val deflated = "hello zip ".repeat(500).toByteArray()

    private fun makeZip(): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zip ->
            val e = ZipEntry("assets/x-game/stored.bin").apply {
                method = ZipEntry.STORED
                size = stored.size.toLong()
                compressedSize = stored.size.toLong()
                crc = CRC32().apply { update(stored) }.value
            }
            zip.putNextEntry(e); zip.write(stored); zip.closeEntry()
            zip.putNextEntry(ZipEntry("dir/")); zip.closeEntry()
            zip.putNextEntry(ZipEntry("dir/deflated.txt")); zip.write(deflated); zip.closeEntry()
            zip.putNextEntry(ZipEntry("unicodé.txt")); zip.write("x".toByteArray()); zip.closeEntry()
        }
        return bos.toByteArray()
    }

    @Test
    fun readsStoredAndDeflatedEntries() {
        ZipFileSystem(ByteArraySource(makeZip()), "test.zip").use { fs ->
            val paths = fs.entries().map { it.path }.toList()
            assertEquals(listOf("assets/x-game/stored.bin", "dir/deflated.txt", "unicodé.txt"), paths)

            val s = fs.find("assets/x-game/stored.bin")!!
            assertTrue(s.isRandomAccess)
            s.openSource().use { src ->
                assertEquals(stored.size.toLong(), src.size)
                assertArrayEquals(stored.copyOfRange(1000, 1100), src.readBytes(1000, 100))
            }

            val d = fs.find("dir/deflated.txt")!!
            assertFalse(d.isRandomAccess)
            assertArrayEquals(deflated, d.openStream().use { it.readBytes() })
            assertNull(fs.find("missing"))
        }
    }

    @Test
    fun spoolerGivesRandomAccessToCompressedEntries() {
        ZipFileSystem(ByteArraySource(makeZip()), "test.zip").use { fs ->
            val tmp = kotlin.io.path.createTempDirectory("spool").toFile()
            Spooler.randomAccess(fs.find("dir/deflated.txt")!!, tmp).use { src ->
                assertEquals(deflated.size.toLong(), src.size)
                assertArrayEquals(deflated.copyOfRange(10, 20), src.readBytes(10, 10))
            }
            assertEquals(0, tmp.listFiles()!!.size) // temp file deleted on close
        }
    }

    @Test(expected = UnsupportedFormatException::class)
    fun rejectsNonZip() {
        ZipFileSystem(ByteArraySource(ByteArray(100) { 7 }), "bad")
    }

    @Test
    fun slicesAndStreamsRespectBounds() {
        val data = ByteArray(300_000) { (it * 7).toByte() }
        val src = ByteArraySource(data)
        val slice = src.slice(1000, 200_000)
        assertEquals(200_000L, slice.size)
        assertArrayEquals(data.copyOfRange(1000, 201_000), slice.openStream().readBytes())
        assertArrayEquals(data.copyOfRange(1500, 1510), slice.slice(500, 10).readBytes(0, 10))
        assertEquals(-1, slice.readAt(200_000, ByteArray(1), 0, 1))
    }
}
