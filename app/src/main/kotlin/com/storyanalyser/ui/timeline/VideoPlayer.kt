package com.storyanalyser.ui.timeline

import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.storyanalyser.StoryApp

/**
 * Plays a video CG: copied out of its archive once, then looped. Starts muted in the reader
 * (most are silent animations); [withSound] for the full-screen viewer.
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoPlayer(gameId: Long, asset: String, modifier: Modifier = Modifier, withSound: Boolean = false, controls: Boolean = false) {
    val context = LocalContext.current
    val app = context.applicationContext as StoryApp
    var file by remember(asset) { mutableStateOf<java.io.File?>(null) }
    var failed by remember(asset) { mutableStateOf<String?>(null) }
    var muted by remember(asset) { mutableStateOf(!withSound) }
    // ExoPlayer (hardware decoding) for WebM / MP4; LibVLC for older containers and codecs, and
    // whenever ExoPlayer fails on a file.
    var useVlc by remember(asset) { mutableStateOf(needsVlc(asset)) }
    // one video plays at a time across the app (reader card, viewer, gallery): two decoders at once
    // run phones out of memory and hardware decoders
    val token = remember(asset) { Any() }
    DisposableEffect(token) { VideoGate.claim(token); onDispose { VideoGate.leave(token) } }
    val mine = VideoGate.active === token
    LaunchedEffect(gameId, asset) {
        file = app.videos.file(gameId, asset)
        if (file == null) { failed = "Could not read this video from the game files."; report(gameId, asset, "Not found in the game's files or not readable", null) }
    }
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        val f = file
        when {
            failed != null -> Text(failed!!, Modifier.padding(16.dp), color = Color.White.copy(alpha = 0.8f), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
            f == null -> CircularProgressIndicator(Modifier.size(32.dp), color = Color.White)
            !mine -> Box(Modifier.fillMaxSize().clickable { VideoGate.claim(token) }, contentAlignment = Alignment.Center) {
                Text("Playing elsewhere · tap to play here", color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodySmall)
            }
            useVlc -> {
                var ctl by remember(f) { mutableStateOf<Playback?>(null) }
                VlcVideo(f, muted, Modifier.fillMaxSize(), onReady = { ctl = it }) { failed = "This video can't be played on this phone."; report(gameId, asset, "Neither player can play it", null, "${f.length()} bytes") }
                if (controls) ctl?.let { VideoControls(it, muted) { muted = !muted } }
                else { ctl?.let { ElapsedBar(it, Modifier.align(Alignment.BottomCenter)) }; MuteButton(muted, Modifier.align(Alignment.BottomEnd)) { muted = !muted } }
            }
            else -> {
                val player = remember(f) {
                    runCatching { ExoPlayer.Builder(context).build() }.getOrNull()?.apply {
                        setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(f)))
                        repeatMode = Player.REPEAT_MODE_ONE
                        volume = if (muted) 0f else 1f
                        playWhenReady = true
                        addListener(object : Player.Listener {
                            override fun onPlayerError(error: PlaybackException) { report(gameId, asset, "The phone's player failed (${error.errorCodeName}); trying the other one", error, note = true); useVlc = true }
                        })
                        prepare()
                    }
                }
                if (player == null) { LaunchedEffect(Unit) { useVlc = true }; return@Box }
                DisposableEffect(player) { onDispose { runCatching { player.release() } } }
                LaunchedEffect(muted) { player.volume = if (muted) 0f else 1f }
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            setShutterBackgroundColor(android.graphics.Color.BLACK)
                            this.player = player
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    onRelease = { v -> runCatching { v.player = null; player.stop() } },
                )
                val ctl = remember(player) { ExoPlayback(player) }
                if (controls) VideoControls(ctl, muted) { muted = !muted }
                else { ElapsedBar(ctl, Modifier.align(Alignment.BottomCenter)); MuteButton(muted, Modifier.align(Alignment.BottomEnd)) { muted = !muted } }
            }
        }
    }
}

private fun report(gameId: Long, asset: String, reason: String, error: Throwable?, detail: String? = null, note: Boolean = false) =
    com.storyanalyser.core.io.Problems.report("Video", asset, if (note) com.storyanalyser.core.io.Problems.Kind.NOTE else com.storyanalyser.core.io.Problems.Kind.UNREAD, reason, error, detail, gameId)

/** The one video allowed to play right now. */
object VideoGate {
    private val waiting = ArrayList<Any>()
    var active by mutableStateOf<Any?>(null)
        private set

    /** [token] plays; the one it replaced waits and plays again when this one goes (viewer closed). */
    fun claim(token: Any) { waiting.remove(token); active?.let { if (it !== token) waiting += it }; active = token }

    fun leave(token: Any) {
        waiting.remove(token)
        if (active === token) active = waiting.removeLastOrNull()
    }
}

/** Containers / codecs ExoPlayer can't decode on Android. */
private fun needsVlc(asset: String): Boolean =
    asset.lowercase().substringAfterLast('.') in setOf("avi", "mpg", "mpeg", "ogv", "wmv", "flv", "divx", "xvid", "m2v", "vob", "asf", "rm", "rmvb")

@Composable
private fun MuteButton(muted: Boolean, modifier: Modifier, onToggle: () -> Unit) {
    Box(
        modifier.padding(8.dp).size(36.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)).clickable(onClick = onToggle),
        contentAlignment = Alignment.Center,
    ) {
        Icon(if (muted) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp, if (muted) "Sound on" else "Mute", Modifier.size(18.dp), tint = Color.White)
    }
}
