package com.storyanalyser.data

import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.core.io.DirectoryFileSystem
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.data.scan.GameScanner
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.data.scan.IrStore
import com.storyanalyser.domain.Lewd
import com.storyanalyser.domain.TimelineKind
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

/** Dev-only: GAME_DIR=/path ADULT_OUT=/tmp/x.txt — lists the sex scenes found, for checking by hand. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RealGameAdult {
    @Test
    fun dump(): Unit = runBlocking {
        val dirPath = System.getenv("GAME_DIR")
        assumeTrue(dirPath != null)
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = StoryDatabase.create(ctx, name = null)
        val root = kotlin.io.path.createTempDirectory("adult").toFile()
        val ir = IrStore(File(root, "ir"))
        val scanner = GameScanner(db, ParserRegistry(listOf(RenPyParser(), RpgMakerParser())), ir, File(root, "tmp")) { src -> DirectoryFileSystem(File(src.uri)) }
        val t0 = System.currentTimeMillis()
        val out = scanner.scan(GameSource(dirPath!!, "path", "Real")) {}
        File("/tmp/steps.txt").writeText("total ${System.currentTimeMillis() - t0} ms\n" + scanner.stepTimes.joinToString("\n") { "${it.first}: ${it.second} ms" })
        val gid = out.gameId
        val names = db.scanDao().speakerCounts(gid).associate { it.charKey to it.name }
        val scenes = ir.readAdultScenes(gid)
        val sb = StringBuilder()
        sb.appendLine("scenes=${scenes.size} certain=${scenes.count { it.certain }} lines=${scenes.sumOf { it.lines }}")
        val byCat = scenes.flatMap { it.categories }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
        sb.appendLine("categories: " + byCat.joinToString { "${it.key}=${it.value}" })
        val kinds = listOf(TimelineKind.SAY.ordinal, TimelineKind.NARRATION.ordinal)
        for ((i, s) in scenes.withIndex()) {
            val rows = db.scanDao().timelineChunk(gid, s.start, kinds, 3000).takeWhile { it.seq <= s.end }
            sb.appendLine("#$i ${s.start}-${s.end} lines=${s.lines} ${if (s.certain) "CERTAIN" else "likely"} score=${s.score} signals=${s.signals} label=${rows.firstOrNull()?.label}")
            sb.appendLine("   cats=${s.categories} people=${s.people.map { names[it] ?: it }}")
            rows.take(2).forEach { sb.appendLine("   > ${it.speakerKey?.let { k -> names[k] ?: k } ?: "-"}: ${it.text.take(110)}") }
            rows.filter { Lewd.lineWeight(it.text) >= 1.5f }.take(3).forEach { sb.appendLine("   * ${it.speakerKey?.let { k -> names[k] ?: k } ?: "-"}: ${it.text.take(110)}") }
            rows.takeLast(1).forEach { sb.appendLine("   < ${it.speakerKey?.let { k -> names[k] ?: k } ?: "-"}: ${it.text.take(110)}") }
        }
        // the game's own scene gallery as ground truth: is each replayed scene found?
        run {
            val refs = HashSet<String>()
            db.scanDao().fingerprints(gid).forEach { f -> runCatching { ir.read(f.irFile) }.getOrNull()?.replayRefs?.let(refs::addAll) }
            val labelRows = ArrayList<com.storyanalyser.data.db.TimelineEntity>()
            var f0 = 0L
            while (true) { val c = db.scanDao().timelineChunk(gid, f0, listOf(TimelineKind.LABEL.ordinal), 5000); if (c.isEmpty()) break; labelRows += c; f0 = c.last().seq + 1 }
            val starts = labelRows.filter { (it.label ?: it.text) in refs }.distinctBy { it.label ?: it.text }
            val found = starts.filter { l -> scenes.any { s -> s.start <= l.seq + 400 && s.end >= l.seq } }
            sb.appendLine("== replay gallery: ${starts.size} scenes, found ${found.size}")
            (starts - found.toSet()).forEach { sb.appendLine("   missed replay ${it.seq} ${it.label ?: it.text}") }
        }
        // explicit lines that are in no scene: what the finder missed
        val all = ArrayList<com.storyanalyser.data.db.TimelineEntity>()
        var from = 0L
        while (true) { val c = db.scanDao().timelineChunk(gid, from, kinds, 5000); if (c.isEmpty()) break; all += c; from = c.last().seq + 1 }
        val explicitOut = all.filter { Lewd.lineWeight(it.text) >= 1.5f && scenes.none { s -> it.seq in s.start..s.end } }
        val explicitIn = all.count { Lewd.lineWeight(it.text) >= 1.5f } - explicitOut.size
        sb.appendLine("== explicit lines total=${explicitIn + explicitOut.size} inScenes=$explicitIn outside=${explicitOut.size}")
        explicitOut.shuffled(java.util.Random(3)).take(40).forEach { sb.appendLine("   ${it.seq} [${it.label}] ${it.text.take(120)}") }
        System.getenv("DEBUG_SEQS")?.split(',')?.mapNotNull { it.trim().toLongOrNull() }?.forEach { q ->
            sb.appendLine("== around $q")
            val vk = listOf(TimelineKind.SAY, TimelineKind.NARRATION, TimelineKind.SCENE, TimelineKind.SHOW, TimelineKind.LABEL, TimelineKind.MENU).map { it.ordinal }
            db.scanDao().timelineChunk(gid, q - 60, vk, 60).forEach { r ->
                val k = TimelineKind.entries[r.kind]
                val w = if (k == TimelineKind.SAY || k == TimelineKind.NARRATION) Lewd.lineWeight(r.text) else Lewd.nameWeight(r.attrs?.substringAfter("img=")?.substringBefore(';') ?: r.text)
                sb.appendLine("   ${r.seq} $k w=${"%.1f".format(w)} ${r.text.take(90)} ${r.attrs?.take(60) ?: ""}")
            }
        }
        File(System.getenv("ADULT_OUT") ?: "/tmp/adult.txt").writeText(sb.toString())
    }
}
