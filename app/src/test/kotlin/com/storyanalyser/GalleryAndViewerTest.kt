package com.storyanalyser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.ai.NsfwInput
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.ui.AppRoot
import com.storyanalyser.ui.Dest
import com.storyanalyser.ui.theme.StoryTheme
import com.storyanalyser.ui.theme.ThemeChoice
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import androidx.compose.ui.test.printToString
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The gallery lists every picture (story and extras); the viewer swipes between them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h880dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryAndViewerTest {
    @get:Rule val compose = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun png(f: File, color: Int) {
        f.parentFile!!.mkdirs()
        val b = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        Canvas(b).drawColor(color)
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitFor(t: String) = compose.waitUntil(20_000) { compose.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun galleryAndSwipe() {
        val app = ApplicationProvider.getApplicationContext<StoryApp>()
        val dir = kotlin.io.path.createTempDirectory("gal").toFile()
        val g = File(dir, "game")
        File(g, "script.rpy").apply { parentFile!!.mkdirs() }.writeText(
            """
            define l = Character("Lisa")
            label start:
                scene cg_one
                l "First."
                scene cg_two
                l "Second."
                scene cg_three
                l "Third."
                return
            """.trimIndent(),
        )
        png(File(g, "images/cg_one.png"), Color.RED)
        png(File(g, "images/cg_two.png"), Color.GREEN)
        png(File(g, "images/cg_three.png"), Color.BLUE)
        // pictures the story never shows
        png(File(g, "images/bonus/bonus_a.png"), Color.YELLOW)
        png(File(g, "images/bonus/bonus_b.png"), Color.CYAN)
        png(File(g, "images/solo/only_one.png"), Color.MAGENTA)
        // interface art, translated pictures, odd formats and videos are files of the game like any other
        png(File(g, "gui/button/idle_background.png"), Color.GRAY)
        png(File(g, "images/icons/heart_icon.png"), Color.GRAY)
        png(File(g, "tl/english/images/title.png"), Color.WHITE)
        File(g, "images/cg_10.jfif").writeBytes(File(g, "images/cg_one.png").readBytes())
        File(g, "movies/scene.webm").apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(64) { 1 })
        val id = runBlocking { app.scanner.scan(GameSource(dir.path, "path", "Gallery Test")) {}.gameId }
        val (story, extras) = runBlocking { app.repository.galleryPictures(id) }
        assertEquals(listOf("cg_one", "cg_two", "cg_three"), story.map { it.asset.substringAfterLast('/').substringBeforeLast('.') })
        assertTrue(extras.map { it.asset.substringAfterLast('/').substringBeforeLast('.') }.containsAll(setOf("bonus_a", "bonus_b", "only_one")))
        // every picture and video file on disk is in the gallery, none twice
        val onDisk = dir.walkTopDown().filter { it.isFile && it.extension != "rpy" }.map { it.relativeTo(dir).path }.sorted().toList()
        val media = runBlocking { app.repository.allMedia(id) }
        assertEquals(onDisk, media.map { it.path }.sorted())
        assertEquals(11, media.size)
        assertEquals(listOf("game/movies/scene.webm"), media.filter { it.video }.map { it.path })

        app.prefs.setCurrentGame(id)
        compose.setContent { StoryTheme(ThemeChoice.NOCTURNE) { AppRoot(app) } }
        waitFor("Gallery Test")
        compose.onAllNodesWithContentDescription("Open navigation").onFirst().performClick()
        compose.onAllNodesWithText("Timeline").onLast().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Gallery").fetchSemanticsNodes().isNotEmpty() }
        // the drawer may still be closing: tap again until the gallery shows
        compose.waitUntil(20_000) {
            if (compose.onAllNodesWithText("All files", substring = true).fetchSemanticsNodes().isEmpty()) {
                runCatching { compose.onAllNodesWithContentDescription("Gallery").onFirst().performClick() }
                compose.mainClock.advanceTimeBy(500)
            }
            compose.onAllNodesWithText("All files · 11", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        // folders first, as in a file explorer
        for (f in listOf("gui", "images", "movies", "tl")) waitFor(f)
        waitFor("4 folders")
        compose.onAllNodesWithText("images").onFirst().performClick()
        waitFor("3 folders · 4 pictures")
        compose.onAllNodesWithText("Include subfolders").onFirst().performClick()
        waitFor("8 pictures")
        compose.onAllNodesWithContentDescription("Up one folder").onFirst().performClick()
        waitFor("10 pictures · 1 video")
        // hold to preview, release to close
        val tile = compose.onAllNodesWithContentDescription("bonus_a").onFirst()
        tile.performTouchInput { down(center); advanceEventTime(900); move() }
        compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("hold-preview")).fetchSemanticsNodes().isNotEmpty() }
        tile.performTouchInput { up() }
        compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("hold-preview")).fetchSemanticsNodes().isEmpty() }
        // the story's own pictures, in its order
        compose.onAllNodesWithText("In the story · 3").onFirst().performClick()
        waitFor("3 pictures · 0 videos")
        // open the first and swipe to the next one
        compose.onAllNodesWithContentDescription("cg_one").onFirst().performClick()
        waitFor("1 / 3")
        compose.onAllNodesWithText("1 / 3", substring = true).onFirst().assertExists()
        compose.onAllNodesWithContentDescription("cg_one").fetchSemanticsNodes() // viewer shows it
        compose.onAllNodes(androidx.compose.ui.test.isRoot()).onLast().performTouchInput { swipeLeft() }
        waitFor("2 / 3")
        compose.onAllNodes(androidx.compose.ui.test.isRoot()).onLast().performTouchInput { swipeLeft() }
        waitFor("3 / 3")
        // from the viewer to the story
        compose.onAllNodesWithText("Go to scene").onFirst().performClick()
        runCatching { waitFor("Third.") }.onFailure {
            compose.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().forEach { n -> println("ROOT>> " + n.config + " children " + n.children.size) }
            compose.onAllNodes(androidx.compose.ui.test.isRoot()).apply { for (i in 0 until fetchSemanticsNodes().size) println("TREE>> " + get(i).printToString()) }
            throw it
        }
    }

    @Test
    fun modelInput() {
        // pure red → R channel 1, others -1; the softmax of [NSFW, SFW]
        val px = IntArray(NsfwInput.SIZE * NsfwInput.SIZE) { Color.RED }
        val t = NsfwInput.fromPixels(px)
        val n = NsfwInput.SIZE * NsfwInput.SIZE
        assertEquals(1f, t[0], 1e-6f); assertEquals(-1f, t[n], 1e-6f); assertEquals(-1f, t[2 * n], 1e-6f)
        assertEquals(0.5f, NsfwInput.nsfwProbability(floatArrayOf(1f, 1f)), 1e-6f)
        assertTrue(NsfwInput.nsfwProbability(floatArrayOf(3f, -1f)) > 0.95f)
    }
}
