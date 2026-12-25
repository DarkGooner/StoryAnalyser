package com.storyanalyser.data

/**
 * Turns what a `scene` / `show` statement (or an RPG Maker picture command) names into the image
 * file it displays, so the reader can show CGs inline. Engine-neutral rules:
 *
 * * Ren'Py declared images: `image ep001_tents = "images/ep001/tents.webp"` (animated images use
 *   their first frame), with trailing attributes dropped for sprites (`lisa happy` → `lisa`).
 * * Ren'Py automatic images: any file under an `images/` folder is defined by its file name
 *   (`images/ep001/ep001_tents.webp` → `ep001_tents`), spaces/underscores both accepted.
 * * Literal paths and names inside expressions: `scene "cg/01.png"`, `eye_blink("ep001_tents_celine")`,
 *   `Movie(play="intro.webm")`.
 * * RPG Maker: `picture X` → `img/pictures/X.*` or `Graphics/Pictures/X.*` (encrypted copies too),
 *   `parallax X` → parallaxes, `movie X` → movies.
 */
class CgResolver(assets: List<String>, declared: List<Pair<String, String?>>) {
    /** What to show: [asset] (picture, GIF, or video) and, for a video, a still to show before it plays. */
    data class Resolved(val asset: String, val poster: String? = null, val frames: List<String>? = null)

    private val videoByBase = HashMap<String, String>()
    private val all = assets
    private val byLower = HashMap<String, String>().apply { assets.forEach { putIfAbsent(it.lowercase(), it) } }
    private val declaredByName = HashMap<String, String>()
    private val autoByName = HashMap<String, String>()
    private val byFolderAndBase = HashMap<String, String>() // "pictures/cg_01" -> path
    /** `image a = "b"` and ATL blocks whose frames are other images: a -> b */
    private val aliasByName = HashMap<String, String>()
    /** ATL animations: image name -> frames as declared (paths or `@name`) */
    private val animByName = HashMap<String, List<String>>()
    private val animResolved = HashMap<String, List<String>>()
    private val byFileName = HashMap<String, MutableList<String>>().apply { assets.forEach { getOrPut(it.lowercase().substringAfterLast('/')) { ArrayList(1) } += it } }

    init {
        for ((name, asset) in declared) {
            val a = asset ?: continue
            if (a.startsWith(ANIM)) {
                val frames = a.removePrefix(ANIM).split('*').filter { it.isNotBlank() }
                if (frames.isEmpty()) continue
                animByName.putIfAbsent(norm(name), frames)
                val first = frames[0]
                if (first.startsWith("@")) aliasByName.putIfAbsent(norm(name), first.substring(1))
                else resolvePath(first)?.let { declaredByName.putIfAbsent(norm(name), it) }
                continue
            }
            if (a.startsWith("@")) { aliasByName.putIfAbsent(norm(name), a.substring(1)); continue }
            // "<video>|<poster>" for Movie images
            val parts = a.split('|').mapNotNull { resolvePath(it) }
            if (parts.isNotEmpty()) declaredByName.putIfAbsent(norm(name), parts.joinToString("|"))
        }
        for (a in assets) {
            val l = a.lowercase()
            if (!MEDIA.containsMatchIn(l)) continue
            val base = l.substringAfterLast('/').substringBeforeLast('.')
            if ("/images/" in "/$l" || l.startsWith("images/")) {
                autoByName.putIfAbsent(norm(base), a)
                autoByName.putIfAbsent(norm(base.replace('_', ' ')), a)
                // older automatic-image setups also use the folders as tags: images/bg/room.png → "bg room"
                val rel = l.substringAfter("images/").substringBeforeLast('.')
                if ('/' in rel) {
                    autoByName.putIfAbsent(norm(rel.replace('/', ' ')), a)
                    autoByName.putIfAbsent(norm(rel.replace('/', ' ').replace('_', ' ')), a)
                    autoByName.putIfAbsent(norm(rel.replace('/', '_')), a)
                }
            }
            val folder = l.substringBeforeLast('/', "").substringAfterLast('/')
            byFolderAndBase.putIfAbsent("$folder/$base", a)
            if (VIDEO.containsMatchIn(l) && !l.contains("/gui/")) videoByBase.putIfAbsent(base, a)
        }
    }

