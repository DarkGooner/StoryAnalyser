package com.storyanalyser.data

import com.storyanalyser.data.db.TimelineEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class StoryContentsTest {
    private fun label(seq: Long, name: String, end: Long? = null) = TimelineEntity(1, seq, 0, 0, name, null, null, -1, name, null, endSeq = end)

    @Test
    fun episodesGroupScenesEvenWithoutTheirOwnDialogue() {
        val labels = listOf(label(0, "start", 5), label(5, "episode1", 6), label(6, "ep1_bar", 20), label(20, "ep1_home", 30), label(30, "episode_2", 31), label(31, "ep2_beach", 50))
        val counts = mapOf<String?, Int>("start" to 4, "ep1_bar" to 10, "ep1_home" to 8, "ep2_beach" to 12)
        val c = StoryContents.build(labels, counts, section = null, maxSeq = 50, files = emptyMap())
        assertEquals(listOf("Before it begins", "Episode 1", "Episode 2"), c.groups.map { it.title })
        assertEquals(listOf("Ep 1 bar", "Ep 1 home"), c.groups[1].events.map { it.title })
        assertEquals("ep1_home", c.containing(25)?.label)
        assertEquals("ep2_beach", c.next(c.byLabel("ep1_home")!!)?.label)
    }

    @Test
    fun filesGroupWhenThereAreNoEpisodesAndUnreachedComeLast() {
        val labels = listOf(label(0, "start", 10), label(10, "park_walk", 20), label(20, "gallery_1", 30))
        val counts = mapOf<String?, Int>("start" to 5, "park_walk" to 5, "gallery_1" to 5)
        val files = mapOf("start" to "game/script.rpy", "park_walk" to "game/loc/loc9_park.rpy", "gallery_1" to "game/gallery.rpy")
        val c = StoryContents.build(labels, counts, section = 20, maxSeq = 30, files = files)
        assertEquals(listOf("Script", "Loc 9 park", "Gallery"), c.groups.map { it.title })
        assertFalse(c.groups.last().reached)
    }

    @Test
    fun nestedScenesAreLinks() {
        val labels = listOf(label(0, "a", 40), label(10, "b", 20))
        val c = StoryContents.build(labels, mapOf<String?, Int>("a" to 5, "b" to 5), null, 40, emptyMap())
        assertEquals(setOf(10L), c.nestedIn(c.byLabel("a")!!).keys)
        assertEquals("b", c.containing(15)?.label)
        assertEquals("a", c.containing(25)?.label)
    }
}
