package com.storyanalyser.data.reading

import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.core.io.DirectoryFileSystem
import com.storyanalyser.data.GameRepository
import com.storyanalyser.data.ai.AiConfig
import com.storyanalyser.data.ai.AiEndpoint
import com.storyanalyser.data.ai.AiProvider
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.data.scan.GameScanner
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.data.scan.IrStore
import com.storyanalyser.parser.api.ParserRegistry
import com.storyanalyser.parser.book.BookParser
import com.storyanalyser.parser.renpy.RenPyParser
import com.storyanalyser.parser.rpgmaker.RpgMakerParser
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Dev-only, live: reads a real story with the free models.
 * GAME_DIR=... OR_KEY=... NIM_KEY=... READ_OUT=/tmp/x.json (kept between runs) [READ_MODELS="OPENROUTER a/b"] [DRY=1]
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RealStoryRead {
    @Test
    fun live(): Unit = runBlocking {
        val dirPath = System.getenv("GAME_DIR"); val out = System.getenv("READ_OUT")
        assumeTrue(dirPath != null && out != null)
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val root = File(ctx.filesDir, "t").apply { mkdirs() }
        val db = StoryDatabase.create(ctx, name = null)
        val ir = IrStore(File(root, "ir"))
        val scanner = GameScanner(db, ParserRegistry(listOf(RenPyParser(), RpgMakerParser(), BookParser({ true }, null))), ir, File(root, "tmp")) { src -> DirectoryFileSystem(File(src.uri)) }
        val log = File("$out.log")
        fun p(s: String) { println("READ $s"); log.appendText("${java.time.LocalTime.now().withNano(0)} $s\n") }
        val id = scanner.scan(GameSource(dirPath!!, "path", System.getenv("STORY") ?: "Story")) {}.gameId
        val eps = listOfNotNull(
            System.getenv("FP_KEY")?.let { AiEndpoint("f", AiProvider.FREEPI, "FP", AiProvider.FREEPI.defaultUrl, it) },
            System.getenv("OR_KEY")?.let { AiEndpoint("o", AiProvider.OPENROUTER, "OR", AiProvider.OPENROUTER.defaultUrl, it) },
            System.getenv("NIM_KEY")?.let { AiEndpoint("n", AiProvider.NVIDIA_NIM, "NIM", AiProvider.NVIDIA_NIM.defaultUrl, it) },
        )
        val pool = ModelPool.of(AiConfig(true, eps), System.getenv("READ_MODELS").orEmpty())
        val reader = StoryReader(db, ir, pool, oneByOne = System.getenv("ONE_BY_ONE") != null)
        scanner.blanks(id).forEach { p("BLANK ${it.name} | ${it.question} | ${it.default} | ${it.options} | ${it.uses} | ${it.sample}") }
        // SET="Harriet|Half-sister|Emma|family": a relationship set before reading
        System.getenv("SET")?.split('|')?.let { (a, l, b, k) ->
            val c = db.scanDao().charactersOf(id).associate { it.displayName to it.charKey }
            GameRepository(db, ir).saveRelationship(com.storyanalyser.data.db.RelationshipEntity(0, id, c.getValue(a), c.getValue(b), l, k, isAuto = false, evidence = StorySetup.MARK))
        }
        val (cast, list) = reader.cast(id)
        val lines = reader.transcript(id, cast)
        val parts = reader.split(lines)
        p("cast ${cast.names.size}, lines ${lines.size}, chars ${lines.sumOf { it.text.length + 1 }}, parts ${parts.size}: ${parts.map { r -> r.sumOf { lines[it].text.length + 1 } }}")
        File("$out.txt").writeText(list + "\n\n" + lines.joinToString("\n") { it.text })
        if (System.getenv("DRY") != null) return@runBlocking
        if (System.getenv("ADULT") != null) {
            var last = ""
            File(out!!).takeIf { it.exists() }?.let { ir.writeAdultNotes(id, it.readText()) }
            System.getenv("NOTES")?.let { ir.writeStoryNotes(id, File(it).readText()) }
            p("quick look: ${ir.readAdultScenes(id).size} scenes; minors by words ${scanner.minors(id)}")
            val r = runCatching { AdultReader(db, ir, pool).run(id, scanner.minors(id), { if (it != last) { last = it; p(it) } }) { n -> File(out).writeText(n.toJson()) } }
            r.exceptionOrNull()?.let { p("STOPPED: ${it.message} ${it.stackTrace.take(3)}") }
            val n = AdultNotes.fromJson(ir.readAdultNotes(id))!!
            val at = lines.withIndex().associate { it.value.seq to it.index }
            File("$out.report.txt").writeText("stage ${n.stage} ${n.elapsedMs / 1000}s parts ${n.parts.map { it.status + " " + it.model }.groupingBy { it }.eachCount()} found ${n.found.count { !it.quick }}+${n.found.count { it.quick }} listed ${n.scenes.size} (by quick look only ${n.scenes.count { s -> n.found.any { it.quick && it.start == s.start } }}) left out ${n.leftOut} unjudged ${n.unjudged}\nYOUNG ${n.young.map { cast.name(it.key) + ": " + it.value }}\nAGES ${n.ages.map { cast.name(it.key) + ": " + it.value }.joinToString("\n  ")}\n" +
                n.scenes.joinToString("\n") { s -> "${s.start}-${s.end} (${s.lines}) ${if (s.certain) "" else "[implied] "}${s.title} | ${s.people.map(cast::name)} | ${s.categories} | ${s.what}" } + "\n")
            return@runBlocking
        }
        File(out!!).takeIf { it.exists() }?.let { ir.writeStoryNotes(id, it.readText()) }
        var last = ""
        val r = runCatching { reader.run(id, { if (it != last) { last = it; p(it) } }) { n -> File(out).writeText(n.toJson()) } }
        r.exceptionOrNull()?.let { p("STOPPED: ${it.message}") }
        val n = StoryNotes.fromJson(ir.readStoryNotes(id)) ?: return@runBlocking
        val sb = StringBuilder("stage ${n.stage}, ${n.elapsedMs / 1000}s, unread ${n.unread.map { it.index + 1 to it.error }}\n\n${n.overview}\n\n")
        n.who.forEach { (k, v) -> sb.append("WHO ${cast.name(k)}: $v\n") }
        n.links.forEach { l -> sb.append("LINK R${l.id} ${ReaderPrompts.link(l, cast)} {${l.checked}} ${l.lines.take(6)} ${l.history}\n") }
        n.dropped.forEach { sb.append("DROPPED $it\n") }
        n.parts.forEach { sb.append("\nPART ${it.index + 1} ${it.title} [${it.model}] ${it.status}\n${it.summary}\n") }
        File("$out.report.txt").writeText(sb.toString())
    }
}
