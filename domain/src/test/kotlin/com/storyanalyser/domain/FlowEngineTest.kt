package com.storyanalyser.domain

import com.storyanalyser.core.model.Engine
import com.storyanalyser.parser.renpy.rpy.RpyParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlowEngineTest {
    private class Collect : TimelineSink {
        val entries = ArrayList<TimelineEntry>()
        val ends = HashMap<Long, Long>()
        override fun emit(entry: TimelineEntry) { entries += entry }
        override fun setEnd(seq: Long, endSeq: Long) { ends[seq] = endSeq }
    }

    private fun run(vararg files: Pair<String, String>): Collect {
        val scripts = files.map { (path, src) -> RpyParser(path).parse(src.trimIndent()) }
        val sink = Collect()
        FlowEngine(MemoryScriptStore(scripts), sink).run(emptyList())
        return sink
    }

    private fun Collect.lines() = entries.filter { it.kind == TimelineKind.SAY || it.kind == TimelineKind.NARRATION }.map { it.text }

    @Test
    fun followsJumpsAcrossFilesAndFallsThrough() {
        val c = run(
            "game/a.rpy" to """
                label intro:
                    "Intro (not reached)"
                label start:
                    "One"
                    jump middle
                    "dead code"
                label after:
                    "Four"
            """,
            "game/b.rpy" to """
                label middle:
                    "Two"
                label falls:
                    "Three"
                    jump after
            """,
        )
        // Code after a jump is unreachable in the game and is left out of the timeline (still listed per character).
        assertEquals(listOf("One", "Two", "Three", "Four", "Intro (not reached)"), c.lines())
        assertTrue(c.entries.any { it.kind == TimelineKind.SECTION })
        // Every line appears exactly once.
        assertEquals(c.lines().size, c.lines().toSet().size)
    }

    @Test
    fun menusAreOutlinedAndLoopsTerminate() {
        val c = run(
            "game/s.rpy" to """
                label start:
                    "Hub"
                    menu:
                        "Where?"
                        "Park":
                            "At the park."
                            jump start
                        "Home" if met:
                            call home
                            "Back from home."
                    "After menu"
                    return
                label home:
                    "At home."
                    return
            """,
        )
        assertEquals(listOf("Hub", "Where?", "At the park.", "At home.", "Back from home.", "After menu"), c.lines())
        val menu = c.entries.single { it.kind == TimelineKind.MENU }
        val options = c.entries.filter { it.kind == TimelineKind.OPTION }
        assertEquals(listOf("Park", "Home  [if met]"), options.map { it.text })
        assertTrue(options.all { it.depth == menu.depth + 1 })
        val park = c.entries.first { it.text == "At the park." }
        assertEquals(menu.depth + 2, park.depth)
        // jump back to start becomes a reference to the already shown label
        val ref = c.entries.single { it.kind == TimelineKind.JUMP_REF }
        assertEquals(c.entries.first { it.kind == TimelineKind.LABEL && it.text == "start" }.seq, ref.targetSeq)
        // option ranges end before the next option starts
        assertEquals(options[1].seq, c.ends[options[0].seq])
        assertTrue(c.ends.getValue(menu.seq) <= c.entries.first { it.text == "After menu" }.seq)
        assertEquals(TimelineKind.END, c.entries.last().kind)
    }

    @Test
    fun jumpsIntoNestedLocalLabels() {
        val c = run(
            "game/s.rpy" to """
                label start:
                    "A"
                    jump chapter.part2
                label chapter:
                    "Part 1"
                    label .part2:
                        "Part 2"
                    "Rest of chapter"
            """,
        )
        assertEquals(listOf("A", "Part 2", "Rest of chapter", "Part 1"), c.lines())
    }

    @Test
    fun ordinalsLinkBackToSourceLines() {
        val src = """
            label start:
                e "x"
                menu:
                    "Q?"
                    "a":
                        "y"
        """.trimIndent()
        val script = RpyParser("game/o.rpy").parse(src)
        val sink = Collect()
        FlowEngine(MemoryScriptStore(listOf(script)), sink).run(emptyList())
        val says = sink.entries.filter { it.ordinal >= 0 }
        assertEquals(script.sayNodes().map { it.text }, says.sortedBy { it.ordinal }.map { it.text })
        assertTrue(says.all { it.scriptPath == "game/o.rpy" })
        assertEquals("start", says.first().label)
    }

    @Test
    fun largeJumpChainDoesNotOverflow() {
        val sb = StringBuilder()
        for (i in 0 until 20_000) sb.append("label l$i:\n    \"line $i\"\n    jump l${i + 1}\n")
        sb.append("label l20000:\n    \"end\"\n")
        val scripts = listOf(RpyParser("game/big.rpy").parse(sb.toString().replace("label l0:", "label start:")))
        val sink = Collect()
        FlowEngine(MemoryScriptStore(scripts), sink).run(emptyList())
        assertEquals(20_001, sink.lines().size)
        assertEquals("end", sink.lines().last())
    }

    @Test
    fun protagonistAndRelationships() {
        val chars = listOf(
            CharacterInfo("mc", "[player]", 50, isDynamicName = true),
            CharacterInfo("a", "Alice", 30),
            CharacterInfo("l", "Lucy", 20),
            CharacterInfo("b", "Bob", 10),
        )
        assertEquals("mc", ProtagonistGuesser.guess(Engine.RENPY, chars))
        assertEquals("actor:1", ProtagonistGuesser.guess(Engine.RPGMAKER_MV_MZ, listOf(CharacterInfo("actor:1", "Hero", 0))))

    }

    @Test
    fun screensThatOpenEachOtherDoNotRecurseForever() {
        val c = run(
            "game/s.rpy" to """
                screen phone():
                    textbutton "Map" action Show("map")
                screen map():
                    textbutton "Phone" action Show("phone")
                screen mirror():
                    textbutton "Again" action ShowMenu("mirror")
                label start:
                    "Before"
                    call screen phone
                    call screen mirror
                    "After"
            """,
        )
        assertEquals(listOf("Before", "After"), c.lines())
    }

    @Test
    fun labelsRecordWhereTheyEnd() {
        val c = run(
            "game/s.rpy" to """
                label start:
                    "One"
                    call helper
                    "Two"
                    jump next
                label helper:
                    "Help"
                    return
                label next:
                    "Three"
            """,
        )
        val start = c.entries.first { it.kind == TimelineKind.LABEL && it.label == "start" }
        val helper = c.entries.first { it.kind == TimelineKind.LABEL && it.label == "helper" }
        val next = c.entries.first { it.kind == TimelineKind.LABEL && it.label == "next" }
        // start holds the called helper and ends where it jumps to next
        assertTrue(helper.seq > start.seq && c.ends[helper.seq]!! <= c.ends[start.seq]!!)
        assertEquals(next.seq, c.ends[start.seq])
    }
}
