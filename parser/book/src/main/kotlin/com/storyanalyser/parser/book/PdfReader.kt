package com.storyanalyser.parser.book

import java.io.Closeable

/**
 * What the book parser needs from a PDF library. The app provides it (PdfBox for text, Android's
 * renderer for pictures, ML Kit for scanned pages); tests use a fake.
 */
interface PdfSource : Closeable {
    val pageCount: Int
    val title: String?

    /** Page text in reading order; paragraphs separated by an empty line. 0-based [page]. */
    fun text(page: Int): String

    /** Bookmarks: 0-based page -> title, in order. */
    fun outline(): List<Pair<Int, String>>

    /** Share of the page covered by pictures, 0..1. */
    fun pictureCoverage(page: Int): Float

    /** Text read from the page image (OCR), or null when not available. Slow: only for pages without text. */
    fun ocr(page: Int): String?
}

/** PDF -> book: drops running headers, footers and page numbers, rejoins paragraphs split across pages. */
object PdfReader {
    /** Logical path of a page picture; the asset's decoder renders the page. */
    fun pagePicture(page: Int) = "pdf/page-%04d.png".format(page + 1)
    const val DECODER = "pdfpage:"

    fun read(src: PdfSource, name: String, fsPath: String, size: Long, onPage: (Int, Int, Boolean) -> Unit = { _, _, _ -> }): BookDoc {
        val n = src.pageCount
        val pages = ArrayList<List<String>>(n) // lines per page, blank line = paragraph break
        val pictures = LinkedHashMap<Int, List<String>>()
        val pics = ArrayList<BookPicture>()
        for (p in 0 until n) {
            var t = runCatching { src.text(p) }.onFailure { com.storyanalyser.core.io.Problems.report("Book", fsPath, com.storyanalyser.core.io.Problems.Kind.PARTLY, "Text of page ${p + 1} can't be read", it) }.getOrDefault("")
            val letters = t.count { it.isLetter() }
            val cover = runCatching { src.pictureCoverage(p) }.getOrDefault(0f)
            var scanned = false
            if (letters < 30 && cover > 0.5f) {
                // a scanned page: read its text from the picture
                val o = src.ocr(p)
                if (o != null && o.count { it.isLetter() } >= 30) { t = o; scanned = true }
            }
            onPage(p, n, scanned)
            pages += t.replace("\r\n", "\n").replace('\r', '\n').replace(' ', '\n').split('\n')
            // pages that are mostly a picture (illustrations, plates) are shown as pictures
            if (!scanned && cover >= 0.25f) {
                val logical = pagePicture(p)
                pictures[p + 1] = listOf(logical)
                pics += BookPicture(logical, fsPath, size, DECODER + p)
            }
        }
        val running = runningLines(pages)
        val paras = ArrayList<Pair<String, Int>>()
        for ((i, lines) in pages.withIndex()) {
            val cur = ArrayList<String>()
            var first = true
            fun flush() {
                if (cur.isEmpty()) return
                val text = Texts.joinLines(cur)
                cur.clear()
                if (text.isEmpty()) return
                val last = paras.lastOrNull()
                // a paragraph cut by the page break continues on the next page
                if (first && last != null && last.second < i + 1 && !endsSentence(last.first) && text[0].isLowerCase()) {
                    paras[paras.size - 1] = Texts.joinLines(listOf(last.first, text)) to last.second
                } else paras += text to (i + 1)
                first = false
            }
            for ((k, raw) in lines.withIndex()) {
                val l = raw.trim()
                if (l.isEmpty()) { flush(); continue }
                if ((k < 3 || k >= lines.size - 3) && (norm(l) in running || pageNumber.matches(l))) continue
                cur += l
            }
            flush()
        }
        val outline = runCatching { src.outline() }.getOrDefault(emptyList()).filter { it.first in 0 until n }.sortedBy { it.first }
        val title = src.title?.takeIf { it.isNotBlank() } ?: name
        if (outline.size >= 2) return byOutline(title, paras, outline, pictures, pics)
        val doc = TextReader.split(title, paras, realPages = true, pictures = pictures)
        if (doc.chapters.size >= 2) return doc.copy(pictures = pics)
        // no chapters found: sections of 20 pages
        val chunks = paras.groupBy { (it.second - 1) / 20 }
        val chapters = chunks.entries.sortedBy { it.key }.map { (k, ps) ->
            val from = k * 20 + 1
            val blocks = ArrayList<Block>()
            for (pp in ps) blocks += Block.Para(pp.first, pp.second)
            for ((pg, list) in pictures) if ((pg - 1) / 20 == k) list.forEach { blocks += Block.Picture(it, pg) }
            Chapter("Pages $from–${minOf(from + 19, n)}", blocks.sortedBy { it.page })
        }
        return BookDoc(title, chapters, realPages = true, pictures = pics)
    }

    private fun byOutline(title: String, paras: List<Pair<String, Int>>, outline: List<Pair<Int, String>>, pictures: Map<Int, List<String>>, pics: List<BookPicture>): BookDoc {
        val starts = outline.map { (it.first + 1) to Texts.clean(it.second) }.distinctBy { it.first }
        val chapters = ArrayList<Chapter>()
        val front = paras.filter { it.second < starts.first().first }
        if (front.isNotEmpty()) chapters += Chapter("Front matter", front.map { Block.Para(it.first, it.second) })
        for ((i, s) in starts.withIndex()) {
            val end = starts.getOrNull(i + 1)?.first ?: Int.MAX_VALUE
            val blocks = ArrayList<Block>()
            paras.filter { it.second >= s.first && it.second < end }.forEach { (t, pg) ->
                // the chapter title printed at the top of its first page
                if (!(pg == s.first && blocks.isEmpty() && Texts.clean(t).equals(s.second, ignoreCase = true))) blocks += Block.Para(t, pg)
            }
            pictures.filterKeys { it >= s.first && it < end }.forEach { (pg, l) -> l.forEach { blocks += Block.Picture(it, pg) } }
            if (blocks.isNotEmpty()) chapters += Chapter(s.second, blocks.sortedBy { it.page })
        }
        return BookDoc(title, chapters, realPages = true, pictures = pics)
    }

    private val pageNumber = Regex("""^(?:page\s+)?[\divxlc]{1,5}(?:\s+of\s+\d+)?$""", RegexOption.IGNORE_CASE)
    private fun norm(l: String) = l.lowercase().replace(Regex("""\d+"""), "#").replace(Regex("""\s+"""), " ").trim()
    private fun endsSentence(t: String) = t.trimEnd().lastOrNull()?.let { it in ".!?\"”’)…:;" } ?: true

    /** Header/footer lines: the same text (numbers ignored) at the top or bottom of many pages. */
    private fun runningLines(pages: List<List<String>>): Set<String> {
        if (pages.size < 6) return emptySet()
        val counts = HashMap<String, Int>()
        for (lines in pages) {
            val nonBlank = lines.map { it.trim() }.filter { it.isNotEmpty() }
            (nonBlank.take(2) + nonBlank.takeLast(2)).map(::norm).toSet().forEach { counts[it] = (counts[it] ?: 0) + 1 }
        }
        return counts.filter { (k, v) -> v * 10 >= pages.size * 3 && k.length <= 80 }.keys
    }
}
