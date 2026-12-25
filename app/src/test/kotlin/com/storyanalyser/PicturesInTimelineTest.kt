package com.storyanalyser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToString
import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.data.BranchMode
import com.storyanalyser.data.PlayItem
import com.storyanalyser.data.PlayOptions
import com.storyanalyser.data.PlaythroughWalker
import com.storyanalyser.data.WalkKey
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.ui.AppRoot
import com.storyanalyser.ui.theme.StoryTheme
import com.storyanalyser.ui.theme.ThemeChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** CGs from scene statements show up in the reader: declared, automatic, expression, variants; sprites skipped. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h880dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PicturesInTimelineTest {
    @get:Rule val compose = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun png(f: File, color: Int, label: String) {
        f.parentFile!!.mkdirs()
        val b = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.drawColor(color)
        c.drawText(label, 40f, 190f, Paint().apply { this.color = Color.WHITE; textSize = 48f; isAntiAlias = true })
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun picturesAppearInTheReader() {
        val app = ApplicationProvider.getApplicationContext<StoryApp>()
        val dir = kotlin.io.path.createTempDirectory("cg").toFile()
        val g = File(dir, "game")
        File(g, "script.rpy").apply { parentFile!!.mkdirs() }.writeText(
            """
            define l = Character("Lisa", image="lisa")
            define mc = Character("Me")
            image ep001_beach = "images/cg/ep001_beach.png"
            default lisa_love = 0
            label start:
                scene ep001_beach with fade
                "We arrived at the beach."
                show lisa happy
                l "Hi!"
                menu:
                    "Swim":
                        ${'$'} lisa_love += 1
                        scene expression eye_blink("ep001_swim")
                        l "The water is great."
                    "Stay":
                        scene ep001_sand
                        l "Let's rest."
                if lisa_love > 0:
                    scene ep001_sunset_happy
                else:
                    scene ep001_sunset_sad
                mc "What a day."
            """.trimIndent(),
        )
        png(File(g, "images/cg/ep001_beach.png"), Color.rgb(40, 110, 170), "ep001_beach")
        png(File(g, "images/cg/ep001_swim.png"), Color.rgb(20, 140, 150), "ep001_swim")
        png(File(g, "images/ep001_sand.png"), Color.rgb(190, 160, 90), "ep001_sand")
        png(File(g, "images/sunset/ep001_sunset_happy.png"), Color.rgb(220, 120, 60), "sunset happy")
        png(File(g, "images/sunset/ep001_sunset_sad.png"), Color.rgb(90, 70, 120), "sunset sad")
        png(File(g, "images/lisa.png"), Color.rgb(200, 80, 140), "lisa sprite")

        val id = runBlocking {
            val out = app.scanner.scan(GameSource(dir.path, "path", "CG Test")) {}
            app.prefs.setCurrentGame(out.gameId)
            out.gameId
        }
        val items = runBlocking {
            withContext(Dispatchers.IO) {
                val counts = mapOf<String?, Int>("start" to 5)
                PlaythroughWalker(app.db.storyDao(), id, PlayOptions(mode = BranchMode.ALL_BRANCHES), counts).walk(WalkKey(0), 200).items
            }
        }
        val pics = items.filterIsInstance<PlayItem.Picture>().map { it.asset.substringAfterLast('/') }
        assertEquals(listOf("ep001_beach.png", "ep001_swim.png"), pics) // sprite left out; menu shows its first tab
        val variants = items.filterIsInstance<PlayItem.Pictures>().single().items.map { it.asset.substringAfterLast('/') }
        assertEquals(listOf("ep001_sunset_happy.png", "ep001_sunset_sad.png"), variants)
        assertTrue(items.none { it is PlayItem.Tabs && it.isCondition }) // image-only `if` is not a branch tab
        // play-through with the first option chosen
        runBlocking {
            withContext(Dispatchers.IO) {
                val first = PlaythroughWalker(app.db.storyDao(), id, PlayOptions(), mapOf("start" to 5)).walk(WalkKey(0), 200).items
                val menu = (first.last() as PlayItem.Pending).menu.seq
                val picked = PlaythroughWalker(app.db.storyDao(), id, PlayOptions(selections = com.storyanalyser.data.Selections(choices = mapOf(menu to 0))), mapOf("start" to 5)).walk(WalkKey(0), 200).items
                println("PICKED: " + picked.joinToString { it.key })
            }
        }

        compose.setContent { StoryTheme(ThemeChoice.NOCTURNE) { AppRoot(app) } }
        compose.waitUntil(15_000) { compose.onAllNodesWithText("CG Test", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Timeline")[0].performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Read all").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Read all").onFirst().performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("We arrived", substring = true).fetchSemanticsNodes().isNotEmpty() }
        println("=== BEFORE\n" + compose.onAllNodes(androidx.compose.ui.test.isRoot()).onFirst().printToString(maxDepth = 40).take(3000))
        compose.onAllNodesWithText("Swim").onFirst().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("The water is great.").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Swim").onFirst().assertExists()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("No choices made yet").fetchSemanticsNodes().isEmpty() } // crumb bar updated
        println("=== AFTER\n" + compose.onAllNodes(androidx.compose.ui.test.isRoot()).onFirst().printToString(maxDepth = 40).take(3000))
        Thread.sleep(1500); compose.waitForIdle()
        val view = compose.activity.window.decorView
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        File(System.getProperty("user.dir"), "build/screens").apply { mkdirs() }.let { d ->
            File(d, "9-pictures.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
