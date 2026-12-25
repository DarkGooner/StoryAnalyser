package com.storyanalyser.ui.timeline

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Size
import com.storyanalyser.data.PlayItem
import com.storyanalyser.image.GameImage
import kotlin.math.roundToInt

/**
 * A screen composed of layered pictures, drawn the way the game draws it: each picture at its
 * position, scale and opacity on a screen of the game's size, scaled to fit [modifier].
 */
@Composable
fun StageView(gameId: Long, stage: PlayItem.Stage, modifier: Modifier = Modifier) {
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        BoxWithConstraints(Modifier.aspectRatio(stage.w.toFloat() / stage.h).clipToBounds()) {
            val density = LocalDensity.current
            val scale = with(density) { maxWidth.toPx() } / stage.w // screen px per game px
            for (l in stage.layers) StageLayer(gameId, l, scale)
        }
    }
}

@Composable
private fun StageLayer(gameId: Long, l: PlayItem.Stage.Layer, scale: Float) {
    val context = LocalContext.current
    // the picture's real size places it: load it at full size
    val painter = rememberAsyncImagePainter(ImageRequest.Builder(context).data(GameImage(gameId, l.asset)).size(Size.ORIGINAL).crossfade(false).build())
    val state by painter.state.collectAsState()
    val ok = state as? AsyncImagePainter.State.Success ?: run {
        // keep the painter loading: it only starts when drawn
        Image(painter, null, Modifier.requiredSize(1.dp).graphicsLayer { alpha = 0f })
        return
    }
    val iw = ok.result.image.width.toFloat()
    val ih = ok.result.image.height.toFloat()
    val w = iw * l.scaleX / 100f * scale
    val h = ih * l.scaleY / 100f * scale
    if (w <= 0f || h <= 0f) return
    val left = l.x * scale - if (l.origin == 1) w / 2 else 0f
    val top = l.y * scale - if (l.origin == 1) h / 2 else 0f
    Image(
        painter, l.asset.substringAfterLast('/'),
        Modifier
            // placed in game coordinates, partly off screen if the game does so
            .layout { m, _ ->
                val p = m.measure(Constraints.fixed(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1)))
                layout(0, 0) { p.place(left.roundToInt(), top.roundToInt()) }
            }
            .then(
                when (l.blend) { 1 -> BlendMode.Plus; 2 -> BlendMode.Multiply; 3 -> BlendMode.Screen; else -> null }?.let { mode ->
                    Modifier.drawWithContent {
                        val paint = Paint().apply { blendMode = mode; alpha = (l.opacity / 255f).coerceIn(0f, 1f) }
                        drawContext.canvas.saveLayer(Rect(Offset.Zero, size), paint)
                        drawContent()
                        drawContext.canvas.restore()
                    }
                } ?: Modifier.graphicsLayer { alpha = (l.opacity / 255f).coerceIn(0f, 1f) },
            ),
        contentScale = ContentScale.FillBounds,
        alignment = Alignment.TopStart,
    )
}
