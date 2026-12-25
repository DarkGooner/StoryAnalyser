package com.storyanalyser.data.scan

import com.storyanalyser.data.AdultScene
import android.util.Log
import androidx.sqlite.db.SimpleSQLiteQuery
import com.storyanalyser.core.io.Problems
import com.storyanalyser.core.io.VirtualFileSystem
import com.storyanalyser.core.model.AssetLocation
import com.storyanalyser.core.model.AssetRef
import com.storyanalyser.core.model.CharacterDef
import com.storyanalyser.core.model.FileFingerprint
import com.storyanalyser.core.model.ImageDecl
import com.storyanalyser.core.model.LabelNode
import com.storyanalyser.core.model.MenuNode
import com.storyanalyser.core.model.ParsedScript
import com.storyanalyser.core.model.SayNode
import com.storyanalyser.core.model.StoryCodec
import com.storyanalyser.core.model.StoryNode
import com.storyanalyser.data.db.AssetEntity
import com.storyanalyser.data.db.CharacterEntity
import com.storyanalyser.data.db.DialogueLineEntity
import com.storyanalyser.data.db.FtsCallback
import com.storyanalyser.data.db.GameEntity
import com.storyanalyser.data.db.ImageDeclEntity
import com.storyanalyser.data.db.LabelEntity
import com.storyanalyser.data.db.RelationshipEntity
import com.storyanalyser.data.db.ScriptFileEntity
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.data.db.TimelineEntity
import com.storyanalyser.domain.CharacterInfo
import com.storyanalyser.domain.FlowEngine
import com.storyanalyser.domain.LabelIndex
import com.storyanalyser.domain.LabelLocation
import com.storyanalyser.domain.ProtagonistGuesser
import com.storyanalyser.domain.RelationType
import com.storyanalyser.domain.PatchFlags
import com.storyanalyser.domain.PatchBranchFilter
import com.storyanalyser.domain.StoryBranches
import com.storyanalyser.domain.ScriptStore
import com.storyanalyser.domain.TimelineEntry
import com.storyanalyser.domain.TimelineKind
import com.storyanalyser.domain.TimelineSink
import com.storyanalyser.parser.api.EtaEstimator
import com.storyanalyser.parser.api.ParseContext
import com.storyanalyser.parser.api.ParseLogger
import com.storyanalyser.parser.api.ParseProgress
import com.storyanalyser.parser.api.ParserRegistry
import com.storyanalyser.parser.api.StorySink
import com.storyanalyser.parser.renpy.RenPyAvatarResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

/** Identifies a game source. [uri] is the SAF uri string (or a path in tests). */
data class GameSource(val uri: String, val kind: String, val displayName: String)

enum class ScanPhase(val label: String) {
    INDEXING("Finding game files"),
    PARSING("Reading scripts"),
    CHARACTERS("Collecting characters"),
    TIMELINE("Building the timeline"),
    SEARCH_INDEX("Indexing dialogue for search"),
    RELATIONSHIPS("Guessing relationships"),
    DONE("Done"),
}

data class ScanProgress(
    val phase: ScanPhase,
    val engine: String? = null,
    val filesDone: Int = 0,
    val filesTotal: Int = 0,
    val fraction: Float = 0f,
    val etaMillis: Long? = null,
    val currentPath: String? = null,
)

data class ScanOutcome(
    val gameId: Long,
    val parsed: Int,
    val unchanged: Int,
    val failed: Int,
    val rebuilt: Boolean,
    val warnings: List<String>,
    /** OK, PARTIAL, NO_DIALOGUE or ENCRYPTED. */
    val status: String = "OK",
    val lineCount: Long = 0,
)

/** Stores encoded story IR as files (blobs can exceed Android's 2 MB cursor-window limit). */
class IrStore(private val root: File) {
    fun dir(gameId: Long) = File(root, gameId.toString())

    /** String values the story gives its variables (`p_name` → "Camran"), for `[p_name]` in text. */
    fun writeVars(gameId: Long, vars: Map<String, String>) {
        val f = File(dir(gameId), "vars.tsv")
        f.parentFile?.mkdirs()
        f.writeText(vars.entries.joinToString("\n") { (k, v) -> k + "\t" + v.replace('\n', ' ').replace('\t', ' ') })
    }

    /** Animated images' frames: id -> files, one line each (`id\tf1\tf2...`). */
    fun writeAnimations(gameId: Long, anims: List<List<String>>) {
        val f = File(dir(gameId), "anim.tsv")
        f.parentFile?.mkdirs()
        f.writeText(anims.withIndex().joinToString("\n") { (i, fr) -> "$i\t" + fr.joinToString("\t") })
    }

    /** Sex scenes found in the story (see [com.storyanalyser.domain.AdultSceneFinder]). */
    fun writeAdultScenes(gameId: Long, scenes: List<AdultScene>) {
        val f = File(dir(gameId), "adult.tsv")
        f.parentFile?.mkdirs()
        f.writeText(scenes.joinToString("\n") { it.encode() })
    }

    fun readAdultScenes(gameId: Long): List<AdultScene> {
        val f = File(dir(gameId), "adult.tsv")
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { AdultScene.decode(it) }
    }

    /** What the AI model noted while reading the story ([com.storyanalyser.data.reading.StoryNotes]). */
    fun readStoryNotes(gameId: Long): String? = File(dir(gameId), "story-notes.json").takeIf { it.exists() }?.readText()
    fun writeStoryNotes(gameId: Long, text: String?) {
        val f = File(dir(gameId), "story-notes.json")
        if (text == null) { f.delete(); return }
        f.parentFile?.mkdirs()
        // written aside first: a phone that dies while saving keeps the previous notes
        val t = File(f.path + ".tmp"); t.writeText(text); if (!t.renameTo(f)) { f.writeText(text); t.delete() }
    }

    /** Books: the page each stretch of the timeline is on ("seq\tpage" where the page changes). */
    fun writePages(gameId: Long, text: String) { File(dir(gameId), "pages.tsv").apply { parentFile?.mkdirs() }.writeText(text) }
    fun readPages(gameId: Long): java.util.TreeMap<Long, Int> {
        val out = java.util.TreeMap<Long, Int>()
        val f = File(dir(gameId), "pages.tsv")
        if (f.exists()) f.forEachLine { l -> val t = l.indexOf('\t'); if (t > 0) l.substring(0, t).toLongOrNull()?.let { k -> l.substring(t + 1).toIntOrNull()?.let { out[k] = it } } }
        return out
    }

    /** What the AI found reading the story for its adult scenes ([com.storyanalyser.data.reading.AdultNotes]). */
    fun readAdultNotes(gameId: Long): String? = File(dir(gameId), "adult-notes.json").takeIf { it.exists() }?.readText()
    fun writeAdultNotes(gameId: Long, text: String?) {
        val f = File(dir(gameId), "adult-notes.json")
        if (text == null) { f.delete(); return }
        f.parentFile?.mkdirs()
        val t = File(f.path + ".tmp"); t.writeText(text); if (!t.renameTo(f)) { f.writeText(text); t.delete() }
    }

    /** Books: pages the user saved from the adult-scenes list ("start\tend\tfromPage\ttoPage\ttitle"). */
    fun readSavedPages(gameId: Long): List<String> = File(dir(gameId), "saved-pages.tsv").let { if (it.exists()) it.readLines().filter { l -> l.isNotBlank() } else emptyList() }
    fun writeSavedPages(gameId: Long, lines: List<String>) { File(dir(gameId), "saved-pages.tsv").apply { parentFile?.mkdirs() }.writeText(lines.joinToString("\n")) }

    /** Books: speakers chosen by the AI check ("scriptPath\tordinal\tspeakerId"); applied when the book is read again. */
    fun readSpeakerFixes(gameId: Long): Map<String, Map<Int, String>> {
        val f = File(dir(gameId), "speakers-ai.tsv")
        if (!f.exists()) return emptyMap()
        val out = HashMap<String, HashMap<Int, String>>()
        f.forEachLine { l -> val p = l.split('\t'); if (p.size == 3) p[1].toIntOrNull()?.let { o -> out.getOrPut(p[0]) { HashMap() }[o] = p[2] } }
        return out
    }
    fun appendSpeakerFixes(gameId: Long, fixes: List<Triple<String, Int, String>>) {
        if (fixes.isEmpty()) return
        File(dir(gameId), "speakers-ai.tsv").apply { parentFile?.mkdirs() }.appendText(fixes.joinToString("") { "${it.first}\t${it.second}\t${it.third}\n" })
    }

    /** Picture scores of the on-device image check (asset → 0..1 explicit); kept across re-analysis. */
    fun readPictureScores(gameId: Long): Map<String, Float> {
        val f = File(dir(gameId), "picture-scores.tsv")
        if (!f.exists()) return emptyMap()
        return f.readLines().mapNotNull { l -> val i = l.lastIndexOf('\t'); if (i <= 0) null else l.substring(0, i) to (l.substring(i + 1).toFloatOrNull() ?: return@mapNotNull null) }.toMap()
    }

    fun appendPictureScores(gameId: Long, scores: Map<String, Float>) {
        if (scores.isEmpty()) return
        val f = File(dir(gameId), "picture-scores.tsv")
        f.parentFile?.mkdirs()
        f.appendText(scores.entries.joinToString("") { "${it.key}\t${"%.3f".format(java.util.Locale.ROOT, it.value)}\n" })
    }

    /** The user's own corrections: scenes removed (`-start`) or added (`+start\tend`); kept across re-analysis. */
    fun readAdultEdits(gameId: Long): List<String> = File(dir(gameId), "adult-user.tsv").let { if (it.exists()) it.readLines().filter { l -> l.isNotBlank() } else emptyList() }

    fun writeAdultEdits(gameId: Long, lines: List<String>) {
        val f = File(dir(gameId), "adult-user.tsv")
        f.parentFile?.mkdirs()
        f.writeText(lines.joinToString("\n"))
    }

    /** Pictures not placed in the story, by folder (`folder\tf1\tf2...`). */
    fun writeGallery(gameId: Long, folders: Map<String, List<String>>) {
        val f = File(dir(gameId), "gallery.tsv")
        f.parentFile?.mkdirs()
        f.writeText(folders.entries.joinToString("\n") { (k, v) -> k + "\t" + v.joinToString("\t") })
    }

    fun readGallery(gameId: Long): Map<String, List<String>> {
        val f = File(dir(gameId), "gallery.tsv")
        if (!f.exists()) return emptyMap()
        return f.readLines().mapNotNull { l -> val p = l.split('\t'); if (p.size < 2) null else p[0] to p.drop(1) }.toMap()
    }

    fun readAnimations(gameId: Long): Map<Int, List<String>> {
        val f = File(dir(gameId), "anim.tsv")
        if (!f.exists()) return emptyMap()
        return f.readLines().mapNotNull { l -> val p = l.split('\t'); p[0].toIntOrNull()?.let { it to p.drop(1) } }.toMap()
    }

