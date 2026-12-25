package com.storyanalyser

import com.storyanalyser.data.db.CharacterEntity
import com.storyanalyser.data.db.GameEntity
import com.storyanalyser.data.db.RelationshipEntity
import com.storyanalyser.domain.RelationType
import com.storyanalyser.ui.GameCtx
import com.storyanalyser.ui.tree.TreeFilter
import com.storyanalyser.ui.tree.buildGraph
import com.storyanalyser.ui.tree.categoriesAround
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tree's legend tabs: the protagonist's relations by kind, a character can be in more than one. */
class TreeCategoriesTest {
    private fun ch(k: String, n: Int = 50) = CharacterEntity(gameId = 1, charKey = k, name = k.replaceFirstChar { it.uppercase() }, lineCount = n)
    private fun rel(f: String, t: String, label: String, type: String, auto: Boolean = false) =
        RelationshipEntity(gameId = 1, fromKey = f, toKey = t, label = label, type = type, isAuto = auto)

    private val ctx = GameCtx(
        GameEntity(id = 1, sourceUri = "x", sourceKind = "path", displayName = "G", protagonistKey = "mc"),
        listOf(ch("mc", 900), ch("mom"), ch("sis"), ch("amy"), ch("bob"), ch("boss"), ch("guy")),
        listOf(
            rel("mom", "mc", "Mother", "family"),
            rel("sis", "mc", "Stepsister", "family"),
            rel("sis", "mc", "Lover", "romance"), // relatives who are also lovers
            rel("amy", "mc", "Girlfriend", "romance"),
            rel("bob", "mc", "Best friend", "friend"),
            rel("boss", "mc", "Boss", "neutral"),
            rel("guy", "mc", "Knows", "neutral", auto = true),
            rel("mom", "amy", "Knows", "neutral", auto = true),
        ),
    )

    @Test fun categoriesAroundTheProtagonist() {
        val c = ctx.categoriesAround("mc", TreeFilter())
        assertEquals(setOf(RelationType.FAMILY), c["mom"])
        assertEquals(setOf(RelationType.FAMILY, RelationType.ROMANCE), c["sis"])
        assertEquals(setOf(RelationType.ROMANCE), c["amy"])
        assertEquals(setOf(RelationType.FRIEND), c["bob"])
        assertEquals(setOf(RelationType.ACQUAINTANCE), c["boss"]) // the label says what it is
        assertEquals(setOf(RelationType.NEUTRAL), c["guy"])
    }

    @Test fun aTabShowsOnlyItsKind() {
        val love = buildGraph(ctx, TreeFilter(category = RelationType.ROMANCE), "radial")!!
        assertEquals(setOf("mc", "sis", "amy"), love.nodes.toSet())
        // in Love interests the stepsister's link is the romance one, and her card says she's family too
        val sisEdge = love.edges.single { setOf(it.a, it.b) == setOf("mc", "sis") }
        assertEquals("Lover", sisEdge.rel.label)
        assertEquals(RelationType.ROMANCE, sisEdge.type)
        assertEquals("Lover · family", love.roles["sis"]?.text)

        val family = buildGraph(ctx, TreeFilter(category = RelationType.FAMILY), "tree")!!
        assertEquals(setOf("mc", "mom", "sis"), family.nodes.toSet())
        assertEquals("Stepsister · love interest", family.roles["sis"]?.text)

        val knows = buildGraph(ctx, TreeFilter(category = RelationType.NEUTRAL), "radial")!!
        assertEquals(setOf("mc", "guy"), knows.nodes.toSet())

        val all = buildGraph(ctx, TreeFilter(), "tree")!!
        assertTrue(all.nodes.containsAll(listOf("mom", "sis", "amy", "bob", "boss", "guy")))
    }

    @Test fun labelsNameEveryKind() {
        assertEquals(setOf(RelationType.FAMILY, RelationType.ROMANCE), RelationType.guessAll("step-sister and lover"))
        assertEquals(setOf(RelationType.FAMILY), RelationType.guessAll("aunt"))
        assertEquals(setOf(RelationType.ACQUAINTANCE), RelationType.guessAll("coworker"))
        assertEquals(setOf(RelationType.NEUTRAL), RelationType.guessAll("knows"))
    }
}
