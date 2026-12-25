package com.storyanalyser.ui.timeline

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.storyanalyser.ai.StoryReading
import com.storyanalyser.ui.theme.Story
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** What the controls need from a player, whichever engine plays the video. */
interface Playback {
    val positionMs: Long
    val durationMs: Long
    val playing: Boolean
    fun play()
    fun pause()
    fun seek(ms: Long)
}

class ExoPlayback(private val p: androidx.media3.common.Player) : Playback {
    override val positionMs: Long get() = p.currentPosition.coerceAtLeast(0)
    override val durationMs: Long get() = p.duration.coerceAtLeast(0) // unknown is negative
    override val playing: Boolean get() = p.isPlaying
    override fun play() = p.play()
    override fun pause() = p.pause()
    override fun seek(ms: Long) = p.seekTo(ms)
}

/** A thin line showing how much of the video has played (videos playing inside the timeline). */
@Composable
fun ElapsedBar(p: Playback, modifier: Modifier = Modifier) {
    var f by remember(p) { mutableFloatStateOf(0f) }
    LaunchedEffect(p) { while (true) { val d = p.durationMs; f = if (d > 0) (p.positionMs.toFloat() / d).coerceIn(0f, 1f) else 0f; delay(200) } }
    Box(modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.25f))) {
        Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(Story.colors.accent))
    }
}

/**
 * Full-screen controls: tap shows or hides them, double-tap a side to jump 10 seconds, and the bar
 * at the bottom shows the time elapsed and left; tap or drag it to seek.
 */
@Composable
fun VideoControls(p: Playback, muted: Boolean, onMute: () -> Unit) {
    var visible by remember(p) { mutableStateOf(true) }
    var pos by remember(p) { mutableLongStateOf(0L) }
    var dur by remember(p) { mutableLongStateOf(0L) }
    var playing by remember(p) { mutableStateOf(true) }
    var scrub by remember(p) { mutableStateOf<Long?>(null) }
    var jumped by remember(p) { mutableStateOf<String?>(null) }
    LaunchedEffect(p) { while (true) { pos = p.positionMs; dur = p.durationMs; playing = p.playing; delay(150) } }
    LaunchedEffect(visible, playing, scrub == null) { if (visible && playing && scrub == null) { delay(3500); visible = false } }
    LaunchedEffect(jumped) { if (jumped != null) { delay(500); jumped = null } }
    fun jump(ms: Long) { val t = (p.positionMs + ms).coerceIn(0, p.durationMs.coerceAtLeast(0)); p.seek(t); pos = t; jumped = if (ms > 0) "+10 s" else "−10 s" }

    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            for (ms in listOf(-10_000L, 10_000L)) Box(Modifier.weight(1f).fillMaxHeight().pointerInput(p) { detectTapGestures(onTap = { visible = !visible }, onDoubleTap = { jump(ms) }) })
        }
        jumped?.let { Text(it, Modifier.align(Alignment.Center).padding(bottom = 140.dp).clip(RoundedCornerShape(24.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 20.dp, vertical = 10.dp), color = Color.White) }
        AnimatedVisibility(visible, Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize()) {
                IconButton({ if (p.playing) p.pause() else p.play() }, Modifier.align(Alignment.Center).size(68.dp).background(Color.Black.copy(alpha = 0.4f), CircleShape)) {
                    Icon(if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, if (playing) "Pause" else "Play", Modifier.size(44.dp), tint = Color.White)
                }
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)))).padding(start = 16.dp, end = 8.dp, top = 20.dp, bottom = 10.dp),
                ) {
                    val at = scrub ?: pos
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${StoryReading.clock(at)} / ${StoryReading.clock(dur)}", Modifier.weight(1f).testTag("video-time"), color = Color.White, style = MaterialTheme.typography.labelMedium)
                        Text("−${StoryReading.clock(dur - at)}", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelMedium)
                        IconButton(onMute) { Icon(if (muted) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp, if (muted) "Sound on" else "Mute", Modifier.size(20.dp), tint = Color.White) }
                    }
                    SeekBar(at, dur, Modifier.padding(end = 8.dp), onScrub = { scrub = it }, onDone = { p.seek(it); pos = it; scrub = null }, onCancel = { scrub = null })
                }
            }
        }
    }
}

/** The bar itself. One gesture handler for tap and drag, so neither can swallow the other (nor the pager's swipe). */
@Composable
private fun SeekBar(pos: Long, dur: Long, modifier: Modifier, onScrub: (Long) -> Unit, onDone: (Long) -> Unit, onCancel: () -> Unit) {
    val s = Story.colors
    var width by remember { mutableFloatStateOf(0f) }
    val length by rememberUpdatedState(dur)
    val scrubbing by rememberUpdatedState(onScrub)
    val done by rememberUpdatedState(onDone)
    val cancel by rememberUpdatedState(onCancel)
    val f = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
    Box(
        modifier.fillMaxWidth().height(36.dp).testTag("video-seek").onSizeChanged { width = it.width.toFloat() }.pointerInput(Unit) {
            fun at(x: Float) = ((x / width.coerceAtLeast(1f)).coerceIn(0f, 1f) * length).toLong()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (length <= 0) return@awaitEachGesture
                down.consume(); scrubbing(at(down.position.x))
                while (true) {
                    val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    if (ch == null) { cancel(); break }
                    val up = ch.changedToUp()
                    ch.consume()
                    if (up) { done(at(ch.position.x)); break }
                    scrubbing(at(ch.position.x))
                }
            }
        },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.3f)))
        Box(Modifier.fillMaxWidth(f).height(4.dp).clip(CircleShape).background(s.accent))
        Box(Modifier.offset { IntOffset((f * width - 7.dp.toPx()).roundToInt(), 0) }.size(14.dp).clip(CircleShape).background(s.accent))
    }
}
