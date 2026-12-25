package com.storyanalyser.parser.book

import com.storyanalyser.core.model.SayNode
import com.storyanalyser.core.model.StoryNodes
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Dev tool: PDNC_DIR=/path/to/pdnc/data writes each novel's attributed quotes to /tmp/pdnc for scoring. */
class PdncDump {
    @Test
    fun dump() {
        val dir = System.getenv("PDNC_DIR")?.let(::File)
        assumeTrue(dir != null && dir.isDirectory)
        val out = File("/tmp/pdnc").apply { mkdirs() }
        val times = StringBuilder()
        for (novel in dir!!.listFiles()!!.filter { File(it, "novel_text.txt").isFile }.sortedBy { it.name }) {
            val t0 = System.nanoTime()
            val doc = TextReader.read(novel.name, TextReader.decode(File(novel, "novel_text.txt").readBytes()))
            val conv = BookConverter.convert(doc)
            val ms = (System.nanoTime() - t0) / 1_000_000
            times.append("${novel.name}\t$ms ms\t${doc.chapters.size} chapters\t${conv.lines} lines\n")
            val byId = conv.cast.all.associateBy { it.id }
            File(out, "${novel.name}.tsv").printWriter().use { w ->
                for (s in conv.scripts) StoryNodes.walk(s.nodes) { n ->
                    if (n is SayNode && n.speakerId != null) {
                        val p = byId[n.speakerId]!!
                        w.println(listOf(n.text.replace('\t', ' '), p.name, p.aliases.joinToString("|"), if (n.attributes.isEmpty()) "1" else "0").joinToString("\t"))
                    }
                }
            }
            // every line with its chapter, for replaying the AI speaker check
            File(out, "${novel.name}.lines").printWriter().use { w ->
                for ((ci, sc) in conv.scripts.withIndex()) StoryNodes.walk(sc.nodes) { n ->
                    if (n is SayNode) w.println(listOf(ci.toString(), n.speakerId?.let { byId[it]!!.name } ?: "", if (n.attributes.isEmpty()) "1" else "0", n.text.replace('\t', ' ')).joinToString("\t"))
                }
            }
            File(out, "${novel.name}.cast").writeText(conv.cast.all.joinToString("\n") { "${it.name}\t${it.gender}\t${it.speeches}\t${it.mentions}\t${it.aliases}" })
        }
        File(out, "times.txt").writeText(times.toString())
    }
}
