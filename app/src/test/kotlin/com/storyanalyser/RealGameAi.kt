package com.storyanalyser

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.data.ai.AiConfig
import com.storyanalyser.data.ai.AiEndpoint
import com.storyanalyser.data.ai.AiProvider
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

/** Dev-only: settings, AI chat and relationship suggestions against a mock LM Studio. GAME_DIR=/path */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h880dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RealGameAi {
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
    fun ai() {
        val dirPath = System.getenv("GAME_DIR")
        assumeTrue(dirPath != null)
        var prompts = 0
        val server = MockAiServer(listOf("qwen3-8b-instruct", "gemma-3-12b")) { body ->
            prompts++
            val o = org.json.JSONObject(body)
            val msgs = o.getJSONArray("messages")
            val system = msgs.getJSONObject(0).getString("content")
            if (prompts == 1) Thread.sleep(4000) // a slow local model: the question must stay on screen meanwhile
            if (system.contains("extract character relationships")) {
                val user = msgs.getJSONObject(1).getString("content")
                val cast = user.substringAfter("CAST (exact names to use):\n").substringBefore("\n\n").lines().map { it.removePrefix("- ").substringBefore(":").trim() }.filter { it.isNotEmpty() }
                val pairs = listOf(Triple(1, 0, "friend" to "friend"), Triple(2, 0, "girlfriend" to "romance"), Triple(3, 1, "rival" to "rival"))
                listOf("[" + pairs.filter { it.first < cast.size }.joinToString(",") { (a, b, l) -> """{"from":"${cast[a]}","to":"${cast[b]}","label":"${l.first}","type":"${l.second}","evidence":"They talk about it in the prologue."}""" } + "]")
            } else {
                val tags = Regex("""\[#\d+\]""").findAll(system).map { it.value }.distinct().toList()
                listOf("<think>Look at the material.</think>", "## Summary\n", "The context I got was **${system.length} characters** long ", "with ${tags.size} tagged lines.\n\n",
                    "- First point, from the start ${tags.getOrElse(0) { "" }}${tags.getOrElse(1) { "" }}\n", "- Second point [#${tags.getOrElse(2) { "[#0]" }.filter { it.isDigit() }}, #${tags.getOrElse(3) { "0" }.filter { it.isDigit() }}] and a made-up one [#999999999]")
            }
        }
        val app = ApplicationProvider.getApplicationContext<StoryApp>()
        runBlocking {
            val out = app.scanner.scan(GameSource(dirPath!!, "path", "Real Game")) {}
            app.prefs.setCurrentGame(out.gameId)
        }
        app.prefs.setAi(AiConfig(enabled = false))
        compose.setContent { StoryTheme(ThemeChoice.NOCTURNE) { AppRoot(app) } }
        waitText("Real Game", 15_000)
        compose.onAllNodesWithContentDescription("Open navigation").onFirst().performClick()
        compose.onAllNodesWithText("Settings").onLast().performClick()
        waitText("AI features")
        compose.onAllNodesWithText("AI features").onFirst().performScrollTo().performClick()
        waitText("Add a model connection")
        shot("a1-settings")
        // the sheet can't be driven in Robolectric: save the connection the way the sheet does
        val ep = AiEndpoint("lm", AiProvider.LM_STUDIO, "LM Studio", "http://127.0.0.1:${server.port}", model = "")
        val models = runBlocking { com.storyanalyser.data.ai.AiClient.models(ep) }
        app.prefs.setAi(app.prefs.ai.value.copy(endpoints = listOf(ep.copy(model = models.last())), activeId = "lm"))
        compose.waitForIdle(); Thread.sleep(300)
        shot("a2-settings-connected")
        // the connection editor: full screen, models listed, sorted by measured speed
        compose.onAllNodesWithContentDescription("Edit LM Studio").onFirst().performClick()
        waitText("Load models")
        waitText("chat model")
        compose.onAllNodes(androidx.compose.ui.test.hasScrollToIndexAction()).onLast().performScrollToNode(hasText("Fastest first"))
        compose.onAllNodesWithText("Fastest first").onFirst().performClick()
        waitText("Fastest:", 30_000)
        val sorted = app.prefs.ai.value // not saved yet; the editor holds the speeds
        println("EDITOR-OK")
        runCatching {
            val img = compose.onAllNodes(androidx.compose.ui.test.isDialog()).onFirst().captureToImage().asAndroidBitmap()
            File(File(System.getProperty("user.dir"), "build/screens-real"), "a2b-editor.png").outputStream().use { img.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }.onFailure { println("NO-DIALOG-SHOT $it") }
        compose.onAllNodesWithText("Save").onFirst().performClick()
        compose.waitForIdle()
        check(app.prefs.ai.value.endpoints.first().speeds.size == 2) { "speeds: " + app.prefs.ai.value.endpoints.first().speeds }
        compose.onAllNodesWithContentDescription("Open navigation").onFirst().performClick()
        compose.onAllNodesWithText("Ask AI").onLast().performClick()
        waitText("Suggest relationships for the tree")
        shot("a3-chat-empty")
        compose.onAllNodesWithText("Who are the main characters", substring = true).onFirst().performClick()
        Thread.sleep(2500); compose.waitForIdle()
        shot("a3b-waiting")
        check(compose.onAllNodes(hasText("Who are the main characters", substring = true)).fetchSemanticsNodes().isNotEmpty())
        waitText("First point", 30_000)
        Thread.sleep(500); compose.waitForIdle()
        shot("a4-chat-answer")
        // footnote → the line in the timeline
        compose.onAllNodesWithText("Sources in the timeline").onFirst().assertExists()
        compose.onAllNodesWithContentDescription("Open in timeline").onFirst().performClick()
        try { compose.waitUntil(30_000) { compose.onAllNodesWithContentDescription("Ask AI about this scene").fetchSemanticsNodes().isNotEmpty() } } catch (e: Throwable) { shot("a4b-fail"); throw e }
        Thread.sleep(1200); compose.waitForIdle()
        shot("a4b-source-in-timeline")
        compose.onAllNodesWithContentDescription("Back").onFirst().performClick()
        waitText("Sources in the timeline")
        compose.onAllNodesWithText("Tree suggestions").onFirst().performClick()
        waitText("Add to tree", 30_000)
        Thread.sleep(500); compose.waitForIdle()
        shot("a5-suggestions")
        compose.onAllNodesWithText("Add to tree").onFirst().performClick()
        Thread.sleep(800); compose.waitForIdle()
        val rels = runBlocking { app.repository.allRelationships(app.prefs.currentGame.value!!) }
        println("AI-RELS: " + rels.filter { it.evidence?.startsWith("AI:") == true }.joinToString { "${it.fromKey}>${it.toKey} ${it.label}" })
        check(rels.any { it.evidence?.startsWith("AI:") == true })
        shot("a6-accepted")
        val gid = app.prefs.currentGame.value!!
        // new chat, whole-tree build, and history on disk
        compose.onAllNodesWithContentDescription("New chat").onFirst().performClick()
        waitText("Build the whole tree with AI")
        compose.onAllNodesWithText("Build the whole tree with AI").onFirst().performClick()
        waitText("Apply this tree", 60_000)
        Thread.sleep(500); compose.waitForIdle()
        shot("a7-build")
        compose.onAllNodesWithText("Apply this tree", substring = true).onFirst().performScrollTo().performClick()
        Thread.sleep(1500); compose.waitForIdle()
        val after = runBlocking { app.repository.allRelationships(gid) }
        println("AFTER-BUILD: auto=${after.count { it.isAuto }} ai=${after.count { it.evidence?.startsWith("AI:") == true }} total=${after.size}")
        check(after.none { it.isAuto })
        Thread.sleep(800)
        val saved = runBlocking { app.ai.history(gid) }
        println("HISTORY: " + saved.joinToString { "${it.title} (${it.messages})" })
        check(saved.size == 2)
        runBlocking { app.ai.open(gid, saved.last().id) }
        compose.waitForIdle(); Thread.sleep(500)
        waitText("First point")
        shot("a8-reopened")
        server.close()
    }
}
