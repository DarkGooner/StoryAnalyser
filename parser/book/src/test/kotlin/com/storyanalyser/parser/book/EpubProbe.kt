package com.storyanalyser.parser.book

import com.storyanalyser.core.io.FileChannelSource
import com.storyanalyser.core.io.ZipFileSystem
import com.storyanalyser.core.model.LabelNode
import com.storyanalyser.core.model.SayNode
import com.storyanalyser.core.model.StoryNodes
import com.storyanalyser.domain.AdultSceneFinder
import com.storyanalyser.domain.Lewd
import com.storyanalyser.domain.SceneRow
import com.storyanalyser.domain.TimelineKind
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Dev tool: BOOK_EPUB=/path/book.epub -> /tmp/probe.txt (chapters, cast, adult spans, most explicit lines). */
class EpubProbe {
    @Test
    fun probe() {
        val f = System.getenv("BOOK_EPUB")?.let(::File)
        assumeTrue(f != null && f.isFile)
        val t0 = System.nanoTime()
        val doc = EpubReader(ZipFileSystem(FileChannelSource.open(f!!), f.name)).read()
        val t1 = System.nanoTime()
        val conv = BookConverter.convert(doc)
        val t2 = System.nanoTime()
        val out = StringBuilder()
        out.append("read ${(t1 - t0) / 1_000_000} ms, convert ${(t2 - t1) / 1_000_000} ms, ${doc.chapters.size} chapters, ${conv.lines} lines, ${doc.pictures.size} pictures, realPages=${doc.realPages}\n")
        doc.chapters.take(12).forEach { out.append("CH ${it.title} | ${it.blocks.size} blocks | p${it.blocks.firstOrNull()?.page}\n") }
        conv.cast.all.take(45).forEach { out.append("CAST ${it.name} g=${it.gender} sp=${it.speeches} m=${it.mentions} ${it.aliases}\n") }
        val finder = AdultSceneFinder().apply { prose = true }
        val texts = HashMap<Long, String>()
        var seq = 0L
        for (s in conv.scripts) for (n in s.nodes) if (n is LabelNode) {
            finder.feed(SceneRow(seq++, TimelineKind.LABEL, n.title ?: n.name, null, n.name, null, null))
            StoryNodes.walk(n.body) { x -> if (x is SayNode) { texts[seq] = x.text; finder.feed(SceneRow(seq++, if (x.isNarration) TimelineKind.NARRATION else TimelineKind.SAY, x.text, x.speakerId, n.name, null, null)) } }
        }
        val names = conv.cast.all.associate { it.id to it.name }
        val gender = conv.cast.all.associate { it.id to when (it.gender) { 1 -> -1; 2 -> 1; else -> 0 } }
        val quoted = HashSet<Long>()
        run { var q = 0L; for (s in conv.scripts) for (n in s.nodes) if (n is LabelNode) { q++; StoryNodes.walk(n.body) { x -> if (x is SayNode) { if (!x.isNarration) quoted += q; q++ } } } }
        val minors = com.storyanalyser.domain.MinorAges.find(texts.toSortedMap().entries.asSequence().map { it.value to (it.key in quoted) }, com.storyanalyser.domain.AdultClassifier.GenderVotes(names), gender) { k, s -> out.append("AGE ${names[k]} :: ${s.take(140)}\n") }
        out.append("MINORS " + minors.map { names[it] }.sortedBy { it } + "\n")
        val spans = finder.spans()
        out.append("SPANS ${spans.size}\n")
        for (sp in spans) out.append("SPAN ${sp.start}-${sp.end} certain=${sp.certain}: " + (sp.start..sp.end).mapNotNull { k -> texts[k]?.takeIf { finder.weightOf(k) >= 1f }?.take(90) }.take(3).joinToString(" | ") + "\n")
        val top = texts.entries.map { it to Lewd.lineWeight(it.value) }.sortedByDescending { it.second }.take(40)
        top.forEach { (e, w) -> out.append("W %.2f @%d %s\n".format(w, e.key, e.value.take(200))) }
        System.getenv("AROUND")?.split(',')?.forEach { c -> val k = c.toLong(); for (q in k - 6..k + 6) texts[q]?.let { out.append("A @$q w=%.2f %s\n".format(finder.weightOf(q), it.take(120))) }; out.append("--\n") }
        File("/tmp/probe.txt").writeText(out.toString())
    }
}
