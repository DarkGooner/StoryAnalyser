package com.storyanalyser.parser.renpy

import com.storyanalyser.core.io.ByteArraySource
import com.storyanalyser.core.io.UnsupportedFormatException
import com.storyanalyser.core.model.CallNode
import com.storyanalyser.core.model.IfNode
import com.storyanalyser.core.model.JumpNode
import com.storyanalyser.core.model.MenuNode
import com.storyanalyser.core.model.PythonNode
import com.storyanalyser.core.model.ReturnNode
import com.storyanalyser.core.model.SayNode
import com.storyanalyser.core.model.SceneNode
import com.storyanalyser.core.model.ShowNode
import com.storyanalyser.parser.renpy.rpa.RpaArchive
import com.storyanalyser.parser.renpy.rpyc.RpycAstConverter
import com.storyanalyser.parser.renpy.rpyc.RpycReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RpycAndRpaTest {
    private fun rpyc(name: String) =
        RpycAstConverter("game/$name").convert(RpycReader.readStatements(ByteArraySource(Fixtures.bytes(name))))

    @Test
    fun decompilesRpc2Script() {
        val s = rpyc("script.rpyc")
        val chars = s.characters.associateBy { it.id }
        assertEquals("Eileen", chars["e"]!!.name)
        assertEquals("eileen", chars["e"]!!.imageTag)
        assertTrue(chars["mc"]!!.isDynamicName)
        assertEquals("Lucy", chars["l"]!!.name) // from init python block
        assertEquals("side_eileen_happy.png", s.images.single().assetPath)

        val labels = s.labels().associateBy { it.name }
        assertEquals(listOf("start", "home"), s.labels().map { it.name })
        val start = labels["start"]!!.body
        assertEquals("bg room", (start[0] as SceneNode).image)
        assertEquals("eileen happy", (start[1] as ShowNode).image)

        val says = start.filterIsInstance<SayNode>() // Translate(None) blocks are inlined
        assertEquals(3, says.size)
        assertEquals("Hello, world!", says[0].text)
        assertEquals(listOf("happy"), says[0].attributes)
        assertEquals(13, says[0].line)
        assertTrue(says[1].isNarration)
        assertEquals("Stranger", says[2].speakerName)
        assertEquals("affection += 1", start.filterIsInstance<PythonNode>().single().source)

        val menu = start.filterIsInstance<MenuNode>().single()
        assertEquals("Where should we go?", menu.caption!!.text)
        assertEquals(listOf("To the park", "Home please"), menu.choices.map { it.text })
        assertNull(menu.choices[0].condition)
        assertEquals("affection > 2", menu.choices[1].condition)
        assertEquals("park", (menu.choices[0].body[1] as JumpNode).target) // RevertableList block

        val home = labels["home"]!!.body
        val ifNode = home[0] as IfNode
        assertEquals(listOf("affection > 5", "affection > 2", null), ifNode.branches.map { it.condition })
        assertEquals("ending", (home[1] as CallNode).target)
        assertTrue(home[2] is ReturnNode)
        assertTrue(s.warnings.joinToString(), s.warnings.isEmpty())
    }

    @Test
    fun decompilesLegacyProtocol5Script() {
        val s = rpyc("legacy.rpyc")
        val say = s.sayNodes().single()
        assertEquals("Old format \u2764", say.text)
        assertEquals("legacy_start", s.labels().single().name)
    }

    @Test(expected = UnsupportedFormatException::class)
    fun rejectsObfuscatedRpyc() {
        RpycReader.readStatements(ByteArraySource("NOT A RENPY FILE AT ALL".toByteArray()))
    }

    @Test
    fun readsRpa3Index() {
        val a = RpaArchive.open(ByteArraySource(Fixtures.bytes("archive.rpa")))
        assertEquals("RPA-3.0", a.version)
        assertEquals(setOf("chapter.rpy", "script.rpyc", "images/side lucy.png", "audio/theme.ogg"), a.entries.keys)
        val text = a.openStream(a.entries.getValue("chapter.rpy")).use { String(it.readBytes()) }
        assertTrue(text.startsWith("label park:"))
        val png = a.openSource(a.entries.getValue("images/side lucy.png")).use { it.readBytes(0, 4) }
        assertEquals(0x89.toByte(), png[0])
        // nested rpyc inside the archive decompiles too
        val stmts = RpycReader.readStatements(a.openSource(a.entries.getValue("script.rpyc")))
        assertEquals(2, RpycAstConverter("x").convert(stmts).labels().size)
    }

    @Test
    fun readsRpa32AndRpa2() {
        for (f in listOf("archive32.rpa", "archive2.rpa")) {
            val a = RpaArchive.open(ByteArraySource(Fixtures.bytes(f)))
            val text = a.openStream(a.entries.getValue("chapter.rpy")).use { String(it.readBytes()) }
            assertTrue(f, text.contains("THE END"))
        }
    }

    @Test(expected = UnsupportedFormatException::class)
    fun rejectsUnknownArchive() {
        RpaArchive.open(ByteArraySource("ALT-1.0 garbage\n".toByteArray() + ByteArray(100)))
    }
}
