package com.storyanalyser.parser.renpy

import com.storyanalyser.core.io.ByteArraySource
import com.storyanalyser.core.io.Problems
import com.storyanalyser.core.io.RandomAccessSource
import com.storyanalyser.core.io.Spooler
import com.storyanalyser.core.io.UnsupportedFormatException
import com.storyanalyser.core.io.VirtualEntry
import com.storyanalyser.core.io.VirtualFileSystem
import com.storyanalyser.core.model.AssetKind
import com.storyanalyser.core.model.AssetKinds
import com.storyanalyser.core.model.AssetLocation
import com.storyanalyser.core.model.AssetRef
import com.storyanalyser.core.model.Engine
import com.storyanalyser.core.model.FileFingerprint
import com.storyanalyser.core.model.ParsedScript
import com.storyanalyser.parser.api.Detection
import com.storyanalyser.parser.api.GameParser
import com.storyanalyser.parser.api.ParseContext
import com.storyanalyser.parser.api.ParsePhase
import com.storyanalyser.parser.api.ParseProgress
import com.storyanalyser.parser.api.ParseSummary
import com.storyanalyser.parser.api.StorySink
import com.storyanalyser.parser.api.processFilesInParallel
import com.storyanalyser.parser.renpy.rpa.RpaArchive
import com.storyanalyser.parser.renpy.rpa.RpaEntry
import com.storyanalyser.parser.renpy.rpy.RpyParser
import com.storyanalyser.parser.renpy.rpyc.RpycAstConverter
import com.storyanalyser.parser.renpy.rpyc.RpycReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * Ren'Py engine plugin: `.rpy` sources, `.rpyc` compiled scripts and `.rpa` archives, in a folder,
 * a `.zip` or an Android `.apk`.
 *
 * Pipeline: index (file names + archive indexes only) → pick one source per script
 * (`.rpy` beats `.rpyc`, loose beats archived) → parse in parallel → stream to the sink.
 */
class RenPyParser(private val options: Options = Options()) : GameParser {

    data class Options(
        val includeTranslations: Boolean = false,
        /**
         * Translation to read from `game/tl/<language>/` in place of the original lines: a language
         * name, [ENGLISH] (any English-looking folder: "english", "en_US"...), or "" for the original.
         */
        val language: () -> String = { ENGLISH },
        /** Larger script files are skipped (a 64 MB .rpy is almost certainly not a script). */
        val maxScriptBytes: Long = 64L * 1024 * 1024,
        /** Compressed archives inside a zip/apk are spooled to disk up to this size. */
        val maxSpoolBytes: Long = 8L * 1024 * 1024 * 1024,
        /** Stop the cheap detection walk after this many entries. */
        val detectionScanLimit: Int = 200_000,
    )

    override val id: String = "renpy"
    override val displayName: String = "Ren'Py"

    override fun detect(fs: VirtualFileSystem): Detection? {
        var engineDir = false
        for (e in fs.entries().take(options.detectionScanLimit)) {
            val p = e.path.replace('\\', '/').lowercase()
            when (AssetKinds.extensionOf(p)) {
                "rpa", "rpyc", "rpy", "rpymc" -> return Detection(Engine.RENPY, 0.95f, "Found Ren'Py script/archive: ${e.path}")
            }
            if (p.startsWith("renpy/") || p.contains("/renpy/") || p.contains("x-renpy/")) engineDir = true
        }
        return if (engineDir) Detection(Engine.RENPY, 0.6f, "Ren'Py engine directory present") else null
    }

    /** A script chosen for parsing. */
    private sealed class ScriptSrc(val logicalPath: String, val size: Long, val fingerprint: FileFingerprint, val priority: Int) {
        class Loose(path: String, val entry: VirtualEntry, fp: FileFingerprint, priority: Int) :
            ScriptSrc(path, entry.size, fp, priority)

        class Archived(path: String, val archive: RpaArchive, val entry: RpaEntry, fp: FileFingerprint, priority: Int) :
            ScriptSrc(path, entry.size, fp, priority)

