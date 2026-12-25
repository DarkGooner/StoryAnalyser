package com.storyanalyser.image

import android.graphics.Bitmap
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import coil3.size.Size
import coil3.transform.Transformation
import com.storyanalyser.data.AssetOpener
import okio.buffer
import okio.source

/** Coil model for an image inside a game (by its logical path). */
data class GameImage(val gameId: Long, val path: String)

class GameImageFetcher(
    private val data: GameImage,
    private val options: Options,
    private val opener: AssetOpener,
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val stream = opener.open(data.gameId, data.path) ?: return null
        return SourceFetchResult(
            source = ImageSource(stream.source().buffer(), options.fileSystem),
            mimeType = null,
            dataSource = DataSource.DISK,
        )
    }

    class Factory(private val opener: AssetOpener) : Fetcher.Factory<GameImage> {
        override fun create(data: GameImage, options: Options, imageLoader: ImageLoader): Fetcher =
            GameImageFetcher(data, options, opener)
    }
}

class GameImageKeyer : Keyer<GameImage> {
    override fun key(data: GameImage, options: Options): String = "game:${data.gameId}:${data.path}"
}

/**
 * Cuts one face out of an RPG Maker face set (4 columns × 2 rows: 144 px cells in MV/MZ,
 * 96 px in VX/VX Ace — derived from the sheet size so both work).
 */
class FaceCrop(private val index: Int) : Transformation() {
    override val cacheKey: String = "face-$index"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        // Only 4×2 sheets (2:1 aspect) are face sets; anything else is a single portrait.
        val ratio = input.width.toFloat() / input.height
        if (ratio < 1.8f || ratio > 2.2f) return input
        val cols = 4
        val rows = 2
        val cw = input.width / cols
        val chh = input.height / rows
        if (cw <= 0 || chh <= 0) return input
        val i = index.coerceIn(0, cols * rows - 1)
        return Bitmap.createBitmap(input, (i % cols) * cw, (i / cols) * chh, cw, chh)
    }
}
