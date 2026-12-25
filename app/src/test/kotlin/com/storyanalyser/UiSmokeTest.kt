package com.storyanalyser

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.ui.AppRoot
import com.storyanalyser.ui.theme.StoryTheme
import com.storyanalyser.ui.theme.ThemeChoice
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Opens every screen of the real app on a scanned sample game and exercises the main
 * interactions, so layout/runtime crashes are caught without a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiSmokeTest {
    @get:Rule val compose = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private lateinit var app: StoryApp

    private fun res(n: String) = javaClass.getResourceAsStream("/renpy/$n")!!.use { it.readBytes() }

    @Before
    fun setUp() = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        val dir = kotlin.io.path.createTempDirectory("game").toFile()
        File(dir, "game").mkdirs()
        File(dir, "game/script.rpy").writeBytes(res("sample.rpy"))
        File(dir, "game/archive.rpa").writeBytes(res("archive.rpa"))
        val out = app.scanner.scan(GameSource(dir.path, "path", "Hollow Sample")) {}
        // a relationship so the tree and the "Name | Relationship" tags have content
        val prot = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.db.scanDao().game(out.gameId)!!.protagonistKey } ?: "mc"
        app.repository.saveRelationship(com.storyanalyser.data.db.RelationshipEntity(0, out.gameId, "e", prot, "Sister", "family", false))
        app.repository.saveRelationship(com.storyanalyser.data.db.RelationshipEntity(0, out.gameId, "e", prot, "Lover", "romance", false))
        app.repository.saveRelationship(com.storyanalyser.data.db.RelationshipEntity(0, out.gameId, "s", prot, "Classmate", "friend", false))
        app.prefs.setCurrentGame(out.gameId)
    }

    private fun waitFor(text: String) {
        try {
            compose.waitUntil(8_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: Throwable) {
            println("=== waiting for '$text' — screen was:\n" + compose.onAllNodes(androidx.compose.ui.test.isRoot()).onFirst().printToString(maxDepth = 30))
            throw e
        }
    }

    /** Saves what is on screen to build/screens/<name>.png (for reviewing the UI without a device). */
    private fun shot(name: String) {
        compose.waitForIdle()
        val dir = File(System.getProperty("user.dir"), "build/screens").apply { mkdirs() }
        val view = compose.activity.window.decorView
        val bmp = android.graphics.Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bmp))
        File(dir, "$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun everyScreenOpensAndReacts() {
        compose.setContent { StoryTheme(ThemeChoice.NOCTURNE) { AppRoot(app) } }

        // Home summary
        waitFor("Hollow Sample")
        compose.onNodeWithText("Recent projects").assertExists()
        shot("1-home")

        // Timeline: pending choice, pick an option, then change it
        compose.onAllNodesWithText("Timeline")[0].performClick()
        waitFor("Read all")
        shot("2a-timeline-contents")
        compose.onAllNodesWithText("Read all").onFirst().performClick()
        waitFor("MAKE A CHOICE")
        compose.onAllNodesWithText("Hello, world!").onFirst().assertExists()
        compose.onAllNodesWithText("Sister", substring = true).onFirst().assertExists() // "Eileen  |  Sister"
        shot("2-timeline-pending")
        compose.onNodeWithText("To the park").performScrollTo().performClick()
        waitFor("The park it is!")
        shot("3-timeline-chosen")
        compose.onNodeWithText("Change").performScrollTo().performClick()
        waitFor("MAKE A CHOICE")
        // (Bottom sheets open in their own window, which Robolectric cannot drive reliably; they are left out.)
        compose.onNodeWithContentDescription("All scenes").assertExists()
        compose.onAllNodesWithContentDescription("Back").onFirst().performClick()
        waitFor("Read all")
        // dialogue search from the contents: a line, opened in its scene
        compose.onNodeWithText("Search dialogue and scenes").performTextInput("park it")
        waitFor("1 line")
        shot("2b-timeline-search")
        compose.onAllNodesWithText("The park it is!", substring = true).onFirst().performClick()
        waitFor("The park it is!")
        shot("2c-timeline-search-opened")
        compose.onAllNodesWithContentDescription("Back").onFirst().performClick()
        waitFor("Read all")
        compose.onNodeWithContentDescription("Clear").performClick()

        // Drawer → Character Tree
        compose.onAllNodesWithContentDescription("Open navigation").onFirst().performClick()
        compose.onAllNodesWithText("Character Tree").onLast().performClick()
        waitFor("Everyone")
        shot("4-tree-radial")
        compose.onNodeWithText("Love interests").performClick()
        compose.waitForIdle()
        shot("4b-tree-love-interests")
        compose.onNodeWithText("Family").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Everyone").performClick()
        compose.onNodeWithText("Tree").performClick()
        compose.onNodeWithContentDescription("Fit to screen").performClick()
        shot("5-tree-layout")
        compose.onNodeWithContentDescription("Zoom in").performClick()
        compose.onNodeWithContentDescription("Reset layout").performClick()

        // Drawer → Characters → detail
        compose.onAllNodesWithContentDescription("Open navigation").onFirst().performClick()
        compose.onAllNodesWithText("Character Dialogue").onLast().performClick()
        waitFor("Eileen")
        shot("6-characters")
        compose.onAllNodesWithText("Eileen").onFirst().performClick()
        waitFor("Talks most with")
        shot("7-character-detail")
        compose.onAllNodesWithText("Hello, world!").onFirst().assertExists()
        compose.onNodeWithContentDescription("Search lines").performClick()

        // Settings (back from the detail screen first)
        compose.onNodeWithContentDescription("Back").performClick()
        waitFor("Character Dialogue")
        compose.onAllNodesWithContentDescription("Open navigation").onFirst().performClick()
        compose.onAllNodesWithText("Settings").onLast().performClick()
        waitFor("Parsed project cache")
        shot("8-settings")
        compose.onNodeWithText("Show narration").performClick()
    }
}