        val isSource: Boolean get() = logicalPath.endsWith(".rpy", ignoreCase = true)
    }

    override suspend fun parse(fs: VirtualFileSystem, ctx: ParseContext, sink: StorySink): ParseSummary {
        val chosen = HashMap<String, ScriptSrc>()
        val archives = ArrayList<Pair<String, VirtualEntry>>()
        val openSources = ArrayList<RandomAccessSource>()
        var assets = 0
        val rpiIndexes = HashMap<String, VirtualEntry>()
        var indexed = 0
        // tl/<language>/ scripts, per language folder, de-duplicated like the game's own scripts
        val tlFiles = HashMap<String, HashMap<String, ScriptSrc>>()

        fun offerTl(lang: String, src: ScriptSrc) {
            val m = tlFiles.getOrPut(lang) { HashMap() }
            val key = RenPyPaths.scriptKey(src.logicalPath)
            m[key] = m[key]?.let { preferred(it, src) } ?: src
        }

        fun offer(src: ScriptSrc) {
            val key = RenPyPaths.scriptKey(src.logicalPath)
            val cur = chosen[key]
            if (cur == null) { chosen[key] = src; return }
            chosen[key] = preferred(cur, src)
        }

        try {
            // ---- 1. index loose files ----------------------------------------------------------
            ctx.reportProgress(ParseProgress(ParsePhase.INDEXING, 0, 0, 0, 0))
            for (e in fs.entries()) {
                if (++indexed % 512 == 0) {
                    coroutineContext.ensureActive()
                    ctx.reportProgress(ParseProgress(ParsePhase.INDEXING, indexed, 0, 0, 0, e.path))
                }
                val tl = if (options.includeTranslations) null else RenPyPaths.translation(e.path)
                if (tl != null) {
                    val fp = FileFingerprint(e.path, e.size, e.lastModified)
                    when (AssetKinds.extensionOf(tl.second)) {
                        "rpy" -> offerTl(tl.first, ScriptSrc.Loose(tl.second, e, fp, PRIO_LOOSE_RPY))
                        "rpyc" -> offerTl(tl.first, ScriptSrc.Loose(tl.second, e, fp, PRIO_LOOSE_RPYC))
                    }
                    // pictures under tl/ (translated title cards...) belong to the gallery too
                    val k = AssetKinds.classify(tl.second)
                    if (k == AssetKind.IMAGE || k == AssetKind.VIDEO) { sink.onAsset(AssetRef(tl.second, k, AssetLocation.Loose(e.path), e.size)); assets++ }
                }
                val logical = RenPyPaths.logical(e.path, options.includeTranslations) ?: continue
                when (AssetKinds.extensionOf(logical)) {
                    "rpy" -> offer(ScriptSrc.Loose(logical, e, FileFingerprint(e.path, e.size, e.lastModified), PRIO_LOOSE_RPY))
                    "rpyc" -> offer(ScriptSrc.Loose(logical, e, FileFingerprint(e.path, e.size, e.lastModified), PRIO_LOOSE_RPYC))
                    "rpa" -> archives += logical to e
                    "rpi" -> rpiIndexes[logical.substringBeforeLast('.').lowercase()] = e
                    else -> when (val k = AssetKinds.classify(logical)) {
                        // images; videos are listed too (never opened) so cut-scenes appear in the reader
                        AssetKind.IMAGE, AssetKind.VIDEO -> { sink.onAsset(AssetRef(logical, k, AssetLocation.Loose(e.path), e.size)); assets++ }
                        else -> Unit
                    }
                }
            }

            // ---- 2. archive indexes -----------------------------------------------------------
            for ((logical, entry) in archives) {
                coroutineContext.ensureActive()
                ctx.reportProgress(ParseProgress(ParsePhase.INDEXING, indexed, 0, 0, 0, logical))
                val archive = try {
                    val src = runInterruptible {
                        var told = -1L
                        Spooler.randomAccess(entry, ctx.tempDir, options.maxSpoolBytes) { done, all ->
                            val pc = done * 100 / all.coerceAtLeast(1)
                            if (pc != told) { told = pc; ctx.reportProgress(ParseProgress(ParsePhase.INDEXING, indexed, 0, 0, 0, "$logical · $pc% · first time only")) }
                        }
                    }
                    openSources += src
                    // RPA-1.0 keeps its index in a separate .rpi file next to the archive
                    val rpi = rpiIndexes[logical.substringBeforeLast('.').lowercase()]
                    if (rpi != null && !RpaArchive.isRpa(src)) {
                        val idx = Spooler.randomAccess(rpi, ctx.tempDir, options.maxSpoolBytes)
                        openSources += idx
                        RpaArchive.openV1(src, idx)
                    } else RpaArchive.open(src)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    coroutineContext.ensureActive() // stopped by the user, not a fault of the file
                    ctx.logger.warn(logical, "Archive skipped: ${Problems.describe(e)}\n${Problems.look(entry.size) { entry.openStream() }}", e)
                    sink.onFailed(logical, e)
                    continue
                }
                val dir = RenPyPaths.dirOf(logical)
                for (m in archive.entries.values) {
                    val tl = if (options.includeTranslations) null else RenPyPaths.translation(RenPyPaths.join(dir, m.path))
                    if (tl != null) {
                        val fp = FileFingerprint("${entry.path}!/${m.path}", m.size, entry.lastModified xor entry.size)
                        when (AssetKinds.extensionOf(tl.second)) {
                            "rpy" -> offerTl(tl.first, ScriptSrc.Archived(tl.second, archive, m, fp, PRIO_ARCHIVE_RPY))
                            "rpyc" -> offerTl(tl.first, ScriptSrc.Archived(tl.second, archive, m, fp, PRIO_ARCHIVE_RPYC))
                            else -> if (offerMedia(entry.path, tl.second, m, sink)) assets++
                        }
                    }
                    val memberLogical = RenPyPaths.logical(RenPyPaths.join(dir, m.path), options.includeTranslations) ?: continue
                    val fp = FileFingerprint("${entry.path}!/${m.path}", m.size, entry.lastModified xor entry.size)
                    when (AssetKinds.extensionOf(memberLogical)) {
                        "rpy" -> offer(ScriptSrc.Archived(memberLogical, archive, m, fp, PRIO_ARCHIVE_RPY))
                        "rpyc" -> offer(ScriptSrc.Archived(memberLogical, archive, m, fp, PRIO_ARCHIVE_RPYC))
                        else -> if (offerMedia(entry.path, memberLogical, m, sink)) assets++
                    }
                }
            }

            // ---- 2b. translation -------------------------------------------------------------
            val wanted = options.language().trim()
            val langFolder = pickLanguage(wanted, tlFiles)
            var tr: Translations? = null
            var stamp = 0L
            if (langFolder != null) {
                val files = tlFiles.getValue(langFolder).values.sortedBy { it.logicalPath }
                val t = Translations(langFolder)
                var h = langFolder.lowercase().hashCode().toLong() * 31 + TRANSLATION_VERSION
                for (f in files) {
                    coroutineContext.ensureActive()
                    ctx.reportProgress(ParseProgress(ParsePhase.INDEXING, indexed, 0, 0, 0, f.logicalPath))
                    try {
                        readTranslation(f, t)
                        h = h * 31 + f.fingerprint.hashCode()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ctx.logger.warn(f.logicalPath, "Translation file skipped: ${Problems.describe(e)}\n${lookAt(f)}", e)
                    }
                }
                if (!t.isEmpty) {
                    tr = t
                    stamp = h or 1L
                    ctx.logger.info("Reading the $langFolder translation: ${t.lineCount} lines, ${t.stringCount} strings")
                }
            }
            fun fpOf(s: ScriptSrc) = if (stamp == 0L) s.fingerprint else s.fingerprint.copy(modified = s.fingerprint.modified xor stamp)

            // ---- 3. incremental filter -------------------------------------------------------
            val work = ArrayList<ScriptSrc>(chosen.size)
            var unchanged = 0
            for (s in chosen.values.sortedBy { it.logicalPath }) {
                if (s.size > options.maxScriptBytes) {
                    ctx.logger.warn(s.logicalPath, "Skipped: ${s.size} bytes exceeds script size limit")
                    continue
                }
                if (ctx.isUpToDate(fpOf(s))) {
                    unchanged++
                    sink.onUnchanged(fpOf(s))
                } else {
                    work += s
                }
            }

            // ---- 4. parse in parallel -----------------------------------------------------------
            val parsed = AtomicInteger()
            val lines = AtomicLong()
            val failed = processFilesInParallel(
                items = work,
                ctx = ctx,
                sizeOf = { it.size },
                pathOf = { it.logicalPath },
                onError = { s, t -> sink.onFailed(s.logicalPath, t) },
                look = ::lookAt,
            ) { s ->
                val script = parseOne(s, tr)
                lines.addAndGet(script.sayNodes().size.toLong())
                sink.onScript(script, fpOf(s))
                val w = script.warnings
                if (w.isNotEmpty()) ctx.logger.warn(s.logicalPath, "${w.size} thing${if (w.size == 1) "" else "s"} in this script not understood\n" + w.take(40).joinToString("\n") + if (w.size > 40) "\n…and ${w.size - 40} more" else "")
                parsed.incrementAndGet()
            }

            tr?.let { ctx.logger.warn("tl/${it.language}", "Translation: ${it.lineCount} lines read, ${it.stats}") }
            ctx.reportProgress(ParseProgress(ParsePhase.DONE, work.size, work.size, 1, 1))
            return ParseSummary(Engine.RENPY, parsed.get(), unchanged, failed, assets, lines.get())
        } finally {
            openSources.forEach { runCatching { it.close() } }
        }
    }

