package com.storyanalyser.parser.book

/**
 * A book as read from its file, before dialogue is found: chapters of paragraphs and pictures.
 * [Block.page] is the printed page (PDF page, EPUB page-break marker) or, when the file has no
 * pages, a page of about [Pager.WORDS_PER_PAGE] words.
 */
data class BookDoc(
    val title: String,
    val chapters: List<Chapter>,
    /** True when [Block.page] comes from the file (PDF, EPUB page list), false when counted. */
    val realPages: Boolean,
    /** Pictures in the book: logical path -> how to read it (decoder), for the asset table. */
    val pictures: List<BookPicture> = emptyList(),
)

data class Chapter(val title: String, val blocks: List<Block>)

sealed interface Block {
    val page: Int

    data class Para(val text: String, override val page: Int) : Block

    /** [asset] is the logical path of the picture (an EPUB image, or a PDF page render). */
    data class Picture(val asset: String, override val page: Int) : Block
}

/** A picture's logical path, where its bytes are, and how to decode them (`pdfpage:<n>`). */
data class BookPicture(val logicalPath: String, val fsPath: String, val size: Long, val decoder: String? = null)

/** Counts pages of about [WORDS_PER_PAGE] words for books without page numbers. */
class Pager {
    private var words = 0
    var page = 1
        private set

    fun add(text: String) {
        var n = 0
        var inWord = false
        for (c in text) {
            if (c.isWhitespace()) inWord = false else if (!inWord) { inWord = true; n++ }
        }
        words += n
        while (words >= WORDS_PER_PAGE) { words -= WORDS_PER_PAGE; page++ }
    }

    companion object { const val WORDS_PER_PAGE = 300 }
}

internal object Texts {
    private val spaces = Regex("""[ \t   ]+""")

    /** Collapses runs of spaces, trims, keeps paragraph text on one line. */
    fun clean(s: String): String = spaces.replace(s.replace('\n', ' ').replace('\r', ' '), " ").trim()

    /** Joins PDF lines: removes end-of-line hyphens inside words. */
    fun joinLines(lines: List<String>): String {
        val sb = StringBuilder()
        for (raw in lines) {
            val l = raw.trim()
            if (l.isEmpty()) continue
            if (sb.isNotEmpty()) {
                val last = sb[sb.length - 1]
                if ((last == '-' || last == '­') && sb.length >= 2 && sb[sb.length - 2].isLetter() && l[0].isLowerCase()) {
                    sb.setLength(sb.length - 1)
                } else sb.append(' ')
            }
            sb.append(l)
        }
        return clean(sb.toString())
    }
}
