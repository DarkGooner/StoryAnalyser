package com.storyanalyser.image

import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import com.storyanalyser.StoryApp
import com.storyanalyser.core.io.RandomAccessSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okio.Path.Companion.toOkioPath
import java.io.File
import java.security.MessageDigest

/** Coil model for a still of a video inside a game, for the gallery grid. */
data class GameVideoFrame(val gameId: Long, val path: String)

/**
 * Takes a frame out of a video without copying the video: the decoder reads straight from the game
 * folder or archive. Stills are kept as small JPEGs, so each video is opened once.
 */
class VideoFrames(private val app: StoryApp) {
    private val dir get() = File(app.cacheDir, "video-frames").apply { mkdirs() }
    private val gate = Semaphore(2)
    /** Longest side of a still: enough for the full width of a phone. */
    private val SIZE = 960

    suspend fun file(f: GameVideoFrame): File? = withContext(Dispatchers.IO) {
        val name = MessageDigest.getInstance("SHA-1").digest("$SIZE/${f.gameId}/${f.path}".toByteArray()).joinToString("") { "%02x".format(it) }
        val out = File(dir, "$name.jpg")
        val none = File(dir, "$name.none")
        if (out.length() > 0) return@withContext out
        if (none.exists()) return@withContext null
        gate.withPermit {
            if (out.length() > 0) return@withPermit out
            val bmp = runCatching { app.assets.openRandom(f.gameId, f.path)?.let(::grab) }.onFailure { com.storyanalyser.core.io.Problems.report("Video", f.path, com.storyanalyser.core.io.Problems.Kind.NOTE, "No still picture can be made from it", it, game = f.gameId) }.getOrNull()
            if (bmp == null) { runCatching { none.createNewFile() }; return@withPermit null }
            val tmp = File(dir, "$name.part")
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            bmp.recycle()
            if (tmp.renameTo(out)) out else null
        }
    }

    private fun grab(src: RandomAccessSource): Bitmap? {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(object : MediaDataSource() {
                override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int = if (size == 0) 0 else src.readAt(position, buffer, offset, size)
                override fun getSize(): Long = src.size
                override fun close() = Unit
            })
            val length = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            val at = minOf(1000L, length / 3) * 1000
            return if (android.os.Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, SIZE, SIZE) ?: r.frameAtTime else r.getFrameAtTime(at)
        } finally { runCatching { r.release() } }
    }

    class KeyerImpl : Keyer<GameVideoFrame> { override fun key(data: GameVideoFrame, options: Options) = "frame:${data.gameId}:${data.path}" }
    class Factory(private val frames: () -> VideoFrames) : Fetcher.Factory<GameVideoFrame> {
        override fun create(data: GameVideoFrame, options: Options, imageLoader: ImageLoader): Fetcher = object : Fetcher {
            override suspend fun fetch(): FetchResult? {
                val f = frames().file(data) ?: error("No frame")
                return SourceFetchResult(ImageSource(f.toOkioPath(), options.fileSystem), "image/jpeg", DataSource.DISK)
            }
        }
    }
}
