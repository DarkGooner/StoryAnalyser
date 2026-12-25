package com.storyanalyser.parser.renpy

import com.storyanalyser.core.model.CallNode
import com.storyanalyser.core.model.IfNode
import com.storyanalyser.core.model.JumpNode
import com.storyanalyser.core.model.LabelNode
import com.storyanalyser.core.model.MenuNode
import com.storyanalyser.core.model.PythonNode
import com.storyanalyser.core.model.ReturnNode
import com.storyanalyser.core.model.SayKind
import com.storyanalyser.core.model.SayNode
import com.storyanalyser.core.model.SceneNode
import com.storyanalyser.core.model.ShowNode
import com.storyanalyser.core.model.WhileNode
import com.storyanalyser.parser.renpy.rpy.RpyParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RpyParserTest {
    private val script = RpyParser("game/sample.rpy").parse(Fixtures.text("sample.rpy"))
    private val labels = script.labels().associateBy { it.name }

    @Test
    fun findsCharacters() {
        val chars = script.characters.associateBy { it.id }
        assertEquals("Eileen", chars["e"]!!.name)
        assertEquals("eileen", chars["e"]!!.imageTag)
        assertEquals("#c8ffc8", chars["e"]!!.color)
        assertEquals("Sylvie", chars["s"]!!.name)
        assertEquals("#ffaaaa", chars["s"]!!.color)
        assertTrue(chars["mc"]!!.isDynamicName)
        assertNull(chars["narrator"]!!.name)
        assertEquals("Lucy", chars["l"]!!.name) // from init python
        assertFalse("config.* is not a character", chars.containsKey("config.default_music_volume"))
    }

    @Test
    fun findsImages() {
        val images = script.images.associateBy { it.name }
        assertEquals("images/side_eileen_happy.png", images["side eileen happy"]!!.assetPath)
        assertEquals("bg_park_day.jpg", images["bg park"]!!.assetPath)
        assertEquals("lucy_smile.png", images["lucy smile"]!!.assetPath)
    }

    @Test
    fun labelsIncludingLocalOnes() {
        assertEquals(listOf("start", "choice_one", "choice_one.park_scene", "home", "ending"), script.labels().map { it.name })
        assertEquals("(mood=\"calm\")", labels["home"]!!.parameters)
    }

    @Test
    fun sayStatements() {
        val says = labels["start"]!!.body.filterIsInstance<SayNode>()
        assertEquals("e", says[0].speakerId)
        assertEquals("Hello, world!", says[0].text)
        assertEquals("Hello, {b}world{/b}!", says[0].rawText)
        assertEquals(listOf("happy"), says[0].attributes)
        assertTrue(says[1].isNarration)
        assertEquals("It was a quiet morning.", says[1].text)
        assertEquals("Stranger", says[2].speakerName)
        assertEquals(listOf("sad"), says[3].attributes)
        assertEquals(SayKind.EXTEND, says[4].kind)
        assertEquals("A string that spans two lines.", says[5].text)
        assertEquals("Triple quoted first paragraph.\nSecond paragraph.", says[6].text)
        assertEquals(7, says.size) // play/voice lines are not dialogue
    }

    @Test
    fun sceneShowAndPython() {
        val body = labels["start"]!!.body
        assertEquals("bg room", body.filterIsInstance<SceneNode>().first().image)
        assertEquals("eileen happy", body.filterIsInstance<ShowNode>().first().image)
        assertEquals("sylvie_love += 1", body.filterIsInstance<PythonNode>().single().source)
    }

    @Test
    fun menuWithCaptionConditionsAndBlocks() {
        val menu = labels["start"]!!.body.filterIsInstance<MenuNode>().single()
        assertEquals("choice_one", menu.name)
        assertEquals("Where should we go?", menu.caption!!.text)
        assertEquals(listOf("To the park", "Home", "Stay \"here\""), menu.choices.map { it.text })
        assertNull(menu.choices[0].condition)
        assertEquals("sylvie_love > 2", menu.choices[1].condition)
        assertEquals(JumpNode(menu.choices[0].body[1].line, "choice_one.park_scene"), menu.choices[0].body[1])
        assertEquals("home", (menu.choices[1].body[1] as CallNode).target)
        assertTrue(menu.choices[2].body.isEmpty())
    }

    @Test
    fun ifElifElseWhileAndJumpExpression() {
        val body = labels["choice_one.park_scene"]!!.body
        val ifNode = body.filterIsInstance<IfNode>().single()
        assertEquals(listOf("sylvie_love > 5", "sylvie_love > 2", null), ifNode.branches.map { it.condition })
        assertEquals("I like you.", (ifNode.branches[1].body.single() as SayNode).text)
        assertEquals("False", body.filterIsInstance<WhileNode>().single().condition)
        val jump = body.last() as JumpNode
        assertTrue(jump.isExpression)
        assertEquals("\"end\" + \"ing\"", jump.target)
    }

    @Test
    fun callScreenIsNotAStoryCall() {
        val home = labels["home"]!!.body
        // `call screen` is recorded as a screen call (resolved through the screen's buttons), never as a label call
        assertTrue(home.none { it is com.storyanalyser.core.model.CallNode })
        assertTrue(home.any { it is com.storyanalyser.core.model.ScreenCallNode })
        assertTrue(home.last() is ReturnNode)
        assertTrue(labels["ending"]!!.body[0].let { it is SayNode && it.isNarration && it.text == "THE END" })
    }

    @Test
    fun screensAreSkipped() {
        assertTrue(script.nodes.none { it is SayNode })
        assertTrue(script.nodes.all { it is LabelNode || it is com.storyanalyser.core.model.ScreenNode })
    }

    @Test
    fun malformedInputNeverThrows() {
        val garbage = "label :\n    menu:\n        \"unterminated\n  e \"x\" if\n\t\t$\n((((\n\"\"\"never closed"
        val s = RpyParser("bad.rpy").parse(garbage)
        assertTrue(s.path == "bad.rpy")
        RpyParser("empty.rpy").parse("")
    }
}
