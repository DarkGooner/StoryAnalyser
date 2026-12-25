package com.storyanalyser

import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.ui.AppRoot
import com.storyanalyser.ui.theme.StoryTheme
import com.storyanalyser.ui.theme.ThemeChoice
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The adult-scenes section: found at analysis, listed by kind, read on their own. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h880dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AdultScreenTest {
    @get:Rule val compose = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @org.junit.Before
    fun fresh() { com.storyanalyser.ui.KeptState.forget("") }

    private fun shot(name: String) {
        compose.waitForIdle()
        val v = compose.activity.window.decorView
        val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(b))
        File(System.getProperty("user.dir"), "build/screens").apply { mkdirs() }.resolve("$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitFor(t: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun listsAndReadsAdultScenes() {
        val app = ApplicationProvider.getApplicationContext<StoryApp>()
        val dir = kotlin.io.path.createTempDirectory("adult").toFile()
        File(dir, "game/script.rpy").apply { parentFile!!.mkdirs() }.writeText(
            """
            define mc = Character("Mark")
            define l = Character("Lisa")
            define a = Character("Anna")
            label start:
                scene bg_kitchen
                mc "Morning! Did you sleep well?"
                l "Like a baby. Let's grab breakfast."
                mc "Sure, eggs again?"
                l "Always eggs."
                jump lisa_sex_night
            label lisa_sex_night:
                scene bg_bedroom
                l "Come here. I've been waiting all day."
                mc "You look amazing tonight."
                l "Ahh~ Your cock is so big!"
                mc "Your pussy is so tight..."
                l "Mmmh! Harder! Don't stop!"
                mc "I'm gonna cum!"
                l "Cum inside me!"
                l "*Pant* *Pant* That was amazing."
                jump next_day
            label next_day:
                scene bg_kitchen
                mc "Breakfast again."
                l "Eggs."
                mc "Of course."
                a "Hi you two!"
                a "Anyone want coffee?"
                mc "Yes please."
                return
            """.trimIndent(),
        )
        val id = runBlocking { app.scanner.scan(GameSource(dir.path, "path", "Adult Test")) {}.gameId }
        val scenes = runBlocking { app.repository.adultScenes(id) }
        assertEquals(1, scenes.size)
        assertTrue(scenes[0].categories.toString(), "couple" in scenes[0].categories && "creampie" in scenes[0].categories)
        app.prefs.setCurrentGame(id)
        app.prefs.setAdult(true)

        compose.setContent { StoryTheme(ThemeChoice.NOCTURNE) { AppRoot(app) } }
        waitFor("Adult Test")
        compose.onAllNodesWithContentDescription("Open navigation").onFirst().performClick()
        compose.onAllNodesWithText("Adult scenes").onLast().performClick()
        waitFor("Read this scene")
        compose.onAllNodesWithText("Creampie", substring = true).onFirst().assertExists()
        // a kind tapped twice is unselected again
        compose.onAllNodesWithText("Couple", substring = true).onFirst().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Couple", substring = true).onFirst().performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Couple", substring = true).fetchSemanticsNodes().isNotEmpty())
        shot("adult-list")
        compose.onAllNodesWithText("Lisa sex night").onFirst().performClick()
        waitFor("Your cock is so big")
        waitFor("End of this adult scene")
        // only the scene: not the next morning
        assertTrue(compose.onAllNodesWithText("Anyone want coffee?").fetchSemanticsNodes().isEmpty())
        shot("adult-reader")
        compose.onAllNodesWithText("Back to the list").onFirst().performClick()
        waitFor("Read this scene")
    }

    /** Once the AI has read the story its scenes take the place of the quick look, with a title and a sentence each. */
    @Test
    fun showsWhatTheAiFound() {
        val app = ApplicationProvider.getApplicationContext<StoryApp>()
        val dir = kotlin.io.path.createTempDirectory("adult2").toFile()
        File(dir, "game/script.rpy").apply { parentFile!!.mkdirs() }.writeText("image pool = \"images/pool.png\"\ndefine l = Character(\"Lisa\")\ndefine m = Character(\"Mark\")\nlabel start:\n    scene pool\n" + (1..22).joinToString("\n") { "    ${if (it % 2 == 0) "l" else "m"} \"Line number $it of the evening.\"" } + "\n    scene black\n" + (23..40).joinToString("\n") { "    ${if (it % 2 == 0) "l" else "m"} \"Line number $it of the evening.\"" } + "\n    return\n")
        File(dir, "game/images/pool.png").apply { parentFile!!.mkdirs() }.outputStream().use { o ->
            val b = android.graphics.Bitmap.createBitmap(640, 360, android.graphics.Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(b).apply { drawColor(0xFF7FC4DD.toInt()); drawRect(0f, 170f, 640f, 360f, android.graphics.Paint().apply { color = 0xFF2F8FB5.toInt() }); drawCircle(520f, 80f, 45f, android.graphics.Paint().apply { color = 0xFFFFE39A.toInt() }) }
            b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o)
        }
        val id = runBlocking { app.scanner.scan(GameSource(dir.path, "path", "Read Test")) {}.gameId }
        app.prefs.setCurrentGame(id); app.prefs.setAdult(true)
        app.prefs.setAi(com.storyanalyser.data.ai.AiConfig(enabled = true, endpoints = listOf(com.storyanalyser.data.ai.AiEndpoint("f", com.storyanalyser.data.ai.AiProvider.FREEPI, "Freepi", "http://127.0.0.1:9", apiKey = "k"))))
        compose.setContent { StoryTheme(ThemeChoice.NOCTURNE) { AppRoot(app) } }
        waitFor("Read Test")
        compose.onAllNodesWithContentDescription("Open navigation").onFirst().performClick()
        compose.onAllNodesWithText("Adult scenes").onLast().performClick()
        waitFor("Find scenes with AI"); shot("adult-find")
        val seqs = runBlocking { app.repository.linesBetween(id, 0, 1000) }.map { it.seq }
        fun sc(a: Int, b: Int, sure: Boolean, t: String, w: String, vararg k: String) = com.storyanalyser.data.AdultScene(seqs[a], seqs[b], 0f, sure, setOf("ai"), k.toSet(), listOf("l", "m"), b - a + 1, t, w)
        val n = com.storyanalyser.data.reading.AdultNotes(1).apply {
            stage = com.storyanalyser.data.reading.AdultNotes.Stage.DONE; parts += com.storyanalyser.data.reading.AdultNotes.Part(0, "read")
            scenes += sc(5, 8, true, LONG, "After dinner Lisa asks Mark to stay, and they spend the night together while the lights of the pool are still on outside.", "couple", "vaginal")
            scenes += sc(25, 28, false, "Morning in the cabin", "They wake up together; what happened is only hinted at.", "couple", "foreplay")
        }
        // the picture put on screen before the scene began stands for it; a black screen for none
        val pool = runBlocking { app.repository.scenePicture(id, seqs[5], seqs[8]) }
        assertEquals("game/images/pool.png" to false, pool?.path to pool?.video)
        assertEquals(null, runBlocking { app.repository.scenePicture(id, seqs[25], seqs[28]) })
        app.irStore.writeAdultNotes(id, n.toJson()); compose.runOnUiThread { app.adultReading.version.value++ }
        waitFor(LONG); waitFor("Implied")
        // the picture is drawn behind the text, not only looked up: the card's top shows its light sky
        var blue = 0
        for (i in 0 until 40) {
            compose.waitForIdle(); Thread.sleep(150); compose.mainClock.advanceTimeBy(200)
            val v = compose.activity.window.decorView
            val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
            compose.runOnUiThread { v.draw(android.graphics.Canvas(b)) }
            val y = compose.onAllNodesWithText(LONG).onFirst().fetchSemanticsNode().boundsInRoot.top.toInt() + 40
            blue = android.graphics.Color.blue(b.getPixel(v.width / 3, y))
            if (blue > 100) break
        }
        assertTrue("blue $blue", blue > 100); shot("adult-ai")
        compose.onAllNodesWithText("Hide implied").onFirst().performClick(); compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Morning in the cabin").fetchSemanticsNodes().isEmpty())
        compose.onAllNodesWithText(LONG).onFirst().performClick()
        waitFor("Line number 6 of"); waitFor("End of this adult scene")
    }

    private companion object { const val LONG = "Lisa's room after dinner, with the window open to the pool" }
}
