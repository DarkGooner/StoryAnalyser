package com.storyanalyser.face

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.storyanalyser.StoryApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A possible picture of a character: a square crop around a detected face (or a best guess). */
class FaceSuggestion(val asset: String, val crop: Bitmap, val detected: Boolean)

/**
 * Finds faces of a character in the game's own images: ranks images by name (see
 * [com.storyanalyser.data.FaceCandidates]), runs the on-device ML Kit face detector on them and
 * emits square face crops, best first. The user confirms each one ("Is this Lisa?").
 *
 * When the detector finds nothing (stylised art, silhouettes) the top candidates are offered as
 * head-and-shoulders crops instead, so the user still gets something to choose from.
 */
class FaceFinder(private val app: StoryApp) {

    private val detector: FaceDetector? by lazy {
        runCatching {
            FaceDetection.getClient(
                FaceDetectorOptions.Builder()
                    .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                    .setMinFaceSize(0.06f)
                    .build(),
            )
        }.getOrNull()
    }

    fun suggestions(gameId: Long, key: String, maxFaces: Int = 10): Flow<FaceSuggestion> = flow {
        val candidates = app.repository.faceCandidates(gameId, key)
        var found = 0
        val undetected = ArrayList<Pair<String, Bitmap>>()
        for (asset in candidates) {
            if (found >= maxFaces) break
            val bmp = decode(gameId, asset) ?: continue
            val faces = detect(bmp)
            if (faces.isEmpty()) {
                if (undetected.size < 4) undetected += asset to bmp else bmp.recycle()
                continue
            }
            // largest faces first; at most two per image (group shots rarely help)
            for (r in faces.sortedByDescending { it.width() * it.height() }.take(2)) {
                emit(FaceSuggestion(asset, cropAround(bmp, r), detected = true))
                found++
            }
        }
        if (found == 0) for ((asset, bmp) in undetected) emit(FaceSuggestion(asset, portraitCrop(bmp), detected = false))
    }.flowOn(Dispatchers.Default)

    /** Saves the chosen crop as the character's picture. */
    suspend fun accept(gameId: Long, key: String, s: FaceSuggestion) {
        val f = kotlinx.coroutines.withContext(Dispatchers.IO) {
            val dir = File(app.filesDir, "avatars").apply { mkdirs() }
            File(dir, "${gameId}_${key.hashCode()}_face_${System.currentTimeMillis()}.png").also { out ->
                out.outputStream().use { s.crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        app.repository.setCustomAvatar(gameId, key, f.path)
    }

    private suspend fun decode(gameId: Long, asset: String): Bitmap? = runCatching {
        val bytes = app.assets.open(gameId, asset)?.use { it.readBytes() } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1024) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    private suspend fun detect(bmp: Bitmap): List<Rect> {
        val d = detector ?: return emptyList()
        return suspendCancellableCoroutine { cont ->
            runCatching {
                d.process(InputImage.fromBitmap(bmp, 0))
                    .addOnSuccessListener { faces -> if (cont.isActive) cont.resume(faces.map { it.boundingBox }.filter { it.width() >= 24 }) }
                    .addOnFailureListener { if (cont.isActive) cont.resume(emptyList()) }
            }.onFailure { if (cont.isActive) cont.resume(emptyList()) }
        }
    }

    /** Square crop with room around the face (hair, chin), scaled to 384 px. */
    private fun cropAround(bmp: Bitmap, r: Rect): Bitmap {
        val side = (max(r.width(), r.height()) * 1.9f).roundToInt().coerceAtMost(min(bmp.width, bmp.height))
        val cx = r.centerX(); val cy = r.centerY() - r.height() / 10
        val x = (cx - side / 2).coerceIn(0, bmp.width - side)
        val y = (cy - side / 2).coerceIn(0, bmp.height - side)
        return Bitmap.createScaledBitmap(Bitmap.createBitmap(bmp, x, y, side, side), 384, 384, true)
    }

    /** No face found: the upper-middle square, where heads usually are in portraits and sprites. */
    private fun portraitCrop(bmp: Bitmap): Bitmap {
        val side = min(bmp.width, (bmp.height * 0.6f).roundToInt()).coerceAtLeast(1)
        val x = (bmp.width - side) / 2
        return Bitmap.createScaledBitmap(Bitmap.createBitmap(bmp, x, 0, side, min(side, bmp.height)), 384, 384, true)
    }
}
