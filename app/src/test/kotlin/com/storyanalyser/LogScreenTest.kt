package com.storyanalyser

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.core.io.Problems
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.ui.AppRoot
import com.storyanalyser.ui.theme.StoryTheme
import com.storyanalyser.ui.theme.ThemeChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The i on the home screen opens the log; it can be copied. SHOT_DIR=<out> saves pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LogScreenTest {
    @get:Rule val compose = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<StoryApp>()
    private fun wait(t: String) = compose.waitUntil(20_000) { compose.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun shot(name: String) = System.getenv("SHOT_DIR")?.let { d ->
        repeat(3) { compose.waitForIdle(); Thread.sleep(200); compose.mainClock.advanceTimeBy(300) }
        val v = compose.activity.window.decorView; val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { v.draw(android.graphics.Canvas(b)) }
        File(File(d).apply { mkdirs() }, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun theLogOpensFromHomeAndCanBeCopied() {
        val root = kotlin.io.path.createTempDirectory("lg").toFile(); val g = File(root, "game").apply { mkdirs() }
        File(g, "script.rpy").writeText("define m = Character(\"Mia\")\nlabel start:\n    m \"Hello.\"\n    ??? odd line\n    jump lost_part\n")
        File(g, "day1.rpyc").writeBytes("ENCRYPTED!stuff".toByteArray())
        val id = runBlocking { app.scanner.scan(GameSource(root.path, "path", "My game")) {}.gameId }
        Problems.report("Picture", "game/images/mia.webp", Problems.Kind.UNREAD, "Can't be shown", java.io.IOException("Bad data"), game = id)
        app.prefs.setCurrentGame(id)
        compose.setContent { StoryTheme(ThemeChoice.NOCTURNE) { AppRoot(app) } }
        compose.waitUntil(20_000) { compose.onAllNodes(hasContentDescription("Log")).fetchSemanticsNodes().isNotEmpty() }
        shot("l0")
        compose.onNode(hasContentDescription("Log")).performClick()
        wait("Not read 2"); shot("l1")
        compose.onNodeWithText("game/day1.rpyc", substring = true).performClick()
        wait("starts with 45 4E"); shot("l2")
        compose.onNodeWithText("Copy").performClick(); wait("Copied")
        val clip = app.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
        for (t in listOf("Story Analyser log", "Game \"My game\", RENPY", "day1.rpyc", "odd line", "lost_part", "mia.webp")) assertTrue(t, clip.contains(t))
        System.getenv("SHOT_DIR")?.let { File(it, "log.txt").writeText(clip) }
        compose.onNode(hasContentDescription("Clear the log")).performClick(); wait("No failures recorded")
        runBlocking(Dispatchers.IO) { app.problems.flush() }
    }
}
