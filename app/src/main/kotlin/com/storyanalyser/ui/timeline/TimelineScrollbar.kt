package com.storyanalyser.ui.timeline

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.storyanalyser.data.GameRepository
import com.storyanalyser.ui.theme.Story
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Fast scroller for the whole story (not only the loaded part): the track is the script from start to
 * end, accent ticks mark choices and light ticks scene starts. Drag the thumb (a bubble shows the
 * scene and position) and release to jump there; tap the track to jump directly.
 */
@Composable
fun TimelineScrollbar(
    outline: GameRepository.Outline,
    currentSeq: Long?,
    scrolling: Boolean,
    modifier: Modifier = Modifier,
    onJump: (Long) -> Unit,
) {
    val s = Story.colors
    val density = LocalDensity.current
    val max = outline.maxSeq.coerceAtLeast(1)
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(scrolling, dragFraction) {
        if (scrolling || dragFraction != null) visible = true
        else { delay(1800); visible = false }
    }
    val fraction = dragFraction ?: ((currentSeq ?: 0L).toFloat() / max).coerceIn(0f, 1f)
    val shown by animateFloatAsState(if (visible) 1f else 0.25f, label = "scrollbar")

    BoxWithConstraints(modifier.fillMaxHeight().width(44.dp)) {
        val trackPad = 12.dp
        val trackH = with(density) { (maxHeight - trackPad * 2).toPx() }.coerceAtLeast(1f)
        val thumbH = with(density) { 44.dp.toPx() }
        fun fractionAt(y: Float) = ((y - with(density) { trackPad.toPx() } - thumbH / 2) / (trackH - thumbH)).coerceIn(0f, 1f)
        fun seqAt(f: Float) = (f * max).toLong()

        // track, ticks and thumb
        Canvas(
            Modifier.fillMaxHeight().width(44.dp)
                .pointerInput(outline) {
                    detectDragGestures(
                        onDragStart = { o -> dragFraction = fractionAt(o.y) },
                        onDrag = { change, _ -> change.consume(); dragFraction = fractionAt(change.position.y) },
                        onDragEnd = { dragFraction?.let { onJump(seqAt(it)) }; dragFraction = null },
                        onDragCancel = { dragFraction = null },
                    )
                }
                .pointerInput(outline) { detectTapGestures { o -> onJump(seqAt(fractionAt(o.y))) } },
        ) {
            val top = trackPad.toPx()
            val x = size.width - 10.dp.toPx()
            val alpha = shown
            drawRoundRect(s.line.copy(alpha = 0.6f * alpha), Offset(x - 2.dp.toPx(), top), Size(4.dp.toPx(), trackH), CornerRadius(2.dp.toPx()))
            fun yOf(seq: Long) = top + thumbH / 2 + (seq.toFloat() / max) * (trackH - thumbH)
            // choices: one faint mark per pixel row they fall in (a density strip, not a barcode)
            val bucket = 2.dp.toPx()
            val rows = HashMap<Int, Int>()
            for (seq in outline.choices) { val r = (yOf(seq) / bucket).toInt(); rows[r] = (rows[r] ?: 0) + 1 }
            for ((r, n) in rows) {
                val a = (0.18f + 0.12f * n).coerceAtMost(0.7f) * alpha
                drawRect(s.accent.copy(alpha = a), Offset(x - 4.dp.toPx(), r * bucket), Size(8.dp.toPx(), bucket))
            }
            // chapters: bold ticks for episodes/chapters/days, else light ticks for top-level scenes
            if (outline.majors.isNotEmpty()) for ((seq, _) in outline.majors) {
                val y = yOf(seq)
                drawLine(s.text.copy(alpha = 0.85f * alpha), Offset(x - 9.dp.toPx(), y), Offset(x + 4.dp.toPx(), y), 2.dp.toPx())
            } else for ((seq, _) in outline.chapters) {
                val y = yOf(seq)
                drawLine(s.muted.copy(alpha = 0.5f * alpha), Offset(x - 6.dp.toPx(), y), Offset(x + 2.dp.toPx(), y), 1.dp.toPx())
            }
            val ty = top + fraction * (trackH - thumbH)
            val w = if (dragFraction != null) 10.dp.toPx() else 6.dp.toPx()
            drawRoundRect(s.accent.copy(alpha = if (visible) 1f else 0.5f), Offset(x - w / 2, ty), Size(w, thumbH), CornerRadius(w / 2))
        }

        // episode numbers beside their ticks while the scroller is in use
        if (visible && outline.majors.size in 2..40) {
            for ((seq, n) in outline.majors) {
                val y = with(density) { trackPad.toPx() + thumbH / 2 + (seq.toFloat() / max) * (trackH - thumbH) - 7.dp.toPx() }
                Text(n, Modifier.offset { IntOffset(with(density) { 2.dp.roundToPx() }, y.roundToInt()) }
                    .clip(RoundedCornerShape(4.dp)).background(s.surface.copy(alpha = 0.92f)).padding(horizontal = 3.dp), style = MaterialTheme.typography.labelSmall.copy(fontSize = androidx.compose.ui.unit.TextUnit(9f, androidx.compose.ui.unit.TextUnitType.Sp)), color = s.muted)
            }
        }
        // bubble while dragging: scene name and position
        AnimatedVisibility(dragFraction != null, enter = fadeIn(), exit = fadeOut()) {
            val f = dragFraction ?: 0f
            val y = with(density) { (trackPad.toPx() + f * (trackH - thumbH)).roundToInt() }
            Box(Modifier.offset { IntOffset(-with(density) { 196.dp.roundToPx() }, y) }) {
                Column(
                    Modifier.widthIn(max = 180.dp).clip(RoundedCornerShape(12.dp)).background(s.surface)
                        .border(1.dp, s.accent, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(outline.chapterAt(seqAt(f)) ?: "Start", style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${(f * 100).roundToInt()}% of the story", style = MaterialTheme.typography.labelSmall, color = s.faint)
                }
            }
        }
    }
}
