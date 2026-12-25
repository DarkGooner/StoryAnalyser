package com.storyanalyser.ui.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.storyanalyser.data.PlayItem
import com.storyanalyser.image.GameImage
import com.storyanalyser.ui.theme.Story

private fun PlayItem.Picture.caption() = stage?.layers?.joinToString(" + ") { it.asset.substringAfterLast('/').substringBeforeLast('.') }
    ?: asset.substringAfterLast('/').substringBeforeLast('.')

/**
 * A CG inline in the reader: fixed 16:9 frame (stable while scrolling), whole picture visible.
 * GIFs / animated WebP animate in place; videos show their still (or a placeholder) and play on tap.
 */
@Composable
fun PictureCard(gameId: Long, item: PlayItem.Picture, playing: Boolean, onPlay: () -> Unit, onOpen: () -> Unit) {
    val s = Story.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp)).background(Color.Black)
                .border(1.dp, s.line, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) {
            when {
                item.isVideo && playing -> {
                    VideoPlayer(gameId, item.asset, Modifier.fillMaxSize())
                    FullScreenButton(Modifier.align(Alignment.TopEnd), onOpen)
                }
                item.isVideo -> VideoPoster(gameId, item, Modifier.fillMaxSize().clickable(onClick = onPlay))
                item.animation != null && playing -> {
                    AnimatedFrames(gameId, item.animation!!, Modifier.fillMaxSize().clickable(onClick = onPlay))
                    FullScreenButton(Modifier.align(Alignment.TopEnd), onOpen)
                }
                item.animation != null -> Box(Modifier.fillMaxSize().clickable(onClick = onPlay), contentAlignment = Alignment.Center) {
                    AsyncImage(GameImage(gameId, item.asset), item.caption(), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    Box(Modifier.size(56.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.PlayArrow, "Play animation", Modifier.size(34.dp), tint = Color.White)
                    }
                }
                item.stage != null -> StageView(gameId, item.stage!!, Modifier.fillMaxSize().clickable(onClick = onOpen))
                else -> AsyncImage(GameImage(gameId, item.asset), item.caption(), Modifier.fillMaxSize().clickable(onClick = onOpen), contentScale = ContentScale.Fit)
            }
        }
        Row(Modifier.padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (item.isVideo || item.animation != null) Icon(Icons.Outlined.Movie, null, Modifier.size(13.dp), tint = s.accentText)
            if (item.animation != null) Text("Animation · ${item.frameCount} frames ·", style = MaterialTheme.typography.labelSmall, color = s.accentText)
            Text(item.caption(), style = MaterialTheme.typography.labelSmall, color = s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun FullScreenButton(modifier: Modifier, onOpen: () -> Unit) {
    Box(modifier.padding(8.dp).size(36.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.55f)).clickable(onClick = onOpen), contentAlignment = Alignment.Center) {
        Icon(Icons.Outlined.Fullscreen, "Full screen", Modifier.size(20.dp), tint = Color.White)
    }
}

/** A video before it plays: its still if the game has one, a big play button on top. */
@Composable
private fun VideoPoster(gameId: Long, item: PlayItem.Picture, modifier: Modifier) {
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        item.poster?.let { AsyncImage(GameImage(gameId, it), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        Box(Modifier.size(56.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.PlayArrow, "Play", Modifier.size(34.dp), tint = Color.White)
        }
    }
}

/** Image-only alternatives of one moment, side by side. */
@Composable
fun VariantStrip(gameId: Long, item: PlayItem.Pictures, onOpen: (Int) -> Unit) {
    val s = Story.colors
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Outlined.Collections, null, Modifier.size(15.dp), tint = s.accentText)
            Text(if (item.related) "${item.items.size} more picture${if (item.items.size == 1) "" else "s"} from this moment" else "${item.items.size} picture variants · depend on earlier choices", style = MaterialTheme.typography.labelMedium, color = s.accentText)
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(item.items, key = { i, p -> "$i:${p.asset}" }) { i, p ->
                Column(Modifier.width(240.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(Color.Black)
                            .border(1.dp, s.line, RoundedCornerShape(12.dp)).clickable { onOpen(i) },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (p.isVideo) VideoPoster(gameId, p, Modifier.fillMaxSize())
                        else if (p.stage != null) StageView(gameId, p.stage!!, Modifier.fillMaxSize())
                        else AsyncImage(GameImage(gameId, p.asset), p.caption(), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    }
                    Text(p.caption(), style = MaterialTheme.typography.labelSmall, color = s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}


/** Full screen: swipe between the pictures loaded in the reader, pinch / double-tap to zoom. */
@Composable
fun PictureViewer(gameId: Long, pictures: List<PlayItem.Picture>, start: Int, onGoTo: ((PlayItem.Picture) -> Unit)? = null, onClose: () -> Unit) {
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        val pager = rememberPagerState(initialPage = start.coerceIn(0, (pictures.size - 1).coerceAtLeast(0))) { pictures.size }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                val p = pictures[page]
                var zoom by remember { mutableStateOf(1f) }
                var pan by remember { mutableStateOf(Offset.Zero) }
                // not zoomed, a one-finger swipe goes to the pager (next / previous picture); two
                // fingers zoom, and once zoomed one finger pans
                val zoomNow by androidx.compose.runtime.rememberUpdatedState(zoom)
                Box(
                    Modifier.fillMaxSize()
                        .pointerInput(Unit) { detectTapGestures(onDoubleTap = { if (zoom > 1f) { zoom = 1f; pan = Offset.Zero } else zoom = 2.5f }) }
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                do {
                                    val ev = awaitPointerEvent()
                                    val fingers = ev.changes.count { it.pressed }
                                    if (fingers >= 2 || zoomNow > 1f) {
                                        val zc = ev.calculateZoom(); val pc = ev.calculatePan()
                                        zoom = (zoom * zc).coerceIn(1f, 6f)
                                        pan = if (zoom == 1f) Offset.Zero else pan + pc
                                        ev.changes.forEach { if (it.positionChanged()) it.consume() }
                                    }
                                } while (ev.changes.any { it.pressed })
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (p.isVideo) {
                        // only the visible page plays
                        if (pager.currentPage == page) VideoPlayer(gameId, p.asset, Modifier.fillMaxSize(), withSound = true, controls = true)
                        else VideoPoster(gameId, p, Modifier.fillMaxSize())
                    } else if (p.animation != null && pager.currentPage == page) {
                        AnimatedFrames(gameId, p.animation!!, Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y }, fullSize = true)
                    } else if (p.stage != null) {
                        StageView(gameId, p.stage!!, Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y })
                    } else AsyncImage(
                        GameImage(gameId, p.asset), p.caption(),
                        Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y },
                        contentScale = ContentScale.Fit,
                    )
                }
            }
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${pager.currentPage + 1} / ${pictures.size} · ${pictures.getOrNull(pager.currentPage)?.caption() ?: ""}",
                    Modifier.weight(1f).padding(start = 8.dp), color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val cur = pictures.getOrNull(pager.currentPage)
                if (onGoTo != null && cur != null && cur.e.seq >= 0) androidx.compose.material3.TextButton({ onGoTo(cur) }) { Text("Go to scene", color = Color.White) }
                IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Close", tint = Color.White) }
            }
        }
    }
}
