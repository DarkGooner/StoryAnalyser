package com.storyanalyser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.Modifier
import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.data.PlayItem
import com.storyanalyser.data.PlayOptions
import com.storyanalyser.data.PlaythroughWalker
import com.storyanalyser.data.WalkKey
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.ui.timeline.StageView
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

/** An RPG Maker screen built from picture slots (body, face) is drawn as one picture. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h880dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StageRenderTest {
    @get:Rule val compose = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun png(f: File, w: Int, h: Int, draw: (Canvas) -> Unit) {
        f.parentFile!!.mkdirs()
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        draw(Canvas(b))
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun bodyAndFaceMakeOneScreen() {
        val app = ApplicationProvider.getApplicationContext<StoryApp>()
        val dir = kotlin.io.path.createTempDirectory("stage").toFile()
        val data = File(dir, "data").apply { mkdirs() }
        File(dir, "js").apply { mkdirs() }.resolve("rmmz_core.js").writeText("//")
        data.resolve("System.json").writeText("""{"gameTitle":"MZ","startMapId":1,"switches":[""],"variables":[""],"advanced":{"screenWidth":1280,"screenHeight":720}}""")
        data.resolve("Actors.json").writeText("""[null,{"id":1,"name":"Daisy","faceName":"","faceIndex":0}]""")
        data.resolve("MapInfos.json").writeText("""[null,{"id":1,"name":"Farm","parentId":0}]""")
        val list = listOf(
            """{"code":231,"indent":0,"parameters":[1,"body",0,0,800,120,100,100,255,0]}""",
            """{"code":231,"indent":0,"parameters":[2,"face",1,0,900,220,100,100,255,0]}""",
            """{"code":101,"indent":0,"parameters":["",0,0,2,"Daisy"]}""", """{"code":401,"indent":0,"parameters":["Hi there."]}""",
            """{"code":0,"indent":0,"parameters":[]}""",
        ).joinToString(",")
        data.resolve("Map001.json").writeText("""{"displayName":"Farm","width":2,"height":2,"data":[],"events":[null,{"id":1,"name":"Daisy","pages":[{"list":[$list]}]}]}""")
        // a body with a blank face, and a face-only picture on a transparent canvas
        png(File(dir, "img/pictures/body.png"), 200, 600) { c ->
            c.drawRect(20f, 160f, 180f, 600f, Paint().apply { color = Color.rgb(60, 90, 160) })
            c.drawCircle(100f, 100f, 80f, Paint().apply { color = Color.rgb(240, 200, 170) })
        }
        png(File(dir, "img/pictures/face.png"), 120, 80) { c ->
            c.drawCircle(30f, 30f, 14f, Paint().apply { color = Color.rgb(200, 20, 20) })
            c.drawCircle(90f, 30f, 14f, Paint().apply { color = Color.rgb(200, 20, 20) })
        }
        val id = runBlocking { app.scanner.scan(GameSource(dir.path, "path", "Daisy")) {}.gameId }
        val stage = runBlocking {
            withContext(Dispatchers.IO) { PlaythroughWalker(app.db.storyDao(), id, PlayOptions(), emptyMap()).walk(WalkKey(0), 100).items }
        }.filterIsInstance<PlayItem.Picture>().single().stage!!
        assertEquals(2, stage.layers.size)

        compose.setContent { StageView(id, stage, Modifier.fillMaxWidth().aspectRatio(16f / 9f)) }
        compose.waitUntil(15_000) {
            compose.waitForIdle()
            val v = compose.activity.window.decorView
            v.width > 0 && shot(v).let { b -> Color.blue(pixel(b, 900f / 1280, 600f / 720)) > 120 }
        }
        val b = shot(compose.activity.window.decorView)
        File(System.getProperty("user.dir"), "build/screens").apply { mkdirs() }.resolve("stage.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // body (blue) at its place, face (red eye) over the head, black elsewhere
        assertTrue(Color.blue(pixel(b, 900f / 1280, 600f / 720)) > 120)
        assertTrue(Color.red(pixel(b, (900f - 30) / 1280, (220f - 10) / 720)) > 150)
        assertEquals(Color.BLACK, pixel(b, 0.1f, 0.5f))
    }

    private fun shot(v: android.view.View): Bitmap {
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b)); return b
    }

    /** Pixel at a fraction of the 16:9 stage drawn at the top of the window. */
    private fun pixel(b: Bitmap, fx: Float, fy: Float): Int {
        val h = b.width * 9f / 16f
        return b.getPixel((fx * b.width).toInt().coerceIn(0, b.width - 1), (fy * h).toInt().coerceIn(0, b.height - 1)) or 0xFF000000.toInt()
    }
}
