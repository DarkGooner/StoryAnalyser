package com.storyanalyser.parser.book

import com.storyanalyser.core.model.LabelNode
import com.storyanalyser.core.model.SayNode
import com.storyanalyser.core.model.StoryNodes
import com.storyanalyser.domain.AdultSceneFinder
import com.storyanalyser.domain.SceneRow
import com.storyanalyser.domain.TimelineKind
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Dev tool: BOOKS_DIR=folder of .txt novels; how many adult scenes the finder reports in each (classics should have none). */
class ProseAdultCheck {
    @Test
    fun run() {
        val dir = System.getenv("BOOKS_DIR")?.let(::File)
        assumeTrue(dir != null && dir.isDirectory)
        val out = StringBuilder()
        for (f in dir!!.walkTopDown().filter { it.isFile && (it.name.endsWith(".txt")) }.sortedBy { it.path }) {
            val conv = BookConverter.convert(TextReader.read(f.nameWithoutExtension, TextReader.decode(f.readBytes())))
            val finder = AdultSceneFinder().apply { prose = true }
            var seq = 0L
            for (s in conv.scripts) for (n in s.nodes) if (n is LabelNode) {
                finder.feed(SceneRow(seq++, TimelineKind.LABEL, n.title ?: n.name, null, n.name, null, null))
                StoryNodes.walk(n.body) { x -> if (x is SayNode) finder.feed(SceneRow(seq++, if (x.isNarration) TimelineKind.NARRATION else TimelineKind.SAY, x.text, x.speakerId, n.name, null, null)) }
            }
            val texts = HashMap<Long, String>()
            run { var q = 0L; for (s in conv.scripts) for (n in s.nodes) if (n is LabelNode) { q++; StoryNodes.walk(n.body) { x -> if (x is SayNode) texts[q++] = x.text } } }
            val spans = finder.spans()
            for (sp in spans) out.append("  span ${sp.start}-${sp.end}: " + (sp.start..sp.end).mapNotNull { k -> texts[k]?.takeIf { finder.weightOf(k) >= 1f }?.take(110) }.take(4).joinToString(" | ") + "\n")
            out.append("${f.parentFile.name}/${f.name}\t${spans.size} scenes\n")
        }
        File("/tmp/prose-adult.txt").writeText(out.toString())
    }
}
