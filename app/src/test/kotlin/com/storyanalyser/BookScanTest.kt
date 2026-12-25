package com.storyanalyser

import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.domain.TimelineKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Books open only with Book support on; chapters become scenes, quotes dialogue, with pages and pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookScanTest {
    private val app get() = ApplicationProvider.getApplicationContext<StoryApp>()

    private fun epub(dir: File): File {
        val f = File(dir, "night.epub")
        ZipOutputStream(f.outputStream()).use { z ->
            fun put(name: String, body: String) { z.putNextEntry(ZipEntry(name)); z.write(body.toByteArray()); z.closeEntry() }
            put("mimetype", "application/epub+zip")
            put("META-INF/container.xml", """<container><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>""")
            put("content.opf", """<package><metadata><dc:title>One Night</dc:title></metadata><manifest>
                <item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>
                <item id="c2" href="c2.xhtml" media-type="application/xhtml+xml"/>
                <item id="p" href="art.png" media-type="image/png"/></manifest>
                <spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>""")
            val c1 = buildString {
                append("<html><body><h1>The Party</h1>")
                append("<p>Clara met Daniel at the party. She smiled at him.</p>")
                append("<p>&#8220;Do you want to leave?&#8221; asked Daniel.</p>")
                append("<p>&#8220;Yes,&#8221; said Clara.</p>")
                repeat(40) { append("<p>They talked about the city, the rain and the music for a long time while the night went on.</p>") }
                append("</body></html>")
            }
            put("c1.xhtml", c1)
            val c2 = buildString {
                append("<html><body><h1>Her Room</h1><span epub:type=\"pagebreak\" title=\"40\"/>")
                append("<p><img src=\"art.png\"/></p>")
                append("<p>In her room Clara pulled off her dress and Daniel kissed her naked breasts.</p>")
                append("<p>&#8220;Fuck me,&#8221; Clara moaned as he slid his cock into her wet pussy.</p>")
                append("<p>He fucked her hard and she moaned, gasping, her nipples hard, until he came inside her.</p>")
                append("<p>&#8220;Oh god, I'm cumming,&#8221; Clara cried, her pussy clenching around his cock.</p>")
                append("<p>Daniel thrust deeper, groaning, and filled her with his cum.</p>")
                append("<p>Afterwards they lay together and slept.</p>")
                append("</body></html>")
            }
            put("c2.xhtml", c2)
            z.putNextEntry(ZipEntry("art.png")); z.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())); z.closeEntry()
        }
        return f
    }

    @Test
    fun bookNeedsTheSetting() {
        val dir = kotlin.io.path.createTempDirectory("bk").toFile()
        val book = File(dir, "b").apply { mkdirs() }
        File(book, "story.txt").writeText("Chapter 1\n\n“Hello,” said Ann.\n")
        app.prefs.setBooks(false)
        val e = runCatching { runBlocking { app.scanner.scan(GameSource(book.path, "path", "Story")) {} } }.exceptionOrNull()
        assertTrue(e?.message.orEmpty(), e?.message?.contains("Book support") == true)
    }

    @Test
    fun epubBecomesAStory() = runBlocking {
        app.prefs.setBooks(true)
        val dir = kotlin.io.path.createTempDirectory("bk").toFile()
        // the app opens a picked .epub as a zip: here, unpack it into a folder the same way
        val unpacked = File(dir, "night").apply { mkdirs() }
        java.util.zip.ZipFile(epub(dir)).use { z -> z.entries().asSequence().forEach { e -> File(unpacked, e.name).apply { parentFile!!.mkdirs() }.writeBytes(z.getInputStream(e).readBytes()) } }
        val out = app.scanner.scan(GameSource(unpacked.path, "path", "One Night")) {}
        val id = out.gameId
        assertEquals("BOOK", kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.db.scanDao().game(id)!!.engine })
        val rows = app.db.storyDao().timelineFrom(id, 0, 1000)
        val labels = rows.filter { it.kind == TimelineKind.LABEL.ordinal }.map { it.text }
        assertTrue(labels.toString(), labels.any { "The Party" in it } && labels.any { "Her Room" in it })
        val ask = rows.first { it.text.startsWith("Do you want to leave") }
        assertEquals("Daniel", app.db.readDao().character(id, ask.speakerKey!!)?.displayName)
        // pages: the printed page of chapter 2
        val sex = rows.first { it.text.startsWith("Fuck me") }
        assertEquals(40, app.repository.pageOf(id, sex.seq))
        // the picture is shown in the story
        assertTrue(rows.any { it.kind == TimelineKind.SCENE.ordinal && it.attrs?.contains("art.png") == true })
        // the sex scene is found, and its pages are known
        val scenes = app.repository.adultScenes(id)
        assertTrue(scenes.toString(), scenes.any { sex.seq in it.start..it.end })
        val s = scenes.first { sex.seq in it.start..it.end }
        assertNotNull(app.repository.pageRange(id, s.start, s.end))
        // saving the pages
        val saved = com.storyanalyser.data.GameRepository.SavedPages(s.start, s.end, app.repository.pageRange(id, s.start, s.end)!!, "Her Room")
        app.repository.setSaved(id, saved, true)
        assertEquals(listOf(saved), app.repository.savedPages(id))
        app.repository.setSaved(id, saved, false)
        assertTrue(app.repository.savedPages(id).isEmpty())

        // an AI answer replaces a speaker and is kept when the book is read again
        val clara = rows.first { it.text.startsWith("Yes") }.speakerKey!!
        val path = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.db.scanDao().fingerprints(id).first { it.id == ask.fileId }.path }
        app.irStore.appendSpeakerFixes(id, listOf(Triple(path, ask.ordinal, clara)))
        app.scanner.scan(GameSource(unpacked.path, "path", "One Night")) {}
        val again = app.db.storyDao().timelineFrom(id, 0, 1000).first { it.text.startsWith("Do you want to leave") }
        assertEquals(clara, again.speakerKey)
        assertTrue(again.attrs.orEmpty(), again.attrs.orEmpty().contains("ai"))
    }

    @Test
    fun pdfText() {
        // a two-chapter PDF made with PdfBox; read back through the app's PDF source
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(app)
        val dir = kotlin.io.path.createTempDirectory("pdf").toFile()
        val f = File(dir, "tale.pdf")
        com.tom_roush.pdfbox.pdmodel.PDDocument().use { doc ->
            val font = com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA
            val texts = listOf(listOf("Chapter 1", "", "Mia opened the old door slowly."), listOf("Chapter 2", "", "\"Who is there?\" asked Mia."))
            for (lines in texts) {
                val page = com.tom_roush.pdfbox.pdmodel.PDPage()
                doc.addPage(page)
                com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page).use { cs ->
                    var y = 700f
                    for (l in lines) {
                        if (l.isNotEmpty()) { cs.beginText(); cs.setFont(font, 12f); cs.newLineAtOffset(72f, y); cs.showText(l); cs.endText() }
                        y -= 30f
                    }
                }
            }
            doc.save(f)
        }
        com.storyanalyser.book.AndroidPdf(app, f).use { pdf ->
            assertEquals(2, pdf.pageCount)
            assertTrue(pdf.text(0), pdf.text(0).contains("Mia opened the old door slowly."))
            val book = com.storyanalyser.parser.book.PdfReader.read(pdf, "tale", "tale.pdf", f.length())
            assertEquals(listOf("Chapter 1", "Chapter 2"), book.chapters.map { it.title })
            assertEquals(2, book.chapters[1].blocks.first().page)
        }
    }
}
