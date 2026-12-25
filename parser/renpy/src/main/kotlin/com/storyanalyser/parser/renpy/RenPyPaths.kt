package com.storyanalyser.parser.renpy

import com.storyanalyser.core.model.AssetKinds
import com.storyanalyser.core.model.CharacterDef
import com.storyanalyser.core.model.ImageDecl

/** Path rules specific to Ren'Py distributions (PC folders, Android APKs). */
object RenPyPaths {
    /**
     * Maps a raw file-system path to the logical game path, or null to ignore the file.
     *
     * * APK builds (RAPT) store files as `assets/x-game/x-script.rpyc`: the `assets/` root and the
     *   `x-` prefix on every component are removed.
     * * The engine's own scripts (`renpy/`), Python libs, caches, saves and translations are ignored.
     */
    fun logical(rawPath: String, includeTranslations: Boolean = false): String? {
        var p = rawPath.replace('\\', '/').trimStart('/')
        if (p.startsWith("assets/")) {
            p = p.removePrefix("assets/").split('/').joinToString("/") { it.removePrefix("x-") }
        }
        val parts = p.split('/')
        val lower = parts.map { it.lowercase() }
        if (lower.isEmpty()) return null
        if (lower[0] in setOf("renpy", "lib", "lib.zip", "__pycache__", "saves", "update", "android", "meta-inf", "res")) return null
        // a Mac bundle wraps the game in *.app/Contents/Resources/autorun/
        if (lower.any { it == "__pycache__" || it == "cache" || it == "saves" }) return null
        if (lower.windowed(2).any { it[0] == "renpy" && it[1] == "common" }) return null
        if (!includeTranslations && lower.windowed(2).any { it[0] == "game" && it[1] == "tl" }) return null
        if (!includeTranslations && lower.size >= 2 && lower[0] == "tl") return null
        return p
    }

    /**
     * For a file under `game/tl/<language>/` (or `tl/<language>/`): the language folder and the
     * logical path. Null for any other file.
     */
    fun translation(rawPath: String): Pair<String, String>? {
        val p = logical(rawPath, includeTranslations = true) ?: return null
        val parts = p.split('/')
        val lower = parts.map { it.lowercase() }
        val at = lower.indices.firstOrNull { i ->
            lower[i] == "tl" && (i == 0 || lower[i - 1] == "game") && i + 2 < parts.size
        } ?: return null
        val lang = parts[at + 1]
        if (lang.equals("None", ignoreCase = true)) return null
        return lang to p
    }

    /** Directory part of a logical path ("game/a.rpa" -> "game"). */
    fun dirOf(path: String): String = path.substringBeforeLast('/', "")

    fun join(dir: String, member: String): String = if (dir.isEmpty()) member else "$dir/$member"

    /** Key used to de-duplicate `x.rpy` and `x.rpyc`. */
    fun scriptKey(path: String): String = path.substringBeforeLast('.').lowercase()
}

/**
 * Chooses an avatar image for each character, following Ren'Py's own conventions:
 * 1. `side <tag> ...` images (shown next to the text box) — the canonical face image;
 * 2. otherwise the character's sprite (`<tag> ...`), preferring neutral expressions.
 *
 * Image names come from `image` statements and from automatic image names of files under
 * `images/` (spaces, `_` and `/` separate attributes, as in `config.automatic_images`).
 */
object RenPyAvatarResolver {
    private val neutralWords = setOf("neutral", "normal", "default", "base", "idle", "smile", "happy")

    fun resolve(
        characters: List<CharacterDef>,
        images: List<ImageDecl>,
        imageAssets: Collection<String>,
    ): Map<String, String> {
        // image name words -> asset path
        val named = ArrayList<Pair<List<String>, String>>()
        val assetsByTail = HashMap<String, String>()
        for (a in imageAssets) {
            val lower = a.lowercase()
            assetsByTail.putIfAbsent(lower.substringAfterLast('/'), a)
            assetsByTail.putIfAbsent(lower.substringAfter("game/"), a)
            assetsByTail.putIfAbsent(lower.substringAfter("images/"), a)
            val rel = lower.substringAfter("images/", missingDelimiterValue = "")
            if (rel.isNotEmpty()) {
                val words = rel.substringBeforeLast('.').split(' ', '_', '/').filter { it.isNotEmpty() }
                if (words.isNotEmpty()) named += words to a
            }
        }
        for (img in images) {
            val asset = img.assetPath?.let { p ->
                val l = p.lowercase()
                assetsByTail[l] ?: assetsByTail[l.substringAfterLast('/')]
            } ?: continue
            named += img.name.lowercase().split(' ').filter { it.isNotEmpty() } to asset
        }

        val out = LinkedHashMap<String, String>()
        for (c in characters) {
            val tag = (c.imageTag ?: c.id).lowercase().split(' ').filter { it.isNotEmpty() }
            if (tag.isEmpty()) continue
            val side = named.filter { (w, _) -> w.size > tag.size && w[0] == "side" && w.subList(1, 1 + tag.size) == tag }
            val sprite = named.filter { (w, _) -> w.size >= tag.size && w.subList(0, tag.size) == tag }
            val best = pick(side, tag.size + 1) ?: pick(sprite, tag.size)
            if (best != null) out[c.id] = best
        }
        return out
    }

    private fun pick(cands: List<Pair<List<String>, String>>, tagLen: Int): String? =
        cands.minWithOrNull(
            compareBy<Pair<List<String>, String>> { (w, _) ->
                val attrs = w.drop(tagLen)
                when {
                    attrs.isEmpty() -> 0
                    attrs.any { it in neutralWords } -> 1
                    else -> 2
                }
            }
                .thenBy { it.first.size }
                .thenBy { it.second },
        )?.second

    fun isImage(path: String) = AssetKinds.classify(path) == com.storyanalyser.core.model.AssetKind.IMAGE
}
