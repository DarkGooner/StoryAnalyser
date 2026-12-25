package com.storyanalyser.parser.book

import com.storyanalyser.core.io.DirectoryFileSystem
import com.storyanalyser.core.io.FileChannelSource
import com.storyanalyser.core.io.ZipFileSystem
import com.storyanalyser.core.model.AssetRef
import com.storyanalyser.core.model.FileFingerprint
import com.storyanalyser.core.model.LabelNode
import com.storyanalyser.core.model.ParsedScript
import com.storyanalyser.core.model.SayNode
import com.storyanalyser.core.model.SceneNode
import com.storyanalyser.core.model.StoryNodes
import com.storyanalyser.parser.api.NoOpLogger
import com.storyanalyser.parser.api.ParseContext
import com.storyanalyser.parser.api.ParseProgress
import com.storyanalyser.parser.api.StorySink
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BookParserTest {
    private val tmp = kotlin.io.path.createTempDirectory("book").toFile()

    private class Collect : StorySink {
        val scripts = ArrayList<ParsedScript>()
        val assets = ArrayList<AssetRef>()
        override suspend fun onScript(script: ParsedScript, fingerprint: FileFingerprint) { synchronized(scripts) { scripts += script } }
        override suspend fun onAsset(asset: AssetRef) { assets += asset }
    }

    private val ctx = object : ParseContext {
        override val parallelism = 2
        override val tempDir = tmp
        override val logger = NoOpLogger
        override fun reportProgress(progress: ParseProgress) = Unit
    }

    private fun lines(s: Collect): List<SayNode> = s.scripts.sortedBy { it.path }.flatMap { sc -> ArrayList<SayNode>().also { l -> StoryNodes.walk(sc.nodes) { if (it is SayNode) l += it } } }
    private fun name(s: Collect, n: SayNode) = s.scripts.flatMap { it.characters }.firstOrNull { it.id == n.speakerId }?.name

    private val story = """
        CHAPTER I.

        Anna came into the room. She was tired.

        “Where have you been?” asked Tom.

        “At the market,” said Anna. “It was busy.”

        “Did you buy bread?”

        “I did.”

        Tom laughed. “Good,” he said.

        CHAPTER II.

        The next morning Anna walked to the river with Tom.

        “It is cold,” she said.
    """.trimIndent()

    @Test
    fun plainText() = runBlocking {
        val dir = File(tmp, "txt").apply { mkdirs() }
        File(dir, "Anna.txt").writeText(story)
        val fs = DirectoryFileSystem(dir)
        val p = BookParser()
        assertTrue(p.detect(fs) != null)
        assertNull(BookParser(enabled = { false }).detect(fs))
        val sink = Collect()
        p.parse(fs, ctx, sink)
        assertEquals(2, sink.scripts.size)
        assertEquals("CHAPTER I", (sink.scripts.minBy { it.path }.nodes[0] as LabelNode).title)
        val l = lines(sink)
        fun who(text: String) = name(sink, l.first { it.text.startsWith(text) })
        assertEquals("Tom", who("Where have you been?"))
        assertEquals("Anna", who("At the market,"))
        // "At the market," said Anna. "It was busy." -> one line
        assertTrue(l.any { it.text == "At the market, It was busy." })
        // turn-taking: Tom, then Anna
        assertEquals("Tom", who("Did you buy bread?"))
        assertEquals("Anna", who("I did."))
        assertEquals("Tom", who("Good"))
        // "she said" in a new chapter: the woman nearby
        assertEquals("Anna", who("It is cold"))
        // the tag is not kept as narration
        assertTrue(l.none { it.text.contains("asked Tom") })
        assertTrue(l.any { it.isNarration && it.text.startsWith("Anna came into the room") })
    }

    private fun epub(): File {
        val f = File(tmp, "book.epub")
        ZipOutputStream(f.outputStream()).use { z ->
            fun put(name: String, body: String) { z.putNextEntry(ZipEntry(name)); z.write(body.toByteArray()); z.closeEntry() }
            fun putBytes(name: String, body: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(body); z.closeEntry() }
            put("mimetype", "application/epub+zip")
            put("META-INF/container.xml", """<?xml version="1.0"?><container><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            put("OEBPS/content.opf", """<?xml version="1.0" encoding="UTF-8"?>
                <package><metadata><dc:title>The River</dc:title></metadata>
                <manifest>
                  <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                  <item id="c1" href="text/c1.xhtml" media-type="application/xhtml+xml"/>
                  <item id="c2" href="text/c2.xhtml" media-type="application/xhtml+xml"/>
                  <item id="img" href="images/river%20map.png" media-type="image/png"/>
                </manifest>
                <spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>""")
            put("OEBPS/nav.xhtml", """<html><body><nav epub:type="toc"><ol>
                <li><a href="text/c1.xhtml">One: Morning</a></li>
                <li><a href="text/c2.xhtml#start">Two: The Map</a></li></ol></nav></body></html>""")
            put("OEBPS/text/c1.xhtml", """<html><head><title>x</title><style>p{}</style></head><body>
                <h1>One: Morning</h1>
                <p>Mara woke early.<span epub:type="pagebreak" title="2"/> The sun was up.</p>
                <p>&#8220;Get up,&#8221; said Mara. &#8220;We&#8217;re late.&#8221;</p>
                <p>&#8220;Five more minutes,&#8221; Joel muttered.</p>
                </body></html>""")
            put("OEBPS/text/c2.xhtml", """<html><body><section id="start"><h2>Two: The Map</h2>
                <p>Joel unrolled the map.</p>
                <div class="fig"><img src="../images/river%20map.png" alt="map"/></div>
                <p>&#8220;Here,&#8221; he said.</p></section></body></html>""")
            putBytes("OEBPS/images/river map.png", byteArrayOf(1, 2, 3))
        }
        return f
    }

    @Test
    fun epubBook() = runBlocking {
        val fs = ZipFileSystem(FileChannelSource.open(epub()), "book.epub")
        val p = BookParser()
        assertTrue(p.detect(fs) != null)
        val sink = Collect()
        p.parse(fs, ctx, sink)
        val titles = sink.scripts.sortedBy { it.path }.map { (it.nodes[0] as LabelNode).title }
        assertEquals(listOf("One: Morning", "Two: The Map"), titles)
        val l = lines(sink)
        // printed page numbers are kept
        assertEquals(2, l.first { it.text.startsWith("Get up") }.line)
        assertEquals("Mara", name(sink, l.first { it.text.startsWith("Get up") }))
        assertEquals("Joel", name(sink, l.first { it.text.startsWith("Five more") }))
        assertEquals("Joel", name(sink, l.first { it.text.startsWith("Here") }))
        // the heading is the chapter title, not a line
        assertTrue(l.none { it.text == "One: Morning" })
        // the picture is in the story and in the assets
        assertEquals(listOf("OEBPS/images/river map.png"), sink.assets.map { it.logicalPath })
        val scene = sink.scripts.flatMap { s -> ArrayList<SceneNode>().also { o -> StoryNodes.walk(s.nodes) { if (it is SceneNode) o += it } } }.single()
        val decl = sink.scripts.flatMap { it.images }.single { it.name == scene.image }
        assertEquals("OEBPS/images/river map.png", decl.assetPath)
    }

    private class FakePdf(val pages: List<String>, val covers: Map<Int, Float> = emptyMap(), val scans: Map<Int, String> = emptyMap(), val bookmarks: List<Pair<Int, String>> = emptyList()) : PdfSource {
        override val pageCount get() = pages.size
        override val title: String? = "Fake"
        override fun text(page: Int) = pages[page]
        override fun outline() = bookmarks
        override fun pictureCoverage(page: Int) = covers[page] ?: 0f
        override fun ocr(page: Int) = scans[page]
        override fun close() = Unit
    }

    @Test
    fun pdfBook() {
        val pages = (0 until 8).map { i ->
            val body = when (i) {
                0 -> "Chapter 1\n\nLena opened the door. The hall was dark and the stairs\ncreaked under her feet as she climbed to the attic, where"
                1 -> "the old trunk waited.\n\n“Who is there?” called Lena."
                3 -> ""
                5 -> "Chapter 2\n\nMorning came."
                else -> "Lena kept reading the letters, one by one, until the light went."
            }
            "THE ATTIC\n$body\n${i + 1}"
        }
        val doc = PdfReader.read(FakePdf(pages, covers = mapOf(3 to 0.9f, 6 to 0.4f), scans = mapOf(3 to "Scanned text of the third page, read by OCR from the image.")), "attic", "attic.pdf", 100)
        assertEquals(listOf("Chapter 1", "Chapter 2"), doc.chapters.map { it.title })
        val paras = doc.chapters.flatMap { it.blocks }.filterIsInstance<Block.Para>()
        // header and page numbers dropped; the paragraph split by the page break is joined, on its first page
        assertTrue(paras.none { it.text.contains("THE ATTIC") })
        val joined = paras.first { it.text.startsWith("Lena opened") }
        assertTrue(joined.text.endsWith("where the old trunk waited."))
        assertEquals(1, joined.page)
        // the scanned page was read; the illustrated page is a picture
        assertTrue(paras.any { it.text.startsWith("Scanned text") && it.page == 4 })
        val pics = doc.chapters.flatMap { it.blocks }.filterIsInstance<Block.Picture>()
        assertEquals(listOf(7), pics.map { it.page })
        assertEquals("pdfpage:6", doc.pictures.single().decoder)
    }

    @Test
    fun pdfOutline() {
        val pages = listOf("Title page", "Part one text here.", "More text.", "Part two text here.")
        val doc = PdfReader.read(FakePdf(pages, bookmarks = listOf(1 to "Part One", 3 to "Part Two")), "x", "x.pdf", 1)
        assertEquals(listOf("Front matter", "Part One", "Part Two"), doc.chapters.map { it.title })
    }
}
