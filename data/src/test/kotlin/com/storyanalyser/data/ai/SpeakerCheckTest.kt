package com.storyanalyser.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerCheckTest {
    @Test
    fun promptMarksTheGuessedLines() {
        val p = SpeakerCheck.prompt(listOf("Anna", "Tom"), listOf(
            SpeakerCheck.Line("Anna came in.", null, null),
            SpeakerCheck.Line("Hello.", "Tom", null),
            SpeakerCheck.Line("Hi.", null, 1),
        ))
        assertTrue(p.contains("Tom: “Hello.”"))
        assertTrue(p.contains("[Q1] “Hi.”"))
        assertTrue(p.contains("Anna, Tom"))
    }

    @Test
    fun parsesAnswers() {
        assertEquals(mapOf(1 to "Anna", 2 to "unknown"), SpeakerCheck.parse("<think>hmm</think>Sure: {\"Q1\": \"Anna\", \"Q2\": \"unknown\"}"))
        assertEquals(mapOf(3 to "Tom"), SpeakerCheck.parse("```json\n{\"q3\":\"Tom\"}\n```"))
        assertEquals(null, SpeakerCheck.parse("I can't help with that."))
    }
}