    private fun lookAt(s: ScriptSrc): String = Problems.look(s.size) { when (s) { is ScriptSrc.Loose -> s.entry.openStream(); is ScriptSrc.Archived -> s.archive.openStream(s.entry) } }

    private fun parseOne(s: ScriptSrc, tr: Translations? = null): ParsedScript = if (s.isSource) {
        val script = RpyParser(s.logicalPath).parse(decodeText(readSource(s)))
        tr?.apply(script) ?: script
    } else {
        openCompiled(s).use { src ->
            val conv = RpycAstConverter(s.logicalPath)
            val script = conv.convert(RpycReader.readStatements(src))
            tr?.apply(script, conv.translateIds) ?: script
        }
    }

    /** Lists an archived picture or video (its bytes stay in the archive). */
    private suspend fun offerMedia(archivePath: String, logical: String, m: com.storyanalyser.parser.renpy.rpa.RpaEntry, sink: StorySink): Boolean {
        val k = AssetKinds.classify(logical)
        if (k != AssetKind.IMAGE && k != AssetKind.VIDEO) return false
        val seg = m.segments.singleOrNull() ?: return false // one stretch of bytes, as every Ren'Py version writes them
        val prefix = m.prefix.joinToString("") { "%02x".format(it) }
        sink.onAsset(AssetRef(logical, k, AssetLocation.ArchiveSlice(archivePath, seg.offset, seg.length, prefix), m.size))
        return true
    }

