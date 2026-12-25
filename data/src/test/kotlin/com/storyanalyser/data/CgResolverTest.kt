package com.storyanalyser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CgResolverTest {
    private val renpy = CgResolver(
        listOf(
            "game/images/episode001/ep001_tents.webp", "game/images/episode001/ep001_tents_celine.webp",
            "game/images/cg/beach day.png", "game/cg/raw/01.jpg", "game/images/lisa.png", "game/images/side lisa.png",
            "game/images/movies/intro.webm", "game/gui/main_menu.png",
        ),
        listOf("bg club" to "game/images/club/club_night.png", "lisa happy" to "images/lisa.png"),
    )

    @Test
    fun renpyNamesPathsAndExpressions() {
        assertEquals("game/images/episode001/ep001_tents.webp", renpy.resolve("ep001_tents", isShow = false))
        assertEquals("game/images/episode001/ep001_tents_celine.webp", renpy.resolve("eye_blink(\"ep001_tents_celine\")", false))
        assertEquals("game/images/cg/beach day.png", renpy.resolve("beach day", false))
        assertEquals("game/images/cg/beach day.png", renpy.resolve("beach_day", false))
        assertEquals("game/cg/raw/01.jpg", renpy.resolve("\"cg/raw/01.jpg\"", false))
        assertEquals("game/images/movies/intro.webm", renpy.resolve("Movie(play=\"images/movies/intro.webm\")", false))
        assertEquals("game/images/lisa.png", renpy.resolve("lisa happy casual", isShow = true)) // attributes dropped for sprites
        assertNull(renpy.resolve("black", false))
        assertEquals("game/images/episode001/ep001_tents.webp", renpy.resolve("(\"images/episode001/ep001_%s.webp\" % place())", false))
        assertEquals("game/images/cg/beach day.png", renpy.resolve("cg beach day", false)) // folder as tag
        assertNull(renpy.resolve("location_label", true))
    }

    @Test
    fun videoTwinsPlayWithTheStillAsPoster() {
        val r = CgResolver(
            listOf("game/images/ep001/ep001_hj.webp", "game/movies/ep001/ep001_hj.webm", "game/movies/intro_only.webm", "game/images/anim.gif"),
            emptyList(),
        )
        assertEquals(CgResolver.Resolved("game/movies/ep001/ep001_hj.webm", poster = "game/images/ep001/ep001_hj.webp"), r.resolveMedia("ep001_hj", true))
        assertEquals(CgResolver.Resolved("game/movies/intro_only.webm"), r.resolveMedia("intro_only", false))
        assertEquals(CgResolver.Resolved("game/images/anim.gif"), r.resolveMedia("anim", false))
    }

    @Test
    fun rpgMakerPictures() {
        val rm = CgResolver(
            listOf("www/img/pictures/CG_01.rpgmvp", "www/img/pictures/Event/cg_02.png", "www/img/parallaxes/Sky.png", "Graphics/Pictures/title_cg.png", "movies/ending.webm"),
            emptyList(),
        )
        assertEquals("www/img/pictures/CG_01.rpgmvp", rm.resolve("picture CG_01", true))
        assertEquals("www/img/pictures/Event/cg_02.png", rm.resolve("picture Event/cg_02", true))
        assertEquals("www/img/parallaxes/Sky.png", rm.resolve("parallax Sky", false))
        assertEquals("Graphics/Pictures/title_cg.png", rm.resolve("picture title_cg", true))
        assertEquals("movies/ending.webm", rm.resolve("movie ending", true))
    }

    @Test
    fun atlFramesAndAliasesFollowTheNamedImage() {
        val r = CgResolver(listOf("game/images/CH3/030304date46a.webp"), listOf("blink" to "@030304date46a", "blink2" to "@blink", "loop" to "@loop"))
        assertEquals("game/images/CH3/030304date46a.webp", r.resolve("blink", false))
        assertEquals("game/images/CH3/030304date46a.webp", r.resolve("blink2", false))
        assertEquals(null, r.resolve("loop", false))
        assertEquals("@ep1_a", com.storyanalyser.parser.renpy.rpy.CharacterExpr.imageNameRef("\"ep1_a\""))
        assertEquals(null, com.storyanalyser.parser.renpy.rpy.CharacterExpr.imageNameRef("\"#000\""))
    }
}
