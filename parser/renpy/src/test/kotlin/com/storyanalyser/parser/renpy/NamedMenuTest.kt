package com.storyanalyser.parser.renpy

import com.storyanalyser.core.model.LabelNode
import com.storyanalyser.core.model.MenuNode
import com.storyanalyser.parser.renpy.rpy.RpyParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NamedMenuTest {
    @Test fun aNamedMenuCanBeJumpedTo() {
        val s = RpyParser("game/a.rpy").parse("""
            label start:
                "Hi."
                menu questions:
                    "Ask"
                    "Who?":
                        "Me."
                        jump questions
                    "Nothing":
                        jump .bye
                menu:
                    "Unnamed":
                        pass
                menu .bye (screen="other"):
                    "Bye":
                        return
        """.trimIndent())
        assertEquals(listOf("start", "questions", "questions.bye"), s.labels().map { it.name })
        val body = (s.nodes.first { it is LabelNode } as LabelNode).body
        val at = body.indexOfFirst { it is LabelNode && it.name == "questions" }
        assertTrue(body[at + 1] is MenuNode) // the story goes on into the menu
        assertEquals(2, (body[at + 1] as MenuNode).choices.size)
    }
}
