package com.storyanalyser.data

import java.text.Normalizer

/**
 * Which of a game's images probably show a given character, best first — the input for the face
 * finder. Engine-neutral, based on how games name their files:
 * `images/codex/Calista.webp`, `images/characters/lisa/lisa_happy.png`, `side lisa smile.png`,
 * `ep001_calista.webp`, `img/faces/Actor1.png`, declared images (`image lisa happy = "..."`).
 */
object FaceCandidates {
    private val IMAGE = Regex("""(?i)\.(png|jpe?g|webp|bmp|gif|avif)$""")
    private val PORTRAIT_DIRS = listOf("codex", "portrait", "character", "chars", "char", "cast", "profile", "people", "faces", "face",
        "avatar", "bio", "contact", "phone", "gallery_char", "sprites", "sprite", "side", "busts", "bust", "stand", "tachie")
    private val UI_DIRS = setOf("gui", "ui", "icons", "button", "buttons", "frame", "frames", "font", "fonts", "titles", "titles1", "titles2",
        "system", "bg", "bgs", "backgrounds", "parallaxes", "tilesets", "battlebacks", "animations", "particles")
    /** What a portrait file adds to a name glued onto it: `amberbio`, `lisa_pfp2`, `profileLisa`. */
    private val PORTRAIT_AFFIX = Regex("""^(bio|profile|pfp|icon|avatar|portrait|card|face|pic|head|bust|side|stats|info|codex|char)?\d*$""")

    fun tokens(s: String): List<String> = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("""\p{Mn}+"""), "")
        .split(Regex("""[^a-z0-9]+""")).filter { it.isNotEmpty() }

    /**
     * @param names the character's display name plus any other names it is known by (codex title, id)
     * @param imageTags Ren'Py image tags that belong to the character (`define l = Character(image="lisa")`)
     * @param declared image declarations (name → asset)
     */
    fun rank(
        assets: List<String>, names: List<String>, imageTags: List<String>, declared: List<Pair<String, String?>>, limit: Int = 30,
    ): List<String> {
        val nameTokens = names.flatMap { tokens(it) }.filter { it.length >= 3 && it !in GENERIC }.toSet()
        val tagTokens = imageTags.flatMap { tokens(it) }.filter { it.length >= 2 }.toSet()
        if (nameTokens.isEmpty() && tagTokens.isEmpty()) return emptyList()
        val scores = HashMap<String, Int>()
        fun bump(path: String, by: Int) { scores[path] = (scores[path] ?: 0) + by }

        for (a in assets) {
            if (!IMAGE.containsMatchIn(a)) continue
            val l = a.lowercase()
            val file = tokens(a.substringAfterLast('/').substringBeforeLast('.'))
            val dirs = tokens(a.substringBeforeLast('/', ""))
            if (dirs.any { it in UI_DIRS }) continue
            // names glued into one word: "amberbio", "ch3rileychat" (weak unless the rest marks a portrait)
            val glued = file.firstNotNullOfOrNull { t -> nameTokens.firstOrNull { n -> n.length >= 4 && t != n && n in t }?.let { n -> t to n } }
            val gluedPortrait = glued != null && glued.first.split(glued.second).let { parts -> parts.size == 2 && parts.all { PORTRAIT_AFFIX.matches(it) } }
            if (glued != null && file.none { it in nameTokens || it in tagTokens }) {
                var sc = if (gluedPortrait) 70 else 10
                if (PORTRAIT_DIRS.any { d -> dirs.any { it.startsWith(d) } }) sc += 35
                bump(a, sc)
                continue
            }
            val nameHitFile = file.any { it in nameTokens } || file.any { it in tagTokens }
            val nameHitDir = dirs.any { it in nameTokens || it in tagTokens }
            if (!nameHitFile && !nameHitDir) continue
            var sc = 0
            if (nameHitFile) sc += 40
            if (nameHitDir) sc += 30
            if (file.size == 1 && file[0] in nameTokens) sc += 30                   // "Calista.webp"
            if (PORTRAIT_DIRS.any { d -> dirs.any { it.startsWith(d) } }) sc += 35  // codex/, characters/, faces/...
            if (file.firstOrNull() == "side") sc += 25
            if (file.any { it in setOf("neutral", "normal", "default", "smile", "happy", "portrait", "face", "closeup", "close") }) sc += 10
            if (file.any { it in setOf("naked", "nude", "sex", "cum", "blowjob", "bj", "fuck", "night", "dark", "back", "behind", "sleep") }) sc -= 25
            sc -= (file.size - 1).coerceAtMost(8) * 2                                // long CG names are less likely portraits
            bump(a, sc)
        }
        for ((name, asset) in declared) {
            if (asset == null || asset.startsWith("@")) continue
            val t = tokens(name)
            if (t.firstOrNull() in tagTokens || t.firstOrNull() in nameTokens || (t.firstOrNull() == "side" && t.getOrNull(1) in tagTokens + nameTokens)) {
                bump(asset, 45)
            }
        }
        return scores.entries.filter { it.value > 0 }.sortedByDescending { it.value }.take(limit).map { it.key }
    }

    private val GENERIC = setOf("the", "and", "man", "woman", "girl", "boy", "guy", "dr", "mr", "mrs", "ms", "miss", "commander", "captain",
        "lady", "lord", "sir", "name", "char", "character", "unknown", "voice", "mom", "dad", "sis", "bro")
}
