package com.storyanalyser.data

import android.util.LruCache
import com.storyanalyser.core.io.ConcatInputStream
import com.storyanalyser.core.io.RandomAccessSource
import com.storyanalyser.core.io.Spooler
import com.storyanalyser.core.io.VirtualFileSystem
import com.storyanalyser.data.db.GameEntity
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.parser.rpgmaker.RpgAssetDecoders
import java.io.File
import java.io.InputStream

/**
 * Opens game images on demand (for the image loader and PNG export): loose files, slices of
 * archives (.rpa / RGSS) and encrypted RPG Maker images. Open game file systems and archive
 * sources are cached briefly so scrolling a list of avatars does not reopen a zip per row.
 */
class AssetOpener(
    private val db: StoryDatabase,
    private val tempDir: File,
    /** Renders page [Int] (0-based) of a PDF book as JPEG bytes. */
    private val pdfPage: ((com.storyanalyser.core.io.VirtualEntry, Int) -> ByteArray?)? = null,
    private val openFs: (GameEntity) -> VirtualFileSystem,
) {
    private val fsCache = object : LruCache<Long, VirtualFileSystem>(3) {
        override fun entryRemoved(evicted: Boolean, key: Long, oldValue: VirtualFileSystem, newValue: VirtualFileSystem?) {
            // archives inside it read through it
            containerCache.snapshot().keys.filter { it.startsWith("$key|") }.forEach { containerCache.remove(it) }
            runCatching { oldValue.close() }
        }
    }
    private val containerCache = object : LruCache<String, RandomAccessSource>(16) {
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: RandomAccessSource, newValue: RandomAccessSource?) {
            runCatching { oldValue.close() }
        }
    }

    /** One lock per thing being opened: a large archive takes a while, and nothing else should wait for it. */
    private val opening = java.util.concurrent.ConcurrentHashMap<String, Any>()

    private fun fs(game: GameEntity): VirtualFileSystem {
        fsCache.get(game.id)?.let { return it }
        return synchronized(opening.getOrPut("${game.id}") { Any() }) { fsCache.get(game.id) ?: openFs(game).also { fsCache.put(game.id, it) } }
    }

    private fun container(game: GameEntity, path: String): RandomAccessSource? {
        val key = "${game.id}|$path"
        containerCache.get(key)?.let { return it }
        return synchronized(opening.getOrPut(key) { Any() }) {
            containerCache.get(key)?.let { return it }
            val files = fs(game)
            val src = Spooler.randomAccess(files.find(path) ?: return null, tempDir)
            // the game was removed or scanned anew meanwhile: this archive reads through closed files
            if (fsCache.get(game.id) !== files) { runCatching { src.close() }; throw java.io.IOException("The game's files were closed") }
            containerCache.put(key, src); src
        }
    }

    /** Returns the decoded image bytes as a stream, or null if the asset is unknown or unreadable. */
    suspend fun open(gameId: Long, logicalPath: String): InputStream? {
        val game = db.scanDao().game(gameId) ?: return null
        val a = db.storyDao().asset(gameId, logicalPath) ?: return null
        if (a.decoder?.startsWith("pdfpage:") == true) {
            val page = a.decoder.removePrefix("pdfpage:").toIntOrNull() ?: return null
            val entry = fs(game).find(a.fsPath) ?: return null
            return pdfPage?.invoke(entry, page)?.inputStream()
        }
        val raw: InputStream = if (a.sliceOffset >= 0) {
            val src = container(game, a.fsPath) ?: return null
            val body = src.openStream(a.sliceOffset, a.sliceLength)
            if (a.prefixHex.isEmpty()) body
            else {
                val prefix = a.prefixHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                ConcatInputStream(listOf({ prefix.inputStream() }, { body }).iterator())
            }
        } else {
            fs(game).find(a.fsPath)?.openStream() ?: return null
        }
        return RpgAssetDecoders.open(a.decoder, raw)
    }

    /** Reads a plain (not encrypted) file or archive member at any position, without copying it; null when it can't be. */
    suspend fun openRandom(gameId: Long, logicalPath: String): RandomAccessSource? {
        val game = db.scanDao().game(gameId) ?: return null
        val a = db.storyDao().asset(gameId, logicalPath) ?: return null
        if (a.decoder != null || a.prefixHex.isNotEmpty()) return null
        if (a.sliceOffset >= 0) return container(game, a.fsPath)?.slice(a.sliceOffset, a.sliceLength)
        val entry = synchronized(this) { fs(game).find(a.fsPath) } ?: return null
        return if (entry.isRandomAccess) entry.openSource() else null
    }

    /** Lets go of open archives; they are opened again when needed. */
    @Synchronized
    fun trim() { fsCache.evictAll(); containerCache.evictAll() }

    @Synchronized
    fun forget(gameId: Long) {
        fsCache.remove(gameId)
        containerCache.snapshot().keys.filter { it.startsWith("$gameId|") }.forEach { containerCache.remove(it) }
    }
}
