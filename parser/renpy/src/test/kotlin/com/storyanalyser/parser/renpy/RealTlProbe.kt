package com.storyanalyser.parser.renpy

import com.storyanalyser.core.io.ByteArraySource
import com.storyanalyser.core.io.DirectoryFileSystem
import com.storyanalyser.parser.renpy.rpyc.PyInstance
import com.storyanalyser.parser.renpy.rpyc.Py
import com.storyanalyser.parser.renpy.rpyc.RpycReader
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Dev probe: TL_DIR=<folder holding game/> prints how a real game's tl files are built and matched. */
class RealTlProbe {
    private fun dump(f: File, max: Int) {
        val st = RpycReader.readStatements(ByteArraySource(f.readBytes()))
        println("== ${f.path}: ${st.size} top-level")
        val counts = HashMap<String, Int>()
        st.forEach { (it as? PyInstance)?.let { n -> counts.merge(n.cls.name, 1, Int::plus) } }
        println(counts)
        var shown = 0
        fun show(n: PyInstance, depth: Int) {
            if (shown++ > max) return
            println("  ".repeat(depth) + n.cls.name + " " + n.attrs.filterKeys { it != "block" && it != "filename" }.mapValues { v -> v.value.toString().take(70) })
            (n["block"] as? List<*>)?.forEach { c -> (c as? PyInstance)?.let { show(it, depth + 1) } }
        }
        st.take(6).forEach { (it as? PyInstance)?.let { n -> show(n, 1) } }
    }

    @Test
    fun probe(): Unit = runBlocking {
        val dir = System.getenv("TL_DIR") ?: ""
        assumeTrue(dir.isNotEmpty())
        val root = File(dir)
        File(root, "game/tl/english/ep5.rpyc").takeIf { it.isFile }?.let { dump(it, 25) }
        File(root, "game/ep5.rpyc").takeIf { it.isFile }?.let { dump(it, 40) }
        val sink = CollectingSink()
        val ctx = TestContext()
        RenPyParser().parse(DirectoryFileSystem(root), ctx, sink)
        println(ctx.warnings.filter { "ranslation" in it })
        val cyr = Regex("[А-Яа-яЁё]")
        sink.scripts.forEach { sc -> sc.sayNodes().filter { cyr.containsMatchIn(it.text) }.take(4).forEach { println("RU ${sc.path}:${it.line} ${it.speakerId}: ${it.text.take(70)}") } }
        println("RU total " + sink.scripts.sumOf { sc -> sc.sayNodes().count { cyr.containsMatchIn(it.text) } })
        sink.scripts.firstOrNull { it.path.endsWith("ep5.rpyc") }?.sayNodes()?.take(8)?.forEach { println("  ${it.speakerId}: ${it.text.take(80)}") }
    }
}
