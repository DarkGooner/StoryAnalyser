package com.storyanalyser

import com.storyanalyser.data.db.CharacterEntity
import com.storyanalyser.data.db.GameEntity
import com.storyanalyser.data.db.RelationshipEntity
import com.storyanalyser.ui.GameCtx
import com.storyanalyser.ui.tree.CARD_W
import com.storyanalyser.ui.tree.TreeFilter
import com.storyanalyser.ui.tree.buildGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class TreeLayoutTest {
    private fun ch(k: String, n: Int = 50) = CharacterEntity(gameId = 1, charKey = k, name = k.replaceFirstChar { it.uppercase() }, lineCount = n)
    private fun rel(f: String, t: String, label: String, type: String, auto: Boolean = true, conf: Float = 0.8f) =
        RelationshipEntity(gameId = 1, fromKey = f, toKey = t, label = label, type = type, isAuto = auto, confidence = conf)

    @Test
    fun familyGenerationsSpousesAndNonOverlappingLayout() {
        val ctx = GameCtx(
            GameEntity(id = 1, sourceUri = "x", sourceKind = "path", displayName = "G", protagonistKey = "mc"),
            listOf(ch("mc", 900), ch("wife"), ch("mom"), ch("aunt"), ch("cousin"), ch("gma"), ch("kid"), ch("gkid")),
            listOf(
                rel("wife", "mc", "Wife", "romance"),
                rel("mom", "mc", "Mother", "family"),
                rel("aunt", "mc", "Aunt", "family"),
                rel("cousin", "aunt", "Daughter", "family"),
                rel("gma", "mom", "Mother", "family"),
                rel("kid", "mc", "Daughter", "family"),
                rel("gkid", "mc", "Grandson", "family"),
            ),
        )
        val g = buildGraph(ctx, TreeFilter(), "tree")!!
        assertEquals(0, g.gen["mc"])
        assertEquals(0, g.gen["wife"])
        assertEquals(-1, g.gen["mom"])
        assertEquals(-1, g.gen["aunt"])
        assertEquals(0, g.gen["cousin"])
        assertEquals(-2, g.gen["gma"])
        assertEquals(1, g.gen["kid"])
        assertEquals(2, g.gen["gkid"])
        assertEquals(0f, g.auto["mc"]!!.x, 0.01f)
        assertEquals(0f, g.auto["mc"]!!.y, 0.01f)

        // No two cards in the same generation row overlap horizontally.
        for ((_, keys) in g.gen.entries.groupBy({ it.value }, { it.key })) {
            val xs = keys.map { g.auto.getValue(it).x }.sorted()
            for (i in 1 until xs.size) {
                assertTrue("Overlap in family row: $xs", xs[i] - xs[i - 1] >= CARD_W)
            }
        }
    }

    @Test
    fun radialSecondRingExpandsToPreventOverlap() {
        val second = (1..16).map { ch("s$it", 30) }
        val ctx = GameCtx(
            GameEntity(id = 1, sourceUri = "x", sourceKind = "path", displayName = "G", protagonistKey = "mc"),
            listOf(ch("mc", 900), ch("a", 200), ch("b", 200)) + second,
            listOf(
                rel("a", "mc", "Friend", "friend"),
                rel("b", "mc", "Sister", "family"),
            ) + second.mapIndexed { i, c -> rel(c.charKey, if (i % 2 == 0) "a" else "b", "Friend", "friend") },
        )
        val g = buildGraph(ctx, TreeFilter(), "radial")!!
        val pts = second.map { g.auto.getValue(it.charKey) }
        for (i in pts.indices) {
            for (j in i + 1 until pts.size) {
                val d = hypot(pts[i].x - pts[j].x, pts[i].y - pts[j].y)
                assertTrue("Radial ring-2 cards overlap (dist=$d)", d >= 80f)
            }
        }
    }

    @Test
    fun familyBeatsHigherConfidenceAutoRomanceInFullView() {
        val ctx = GameCtx(
            GameEntity(id = 1, sourceUri = "x", sourceKind = "path", displayName = "G", protagonistKey = "mc"),
            listOf(ch("mc", 900), ch("sis", 300)),
            listOf(
                rel("sis", "mc", "Stepsister", "family", auto = true, conf = 0.75f),
                rel("sis", "mc", "Love interest", "romance", auto = true, conf = 0.95f),
            ),
        )
        val all = buildGraph(ctx, TreeFilter(), "tree")!!
        assertTrue("Stepsister should stay in the family block", "sis" in all.gen)
        assertEquals("Stepsister · love interest", all.roles["sis"]?.text)
        assertTrue(abs(all.auto["sis"]!!.y) < 1f)
    }
}