    private fun readSource(s: ScriptSrc): ByteArray = when (s) {
        is ScriptSrc.Loose -> s.entry.openStream().use { it.readBounded(options.maxScriptBytes) }
        is ScriptSrc.Archived -> s.archive.openStream(s.entry).use { it.readBounded(options.maxScriptBytes) }
    }

    private fun openCompiled(s: ScriptSrc): RandomAccessSource = when (s) {
        is ScriptSrc.Loose ->
            if (s.entry.isRandomAccess) s.entry.openSource()
            else ByteArraySource(s.entry.openStream().use { it.readBounded(options.maxScriptBytes) })
        is ScriptSrc.Archived -> s.archive.openSource(s.entry, options.maxScriptBytes)
    }

    private fun readTranslation(s: ScriptSrc, into: Translations) {
        if (s.size > options.maxScriptBytes) return
        if (s.isSource) into.addSource(s.logicalPath, decodeText(readSource(s)))
        else openCompiled(s).use { into.addCompiled(s.logicalPath, RpycReader.readStatements(it)) }
    }

    /** The tl/ folder to read for [wanted]; with [ENGLISH], the English-looking folder with the most files. */
    private fun pickLanguage(wanted: String, tl: Map<String, Map<String, ScriptSrc>>): String? {
        if (wanted.isEmpty() || tl.isEmpty()) return null
        tl.keys.firstOrNull { it.equals(wanted, ignoreCase = true) }?.let { return it }
        if (wanted.equals(ENGLISH, ignoreCase = true) || Translations.isEnglish(wanted)) {
            return tl.entries.filter { Translations.isEnglish(it.key) }.maxByOrNull { e -> e.value.values.sumOf { it.size } }?.key
        }
        return null
    }

