package com.storyanalyser.parser.rpgmaker

import com.storyanalyser.parser.rpgmaker.rgss.RgssDecryptingStream
import java.io.InputStream
import java.io.SequenceInputStream

/**
 * Decodes stored asset bytes according to [com.storyanalyser.core.model.AssetRef.decoder].
 * Used lazily by the image loader; never during a scan.
 */
object RpgAssetDecoders {
    /** The first 16 bytes of every PNG file (signature + IHDR chunk header). */
    private val PNG_HEAD = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    )

    fun open(decoder: String?, raw: InputStream): InputStream {
        if (decoder.isNullOrEmpty()) return raw
        val kind = decoder.substringBefore(':')
        val arg = decoder.substringAfter(':', "")
        return when (kind) {
            "rgss" -> RgssDecryptingStream(raw, arg.toLong(16).toInt())
            "rpgmv" -> rpgmv(raw)
            else -> raw
        }
    }

    /**
     * MV/MZ encrypted images (`.rpgmvp`, `.png_`): a 16-byte fake header, then the PNG with its first
     * 16 bytes XOR-ed with the key. Those 16 bytes are always the standard PNG header, so they are
     * restored directly and the key is not needed.
     */
    private fun rpgmv(raw: InputStream): InputStream {
        var skipped = 0L
        while (skipped < 32) {
            val s = raw.skip(32 - skipped)
            if (s <= 0) { if (raw.read() < 0) break; skipped++ } else skipped += s
        }
        return SequenceInputStream(PNG_HEAD.inputStream(), raw)
    }

    fun encryptedImageExtension(path: String): Boolean {
        val l = path.lowercase()
        return l.endsWith(".rpgmvp") || l.endsWith(".png_")
    }
}
