package com.storyanalyser.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PatchAndGuesserTest {
    private val on = PatchFlags(PatchFlags.COMMON, on = true)
    private val off = PatchFlags(PatchFlags.COMMON, on = false)

    @Test
    fun patchFilesAndFlags() {
        assertTrue(PatchFlags.isPatchFile("game/incest_patch.rpyc"))
        assertTrue(PatchFlags.isPatchFile("game/RestorationPatch.rpy"))
        assertFalse(PatchFlags.isPatchFile("game/episode001.rpy"))
        assertFalse(PatchFlags.isPatchFile("game/images/patch.png"))
        assertEquals(setOf("special", "incest"), PatchFlags.tokensFromCode(listOf("set_special(True)", "persistent.incest = True")))

        assertEquals(true, on.eval("game.is_special"))
        assertEquals(false, on.eval("not game.is_special"))
        assertEquals(false, off.eval("game.is_special"))
        assertNull(on.eval("aven_romance and game.is_special"))
        assertEquals(false, off.eval("aven_romance and game.is_special"))
        assertEquals(true, on.eval("game.is_special or aven_romance"))
        assertEquals(true, on.eval("persistent.incest_patch == True"))
        assertNull(on.eval("lilly_love > 2"))

        assertEquals(0, on.pick(listOf("game.is_special", "else")))
        assertEquals(1, off.pick(listOf("game.is_special", "else")))
        assertEquals(1, off.pick(listOf("game.is_special"))) // none runs
        assertNull(on.pick(listOf("lilly_love > 2", "game.is_special")))
    }

    @Test
    fun branchFilterSkipsTheOtherVersion() {
        // IF(0..5) BRANCH is_special (1..3) SAY "Mom!"(2) BRANCH else (3..5) SAY "Mistress!"(4)
        val f = PatchBranchFilter(on)
        val rows = listOf(
            Triple(0L, TimelineKind.IF, "game.is_special") to 5L,
            Triple(1L, TimelineKind.BRANCH, "game.is_special") to 3L,
            Triple(2L, TimelineKind.SAY, "Mom!") to null,
            Triple(3L, TimelineKind.BRANCH, "else") to 5L,
            Triple(4L, TimelineKind.SAY, "Mistress!") to null,
            Triple(5L, TimelineKind.SAY, "after") to null,
        )
        val kept = rows.filter { (r, end) -> !f.skip(r.first, r.second, r.third, end) }.map { it.first.third }
        assertEquals(listOf("game.is_special", "game.is_special", "Mom!", "after"), kept)
        assertEquals(1, f.patchConditions)
    }

    private val chars = listOf(
        CharacterInfo("c", "Camran", 500), CharacterInfo("l", "Lilly", 200), CharacterInfo("na", "Nadya", 100),
        CharacterInfo("av", "Aven", 100), CharacterInfo("e", "Eva", 80), CharacterInfo("x", "Thyia", 90),
    )

}