    /**
     * Which copy of a script to read when the game has several. A `.rpy` and the `.rpyc` compiled from
     * it: the `.rpyc` is what the game runs, so it wins unless the `.rpy` was edited after the `.rpyc`
     * was built (a mod or patch). A `.rpy` written by a decompiler (unrpyc, rpycdec...) can be lossy —
     * dropped `if` lines leave orphaned `else:` blocks — so the original `.rpyc` always wins over it.
     * Otherwise loose files beat archived ones.
     */
    private fun preferred(a: ScriptSrc, b: ScriptSrc): ScriptSrc {
        val rpy = listOf(a, b).firstOrNull { it.isSource }
        val rpyc = listOf(a, b).firstOrNull { !it.isSource }
        if (rpy != null && rpyc != null) {
            if (isDecompiled(rpy)) return rpyc
            val tRpy = (rpy as? ScriptSrc.Loose)?.entry?.lastModified ?: 0L
            val tRpyc = (rpyc as? ScriptSrc.Loose)?.entry?.lastModified ?: 0L
            if (tRpy > 0 && tRpyc > 0) return if (tRpy > tRpyc + 2_000) rpy else rpyc
        }
        return if (b.priority > a.priority) b else a
    }

    /** Decompiler output names itself in a comment at the top or the end of the file. */
    private fun isDecompiled(s: ScriptSrc): Boolean = runCatching {
        val head: ByteArray; val tail: ByteArray
        when (s) {
            is ScriptSrc.Loose -> {
                head = s.entry.openStream().use { it.readNBytes(512) }
                tail = if (s.entry.isRandomAccess) s.entry.openSource().use { src -> src.readBytes((src.size - 512).coerceAtLeast(0), minOf(512L, src.size).toInt()) }
                else s.entry.openStream().use { st -> st.skip((s.size - 512).coerceAtLeast(0)); st.readNBytes(512) }
            }
            is ScriptSrc.Archived -> return false
        }
        val text = (String(head, Charsets.UTF_8) + String(tail, Charsets.UTF_8)).lowercase()
        DECOMPILER_MARKS.any { it in text }
    }.getOrDefault(false)

    companion object {
        /** [Options.language] value: read an English translation when the game has one. */
        const val ENGLISH = "english"
        /** Bumped when translation matching changes, so scripts read by an older version are read again. */
        private const val TRANSLATION_VERSION = 3
        private val DECOMPILER_MARKS = listOf("decompiled by unrpyc", "unrpyc", "rpycdec", "decompiled with", "un.rpyc")
        private const val PRIO_LOOSE_RPY = 4
        private const val PRIO_ARCHIVE_RPY = 3
        private const val PRIO_LOOSE_RPYC = 2
        private const val PRIO_ARCHIVE_RPYC = 1

        /** UTF-8 (Ren'Py's required encoding), BOM stripped; invalid bytes become U+FFFD. */
        fun decodeText(bytes: ByteArray): String {
            val start = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
            return String(bytes, start, bytes.size - start, Charsets.UTF_8)
        }

        private fun InputStream.readBounded(max: Long): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = read(buf)
                if (n < 0) break
                total += n
                if (total > max) throw UnsupportedFormatException("File exceeds $max bytes")
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }
}
