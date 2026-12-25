package com.storyanalyser.image

import com.storyanalyser.StoryApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Video CGs live in game folders, zips, `.rpa` / RGSS archives. The player needs a seekable file,
 * so a video is copied out into the cache (the oldest copies are dropped past [maxBytes]).
 */
class VideoFiles(private val app: StoryApp, private val maxBytes: Long = 300L * 1024 * 1024) {
    private val dir get() = File(app.cacheDir, "videos").apply { mkdirs() }
    private val lock = Mutex()

    suspend fun file(gameId: Long, asset: String): File? = withContext(Dispatchers.IO) {
        val name = MessageDigest.getInstance("SHA-1").digest("$gameId/$asset".toByteArray()).joinToString("") { "%02x".format(it) }
        val out = File(dir, name + "." + asset.substringAfterLast('.', "bin").lowercase())
        if (out.exists() && out.length() > 0) { out.setLastModified(System.currentTimeMillis()); return@withContext out }
        lock.withLock {
            if (out.exists() && out.length() > 0) return@withLock out
            val tmp = File(dir, "$name.part")
            val ok = runCatching {
                app.assets.open(gameId, asset)?.use { input -> tmp.outputStream().use { input.copyTo(it, 256 * 1024) } } != null
            }.onFailure { com.storyanalyser.core.io.Problems.report("Video", asset, com.storyanalyser.core.io.Problems.Kind.UNREAD, "Can't be taken out of the game's files", it, game = gameId) }.getOrDefault(false)
            if (!ok || !tmp.renameTo(out)) { tmp.delete(); return@withLock null }
            trim(out)
            out
        }
    }

    private fun trim(keep: File) {
        val files = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) { if (total <= maxBytes) break; if (f == keep) continue; total -= f.length(); f.delete() }
    }
}
