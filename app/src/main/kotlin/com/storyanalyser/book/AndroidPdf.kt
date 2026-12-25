package com.storyanalyser.book

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.storyanalyser.core.io.VirtualEntry
import com.storyanalyser.parser.book.PdfSource
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * PDFs for the book reader: text and bookmarks from PdfBox, page pictures from Android's
 * PdfRenderer, and the text of scanned pages from ML Kit (on device).
 */
class AndroidPdf(private val context: Context, private val file: File) : PdfSource {
    private val doc: PDDocument
    private val renderer: PdfRenderer?
    private val fd: ParcelFileDescriptor?

    init {
        PDFBoxResourceLoader.init(context.applicationContext)
        doc = PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly())
        fd = runCatching { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
        renderer = fd?.let { runCatching { PdfRenderer(it) }.getOrNull() }
    }

    private val stripper = PDFTextStripper().apply {
        sortByPosition = true
        // an empty line before each paragraph PdfBox detects (indent / spacing)
        paragraphStart = "\n"
        lineSeparator = "\n"
    }

    override val pageCount: Int get() = doc.numberOfPages
    override val title: String? get() = runCatching { doc.documentInformation?.title }.getOrNull()

    override fun text(page: Int): String = synchronized(doc) {
        stripper.startPage = page + 1
        stripper.endPage = page + 1
        runCatching { stripper.getText(doc) }.getOrDefault("")
    }

    override fun outline(): List<Pair<Int, String>> {
        val root = runCatching { doc.documentCatalog.documentOutline }.getOrNull() ?: return emptyList()
        val out = ArrayList<Pair<Int, String>>()
        fun walk(node: PDOutlineNode, depth: Int) {
            for (item in node.children()) {
                val page = runCatching { item.findDestinationPage(doc) }.getOrNull()
                val idx = page?.let { doc.pages.indexOf(it) } ?: -1
                if (idx >= 0 && !item.title.isNullOrBlank()) out += idx to item.title
                // parts and chapters: two levels are enough
                if (depth < 1) walk(item, depth + 1)
            }
        }
        walk(root, 0)
        // when the second level is much finer (sections), keep the first level only
        return out
    }

    override fun pictureCoverage(page: Int): Float = synchronized(doc) {
        runCatching {
            val p = doc.getPage(page)
            val box = p.mediaBox
            val area = (box.width * box.height).coerceAtLeast(1f)
            val engine = ImageArea(p)
            engine.processPage(p)
            (engine.covered / area).coerceIn(0f, 1f)
        }.getOrDefault(0f)
    }

    override fun ocr(page: Int): String? {
        val bmp = render(page, 1600) ?: return null
        return try {
            val result = Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, 0)), 60, TimeUnit.SECONDS)
            result.textBlocks.joinToString("\n\n") { b -> b.lines.joinToString("\n") { it.text } }
        } catch (e: Exception) {
            Log.w("AndroidPdf", "OCR failed on page ${page + 1}: ${e.message}")
            null
        } finally {
            bmp.recycle()
        }
    }

    fun render(page: Int, width: Int): Bitmap? = synchronized(this) {
        val r = renderer ?: return null
        if (page !in 0 until r.pageCount) return null
        r.openPage(page).use { p ->
            val w = width
            val h = (w.toFloat() * p.height / p.width.coerceAtLeast(1)).toInt().coerceIn(1, w * 3)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bmp
        }
    }

    private val recognizerLazy = lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val recognizer by recognizerLazy

    override fun close() {
        if (recognizerLazy.isInitialized()) runCatching { recognizer.close() }
        runCatching { doc.close() }
        runCatching { renderer?.close() }
        runCatching { fd?.close() }
    }

    /** Sums the page area covered by drawn images. */
    private class ImageArea(page: PDPage) : PDFGraphicsStreamEngine(page) {
        var covered = 0f
        override fun drawImage(pdImage: PDImage?) {
            val m = graphicsState.currentTransformationMatrix
            covered += kotlin.math.abs(m.scalingFactorX * m.scalingFactorY)
        }
        override fun appendRectangle(p0: PointF?, p1: PointF?, p2: PointF?, p3: PointF?) = Unit
        override fun clip(windingRule: android.graphics.Path.FillType?) = Unit
        override fun moveTo(x: Float, y: Float) = Unit
        override fun lineTo(x: Float, y: Float) = Unit
        override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) = Unit
        override fun getCurrentPoint(): PointF = PointF(0f, 0f)
        override fun closePath() = Unit
        override fun endPath() = Unit
        override fun strokePath() = Unit
        override fun fillPath(windingRule: android.graphics.Path.FillType?) = Unit
        override fun fillAndStrokePath(windingRule: android.graphics.Path.FillType?) = Unit
        override fun shadingFill(shadingName: COSName?) = Unit
    }

    companion object {
        /** Copies a picked PDF to a local file (PdfBox and PdfRenderer need one) unless it is one already. */
        fun localCopy(entry: VirtualEntry, dir: File, name: String): File {
            dir.mkdirs()
            val f = File(dir, name)
            if (f.isFile && f.length() == entry.size) return f
            val tmp = File(dir, "$name.part")
            entry.openStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }
            tmp.renameTo(f)
            return f
        }

        fun jpeg(bmp: Bitmap): ByteArray = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
    }
}

/** Renders PDF pages for the image loader, keeping the last opened book open. */
class PdfPages {
    private var file: File? = null
    private var fd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null

    @Synchronized
    fun render(f: File, page: Int, width: Int = 1400): ByteArray? {
        if (file != f) {
            runCatching { renderer?.close() }; runCatching { fd?.close() }
            fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(fd!!)
            file = f
        }
        val r = renderer ?: return null
        if (page !in 0 until r.pageCount) return null
        val bmp = r.openPage(page).use { p ->
            val h = (width.toFloat() * p.height / p.width.coerceAtLeast(1)).toInt().coerceIn(1, width * 3)
            Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888).also {
                it.eraseColor(Color.WHITE)
                p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
        return try { AndroidPdf.jpeg(bmp) } finally { bmp.recycle() }
    }
}
