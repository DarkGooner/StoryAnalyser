package com.storyanalyser.parser.api

import com.storyanalyser.core.io.VirtualFileSystem
import com.storyanalyser.core.model.AssetRef
import com.storyanalyser.core.model.Engine
import com.storyanalyser.core.model.FileFingerprint
import com.storyanalyser.core.model.ParsedScript
import java.io.File

/**
 * Plugin interface for one game engine.
 *
 * Contract:
 * * [detect] must be cheap: look at file names only, never parse content.
 * * [parse] streams results into [StorySink] as each file finishes; it must not accumulate the
 *   whole game in memory.
 * * A broken file must never abort the scan: log it through [ParseContext.logger] and continue.
 * * [parse] must be cooperative with coroutine cancellation (check between files).
 */
interface GameParser {
    val id: String
    val displayName: String

    fun detect(fs: VirtualFileSystem): Detection?

    suspend fun parse(fs: VirtualFileSystem, ctx: ParseContext, sink: StorySink): ParseSummary
}

data class Detection(
    val engine: Engine,
    /** 0..1; the registry picks the highest. */
    val confidence: Float,
    val reason: String,
)

/** Receives results while a scan runs. Implementations must be safe to call from several workers. */
interface StorySink {
    suspend fun onScript(script: ParsedScript, fingerprint: FileFingerprint)

    /** The file was skipped because [ParseContext.isUpToDate] said so; keep its cached rows. */
    suspend fun onUnchanged(fingerprint: FileFingerprint) {}

    suspend fun onAsset(asset: AssetRef) {}

    suspend fun onFailed(path: String, error: Throwable) {}
}

interface ParseContext {
    /** Maximum number of files parsed at the same time. */
    val parallelism: Int

    /** Scratch directory for spooling compressed archive members. */
    val tempDir: File

    val logger: ParseLogger

    fun reportProgress(progress: ParseProgress)

    /** Incremental scan hook: true when this file was already parsed with the same fingerprint. */
    fun isUpToDate(fingerprint: FileFingerprint): Boolean = false
}

interface ParseLogger {
    fun info(message: String)
    /** The first line of [message] is the reason; further lines are details for the log. */
    fun warn(path: String, message: String, error: Throwable? = null)
}

object NoOpLogger : ParseLogger {
    override fun info(message: String) = Unit
    override fun warn(path: String, message: String, error: Throwable?) = Unit
}

enum class ParsePhase { INDEXING, PARSING, DONE }

data class ParseProgress(
    val phase: ParsePhase,
    val filesDone: Int,
    val filesTotal: Int,
    val bytesDone: Long,
    val bytesTotal: Long,
    val currentPath: String? = null,
) {
    val fraction: Float
        get() = when {
            bytesTotal > 0 -> (bytesDone.toDouble() / bytesTotal).toFloat().coerceIn(0f, 1f)
            filesTotal > 0 -> (filesDone.toFloat() / filesTotal).coerceIn(0f, 1f)
            else -> 0f
        }
}

data class ParseSummary(
    val engine: Engine,
    val scriptsParsed: Int,
    val scriptsUnchanged: Int,
    val scriptsFailed: Int,
    val assetsFound: Int,
    val linesFound: Long,
)

/** Picks the best parser for a file system. Add engines by passing more parsers. */
class ParserRegistry(private val parsers: List<GameParser>) {
    fun detect(fs: VirtualFileSystem): Pair<GameParser, Detection>? =
        parsers.mapNotNull { p -> runCatching { p.detect(fs) }.onFailure { com.storyanalyser.core.io.Problems.report("Import", p.displayName, com.storyanalyser.core.io.Problems.Kind.UNREAD, "Looking for this kind of game failed", it) }.getOrNull()?.let { p to it } }
            .maxByOrNull { it.second.confidence }

    fun byId(id: String): GameParser? = parsers.firstOrNull { it.id == id }

    val all: List<GameParser> get() = parsers
}

/**
 * Smoothed ETA from byte throughput (exponential moving average), so the estimate
 * does not jump around when a few large files finish together.
 */
class EtaEstimator(private val alpha: Double = 0.2) {
    private var lastTime = -1L
    private var lastBytes = 0L
    private var rate = 0.0 // bytes per ms

    /** @return estimated remaining millis, or null while still unknown. */
    fun update(nowMillis: Long, bytesDone: Long, bytesTotal: Long): Long? {
        if (lastTime >= 0 && nowMillis > lastTime) {
            val instant = (bytesDone - lastBytes).toDouble() / (nowMillis - lastTime)
            rate = if (rate == 0.0) instant else alpha * instant + (1 - alpha) * rate
        }
        lastTime = nowMillis
        lastBytes = bytesDone
        if (rate <= 0.0) return null
        return ((bytesTotal - bytesDone).coerceAtLeast(0) / rate).toLong()
    }
}
