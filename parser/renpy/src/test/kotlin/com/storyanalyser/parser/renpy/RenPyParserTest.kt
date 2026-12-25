package com.storyanalyser.parser.renpy

import com.storyanalyser.core.io.ByteArraySource
import com.storyanalyser.core.io.DirectoryFileSystem
import com.storyanalyser.core.io.ZipFileSystem
import com.storyanalyser.core.model.AssetLocation
import com.storyanalyser.core.model.CharacterDef
import com.storyanalyser.core.model.Engine
import com.storyanalyser.core.model.ImageDecl
import com.storyanalyser.parser.api.ParsePhase
import com.storyanalyser.parser.api.ParserRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RenPyParserTest {
    private fun gameDir(): File {
        val root = Fixtures.tempDir()
        fun put(path: String, bytes: ByteArray) = File(root, path).apply { parentFile.mkdirs(); writeBytes(bytes) }
        put("game/archive.rpa", Fixtures.bytes("archive.rpa"))       // contains script.rpyc + chapter.rpy
        put("game/script.rpy", Fixtures.bytes("sample.rpy"))         // overrides archived script.rpyc
        put("game/legacy.rpyc", Fixtures.bytes("legacy.rpyc"))
        put("game/broken.rpyc", "RENPY RPC2 garbage".toByteArray())   // must be logged, not crash
        put("game/images/side eileen happy.png", ByteArray(10))
        put("game/music/theme.ogg", ByteArray(100))
        put("game/tl/french/script.rpy", "label start:\n    \"Bonjour\"\n".toByteArray())
        put("renpy/common/00start.rpy", "label _start:\n    \"engine\"\n".toByteArray())
        return root
    }

    @Test
    fun detectsAndParsesFolder() = runBlocking {
        val fs = DirectoryFileSystem(gameDir())
        val (parser, detection) = ParserRegistry(listOf(RenPyParser())).detect(fs)!!
        assertEquals(Engine.RENPY, detection.engine)

        val sink = CollectingSink()
        val ctx = TestContext()
        val summary = parser.parse(fs, ctx, sink)

        assertEquals(setOf("game/script.rpy", "game/chapter.rpy", "game/legacy.rpyc"), sink.scripts.map { it.path }.toSet())
        assertEquals(listOf("game/broken.rpyc"), sink.failed)
        assertEquals(1, summary.scriptsFailed)
        assertEquals(3, summary.scriptsParsed)
        assertTrue(summary.linesFound > 10)

        val imgs = sink.assets.associateBy { it.logicalPath }
        assertTrue(imgs["game/images/side eileen happy.png"]!!.location is AssetLocation.Loose)
        val slice = imgs["game/images/side lucy.png"]!!.location as AssetLocation.ArchiveSlice
        assertEquals("game/archive.rpa", slice.container)
        assertTrue("audio is never indexed as an asset", sink.assets.none { it.logicalPath.endsWith(".ogg") })
        assertEquals(ParsePhase.DONE, ctx.progress.last().phase)
    }

    @Test
    fun incrementalScanSkipsUnchangedFiles() = runBlocking {
        val fs = DirectoryFileSystem(gameDir())
        val first = CollectingSink()
        RenPyParser().parse(fs, TestContext(), first)
        val known = first.fingerprints.toSet()

        val second = CollectingSink()
        val summary = RenPyParser().parse(fs, TestContext(upToDate = { it in known }), second)
        assertEquals(0, second.scripts.size)
        assertEquals(3, summary.scriptsUnchanged)
    }

    @Test
    fun parsesAndroidApk() = runBlocking {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zip ->
            fun stored(name: String, data: ByteArray) {
                zip.putNextEntry(ZipEntry(name).apply {
                    method = ZipEntry.STORED; size = data.size.toLong(); compressedSize = size
                    crc = CRC32().apply { update(data) }.value
                })
                zip.write(data); zip.closeEntry()
            }
            stored("assets/x-game/x-archive.rpa", Fixtures.bytes("archive.rpa"))
            zip.putNextEntry(ZipEntry("assets/x-game/x-legacy.rpyc")); zip.write(Fixtures.bytes("legacy.rpyc")); zip.closeEntry()
            zip.putNextEntry(ZipEntry("assets/x-renpy/x-common/x-00start.rpy")); zip.write("label x:\n \"y\"".toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex")); zip.write(ByteArray(10)); zip.closeEntry()
        }
        val fs = ZipFileSystem(ByteArraySource(bos.toByteArray()), "game.apk")
        val sink = CollectingSink()
        RenPyParser().parse(fs, TestContext(), sink)
        assertEquals(setOf("game/script.rpyc", "game/chapter.rpy", "game/legacy.rpyc"), sink.scripts.map { it.path }.toSet())
        assertTrue(sink.failed.isEmpty())
    }

    @Test
    fun compressedArchiveInsideZipIsSpooled() = runBlocking {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zip ->
            zip.putNextEntry(ZipEntry("game/archive.rpa")); zip.write(Fixtures.bytes("archive.rpa")); zip.closeEntry()
        }
        val tmp = Fixtures.tempDir()
        val sink = CollectingSink()
        RenPyParser().parse(ZipFileSystem(ByteArraySource(bos.toByteArray()), "g.zip"), TestContext(tempDir = tmp), sink)
        assertEquals(2, sink.scripts.size)
        assertEquals("spool file is deleted afterwards", 0, tmp.listFiles()!!.size)
    }

    @Test
    fun avatarResolution() {
        val chars = listOf(
            CharacterDef("e", "Eileen", imageTag = "eileen"),
            CharacterDef("l", "Lucy"),
            CharacterDef("s", "Sylvie", imageTag = "sylvie"),
            CharacterDef("x", "Nobody"),
        )
        val images = listOf(ImageDecl("side eileen happy", "side_eileen_happy.png"))
        val assets = listOf(
            "game/images/side_eileen_happy.png",
            "game/images/eileen happy.png",
            "game/images/side l.png",
            "game/images/sylvie green angry.png",
            "game/images/sylvie green normal.png",
        )
        val r = RenPyAvatarResolver.resolve(chars, images, assets)
        assertEquals("game/images/side_eileen_happy.png", r["e"])
        assertEquals("game/images/side l.png", r["l"])
        assertEquals("game/images/sylvie green normal.png", r["s"])
        assertTrue("x" !in r)
    }

    @Test
    fun logicalPaths() {
        assertEquals("game/script.rpyc", RenPyPaths.logical("assets/x-game/x-script.rpyc"))
        assertEquals(null, RenPyPaths.logical("renpy/common/00start.rpy"))
        assertEquals(null, RenPyPaths.logical("game/tl/french/a.rpy"))
        assertEquals("game/tl/french/a.rpy", RenPyPaths.logical("game/tl/french/a.rpy", includeTranslations = true))
        assertEquals(null, RenPyPaths.logical("game/cache/bytecode.rpyb"))
    }
}
