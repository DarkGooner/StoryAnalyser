package com.storyanalyser.ui.timeline

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.toBitmap
import com.storyanalyser.StoryApp
import com.storyanalyser.image.GameImage
import com.storyanalyser.ui.theme.Story
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * An animated (ATL) image: the game's frame sequence, decoded once at a reduced size and looped.
 * Ren'Py animations are usually 20-25 fps (`pause 0.04`-`0.05`).
 */
@Composable
fun AnimatedFrames(gameId: Long, animation: Int, modifier: Modifier = Modifier, fullSize: Boolean = false, frameMs: Long = 45) {
    val context = LocalContext.current
    val app = context.applicationContext as StoryApp
    var frames by remember(gameId, animation) { mutableStateOf<List<ImageBitmap>>(emptyList()) }
    var total by remember(gameId, animation) { mutableIntStateOf(0) }
    var index by remember(gameId, animation) { mutableIntStateOf(0) }
    LaunchedEffect(gameId, animation, fullSize) {
        val files = app.repository.animationFrames(gameId, animation)
        total = files.size
        // keep the decoded set around 40-60 MB: smaller frames for long animations
        val width = when {
            fullSize && files.size <= 60 -> 1280
            files.size <= 40 -> 960
            files.size <= 90 -> 720
            else -> 480
        }
        val loader = coil3.SingletonImageLoader.get(context)
        val out = ArrayList<ImageBitmap>(files.size)
        for (f in files) {
            if (!isActive) return@LaunchedEffect
            val r = loader.execute(
                ImageRequest.Builder(context).data(GameImage(gameId, f)).size(width, width * 9 / 16).precision(Precision.INEXACT)
                    .allowHardware(false).memoryCacheKey("anim:$gameId:$f:$width").build(),
            )
            val bmp: Bitmap = (r as? SuccessResult)?.image?.toBitmap() ?: continue
            out += bmp.asImageBitmap()
            if (out.size == 1 || out.size % 8 == 0) frames = out.toList()
        }
        frames = out.toList()
    }
    LaunchedEffect(frames.size == total && total > 0) {
        while (isActive) {
            delay(frameMs)
            val n = frames.size
            if (n > 0) index = (index + 1) % n
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        frames.getOrNull(index.coerceAtMost(frames.size - 1))?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        if (total == 0 || frames.size < total) LinearProgressIndicator(
            progress = { if (total == 0) 0f else frames.size / total.toFloat() },
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp),
            color = Story.colors.accent, trackColor = Story.colors.line,
        )
    }
}
