package com.storyanalyser.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class StoryCodecTest {
    @Test
    fun roundTripsEveryNodeType() {
        val say = SayNode(3, "e", null, "Hi é", "Hi {b}é{/b}", listOf("happy"), SayKind.NORMAL)
        val script = ParsedScript(
            path = "game/a.rpy",
            engine = Engine.RENPY,
            nodes = listOf(
                LabelNode(1, "start", listOf(
                    SceneNode(2, "bg room"), SceneNode(2, null), ShowNode(2, "e happy"), say,
                    SayNode(4, null, "Stranger", "x", kind = SayKind.EXTEND),
                    MenuNode(5, "m", say, listOf(ChoiceNode(6, "A", "x > 1", listOf(JumpNode(7, "b"))), ChoiceNode(8, "B", null, emptyList()))),
                    IfNode(9, listOf(IfBranch("a", listOf(ReturnNode(10))), IfBranch(null, listOf(CallNode(11, "c", true))))),
                    WhileNode(12, "True", listOf(PythonNode(13, "x += 1"))),
                ), "(a=1)", "Start"),
            ),
            characters = listOf(CharacterDef("e", "Eileen", "eileen", "#fff", false, "img.png", 3, "Hero", "game/a.rpy", 1)),
            images = listOf(ImageDecl("side e", "s.png", 4), ImageDecl("bg", null)),
            entryPoints = listOf("start"),
        )
        val bytes = StoryCodec.encode(script)
        assertEquals(script, StoryCodec.decode(bytes))
    }
}
