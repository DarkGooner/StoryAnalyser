package com.storyanalyser.data.ai

import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.data.GameRepository
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.core.io.DirectoryFileSystem
import com.storyanalyser.data.scan.GameScanner
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.data.scan.IrStore
import com.storyanalyser.parser.api.ParserRegistry
import com.storyanalyser.parser.renpy.RenPyParser
import com.storyanalyser.parser.rpgmaker.RpgMakerParser
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Dev-only timing of the AI context for a character: GAME_DIR=/path CHAR_NAME=Evelyn */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RealGameAiContext {
    @Test
    fun timing(): Unit = runBlocking {
        val dirPath = System.getenv("GAME_DIR"); assumeTrue(dirPath != null)
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val root = File(ctx.filesDir, "t").apply { mkdirs() }
        val db = StoryDatabase.create(ctx, name = null)
        val ir = IrStore(File(root, "ir"))
        val scanner = GameScanner(db, ParserRegistry(listOf(RenPyParser(), RpgMakerParser())), ir, File(root, "tmp")) { src -> DirectoryFileSystem(File(src.uri)) }
        val repo = GameRepository(db, ir)
        val out = scanner.scan(GameSource(dirPath!!, "path", "Real")) {}
        val game = db.scanDao().game(out.gameId)!!
        val who = repo.allCharacters(game.id).first { it.displayName == (System.getenv("CHAR_NAME") ?: "Evelyn") }
        val sc = StoryContext(repo, db.storyDao(), trace = { println("CTX-TIMING $it") })
        val t0 = System.currentTimeMillis()
        val built = sc.build(game, "who is she ?", listOf(ContextPin.Character(who.charKey, who.displayName)), 24_000)
        println("CTX-TIMING total ${System.currentTimeMillis() - t0} ms, ${built.text.length} chars, ${built.sources.size} sources")
        val t1 = System.currentTimeMillis()
        val b2 = sc.build(game, "What happened between Evelyn and Marshall at the party in the office?", emptyList(), 24_000)
        println("CTX-TIMING second total ${System.currentTimeMillis() - t1} ms, ${b2.text.length} chars, ${b2.sources.size} sources")
        File(System.getenv("DUMP_OUT") ?: "/tmp/ctx.txt").writeText(built.text + "\n\n=====\n\n" + b2.text)
    }
}
