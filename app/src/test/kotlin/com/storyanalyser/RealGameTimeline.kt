package com.storyanalyser

import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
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

/**
 * Dev-only: the scenes list, one scene, and a character's line opened in the timeline.
 * GAME_DIR=/path [CHAR_NAME=Miroslav] ./gradlew :app:testDebugUnitTest --tests '*RealGameTimeline*'
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h880dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RealGameTimeline {
    @get:Rule val compose = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun shot(name: String) {
        compose.waitForIdle()
        val dir = File(System.getProperty("user.dir"), "build/screens-real").apply { mkdirs() }
        val view = compose.activity.window.decorView
        val bmp = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bmp))
        File(dir, "$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitText(t: String, ms: Long = 20_000) = compose.waitUntil(ms) { compose.onAllNodes(hasText(t, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun timeline() {
        val dirPath = System.getenv("GAME_DIR")
        assumeTrue(dirPath != null)
        val app = ApplicationProvider.getApplicationContext<StoryApp>()
        runBlocking {
            val out = app.scanner.scan(GameSource(dirPath!!, "path", "Real Game")) {}
            app.prefs.setCurrentGame(out.gameId)
        }
        compose.setContent { StoryTheme(ThemeChoice.NOCTURNE) { AppRoot(app) } }
        waitText("Real Game", 15_000)
        compose.onAllNodesWithText("Timeline")[0].performClick()
        waitText("scenes")
        shot("t1-contents")
        // open the first scene of the open group
        compose.onAllNodes(hasText("lines", substring = true)).fetchSemanticsNodes()
        compose.onAllNodesWithContentDescription("Collapse").onFirst() // the expanded group
        System.getenv("GROUP_TEXT")?.let { compose.onAllNodesWithText(it).onFirst().performClick(); compose.waitForIdle() }
        val sceneText = System.getenv("SCENE_TEXT")
        if (sceneText != null) compose.onAllNodesWithText(sceneText).onFirst().performClick()
        else compose.onAllNodes(hasText(" lines", substring = true))[1].performClick()
        try { waitText("SCENE ", 20_000) } catch (e: Throwable) { shot("t2-fail"); throw e }
        Thread.sleep(500); compose.waitForIdle()
        shot("t2-scene")
        compose.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToIndex(compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().first().config[androidx.compose.ui.semantics.SemanticsProperties.CollectionInfo].rowCount.coerceAtLeast(1) - 1)
        Thread.sleep(500); compose.waitForIdle()
        shot("t3-scene-end")
        compose.onAllNodesWithContentDescription("Back").onFirst().performClick()
        try { waitText("CONTINUE READING") } catch (e: Throwable) { shot("t4-fail"); throw e }
        shot("t4-contents-continue")

        val who = System.getenv("CHAR_NAME") ?: return
        compose.onAllNodesWithContentDescription("Open navigation").onFirst().performClick()
        compose.onAllNodesWithText("Character Dialogue").onLast().performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty() }
        Thread.sleep(800); compose.waitForIdle()
        compose.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(hasText(who))
        compose.onAllNodesWithText(who).onFirst().performClick()
        Thread.sleep(1500); compose.waitForIdle()
        Thread.sleep(500); compose.waitForIdle()
        // a line a little way down the list
        val lines = compose.onAllNodes(androidx.compose.ui.test.hasClickAction())
        shot("t5-character")
        val lineText = System.getenv("LINE_TEXT") ?: return
        compose.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(hasText(lineText, substring = true))
        compose.onAllNodes(hasText(lineText, substring = true)).onFirst().performClick()
        waitText("Show in Timeline")
        compose.onAllNodesWithText("Show in Timeline").onFirst().performClick()
        waitText(lineText.take(12))
        Thread.sleep(1200); compose.waitForIdle()
        shot("t6-jumped")
        compose.onAllNodes(hasScrollToIndexAction()).onFirst().performTouchInput { swipeDown() }
        Thread.sleep(400); compose.waitForIdle()
        compose.onAllNodes(hasScrollToIndexAction()).onFirst().performTouchInput { swipeDown() }
        Thread.sleep(400); compose.waitForIdle()
        shot("t7-scrolled-up")
    }
}
