package com.storyanalyser

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.ui.Dest
import com.storyanalyser.ui.GameCtx
import com.storyanalyser.ui.LocalSnacks
import com.storyanalyser.ui.Navigator
import com.storyanalyser.ui.Snacks
import com.storyanalyser.ui.story.SetupScreen
import com.storyanalyser.ui.theme.StoryTheme
import com.storyanalyser.ui.theme.ThemeChoice
import kotlinx.coroutines.Dispatchers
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

/** The setup screen: the game's own screen drawn in the app, and words taken from a save. SHOT_DIR=<out> saves pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GameScreenAndSavesTest {
    @get:Rule val compose = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<StoryApp>()

    /** The image loader outlives a test, and would look for pictures in the game of the one before. */
    @OptIn(coil3.annotation.DelicateCoilApi::class)
    @org.junit.Before fun freshImages() { coil3.SingletonImageLoader.setUnsafe((app as coil3.SingletonImageLoader.Factory).newImageLoader(app)) }

    private fun picture(): android.graphics.Bitmap {
        repeat(5) { compose.waitForIdle(); Thread.sleep(250); compose.mainClock.advanceTimeBy(300) }
        val v = compose.activity.window.decorView
        val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { v.draw(android.graphics.Canvas(b)) }
        return b
    }
    private fun shot(name: String) = picture().also { b -> System.getenv("SHOT_DIR")?.let { d -> File(File(d).apply { mkdirs() }, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } } }
    private fun wait(t: String) = compose.waitUntil(20_000) { compose.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun png(f: File, color: Int) { f.parentFile!!.mkdirs(); val b = android.graphics.Bitmap.createBitmap(1280, 720, android.graphics.Bitmap.Config.ARGB_8888); b.eraseColor(color); f.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }

    private fun open(root: File): Long {
        val id = runBlocking { app.scanner.scan(GameSource(root.path, "path", "G" + root.name)) {}.gameId }
        val ctx = runBlocking(Dispatchers.IO) { GameCtx(app.db.scanDao().game(id)!!, app.db.scanDao().charactersOf(id), emptyList()) }
        compose.setContent {
            StoryTheme(ThemeChoice.NOCTURNE) {
                androidx.compose.runtime.CompositionLocalProvider(LocalSnacks provides Snacks(androidx.compose.material3.SnackbarHostState(), androidx.compose.runtime.rememberCoroutineScope())) {
                    androidx.compose.material3.Surface { SetupScreen(app, ctx, Navigator(mutableListOf(Dest.Story, Dest.Setup))) }
                }
            }
        }
        return id
    }

    @Test
    fun theGamesOwnScreenIsDrawnAndUsed() {
        val root = kotlin.io.path.createTempDirectory("own").toFile()
        png(File(root, "game/images/mia_bg.png"), 0xFF204060.toInt()); png(File(root, "game/images/hall.png"), 0xFF604020.toInt())
        File(root, "game/script.rpy").writeText(
            """
            init python:
                gui.init(1280, 720)
            define m = Character("Mia")
            default laura_rel = "tenant"
            default kyle_rel = "roommate"
            default who = "Matt"
            screen setup():
                default page = 1
                add "mia_bg"
                if page == 1:
                    text "Laura is my" size 40 xpos 100 ypos 100
                    input value VariableInputValue("laura_rel") size 40 xpos 400 ypos 100
                    textbutton "Continue" action SetScreenVariable("page", 2) text_size 60 xpos 900 ypos 600
                else:
                    text "Kyle is my" size 40 xpos 100 ypos 100
                    input value VariableInputValue("kyle_rel") size 40 xpos 400 ypos 100
            screen input(prompt):
                vbox:
                    align (0.5, 0.5)
                    text prompt
                    input id "input"
            label start:
                call screen setup
                scene hall
                m "Laura is your [laura_rel], and Kyle is your [kyle_rel]."
                ${'$'} who = renpy.input("Your name?", default="Matt")
                m "Welcome, [who]."
                return
            """.trimIndent(),
        )
        File(root, "game/saves").mkdirs()
        File(root, "game/saves/1-1-LT1.save").outputStream().use { o -> File("../parser/renpy/src/test/resources/saves/1-1-LT1.save").inputStream().use { it.copyTo(o) } }
        val id = open(root)
        wait("1 of 3")
        val stage = compose.onNode(hasContentDescription("The game's screen"))
        val b = shot("g1"); val at = stage.fetchSemanticsNode().boundsInRoot
        assertEquals(0xFF204060.toInt(), b.getPixel(at.center.x.toInt(), at.center.y.toInt())) // the game's picture is behind
        // the save fills both words in
        compose.onNodeWithText("1-1").performClick()
        wait("Filled in 2 words"); shot("g2")
        assertTrue(compose.onAllNodesWithText("daughter").fetchSemanticsNodes().isNotEmpty())
        // the game's button turns the page, a word tapped is changed
        stage.performTouchInput { click(Offset(width * .76f, height * .88f)) }
        wait("2 of 3")
        stage.performTouchInput { click(Offset(width * .34f, height * .17f)) }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and hasText("Söhn")).assertIsFocused()
        compose.onNode(hasSetTextAction() and hasText("Söhn")).performTextReplacement("son")
        // the plain question stands over what was on screen then
        compose.onNode(hasContentDescription("Next page")).performClick(); wait("3 of 3")
        shot("g3").let { assertEquals(0xFF604020.toInt(), it.getPixel(at.left.toInt() + 40, at.center.y.toInt())) }
        compose.onNodeWithText("Only save").performClick()
        compose.waitUntil(10_000) { app.irStore.readSetup(id).words.isNotEmpty() }
        assertEquals(mapOf("laura_rel" to "daughter", "kyle_rel" to "son"), app.irStore.readSetup(id).words)
    }

    @Test
    fun wordsWithEditButtonsOverTheScene() {
        val root = kotlin.io.path.createTempDirectory("edit").toFile(); png(File(root, "game/images/door.png"), 0xFF804020.toInt())
        File(root, "game/script.rpy").writeText(
            """
            init python:
                gui.init(1280, 720)
            define gui.text_outlines = [(5, "#000", 0, 0)]
            define m = Character("[emma]")
            label start:
                scene door
                show screen overview
                pause
                m "I'm [emma], your [emma_rel]."
                return
            default emma = "Emma"
            default emma_rel = "Landlady"
            screen overview:
                text "She is my {color=f257f7}[emma_rel]{/color}" size 60 xpos 200 ypos 200
                textbutton "Edit" action Hide("overview"), Show("typing") text_size 60 xpos 900 ypos 200
            screen typing:
                text "She is my"
                input value VariableInputValue("emma_rel") xpos 300
            """.trimIndent(),
        )
        open(root); wait("As in the game")
        val stage = compose.onNode(hasContentDescription("The game's screen")); val at = stage.fetchSemanticsNode().boundsInRoot
        val b = shot("e1")
        assertEquals(0xFF804020.toInt(), b.getPixel(at.center.x.toInt(), at.bottom.toInt() - 20)) // the scene it opens over
        val line = (at.top.toInt() + 110..at.top.toInt() + 175).flatMap { y -> (at.left.toInt() + 110..at.left.toInt() + 480).map { b.getPixel(it, y) } }
        assertTrue(line.any { it == 0xFF000000.toInt() }) // black around white and coloured letters
        assertTrue(line.any { it == 0xFFFFFFFF.toInt() }); assertTrue(line.any { it == 0xFFF257F7.toInt() })
        stage.performTouchInput { click(Offset(width * .74f, height * .33f)) }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and hasText("Landlady")).assertIsFocused()
    }

    @Test
    fun rpgMakerSavesNamePeopleAndTexts() {
        val root = kotlin.io.path.createTempDirectory("rpgm").toFile(); val d = File(root, "www/data").apply { mkdirs() }
        File(d, "Actors.json").writeText("""[null,{"id":1,"name":"Harold","faceName":"","faceIndex":0},{"id":2,"name":"Mia","faceName":"","faceIndex":0},{"id":3,"name":"landlady","faceName":"","faceIndex":0}]""")
        File(d, "System.json").writeText("""{"gameTitle":"T","startMapId":1,"switches":["","a"],"variables":["","gold","Tess rel","n"]}""")
        File(d, "MapInfos.json").writeText("""[null,{"id":1,"name":"Home"}]""")
        fun say(vararg l: String) = """{"code":101,"indent":0,"parameters":["",0,0,2]},""" + l.joinToString("") { """{"code":401,"indent":0,"parameters":["${it.replace("\\", "\\\\")}"]},""" }
        File(d, "Map001.json").writeText("""{"displayName":"","events":[null,{"id":1,"name":"e","pages":[{"list":[${say("\\N[2]:", "Hi \\N[1], I am your \\N[3].")}${say("\\N[1]:", "And Tess is my \\V[2]. A landlady's life!")}{"code":0,"indent":0,"parameters":[]}]}]}]}""")
        File(root, "www/save").mkdirs()
        File(root, "www/save/file1.rpgsave").outputStream().use { o -> File("../parser/rpgmaker/src/test/resources/rpgmaker/saves/file1.rpgsave").inputStream().use { it.copyTo(o) } }
        val id = open(root)
        wait("“Harold” is called"); shot("r1")
        compose.onNodeWithText("file1").performClick()
        wait("Filled in 3 words"); shot("r2")
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("stepmother"))
        compose.onNodeWithText("Only save").performClick()
        compose.waitUntil(10_000) { app.irStore.readSetup(id).words.isNotEmpty() }
        assertEquals(mapOf("actor:1" to "Raj", "actor:3" to "aunt", "Tess rel" to "stepmother"), app.irStore.readSetup(id).words)
        compose.waitUntil(10_000) { runBlocking(Dispatchers.IO) { app.db.scanDao().charactersOf(id).any { it.charKey == "actor:1" && it.displayName == "Raj" } } }
        val f = com.storyanalyser.data.reading.WordFiller(app.irStore.readVars(id))
        assertEquals("Hi Raj, I am your aunt.", f.fill("Hi Harold, I am your landlady."))
        assertEquals("And Tess is my stepmother.", f.fill("And Tess is my [Tess rel]."))
        // scanned again, the names stay
        runBlocking { app.scanner.scan(GameSource(root.path, "path", "G" + root.name)) {} }
        assertTrue(runBlocking(Dispatchers.IO) { app.db.scanDao().charactersOf(id).any { it.charKey == "actor:1" && it.displayName == "Raj" } })
    }
}
