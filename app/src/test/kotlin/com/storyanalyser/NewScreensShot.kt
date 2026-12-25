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
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Dev-only: SHOT_GAME=<folder> [SHOT_NOTES=notes.json] SHOT_DIR=<out>: the Story, tree and gallery screens of a real game. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NewScreensShot {
    @get:Rule val compose = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val out = System.getenv("SHOT_DIR")?.let { File(it).apply { mkdirs() } }

    private fun shot(name: String) {
        repeat(6) { compose.waitForIdle(); Thread.sleep(250); compose.mainClock.advanceTimeBy(300) }
        // the topmost window: dialogs and sheets are windows of their own
        val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
        @Suppress("UNCHECKED_CAST") val views = wm.javaClass.getDeclaredField("mViews").apply { isAccessible = true }.get(wm) as List<android.view.View>
        val b = android.graphics.Bitmap.createBitmap(compose.activity.window.decorView.width, compose.activity.window.decorView.height, android.graphics.Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { val c = android.graphics.Canvas(b); views.forEach { it.draw(c) } }
        File(out, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun wait(t: String) = compose.waitUntil(20_000) { compose.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun drawer(item: String) {
        compose.onAllNodesWithContentDescription("Open navigation").onFirst().performClick(); compose.waitForIdle()
        compose.onAllNodesWithText(item).onLast().performClick(); compose.waitForIdle()
    }

    @Test
    fun shots() {
        val g = System.getenv("SHOT_GAME"); assumeTrue(g != null && out != null)
        val app = ApplicationProvider.getApplicationContext<StoryApp>()
        val id = runBlocking { app.scanner.scan(GameSource(g!!, "path", System.getenv("STORY") ?: "Game")) {}.gameId }
        val media = runBlocking { app.repository.allMedia(id) }
        println("SHOT media ${media.size} pictures ${media.count { !it.video }} videos ${media.count { it.video }}")
        File(out, "media.txt").writeText(media.joinToString("\n") { it.path })
        app.prefs.setCurrentGame(id)
        app.prefs.treeLayout = "radial"
        compose.setContent { StoryTheme(ThemeChoice.NOCTURNE) { AppRoot(app) } }
        compose.waitForIdle()
        drawer("Story"); wait("Read the whole story"); shot("1-story-empty")
        drawer("Character Tree"); wait("hasn't been read"); shot("2-tree-empty")
        System.getenv("SHOT_NOTES")?.let { f ->
            runBlocking { app.irStore.writeStoryNotes(id, File(f).readText()); app.scanner.applyStoryNotes(id); app.reading.version.value++ }
            shot("3-tree"); compose.onAllNodesWithContentDescription("Fit to screen").onFirst().performClick(); shot("4-tree-fit")
            compose.onAllNodesWithText("Mia").fetchSemanticsNodes().firstOrNull()?.let { compose.onAllNodesWithText("Mia").onFirst().performClick(); shot("5-person")
                runCatching { compose.onAllNodesWithText("Why?").onFirst().performClick(); shot("6-why") }
                compose.activity.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle() }
            runCatching { drawer("Story"); shot("7-story"); compose.onAllNodesWithText("Parts", substring = true).onFirst().performClick(); shot("8-parts"); compose.onAllNodesWithText("People", substring = true).onFirst().performClick(); shot("9-people") }.onFailure { println("SHOT story: ${it.message?.take(200)}") }
        }
        if (media.isNotEmpty()) {
            drawer("Timeline"); compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Gallery").fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodesWithContentDescription("Gallery").onFirst().performClick(); wait("All files"); shot("g1-gallery")
            compose.onAllNodesWithText("Include subfolders").onFirst().performClick(); compose.onAllNodesWithContentDescription("File names").onFirst().performClick(); shot("g2-all")
        }
    }
}
