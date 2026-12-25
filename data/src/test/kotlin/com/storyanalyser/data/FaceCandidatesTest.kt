package com.storyanalyser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceCandidatesTest {
    private val assets = listOf(
        "game/images/codex/Calista.webp",
        "game/images/episode001/ep001_calista.webp",
        "game/images/episode001/ep001_calista_naked_bed_night.webp",
        "game/gui/calista_button.png",
        "game/images/characters/lisa/lisa_smile.png",
        "game/images/side lisa happy.png",
        "game/images/bg/park.png",
        "www/img/faces/Actor1.png",
        "game/images/Céline/celine_neutral.png",
    )

    @Test
    fun ranksPortraitsFirstAndSkipsUi() {
        val cal = FaceCandidates.rank(assets, listOf("Calista Szuzume", "ca"), listOf("ca"), emptyList())
        assertEquals("game/images/codex/Calista.webp", cal.first())
        assertTrue(cal.indexOf("game/images/episode001/ep001_calista.webp") < cal.indexOf("game/images/episode001/ep001_calista_naked_bed_night.webp"))
        assertFalse(cal.any { "gui/" in it })

        val lisa = FaceCandidates.rank(assets, listOf("Lisa"), listOf("lisa"), listOf("lisa happy" to "game/images/side lisa happy.png"))
        assertTrue(lisa.take(2).containsAll(listOf("game/images/characters/lisa/lisa_smile.png", "game/images/side lisa happy.png")))
        // accents are ignored when matching names
        assertEquals("game/images/Céline/celine_neutral.png", FaceCandidates.rank(assets, listOf("Céline"), emptyList(), emptyList()).first())
        assertTrue(FaceCandidates.rank(assets, listOf("Nobody"), emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun gluedNamesAndProfileCards() {
        val files = listOf(
            "game/images/CH1/FREEROAM/Memories/ambercumslurp1.webp",
            "game/images/CH3/ch3amberchat12.webp",
            "game/images/MENU/Profile Menu/Profiles/amberbio.png",
            "game/images/MENU/Profile Menu/Profiles/emeraldbio.png",
            "game/gui/quick_amber.png",
        )
        val r = FaceCandidates.rank(files, listOf("Amber"), listOf("amb"), emptyList())
        assertEquals("game/images/MENU/Profile Menu/Profiles/amberbio.png", r.first())
        assertFalse(r.any { "emerald" in it || "gui/" in it })
        assertTrue(r.size == 3)
    }
}
