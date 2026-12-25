package com.storyanalyser.parser.book

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Plain-text books: paragraphs are separated by blank lines (or, in files without blank lines, by
 * line breaks); chapters start at headings such as "CHAPTER IV." or "Prologue". Project Gutenberg's
 * licence header and footer are dropped.
 */
object TextReader {
    private val heading = Regex(
        """^\s*(?:(?:chapter|chap\.|book|part|volume|letter|canto|act|section)\s+(?:[0-9]+|[ivxlcdm]+\b|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|[a-z]+teen|twenty[\w-]*|thirty[\w-]*|forty[\w-]*|fifty[\w-]*|first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|last)\b.*|prologue|epilogue|preface|introduction|afterword|interlude|foreword)\s*[.:]?\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val bareNumber = Regex("""^\s*(?:[0-9]{1,3}|[IVXLC]{1,7})\s*\.?\s*$""")

    fun decode(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, Charsets.UTF_16LE).drop(1)
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, Charsets.UTF_16BE).drop(1)
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            String(bytes, charset("windows-1252"))
        }
    }

    fun read(name: String, text: String): BookDoc {
        var lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        // Project Gutenberg wrapper
        val start = lines.indexOfFirst { it.startsWith("*** START OF") || it.startsWith("***START OF") }
        if (start >= 0) lines = lines.drop(start + 1)
        val end = lines.indexOfFirst { it.startsWith("*** END OF") || it.startsWith("***END OF") || it.startsWith("End of the Project Gutenberg") || it.startsWith("End of Project Gutenberg") }
        if (end >= 0) lines = lines.take(end)
        // the NLTK copies start with "[Title by Author Year]"
        var title = name
        lines.firstOrNull { it.isNotBlank() }?.let { first ->
            if (first.startsWith("[") && first.trimEnd().endsWith("]")) { title = first.trim().removeSurrounding("[", "]").substringBefore(" by ").trim(); lines = lines.drop(lines.indexOf(first) + 1) }
        }
        val blank = lines.count { it.isBlank() }
        val byBlank = blank * 20 > lines.size // a blank line every 20 lines or more often
        val paras = ArrayList<String>()
        val cur = ArrayList<String>()
        fun flush() { if (cur.isNotEmpty()) { paras += Texts.joinLines(cur); cur.clear() } }
        for (l in lines) {
            if (l.isBlank()) { flush(); continue }
            if (!byBlank) { flush(); cur += l; continue }
            // a heading on its own line inside a block still starts a paragraph of its own
            if (heading.matches(l) && cur.isEmpty()) { cur += l; flush(); continue }
            cur += l
        }
        flush()
        return split(title, paras.filter { it.isNotBlank() }.map { it to 0 }, realPages = false)
    }

    fun isHeading(p: String) = p.length <= 80 && heading.matches(p)

    /**
     * Groups paragraphs into chapters at heading paragraphs. With [realPages] the given page numbers
     * are kept; otherwise pages of about 300 words are counted.
     */
    fun split(title: String, paras: List<Pair<String, Int>>, realPages: Boolean, pictures: Map<Int, List<String>> = emptyMap()): BookDoc {
        val pager = Pager()
        val picsLeft = pictures.toSortedMap()
        val chapters = ArrayList<Chapter>()
        var curTitle: String? = null
        var blocks = ArrayList<Block>()
        fun close() {
            if (blocks.isEmpty()) return
            chapters += Chapter(curTitle ?: if (chapters.isEmpty()) "Opening" else "Chapter ${chapters.size + 1}", blocks)
            blocks = ArrayList()
        }
        var i = 0
        fun picturesUpTo(page: Int) {
            while (picsLeft.isNotEmpty() && picsLeft.firstKey() <= page) {
                val k = picsLeft.firstKey()
                picsLeft.remove(k)!!.forEach { blocks += Block.Picture(it, k) }
            }
        }
        while (i < paras.size) {
            val p = paras[i].first
            if (realPages) picturesUpTo(paras[i].second)
            val isHead = p.length <= 80 && (heading.matches(p) || (bareNumber.matches(p) && i + 1 < paras.size))
            if (isHead) {
                close()
                // "CHAPTER I." followed by a short title line: "The Ball"
                val next = paras.getOrNull(i + 1)?.first
                curTitle = if (next != null && next.length <= 60 && !next.endsWith('.') && next.split(' ').size <= 8 && next.firstOrNull()?.isUpperCase() == true && !heading.matches(next)) {
                    i++
                    "${p.trimEnd('.', ':', ' ')}: $next"
                } else p.trimEnd('.', ':', ' ')
                i++
                continue
            }
            pager.add(p)
            blocks += Block.Para(p, if (realPages) paras[i].second else pager.page)
            i++
        }
        picturesUpTo(Int.MAX_VALUE)
        close()
        return BookDoc(title, chapters, realPages = realPages)
    }
}
