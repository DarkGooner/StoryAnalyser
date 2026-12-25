package com.storyanalyser.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Scale
import coil3.toBitmap
import com.storyanalyser.StoryApp
import com.storyanalyser.data.CgResolver
import com.storyanalyser.image.GameImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.FloatBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.exp

/**
 * Rates a game's pictures on the phone with a small image model (Marqo nsfw-image-detection-384,
 * a ViT-tiny fine-tuned to tell explicit images from safe ones; Apache-2.0, 5.6M parameters, int8,
 * 6 MB). The scores feed the adult-scene finder: a scene told in mild words but explicit pictures, a
 * flashback, a dream or a phone photo is found by its pictures.
 *
 * Nothing leaves the phone. Runs in the background; already rated pictures are skipped, so it can
 * be stopped and resumed.
 */
class PictureCheck(private val app: StoryApp) {
    private val env by lazy { OrtEnvironment.getEnvironment() }
    private val session: OrtSession by lazy {
        val bytes = (app as android.content.Context).resources.assets.open("models/nsfw-image.onnx").use { it.readBytes() }
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(maxOf(1, minOf(4, Runtime.getRuntime().availableProcessors() - 1)))
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        env.createSession(bytes, opts)
    }

    /** Probability that the picture is explicit, 0..1; null if it can't be read. */
    suspend fun score(gameId: Long, asset: String): Float? = withContext(Dispatchers.Default) {
        val bmp = load(gameId, asset) ?: return@withContext null
        val input = NsfwInput.fromBitmap(bmp)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, NsfwInput.SIZE.toLong(), NsfwInput.SIZE.toLong())).use { t ->
            session.run(mapOf(session.inputNames.first() to t)).use { out ->
                @Suppress("UNCHECKED_CAST")
                val logits = (out[0].value as Array<FloatArray>)[0]
                NsfwInput.nsfwProbability(logits)
            }
        }
    }

    private suspend fun load(gameId: Long, asset: String): Bitmap? {
        val req = ImageRequest.Builder(app).data(GameImage(gameId, asset))
            .size(NsfwInput.SIZE, NsfwInput.SIZE).scale(Scale.FILL).precision(Precision.INEXACT)
            .allowHardware(false).memoryCacheKey("nsfwcheck:$gameId:$asset").build()
        val r = SingletonImageLoader.get(app).execute(req) as? SuccessResult ?: return null
        return runCatching { r.image.toBitmap() }.getOrNull()
    }

    /**
     * Rates every picture the story shows (videos by their still) that isn't rated yet, saving as
     * it goes, then finds the adult scenes again with the new scores. [status] gets progress text.
     */
    suspend fun run(gameId: Long, status: (String) -> Unit) {
        val (story, extras) = app.repository.galleryPictures(gameId)
        val done = app.irStore.readPictureScores(gameId)
        val todo = (story + extras).map { it.poster?.takeIf { _ -> CgResolver.VIDEO.containsMatchIn(it.asset) } ?: it.asset }
            .filter { !CgResolver.VIDEO.containsMatchIn(it) && it !in done }.distinct()
        val batch = LinkedHashMap<String, Float>()
        var explicit = 0
        for ((i, a) in todo.withIndex()) {
            coroutineContext.ensureActive()
            if (i % 5 == 0) status("Checking pictures · ${i + 1} of ${todo.size}" + if (explicit > 0) " · $explicit explicit" else "")
            val p = runCatching { score(gameId, a) }.getOrNull() ?: -1f // unreadable: not retried
            batch[a] = p
            if (p >= 0.7f) explicit++
            if (batch.size >= 50) { app.irStore.appendPictureScores(gameId, batch); batch.clear() }
        }
        app.irStore.appendPictureScores(gameId, batch)
        status("Finding adult scenes with the picture scores")
        app.scanner.refreshAdultScenes(gameId)
        // scenes only the pictures tell are put to the AI too, when it has read this story
        if (app.repository.adultNotes(gameId)?.complete == true) app.db.scanDao().game(gameId)?.let { app.adultReading.start(it) }
    }

    companion object {
        /** Background job key per game. */
        fun jobKey(gameId: Long) = -1_000_000L - gameId
    }
}

/** The model's input and output, kept apart from Android so it can be checked on the JVM. */
object NsfwInput {
    const val SIZE = 384

    /** Shorter side to [SIZE], centre crop, RGB scaled to -1..1 (mean 0.5, std 0.5), CHW. */
    fun fromBitmap(src: Bitmap): FloatArray {
        val scale = SIZE.toFloat() / minOf(src.width, src.height)
        val w = maxOf(SIZE, (src.width * scale).toInt()); val h = maxOf(SIZE, (src.height * scale).toInt())
        val scaled = if (src.width == w && src.height == h) src else Bitmap.createScaledBitmap(src, w, h, true)
        val px = IntArray(SIZE * SIZE)
        scaled.getPixels(px, 0, SIZE, (w - SIZE) / 2, (h - SIZE) / 2, SIZE, SIZE)
        return fromPixels(px)
    }

    fun fromPixels(px: IntArray): FloatArray {
        val n = SIZE * SIZE
        val out = FloatArray(3 * n)
        for (i in 0 until n) {
            val c = px[i]
            out[i] = (((c shr 16) and 0xFF) / 255f - 0.5f) / 0.5f
            out[n + i] = (((c shr 8) and 0xFF) / 255f - 0.5f) / 0.5f
            out[2 * n + i] = ((c and 0xFF) / 255f - 0.5f) / 0.5f
        }
        return out
    }

    /** Labels are [NSFW, SFW]. */
    fun nsfwProbability(logits: FloatArray): Float {
        val m = maxOf(logits[0], logits[1])
        val a = exp((logits[0] - m).toDouble()); val b = exp((logits[1] - m).toDouble())
        return (a / (a + b)).toFloat()
    }
}
