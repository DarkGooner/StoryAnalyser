package com.storyanalyser.data.ai

import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.core.io.DirectoryFileSystem
import com.storyanalyser.data.GameRepository
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.data.scan.GameScanner
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.data.scan.IrStore
import com.storyanalyser.parser.api.ParserRegistry
import com.storyanalyser.parser.renpy.RenPyParser
import com.storyanalyser.parser.rpgmaker.RpgMakerParser
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Dev-only, live: the app's prompts against NVIDIA NIM. GAME_DIR=/path NIM_KEY=nvapi-... */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RealGameNim {
    @Test
    fun live(): Unit = runBlocking {
        val dirPath = System.getenv("GAME_DIR"); val key = System.getenv("NIM_KEY")
        assumeTrue(dirPath != null && key != null)
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val root = File(ctx.filesDir, "t").apply { mkdirs() }
        val db = StoryDatabase.create(ctx, name = null)
        val ir = IrStore(File(root, "ir"))
        val scanner = GameScanner(db, ParserRegistry(listOf(RenPyParser(), RpgMakerParser())), ir, File(root, "tmp")) { src -> DirectoryFileSystem(File(src.uri)) }
        val repo = GameRepository(db, ir)
        val out = scanner.scan(GameSource(dirPath!!, "path", "Real")) {}
        val game = db.scanDao().game(out.gameId)!!
        val base = AiEndpoint("n", AiProvider.NVIDIA_NIM, "NIM", AiProvider.NVIDIA_NIM.defaultUrl, key!!)
        val log = StringBuilder()
        fun p(s: String) { println("NIM-LIVE $s"); log.appendLine(s) }

        System.setProperty("story.dumpTreePrompt", "/tmp/tree-prompt-")
        System.getenv("ASK")?.let { question ->
            val sc = StoryContext(repo, db.storyDao())
            val built = sc.build(game, question, emptyList(), 24_000)
            File("/tmp/ask-context.txt").writeText(built.text)
            for (m in listOf("nvidia/nemotron-3.5-lightning-30b-a3b", "nvidia/nemotron-3-ultra-550b-a55b")) {
                val t = System.currentTimeMillis()
                val r = runCatching {
                    AiClient.chat(base.copy(model = m, reasoning = "off"), listOf(ChatMessage("system", sc.systemPrompt(game) + "\n\n# GAME MATERIAL\n" + built.text), ChatMessage("user", question + StoryContext.reminder(built.sources.keys.minOrNull()))), 0.6f).toList()
                }
                val text = r.getOrNull()?.filterIsInstance<AiChunk.Text>()?.joinToString("") { it.text }.orEmpty()
                p("== $m ${(System.currentTimeMillis() - t) / 1000}s ${r.exceptionOrNull()?.message ?: ""}")
                p(text)
                Regex("""\[#(\d+)\]""").findAll(text).map { it.groupValues[1].toLong() }.distinct().forEach { seq -> p("   [#$seq] ${built.lines[seq] ?: "(not in material)"}") }
            }
            File("/tmp/nim-live.txt").writeText(log.toString()); return@runBlocking
        }
        if (System.getenv("TREE_ONLY") != null) {
            for (m in listOf("nvidia/nemotron-3.5-lightning-30b-a3b", "nvidia/nemotron-3-ultra-550b-a55b")) {
                val t = System.currentTimeMillis()
                val r = runCatching { RelationshipSuggester(repo, db.storyDao()).buildTree(game, base.copy(model = m, reasoning = "off"), 24_000) { } }
                p("TREE $m ${(System.currentTimeMillis() - t) / 1000}s ${r.exceptionOrNull()?.message ?: ""} ${r.getOrNull()?.size}: " + r.getOrNull().orEmpty().joinToString("; ") { "${it.fromName} is ${it.toName}'s ${it.label}" })
            }
            File("/tmp/nim-live.txt").writeText(log.toString()); return@runBlocking
        }
        val models = AiClient.chatModels(AiClient.models(base))
        p("chat models: ${models.size}: ${models.joinToString()}")
        AiClient.measure(base, models.take(12)) { m, ms -> p("speed $m = $ms ms") }

        val sc = StoryContext(repo, db.storyDao())
        val evelyn = repo.allCharacters(game.id).first { it.displayName == "Evelyn" }
        val built = sc.build(game, "who is she?", listOf(ContextPin.Character(evelyn.charKey, "Evelyn")), 24_000)
        for ((model, reasoning) in listOf("nvidia/nemotron-3.5-lightning-30b-a3b" to "off", "nvidia/nemotron-3-ultra-550b-a55b" to "auto", "mistralai/mistral-large-4-1t-a52b" to "auto")) {
            val ep = base.copy(model = model, reasoning = reasoning)
            val t = System.currentTimeMillis()
            val retries = ArrayList<String>()
            val chunks = runCatching {
                AiClient.chat(ep, listOf(ChatMessage("system", sc.systemPrompt(game) + "\n\n# GAME MATERIAL\n" + built.text), ChatMessage("user", "who is she?" + StoryContext.reminder(built.sources.keys.minOrNull()))), 0.6f, onRetry = { retries += it }).toList()
            }
            val text = chunks.getOrNull()?.filterIsInstance<AiChunk.Text>()?.joinToString("") { it.text }
            val cites = Regex("""\d+""").findAll(Regex("""\[\s*#[^\]]*\]""").findAll(text.orEmpty()).joinToString { it.value }).map { it.value.toLong() }.toList()
            p("== $model ($reasoning) ${System.currentTimeMillis() - t} ms retries=$retries error=${chunks.exceptionOrNull()?.message}")
            p("cites ${cites.size}, valid ${cites.count { it in built.sources }}")
            p(text.orEmpty().take(700))
        }
        val tree = RelationshipSuggester(repo, db.storyDao()).buildTree(game, base.copy(model = "nvidia/nemotron-3-ultra-550b-a55b", reasoning = "off"), 24_000) { p("tree: $it") }
        p("TREE ${tree.size}: " + tree.take(25).joinToString("; ") { "${it.fromName} is ${it.label} of ${it.toName}" })
        File("/tmp/nim-live.txt").writeText(log.toString())
    }
}
