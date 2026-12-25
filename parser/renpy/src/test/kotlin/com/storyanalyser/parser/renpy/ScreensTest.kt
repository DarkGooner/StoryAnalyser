package com.storyanalyser.parser.renpy

import com.storyanalyser.core.model.LabelNode
import com.storyanalyser.core.model.ScreenCallNode
import com.storyanalyser.core.model.ScreenNode
import com.storyanalyser.parser.renpy.rpy.CharacterExpr
import com.storyanalyser.parser.renpy.rpy.RpyParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreensTest {
    private val src = """
screen bedroom:
    add "bedroom_bg"
    if watched_tv == False:
        imagebutton:
            idle "ch1freeroam_tv_idle"
            hover "ch1freeroam_tv_hover"
            action Function(renpy.call, label="watch_tv")
    imagebutton auto "door_%s" action [SetVariable("x", 1), Jump("hallway")]
    textbutton _("Call Riley") action Call("riley_phone")
    textbutton "Stats" action Show("stats")
    textbutton "Settings" action ShowMenu("preferences")
    imagebutton idle "deco" action NullAction()

label freeroam:
    call screen bedroom
    ${'$'} renpy.call_screen("bedroom")
""".trimIndent()

    @Test
    fun rpyScreensKeepNavigation() {
        val s = RpyParser("game/rooms.rpy").parse(src)
        val screen = s.nodes.filterIsInstance<ScreenNode>().single()
        assertEquals("bedroom", screen.name)
        val byTarget = screen.buttons.associateBy { it.target }
        assertEquals("Tv", byTarget.getValue("watch_tv").caption)
        assertTrue(byTarget.getValue("watch_tv").isCall)
        assertEquals("watched_tv == False", byTarget.getValue("watch_tv").condition)
        assertEquals("Door", byTarget.getValue("hallway").caption)
        assertEquals("Call Riley", byTarget.getValue("riley_phone").caption)
        assertTrue(byTarget.containsKey("screen:stats"))
        assertTrue(screen.buttons.none { it.target.contains("deco") })
        val label = s.nodes.filterIsInstance<LabelNode>().single()
        assertEquals(2, label.body.count { it is ScreenCallNode })
    }

    @Test
    fun actions() {
        assertEquals("a" to false, ScreenActions.target("Jump('a')"))
        assertEquals("b" to true, ScreenActions.target("Function(renpy.call, label=\"b\")"))
        assertEquals("c" to false, ScreenActions.target("If(x, Jump(\"c\"), NullAction())"))
        assertEquals("d" to true, ScreenActions.target("[Hide('x'), Call(\"d\", from_current=True)]"))
        assertEquals("screen:map" to true, ScreenActions.target("Show(\"map\")"))
        assertNull(ScreenActions.target("Return()"))
    }

    @Test
    fun movieDeclarationsPlayTheClipWithAPoster() {
        assertEquals("VIDEOS/CH1/a.webm|images/CH1/m476.webp",
            CharacterExpr.declaredAsset("""Movie(play="VIDEOS/CH1/a.webm", loop= True, start_image="images/CH1/m476.webp")"""))
        assertEquals("movies/b.webm", CharacterExpr.declaredAsset("""Movie(play="movies/b.webm")"""))
        assertEquals("images/c.png", CharacterExpr.declaredAsset("""Transform("images/c.png", zoom=0.5)"""))
    }
}