    /** What the player decided about their own version of the story. */
    fun readSetup(gameId: Long) = com.storyanalyser.data.reading.StorySetup.fromJson(File(dir(gameId), "setup.json").takeIf { it.exists() }?.readText())
    fun writeSetup(gameId: Long, s: com.storyanalyser.data.reading.StorySetup) { File(dir(gameId), "setup.json").also { it.parentFile?.mkdirs() }.writeText(s.toJson()) }

    /** The variables' texts, the player's own words first. */
    fun readVars(gameId: Long): Map<String, String> = readGameVars(gameId) + readSetup(gameId).vars()

    private fun readGameVars(gameId: Long): Map<String, String> {
        val f = File(dir(gameId), "vars.tsv")
        if (!f.exists()) return emptyMap()
        return f.readLines().mapNotNull { l -> l.indexOf('\t').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
    }
    fun fileFor(gameId: Long, path: String): File {
        val md = MessageDigest.getInstance("SHA-1").digest(path.toByteArray())
        return File(dir(gameId), md.joinToString("") { "%02x".format(it) } + ".sir")
    }
    fun write(gameId: Long, path: String, bytes: ByteArray): File {
        val f = fileFor(gameId, path)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        return f
    }
    fun read(file: String): ParsedScript? = try {
        File(file).takeIf { it.isFile }?.inputStream()?.use { StoryCodec.decode(it) }
    } catch (e: Exception) {
        val f = File(file)
        Problems.report("Stored story", f.name, Problems.Kind.UNREAD, "The app's own copy of a script is damaged", e, game = generateSequence(f.parentFile) { it.parentFile }.firstNotNullOfOrNull { it.name.toLongOrNull() })
        throw e
    }
    fun deleteGame(gameId: Long) { dir(gameId).deleteRecursively() }
}

/**
 * Full scan pipeline: parse (incrementally) → store → derive (characters, timeline, search index,
 * relationships). A cancelled or failed scan leaves already-written files in place, so the next scan
 * resumes from where it stopped; derived data is marked dirty and rebuilt then.
 */
class GameScanner(
    private val db: StoryDatabase,
    private val registry: ParserRegistry,
    private val irStore: IrStore,
    private val tempDir: File,
    private val open: (GameSource) -> VirtualFileSystem,
) {
    private val dao = db.scanDao()

    /** Where problems are written down; null in tests that don't look at them. */
    var problems: com.storyanalyser.data.ProblemLog? = null

    private fun problem(gameId: Long, area: String, file: String?, kind: Problems.Kind, reason: String, error: Throwable? = null, detail: String? = null) =
        Problems.report(area, file, kind, reason, error, detail, gameId)

    /** Every file is read again at the next scan (the log of files read before is then complete). */
    suspend fun forgetFiles(gameId: Long) = withContext(Dispatchers.IO) { dao.resetFingerprints(gameId); problems?.clear(gameId) }

    suspend fun scan(source: GameSource, onProgress: (ScanProgress) -> Unit): ScanOutcome = try { scanning(source, onProgress) } finally { problems?.scanning = null }

    private suspend fun scanning(source: GameSource, onProgress: (ScanProgress) -> Unit): ScanOutcome = withContext(Dispatchers.IO) {
        val warnings = ConcurrentHashMap.newKeySet<String>()
        analysisWarnings.clear()
        onProgress(ScanProgress(ScanPhase.INDEXING))
        open(source).use { fs ->
            val (parser, detection) = registry.detect(fs)
                ?: throw UnsupportedGameException(
                    if (looksLikeBook(fs)) "${source.displayName} is a book. Turn on Settings › Book support › Open books to read it."
                    else "No Ren'Py or RPG Maker game found in ${source.displayName}",
                )
            val engineName = detection.engine.displayName
            val began = System.currentTimeMillis()
            stepTimes.clear()

            val existing = dao.gameByUri(source.uri)
            val gameId = existing?.id ?: dao.insertGame(
                GameEntity(sourceUri = source.uri, sourceKind = source.kind, displayName = source.displayName, engine = detection.engine.name),
            )
            dao.updateGame((dao.game(gameId) ?: error("game vanished")).copy(scanStatus = "RUNNING", engine = detection.engine.name))
            // Parsers learned to read more (screens, movies, bios...): scripts parsed by an older version are read again.
            if (existing != null && (existing.analysisVersion < REPARSE_BELOW ||
                    existing.analysisVersion < REPARSE_RPGMAKER_BELOW && detection.engine.name.startsWith("RPGMAKER") ||
                    existing.analysisVersion < REPARSE_BOOK_BELOW && detection.engine == com.storyanalyser.core.model.Engine.BOOK)) dao.resetFingerprints(gameId)

            // archives and failed files are tried again now; a script's own remarks stay until it is read again
            problems?.let { log ->
                log.scanning = gameId
                log.remove(gameId) { it.area in AGAIN || it.area == SCRIPT && it.kind == Problems.Kind.UNREAD }
            }

            val known = dao.fingerprints(gameId).associateBy { it.path }
            val seen = ConcurrentHashMap.newKeySet<String>()
            val parsedCount = AtomicInteger()
            val failedCount = AtomicInteger()
            val eta = EtaEstimator()

            val ctx = object : ParseContext {
                override val parallelism = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
                override val tempDir = this@GameScanner.tempDir
                override val logger = object : ParseLogger {
                    override fun info(message: String) { Log.i(TAG, message) }
                    override fun warn(path: String, message: String, error: Throwable?) {
                        val reason = message.substringBefore('\n')
                        Log.w(TAG, "$path: $reason")
                        if (warnings.size < 500) warnings += "$path: $reason"
                        val ext = path.substringAfterLast('.').lowercase()
                        val area = when { reason.startsWith("Translation") -> "Translation"; ext in setOf("rpa", "rpi", "rgssad", "rgss2a", "rgss3a") -> "Archive"; else -> SCRIPT }
                        val kind = when { error != null || reason.startsWith("Skipped") -> Problems.Kind.UNREAD; reason.startsWith("Translation:") -> Problems.Kind.NOTE; else -> Problems.Kind.PARTLY }
                        problem(gameId, area, path, kind, reason, detail = listOfNotNull(message.substringAfter('\n', "").ifEmpty { null }, error?.let(Problems::trace)).joinToString("\n"))
                    }
                }
                override fun reportProgress(progress: ParseProgress) {
                    val remaining = synchronized(eta) { eta.update(System.currentTimeMillis(), progress.bytesDone, progress.bytesTotal) }
                    val phase = if (progress.filesTotal == 0) ScanPhase.INDEXING else ScanPhase.PARSING
                    onProgress(ScanProgress(phase, engineName, progress.filesDone, progress.filesTotal, progress.fraction, remaining, progress.currentPath))
                }
                override fun isUpToDate(fingerprint: FileFingerprint): Boolean {
                    val k = known[fingerprint.path] ?: return false
                    return k.fingerprint == fingerprint.key && File(k.irFile).isFile
                }
            }

            val speakerFixes = if (detection.engine == com.storyanalyser.core.model.Engine.BOOK) irStore.readSpeakerFixes(gameId) else emptyMap()
            val summary = coroutineScope {
                val writes = Channel<Pending>(capacity = 32)
                val writer = launch { writeLoop(gameId, writes) }
                val sink = object : StorySink {
                    override suspend fun onScript(script0: ParsedScript, fingerprint: FileFingerprint) {
                        val script = speakerFixes[fingerprint.path]?.let { fixSpeakers(script0, it) } ?: script0
                        seen += fingerprint.path
                        problems?.remove(gameId) { it.area == SCRIPT && it.file == script.path }
                        // Encoding and IR file I/O happen on the parser worker, not the single DB writer.
                        val ir = irStore.write(gameId, fingerprint.path, StoryCodec.encode(script))
                        writes.send(Pending.Script(script, fingerprint, ir.path, linesOf(script)))
                        parsedCount.incrementAndGet()
                    }
                    override suspend fun onUnchanged(fingerprint: FileFingerprint) { seen += fingerprint.path }
                    override suspend fun onAsset(asset: AssetRef) { writes.send(Pending.Asset(asset)) }
                    override suspend fun onFailed(path: String, error: Throwable) { failedCount.incrementAndGet() }
                }
                try {
                    dao.deleteAssets(gameId)
                    parser.parse(fs, ctx, sink)
                } finally {
                    writes.close()
                    writer.join()
                }
            }

            // Files that disappeared since the last scan (fingerprint paths are file-system paths).
            val removed = known.values.filter { it.path !in seen }
            if (removed.isNotEmpty()) db.runInTransaction {
                for (r in removed) { dao.deleteFile(r.id); File(r.irFile).delete() }
            }

            val game0 = dao.game(gameId)!!
            val changed = parsedCount.get() > 0 || removed.isNotEmpty() || game0.derivedDirty || game0.analysisVersion < ANALYSIS_VERSION
            if (changed) {
                dao.updateGame(game0.copy(derivedDirty = true))
                withContext(com.storyanalyser.parser.api.DeepStack.dispatcher) { derive(gameId, detection.engine, engineName, onProgress) }
            }
            val g = dao.game(gameId)!!
            val lines = dao.lineCount(gameId)
            val encrypted = warnings.any { w -> listOf("obfuscated", "encrypt", "Unsupported RGSSAD", "RPA-1.0").any { w.contains(it, ignoreCase = true) } }
            val status = when {
                lines == 0L && encrypted -> "ENCRYPTED"
                lines == 0L -> "NO_DIALOGUE"
                failedCount.get() > 0 -> "PARTIAL"
                else -> "OK"
            }
            if (lines == 0L) problem(gameId, "Scan", null, Problems.Kind.UNREAD, if (encrypted) "No dialogue: the game's files are encrypted" else "No dialogue was found", detail = filesSeen(fs))
            problem(gameId, "Scan", null, Problems.Kind.NOTE, "Last scan", detail = "${parsedCount.get()} scripts read, ${summary.scriptsUnchanged} unchanged, ${failedCount.get()} failed, ${summary.assetsFound} pictures and videos, $lines lines\n" +
                "${System.currentTimeMillis() - began} ms in all; " + stepTimes.joinToString { "${it.first} ${it.second}" })
            dao.updateGame(
                g.copy(
                    scanStatus = status,
                    lastScanAt = System.currentTimeMillis(),
                    fileCount = summary.scriptsParsed + summary.scriptsUnchanged,
                    failedCount = failedCount.get(),
                    lineCount = lines,
                    characterCount = dao.speakingCharacterCount(gameId),
                    derivedDirty = false,
                    analysisVersion = ANALYSIS_VERSION,
                ),
            )
            onProgress(ScanProgress(ScanPhase.DONE, engineName, fraction = 1f))
            warnings += analysisWarnings
            ScanOutcome(gameId, parsedCount.get(), summary.scriptsUnchanged, failedCount.get(), changed, warnings.sorted(), status, lines)
        }
    }

    /** Replaces the speaker of dialogue lines (by their ordinal in [ParsedScript.sayNodes]). */
    private fun fixSpeakers(script: ParsedScript, fixes: Map<Int, String>): ParsedScript {
        var ord = 0
        fun fix(nodes: List<com.storyanalyser.core.model.StoryNode>): List<com.storyanalyser.core.model.StoryNode> = nodes.map { n ->
            when (n) {
                is com.storyanalyser.core.model.SayNode -> {
                    val f = fixes[ord++]
                    if (f != null) n.copy(speakerId = f.ifEmpty { null }, attributes = n.attributes - "guess" + "ai") else n
                }
                is com.storyanalyser.core.model.LabelNode -> n.copy(body = fix(n.body))
                else -> n
            }
        }
        return script.copy(nodes = fix(script.nodes))
    }

    private fun looksLikeBook(fs: VirtualFileSystem): Boolean {
        val first = fs.entries().take(50).toList()
        if (first.any { it.path == "META-INF/container.xml" }) return true
        return first.size == 1 && first[0].path.substringAfterLast('.').lowercase() in setOf("pdf", "epub", "txt")
    }

    /** Books: remembers the page of each line of the timeline (each node's line number is its page). */
    private suspend fun writeBookPages(gameId: Long) {
        val files = dao.fingerprints(gameId).associate { it.id to it.irFile }
        val pages = HashMap<Long, List<Int>>()
        val out = StringBuilder()
        var last = -1
        var from = 0L
        val story = db.storyDao()
        while (true) {
            val rows = story.timelineFrom(gameId, from, 4000)
            if (rows.isEmpty()) break
            for (r in rows) {
                val fid = r.fileId ?: continue
                if (r.ordinal < 0) continue
                val list = pages.getOrPut(fid) { files[fid]?.let { runCatching { irStore.read(it) }.getOrNull() }?.sayNodes()?.map { it.line } ?: emptyList() }
                val p = list.getOrNull(r.ordinal) ?: continue
                if (p != last && p > 0) { out.append(r.seq).append('\t').append(p).append('\n'); last = p }
            }
            from = rows.last().seq + 1
        }
        irStore.writePages(gameId, out.toString())
    }

    /** Marks a game whose scan was cancelled so the UI can offer to resume. */
    fun markInterrupted(uri: String) {
        dao.gameByUri(uri)?.let { if (it.scanStatus == "RUNNING") dao.updateGame(it.copy(scanStatus = "INCOMPLETE", derivedDirty = true)) }
    }

    // ---- writing parsed files ------------------------------------------------------------------

    private class LineRow(val ordinal: Int, val speakerKey: String?, val text: String, val lineNo: Int, val label: String?)

    private sealed interface Pending {
        class Script(val script: ParsedScript, val fp: FileFingerprint, val irPath: String, val lines: List<LineRow>) : Pending
        class Asset(val asset: AssetRef) : Pending
    }

    private suspend fun writeLoop(gameId: Long, input: Channel<Pending>) {
        val batch = ArrayList<Pending>()
        var lines = 0
        suspend fun flush() {
            if (batch.isEmpty()) return
            val items = batch.toList()
            batch.clear(); lines = 0
            db.runInTransaction {
                val files = items.filterIsInstance<Pending.Asset>()
                if (files.isNotEmpty()) dao.insertAssets(files.map { entity(gameId, it.asset) })
                for (p in items) if (p is Pending.Script) write(gameId, p)
            }
        }
        for (p in input) {
            batch += p
            if (p is Pending.Script) lines += p.lines.size
            if (batch.size >= 2000 || lines >= 20_000) flush()
        }
        flush()
    }

    private fun entity(gameId: Long, a: AssetRef) = when (val l = a.location) {
        is AssetLocation.Loose -> AssetEntity(gameId, a.logicalPath, l.path, decoder = a.decoder, size = a.size)
        is AssetLocation.ArchiveSlice -> AssetEntity(gameId, a.logicalPath, l.container, l.offset, l.length, l.prefixHex, a.decoder, a.size)
    }

    private fun write(gameId: Long, p: Pending.Script) {
        val s = p.script
        val path = p.fp.path
        val labels = LabelIndex.of(s)
        val entries = s.entryPoints.joinToString("\n")
        var fileId = dao.fileId(gameId, path)
        if (fileId == null) {
            fileId = dao.insertFile(ScriptFileEntity(0, gameId, path, p.fp.key, p.irPath, p.lines.size, labels.size, entries))
        } else {
            dao.updateFile(fileId, p.fp.key, p.irPath, p.lines.size, labels.size, entries)
            dao.deleteLinesOfFile(fileId); dao.deleteLabelsOfFile(fileId); dao.deleteImagesOfFile(fileId)
        }
        if (p.lines.isNotEmpty()) {
            dao.insertLines(p.lines.map { DialogueLineEntity(0, gameId, fileId, it.ordinal, it.speakerKey, it.text, it.lineNo, it.label) })
        }
        if (labels.isNotEmpty()) dao.insertLabels(labels.map { (l, lp) -> LabelEntity(gameId, l.name, fileId, lp, l.title) })
        if (s.images.isNotEmpty()) dao.insertImages(s.images.map { ImageDeclEntity(0, gameId, fileId, it.name, it.assetPath) })
        for (c in s.characters) upsertCharacter(gameId, c)
    }

    private fun upsertCharacter(gameId: Long, c: CharacterDef) {
        val name = c.name ?: c.id
        val inserted = dao.insertCharacterIfMissing(
            CharacterEntity(gameId, c.id, name, null, c.imageTag, c.color, c.avatarAsset, c.avatarFaceIndex, null, c.profile, c.isDynamicName),
        )
        if (inserted == -1L) dao.refreshCharacter(gameId, c.id, name, c.imageTag, c.color, c.avatarAsset, c.avatarFaceIndex, c.profile, c.isDynamicName)
    }

    /** Lines in the same order as [ParsedScript.sayNodes] (ordinals must match the flow engine). */
    private fun linesOf(script: ParsedScript): List<LineRow> {
        val out = ArrayList<LineRow>()
        val stack = ArrayDeque<Pair<Iterator<StoryNode>, String?>>()
        stack.addLast(script.nodes.iterator() to null)
        fun add(s: SayNode, label: String?) {
            val key = s.speakerId ?: s.speakerName?.let { "name:$it" }
            out += LineRow(out.size, key, s.text, s.line, label)
        }
        while (stack.isNotEmpty()) {
            val (it, label) = stack.last()
            if (!it.hasNext()) { stack.removeLast(); continue }
            val n = it.next()
            when (n) {
                is SayNode -> add(n, label)
                is MenuNode -> n.caption?.let { add(it, label) }
                else -> Unit
            }
            val children = com.storyanalyser.core.model.StoryNodes.children(n)
            if (!children.isNullOrEmpty()) stack.addLast(children.iterator() to (if (n is LabelNode) n.name else label))
        }
        return out
    }

    // ---- derived data ----------------------------------------------------------------------------

    private suspend fun derive(gameId: Long, engine: com.storyanalyser.core.model.Engine, engineName: String, onProgress: (ScanProgress) -> Unit) {
        problems?.remove(gameId) { it.area == "Analysis" || it.area == "Story" }
        analysing = gameId
        onProgress(ScanProgress(ScanPhase.CHARACTERS, engineName, fraction = 0f))
        db.runInTransaction {
            dao.insertUndeclaredSpeakers(gameId)
            dao.recountLines(gameId)
        }
        resolveAvatars(gameId)
        dao.setCover(gameId, chooseCover(dao.assetPaths(gameId)))

        coroutineContext.ensureActive()
        onProgress(ScanProgress(ScanPhase.TIMELINE, engineName))
        analysisStepTimed("timeline") { buildTimeline(gameId) }

        if (engine == com.storyanalyser.core.model.Engine.BOOK) analysisStep("pages") { writeBookPages(gameId) }

        coroutineContext.ensureActive()
        onProgress(ScanProgress(ScanPhase.SEARCH_INDEX, engineName))
        val mode = FtsCallback.ensure(db.openHelper.writableDatabase)
        analysisStepTimed("search index") { FtsCallback.rebuild(db.openHelper.writableDatabase) }

        coroutineContext.ensureActive()
        onProgress(ScanProgress(ScanPhase.RELATIONSHIPS, engineName))
        dao.game(gameId)?.let { dao.updateGame(it.copy(ftsMode = mode)) }
        stepProgress = { name -> onProgress(ScanProgress(ScanPhase.RELATIONSHIPS, engineName, currentPath = name)) }
        // Everything below is best-effort analysis: a failure here must not lose a game whose
        // dialogue and timeline are already stored.
        val patch = analysisStep("content patch") { detectPatch(gameId) }
        analysisStep("pictures") { resolvePictures(gameId) }
        analysisStep("story links") { checkLinks(gameId, engine) }
        analysisStep("story branches") { classifyBranches(gameId, engine) }
        dao.game(gameId)?.let { dao.updateGame(it.copy(patchFlags = patch)) }
        val vars = analysisStep("story variables") { scanVariables(gameId) } ?: emptyMap()
        analysisStep("text variables") {
            // a name the game never fills in by itself (`david_name`): the person it is for
            val people = dao.charactersOf(gameId).map { it.charKey }.filter { k -> k.all { it.isLetterOrDigit() || it == '_' } }.associate { it + "_name" to it.replaceFirstChar(Char::uppercase) }
            irStore.writeVars(gameId, people + com.storyanalyser.data.reading.StorySetup.starts(scripts(gameId)) + vars.keys.filter { !it.startsWith("~real~") }.associateWith { vars["~real~$it"] ?: vars.getValue(it) })
        }
        analysisStep("character names") { resolveDynamicNames(gameId, com.storyanalyser.data.reading.StorySetup.starts(scripts(gameId)) + vars, irStore.readSetup(gameId).words); setActorNames(gameId) }
        analysisStep("character profiles") { applyProfiles(gameId, collectProfiles(gameId, vars)) }
        val chars = dao.speakerCounts(gameId).map { CharacterInfo(it.charKey, it.name, it.lineCount, it.isDynamic) }
        val game = dao.game(gameId)!!
        val protagonist = if (game.protagonistUserSet) game.protagonistKey else ProtagonistGuesser.guess(engine, chars)
        dao.updateGame(game.copy(protagonistKey = protagonist))
        analysisStep("relationships") { applyStoryNotes(gameId) }
        analysisStep("adult notes") {
            // the text changed (an update of the game): what was found points at other lines now
            com.storyanalyser.data.reading.AdultNotes.fromJson(irStore.readAdultNotes(gameId))?.let { n ->
                val r = com.storyanalyser.data.reading.StoryReader(db, irStore, com.storyanalyser.data.reading.ModelPool(emptyList()))
                if (r.textHash(r.transcript(gameId, r.cast(gameId).first)) != n.hash) irStore.writeAdultNotes(gameId, null)
            }
        }
        val adult = analysisStep("adult scenes") { findAdultSpans(gameId) }
        analysisStep("adult scene kinds") { adult?.let { irStore.writeAdultScenes(gameId, classifyAdultScenes(gameId, protagonist, it.spans, it.genders)) } }
    }

    /**
     * Sex scenes: the timeline is read once in story order (words, pictures, label names, replay
     * sections, adult-content switches), then each found scene is classified from its lines and the
     * cast (who is in it, their gender, family and partners).
     */
    private class AdultPass(val spans: List<com.storyanalyser.domain.AdultSpan>, val genders: Map<String, Int>, val finder: com.storyanalyser.domain.AdultSceneFinder)

    /**
     * Finds the adult scenes again (after the picture check has rated more pictures), keeping the
     * rest of the analysis as it is.
     */
    suspend fun refreshAdultScenes(gameId: Long) {
        val game = dao.game(gameId) ?: return
        val pass = findAdultSpans(gameId)
        irStore.writeAdultScenes(gameId, classifyAdultScenes(gameId, game.protagonistKey, pass.spans, pass.genders))
    }

    private suspend fun findAdultSpans(gameId: Long): AdultPass {
        val finder = com.storyanalyser.domain.AdultSceneFinder()
        finder.prose = dao.game(gameId)?.engine == com.storyanalyser.core.model.Engine.BOOK.name
        finder.pictureScores(irStore.readPictureScores(gameId))
        // replay sections: labels that end one
        var from = 0L
        while (true) {
            val chunk = dao.timelineChunk(gameId, from, listOf(TimelineKind.CODE.ordinal), 5000)
            if (chunk.isEmpty()) break
            chunk.forEach { t -> if (com.storyanalyser.domain.Lewd.replayEnd.containsMatchIn(t.text)) t.label?.let(finder::replayLabel) }
            from = chunk.last().seq + 1
        }
        // the game's replay gallery: quoted names next to Replay(...) that are labels
        for (f in dao.fingerprints(gameId)) {
            val script = runCatching { irStore.read(f.irFile) }.getOrNull() ?: continue
            script.replayRefs.forEach(finder::replayStart)
        }
        val names = dao.speakerCounts(gameId).associate { it.charKey to it.name }
        val genders = com.storyanalyser.domain.AdultClassifier.GenderVotes(names)
        val kinds = listOf(TimelineKind.LABEL, TimelineKind.SAY, TimelineKind.NARRATION, TimelineKind.SCENE, TimelineKind.SHOW, TimelineKind.MENU, TimelineKind.IF, TimelineKind.BRANCH, TimelineKind.CODE).map { it.ordinal }
        from = 0L
        while (true) {
            coroutineContext.ensureActive()
            val chunk = dao.timelineChunk(gameId, from, kinds, 5000)
            if (chunk.isEmpty()) break
            // weighing the words of the lines is most of the work: a chunk's lines are shared out among the cores
            val weights = if (finder.prose) null else inParallel(chunk.chunked(250)) { part -> part.map { if (it.kind == TimelineKind.SAY.ordinal || it.kind == TimelineKind.NARRATION.ordinal) com.storyanalyser.domain.Lewd.lineWeight(it.text) else 0f } }.flatten()
            for ((at, t) in chunk.withIndex()) {
                val kind = TimelineKind.entries[t.kind]
                val image = if (kind == TimelineKind.SCENE || kind == TimelineKind.SHOW) {
                    t.attrs?.takeIf { it.startsWith("img=") }?.removePrefix("img=")?.substringBefore(';') ?: t.text
                } else null
                finder.feed(com.storyanalyser.domain.SceneRow(t.seq, kind, t.text, t.speakerKey, t.label, image, t.endSeq, weights?.get(at)))
                if (kind == TimelineKind.SAY || kind == TimelineKind.NARRATION) genders.line(t.text)
            }
            from = chunk.last().seq + 1
        }
        val first = finder.spans()
        // flashbacks and replays of a scene's pictures elsewhere
        val spans = if (finder.reusePictures(first) > 0) finder.spans() else first
        return AdultPass(spans, genders.result(), finder)
    }

    private suspend fun classifyAdultScenes(gameId: Long, protagonist: String?, spans: List<com.storyanalyser.domain.AdultSpan>, pronounGender: Map<String, Int>): List<AdultScene> {
        val names = dao.speakerCounts(gameId).associate { it.charKey to it.name }
        val genders = com.storyanalyser.domain.AdultClassifier.GenderVotes(names)
        val rels = dao.relationshipsOf(gameId)
        rels.forEach { genders.label(it.fromKey, it.label) }
        val family = rels.filter { com.storyanalyser.domain.RelationType.guessAll(it.label).contains(com.storyanalyser.domain.RelationType.FAMILY) || it.type == "family" }
            .map { setOf(it.fromKey, it.toKey) }.toSet()
        val partners = rels.filter { (it.toKey == protagonist || it.fromKey == protagonist) && (it.type == "romance" || com.storyanalyser.domain.RelationType.guessAll(it.label).contains(com.storyanalyser.domain.RelationType.ROMANCE)) }
            .map { if (it.fromKey == protagonist) it.toKey else it.fromKey }.toSet()
        val gender = genders.result().toMutableMap()
        pronounGender.forEach { (k, g) -> if (g != 0 && (gender[k] ?: 0) == 0) gender[k] = g }
        // the protagonist of these games is a man unless the story says otherwise
        if (protagonist != null && gender[protagonist] == null) gender[protagonist] = -1
        val cast = com.storyanalyser.domain.CastInfo(names, gender, protagonist, family, partners)
        val lineKinds = listOf(TimelineKind.SAY.ordinal, TimelineKind.NARRATION.ordinal)
        return inParallel(spans) { span ->
            val rows = dao.timelineChunk(gameId, span.start, lineKinds, (span.end - span.start + 1).toInt().coerceIn(1, 2000)).takeWhile { it.seq <= span.end }
            if (rows.isEmpty()) return@inParallel null
            val c = com.storyanalyser.domain.AdultClassifier.classify(rows.map { com.storyanalyser.domain.SpanLine(it.speakerKey, it.text) }, cast)
            AdultScene(span.start, span.end, span.score, span.certain, span.signals, c.categories.map { it.key }.toSet(), c.participants, rows.size)
        }.filterNotNull()
    }

    /** [work] on every item, on several cores at once; the results are in the order of the items. */
    private suspend fun <T, R> inParallel(items: List<T>, work: suspend (T) -> R): List<R> = coroutineScope {
        val gate = kotlinx.coroutines.sync.Semaphore((Runtime.getRuntime().availableProcessors() - 1).coerceIn(2, 6))
        items.map { x -> async(Dispatchers.Default) { gate.acquire(); try { work(x) } finally { gate.release() } } }.awaitAll()
    }

    private suspend fun analysisStepTimed(name: String, block: suspend () -> Unit) {
        val t0 = System.nanoTime(); block(); stepTimes += name to (System.nanoTime() - t0) / 1_000_000
    }

    /** How long each analysis step took (ms), for finding slow steps. */
    val stepTimes = java.util.Collections.synchronizedList(ArrayList<Pair<String, Long>>())

    /** Analysis warnings of the current scan ("relationships: ..."), reported with the outcome. */
    private val analysisWarnings = java.util.Collections.synchronizedList(ArrayList<String>())

    @Volatile private var analysing: Long? = null

    /** Tells the import screen which analysis step is running. */
    private var stepProgress: (String) -> Unit = {}

    private suspend fun <T> analysisStep(name: String, block: suspend () -> T): T? = try {
        stepProgress(name)
        val t0 = System.nanoTime()
        block().also { stepTimes += name to (System.nanoTime() - t0) / 1_000_000 }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (t: Throwable) {
        android.util.Log.w(TAG, "analysis step '$name' failed", t)
        analysing?.let { problem(it, "Analysis", name, Problems.Kind.UNREAD, "This step failed", t) }
        analysisWarnings += "Could not analyse $name: ${t.javaClass.simpleName}: ${t.message ?: t.cause?.message ?: ""}"
        null
    }

    /**
     * Content patches (`incest_patch.rpyc`, `*patch*.rpy`): returns the flag names the patch switches
     * on (`set_special(True)` → `special`), "" if none could be read, null when there is no patch file.
     */
    private fun detectPatch(gameId: Long): String? {
        val irFiles = dao.fingerprints(gameId).associate { it.path to it.irFile }
        val patchFiles = irFiles.keys.filter { PatchFlags.isPatchFile(it) }
        if (patchFiles.isEmpty()) return null
        val code = ArrayList<String>()
        for (path in patchFiles) {
            val script = irFiles[path]?.let { runCatching { irStore.read(it) }.getOrNull() } ?: continue
            com.storyanalyser.core.model.StoryNodes.walk(script.nodes) { if (it is com.storyanalyser.core.model.PythonNode) code += it.source }
        }
        return PatchFlags.tokensFromCode(code).sorted().joinToString(",")
    }

    /**
     * String values the story assigns (`$ av_name = "Aven"`), last value in play order, following
     * only the branches the patch state allows. Also counts patch-gated conditions.
     */
    private suspend fun scanVariables(gameId: Long): Map<String, String> {
        val game = dao.game(gameId) ?: return emptyMap()
        val filter = PatchBranchFilter(game.patch())
        val vars = HashMap<String, String>()
        val assign = Regex("""^\s*\$?\s*([A-Za-z_][\w.]*)\s*=\s*(?:_\()?\s*(["'])(.*?)\2\s*\)?\s*$""")
        val kinds = listOf(TimelineKind.CODE.ordinal, TimelineKind.IF.ordinal, TimelineKind.BRANCH.ordinal)
        var from = 0L
        while (true) {
            coroutineContext.ensureActive()
            val chunk = dao.timelineChunk(gameId, from, kinds, 5000)
            if (chunk.isEmpty()) break
            for (t in chunk) {
                val kind = TimelineKind.entries[t.kind]
                if (filter.skip(t.seq, kind, t.text, t.endSeq) || kind != TimelineKind.CODE) continue
                for (stmt in t.text.split(';', '\n')) {
                    // `name = renpy.input("...", default="Jack")`: the default is the name most players keep
                    Regex("""^\s*([A-Za-z_][\w.]*)\s*=\s*renpy\.input\(.*?default\s*=\s*(["'])(.*?)\2""").find(stmt)?.let { im ->
                        im.groupValues[3].takeIf { it.isNotBlank() && it.length <= 40 }?.let { v ->
                            vars[im.groupValues[1].substringAfterLast('.')] = v; vars["~real~" + im.groupValues[1].substringAfterLast('.')] = v
                        }
                    }
                    val m = assign.matchEntire(stmt) ?: continue
                    val value = m.groupValues[3]
                    if (value.isBlank() || value.length > 40) continue
                    vars[m.groupValues[1].substringAfterLast('.')] = value
                    if (value.trim('?', ' ').isNotEmpty() && !value.equals("unknown", true)) vars["~real~" + m.groupValues[1].substringAfterLast('.')] = value
                }
            }
            from = chunk.last().seq + 1
        }
        dao.updateGame(dao.game(gameId)!!.copy(patchConditions = filter.patchConditions))
        return vars
    }

    /** Jumps to parts of the story that aren't there usually mean that a script is missing or wasn't read. */
    private fun checkLinks(gameId: Long, engine: com.storyanalyser.core.model.Engine) {
        if (engine != com.storyanalyser.core.model.Engine.RENPY) return
        val labels = HashSet<String>(); val wanted = LinkedHashMap<String, String>()
        for (s in scripts(gameId)) com.storyanalyser.core.model.StoryNodes.walk(s.nodes) { n ->
            fun to(t: String, expr: Boolean, line: Int) { if (!expr && !t.startsWith(".") && !t.startsWith("_") && WORD.matches(t)) wanted.putIfAbsent(t, "${s.path}:$line") }
            when (n) {
                is com.storyanalyser.core.model.LabelNode -> labels += n.name
                is com.storyanalyser.core.model.JumpNode -> to(n.target, n.isExpression, n.line)
                is com.storyanalyser.core.model.CallNode -> to(n.target, n.isExpression, n.line)
                else -> Unit
            }
        }
        val lost = wanted.filterKeys { it !in labels }
        // a game in the making points at parts still to come; with a script unread, they may be in that one
        val unread = problems?.list(gameId)?.any { it.kind == Problems.Kind.UNREAD && it.area in setOf(SCRIPT, "Archive", "Folder") } == true
        if (lost.isNotEmpty()) problem(gameId, "Story", null, if (unread) Problems.Kind.PARTLY else Problems.Kind.NOTE, "The story goes to ${lost.size} part${if (lost.size == 1) "" else "s"} that no script holds", detail = lost.entries.take(60).joinToString("\n") { "${it.key}  from ${it.value}" })
    }

    /** What kinds of files a game without dialogue has: enough to see where its text may be. */
    private fun filesSeen(fs: VirtualFileSystem): String = runCatching {
        val all = fs.entries().toList()
        all.groupBy { it.path.substringAfterLast('/').substringAfterLast('.', "none").lowercase() }.entries.sortedByDescending { it.value.size }.take(30).joinToString("\n") { (x, l) -> "$x: ${l.size} files, for example ${l.maxBy { it.size }.path} (${l.maxOf { it.size }} bytes)" }
    }.getOrDefault("")

    /**
     * Links every scene / show / picture row to the image file it displays (`img=<path>` in the
     * row's attrs; `;sprite` for character sprites, which the reader leaves out).
     */
    private suspend fun resolvePictures(gameId: Long) {
        val resolver = com.storyanalyser.data.CgResolver(dao.assetPaths(gameId), dao.imagesOf(gameId).map { it.name to it.assetPath })
        val chars = dao.charactersOf(gameId)
        val spriteTags = (chars.mapNotNull { it.imageTag?.lowercase() } + chars.map { it.charKey.lowercase() }.filter { ':' !in it && it.length >= 2 } + "side").toSet()
        val kinds = listOf(TimelineKind.SCENE.ordinal, TimelineKind.SHOW.ordinal, TimelineKind.CODE.ordinal)
        val pyShow = Regex("""renpy\.show\(\s*["']([^"']+)["']""")
        val updates = ArrayList<Pair<Long, String?>>()
        val animIds = LinkedHashMap<List<String>, Int>()
        val cues = HashMap<Long, com.storyanalyser.core.model.PictureCue>()
        val absent = LinkedHashMap<String, Int>()
        var from = 0L
        while (true) {
            coroutineContext.ensureActive()
            val chunk = dao.timelineChunk(gameId, from, kinds, 5000)
            if (chunk.isEmpty()) break
            for (t in chunk) {
                val (text, cue) = if (t.kind == TimelineKind.CODE.ordinal) (pyShow.find(t.text)?.groupValues?.get(1) ?: continue) to null
                    else com.storyanalyser.core.model.PictureCue.split(t.text)
                if (cue != null) cues[t.seq] = cue
                if (cue != null && cue.op != com.storyanalyser.core.model.PictureCue.Op.SHOW) continue
                val isShow = t.kind != TimelineKind.SCENE.ordinal
                val media = resolver.resolveMedia(text, isShow)
                if (media == null && t.kind != TimelineKind.CODE.ordinal && text.isNotBlank() && !PLAIN.containsMatchIn(text.trim())) absent.merge(text.trim().take(120), 1, Int::plus)
                val first = text.trim().substringBefore(' ').lowercase()
                val sprite = isShow && !text.startsWith("picture ") && !text.startsWith("movie ") && first in spriteTags
                // an animation of 4+ frames plays in the reader; 2-3 frames are blinks / idle loops
                val anim = media?.frames?.takeIf { !sprite && it.size >= 4 }?.let { fr -> animIds.getOrPut(fr) { animIds.size } }
                updates += t.seq to media?.let { m -> "img=${m.asset}" + (m.poster?.let { ";poster=$it" } ?: "") + (anim?.let { ";anim=$it;frames=${m.frames!!.size}" } ?: "") + if (sprite) ";sprite" else "" }
            }
            from = chunk.last().seq + 1
        }
        if (absent.isNotEmpty()) problem(gameId, "Story", null, Problems.Kind.NOTE, "${absent.size} picture names of the story match no file (some are colours or effects)",
            detail = absent.entries.sortedByDescending { it.value }.take(60).joinToString("\n") { "${it.key}  x${it.value}" })
        // Ren'Py side images: a speaker's portrait for the expression of each line (`e happy "Hi"` → `side e happy`)
        val tagOf = chars.associate { it.charKey to (it.imageTag ?: it.charKey.substringAfterLast(':')) }
        val faceCache = HashMap<String, String?>()
        val sayKinds = listOf(TimelineKind.SAY.ordinal)
        from = 0L
        while (true) {
            coroutineContext.ensureActive()
            val chunk = dao.timelineChunk(gameId, from, sayKinds, 5000)
            if (chunk.isEmpty()) break
            for (t in chunk) {
                val tag = t.speakerKey?.let { tagOf[it] } ?: continue
                val attrs = t.attrs?.substringBefore(";face=")?.trim().orEmpty()
                val key = "$tag|$attrs"
                val face = faceCache.getOrPut(key) {
                    val names = if (attrs.isEmpty()) listOf("side $tag") else listOf("side $tag $attrs", "side $tag")
                    names.firstNotNullOfOrNull { n -> resolver.resolve(n, true)?.takeIf { !com.storyanalyser.data.CgResolver.VIDEO.containsMatchIn(it) } }
                }
                if (face != null) updates += t.seq to (attrs + ";face=" + face)
            }
            from = chunk.last().seq + 1
        }
        if (cues.isNotEmpty()) composeStages(gameId, cues, updates)
        placeUnshownMedia(gameId, updates, animIds.keys)
        db.runInTransaction { updates.forEach { (seq, a) -> if (a != null) dao.setTimelineAttrs(gameId, seq, a) } }
        irStore.writeAnimations(gameId, animIds.keys.toList())
        // a character without a picture gets their default side image
        for ((key, tag) in tagOf) {
            val face = resolver.resolve("side $tag", false)?.takeIf { !com.storyanalyser.data.CgResolver.VIDEO.containsMatchIn(it) }
                ?: faceCache.entries.filter { it.key.startsWith("$tag|") && it.value != null }.minByOrNull { it.key.length }?.value
            face?.let { dao.setAvatarIfMissing(gameId, key, it) }
        }
    }

    /**
     * Games that build a screen from numbered picture slots (RPG Maker: a body in one slot, the face
     * and eyes in others) are replayed in story order, so each moment shows the whole screen:
     * `;stage=W,H|layer|layer` on the row (layer = `origin,x,y,scaleX,scaleY,opacity,blend,asset`).
     * Picture changes with no line in between are one moment: only the last of them is shown
     * (the others get `;hide`). The stage starts empty at each map event page.
     */
    private suspend fun composeStages(gameId: Long, cues: Map<Long, com.storyanalyser.core.model.PictureCue>, updates: MutableList<Pair<Long, String?>>) {
        data class Layer(val asset: String, val origin: Int, val x: Double, val y: Double, val sx: Double, val sy: Double, val a: Int, val b: Int)
        fun n(d: Double) = if (d == Math.floor(d)) d.toLong().toString() else "%.1f".format(java.util.Locale.ROOT, d)
        val attrs = HashMap<Long, String?>(updates.size * 2).apply { updates.forEach { (k, v) -> put(k, v) } }
        val stage = java.util.TreeMap<Int, Layer>()
        val out = HashMap<Long, String?>()
        var pending: Long? = null
        var pendingErase = false // the moment waiting for a line came from taking a picture away
        fun hide(p: Long) { out[p] = (out[p] ?: attrs[p])?.let { if (";hide" in it) it else "$it;hide" } }
        val boundary = listOf(TimelineKind.LABEL, TimelineKind.SAY, TimelineKind.NARRATION, TimelineKind.MENU).map { it.ordinal }
        val kinds = boundary + TimelineKind.SHOW.ordinal
        var from = 0L
        while (true) {
            coroutineContext.ensureActive()
            val chunk = dao.timelineChunk(gameId, from, kinds, 5000)
            if (chunk.isEmpty()) break
            for (t in chunk) {
                if (t.kind != TimelineKind.SHOW.ordinal) {
                    pending = null; pendingErase = false
                    if (t.kind == TimelineKind.LABEL.ordinal) {
                        val name = t.label ?: t.text
                        if (name.startsWith("map:") && "/ev:" in name || name.startsWith("troop:")) stage.clear()
                    }
                    continue
                }
                val cue = cues[t.seq] ?: continue
                val prev = stage[cue.slot]
                when (cue.op) {
                    com.storyanalyser.core.model.PictureCue.Op.SHOW -> {
                        val asset = attrs[t.seq]?.takeIf { it.startsWith("img=") }?.removePrefix("img=")?.substringBefore(';')
                        if (asset == null || com.storyanalyser.data.CgResolver.VIDEO.containsMatchIn(asset)) { stage.remove(cue.slot); continue }
                        stage[cue.slot] = Layer(asset, cue.origin ?: 0, cue.x ?: prev?.x ?: 0.0, cue.y ?: prev?.y ?: 0.0, cue.scaleX ?: 100.0, cue.scaleY ?: 100.0, cue.opacity ?: 255, cue.blend ?: 0)
                    }
                    com.storyanalyser.core.model.PictureCue.Op.MOVE -> {
                        if (prev == null) continue
                        stage[cue.slot] = prev.copy(origin = cue.origin ?: prev.origin, x = cue.x ?: prev.x, y = cue.y ?: prev.y, sx = cue.scaleX ?: prev.sx, sy = cue.scaleY ?: prev.sy, a = cue.opacity ?: prev.a, b = cue.blend ?: prev.b)
                        if (stage[cue.slot] == prev) continue
                    }
                    com.storyanalyser.core.model.PictureCue.Op.ERASE -> {
                        if (stage.remove(cue.slot) == null) continue
                    }
                }
                // what this moment looks like; an erase that empties the screen shows nothing
                val visible = stage.values.filter { it.a > 0 }.takeLast(12)
                // a screen left over while pictures are being taken away isn't a moment of its own
                if (pendingErase) { pending?.let(::hide); pending = null; pendingErase = false }
                if (visible.isEmpty()) continue
                if (cue.op == com.storyanalyser.core.model.PictureCue.Op.ERASE && pending != null) continue
                pending?.let(::hide)
                val layers = visible.joinToString("|") { l -> listOf(l.origin.toString(), n(l.x), n(l.y), n(l.sx), n(l.sy), l.a.toString(), l.b.toString(), l.asset).joinToString(",") }
                out[t.seq] = "img=${visible.first().asset};stage=${cue.screenW},${cue.screenH}|$layers"
                pending = t.seq
                pendingErase = cue.op == com.storyanalyser.core.model.PictureCue.Op.ERASE
            }
            from = chunk.last().seq + 1
        }
        if (out.isEmpty()) return
        updates.removeAll { it.first in out }
        out.forEach { (k, v) -> updates += k to v }
    }

    /**
     * Pictures the scripts never name in a way we can follow (shown from screens, built names, python)
     * still belong to the story: each one that sits in a folder with pictures the story does show is
     * placed after the shown picture whose file name it shares the most with (`ch5_evening_029` next
     * to `ch5_evening_029d`), as `;more=a|b` on that row. UI art (buttons, hover/idle states,
     * thumbnails, icons) is left out.
     */
    private fun placeUnshownMedia(gameId: Long, updates: MutableList<Pair<Long, String?>>, anims: Collection<List<String>>) {
        val media = dao.assetPaths(gameId).filter { com.storyanalyser.data.CgResolver.MEDIA.containsMatchIn(it.lowercase()) }
        val used = HashSet<String>()
        val firstSeq = HashMap<String, Long>()
        for ((seq, a) in updates) {
            val attrs = a ?: continue
            for (part in attrs.split(';')) {
                val v = part.substringAfter('=', "")
                when {
                    part.startsWith("img=") -> { used += v; firstSeq.putIfAbsent(v, seq) }
                    part.startsWith("poster=") || part.startsWith("face=") -> used += v
                    part.startsWith("stage=") -> v.split('|').drop(1).forEach { l -> l.split(',', limit = 8).getOrNull(7)?.let { used += it } }
                }
            }
        }
        anims.forEach { used += it }
        val ui = Regex("""(?i)(^|[_\-/ ])(idle|hover|hovered|insensitive|selected|button|btn|thumb|thumbnail|icon|locked|unlocked|ground|frame|bar|slider|overlay|mask|logo|cursor|ach|achievement)s?([_\-. 0-9]|$)""")
        val uiDir = Regex("""(?i)/(gui|ui|buttons?|icons?|thumbnails?|achievements?|fonts?|menus?|screens?|phone|pc|gallery)(/|$)""")
        val byFolder = used.filter { it in firstSeq }.groupBy { it.substringBeforeLast('/') }
        val shownCount = byFolder.mapValues { it.value.size }
        val totalCount = media.groupingBy { it.substringBeforeLast('/') }.eachCount()
        val extra = HashMap<Long, MutableList<String>>()
        val gallery = java.util.TreeMap<String, MutableList<String>>()
        val galleryUiDir = Regex("""(?i)/(gui|ui|buttons?|icons?|thumbnails?|achievements?|ach|fonts?|wipes?|transitions?)(/|$)""")
        fun base(p: String) = p.substringAfterLast('/').substringBeforeLast('.').lowercase()
        for (m in media) {
            if (m in used) continue
            val folder = m.substringBeforeLast('/')
            if (ui.containsMatchIn(base(m))) continue
            // not placed in the story: kept for the gallery (art, bonus renders, phone pictures)
            fun toGallery() { if (!galleryUiDir.containsMatchIn("/" + folder)) gallery.getOrPut(folder) { ArrayList() } += m }
            if (uiDir.containsMatchIn(folder.substringAfter("images", folder))) { toGallery(); continue }
            val peers = byFolder[folder] ?: run { toGallery(); null } ?: continue
            // only folders that are mostly story pictures
            if ((shownCount[folder] ?: 0) * 2 < (totalCount[folder] ?: 1)) { toGallery(); continue }
            val b = base(m)
            var best: String? = null; var bestLen = 0
            for (p in peers) {
                val pb = base(p)
                var k = 0
                while (k < b.length && k < pb.length && b[k] == pb[k]) k++
                if (k > bestLen) { bestLen = k; best = p }
            }
            if (best == null || bestLen < 4 || bestLen * 10 < b.length * 6) { toGallery(); continue }
            extra.getOrPut(firstSeq.getValue(best)) { ArrayList() } += m
        }
        // folders of one picture are put together, not dropped
        val singles = gallery.filterValues { it.size < 2 }.values.flatten()
        val kept = java.util.TreeMap(gallery.filterValues { it.size >= 2 }.mapValues { it.value.sorted() })
        if (singles.isNotEmpty()) kept["Other pictures"] = (kept["Other pictures"].orEmpty() + singles).sorted()
        irStore.writeGallery(gameId, kept)
        if (extra.isEmpty()) return
        val index = HashMap<Long, Int>()
        updates.forEachIndexed { i, (seq, _) -> index.putIfAbsent(seq, i) }
        for ((seq, list) in extra) {
            val i = index[seq] ?: continue
            val (s0, a0) = updates[i]
            updates[i] = s0 to (a0 + ";more=" + list.sorted().take(300).joinToString("|"))
        }
    }

    /**
     * Marks `if` blocks that are not story branches with `auto=<branch>` so the reader follows them
     * silently: blocks with no dialogue in any branch, and (Ren'Py) conditions that read nothing the
     * story sets — replay mode, supporter / platform checks, GUI state, label parameters.
     */
    private suspend fun classifyBranches(gameId: Long, engine: com.storyanalyser.core.model.Engine) {
        val code = TimelineKind.CODE.ordinal
        // 1. Variables the story itself sets while it plays.
        val storyVars = HashSet<String>()
        var from = 0L
        while (true) {
            coroutineContext.ensureActive()
            val chunk = dao.timelineChunk(gameId, from, listOf(code), 5000)
            if (chunk.isEmpty()) break
            for (t in chunk) StoryBranches.assignedNames(t.text).forEach { storyVars += it; storyVars += it.substringAfterLast('.') }
            from = chunk.last().seq + 1
        }
        // 2. Walk IF / BRANCH / content rows, keeping the open blocks on a stack.
        class Branch(val cond: String, val end: Long, var content: Int = 0, var pictures: Int = 0)
        class Open(val seq: Long, val end: Long, val branches: MutableList<Branch> = ArrayList())
        val stack = ArrayList<Open>()
        val updates = ArrayList<Pair<Long, String>>()
        fun close(o: Open) {
            if (o.branches.isEmpty()) return
            val conds = o.branches.map { it.cond }
            val hasContent = o.branches.any { it.content > 0 }
            val story = engine != com.storyanalyser.core.model.Engine.RENPY || conds.any { it != "else" && StoryBranches.isStory(it, storyVars) }
            if (!hasContent || !story) {
                val pick = if (!hasContent) 0 else StoryBranches.defaultPick(conds)
                // image-only alternatives (outfits, story-state variants): the reader shows them all
                val variants = !hasContent && o.branches.count { it.pictures > 0 } >= 2
                updates += o.seq to "auto=$pick" + if (variants) ";variants" else ""
            }
        }
        val kinds = listOf(TimelineKind.IF, TimelineKind.BRANCH, TimelineKind.SAY, TimelineKind.NARRATION, TimelineKind.MENU,
            TimelineKind.SCENE, TimelineKind.SHOW).map { it.ordinal }
        from = 0L
        while (true) {
            coroutineContext.ensureActive()
            val chunk = dao.timelineChunk(gameId, from, kinds, 5000)
            if (chunk.isEmpty()) break
            for (t in chunk) {
                while (stack.isNotEmpty() && t.seq >= stack.last().end) close(stack.removeAt(stack.lastIndex))
                when (TimelineKind.entries[t.kind]) {
                    TimelineKind.IF -> t.endSeq?.let { stack += Open(t.seq, it) }
                    TimelineKind.BRANCH -> {
                        val top = stack.lastOrNull()
                        if (top != null && !t.text.startsWith("while ") && t.endSeq != null && top.branches.none { it.end > t.seq }) top.branches += Branch(t.text, t.endSeq!!)
                    }
                    TimelineKind.SCENE, TimelineKind.SHOW -> if (t.attrs?.startsWith("img=") == true && t.attrs?.contains(";sprite") != true && t.attrs?.contains(";hide") != true) {
                        for (o in stack) o.branches.lastOrNull { t.seq < it.end }?.let { it.pictures++ }
                    }
                    else -> for (o in stack) o.branches.lastOrNull { t.seq < it.end }?.let { it.content++ }
                }
            }
            from = chunk.last().seq + 1
        }
        while (stack.isNotEmpty()) close(stack.removeAt(stack.lastIndex))
        db.runInTransaction { updates.forEach { (seq, a) -> dao.setTimelineAttrs(gameId, seq, a) } }
    }

    /** A profile collected from the game's data, merged per subject. */
    private class Profile(val name: String, var category: String?, val texts: LinkedHashSet<String> = LinkedHashSet(), var image: String? = null, var characterId: String? = null)

    /**
     * Walks every script's IR for [ProfileNode]s (codex / encyclopedia / bio entries), following only
     * the branches the content-patch state allows, and merges entries and their updates per subject.
     */
    private suspend fun collectProfiles(gameId: Long, vars: Map<String, String>): List<Profile> {
        val patch = dao.game(gameId)?.patch()
        val interp = Regex("""\[([A-Za-z_][\w.]*)(?:![a-z]+)?\]""")
        fun text(raw: String) = RenPyTextTags.strip(interp.replace(raw) { m -> m.groupValues[1].substringAfterLast('.').let { vars["~real~$it"] ?: vars[it] } ?: m.value }).trim()
        val byKey = LinkedHashMap<String, Profile>()
        val byVar = HashMap<String, String>()
        fun walk(nodes: List<com.storyanalyser.core.model.StoryNode>) {
            for (n in nodes) {
                when (n) {
                    is com.storyanalyser.core.model.IfNode -> {
                        val pick = patch?.pick(n.branches.map { it.condition ?: "else" })
                        if (pick == null) n.branches.forEach { walk(it.body) } else n.branches.getOrNull(pick)?.let { walk(it.body) }
                    }
                    is com.storyanalyser.core.model.ProfileNode -> {
                        if (n.guard != null && patch?.eval(n.guard!!) == false) continue
                        // updates go to the entry held in the variable, even when they rename it
                        val subject = n.targetVar?.let { byVar[it] } ?: n.name?.let(::text) ?: continue
                        if (subject.isBlank() || subject.length > 60) continue
                        n.assignedTo?.let { byVar[it] = subject }
                        val p = byKey.getOrPut(subject.lowercase()) { Profile(subject, n.category?.let(::text)) }
                        if (p.category == null) p.category = n.category?.let(::text)
                        n.texts.map(::text).filter { it.isNotBlank() }.forEach { p.texts += it }
                        if (n.image != null) p.image = n.image
                        if (n.characterId != null) p.characterId = n.characterId
                    }
                    else -> com.storyanalyser.core.model.StoryNodes.children(n)?.let(::walk)
                }
            }
        }
        for (f in dao.fingerprints(gameId).sortedBy { it.path }) {
            coroutineContext.ensureActive()
            val script = runCatching { irStore.read(f.irFile) }.getOrNull() ?: continue
            walk(script.nodes)
        }
        return byKey.values.toList()
    }

    /**
     * Ties profiles to characters: by name ("Calista Szuzume" → Calista), or creates a character for
     * a person the game only describes. Stores the text as the character's profile and the entry's
     * picture as a fallback avatar. Returns (character key, profile text) pairs for the guesser.
     */
    private fun applyProfiles(gameId: Long, profiles: List<Profile>): List<Pair<String, String>> {
        if (profiles.isEmpty()) return emptyList()
        val chars = dao.charactersOf(gameId)
        val out = ArrayList<Pair<String, String>>()
        db.runInTransaction {
            for (p in profiles) {
                val people = p.category?.let { PEOPLE.containsMatchIn(it) }
                val key = p.characterId ?: matchCharacter(p.name, chars, strict = people == false) ?: run {
                    // Someone only the codex knows about: add them if the entry is clearly about a person.
                    if (!looksLikePerson(p, people)) return@run null
                    val k = "codex:" + p.name
                    dao.insertCharacterIfMissing(CharacterEntity(gameId, k, p.name))
                    k
                } ?: continue
                val text = p.texts.joinToString("\n\n")
                dao.setProfile(gameId, key, text)
                p.image?.let { img -> dao.assetPaths(gameId).firstOrNull { it.equals(img, true) || it.endsWith("/$img", true) || it.endsWith(img.substringAfter("images/"), true) }?.let { dao.setAvatarIfMissing(gameId, key, it) } }
                out += key to text
            }
        }
        return out
    }

    /**
     * A new character is only created for an entry that is plainly about one person: filed under a
     * people section, or (with no section) a name-like title whose text talks about him/her.
     */
    private fun looksLikePerson(p: Profile, people: Boolean?): Boolean {
        val name = p.name.trim()
        val words = name.split(Regex("""\s+"""))
        val nameLike = words.size in 1..4 && words.all { w -> w.first().isUpperCase() && w.none { it.isDigit() || it == '#' } } &&
            name.lowercase() !in SECTION_WORDS && !name.endsWith("s", ignoreCase = false).let { plural -> plural && words.size == 1 && name.lowercase().removeSuffix("s") in SECTION_WORDS }
        if (!nameLike) return false
        if (people == true) return true
        if (people == false) return false
        val text = p.texts.joinToString(" ")
        return SINGULAR_PRONOUNS.containsMatchIn(text) && !text.contains(Regex("""\b(species|race|faction|organi[sz]ation|ship|vessel|planet|city|company)\b""", RegexOption.IGNORE_CASE))
    }

    private fun matchCharacter(entryName: String, chars: List<CharacterEntity>, strict: Boolean): String? {
        val full = entryName.trim().lowercase()
        chars.firstOrNull { it.displayName.lowercase() == full }?.let { return it.charKey }
        if (strict) return null
        val entryTokens = tokens(entryName)
        if (entryTokens.isEmpty()) return null
        val cands = chars.filter { c ->
            val t = tokens(c.displayName)
            t.isNotEmpty() && t.none { it in GENERIC_NAMES } && entryTokens.containsAll(t)
        }
        return cands.maxWithOrNull(compareBy({ tokens(it.displayName).size }, { it.lineCount }))?.charKey
    }

    private fun tokens(name: String): List<String> = name.lowercase().split(Regex("""[^\p{L}\p{N}'’]+"""))
        .filter { it.length >= 2 && it !in HONORIFICS }

    /** `Character("woman_name", dynamic=True)` / `Character("[p_name]")` → the name the story gives them. */
    private fun resolveDynamicNames(gameId: Long, found: Map<String, String>, own: Map<String, String> = emptyMap()) {
        val vars = found + own + own.mapKeys { "~real~" + it.key }
        if (vars.isEmpty()) return
        val updates = ArrayList<Pair<String, String>>()
        for (c in dao.charactersOf(gameId)) {
            if (!c.isDynamic) continue
            val expr = c.name.trim()
            val ident = Regex("""^\[?\s*([A-Za-z_][\w.]*)(?:![a-z]+)?\s*\]?$""").matchEntire(expr)?.groupValues?.get(1)?.substringAfterLast('.')
            val resolved = if (ident != null) {
                vars["~real~$ident"] ?: vars[ident]
            } else if ('[' in expr) {
                com.storyanalyser.data.reading.StorySetup.SLOT.replace(expr) { m -> m.groupValues[1].substringAfterLast('.').let { vars["~real~$it"] ?: vars[it] } ?: m.value }
                    .takeIf { !it.contains('[') }
            } else null
            val clean = resolved?.let { RenPyTextTags.strip(it) }?.trim()
            if (!clean.isNullOrEmpty() && clean != c.name) updates += c.charKey to clean
        }
        if (updates.isNotEmpty()) db.runInTransaction { updates.forEach { (k, n) -> dao.setCharacterName(gameId, k, n) } }
    }

    private fun resolveAvatars(gameId: Long) {
        val chars = dao.charactersOf(gameId).filter { it.avatarAsset == null }
        if (chars.isEmpty()) return
        val images = dao.imagesOf(gameId).map { ImageDecl(it.name, it.assetPath?.takeUnless { a -> a.startsWith("@") }?.let { a -> if (a.startsWith(com.storyanalyser.data.CgResolver.ANIM)) a.removePrefix(com.storyanalyser.data.CgResolver.ANIM).substringBefore('*') else a.substringAfterLast('|') }) }
        val assets = dao.assetPaths(gameId)
        val defs = chars.map { CharacterDef(it.charKey, it.name, it.imageTag) }
        val resolved = RenPyAvatarResolver.resolve(defs, images, assets)
        if (resolved.isNotEmpty()) db.runInTransaction { resolved.forEach { (k, a) -> dao.setAvatarIfMissing(gameId, k, a) } }
    }

    /** Picks a representative image: Ren'Py main menu / RPG Maker title screen, else the game icon. */
    private fun chooseCover(paths: List<String>): String? {
        fun score(p: String): Int {
            val l = p.lowercase()
            val name = l.substringAfterLast('/')
            return when {
                "main_menu" in name -> 0
                "/titles1/" in l || "/titles/" in l -> 1
                "title" in name || "cover" in name || "splash" in name -> 2
                "game_menu" in name -> 3
                name.startsWith("window_icon") || name.startsWith("icon") -> 4
                else -> 99
            }
        }
        return paths.filter { com.storyanalyser.core.model.AssetKinds.classify(it) == com.storyanalyser.core.model.AssetKind.IMAGE }.map { it to score(it) }.filter { it.second < 99 }.minWithOrNull(compareBy({ it.second }, { it.first.length }))?.first
    }

    private suspend fun buildTimeline(gameId: Long) {
        val fileIds = dao.fingerprints(gameId).associate { it.path to it.id }
        val irFiles = dao.fingerprints(gameId).associate { it.path to it.irFile }
        val labelMap = HashMap<String, LabelLocation>()
        for (l in dao.labelLocations(gameId)) labelMap.putIfAbsent(l.name, LabelLocation(l.scriptPath, l.path))
        // screens (buttons → labels) from every script, for `call screen`
        val screens = HashMap<String, com.storyanalyser.core.model.ScreenNode>()
        for ((_, ir) in irFiles) {
            val script = runCatching { irStore.read(ir) }.getOrNull() ?: continue
            for (n in script.nodes) if (n is com.storyanalyser.core.model.ScreenNode && n.buttons.isNotEmpty()) screens.putIfAbsent(n.name, n)
        }
        val store = object : ScriptStore {
            override fun screen(name: String) = screens[name]
            override fun scriptPaths() = dao.scriptPaths(gameId)
            override fun entryPoints() = dao.entryPoints(gameId).flatMap { it.split('\n') }.filter { it.isNotBlank() }
            override fun load(path: String) = irFiles[path]?.let { runCatching { irStore.read(it) }.getOrNull() }
            override fun locate(label: String) = labelMap[label]
        }
        val buffer = ArrayList<TimelineEntity>(BATCH)
        val ends = ArrayList<LongArray>()
        fun flush() {
            if (buffer.isEmpty() && ends.isEmpty()) return
            val rows = buffer.toList(); buffer.clear()
            val e = ends.toList(); ends.clear()
            db.runInTransaction {
                if (rows.isNotEmpty()) dao.insertTimeline(rows)
                for (x in e) dao.setTimelineEnd(gameId, x[0], x[1])
            }
        }
        db.runInTransaction { dao.clearTimeline(gameId) }
        val ctx = coroutineContext
        val sink = object : TimelineSink {
            override fun emit(entry: TimelineEntry) {
                buffer += TimelineEntity(
                    gameId, entry.seq, entry.kind.ordinal, entry.depth, entry.text,
                    entry.speakerId ?: entry.speakerName?.let { "name:$it" },
                    entry.scriptPath?.let { fileIds[it] }, entry.ordinal, entry.label, entry.targetSeq,
                    attrs = entry.attributes.takeIf { it.isNotEmpty() }?.joinToString(" "),
                    route = entry.route,
                )
                if (buffer.size >= BATCH) {
                    ctx.ensureActive()
                    flush()
                }
            }
            override fun setEnd(seq: Long, endSeq: Long) {
                // Ends always refer to rows already emitted; flush first so the UPDATE finds them.
                ends += longArrayOf(seq, endSeq)
                if (ends.size >= BATCH) flush()
            }
        }
        FlowEngine(store, sink).run(emptyList())
        flush()
    }

    private fun scripts(gameId: Long): Sequence<com.storyanalyser.core.model.ParsedScript> =
        dao.fingerprints(gameId).asSequence().mapNotNull { f -> runCatching { irStore.read(f.irFile) }.getOrNull() }

    /** Puts the player's words into the names that are made of them ("[mom_name]"). */
    suspend fun applySetup(gameId: Long) = withContext(Dispatchers.IO) {
        setActorNames(gameId)
        val own = irStore.readSetup(gameId).words
        if (own.isEmpty()) return@withContext
        val scripted = scripts(gameId).flatMap { it.characters.asSequence() }.filter { it.isDynamicName && it.name != null }.associate { it.id to it.name!! }
        val updates = dao.charactersOf(gameId).mapNotNull { c ->
            val expr = scripted[c.charKey] ?: return@mapNotNull null
            val slots = com.storyanalyser.data.reading.StorySetup.SLOT.findAll(expr).map { it.groupValues[1].substringAfterLast('.') }.toList().ifEmpty { listOf(expr.trim().substringAfterLast('.')) }
            if (slots.none { it in own }) return@mapNotNull null
            val vars = irStore.readVars(gameId)
            val name = if ('[' in expr) com.storyanalyser.data.reading.StorySetup.SLOT.replace(expr) { m -> vars[m.groupValues[1].substringAfterLast('.')] ?: m.value } else vars[slots.single()] ?: return@mapNotNull null
            c.charKey to RenPyTextTags.strip(name).trim()
        }.filter { it.second.isNotEmpty() }
        if (updates.isNotEmpty()) db.runInTransaction { updates.forEach { (k, n) -> dao.setCharacterName(gameId, k, n) } }
    }

    /** RPG Maker: people carry the names the player gave them, or the game's own again. */
    private fun setActorNames(gameId: Long) {
        val people = dao.charactersOf(gameId).filter { it.charKey.startsWith("actor:") }
        if (people.isEmpty()) return
        val own = irStore.readSetup(gameId).words
        val first = scripts(gameId).flatMap { it.characters.asSequence() }.filter { it.id.startsWith("actor:") && it.name != null }.associate { it.id to it.name!! }
        val updates = people.mapNotNull { c -> (own[c.charKey] ?: first[c.charKey])?.takeIf { it.isNotBlank() && it != c.displayName }?.let { c.charKey to it } }
        if (updates.isNotEmpty()) db.runInTransaction { updates.forEach { (k, n) -> dao.setCharacterName(gameId, k, n) } }
    }

    private fun isRpgMaker(gameId: Long) = dao.game(gameId)?.engine?.startsWith("RPGMAKER") == true

    /** What a save file says about the words of this story: the values by the names of [blanks]. */
    suspend fun readSave(gameId: Long, input: java.io.InputStream): Map<String, String> = withContext(Dispatchers.IO) {
        val bytes = com.storyanalyser.core.io.BoundedInputStream(input, MAX_SAVE).use { it.readBytes() }
        val look = { Problems.look(bytes.size.toLong()) { bytes.inputStream() } }
        try {
            savedWords(gameId, bytes).also { if (it.isEmpty()) problem(gameId, "Save", null, Problems.Kind.NOTE, "The save holds none of the game's names or relationships", detail = look() + "\nLooked for: " + blanks(gameId).joinToString { b -> b.name }) }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) {
            problem(gameId, "Save", null, Problems.Kind.UNREAD, "The save can't be read", e, look()); throw e
        }
    }

    private suspend fun savedWords(gameId: Long, bytes: ByteArray): Map<String, String> {
        return if (isRpgMaker(gameId)) {
            val save = com.storyanalyser.parser.rpgmaker.RmSave.read(bytes)
            val game = dao.game(gameId)!!
            val tables = if (save.variables.isEmpty()) null else runCatching { open(GameSource(game.sourceUri, game.sourceKind, game.displayName)).use { com.storyanalyser.parser.rpgmaker.RmSave.tables(it, tempDir) } }.getOrNull()
            val all = save.actors.mapKeys { "actor:${it.key}" } + save.variables.mapKeys { tables?.key(it.key) ?: "variable #${it.key}" }
            blanks(gameId, all.keys).mapNotNull { b -> all[b.name]?.let { b.name to it } }.toMap()
        } else {
            val all = com.storyanalyser.parser.renpy.RenPySave.texts(bytes.inputStream())
            blanks(gameId).mapNotNull { b ->
                // the game's own variable before one kept for all saves
                (all[b.name] ?: all["persistent.${b.name}"] ?: all.entries.firstOrNull { it.key.substringAfterLast('.') == b.name }?.value)?.let { b.name to it }
            }.toMap()
        }
    }

    /** A save found inside the game's own folder. */
    class SaveFile(val path: String, val title: String, val time: Long)

    /** Saves lying in the game's folder, newest first. */
    suspend fun saveFiles(gameId: Long): List<SaveFile> = withContext(Dispatchers.IO) {
        val game = dao.game(gameId) ?: return@withContext emptyList()
        runCatching {
            open(GameSource(game.sourceUri, game.sourceKind, game.displayName)).use { fs ->
                fs.entries().filter { SAVE.containsMatchIn(it.path.replace('\\', '/')) && it.size in 1..MAX_SAVE }.map { SaveFile(it.path, it.path.replace('\\', '/').substringAfterLast('/').substringBeforeLast('.').removeSuffix("-LT1"), it.lastModified) }.toList()
            }
        }.getOrDefault(emptyList()).sortedByDescending { it.time }.take(6)
    }

    suspend fun readSave(gameId: Long, file: SaveFile): Map<String, String> = withContext(Dispatchers.IO) {
        val game = dao.game(gameId)!!
        val bytes = open(GameSource(game.sourceUri, game.sourceKind, game.displayName)).use { fs -> fs.find(file.path)?.openStream()?.use { com.storyanalyser.core.io.BoundedInputStream(it, MAX_SAVE).readBytes() } } ?: throw java.io.IOException("the file is gone")
        readSave(gameId, bytes.inputStream())
    }

    /** The words of the story the player can choose, with what the game asks and puts there by itself. [also]: RPG Maker words to list as well. */
    suspend fun blanks(gameId: Long, also: Set<String> = emptySet()): List<com.storyanalyser.data.reading.StorySetup.Blank> = withContext(Dispatchers.IO) {
        if (isRpgMaker(gameId)) return@withContext com.storyanalyser.data.reading.StorySetup.actorBlanks(scripts(gameId), also + irStore.readSetup(gameId).words.keys)
        val shown = dao.charactersOf(gameId).associate { it.charKey to it.displayName }
        val names = HashMap<String, String?>()
        scripts(gameId).flatMap { it.characters.asSequence() }.filter { it.isDynamicName && it.name != null }.forEach { c ->
            val expr = c.name!!.trim().trim('[', ']').substringBefore('!')
            if (Regex("[\\w.]+").matches(expr)) names.putIfAbsent(expr.substringAfterLast('.'), shown[c.id])
        }
        val vars = irStore.readVars(gameId)
        fun fill(t: String) = com.storyanalyser.data.reading.StorySetup.SLOT.replace(t) { m -> m.groupValues[1].substringAfterLast('.').let { v -> vars[v] ?: names[v]?.takeIf { '[' !in it } ?: v.removeSuffix("_name").replaceFirstChar(Char::uppercase) } }
        com.storyanalyser.data.reading.StorySetup.blanks(scripts(gameId)).map { b ->
            if (b.name !in names) com.storyanalyser.data.reading.StorySetup.Blank(b.name, fill(b.question), b.default.ifEmpty { vars[b.name].orEmpty() }, b.options, b.uses, b.sample, b.name.endsWith("_name"))
            else com.storyanalyser.data.reading.StorySetup.Blank(b.name, fill(b.question), b.default.ifEmpty { names[b.name]?.takeIf { '[' !in it }.orEmpty() }, b.options, b.uses, b.sample, true)
        }.sortedBy { it.isName }
    }

    /**
     * The character tree as the reading of the story found it ([com.storyanalyser.data.reading.StoryReader]);
     * empty until the story was read. Relationships the user set are never touched.
     */
    suspend fun applyStoryNotes(gameId: Long) = withContext(Dispatchers.IO) {
        val notes = com.storyanalyser.data.reading.StoryNotes.fromJson(irStore.readStoryNotes(gameId))
        val chars = dao.charactersOf(gameId).associateBy { it.charKey }
        val (before, user) = dao.relationshipsOf(gameId).filter { !it.isAuto }.partition { it.evidence == com.storyanalyser.data.reading.StorySetup.MARK }
        val given = before.map { setOf(it.fromKey, it.toKey) to it.type }.toSet()
        val rows = notes?.rows(gameId, user.map { setOf(it.fromKey, it.toKey) }.toSet(), dao.game(gameId)?.protagonistKey) { seq ->
            dao.timelineRow(gameId, seq)?.let { t -> (t.speakerKey?.let { (chars[it]?.displayName ?: it.removePrefix("name:")) + ": " } ?: "") + RenPyTextTags.strip(t.text) }
        }.orEmpty().filter { it.fromKey in chars && it.toKey in chars && (setOf(it.fromKey, it.toKey) to it.type) !in given }
        db.runInTransaction {
            dao.clearAutoRelationships(gameId)
            if (rows.isNotEmpty()) dao.insertRelationships(rows)
        }
    }

    companion object {
        /**
         * Bump when names, relationships, branches or pictures are derived differently: games
         * analysed by an older version are re-analysed (no re-parse) the next time they are opened.
         */
        const val ANALYSIS_VERSION = 20

        /** Games last analysed below this version are re-parsed too (parser output changed). */
        const val REPARSE_BELOW = 20

        /** RPG Maker games are re-parsed below this (picture slots and positions, for whole screens). */
        const val REPARSE_RPGMAKER_BELOW = 11

        /** Books read before this analysis version are read again (chapter titles, nicknames). */
        const val REPARSE_BOOK_BELOW = 16

        /** Codex sections about people (any framework, any game). */
        private val PEOPLE = Regex("""(?i)\b(char\w*|people|persons?|personnel|cast|crew|girls?|women|men|guys|npcs?|contacts?|profiles?|bios?|biograph\w*|family|friends|residents|students|staff|heroines?|heroes|love interests?|companions?|party|team|members?|who'?s who|dramatis)\b""")
        private val SINGULAR_PRONOUNS = Regex("""\b(he|she|his|her|him)\b""", RegexOption.IGNORE_CASE)
        private val SECTION_WORDS = setOf("characters", "character", "people", "ships", "ship", "locations", "location", "places", "organizations",
            "organisations", "factions", "species", "races", "planets", "items", "episodes", "chapters", "story", "lore", "weapons", "technology",
            "history", "glossary", "codex", "notes", "events", "quests", "achievements", "gallery", "scenes", "extras", "credits", "about")
        private val HONORIFICS = setOf("dr", "mr", "mrs", "ms", "miss", "sir", "lady", "lord", "madam", "commander", "captain", "capt", "professor", "prof",
            "officer", "agent", "general", "colonel", "major", "lieutenant", "sergeant", "detective", "nurse", "doctor", "king", "queen", "prince", "princess",
            "aunt", "uncle", "mom", "dad", "the", "de", "von", "van", "of")
        private val GENERIC_NAMES = setOf("woman", "man", "girl", "boy", "guy", "stranger", "voice", "narrator", "unknown", "everyone", "all", "both",
            "mod", "system", "guard", "soldier", "cyborg", "crowd", "someone", "nobody", "player", "you", "me", "computer", "ai")
        private const val TAG = "GameScanner"
        private const val SCRIPT = "Script"
        /** Parts of the log every scan writes anew. */
        private val AGAIN = setOf("Archive", "Folder", "Translation", "Scan", "Import", "Book")
        /** Shown without a picture file: colours and words on the screen. */
        private val PLAIN = Regex("""^(?:text\b|black\b|white\b|blank\b|expression\b|#|Solid\()""", RegexOption.IGNORE_CASE)
        private val WORD = Regex("""[A-Za-z_][\w.]*""")
        /** A save larger than this isn't read. */
        private const val MAX_SAVE = 200L * 1024 * 1024
        /** Ren'Py's game/saves, RPG Maker MV/MZ's save folder, and SaveN files beside older games. */
        private val SAVE = Regex("""(?:^|/)(?:saves/(?:[^/]+\.save|persistent)|save/file\d+\.(?:rpgsave|rmmzsave)|Save\d+\.(?:rvdata2?|rxdata))$""", RegexOption.IGNORE_CASE)
        private const val BATCH = 2000
    }
}

class UnsupportedGameException(message: String) : Exception(message)

/** Strips Ren'Py text tags: `{b}Hi{/b}` → `Hi`, `{{` → `{`. */
internal object RenPyTextTags {
    private val tag = Regex("""(?<!\{)\{[^\{\}]*\}""")
    fun strip(s: String): String = tag.replace(s, "").replace("{{", "{")
}