    /**
     * What a statement shows. A still that has a video twin with the same name (Ren'Py games often
     * declare `image x = Movie(play="movies/x.webm")` with `images/x.webp` as its still) plays the
     * video, with the still as poster; a name that only exists as a video resolves to the video.
     */
    fun resolveMedia(text: String, isShow: Boolean): Resolved? {
        val raw = resolve(text, isShow)
        if (raw != null && !VIDEO.containsMatchIn(raw)) animationOf(text, isShow)?.let { return Resolved(it.first(), frames = it) }
        if (raw != null && '|' in raw) return Resolved(raw.substringBefore('|'), poster = raw.substringAfter('|'))
        val found = raw
        if (found != null) {
            if (VIDEO.containsMatchIn(found)) return Resolved(found)
            val twin = videoByBase[found.lowercase().substringAfterLast('/').substringBeforeLast('.')]
            return if (twin != null) Resolved(twin, poster = found) else Resolved(found)
        }
        // only a video carries the name (no still, no declaration we could read)
        val name = LITERAL.find(text)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } } ?: text.trim().substringBefore(' ')
        return videoByBase[name.lowercase().substringAfterLast('/').substringBeforeLast('.')]?.let { Resolved(it) }
    }

    /** The file for a statement's image text, or null. */
    fun resolve(text: String, isShow: Boolean): String? {
        val t = text.trim()
        if (t.isEmpty()) return null
        // RPG Maker
        rpgm(t)?.let { return it }
        // literals inside expressions first: eye_blink("x"), Movie(play="x.webm"), "cg/01.png"
        val literals = LITERAL.findAll(t).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toList()
        for (lit in literals) byNameOrPath(lit, isShow)?.let { return it }
        if (literals.isNotEmpty() || '(' in t) return null
        return byNameOrPath(t.removePrefix("expression ").trim(), isShow)
    }

    private fun byNameOrPath(c: String, isShow: Boolean, depth: Int = 0): String? {
        // formatted names ("cg_travel%s.webp" % n, "cg_{}".format(n)): first file that fits the pattern
        if (FORMAT.containsMatchIn(c)) return byPattern(c)
        if ('/' in c || MEDIA.containsMatchIn(c.lowercase())) resolvePath(c)?.let { return it }
        val n = norm(c)
        declaredByName[n]?.let { return it }
        autoByName[n]?.let { return it }
        autoByName[norm(c.replace('_', ' '))]?.let { return it }
        if (depth < 6) aliasByName[n]?.let { target -> byNameOrPath(target, isShow, depth + 1)?.let { return it } }
        if (isShow) {
            // sprites: drop trailing attributes one by one (`lisa happy casual` → `lisa happy` → `lisa`)
            var words = n.split(' ')
            while (words.size > 1) {
                words = words.dropLast(1)
                val k = words.joinToString(" ")
                (declaredByName[k] ?: autoByName[k])?.let { return it }
            }
        }
        return null
    }

    /** The frames of an animated (ATL) image the statement shows, resolved to files; null if not animated. */
    fun animationOf(text: String, isShow: Boolean): List<String>? {
        if (animByName.isEmpty()) return null
        val t = text.trim().removePrefix("expression ").trim()
        val literals = LITERAL.findAll(t).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toList()
        for (c in literals.ifEmpty { listOf(t) }) {
            var n = norm(c)
            repeat(6) {
                framesFor(n)?.let { return it }
                n = aliasByName[n]?.let(::norm) ?: return@repeat
            }
            if (isShow) {
                var words = norm(c).split(' ')
                while (words.size > 1) { words = words.dropLast(1); framesFor(words.joinToString(" "))?.let { return it } }
            }
        }
        return null
    }

    private fun framesFor(n: String): List<String>? {
        animResolved[n]?.let { return it.takeIf { f -> f.size >= 2 } }
        val raw = animByName[n] ?: return null
        val out = raw.mapNotNull { f -> if (f.startsWith("@")) byNameOrPath(f.substring(1), false) else resolvePath(f) }
            .filter { !VIDEO.containsMatchIn(it) }.distinct()
        animResolved[n] = out
        return out.takeIf { it.size >= 2 }
    }

    /** Pictures and videos in order of their path, with the path in lower case. */
    private val sorted by lazy { all.filter { MEDIA.containsMatchIn(it.lowercase()) }.sorted().map { it to it.lowercase() } }
    private val patterned = HashMap<String, String?>()

    private fun byPattern(c: String): String? = if (c in patterned) patterned[c] else run {
        val parts = c.lowercase().split(FORMAT)
        val rx = Regex(parts.joinToString(".*?") { Regex.escape(it) } + "$")
        // every fixed part must be there: a quick look before the pattern
        sorted.firstOrNull { (_, l) -> parts.all { it in l } && (rx.containsMatchIn(l) || rx.containsMatchIn(l.substringAfterLast('/').substringBeforeLast('.'))) }?.first
    }.also { patterned[c] = it }

    private fun resolvePath(p: String): String? {
        val l = p.lowercase().trim().removePrefix("/")
        byLower[l]?.let { return it }
        byLower["game/$l"]?.let { return it }
        byLower["game/images/$l"]?.let { return it }
        byLower["images/$l"]?.let { return it }
        // same file under another root (archives, www/)
        return byFileName[l.substringAfterLast('/')]?.firstOrNull { it.lowercase().endsWith("/$l") }
    }

    private val byBase by lazy { all.groupBy { it.lowercase().substringAfterLast('/').substringBeforeLast('.') } }

    private fun rpgm(t: String): String? {
        val m = RPGM.matchEntire(t) ?: return null
        val name = m.groupValues[2].trim().lowercase()
        val folders = when (m.groupValues[1]) { "picture" -> listOf("pictures"); "parallax" -> listOf("parallaxes"); else -> listOf("movies") }
        for (f in folders) byFolderAndBase["$f/$name"]?.let { return it }
        // sub-folders in names ("CG/scene1")
        val base = name.substringAfterLast('/')
        return byBase[base]?.firstOrNull { a -> val l = a.lowercase(); folders.any { "/$it/" in l } }
    }

    private fun norm(s: String) = s.trim().lowercase().replace(SPACES, " ")

    companion object {
        private val LITERAL = Regex(""""([^"]+)"|'([^']+)'""")
        private val FORMAT = Regex("""%[sd0-9.]*[sd]|\{[^}]*\}""")
        private val SPACES = Regex("""\s+""")
        private val RPGM = Regex("""^(picture|parallax|movie)\s+(.+)$""")
        /** Matches the parser's `CharacterExpr.ANIM_PREFIX`. */
        const val ANIM = "anim*"
        val MEDIA = Regex("""\.(png|jpe?g|webp|bmp|gif|avif|rpgmvp|png_|webm|ogv|mp4|m4v|mov|mkv|avi|mpg|mpeg|wmv|flv|jfif|jpe|apng|heic|heif|svg|m2v|3gp|ogm|asf|divx|m2ts|vob)$""")
        val VIDEO = Regex("""(?i)\.(webm|ogv|mp4|m4v|mov|mkv|avi|mpg|mpeg|wmv|flv|m2v|3gp|ogm|asf|divx|m2ts|vob)$""")
    }
}
