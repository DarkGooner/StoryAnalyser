package com.storyanalyser

import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.assertIsDisplayed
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

/** Dev-only screenshots of a real game: GAME_DIR=/path ./gradlew :app:testDebugUnitTest --tests '*RealGameScreens*' */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h880dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RealGameScreens {
    @get:Rule val compose = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun shot(name: String) {
        compose.waitForIdle()
        val dir = File(System.getProperty("user.dir"), "build/screens-real").apply { mkdirs() }
        val view = compose.activity.window.decorView
        val bmp = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bmp))
        File(dir, "$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun screens() {
        val dirPath = System.getenv("GAME_DIR")
        assumeTrue(dirPath != null)
        val app = ApplicationProvider.getApplicationContext<StoryApp>()
        runBlocking {
            val out = app.scanner.scan(GameSource(dirPath!!, "path", "Real Game")) {}
            app.prefs.setCurrentGame(out.gameId)
            app.prefs.treeLayout = "tree"
        }
        compose.setContent { StoryTheme(ThemeChoice.NOCTURNE) { AppRoot(app) } }
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Real Game", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Timeline")[0].performClick()
        compose.waitUntil(20_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty() &&
                (compose.onAllNodes(androidx.compose.ui.test.hasText("lines", substring = true)).fetchSemanticsNodes().isNotEmpty() || compose.onAllNodes(androidx.compose.ui.test.hasText("CHOICE", substring = true)).fetchSemanticsNodes().isNotEmpty() || compose.onAllNodes(androidx.compose.ui.test.hasText("MAKE A CHOICE", substring = true)).fetchSemanticsNodes().isNotEmpty())
        }
        compose.waitForIdle()
        shot("1-timeline")
        val choice = System.getenv("CHOICE_TEXT")
        // All branches: scroll to a player choice, pick another option, and stay there.
        if (choice != null) {
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Show all branches").performClick()
        Thread.sleep(800); compose.waitForIdle()
        val list = compose.onAllNodes(androidx.compose.ui.test.hasScrollToIndexAction()).onFirst()
        list.performScrollToNode(androidx.compose.ui.test.hasText(choice))
        compose.waitForIdle()
        shot("1b-choice")
        compose.onNodeWithText(choice).performClick()
        compose.waitForIdle(); Thread.sleep(800); compose.waitForIdle()
        shot("1c-after-pick")
        compose.onNodeWithText(choice).assertIsDisplayed() // still on screen: no jump to the top
        }
        compose.onAllNodesWithContentDescription("Open navigation").onFirst().performClick()
        compose.onAllNodesWithText("Character Tree").onLast().performClick()
        compose.waitUntil(8_000) { compose.onAllNodesWithText("Legend").fetchSemanticsNodes().isNotEmpty() }
        shot("2-tree")
        compose.onNodeWithContentDescription("Fit to screen").performClick()
        Thread.sleep(600); compose.mainClock.advanceTimeBy(800)
        shot("3-tree-fit")
        compose.onNodeWithText("Radial").performClick()
        compose.waitForIdle()
        shot("4-radial")
        compose.onNodeWithContentDescription("Fit to screen").performClick()
        compose.mainClock.advanceTimeBy(800)
        shot("5-radial-fit")
    }
}
