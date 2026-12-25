package com.storyanalyser.book

import android.net.Uri
import com.storyanalyser.StoryApp
import com.storyanalyser.data.GameRepository
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.domain.TimelineKind
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Exports the pages a user saved from a book: a PDF keeps its own pages (pictures and layout as
 * printed); EPUB and text books become a small EPUB of those passages with their pictures.
 */
object BookExport {
    enum class Format(val mime: String, val ext: String) { PDF("application/pdf", "pdf"), EPUB("application/epub+zip", "epub") }

    /** PDF for PDF books, EPUB otherwise. */
    suspend fun formatOf(app: StoryApp, gameId: Long): Format = withContext(Dispatchers.IO) {
        val g = app.db.scanDao().game(gameId) ?: return@withContext Format.EPUB
        StoryApp.openSource(app, GameSource(g.sourceUri, g.sourceKind, g.displayName)).use { fs ->
            val files = fs.entries().take(3).toList()
            if (files.size == 1 && files[0].path.endsWith(".pdf", true)) Format.PDF else Format.EPUB
        }
    }

    suspend fun export(app: StoryApp, gameId: Long, saved: List<GameRepository.SavedPages>, to: Uri): Int = withContext(Dispatchers.IO) {
        val out = app.contentResolver.openOutputStream(to) ?: error("Cannot write the file")
        out.use { o -> if (formatOf(app, gameId) == Format.PDF) pdf(app, gameId, saved, o) else epub(app, gameId, saved, o) }
    }

    private fun pdf(app: StoryApp, gameId: Long, saved: List<GameRepository.SavedPages>, o: OutputStream): Int {
        PDFBoxResourceLoader.init(app)
        val g = app.db.scanDao().game(gameId)!!
        return StoryApp.openSource(app, GameSource(g.sourceUri, g.sourceKind, g.displayName)).use { fs ->
            val entry = fs.entries().first()
            PDDocument.load(app.bookFile(entry), MemoryUsageSetting.setupTempFileOnly()).use { src ->
                PDDocument().use { dst ->
                    val pages = saved.sortedBy { it.start }.flatMap { it.pages.toList() }.distinct().filter { it in 1..src.numberOfPages }
                    for (p in pages) dst.importPage(src.getPage(p - 1))
                    dst.documentInformation.title = (src.documentInformation?.title ?: g.displayName) + " · saved pages"
                    dst.save(o)
                    pages.size
                }
            }
        }
    }

    private suspend fun epub(app: StoryApp, gameId: Long, saved: List<GameRepository.SavedPages>, o: OutputStream): Int {
        val g = app.db.scanDao().game(gameId)!!
        val names = app.db.scanDao().charactersOf(gameId).associate { it.charKey to it.displayName }
        val z = ZipOutputStream(o)
        // the mimetype comes first and is stored uncompressed
        val mt = "application/epub+zip".toByteArray()
        z.putNextEntry(ZipEntry("mimetype").apply { method = ZipEntry.STORED; size = mt.size.toLong(); compressedSize = mt.size.toLong(); crc = CRC32().also { it.update(mt) }.value })
        z.write(mt); z.closeEntry()
        fun put(name: String, body: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(body); z.closeEntry() }
        put("META-INF/container.xml", """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
        val manifest = StringBuilder()
        val spine = StringBuilder()
        val nav = StringBuilder()
        val images = LinkedHashMap<String, String>() // asset -> file name
        val list = saved.sortedBy { it.start }
        for ((i, s) in list.withIndex()) {
            val rows = app.db.scanDao().timelineChunk(gameId, s.start, listOf(TimelineKind.SAY, TimelineKind.NARRATION, TimelineKind.SCENE).map { it.ordinal }, 5000).takeWhile { it.seq <= s.end }
            val body = StringBuilder()
            val pages = if (s.pages.first == s.pages.last) "p. ${s.pages.first}" else "pp. ${s.pages.first}–${s.pages.last}"
            body.append("<h1>").append(esc(s.title)).append("</h1><p class=\"pages\">").append(pages).append("</p>")
            for (r in rows) when (TimelineKind.entries[r.kind]) {
                TimelineKind.SCENE -> {
                    val asset = r.attrs?.takeIf { it.startsWith("img=") }?.removePrefix("img=")?.substringBefore(';') ?: continue
                    val file = images.getOrPut(asset) {
                        val bytes = app.assets.open(gameId, asset)?.use { it.readBytes() } ?: return@getOrPut ""
                        val ext = asset.substringAfterLast('.', "jpg").lowercase().let { if (it in setOf("png", "jpg", "jpeg", "gif", "webp")) it else "jpg" }
                        val n = "img${images.size + 1}.$ext"
                        put("OEBPS/images/$n", bytes)
                        n
                    }
                    if (file.isNotEmpty()) body.append("<p class=\"pic\"><img src=\"images/").append(file).append("\" alt=\"\"/></p>")
                }
                TimelineKind.SAY -> {
                    val who = r.speakerKey?.let { names[it] }
                    body.append("<p>“").append(esc(r.text)).append("”").append(if (who != null) " <span class=\"who\">— ${esc(who)}</span>" else "").append("</p>")
                }
                else -> body.append("<p>").append(esc(r.text)).append("</p>")
            }
            val id = "s${i + 1}"
            put("OEBPS/$id.xhtml", xhtml(s.title, body.toString()).toByteArray())
            manifest.append("<item id=\"$id\" href=\"$id.xhtml\" media-type=\"application/xhtml+xml\"/>")
            spine.append("<itemref idref=\"$id\"/>")
            nav.append("<li><a href=\"$id.xhtml\">").append(esc("${s.title} · $pages")).append("</a></li>")
        }
        images.values.filter { it.isNotEmpty() }.forEachIndexed { k, n ->
            val type = when (n.substringAfterLast('.')) { "png" -> "image/png"; "gif" -> "image/gif"; "webp" -> "image/webp"; else -> "image/jpeg" }
            manifest.append("<item id=\"i$k\" href=\"images/$n\" media-type=\"$type\"/>")
        }
        put("OEBPS/nav.xhtml", xhtml("Contents", "<nav epub:type=\"toc\" id=\"toc\"><h1>Contents</h1><ol>$nav</ol></nav>").toByteArray())
        val title = esc(g.displayName + " · saved pages")
        put("OEBPS/content.opf", """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:identifier id="id">story-analyser-$gameId-${System.currentTimeMillis()}</dc:identifier><dc:title>$title</dc:title><dc:language>en</dc:language>
<meta property="dcterms:modified">${java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date())}</meta></metadata>
<manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>$manifest</manifest><spine>$spine</spine></package>""".toByteArray())
        z.finish()
        return list.sumOf { it.pages.last - it.pages.first + 1 }
    }

    private fun xhtml(title: String, body: String) = """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>${esc(title)}</title>
<style>body{font-family:serif;line-height:1.5} .pages{color:#888;font-size:.9em} .who{color:#888;font-size:.9em} .pic img{max-width:100%}</style></head><body>$body</body></html>"""

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
