package com.storyanalyser.core.model

/**
 * Identity of a source file for caching and incremental re-scans.
 * For archive members, [path] is `container!/member` and [size]/[modified] describe the member slice
 * combined with the container's own size and mtime, so any change to the archive invalidates them.
 */
data class FileFingerprint(
    val path: String,
    val size: Long,
    val modified: Long,
) {
    /** Stable compact key for storage. */
    val key: String get() = "$path|$size|$modified"
}

enum class AssetKind { IMAGE, SCRIPT, DATA, AUDIO, VIDEO, OTHER }

/** Where the bytes of an asset live. Nothing is read until the asset is displayed. */
sealed interface AssetLocation {
    /** A file directly inside the game file system. */
    data class Loose(val path: String) : AssetLocation

    /**
     * A byte range inside a container file (e.g. a Ren'Py `.rpa` archive).
     * [prefixHex] holds bytes that must be prepended (RPA v3 "prefix" field), hex encoded.
     */
    data class ArchiveSlice(
        val container: String,
        val offset: Long,
        val length: Long,
        val prefixHex: String = "",
    ) : AssetLocation
}

/** A non-script file the UI may want later (character portraits, side images, face sets). */
data class AssetRef(
    /** Logical path relative to the game root, e.g. `images/side eileen happy.png`. */
    val logicalPath: String,
    val kind: AssetKind,
    val location: AssetLocation,
    val size: Long,
    /**
     * How to decode the stored bytes before use, null for plain files. Formats:
     * `rpgmv:<keyHex>` (MV/MZ encrypted image) and `rgss:<fileKeyHex>` (RGSSAD archive member).
     */
    val decoder: String? = null,
)

object AssetKinds {
    private val image = setOf("png", "jpg", "jpeg", "webp", "bmp", "gif", "avif", "rpgmvp", "png_", "jfif", "jpe", "apng", "heic", "heif", "svg", "tga", "tif", "tiff")
    private val audio = setOf("ogg", "mp3", "wav", "opus", "flac", "m4a", "aac", "mid", "midi", "rpgmvo", "rpgmvm", "ogg_", "m4a_")
    private val video = setOf("webm", "mp4", "mkv", "avi", "ogv", "mpg", "mpeg", "m2v", "mov", "m4v", "wmv", "flv", "3gp", "ogm", "asf", "divx", "m2ts", "vob")

    fun extensionOf(path: String): String {
        val slash = path.lastIndexOf('/')
        val dot = path.lastIndexOf('.')
        return if (dot > slash) path.substring(dot + 1).lowercase() else ""
    }

    fun classify(path: String): AssetKind {
        val ext = extensionOf(path)
        return when {
            ext in image -> AssetKind.IMAGE
            ext in audio -> AssetKind.AUDIO
            ext in video -> AssetKind.VIDEO
            else -> AssetKind.OTHER
        }
    }

    /** Audio and video are never opened by the scanner. */
    fun isMedia(path: String): Boolean = classify(path).let { it == AssetKind.AUDIO || it == AssetKind.VIDEO }
}
