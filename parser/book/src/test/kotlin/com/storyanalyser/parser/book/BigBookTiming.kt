package com.storyanalyser.parser.book

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Dev tool: BIG_BOOK=/path/book.txt times reading + dialogue for a very long book. */
class BigBookTiming {
    @Test
    fun time() {
        val f = System.getenv("BIG_BOOK")?.let(::File)
        assumeTrue(f != null && f.isFile)
        repeat(2) { round ->
            val t0 = System.nanoTime()
            val doc = TextReader.read("big", TextReader.decode(f!!.readBytes()))
            val t1 = System.nanoTime()
            val conv = BookConverter.convert(doc)
            val t2 = System.nanoTime()
            File("/tmp/bigbook-time.txt").appendText("round $round: read ${(t1 - t0) / 1_000_000} ms, dialogue ${(t2 - t1) / 1_000_000} ms, ${doc.chapters.size} chapters, ${conv.lines} lines, ${conv.cast.all.size} people\n")
        }
    }
}
