package com.storyanalyser

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.data.ai.AiConfig
import com.storyanalyser.data.ai.AiEndpoint
import com.storyanalyser.data.ai.AiProvider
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

/** Opening a game that asks who people are: the app asks first, and keeps the answers. SHOT_DIR=<out> saves pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupScreenTest {
    @get:Rule val compose = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun shot(name: String) {
        val out = System.getenv("SHOT_DIR")?.let { File(it).apply { mkdirs() } } ?: return
        repeat(4) { compose.waitForIdle(); Thread.sleep(200); compose.mainClock.advanceTimeBy(300) }
        val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
        @Suppress("UNCHECKED_CAST") val views = wm.javaClass.getDeclaredField("mViews").apply { isAccessible = true }.get(wm) as List<android.view.View>
        val b = android.graphics.Bitmap.createBitmap(compose.activity.window.decorView.width, compose.activity.window.decorView.height, android.graphics.Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { val c = android.graphics.Canvas(b); views.forEach { it.draw(c) } }
        File(out, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun wait(t: String) = compose.waitUntil(20_000) { compose.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun asksBeforeReadingAndKeepsTheAnswers() {
        val app = ApplicationProvider.getApplicationContext<StoryApp>()
        val root = kotlin.io.path.createTempDirectory("ask").toFile(); File(root, "game").mkdirs()
        File(root, "game/script.rpy").writeText(
            """
            define m = Character("Mia")
            define mc = Character("Matt")
            default mia_rel = "roommate"
            label start:
                ${'$'} candy_rel = renpy.input("Who is Candy to you?", default="landlady")
                menu:
                    "How do you know Tess?"
                    "From school":
                        ${'$'} tess_rel = "classmate"
                    "From work":
                        ${'$'} tess_rel = "coworker"
                mc "Mia is my [mia_rel], and we have lived here for years."
                m "And Candy is your [candy_rel], so be nice to her, and to your [tess_rel] Tess."
                return
            """.trimIndent(),
        )
        val id = runBlocking { app.scanner.scan(GameSource(root.path, "path", "Summer")) {}.gameId }
        app.prefs.setAi(AiConfig(enabled = true, endpoints = listOf(AiEndpoint("f", AiProvider.FREEPI, "Freepi", "http://127.0.0.1:9", apiKey = "k"))))
        app.prefs.setCurrentGame(id)
        compose.setContent { StoryTheme(ThemeChoice.NOCTURNE) { AppRoot(app) } }
        wait("This game lets you choose"); shot("s1-ask")
        compose.onNodeWithText("Set them").performClick()
        wait("Who is Candy to you?"); shot("s2-setup")
        compose.onNode(hasSetTextAction() and hasText("landlady")).performTextReplacement("aunt")
        compose.onNodeWithText("coworker").performClick()
        shot("s3-filled")
        compose.onNodeWithText("Only save").performClick()
        compose.waitUntil(10_000) { app.irStore.readSetup(id).words.isNotEmpty() }
        assertEquals(mapOf("candy_rel" to "aunt", "tess_rel" to "coworker"), app.irStore.readSetup(id).words)
        assertTrue(app.irStore.readSetup(id).seen)
        assertTrue(compose.onAllNodesWithText("This game lets you choose").fetchSemanticsNodes().isEmpty())
    }
}
