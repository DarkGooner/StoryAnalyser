package com.storyanalyser.ui.timeline

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import java.io.File

/**
 * LibVLC playback for the videos ExoPlayer can't decode (AVI with DivX/Xvid/MJPEG, MPEG-1/2,
 * Theora .ogv, WMV...). Software decoding on purpose: legacy codecs crash some hardware decoders.
 * Loops, like an animated CG. [onError] is called on the main thread if VLC can't open the file.
 */
@Composable
fun VlcVideo(file: File, muted: Boolean, modifier: Modifier = Modifier, onReady: (Playback) -> Unit = {}, onError: () -> Unit = {}) {
    val context = LocalContext.current
    val ctl = remember(file) { runCatching { VlcController(context, file, onError) }.getOrNull() }
    if (ctl == null) { LaunchedEffect(file) { onError() }; return }
    DisposableEffect(ctl) { onDispose { ctl.release() } }
    LaunchedEffect(ctl) { onReady(ctl) }
    LaunchedEffect(ctl, muted) { ctl.setMuted(muted) }
    // released in onRelease, while the TextureView's surface still exists: VLC drawing into a
    // destroyed surface takes the whole app down
    AndroidView(factory = { c -> TextureView(c).also { ctl.attach(it) } }, modifier = modifier, onRelease = { ctl.release() })
}

/**
 * One LibVLC for the whole app: creating and destroying an instance per video (every card you
 * scroll past) is slow and, on some phones, crashes in native code.
 */
private object Vlc {
    @Volatile private var instance: LibVLC? = null
    fun get(context: android.content.Context): LibVLC = instance ?: synchronized(this) {
        instance ?: LibVLC(context.applicationContext, arrayListOf("--no-video-title-show", "--avcodec-hw=none", "--no-sub-autodetect-file", "--no-stats", "--no-osd")).also { instance = it }
    }
    /** VLC's stop/release can block for a while: done off the main thread, one at a time. */
    val releaser: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "vlc-release").apply { isDaemon = true } }
}

private class VlcController(context: android.content.Context, private val file: File, private val onError: () -> Unit) : Playback {
    private val main = Handler(Looper.getMainLooper())
    private val vlc = Vlc.get(context)
    private val player = MediaPlayer(vlc)
    private var released = false
    private var view: TextureView? = null
    private var muted = true
    private val sizer = View.OnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
        if (!released && r - l > 0 && b - t > 0) runCatching { player.vlcVout.setWindowSize(r - l, b - t) }
    }

    init {
        player.setEventListener { e ->
            when (e.type) {
                MediaPlayer.Event.EndReached -> main.post { if (!released) runCatching { player.stop(); player.play() } }
                MediaPlayer.Event.EncounteredError -> main.post { if (!released) onError() }
                MediaPlayer.Event.Playing -> main.post { if (!released) applyVolume() }
            }
        }
        player.videoScale = MediaPlayer.ScaleType.SURFACE_BEST_FIT
    }

    fun attach(v: TextureView) {
        if (released) return
        view = v
        try {
            val out = player.vlcVout
            if (out.areViewsAttached()) out.detachViews()
            out.setVideoView(v)
            out.attachViews()
            v.addOnLayoutChangeListener(sizer)
            if (v.width > 0 && v.height > 0) out.setWindowSize(v.width, v.height)
            val media = Media(vlc, Uri.fromFile(file))
            media.setHWDecoderEnabled(false, false)
            media.addOption(":avcodec-hw=none")
            media.addOption(":file-caching=300")
            media.addOption(":input-repeat=65535")
            player.media = media
            media.release()
            player.play()
        } catch (t: Throwable) {
            android.util.Log.w("StoryAnalyser", "VLC could not play ${file.name}", t)
            main.post { if (!released) onError() }
        }
    }

    override val positionMs: Long get() = if (released) 0 else runCatching { player.time }.getOrDefault(0).coerceAtLeast(0)
    override val durationMs: Long get() = if (released) 0 else runCatching { player.length }.getOrDefault(0).coerceAtLeast(0)
    override val playing: Boolean get() = !released && runCatching { player.isPlaying }.getOrDefault(false)
    override fun play() { if (!released) runCatching { player.play() } }
    override fun pause() { if (!released) runCatching { player.pause() } }
    override fun seek(ms: Long) { if (!released) runCatching { player.time = ms } }

    fun setMuted(m: Boolean) { muted = m; applyVolume() }

    private fun applyVolume() { if (!released) runCatching { player.volume = if (muted) 0 else 100 } }

    fun release() {
        if (released) return
        released = true
        runCatching { player.setEventListener(null) }
        runCatching { view?.removeOnLayoutChangeListener(sizer) }
        // stop drawing before the surface goes; the rest in the background
        runCatching { player.vlcVout.detachViews() }
        view = null
        val p = player
        Vlc.releaser.execute { runCatching { p.stop() }; runCatching { p.release() } }
    }
}
