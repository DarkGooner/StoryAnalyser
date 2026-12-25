package com.storyanalyser

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import com.storyanalyser.ai.StoryReading
import com.storyanalyser.data.reading.StoryNotes
import com.storyanalyser.ui.theme.StoryTheme
import com.storyanalyser.ui.theme.ThemeChoice
import com.storyanalyser.ui.timeline.Playback
import com.storyanalyser.ui.timeline.VideoControls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class VideoControlsTest {
    @get:Rule val compose = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private class Fake : Playback {
        var at = 5_000L
        override val positionMs get() = at
        override val durationMs = 100_000L
        override var playing = false
        override fun play() { playing = true }
        override fun pause() { playing = false }
        override fun seek(ms: Long) { at = ms }
    }

    @Test
    fun showsTimeAndSeeks() {
        val p = Fake()
        compose.setContent { StoryTheme(ThemeChoice.NOCTURNE) { VideoControls(p, false) {} } }
        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithTag("video-time").assertTextContains("0:05 / 1:40")
        compose.onNodeWithTag("video-seek").performTouchInput { click(center) }
        assertTrue("${p.at}", p.at in 48_000..52_000)
        compose.onNodeWithTag("video-seek").performTouchInput { down(centerLeft); moveTo(center); moveTo(androidx.compose.ui.geometry.Offset(width * 0.8f, centerY)); up() }
        assertTrue("${p.at}", p.at in 78_000..82_000)
    }

    @Test
    fun timeLeftComesFromThePartsRead() {
        val n = StoryNotes().apply { repeat(10) { parts += StoryNotes.Part(it, 0, 0, status = if (it < 4) "read" else "") } }
        // 36% of the whole job, the checks after the reading included
        assertEquals(426f, StoryReading.remaining(n, 240_000)!! / 1000f, 2f)
        // side by side: the relationship step moves the bar pair by pair
        val fast = StoryNotes().apply {
            sideBySide = true; stage = StoryNotes.Stage.CHECKING
            parts += StoryNotes.Part(0, 0, 0, status = "read").apply { for (x in listOf("b", "c", "d", "e")) ties += StoryNotes.Tie("1.1", "a", x, "Friend", "Friend", "friend", "", "", listOf(1)) }
        }
        assertEquals(0.65f, StoryReading.fraction(fast), 0.001f)
        fast.dropped += "a – b: nothing"; fast.dropped += "a – c: nothing"
        assertEquals(0.815f, StoryReading.fraction(fast), 0.001f)
        assertEquals(227f, StoryReading.remaining(fast, 1_000_000)!! / 1000f, 2f)
        assertEquals("1:04:09", StoryReading.clock(3_849_000)); assertEquals("1 h 4 min", StoryReading.duration(3_849_000))
    }
}
