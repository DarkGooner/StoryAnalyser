package com.storyanalyser.data

import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.core.io.DirectoryFileSystem
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.data.scan.GameScanner
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.data.scan.IrStore
import com.storyanalyser.domain.TimelineKind
import com.storyanalyser.parser.api.ParserRegistry
import com.storyanalyser.parser.renpy.RenPyParser
import com.storyanalyser.parser.rpgmaker.RpgMakerParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Dev-only: GAME_DIR=/path ./gradlew :data:testDebugUnitTest --tests '*RealGameDump*' */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RealGameDump {
    @Test
    fun dump(): Unit = runBlocking {
        val dirPath = System.getenv("GAME_DIR")
        assumeTrue(dirPath != null)
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = StoryDatabase.create(ctx, name = null)
        val root = kotlin.io.path.createTempDirectory("dump").toFile()
        val ir = IrStore(File(root, "ir"))
        val scanner = GameScanner(db, ParserRegistry(listOf(RenPyParser(), RpgMakerParser())), ir, File(root, "tmp")) { src -> DirectoryFileSystem(File(src.uri)) }
        val repo = GameRepository(db, ir)
        val out = scanner.scan(GameSource(dirPath!!, "path", "Real")) {}
        val game = db.scanDao().game(out.gameId)!!
        val sb = StringBuilder()
        sb.appendLine("status=${game.scanStatus} lines=${game.lineCount} protagonist=${game.protagonistKey} patch=${game.patchFlags} on=${game.patchOn} conds=${game.patchConditions}")
        val chars = repo.characters(game.id).first()
        sb.appendLine("== characters (${chars.size})")
        chars.sortedByDescending { it.lineCount }.forEach { sb.appendLine("${it.charKey}\t${it.name}\t${it.lineCount}\tavatar=${it.avatarAsset}\tprofile=${it.profile?.take(90)?.replace('\n', ' ')}") }
        sb.appendLine("== relationships")
        db.scanDao().relationshipsOf(game.id).forEach { sb.appendLine("${it.fromKey} -> ${it.toKey} : ${it.label} (${it.confidence}) | ${it.evidence}") }
        val ifs = db.scanDao().timelineChunk(game.id, 0, listOf(TimelineKind.IF.ordinal), 100000)
        val patch = game.patch()
        val byPatch = ifs.filter { patch.eval(it.text) != null }
        val auto = ifs.filter { it.attrs?.startsWith("auto=") == true && it !in byPatch }
        val story = ifs.filter { it !in byPatch && it !in auto }
        sb.appendLine("== ifs total=${ifs.size} patch=${byPatch.size} plumbing=${auto.size} story=${story.size}")
        sb.appendLine("-- plumbing samples: " + auto.groupingBy { it.text }.eachCount().entries.sortedByDescending { it.value }.take(15).joinToString(" | ") { "${it.key} x${it.value}" })
        sb.appendLine("-- story samples: " + story.groupingBy { it.text }.eachCount().entries.sortedByDescending { it.value }.take(15).joinToString(" | ") { "${it.key} x${it.value}" })
        sb.appendLine("== reader head (play-through)")
        val walk = PlaythroughWalker(db.storyDao(), game.id, PlayOptions(patch = patch), emptyMap()).walk(WalkKey(0), 140)
        walk.items.forEach { sb.appendLine(when (it) { is PlayItem.Picture -> "PICTURE " + it.asset; is PlayItem.Line -> "LINE " + it.e.speakerKey + ": " + it.e.text.take(60); is PlayItem.Narration -> "NARR " + it.e.text.take(60); else -> it.javaClass.simpleName + " " + it.key }) }
        val vis = db.scanDao().timelineChunk(game.id, 0, listOf(TimelineKind.SCENE.ordinal, TimelineKind.SHOW.ordinal), 200000)
        val cg = vis.filter { it.attrs?.startsWith("img=") == true && it.attrs?.contains(";sprite") != true }
        val sprites = vis.filter { it.attrs?.contains(";sprite") == true }
        val unresolved = vis.filter { it.attrs?.startsWith("img=") != true }
        sb.appendLine("== PICTURES scene/show=${vis.size} cg=${cg.size} sprites=${sprites.size} unresolved=${unresolved.size} variants=${ifs.count { it.attrs?.contains("variants") == true }}")
        sb.appendLine("-- unresolved: " + unresolved.groupingBy { it.text }.eachCount().entries.sortedByDescending { it.value }.take(40).joinToString(" | ") { "${it.key} x${it.value}" })
        val vids = cg.filter { com.storyanalyser.data.CgResolver.VIDEO.containsMatchIn(it.attrs!!.substringAfter("img=").substringBefore(';')) }
        sb.appendLine("-- videos ${vids.size}: " + vids.distinctBy { it.text }.take(8).joinToString(" | ") { it.text + " -> " + it.attrs })
        run {
            val media = db.storyDao().findAssets(game.id, "%", 1_000_000).map { it.logicalPath }
                .filter { com.storyanalyser.data.CgResolver.MEDIA.containsMatchIn(it) && !Regex("""(?i)(^|/)(gui|ui|fonts?|icons?|system)/""").containsMatchIn(it) }
            val used = HashSet<String>()
            vis.forEach { r -> r.attrs?.split(';')?.forEach { a -> if (a.startsWith("img=") || a.startsWith("poster=")) used += a.substringAfter("=") else if (a.startsWith("more=")) used += a.substringAfter("=").split("|") } }
            vis.mapNotNull { r -> r.attrs?.substringAfter(";anim=", "")?.substringBefore(';')?.toIntOrNull() }.toSet().forEach { used += repo.animationFrames(game.id, it) }
            val faces = db.storyDao().labelAttrsRaw(androidx.sqlite.db.SimpleSQLiteQuery("SELECT label, attrs, seq FROM timeline WHERE game_id=? AND attrs LIKE '%;face=%'", arrayOf<Any>(game.id)))
            faces.forEach { used += it.attrs!!.substringAfter(";face=") }
            sb.appendLine("-- lines with portraits: ${faces.size}")
            sb.appendLine("-- animations: " + vis.count { it.attrs?.contains(";anim=") == true } + " rows")
            db.storyDao().timelineRaw(androidx.sqlite.db.SimpleSQLiteQuery("SELECT * FROM timeline WHERE game_id=? AND attrs LIKE '%variants%'", arrayOf<Any>(game.id))).forEach { r -> Regex("""img=([^;|]+)""").findAll(r.attrs ?: "").forEach { used += it.groupValues[1] } }
            val unused = media.filter { it !in used }
            sb.appendLine("== MEDIA total=${media.size} shown=${media.count { it in used }} unused=${unused.size}")
            sb.appendLine("-- unused by folder: " + unused.groupingBy { it.substringBeforeLast('/') }.eachCount().entries.sortedByDescending { it.value }.take(25).joinToString(" | ") { "${it.key} x${it.value}" })
            sb.appendLine("-- unused sample: " + unused.shuffled(java.util.Random(1)).take(40).joinToString(" | "))
        }
        sb.appendLine("-- sample cg: " + cg.take(8).joinToString(" | ") { it.text + " -> " + it.attrs })
        val all = db.scanDao().timelineChunk(game.id, 0, TimelineKind.entries.map { it.ordinal }, 2_000_000)
        val sec = all.firstOrNull { it.kind == TimelineKind.SECTION.ordinal }?.seq
        val reachSay = all.count { it.kind == TimelineKind.SAY.ordinal && (sec == null || it.seq < sec) }
        val totalSay = all.count { it.kind == TimelineKind.SAY.ordinal }
        sb.appendLine("== SCREENMENUS ${all.count { it.kind == TimelineKind.MENU.ordinal && it.text == "Choose where to go" }} menus=${all.count { it.kind == TimelineKind.MENU.ordinal }} reachableSay=$reachSay/$totalSay")
        sb.appendLine("-- screen menu options: " + all.filter { it.kind == TimelineKind.OPTION.ordinal }.groupBy { it.text }.keys.take(40).joinToString(" | "))
        val contents = repo.contents(game.id)
        sb.appendLine("== CONTENTS groups=${contents.groups.size} events=${contents.events.size} avgLines=${if (contents.events.isEmpty()) 0 else contents.events.sumOf { it.lines } / contents.events.size} maxLines=${contents.events.maxOfOrNull { it.lines }} withPic=${contents.events.count { it.picture != null }}")
        contents.groups.take(25).forEach { g -> sb.appendLine("-- ${g.title} (${g.events.size} events, ${g.lines} lines${if (g.reached) "" else ", not reached"}): " + g.events.take(6).joinToString(" | ") { "${it.title} [${it.lines}, ${it.seq}..${it.end}${if (it.speakers.isNotEmpty()) ", " + it.speakers.take(3).joinToString("/") else ""}]" }) }
        contents.events.firstOrNull { it.lines > 20 }?.let { ev ->
            val b = EventBounds(ev.seq, ev.end, contents.nestedIn(ev))
            val w = PlaythroughWalker(db.storyDao(), game.id, PlayOptions(mode = BranchMode.ALL_BRANCHES, patch = patch), emptyMap(), bounds = b).walk(WalkKey(ev.seq), 60)
            sb.appendLine("== EVENT ${ev.title} items=${w.items.size} next=${w.next}")
            w.items.take(30).forEach { sb.appendLine("  " + when (it) { is PlayItem.Line -> "LINE " + it.e.speakerKey + ": " + it.e.text.take(50); is PlayItem.EventLink -> "LINK " + it.event.title; else -> it.javaClass.simpleName }) }
        }
        sb.appendLine("== timeline head")
        db.scanDao().timelineChunk(game.id, 0, TimelineKind.entries.map { it.ordinal }, 80).forEach {
            sb.appendLine("${it.seq}\t${TimelineKind.entries[it.kind]}\t${"  ".repeat(it.depth)}${it.speakerKey ?: ""}: ${it.text.take(100)}")
        }
        File(System.getenv("DUMP_OUT") ?: "/tmp/dump.txt").writeText(sb.toString())
        db.close(); root.deleteRecursively()
    }
}
