package com.storyanalyser.data.reading

import android.graphics.BitmapFactory
import com.storyanalyser.core.io.Problems
import com.storyanalyser.core.io.VirtualFileSystem
import com.storyanalyser.data.AssetOpener
import com.storyanalyser.data.CgResolver
import com.storyanalyser.data.GameRepository
import com.storyanalyser.data.db.GameEntity
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.data.scan.IrStore
import com.storyanalyser.domain.TimelineKind
import com.storyanalyser.parser.renpy.screen.SNode
import com.storyanalyser.parser.renpy.screen.ScreenBook
import com.storyanalyser.parser.renpy.screen.ScreenStage
import com.storyanalyser.parser.renpy.screen.StageField
import com.storyanalyser.parser.renpy.screen.StagePicture
import com.storyanalyser.parser.renpy.screen.StageState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The screens of a Ren'Py game on which the player says who people are, ready to be drawn. They are
 * read from the game's scripts when asked for; nothing of the game runs.
 */
class GameScreens(
    private val db: StoryDatabase, private val irStore: IrStore, private val assets: AssetOpener, private val repository: GameRepository,
    private val tempDir: File, private val openFs: (GameEntity) -> VirtualFileSystem,
) {
    /** A place in the game where words are asked for. */
    class Page(
        /** The game's screen that asks. */
        val screen: String, val state: StageState, val fields: List<StageField>, val args: Map<String, Any?> = emptyMap(),
        /** For the plain question box: the word it is about (its field has no name of its own). */
        val asks: String? = null,
        /** What was on screen behind it. */
        val behind: GameRepository.ScenePicture? = null,
    )

    class Set(val book: ScreenBook, val pages: List<Page>, val find: (String) -> StagePicture?, val known: Map<String, String>) {
        /** The text a word starts with in the game. */
        fun start(name: String): String? = ScreenStage(book, emptyMap(), emptyMap(), find).text(name)
        fun stage(words: Map<String, String>) = ScreenStage(book, words, known, find)
    }

    private val lock = Mutex()
    @Volatile private var last: Pair<Pair<Long, Long>, Set>? = null

    /** Forgets the screens read last. */
    fun trim() { last = null }

    /** The pages that hold the fields for [blanks]; null when the game has no such screen or it can't be read. */
    suspend fun of(gameId: Long, blanks: List<StorySetup.Blank>): Set? = withContext(Dispatchers.IO) {
        val game = db.scanDao().game(gameId) ?: return@withContext null
        if (game.engine != "RENPY" || blanks.isEmpty()) return@withContext null
        lock.withLock {
            last?.takeIf { it.first == gameId to game.lastScanAt }?.let { return@withLock it.second }
            val book = runInterruptible { openFs(game).use { ScreenBook.load(it, tempDir, File(irStore.dir(gameId), "fonts")) { file, e -> Problems.report("Name screen", file, Problems.Kind.PARTLY, "Can't be read for the game's screens", e, game = gameId) } } }
            val find = finder(gameId)
            val names = blanks.map { it.name }.toSet()
            val known = irStore.readVars(gameId).filterKeys { !it.startsWith("~") } + blanks.filter { it.default.isNotEmpty() }.associate { it.name to it.default }
            val stage = ScreenStage(book, emptyMap(), known, find)
            val placed = ArrayList<Pair<Long, Page>>(); val had = HashSet<String>()
            // the game's own screens first: those the story opens, with the most of the words, before others
            val own = book.screens.values.filter { s -> s.name != "input" && (mentions(s.body, names) || leads(s.body, names)) }.map { it.name }
            own.map { n -> n to stage.pages(n).map { p -> p to p.fields.filter { it.name in names } }.filter { it.second.isNotEmpty() } }
                .sortedWith(compareBy({ it.first !in book.uses }, { (_, p) -> -p.flatMap { it.second }.map { it.name }.toSet().size }))
                .forEach { (n, ps) ->
                    val at = if (ps.any { (_, f) -> f.any { it.name !in had } }) opened(gameId, book, n) else null
                    val behind = at?.let { repository.scenePicture(gameId, it, it) }
                    val before = had.toSet()
                    for ((p, f) in ps) if (f.any { it.name !in before }) { placed += (at ?: if (book.uses[n]?.let { it.image == null } == true) -1L else LAST) to Page(n, p.state, f, behind = behind); had += f.map { it.name } }
                }
            // words asked for with a plain question
            if (book.screens["input"] != null) for (b in blanks) if (b.name !in had) {
                val at = row(gameId, listOf(TimelineKind.CODE), listOf("${b.name} = renpy.input", "${b.name}=renpy.input"))
                if (at == null && (b.question.isEmpty() || b.options.isNotEmpty())) continue
                placed += (at ?: LAST) to Page("input", StageState(), listOf(StageField(b.name, b.question)), mapOf("prompt" to b.question), b.name, at?.let { repository.scenePicture(gameId, it, it) })
            }
            val pages = placed.sortedBy { it.first }.map { it.second } // as the story comes to them
            for (n in pages.map { it.screen }.distinct()) {
                val one = ScreenStage(book, emptyMap(), known, find)
                pages.filter { it.screen == n }.forEach { p -> one.show(n, p.state, p.args)?.let { (el, _) -> one.place(el) { t, _, w -> minOf(w, t.length * 12.0) to 24.0 } } }
                if (one.missed.isNotEmpty()) Problems.report("Name screen", n, Problems.Kind.NOTE, "Drawn without ${one.missed.size} of its parts", detail = one.missed.joinToString("\n"), game = gameId)
            }
            Set(book, pages, find, known).also { last = (gameId to game.lastScanAt) to it }
        }
    }

    private fun mentions(n: SNode, names: kotlin.collections.Set<String>): Boolean = ScreenBook.any(n) { x ->
        x.kind == "input" && "InputValue" in x.props["value"].orEmpty() || x.props["action"].let { a -> a != null && "SetVariable" in a && names.any { "\"$it\"" in a || "'$it'" in a } }
    }

    /** Shows some of the words, and has a button that opens another screen. */
    private fun leads(n: SNode, names: kotlin.collections.Set<String>) =
        ScreenBook.any(n) { x -> x.props["action"]?.let { "Show" in it } == true } && ScreenBook.any(n) { x -> x.kind == "text" && x.args.firstOrNull().let { a -> a != null && '[' in a && names.any { "[$it]" in a || "[$it!" in a } } }

    /** Where the story opens a screen: at the picture shown just before. */
    private suspend fun opened(gameId: Long, book: ScreenBook, screen: String): Long? =
        book.uses[screen]?.image?.let { row(gameId, listOf(TimelineKind.SCENE, TimelineKind.SHOW), listOf(it)) }

    /** The first line of the story of these kinds that holds one of [code]. */
    private suspend fun row(gameId: Long, kinds: List<TimelineKind>, code: List<String>): Long? {
        for (c in code) {
            val like = "%" + c.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            val row = db.storyDao().matching(gameId, kinds.map { it.ordinal }, like, 1).firstOrNull() ?: continue
            return row.seq
        }
        return null
    }

    private companion object { const val LAST = Long.MAX_VALUE }

    private suspend fun finder(gameId: Long): (String) -> StagePicture? {
        val dao = db.scanDao()
        val resolver = CgResolver(dao.assetPaths(gameId), dao.imagesOf(gameId).map { it.name to it.assetPath })
        val paths = dao.assetPaths(gameId).associateBy { it.lowercase() }
        val met = ConcurrentHashMap<String, Any>()
        return { name ->
            val v = met.getOrPut(name) {
                val n = name.trimStart('/').lowercase()
                val path = paths["game/$n"] ?: paths["game/images/$n"] ?: paths[n]
                    ?: if ('.' in n.substringAfterLast('/')) null else resolver.resolve(name, false)?.takeIf { '|' !in it && !CgResolver.VIDEO.containsMatchIn(it) }
                path?.let { size(gameId, it) } ?: Unit
            }
            v as? StagePicture
        }
    }

    private fun size(gameId: Long, path: String): StagePicture? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runBlocking { assets.open(gameId, path) }?.use { BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth > 0 && o.outHeight > 0) StagePicture(path, o.outWidth, o.outHeight) else null
    }.getOrNull()
}
