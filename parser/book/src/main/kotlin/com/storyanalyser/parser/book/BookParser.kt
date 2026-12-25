package com.storyanalyser.parser.book

import com.storyanalyser.core.io.VirtualEntry
import com.storyanalyser.core.io.VirtualFileSystem
import com.storyanalyser.core.model.AssetKind
import com.storyanalyser.core.model.AssetLocation
import com.storyanalyser.core.model.AssetRef
import com.storyanalyser.core.model.Engine
import com.storyanalyser.core.model.FileFingerprint
import com.storyanalyser.parser.api.Detection
import com.storyanalyser.parser.api.GameParser
import com.storyanalyser.parser.api.ParseContext
import com.storyanalyser.parser.api.ParsePhase
import com.storyanalyser.parser.api.ParseProgress
import com.storyanalyser.parser.api.ParseSummary
import com.storyanalyser.parser.api.StorySink

/**
 * Books: EPUB, PDF and plain text. Off unless [enabled] (Settings › Book support). A book becomes a
 * story whose scenes are its chapters; see [BookConverter].
 */
class BookParser(
    private val enabled: () -> Boolean = { true },
    /** Opens a PDF for reading; null when this build cannot read PDFs. */
    private val openPdf: ((VirtualEntry, ParseContext) -> PdfSource)? = null,
) : GameParser {
    override val id = "book"
    override val displayName = "Book"

    private enum class Kind { EPUB, PDF, TEXT }

    private fun kindOf(fs: VirtualFileSystem): Pair<Kind, VirtualEntry?>? {
        val first = fs.entries().take(4000).toList()
        if (first.any { it.path == "META-INF/container.xml" } && (first.any { it.path.endsWith(".opf", true) } || first.any { it.path == "mimetype" }))
            return Kind.EPUB to null
        // a single file: a picked PDF or text document
        val files = first.filter { !it.path.substringAfterLast('/').startsWith(".") }
        if (files.size != 1) return null
        val e = files[0]
        return when (e.path.substringAfterLast('.').lowercase()) {
            "pdf" -> if (openPdf != null) Kind.PDF to e else null
            "txt", "text" -> Kind.TEXT to e
            else -> null
        }
    }

    override fun detect(fs: VirtualFileSystem): Detection? {
        if (!enabled()) return null
        val (kind, _) = kindOf(fs) ?: return null
        return Detection(Engine.BOOK, 0.97f, "Book (${kind.name.lowercase()})")
    }

    override suspend fun parse(fs: VirtualFileSystem, ctx: ParseContext, sink: StorySink): ParseSummary {
        val (kind, entry) = kindOf(fs) ?: return ParseSummary(Engine.BOOK, 0, 0, 0, 0, 0)
        ctx.reportProgress(ParseProgress(ParsePhase.PARSING, 0, 1, 0, 1, "Reading the book"))
        val name = (entry?.path ?: fs.name).substringAfterLast('/').substringBeforeLast('.')
        val doc = when (kind) {
            Kind.EPUB -> EpubReader(fs).read()
            Kind.TEXT -> TextReader.read(name, TextReader.decode(entry!!.openStream().use { it.readBytes() }))
            Kind.PDF -> openPdf!!(entry!!, ctx).use { src ->
                var scanned = 0
                PdfReader.read(src, name, entry.path, entry.size) { p, n, ocr ->
                    if (ocr) scanned++
                    val label = if (scanned > 0) "Page ${p + 1} of $n · $scanned scanned pages read" else "Page ${p + 1} of $n"
                    ctx.reportProgress(ParseProgress(ParsePhase.PARSING, p + 1, n, (p + 1).toLong(), n.toLong(), label))
                }
            }
        }
        ctx.reportProgress(ParseProgress(ParsePhase.PARSING, 0, 1, 0, 1, "Finding who says what"))
        val conv = BookConverter.convert(doc)
        for (pic in doc.pictures) {
            sink.onAsset(AssetRef(pic.logicalPath, AssetKind.IMAGE, AssetLocation.Loose(pic.fsPath), pic.size, pic.decoder))
        }
        val base = entry ?: fs.entries().firstOrNull { it.path.endsWith(".opf", true) }
        val stamp = (base?.lastModified ?: 0L) xor (base?.size ?: 0L) xor VERSION
        for (s in conv.scripts) sink.onScript(s, FileFingerprint(s.path, s.nodes.size.toLong(), stamp))
        ctx.reportProgress(ParseProgress(ParsePhase.DONE, 1, 1, 1, 1))
        return ParseSummary(Engine.BOOK, conv.scripts.size, 0, 0, doc.pictures.size, conv.lines)
    }

    companion object {
        /** Bump when the conversion changes, so books are read again. */
        const val VERSION = 1L
    }
}
