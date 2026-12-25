package com.storyanalyser.data

import androidx.paging.PagingSource
import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.core.io.DirectoryFileSystem
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.data.scan.GameScanner
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.data.scan.IrStore
import com.storyanalyser.data.scan.ScanPhase
import com.storyanalyser.domain.TimelineKind
import com.storyanalyser.parser.api.ParserRegistry
import com.storyanalyser.parser.renpy.RenPyParser
import com.storyanalyser.parser.rpgmaker.RpgMakerParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GameScannerTest {
    private lateinit var db: StoryDatabase
    private lateinit var scanner: GameScanner
    private lateinit var repo: GameRepository
    private lateinit var root: File

    private fun fixture(name: String): ByteArray = javaClass.getResourceAsStream("/renpy/$name")!!.use { it.readBytes() }

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = StoryDatabase.create(ctx, name = null)
        root = kotlin.io.path.createTempDirectory("scan").toFile()
        val ir = IrStore(File(root, "ir"))
        scanner = GameScanner(db, ParserRegistry(listOf(RenPyParser(), RpgMakerParser())), ir, File(root, "tmp")) { src ->
            DirectoryFileSystem(File(src.uri))
        }
        repo = GameRepository(db, ir)
    }

    @After
    fun tearDown() { db.close(); root.deleteRecursively() }

    private fun renpyGame(): File {
        val dir = File(root, "game1")
        File(dir, "game").mkdirs()
        File(dir, "game/script.rpy").writeBytes(fixture("sample.rpy"))
        File(dir, "game/archive.rpa").writeBytes(fixture("archive.rpa"))
        File(dir, "game/images/side eileen happy.png").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(8)) }
        return dir
    }

    private suspend fun <T : Any> PagingSource<Long, T>.all(): List<T> {
        val out = ArrayList<T>()
        var key: Long? = null
        while (true) {
            val r = load(PagingSource.LoadParams.Refresh(key, 50, false)) as PagingSource.LoadResult.Page
            out += r.data
            key = r.nextKey ?: break
        }
        return out
    }

    @Test
    fun scansStoresAndRescansIncrementally() = runBlocking {
        val dir = renpyGame()
        val phases = ArrayList<ScanPhase>()
        val src = GameSource(dir.path, "path", "Sample")
        val out = scanner.scan(src) { phases += it.phase }
        assertTrue(out.parsed >= 2)
        assertTrue(phases.containsAll(listOf(ScanPhase.PARSING, ScanPhase.TIMELINE, ScanPhase.SEARCH_INDEX, ScanPhase.DONE)))

        val game = repo.games().first().single()
        assertEquals("OK", game.scanStatus)
        assertEquals("RENPY", game.engine)
        assertFalse(game.derivedDirty)
        assertTrue(game.lineCount > 10)
        assertTrue(game.ftsMode == "fts5" || game.ftsMode == "fts4")

        val chars = repo.characters(game.id).first().associateBy { it.charKey }
        assertEquals("Eileen", chars["e"]!!.name)
        assertTrue(chars["e"]!!.lineCount >= 4)
        assertEquals("Stranger", chars["name:Stranger"]!!.name) // literal speaker became a character
        assertEquals("game/images/side eileen happy.png", chars["e"]!!.avatarAsset)

        // Timeline: starts at label start, follows the menu into the archived chapter (label park).
        val tl = db.scanDao().timelineChunk(game.id, 0, TimelineKind.entries.map { it.ordinal }, 10_000)
        assertEquals(TimelineKind.LABEL.ordinal, tl.first().kind)
        assertEquals("start", tl.first().text)
        val says = tl.filter { it.kind == TimelineKind.SAY.ordinal || it.kind == TimelineKind.NARRATION.ordinal }
        assertEquals("Hello, world!", says.first().text)
        assertTrue(tl.any { it.kind == TimelineKind.MENU.ordinal && it.endSeq != null })

        // Line ↔ timeline link.
        val lines = db.readDao().linesAfter(game.id, "e", 0, 1000)
        val seq = repo.timelineSeqOf(lines.first())!!
        assertEquals(lines.first().text, tl.single { it.seq == seq }.text)

        // FTS search, with and without speaker filter.
        val hits = db.readDao().search(androidx.sqlite.db.SimpleSQLiteQuery(
            "SELECT d.* FROM dialogue_fts f JOIN dialogue_lines d ON d.id = f.rowid WHERE dialogue_fts MATCH ? AND d.game_id = ?",
            arrayOf("\"park\"*", game.id),
        ))
        assertTrue(hits.any { it.text == "The park it is!" })

        // Relationships were guessed for the game (protagonist chosen).
        assertTrue(db.scanDao().game(game.id)!!.protagonistKey != null)

        // Re-scan without changes: nothing re-parsed, derived data untouched.
        val again = scanner.scan(src) {}
        assertEquals(0, again.parsed)
        assertFalse(again.rebuilt)

        // Change one file: only it is parsed again and the timeline is rebuilt.
        File(dir, "game/script.rpy").appendText("\nlabel extra:\n    e \"Brand new line\"\n")
        File(dir, "game/script.rpy").setLastModified(System.currentTimeMillis() + 5000)
        val third = scanner.scan(src) {}
        assertEquals(1, third.parsed)
        assertTrue(third.rebuilt)
        val tl2 = db.scanDao().timelineChunk(game.id, 0, listOf(TimelineKind.SAY.ordinal), 10_000)
        assertTrue(tl2.any { it.text == "Brand new line" })
        assertEquals(1, repo.games().first().size)
    }

    @Test
    fun rpgMakerGameAndDeletion() = runBlocking {
        val dir = File(root, "ace").apply { mkdirs() }
        File(dir, "Game.rgss3a").writeBytes(fixture("Game.rgss3a"))
        val out = scanner.scan(GameSource(dir.path, "path", "Ace")) {}
        val game = db.scanDao().game(out.gameId)!!
        assertEquals("RPGMAKER_VXACE", game.engine)
        assertEquals("actor:1", game.protagonistKey)
        val tl = db.scanDao().timelineChunk(game.id, 0, TimelineKind.entries.map { it.ordinal }, 10_000)
        // start map is map 1 by default in the fixture (no startMapId): map label then the intro event
        assertTrue(tl.any { it.text == "Hello there!" && it.speakerKey == "actor:1" })
        assertTrue(tl.any { it.kind == TimelineKind.LABEL.ordinal && it.text == "Shared talk" })
        val rel = db.scanDao().relationshipsOf(game.id)
        assertTrue(rel.all { it.isAuto })
        repo.delete(game.id)
        assertTrue(repo.games().first().isEmpty())
        assertEquals(0, db.scanDao().lineCount(game.id))
    }

    @Test
    fun playthroughGatesOnChoicesAndJumpsToLines() = runBlocking {
        val dir = renpyGame()
        val out = scanner.scan(GameSource(dir.path, "path", "Sample")) {}
        val id = out.gameId
        repo.warmUp(id)
        val story = db.storyDao()
        val counts = emptyMap<String?, Int>()

        // 1. Nothing chosen: the walk stops at the first menu.
        val first = PlaythroughWalker(story, id, PlayOptions(), counts).walk(WalkKey(0), 10_000)
        assertEquals(null, first.next)
        val pending = first.items.last() as PlayItem.Pending
        assertEquals(listOf("To the park", "Home  [if sylvie_love > 2]", "Stay \"here\""), pending.options.map { it.text })
        assertTrue(first.items.any { it is PlayItem.Line && it.e.text == "Hello, world!" })
        assertTrue(first.items.none { it is PlayItem.Line && it.e.text == "The park it is!" })

        // 2. Choose "To the park": its branch is shown, the other options are not.
        val chosen = PlayOptions(selections = Selections(choices = mapOf(pending.menu.seq to 0)))
        val second = PlaythroughWalker(story, id, chosen, counts).walk(WalkKey(0), 10_000)
        val texts = second.items.filterIsInstance<PlayItem.Line>().map { it.e.text }
        assertTrue(texts.contains("The park it is!"))
        assertFalse(texts.contains("Let's go home."))
        assertTrue(second.items.any { it is PlayItem.Made && it.index == 0 })
        // the conditional after the jump is shown as tabs, first branch selected
        val tabs = second.items.filterIsInstance<PlayItem.Tabs>().first { it.isCondition }
        assertEquals("if sylvie_love > 5", tabs.labels.first())

        // 3. All-branches mode never gates.
        val all = PlaythroughWalker(story, id, PlayOptions(mode = BranchMode.ALL_BRANCHES), counts).walk(WalkKey(0), 10_000)
        assertTrue(all.items.any { it is PlayItem.Tabs && !it.isCondition })
        assertTrue(all.items.none { it is PlayItem.Pending })

        // 4. Jump to a line inside the "Home" option: the menu gets answered with option 1.
        val homeLine = db.scanDao().timelineChunk(id, 0, listOf(com.storyanalyser.domain.TimelineKind.SAY.ordinal), 10_000).first { it.text == "Let's go home." }
        val (key, sel) = repo.jumpTo(id, PlayOptions(), homeLine.seq)!!
        assertEquals(1, sel.choices[pending.menu.seq])
        val fromJump = PlaythroughWalker(story, id, PlayOptions(selections = sel), counts).walk(key, 5)
        assertEquals("Let's go home.", (fromJump.items.first() as PlayItem.Line).e.text)

        // 5. Routes are recorded for speaker filters.
        assertEquals("Home", homeLine.route)
    }

    @Test
    fun rpgMakerPicturesComposeTheWholeScreen() = runBlocking {
        val dir = File(root, "mz").apply { mkdirs() }
        val data = File(dir, "data").apply { mkdirs() }
        File(dir, "js").apply { mkdirs() }.resolve("rmmz_core.js").writeText("//")
        data.resolve("System.json").writeText("""{"gameTitle":"MZ","startMapId":1,"switches":[""],"variables":[""],"advanced":{"screenWidth":1280,"screenHeight":720}}""")
        data.resolve("Actors.json").writeText("""[null,{"id":1,"name":"Daisy","faceName":"","faceIndex":0}]""")
        data.resolve("MapInfos.json").writeText("""[null,{"id":1,"name":"Farm","parentId":0}]""")
        fun show(id: Int, name: String, x: Int, y: Int) = """{"code":231,"indent":0,"parameters":[$id,"$name",0,0,$x,$y,100,100,255,0]}"""
        fun say(t: String) = """{"code":101,"indent":0,"parameters":["",0,0,2,"Daisy"]},{"code":401,"indent":0,"parameters":["$t"]}"""
        fun erase(id: Int) = """{"code":235,"indent":0,"parameters":[$id]}"""
        val list = listOf(
            show(1, "Daisy_body", 600, 0), show(2, "Daisy_face", 650, 80), say("Hi there."),
            show(2, "Daisy_laugh", 650, 80), """{"code":232,"indent":0,"parameters":[1,null,0,0,620,0,100,100,255,0,30,true]}""", say("Haha!"),
            erase(2), erase(1), say("Bye."),
            """{"code":0,"indent":0,"parameters":[]}""",
        ).joinToString(",")
        data.resolve("Map001.json").writeText("""{"displayName":"Farm","width":2,"height":2,"data":[],"events":[null,{"id":1,"name":"Daisy","pages":[{"list":[$list]}]}]}""")
        val pics = File(dir, "img/pictures").apply { mkdirs() }
        for (n in listOf("Daisy_body", "Daisy_face", "Daisy_laugh")) pics.resolve("$n.png").writeBytes(ByteArray(16))

        val out = scanner.scan(GameSource(dir.path, "path", "Daisy")) {}
        val id = out.gameId
        repo.warmUp(id)
        val items = PlaythroughWalker(db.storyDao(), id, PlayOptions(), emptyMap()).walk(WalkKey(0), 10_000).items
        val seq = items.mapNotNull { when (it) { is PlayItem.Picture -> "pic"; is PlayItem.Line -> it.e.text; else -> null } }
        assertEquals(listOf("pic", "Hi there.", "pic", "Haha!", "Bye."), seq)
        val (first, second) = items.filterIsInstance<PlayItem.Picture>()
        val s1 = first.stage!!
        assertEquals(1280 to 720, s1.w to s1.h)
        assertEquals(listOf("Daisy_body", "Daisy_face"), s1.layers.map { it.asset.substringAfterLast('/').substringBeforeLast('.') })
        assertEquals(650f, s1.layers[1].x)
        val s2 = second.stage!!
        assertEquals(listOf("Daisy_body", "Daisy_laugh"), s2.layers.map { it.asset.substringAfterLast('/').substringBeforeLast('.') })
        assertEquals(620f, s2.layers[0].x) // moved before the line
        // the face layers aren't offered as stray pictures of their own
        assertTrue(items.none { it is PlayItem.Pictures })
    }
}
