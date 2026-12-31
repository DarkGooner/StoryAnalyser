package com.storyanalyser.domain

/**
 * Finds the sex scenes of a story and says what kind they are, from what the game itself shows:
 *
 * * the words of the lines (explicit words weigh most, then suggestive ones, moans and hearts);
 * * the pictures and videos shown with them (`ep4_lisa_bj_07.webm`, `sex3`, `nude`...);
 * * the names of the labels they are in (`lisa_sex`, `h_scene`...);
 * * replay sections (`$ renpy.end_replay()`): the game's own gallery of scenes;
 * * blocks behind an adult-content switch (`if persistent.nsfw:`, `if lewd_mode:`...).
 *
 * The score is smoothed over a few lines, so one crude joke is not a scene; a scene is a run where
 * it stays high, widened to the scene change before it and after it.
 */
object Lewd {
    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)

    /** Word patterns and their weight; a line's weight is their sum, capped. */
    private val terms: List<Pair<Regex, Float>> = listOf(
        rx("""\b(blow ?jobs?|hand ?jobs?|tit ?(jobs?|fuck\w*)|boob ?jobs?|foot ?jobs?|paizuri|deep ?throat\w*|cream ?pie\w*|cowgirl|doggy ?style|missionary position|cunnilingus|fellatio|gang ?bang\w*|threesome|foursome|orgy|orgies)\b""") to 2.2f,
        rx("""\b(ahegao|nakadashi|oppai|manko|chinpo|chikubi|futanari|futa|tentacles?|bareback|impregnat\w*|breed\w*|precum|pre-cum|creampied|cervix|ovipositor|mind ?breaks?|free ?use|glory ?holes?|pegg(ing|ed)|strap-?ons?|lactat\w*|breast ?milk|face ?fuck\w*|throat ?fuck\w*|bukkake|milfs?|harem|cuckold\w*|cuckqueans?|netorare|netori|blackmail\w*|double penetration|spitroast\w*|rim ?jobs?|rimming|fisting|gokkun|oviposit\w*|inflation|edging|orgasm denial|crossdress\w*|sissy|maledom|bondage|spank(?:ing|ed)|facesit\w*|chastity|aphrodisiacs?|knotting|knotted|mating press|throat ?pies?|snowballing|scissoring|nuru|mpreg|bimbofication|blindfold\w*)\b""") to 1.6f,
        rx("""\b(cocks?|penis(es)?|pussy|pussies|cunts?|clit(oris)?|vagina[ls]?|labia|dildos?|vibrators?|butt ?plugs?)\b""") to 1.6f,
        Regex("""\bdicks?\b""") to 1.2f, // lower case only: "Dick" is a common name
        rx("""\b(cum|cums|cumming|cummed|cumshots?|orgasm\w*|climax(es|ed|ing)?|ejaculat\w*|semen|sperm|squirt\w*|masturbat\w*|jerk(ing|ed)? (me |him |myself |yourself )?off|finger(ing|ed)? (myself|yourself|herself|her|me|you))\b""") to 1.6f,
        rx("""\bfuck(ing|ed|s)? (me|her|him|you|my|your|them)\b.{0,30}\b(hard|harder|deep|deeper|inside|now|again|good|so|raw)\b""") to 1.6f,
        rx("""\b(fuck(ing|ed)? (my|your|her|his) (ass|butt|pussy|mouth|face|throat|tits)|inside (me|her|you|my|your)|in my (mouth|ass|pussy)|on my (face|tits|chest)|spread (your|my|her) (legs|pussy|cheeks)|(on|get on) (your|my) knees|ride (me|you|him|his|your)|so (deep|big|hard|tight|wet)|(you|it)'?re? so (big|hard|tight|wet))\b""") to 1.0f,
        rx("""\b(tits|titties|nipples?|areolas?|erect(ion|ed)?|hard-?on|boners?|balls deep|anal|anus|asshole|condoms?|horny|aroused|lewd|naked|nude|nudity|topless|pantiless|bare (breasts?|ass|pussy))\b""") to 0.9f,
        rx("""\b(moan(s|ed|ing)?|groan(s|ed|ing)?|thrust(s|ed|ing)?|pound(s|ed|ing)? (me|her|you|into)|licks?|licking|licked|suck(s|ed|ing)?|swallow(s|ed|ing)?|sex|sexy|slut\w*|whore\w*|breasts?|boobs?|panties|lingerie|thong|undress\w*|strip(s|ped|ping)?|grope[sd]?|groping|fondl\w*|caress\w*|stroke[sd]?|stroking)\b""") to 0.5f,
        rx("""\b(fuck\w*)\b""") to 0.15f,
        rx("""\b(harder|deeper|faster|don'?t stop|i'?m (close|coming)|gonna cum|feels? so good|wet|ass|kiss(es|ed|ing)?|make out|making out)\b""") to 0.25f,
    )
    /** "Ahh~", "Mmmh!", "Nngh..." — a line that is only a moan. */
    private val moan = rx("""^\W*(\*\w+\*\s*)?(([a-z]{1,2}-)*(a+h*n*|a+h+|o+h+|u+h*n+|m+h*n*|h+m+n*|h+n+g*|n+g*h*|h+a+h*|f+u+c*k*|y+e+s+|nn+|hn+|ah+n)[\s,.!?~…\-]*){1,6}[♥❤]*\W*$""")
    /** Sound and action cues of sex scenes: *Moan*, *Slurp*, *Smooch*... */
    private val action = rx("""\*\s*(moan\w*|slurp\w*|lick\w*|suck\w*|pant\w*|gasp\w*|gag\w*|gulp\w*|plap\w*|slap\w*|squelch\w*|squish\w*|shlick\w*|splurt\w*|thrust\w*|pump\w*|smooch\w*|kiss\w*|mwah\w*|chu\w*|nibble\w*|bite\w*|bites lip|squirt\w*|spurt\w*|cum\w*|orgasm\w*)\s*\*""")
    private val hearts = Regex("""[♥❤💕💗]""")
    private val markup = Regex("""\{[^}]*\}|\[[^\]]*\]""")

    /**
     * Word stems at least one of which every weighted pattern needs: most lines have none, and a few
     * `indexOf`s are far cheaper than the patterns (an analysis reads hundreds of thousands of lines).
     */
    private val stems = listOf(
        "cock", "dick", "puss", "cunt", "clit", "vagin", "labia", "dildo", "vibrat", "plug", "cum", "orgas", "climax", "ejacul",
        "semen", "sperm", "squirt", "masturb", "jerk", "finger", "fuck", "inside", "in my", "on my", "spread", "knees", "ride",
        "so ", "'re", "tit", "nipple", "areol", "erect", "hard", "boner", "balls", "anal", "anus", "ass", "condom", "horny",
        "arous", "lewd", "naked", "nude", "topless", "bare", "moan", "groan", "thrust", "pound", "lick", "suck", "swallow", "sex",
        "slut", "whore", "breast", "boob", "pantie", "linger", "thong", "undress", "strip", "grope", "groping", "fondl", "caress",
        "strok", "deep", "fast", "stop", "close", "coming", "feel", "wet", "kiss", "make out", "making out", "blow", "job",
        "paizuri", "throat", "cream", "cowgirl", "doggy", "missionary", "cunnil", "fellat", "gang", "threesome", "foursome", "orgy",
        "orgies", "pantiless", "*", "♥", "❤", "💕", "💗",
        "ahegao", "nakadashi", "oppai", "manko", "chinpo", "chikubi", "futa", "tentacl", "bareback", "impregnat", "breed",
        "precum", "pre-cum", "cervix", "ovipos", "mind break", "mindbreak", "free use", "freeuse", "glory", "pegging", "pegged",
        "strap-on", "strapon", "lactat", "breast milk", "facefuck", "face fuck", "throatfuck", "throat fuck", "netorare", "hotwife",
        "bukkake", "milf", "harem", "cuckold", "blackmail", "netori", "spitroast", "rimming", "rimjob", "fisting", "gokkun",
        "oviposit", "inflation", "edging", "denial", "crossdress", "sissy", "maledom", "bondage", "spank", "double penetration", "dp",
        "facesit", "chastity", "cuckquean", "aphrodis", "knotting", "knotted", "mating press", "throatpie", "snowball",
        "scissor", "nuru", "mpreg", "bimbo", "blindfold", "gape", "cosplay",
    )

    private fun mayMatter(lower: String): Boolean {
        if (lower.length <= 40) return true // short lines can be moans
        for (st in stems) if (lower.contains(st)) return true
        return false
    }

    /** How sexual one line reads, 0 (not at all) to 3. */
    fun lineWeight(raw: String): Float {
        if (!mayMatter(raw.lowercase())) return 0f
        val t = if ('{' in raw || '[' in raw) markup.replace(raw, "") else raw
        if (t.isBlank()) return 0f
        var w = 0f
        for ((r, v) in terms) {
            val m = r.toPattern().matcher(t) // a third match changes nothing
            if (m.find()) w += v * if (m.find()) 2 else 1
        }
        if (moan.matches(t)) w += 0.6f
        val acts = action.findAll(t).map { it.groupValues[1].lowercase() }.toList()
        if (acts.isNotEmpty()) w += if (acts.all { it.startsWith("kiss") || it.startsWith("smooch") || it.startsWith("mwah") || it.startsWith("chu") }) 0.3f else 0.7f
        if (hearts.containsMatchIn(t)) w += 0.5f
        return minOf(w, 3f)
    }

    /** A moan or a sex sound/action cue: what a scene has and a conversation about sex doesn't. */
    fun isSound(raw: String): Boolean {
        if (raw.length > 60 && '*' !in raw && '♥' !in raw && '❤' !in raw) return false
        val t = if ('{' in raw || '[' in raw) markup.replace(raw, "") else raw
        if (moan.matches(t) || hearts.containsMatchIn(t)) return true
        return action.findAll(t).any { m -> val a = m.groupValues[1].lowercase(); !(a.startsWith("kiss") || a.startsWith("smooch") || a.startsWith("mwah") || a.startsWith("chu")) }
    }

    /** Explicit enough on its own (a line that names a sex act or body part). */
    fun isExplicit(text: String) = lineWeight(text) >= 1.5f

    private val mediaTokens = mapOf(
        "sex" to 1.0f, "fuck" to 1.0f, "fucking" to 1.0f, "bj" to 1.0f, "blowjob" to 1.0f, "hj" to 0.8f, "handjob" to 1.0f,
        "tj" to 0.7f, "titjob" to 1.0f, "titfuck" to 1.0f, "paizuri" to 1.0f, "fj" to 0.6f, "footjob" to 1.0f, "cowgirl" to 1.0f,
        "rcowgirl" to 1.0f, "doggy" to 1.0f, "doggystyle" to 1.0f, "missionary" to 1.0f, "anal" to 1.0f, "cum" to 1.0f,
        "cumshot" to 1.0f, "creampie" to 1.0f, "facial" to 0.6f, "orgasm" to 1.0f, "nude" to 0.8f, "naked" to 0.8f,
        "lewd" to 0.8f, "hscene" to 1.0f, "ero" to 0.6f, "xxx" to 1.0f, "porn" to 1.0f, "strip" to 0.5f, "striptease" to 0.8f,
        "masturbate" to 1.0f, "masturbation" to 1.0f, "fingering" to 1.0f, "cunni" to 1.0f, "cunnilingus" to 1.0f,
        "oral" to 0.8f, "deepthroat" to 1.0f, "threesome" to 1.0f, "orgy" to 1.0f, "gangbang" to 1.0f, "penetration" to 1.0f,
        "pussy" to 1.0f, "dick" to 0.6f, "cock" to 1.0f, "boobs" to 0.6f, "tits" to 0.7f, "topless" to 0.7f, "lick" to 0.6f,
        "suck" to 0.6f, "69" to 0.4f, "gal" to 0.4f, "gallery" to 0.4f, "replay" to 0.4f, "recollection" to 0.4f, "breed" to 0.8f, "grope" to 0.6f, "kiss" to 0.3f, "makeout" to 0.4f,
        "tentacle" to 1.0f, "tentacles" to 1.0f, "futa" to 1.0f, "futanari" to 1.0f, "ahegao" to 1.0f, "nakadashi" to 1.0f,
        "ntr" to 0.8f, "netorare" to 1.0f, "netori" to 1.0f, "mindbreak" to 1.0f, "freeuse" to 1.0f, "gloryhole" to 1.0f, "pegging" to 1.0f,
        "lactation" to 0.9f, "breeding" to 0.8f, "bondage" to 0.8f, "bdsm" to 0.8f,
        "bukkake" to 1.0f, "harem" to 0.7f, "ahegao" to 1.0f, "spitroast" to 1.0f, "rimming" to 1.0f, "rimjob" to 1.0f,
        "dp" to 0.8f, "fisting" to 1.0f, "squirt" to 0.8f, "oviposition" to 1.0f, "inflation" to 0.7f, "scat" to 1.0f,
        "deepthroat" to 1.0f, "footjob" to 1.0f, "gokkun" to 1.0f, "bareback" to 0.7f, "spanking" to 0.7f, "sissy" to 0.8f,
        "facesitting" to 1.0f, "chastity" to 0.8f, "cuckquean" to 1.0f, "knotting" to 1.0f, "mpreg" to 1.0f,
        "nuru" to 0.8f, "scissoring" to 1.0f, "bimbo" to 0.7f,
    )
    private val tokenSplit = Regex("""[^a-z0-9]+""")

    /** How sexual a picture or label name reads (`ep4_lisa_bj_07.webm` → 1). */
    fun nameWeight(path: String): Float {
        val name = path.substringAfterLast('/').substringBeforeLast('.').lowercase()
        val toks = tokenSplit.split(name).filter { it.isNotEmpty() }.map { it.trimEnd('0', '1', '2', '3', '4', '5', '6', '7', '8', '9').ifEmpty { it } }
        var w = 0f
        for ((i, t) in toks.withIndex()) {
            w = maxOf(w, mediaTokens[t] ?: 0f)
            if (t == "h" && toks.getOrNull(i + 1) == "scene") w = maxOf(w, 1f)
        }
        // camel case and glued words: "LisaBlowjob", "sexscene"
        if (w == 0f) for ((k, v) in mediaTokens) if (k.length >= 5 && k in name) w = maxOf(w, v * 0.8f)
        return w
    }

    /** A line that gives someone's age as under 18. "21 years old" does not match. */
    val minorCue = rx("""\b(?:only\s+)?(?:1[0-7]|[1-9])\s*(?:years?\s*old|yo)\b|\bunder\s*-?\s*18\b|\b(?:high|middle)\s+school\b|\b(?:ninth|tenth|eleventh)\s+grade\b|\bunderage\b""")

    /** A condition that switches adult content on: `persistent.nsfw`, `lewd_mode`, `adult_patch`... */
    val gate = rx("""\b\w*(nsfw|lewd|adult|uncensor\w*|xxx|porn|explicit|hscene|h_scene|sex_?scenes?|ero_?mode)\w*\b""")

    /** A replay section ends here (Ren'Py). */
    val replayEnd = Regex("""renpy\.end_replay\s*\(""")

}

/** What the finder reads: one stored timeline row. */
data class SceneRow(
    val seq: Long,
    val kind: TimelineKind,
    val text: String,
    val speaker: String? = null,
    /** The label the row belongs to. */
    val label: String? = null,
    /** Picture shown by a SCENE/SHOW row, if any. */
    val image: String? = null,
    val endSeq: Long? = null,
    /** [Lewd.lineWeight] of the text, when it was worked out beforehand. */
    val weight: Float? = null,
)

/** A stretch of the story found to be a sex scene. */
data class AdultSpan(
    val start: Long,
    val end: Long,
    val score: Float,
    val certain: Boolean,
    /** Which signals agreed: text, pictures, label, replay, switch. */
    val signals: Set<String>,
)

/**
 * Reads the timeline in story order (one pass, only numbers kept per line) and returns the
 * stretches that read as sex scenes.
 */
class AdultSceneFinder {
    /** Development: why each scene was found. */
    var debug: StringBuilder? = null
    private val seqs = ArrayList<Long>()
    private val lex = ArrayList<Float>()
    private val media = ArrayList<Float>()
    /** The picture on screen at each line (index into [assetNames], -1 none). */
    private val lineAsset = ArrayList<Int>()
    private val assetIds = HashMap<String, Int>()
    private val assetNames = ArrayList<String>()
    /** How many times each picture is shown. */
    private val assetShows = ArrayList<Int>()
    private var curAsset = -1
    private val prior = ArrayList<Float>() // label name, replay, switch
    private val flags = ArrayList<Int>()   // 1 replay, 2 label name, 4 switch, 8 moan/sound
    private val breaks = HashSet<Int>()    // a scene change before this line
    private val hardBreaks = HashSet<Int>() // a new label or a choice before this line
    /** A replay ended before this line: scenes never run across it. */
    private val walls = HashSet<Int>()
    private var pendingWall = false
    private var curMedia = 0f
    private var curLabel: String? = null
    private var labelHint = 0f
    private val replayLabels = HashSet<String>()
    private val gates = ArrayList<LongRange>()
    private var pendingBreak: Long? = null
    private var pendingHard = false

    /** Labels that end a replay section: the whole label is a scene from the game's own gallery. */
    fun replayLabel(name: String) { replayLabels += name }

    private val replayStarts = HashSet<String>()
    /** Replay sections, as line index ranges: from a gallery label to the end of its replay. */
    private val replaySpans = ArrayList<IntRange>()
    private var replayFrom = -1
    private var replayLines = 0

    /**
     * Labels the game's scene gallery replays (`Replay("lisa_bj")`, `replay_items = [...]`): each
     * starts a scene that runs to `renpy.end_replay()`.
     */
    fun replayStart(name: String) { replayStarts += name }

    /**
     * Pictures already seen in sex scenes: shown again elsewhere (a flashback, a dream, a phone
     * photo), they mark that part too.
     */
    fun adultPictures(assets: Collection<String>) { adultAssets += assets }
    private val adultAssets = HashSet<String>()

    /**
     * Books: prose describes the moans games write out ("she moaned"), so an explicit paragraph with
     * such a word counts as a sound line.
     */
    var prose = false
    private val notSexual = Regex("""\bsperm[\s-]+(?:whales?|oil|candles?)\b|\bspermaceti\b""", RegexOption.IGNORE_CASE)
    private val sentenceSplit = Regex("""(?<=[.!?…])\s+""")

    /**
     * A paragraph is weighed by its most explicit sentences, not by the sum of all its words: a long
     * paragraph about something else picks up stray words that a dialogue line never would.
     */
    private fun proseWeight(text: String): Float {
        val t = notSexual.replace(text, " ")
        val games = if (t.length < 160) Lewd.lineWeight(t) else {
            val w = sentenceSplit.split(t).map { Lewd.lineWeight(it) }.sortedDescending()
            w.getOrElse(0) { 0f } + 0.5f * w.getOrElse(1) { 0f } + 0.25f * w.getOrElse(2) { 0f }
        }
        // the words novels use, capped so one long paragraph cannot make a scene alone
        val novel = minOf(ProseLewd.weight(t), 3.5f)
        return maxOf(games, novel) + 0.25f * minOf(games, novel)
    }

    private val proseSound = Regex("""\b(?:moan|gasp|groan|whimper|pant|cri(?:ed|es)\s+out|scream)\w*""", RegexOption.IGNORE_CASE)

    /** Picture scores from the on-device image check (asset → 0..1 explicit). */
    fun pictureScores(scores: Map<String, Float>) { imageScores = scores }
    private var imageScores: Map<String, Float> = emptyMap()

    private fun closeReplay() {
        if (replayFrom >= 0 && seqs.size - 1 >= replayFrom) replaySpans += replayFrom until seqs.size
        replayFrom = -1; replayLines = 0
    }

    fun feed(r: SceneRow) {
        when (r.kind) {
            TimelineKind.LABEL -> {
                val name = r.label ?: r.text
                if (name in replayStarts) { closeReplay(); replayFrom = seqs.size }
                curLabel = r.label ?: r.text
                labelHint = Lewd.nameWeight(r.text)
                pendingBreak = r.seq; pendingHard = true
            }
            TimelineKind.CODE -> if (Lewd.replayEnd.containsMatchIn(r.text)) { pendingWall = true; if (replayFrom >= 0) closeReplay() }
            TimelineKind.SCENE, TimelineKind.SHOW -> {
                val img = r.image
                if (img != null) {
                    val id = assetIds.getOrPut(img) { assetNames += img; assetShows += 0; assetNames.size - 1 }
                    assetShows[id] = assetShows[id] + 1
                    curAsset = id
                } else if (r.kind == TimelineKind.SCENE) curAsset = -1
                val w = if (img == null) 0f else maxOf(
                    Lewd.nameWeight(img),
                    if (img in adultAssets) 1f else 0f,
                    // the image check: 0.5 is unsure, above it counts more the surer it is
                    ((imageScores[img] ?: 0f) - 0.5f).coerceAtLeast(0f) * 2.4f,
                )
                if (r.kind == TimelineKind.SCENE) { pendingBreak = r.seq; curMedia = w }
                else if (r.image != null) curMedia = w
            }
            TimelineKind.MENU -> { pendingBreak = r.seq; pendingHard = true }
            TimelineKind.IF, TimelineKind.BRANCH -> if (r.endSeq != null && Lewd.gate.containsMatchIn(r.text) && !r.text.trim().startsWith("not ")) gates += r.seq..r.endSeq
            TimelineKind.SAY, TimelineKind.NARRATION -> {
                val i = seqs.size
                seqs += r.seq
                lex += if (prose) proseWeight(r.text) else r.weight ?: Lewd.lineWeight(r.text)
                media += curMedia
                lineAsset += curAsset
                var f = 0; var p = 0f
                val lab = r.label ?: curLabel
                if (lab != null && lab in replayLabels) { f = f or 1; p += 0.3f }
                if (labelHint > 0f) { f = f or 2; p += 0.4f * labelHint }
                if (gates.any { r.seq in it }) { f = f or 4; p += 0.4f }
                if (Lewd.isSound(r.text) || (prose && proseSound.containsMatchIn(r.text) && lex[i] >= 1f)) f = f or 8
                if (prose && ProseLewd.act(notSexual.replace(r.text, " "))) f = f or 16
                if (prose && ProseLewd.intimate(r.text)) f = f or 32
                if (replayFrom >= 0) { f = f or 1; p += 0.15f; if (++replayLines > 1500) closeReplay() }
                prior += p; flags += f
                if (pendingWall) { walls += i; hardBreaks += i; breaks += i; pendingWall = false }
                if (pendingBreak != null) { breaks += i; if (pendingHard) hardBreaks += i }
                pendingBreak = null; pendingHard = false
            }
            else -> Unit
        }
    }

    /** The word weight of the line at [seq], as read by [feed] (-1 if it wasn't a line). */
    fun weightOf(seq: Long): Float {
        var lo = 0; var hi = seqs.size - 1
        while (lo <= hi) { val m = (lo + hi) ushr 1; val v = seqs[m]; if (v < seq) lo = m + 1 else if (v > seq) hi = m - 1 else return lex[m] }
        return -1f
    }

    /**
     * After a first [spans]: pictures shown inside the sure scenes and rarely anywhere else (CGs,
     * not backgrounds) mark every other place they appear — flashbacks, dreams, a photo on a phone.
     * Call [spans] again afterwards.
     */
    fun reusePictures(first: List<AdultSpan>): Int {
        val sure = first.filter { it.certain }
        if (sure.isEmpty()) return 0
        val starts = sure.map { it.start }.toLongArray()
        fun inSure(seq: Long): Boolean { var k = java.util.Arrays.binarySearch(starts, seq); if (k < 0) k = -k - 2; return k >= 0 && seq <= sure[k].end }
        val inside = IntArray(assetNames.size)
        val seenAt = IntArray(assetNames.size) { -1 }
        for (i in seqs.indices) {
            val a = lineAsset[i]
            if (a < 0 || seenAt[a] == i) continue
            if (inSure(seqs[i]) && (i == 0 || lineAsset[i - 1] != a)) inside[a]++
            seenAt[a] = i
        }
        var marked = 0
        for (i in seqs.indices) {
            val a = lineAsset[i]
            if (a < 0 || media[i] >= 1f) continue
            if (inside[a] >= 1 && assetShows[a] <= 6 && inside[a] * 3 >= assetShows[a]) { media[i] = 1f; marked++ }
        }
        return marked
    }

    private val wallSeqs: LongArray by lazy { walls.map { seqs[it] }.sorted().toLongArray() }
    private fun wallBetween(a: Long, b: Long): Boolean {
        var k = java.util.Arrays.binarySearch(wallSeqs, a + 1); if (k < 0) k = -k - 1
        return k < wallSeqs.size && wallSeqs[k] <= b
    }

    fun spans(): List<AdultSpan> {
        val n = seqs.size
        if (n == 0) return emptyList()
        // the line's weight: its words, the picture on screen, the label/replay/switch it is in
        val w = FloatArray(n) { lex[it] + 0.8f * media[it] + prior[it] }
        // windowed sum over 10 lines
        val pre = FloatArray(n + 1); for (i in 0 until n) pre[i + 1] = pre[i] + w[i]
        val strongPre = IntArray(n + 1); for (i in 0 until n) strongPre[i + 1] = strongPre[i] + if (lex[i] >= 1f) 1 else 0
        fun win(a: Int, b: Int) = pre[b] - pre[a]
        // a strongly sexual picture (named so, rated so by the image check, or seen in a sex scene)
        val picPre = IntArray(n + 1); for (i in 0 until n) picPre[i + 1] = picPre[i] + if (media[i] >= 0.9f) 1 else 0
        val soundPre = IntArray(n + 1); for (i in 0 until n) soundPre[i + 1] = soundPre[i] + if (flags[i] and 8 != 0) 1 else 0
        // books: a paragraph where the sex itself happens
        val actPre = IntArray(n + 1); for (i in 0 until n) actPre[i + 1] = actPre[i] + if (flags[i] and 16 != 0) 1 else 0
        val intimatePre = IntArray(n + 1); for (i in 0 until n) intimatePre[i + 1] = intimatePre[i] + if (flags[i] and 32 != 0) 1 else 0
        // sex happening: explicit lines close together, or explicit lines with moans, or sexual
        // pictures; flirting and innuendo have the words but not that density
        val hot = BooleanArray(n) { i ->
            val a = maxOf(0, i - 6); val b = minOf(n, i + 8)
            val sum = win(a, b); val strong = strongPre[b] - strongPre[a]; val snd = soundPre[b] - soundPre[a]
            (sum >= 4.5f && strong >= 3) || (sum >= 3.5f && strong >= 2 && snd >= 1) || (sum >= 3.5f && picPre[b] - picPre[a] >= 4) ||
                (prose && sum >= 3f && strong >= 2 && (actPre[b] - actPre[a] >= 1 || intimatePre[b] - intimatePre[a] >= 2))
        }
        val out = ArrayList<AdultSpan>()
        var i = 0
        while (i < n) {
            if (!hot[i]) { i++; continue }
            var j = i
            while (true) {
                var k = j + 1
                while (k < n && !hot[k] && k - j <= 7 && k !in walls) k++
                // a quiet gap with a new label or choice in it ends the scene
                val gapBreak = k - j > 3 && (j + 1..k).any { it in hardBreaks }
                if (k < n && hot[k] && !gapBreak && (j + 1..k).none { it in walls }) j = k else break
            }
            // widen to the scene change before and after (the lead-up and the end of the scene)
            // the window reaches a few lines past the scene: the scene itself starts and ends with sexual lines
            val runEnd = j
            while (i < j && w[i] < 0.25f) i++
            while (j > i && w[j] < 0.25f) j--
            // games that change the picture every few lines make every picture a "scene change": a new
            // label or a choice is the real start, a picture change only when there's none near
            var a = -1
            run { var b = i; while (b >= 0 && i - b <= 30) { if (b in hardBreaks) { a = b; break }; if (b < i && lex[b] >= 1f) break; b-- } }
            if (a < 0) run { var b = i; while (b >= 0 && i - b <= 14) { if (b in breaks) { a = b; break }; b-- } }
            if (a < 0) a = maxOf(0, i - 3)
            // never back across the end of a replay
            for (x in i downTo a) if (x in walls) { a = x; break }
            // the end: the next label or choice if close, else when it goes quiet
            var z = j
            run {
                var b = j + 1; var quiet = 0
                while (b < n && b - j <= 12) {
                    if (b in hardBreaks) break
                    quiet = if (w[b] < 0.25f) quiet + 1 else 0
                    if (quiet >= 4) break
                    z = b; b++
                }
            }
            val strong = strongPre[j + 1] - strongPre[i]
            val lexSum = (i..j).sumOf { lex[it].toDouble() }.toFloat()
            val mediaLines = (i..j).count { media[it] >= 0.6f }
            val f = (i..j).fold(0) { acc, x -> acc or flags[x] }
            val signals = LinkedHashSet<String>()
            if (strong >= 2) signals += "text"
            if (mediaLines >= 2) signals += "pictures"
            if (f and 2 != 0) signals += "label"
            if (f and 1 != 0) signals += "replay"
            if (f and 4 != 0) signals += "switch"
            val sounds = (i..j).count { flags[it] and 8 != 0 }
            // only words: a conversation about sex reads much the same, so it takes more
            val strongPics = picPre[j + 1] - picPre[i]
            val acts = actPre[j + 1] - actPre[i]
            val accepted = if (strongPics >= 4 && (lexSum >= 1f || sounds >= 1)) true
                else if (prose && ((acts >= 1 && lexSum >= 3.5f && strong >= 2) || (intimatePre[j + 1] - intimatePre[i] >= 2 && lexSum >= 4f && strong >= 2))) true
                else if (signals.size >= 2) (lexSum >= 5f && strong >= 3) || (lexSum >= 3f && strong >= 2)
                else (lexSum >= 6f && strong >= 3 && (sounds >= 1 || strong >= 6))
            debug?.appendLine("run ${seqs[i]}-${seqs[j]} widened ${seqs[a]}-${seqs[z]} lines=${z - a + 1} strong=$strong accepted=$accepted")
            if (accepted && (z - a + 1 >= 5 || (prose && z - a + 1 >= 3))) {
                val certain = signals.size >= 3 || (strong >= 6 && signals.size >= 2) || strong >= 12
                out += AdultSpan(seqs[a], seqs[z], lexSum + mediaLines * 0.8f, certain, signals)
            }
            i = runEnd + 1
        }
        // the game's own replay gallery: each replayed section with any sign of sex is a scene, from
        // its label to where the replay ends (catches scenes told in mild words or by pictures alone)
        closeReplay()
        for (r0 in replaySpans) {
            if (r0.isEmpty()) continue
            // a replay runs on into the story when the game ends it elsewhere: the scene ends with its
            // last sexual line or picture
            val lastHot = r0.lastOrNull { lex[it] >= 1f || media[it] >= 0.9f || flags[it] and 8 != 0 } ?: continue
            val r = r0.first..minOf(r0.last, lastHot + 6)
            // a long stretch of story that happens to start at a gallery label: the scenes in it are
            // found line by line instead
            if (r.last - r.first > 300) continue
            val lexSum = r.sumOf { lex[it].toDouble() }.toFloat()
            val strong = r.count { lex[it] >= 1f }
            val mediaLines = r.count { media[it] >= 0.6f }
            val sounds = r.count { flags[it] and 8 != 0 }
            if (lexSum < 1.5f && mediaLines < 2 && sounds < 2) continue
            val signals = linkedSetOf("replay")
            if (strong >= 1) signals += "text"
            if (mediaLines >= 2) signals += "pictures"
            debug?.appendLine("replay ${seqs[r.first]}-${seqs[r.last]} lines=${r.last - r.first + 1}")
            out += AdultSpan(seqs[r.first], seqs[r.last], lexSum + mediaLines * 0.8f, strong >= 2 || mediaLines >= 3 || sounds >= 3, signals)
        }
        out.sortBy { it.start }
        // spans that touch: one scene
        val merged = ArrayList<AdultSpan>()
        for (s in out) {
            val last = merged.lastOrNull()
            if (last != null && s.start <= last.end + 1 && !wallBetween(last.end, s.start)) {
                merged[merged.size - 1] = AdultSpan(last.start, maxOf(last.end, s.end), last.score + s.score, last.certain || s.certain || (s.signals + last.signals).size >= 3, last.signals + s.signals)
            } else merged += s
        }
        return merged
    }
}

/** Kinds of scene, for the tabs of the adult-scenes screen. A scene can have several. */
enum class AdultCategory(val label: String, val group: String) {
    SOLO("Solo / masturbation", "Who"),
    COUPLE("Couple", "Who"),
    THREESOME("Threesome", "Who"),
    GROUP("Group / gangbang", "Who"),
    LESBIAN("Lesbian", "Who"),
    GAY("Gay", "Who"),
    MMF("MMF", "Who"),
    FFM("FFM", "Who"),
    ORAL("Oral", "Acts"),
    VAGINAL("Vaginal", "Acts"),
    ANAL("Anal", "Acts"),
    HANDS_BREASTS_FEET("Hand, breast & foot", "Acts"),
    CREAMPIE("Creampie", "Acts"),
    FACIAL("Facial / cumshot", "Acts"),
    DP("Double penetration", "Acts"),
    BUKKAKE("Bukkake", "Acts"),
    TOYS("Toys", "Acts"),
    RIMMING("Rimming", "Acts"),
    ROUGH("Rough", "Acts"),
    FEET("Feet", "Acts"),
    FOREPLAY("Kissing & foreplay", "Acts"),
    VOYEUR("Voyeurism", "Themes"),
    PUBLIC("Exhibitionism / public", "Themes"),
    BDSM("BDSM / domination", "Themes"),
    PREGNANCY("Pregnancy / breeding", "Themes"),
    INCEST("Family", "Themes"),
    CHEATING("Cheating", "Themes"),
    CUCKOLD("Cuckold / NTR", "Themes"),
    NONCON("Non-consent / dubious", "Themes"),
    TENTACLE("Tentacles", "Themes"),
    MONSTER("Monster / non-human", "Themes"),
    FUTA("Futanari", "Themes"),
    FEMDOM("Femdom", "Themes"),
    CORRUPTION("Corruption / mind break", "Themes"),
    LACTATION("Lactation", "Themes"),
    FREEUSE("Free use", "Themes"),
    SWINGING("Swinging / hotwife", "Themes"),
    GLORYHOLE("Glory hole", "Themes"),
    PETPLAY("Pet play", "Themes"),
    WATERSPORTS("Watersports", "Themes"),
    MILF("MILF", "Themes"),
    HAREM("Harem", "Themes"),
    BLACKMAIL("Blackmail", "Themes"),
    HUMILIATION("Humiliation", "Themes"),
    CAUGHT("Caught / walked in on", "Themes"),
    MALEDOM("Maledom", "Themes"),
    CNC("Consensual non-consent", "Themes"),
    INTOX("Intoxication", "Themes"),
    SQUIRT("Squirting", "Acts"),
    SIXTYNINE("69", "Acts"),
    SPITROAST("Spitroast", "Acts"),
    BAREBACK("Bareback", "Acts"),
    RECORDED("Filmed / photographed", "Themes"),
    HYPNOSIS("Hypnosis / mind control", "Themes"),
    BATH("Shower / bath", "Themes"),
    VIRGIN("Virgin / first time", "Themes"),
    NETORI("Netori", "Themes"),
    AHEGAO("Ahegao", "Themes"),
    DEEPTHROAT("Deepthroat", "Acts"),
    GOKKUN("Swallowing", "Acts"),
    FISTING("Fisting", "Acts"),
    OVIPOSITION("Oviposition", "Themes"),
    INFLATION("Inflation", "Themes"),
    SPANKING("Spanking", "Themes"),
    CROSSDRESS("Crossdressing", "Themes"),
    DENIAL("Orgasm denial", "Themes"),
    SLEEP("Sleep", "Themes"),
    PHONE("Phone / cam", "Themes"),
    SCAT("Scat", "Themes"),
    SEXWORK("Sex work", "Themes"),
    BONDAGE("Bondage", "Themes"),
    TEACHER("Teacher", "Themes"),
    BOSS("Boss / workplace", "Themes"),
    TRANSFORM("Transformation", "Themes"),
    SIZE("Size difference", "Themes"),
    PEGGING("Pegging", "Acts"),
    FACESIT("Facesitting", "Acts"),
    FINGERING("Fingering", "Acts"),
    SCISSORING("Scissoring", "Acts"),
    THROATPIE("Throatpie", "Acts"),
    CUMSWAP("Cumswap", "Acts"),
    GAPING("Gaping", "Acts"),
    MATINGPRESS("Mating press", "Acts"),
    MACHINE("Sex machine", "Acts"),
    BREEDING("Breeding", "Themes"),
    CHOKING("Choking", "Themes"),
    CHASTITY("Chastity", "Themes"),
    APHRODISIAC("Aphrodisiac", "Themes"),
    CUCKQUEAN("Cuckquean", "Themes"),
    GANGBANG("Gangbang", "Themes"),
    BIMBO("Bimbo", "Themes"),
    KNOT("Knotting", "Themes"),
    HEAT("In heat", "Themes"),
    MPREG("Mpreg", "Themes"),
    SLAVE("Sex slave", "Themes"),
    OVERSTIM("Overstimulation", "Themes"),
    MASSAGE("Erotic massage", "Themes"),
    STOCKINGS("Stockings", "Themes"),
    LATEX("Latex / leather", "Themes"),
    MARKING("Marking", "Themes"),
    HAIRPULL("Hair pulling", "Themes"),
    BLINDFOLD("Blindfold", "Themes"),
    REMOTE("Remote toy", "Themes"),
    SPIT("Spit", "Themes"),
    WAX("Wax play", "Themes"),
    COSPLAY("Cosplay", "Themes"),
    BODYWRITING("Body writing", "Themes");

    val key: String get() = name.lowercase()

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key }

        /** Names models invent instead of [key]. DeepSeek Flash does this a lot ("ntr", "hotwife"). */
        private val alias = mapOf(
            "ntr" to "cuckold", "netorare" to "cuckold", "cuckolding" to "cuckold", "cuck" to "cuckold", "cheating_ntr" to "cuckold",
            "netori" to "netori", "affair" to "cheating", "infidelity" to "cheating",
            "hotwife" to "swinging", "hot_wife" to "swinging", "netorase" to "swinging", "wife_sharing" to "swinging", "wifesharing" to "swinging",
            "wife_swap" to "swinging", "swing" to "swinging", "swingers" to "swinging", "swap" to "swinging", "swapping" to "swinging",
            "threesomes" to "threesome", "orgy" to "group", "mfm" to "mmf", "fmf" to "ffm",
            "bj" to "oral", "blowjob" to "oral", "handjob" to "hands_breasts_feet", "titjob" to "hands_breasts_feet", "paizuri" to "hands_breasts_feet",
            "footjob" to "feet", "foot_job" to "feet",
            "masturbation" to "solo", "family" to "incest", "incestuous" to "incest", "voyeurism" to "voyeur", "exhibitionism" to "public",
            "bondage" to "bondage", "shibari" to "bondage", "tied_up" to "bondage",
            "pregnant" to "pregnancy", "tentacles" to "tentacle", "futanari" to "futa",
            "mind_break" to "corruption", "mindbreak" to "corruption", "free_use" to "freeuse", "glory_hole" to "gloryhole", "pet_play" to "petplay",
            "watersport" to "watersports", "golden_shower" to "watersports",
            "double_penetration" to "dp", "sex_toy" to "toys", "sex_toys" to "toys", "dildo" to "toys",
            "drunk" to "intox", "drugged" to "intox", "blackmailed" to "blackmail",
            "squirting" to "squirt", "sixty_nine" to "sixtynine", "69" to "sixtynine",
            "bare_back" to "bareback", "no_condom" to "bareback",
            "filmed" to "recorded", "camera" to "recorded",
            "mind_control" to "hypnosis", "hypnotism" to "hypnosis",
            "shower" to "bath", "onsen" to "bath",
            "first_time" to "virgin", "defloration" to "virgin",
            "rough_sex" to "rough", "rimming" to "rimming", "anilingus" to "rimming",
            "spit_roast" to "spitroast", "spitroast" to "spitroast",
            "milf" to "milf", "harem" to "harem", "humiliation" to "humiliation", "degradation" to "humiliation",
            "cnc" to "cnc", "consensual_non_consent" to "cnc", "maledom" to "maledom", "caught" to "caught",
            "ahegao" to "ahegao", "deepthroat" to "deepthroat", "deep_throat" to "deepthroat", "gokkun" to "gokkun",
            "fisting" to "fisting", "fisted" to "fisting", "oviposition" to "oviposition", "ovipositor" to "oviposition", "egg_laying" to "oviposition",
            "inflation" to "inflation", "stomach_bulge" to "inflation", "spanking" to "spanking", "spank" to "spanking",
            "crossdressing" to "crossdress", "crossdress" to "crossdress", "sissy" to "crossdress", "feminization" to "crossdress",
            "edging" to "denial", "orgasm_denial" to "denial", "somnophilia" to "sleep", "sleeping_sex" to "sleep",
            "sexting" to "phone", "camgirl" to "phone", "video_call" to "phone", "scat" to "scat",
            "prostitution" to "sexwork", "escort" to "sexwork", "sex_work" to "sexwork",
            "teacher" to "teacher", "professor" to "teacher", "boss" to "boss", "workplace" to "boss",
            "transformation" to "transform", "gender_bend" to "transform", "genderbend" to "transform",
            "size_difference" to "size", "hyper" to "size", "macro" to "size",
            "pegging" to "pegging", "strapon" to "pegging", "strap_on" to "pegging",
            "facesitting" to "facesit", "face_sitting" to "facesit", "facesit" to "facesit",
            "fingering" to "fingering", "fingered" to "fingering", "scissoring" to "scissoring", "tribadism" to "scissoring",
            "throatpie" to "throatpie", "throat_pie" to "throatpie",
            "cumswap" to "cumswap", "cum_swap" to "cumswap", "snowballing" to "cumswap", "snowball" to "cumswap",
            "gaping" to "gaping", "gape" to "gaping",
            "mating_press" to "matingpress", "breeding_press" to "matingpress",
            "fuck_machine" to "machine", "sex_machine" to "machine",
            "breeding" to "breeding", "impregnation" to "breeding", "knocked_up" to "breeding",
            "choking" to "choking", "breathplay" to "choking", "breath_play" to "choking",
            "chastity" to "chastity", "cock_cage" to "chastity",
            "aphrodisiac" to "aphrodisiac", "love_potion" to "aphrodisiac",
            "cuckquean" to "cuckquean", "gang_bang" to "gangbang",
            "bimbo" to "bimbo", "bimbofication" to "bimbo",
            "knotting" to "knot", "knotted" to "knot", "in_heat" to "heat", "heat_cycle" to "heat",
            "mpreg" to "mpreg", "male_pregnancy" to "mpreg",
            "sex_slave" to "slave", "slave_training" to "slave",
            "overstimulation" to "overstim", "forced_orgasm" to "overstim", "ruined_orgasm" to "overstim",
            "nuru" to "massage", "erotic_massage" to "massage",
            "pantyhose" to "stockings", "thighhighs" to "stockings", "thigh_highs" to "stockings",
            "latex" to "latex", "catsuit" to "latex",
            "mating_mark" to "marking", "hair_pulling" to "hairpull", "hairpulling" to "hairpull",
            "blindfold" to "blindfold", "remote_vibrator" to "remote", "public_vibrator" to "remote",
            "spit_play" to "spit", "wax_play" to "wax", "cosplay" to "cosplay",
            "body_writing" to "bodywriting", "bodywriting" to "bodywriting",
        )

        /** A kind key from a model, including the names above. */
        fun fromModel(raw: String): AdultCategory? {
            val k = raw.lowercase().trim().replace(Regex("[\\s-]+"), "_").trim('_')
            if (k.isEmpty()) return null
            return of(k) ?: alias[k]?.let { of(it) }
        }
    }
}

/** One line of a found scene, for the classifier. */
data class SpanLine(val speaker: String?, val text: String)

/** What the classifier knows about the cast. */
data class CastInfo(
    val names: Map<String, String>,
    /** +1 female, -1 male, 0 unknown. */
    val gender: Map<String, Int>,
    val protagonist: String?,
    /** Pairs (either order) of characters who are family. */
    val family: Set<Set<String>>,
    /** Characters the protagonist is with (girlfriend, wife, love interest). */
    val partners: Set<String>,
) {
    /** Built once for the cast: finds who is named in a line (names that are also words left out). */
    internal val nameIndex: AdultClassifier.GenderVotes? by lazy { AdultClassifier.GenderVotes(names.filterValues { it.substringBefore(' ').lowercase() !in AdultClassifier.COMMON_WORDS }) }
}

data class SceneClass(val categories: Set<AdultCategory>, val participants: List<String>, val hasMinorCue: Boolean = false)

object AdultClassifier {
    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private val acts: List<Pair<AdultCategory, Regex>> = listOf(
        AdultCategory.ORAL to rx("""\b(blow ?jobs?|bj|deep ?throat\w*|cunnilingus|fellatio|69|suck(s|ed|ing)? (on )?(your|my|his|him|me|it|the) ?(cock|dick|balls|clit|tip)?|lick(s|ed|ing)? (your|my|her|his|me|you) ?(pussy|clit|cock|dick|out)?|eat(s|ing)? (me|her|you) out|in (my|your|her) mouth|taste (you|it|your)|throat ?fuck\w*|face ?fuck\w*|down (my|her|your) throat)\b"""),
        AdultCategory.ANAL to rx("""\b(anal|anus|butt ?plugs?|in (my|your|her) (ass|butt|asshole)|(fuck|fucking|take|taking|pounding) (my|your|her) (ass|butt)|ass ?fuck\w*)\b"""),
        AdultCategory.VAGINAL to rx("""\b(cowgirl|missionary|doggy ?style|(cock|dick|it) (inside|in) (me|you|her|my|your)|inside (my|your|her) (pussy|womb)|fuck(ing|s|ed)? (me|her|you|my pussy)|ride (me|him|you|it|your cock|his cock)|riding (me|him|you|it)|penetrat\w*|thrust\w*)\b"""),
        AdultCategory.HANDS_BREASTS_FEET to rx("""\b(hand ?jobs?|tit ?(jobs?|fuck\w*)|boob ?jobs?|paizuri|foot ?jobs?|stroke[sd]? (your|his|my) (cock|dick)|stroking (your|his|my) (cock|dick)|jerk(s|ed|ing)? (you|him|it) off|between (my|her) (tits|breasts|boobs))\b"""),
        AdultCategory.CREAMPIE to rx("""\b(cream ?pie\w*|cum(ming|s)? (inside|in) (me|you|her|my|your)|fill(ing|ed)? (me|her|you) up|come inside)\b"""),
        AdultCategory.FACIAL to rx("""\b(facial|cum(ming|s)? (on|all over) (my|your|her) (face|tits|chest|body|ass|belly)|cumshot\w*)\b"""),
        AdultCategory.VOYEUR to rx("""\b(peek(ing|ed)?|spy(ing)?|watch(ing|ed)? (them|her|him|us|you)|hidden camera|through the (window|door|keyhole|crack|gap)|caught (them|her|him)|voyeur\w*)\b"""),
        AdultCategory.PUBLIC to rx("""\b(in public|public|someone (might|could|will) (see|hear|catch|walk in)|people (might|could|will) see|outside|on the beach|in the park|in the (car|bathroom|toilet|office|classroom|alley|fitting room|changing room)|exhibition\w*|be caught)\b"""),
        AdultCategory.BDSM to rx("""\b(tie[sd]? (me|you|her|him) up|tied up|bound|bondage|handcuff\w*|blindfold\w*|whip\w*|spank\w*|collar|leash|gag(ged)?|slave|dominat\w*|submissive|choke\w*|punish\w*|obedient|flogg\w*|chastity|ball ?gag)\b"""),
        AdultCategory.PREGNANCY to rx("""\b(pregnan\w*|my womb|your baby|a baby|fill(ed|ing)? my womb)\b"""),
        AdultCategory.NONCON to rx("""\b(rap(e|ed|ing|ist)|against (her|my|your) will|drugg?ed|asleep|sleeping|unconscious|passed out|hypnoti[sz]\w*|mind control\w*|blackmail\w*|no,? (please|stop|don'?t)|stop it!|let (me|her) go|forc(e|ed|ing) (her|me|you|himself))\b"""),
        AdultCategory.SOLO to rx("""\b(masturbat\w*|touch(ing|ed)? (myself|herself|yourself|himself)|finger(ing|ed)? (myself|herself|yourself)|play(ing)? with (myself|herself|yourself)|jerk(ing|ed)? (myself|off)|vibrator|dildo)\b"""),
        AdultCategory.TENTACLE to rx("""\b(tentacles?)\b"""),
        AdultCategory.MONSTER to rx("""\b(succubus(es)?|incubus(es)?|orc cock|goblin cock|slime girl|werewol(f|ves)|minotaur|lamia|beastm(a|e)n|monster (cock|girl|dick)|dragon cock|ovipositor)\b"""),
        AdultCategory.FUTA to rx("""\b(futanari|futa|dickgirls?|girl ?cock|her (cock|dick))\b"""),
        AdultCategory.FEMDOM to rx("""\b(pegg(ing|ed)|strap-?ons?|facesit\w*|sit(ting)? on (his|your) face|dominatrix|female domination)\b"""),
        AdultCategory.CORRUPTION to rx("""\b(mind ?breaks?|mindbreak\w*|brainwash\w*|broken mind)\b"""),
        AdultCategory.LACTATION to rx("""\b(lactat\w*|breast ?milk|milk(ing|ed)? (her|my|your) (tits|breasts|nipples|chest))\b"""),
        AdultCategory.FREEUSE to rx("""\b(free ?use|freeuse|use (me|her|you) whenever|public use)\b"""),
        AdultCategory.SWINGING to rx("""\b(swingers?|hot[\s-]?wif\w*|wife[- ]swaps?|netorase|shar(?:e|ing) (?:his|her|my|your|our) (?:wife|girlfriend|husband|boyfriend|partner))\b"""),
        AdultCategory.GLORYHOLE to rx("""\b(glory ?holes?)\b"""),
        AdultCategory.PETPLAY to rx("""\b(pet ?play|puppy ?play|kitten ?play|petplay|human pet)\b"""),
        AdultCategory.WATERSPORTS to rx("""\b(golden showers?|watersports?|piss(ing|ed)? (on|in|inside) (you|me|her|him|my|your))\b"""),
        AdultCategory.DP to rx("""\b(double penetration|double ?penetrat\w*|both (?:holes|cocks)|two (?:cocks|dicks) at once|dp)\b"""),
        AdultCategory.BUKKAKE to rx("""\b(bukkake)\b"""),
        AdultCategory.TOYS to rx("""\b(dildos?|vibrators?|butt ?plugs?|sex toys?|sybian|magic wand)\b"""),
        AdultCategory.RIMMING to rx("""\b(rim ?jobs?|rimming|anilingus)\b"""),
        AdultCategory.ROUGH to rx("""\b(rough sex|hate ?fuck\w*|pound(?:ing|ed)? (?:me|her|you) (?:hard|into)|fuck(?:ing)? (?:me|her|you) rough)\b"""),
        AdultCategory.FEET to rx("""\b(foot ?jobs?|footjob|suck(?:ing|ed)? (?:my|your|her|his) (?:toes|feet)|between (?:my|her|your) feet)\b"""),
        AdultCategory.CUCKOLD to rx("""\b(cuckold\w*|\bcuck\b|\bntr\b|netorare)\b"""),
        AdultCategory.MILF to rx("""\b(milfs?)\b"""),
        AdultCategory.HAREM to rx("""\b(harems?)\b"""),
        AdultCategory.BLACKMAIL to rx("""\b(blackmail\w*)\b"""),
        AdultCategory.HUMILIATION to rx("""\b(humiliat\w*|degrad(?:e|ed|ing|ation))\b"""),
        AdultCategory.CAUGHT to rx("""\b(walk(?:ed|s)? in on|caught (?:us|them|me|her|him)|got caught)\b"""),
        AdultCategory.MALEDOM to rx("""\b(maledom|male domination)\b"""),
        AdultCategory.CNC to rx("""\b(consensual non[- ]consent|\bcnc\b|rape ?play)\b"""),
        AdultCategory.INTOX to rx("""\b(drunk|wasted|intoxicated|spiked (?:her|his|my) drink|drugg?ed)\b"""),
        AdultCategory.SQUIRT to rx("""\b(squirt(?:s|ed|ing)?)\b"""),
        AdultCategory.SIXTYNINE to rx("""\b(69|sixty[- ]nine)\b"""),
        AdultCategory.SPITROAST to rx("""\b(spit-?roast\w*)\b"""),
        AdultCategory.BAREBACK to rx("""\b(bareback|no condom|without a condom)\b"""),
        AdultCategory.RECORDED to rx("""\b(film(?:ing|ed) (?:us|her|me|you|them)|record(?:ing|ed) (?:us|her|me|you|them)|on camera|hidden camera)\b"""),
        AdultCategory.HYPNOSIS to rx("""\b(hypnoti[sz]\w*|mind control\w*)\b"""),
        AdultCategory.BATH to rx("""\b(in the (?:shower|bath|bathtub|onsen|hot spring)|shower sex)\b"""),
        AdultCategory.VIRGIN to rx("""\b(virgins?|virginity|first time|pop(?:ped|ping)? (?:my|her|your) cherry)\b"""),
        AdultCategory.NETORI to rx("""\b(netori)\b"""),
        AdultCategory.AHEGAO to rx("""\b(ahegao)\b"""),
        AdultCategory.DEEPTHROAT to rx("""\b(deep-?throats?|deepthroating|throat ?fuck\w*)\b"""),
        AdultCategory.GOKKUN to rx("""\b(gokkun|swallow(?:s|ed|ing)? (?:it|your|his|the) cum)\b"""),
        AdultCategory.FISTING to rx("""\b(fisting|fisted)\b"""),
        AdultCategory.OVIPOSITION to rx("""\b(oviposit\w*|egg laying|lay(?:ing|s)? eggs inside)\b"""),
        AdultCategory.INFLATION to rx("""\b(inflation|stomach bulge)\b"""),
        AdultCategory.SPANKING to rx("""\b(spank(?:s|ed|ing)?)\b"""),
        AdultCategory.CROSSDRESS to rx("""\b(cross-?dress\w*|sissy|feminiz\w*)\b"""),
        AdultCategory.DENIAL to rx("""\b(edging|orgasm denial|not allowed to cum|don't cum yet)\b"""),
        AdultCategory.SLEEP to rx("""\b(while (?:she|he|they|i) (?:sleeps|slept|is asleep)|asleep|somnophilia|passed out)\b"""),
        AdultCategory.PHONE to rx("""\b(sext(?:ing|ed)|video call|phone sex|on cam)\b"""),
        AdultCategory.SCAT to rx("""\b(scat|coprophilia)\b"""),
        AdultCategory.SEXWORK to rx("""\b(prostitut\w*|escort|paying (?:her|him|me) for sex|client for the night)\b"""),
        AdultCategory.BONDAGE to rx("""\b(bondage|shibari|tied up|handcuffs?)\b"""),
        AdultCategory.TEACHER to rx("""\b((?:my|her|his|the) (?:teacher|professor))\b"""),
        AdultCategory.BOSS to rx("""\b((?:my|her|his) boss)\b"""),
        AdultCategory.TRANSFORM to rx("""\b(transform(?:s|ed|ation)|gender-?bend\w*|turned into a (?:woman|man|girl|boy))\b"""),
        AdultCategory.SIZE to rx("""\b(size difference|hyper (?:cock|dick|breasts)|giant(?:ess)?|too big to fit)\b"""),
        AdultCategory.PEGGING to rx("""\b(pegg(?:ing|ed)|strap-?ons?)\b"""),
        AdultCategory.FACESIT to rx("""\b(face-?sitt\w*|sat on (?:his|my|your|her) face|sit(?:ting|s)? on (?:his|my|your|her) face)\b"""),
        AdultCategory.FINGERING to rx("""\b(finger(?:ed|ing) (?:her|me|you|my|your|herself|myself|himself)|fingering)\b"""),
        AdultCategory.SCISSORING to rx("""\b(scissoring|tribadism|tribbing)\b"""),
        AdultCategory.THROATPIE to rx("""\b(throat ?pies?)\b"""),
        AdultCategory.CUMSWAP to rx("""\b(cum-?swap(?:ping|ped)?|snowballing)\b"""),
        AdultCategory.GAPING to rx("""\b(gaping (?:hole|ass|pussy|asshole)|gaped (?:open|her|me|you)|ass gape)\b"""),
        AdultCategory.MATINGPRESS to rx("""\b(mating press|breeding press)\b"""),
        AdultCategory.MACHINE to rx("""\b(fuck(?:ing)? machines?|sex machines?)\b"""),
        AdultCategory.BREEDING to rx("""\b(breeding|breed(?:s|ed)? (?:me|her|you|him)|impregnat\w*|knock(?:ed|ing)? (?:me|her|you|him) up)\b"""),
        AdultCategory.CHOKING to rx("""\b(chok(?:e|es|ed|ing) (?:me|her|you|him)|breath ?play|hand(?:s)? (?:around|on) (?:my|her|your|his) (?:throat|neck))\b"""),
        AdultCategory.CHASTITY to rx("""\b(chastity|cock cage)\b"""),
        AdultCategory.APHRODISIAC to rx("""\b(aphrodisiacs?|love potions?)\b"""),
        AdultCategory.CUCKQUEAN to rx("""\b(cuckqueans?)\b"""),
        AdultCategory.GANGBANG to rx("""\b(gang ?bangs?)\b"""),
        AdultCategory.BIMBO to rx("""\b(bimbofication|bimboification|bimbos?)\b"""),
        AdultCategory.KNOT to rx("""\b(knotting|knotted (?:her|me|you|him|inside)|his knot|the knot (?:swelled|swollen|locked|caught))\b"""),
        AdultCategory.HEAT to rx("""\b(in heat|heat cycle|mating season)\b"""),
        AdultCategory.MPREG to rx("""\b(mpreg|male pregnan\w*|pregnant (?:man|husband|boyfriend|male))\b"""),
        AdultCategory.SLAVE to rx("""\b(sex slaves?|kept as (?:a |his |her )?slave|slave training)\b"""),
        AdultCategory.OVERSTIM to rx("""\b(overstimulat\w*|forced orgasms?|ruined orgasms?)\b"""),
        AdultCategory.MASSAGE to rx("""\b(nuru|erotic massage)\b"""),
        AdultCategory.STOCKINGS to rx("""\b(stockings|pantyhose|thigh-?highs|garter belt)\b"""),
        AdultCategory.LATEX to rx("""\b(latex|catsuit|leather (?:corset|lingerie|outfit|harness))\b"""),
        AdultCategory.MARKING to rx("""\b(mating mark|claim(?:ed|ing) (?:me|her|you|him) as|left (?:a|his|her) mark)\b"""),
        AdultCategory.HAIRPULL to rx("""\b(pull(?:ed|ing|s)? (?:on )?(?:my|her|your|his) hair|hair-?pulling)\b"""),
        AdultCategory.BLINDFOLD to rx("""\b(blindfold(?:ed|s|ing)?)\b"""),
        AdultCategory.REMOTE to rx("""\b(remote[- ]controlled (?:vibrator|toy|plug|egg)|public vibrator)\b"""),
        AdultCategory.SPIT to rx("""\b(spit(?:s|ting)? (?:in|into|on) (?:my|her|your|his) (?:mouth|face|tits|chest))\b"""),
        AdultCategory.WAX to rx("""\b(wax play|dripp(?:ed|ing) (?:hot )?wax|candle wax on)\b"""),
        AdultCategory.COSPLAY to rx("""\b(cosplay(?:ing|er|ers)?)\b"""),
        AdultCategory.BODYWRITING to rx("""\b(body writing|wrote on (?:my|her|your) (?:skin|stomach|chest|tits|ass|thigh))\b"""),
    )
    private val groupWords = rx("""\b(gang ?bang\w*|orgy|orgies|foursome|take turns|taking turns|all of (you|them|us)|everyone at once|one after another|group sex)\b""")
    private val threeWords = rx("""\b(threesome|three of us|both of you|you two|you both|share (him|her|you|his cock|me))\b""")
    private val familyWords = rx("""\b((step-?)?(mom|mommy|mother|dad|daddy|father|sis|sister|bro|brother|son|daughter|aunt|auntie|uncle|cousin|niece|nephew)|mama|papa|onee-san|onii-san|onee-chan|onii-chan|oneesan|oniisan|oneechan|oniichan)\b""")
    /** Betrayal. Hotwife / netorase are swinging, not this. */
    private val cheatWords = rx("""\b(cheat(?:ing|ed)?|behind (?:his|her|my|your) back|(?:my|your|his|her) (?:husband|boyfriend|wife|girlfriend|fianc\w*) (?:won'?t|doesn'?t|will never|must(?: not)?|can'?t) know|(?:don'?t|never) tell (?:him|her|them|my)|cuckold\w*|\bcuck\b|\bntr\b|netorare|netori|affair)\b""")
    /** The protagonist (or the couple) agreed to share. */
    private val consentWords = rx("""\b(swing(?:ing|ers?)?|hot[\s-]?wif\w*|netorase|wife[\s-]?shar\w*|share (?:my|your|his|her|our) (?:wife|girlfriend|husband|boyfriend|partner)|i want to watch|i don'?t mind if you|our bull|open relationship|we agreed|you have my (?:blessing|permission)|i like watching you|watch us together)\b""")
    private val firstPerson = rx("""\b(I|me|my|I'm|I've)\b""")

    /**
     * Cheating or swinging as seen from the protagonist, or null when the lines don't say.
     *
     * [people] are those taking part, not someone who only narrates. A partner with someone else
     * while the protagonist is not taking part is cuckold (NTR), unless the lines say they agreed
     * (swinging). The protagonist taking part with their partner and someone else is swinging.
     * The protagonist with someone else, while they have a partner who is not there, is cheating
     * unless the lines say the partner agreed.
     */
    fun relationship(text: String, people: Collection<String>, cast: CastInfo): AdultCategory? {
        val here = people.toSet()
        val p = cast.protagonist
        val agreed = consentWords.containsMatchIn(text)
        val secret = cheatWords.containsMatchIn(text)
        val partnerIn = here.any { it in cast.partners }
        val heroIn = p != null && p in here
        val outsider = here.any { it != p && it !in cast.partners }
        if (p != null && cast.partners.isNotEmpty() && outsider && (partnerIn || heroIn)) {
            return when {
                partnerIn && heroIn && agreed -> AdultCategory.SWINGING
                partnerIn && heroIn && secret && !agreed -> AdultCategory.CHEATING
                partnerIn && heroIn -> AdultCategory.SWINGING
                partnerIn && agreed && !secret -> AdultCategory.SWINGING
                partnerIn -> AdultCategory.CUCKOLD
                heroIn && agreed && !secret -> AdultCategory.SWINGING
                heroIn -> AdultCategory.CHEATING
                else -> null
            }
        }
        return when {
            agreed && !secret -> AdultCategory.SWINGING
            secret && !agreed -> AdultCategory.CHEATING
            else -> null
        }
    }

    /** One of cheating, cuckold or swinging, never more than one. The cast wins over a model that ticked several. */
    fun oneRelationship(kinds: Set<String>, text: String, people: Collection<String>, cast: CastInfo): Set<String> {
        val rel = relationship(text, people, cast)
        val said = kinds.filter { it == AdultCategory.CHEATING.key || it == AdultCategory.SWINGING.key || it == AdultCategory.CUCKOLD.key }.toSet()
        if (rel == null && said.size <= 1) return kinds
        val out = kinds.toMutableSet()
        out -= AdultCategory.CHEATING.key
        out -= AdultCategory.SWINGING.key
        out -= AdultCategory.CUCKOLD.key
        val pick = rel ?: when {
            cast.protagonist != null && cast.protagonist in people && AdultCategory.SWINGING.key in said -> AdultCategory.SWINGING
            AdultCategory.CHEATING.key in said && AdultCategory.CUCKOLD.key !in said -> AdultCategory.CHEATING
            AdultCategory.CUCKOLD.key in said -> AdultCategory.CUCKOLD
            cast.protagonist != null && cast.protagonist in people -> AdultCategory.SWINGING
            else -> AdultCategory.CUCKOLD
        }
        out += pick.key
        return out
    }

    fun classify(lines: List<SpanLine>, cast: CastInfo): SceneClass {
        val all = lines.joinToString("\n") { it.text }
        val cats = LinkedHashSet<AdultCategory>()
        // per-line explicitness, so a single "public" or "master" in small talk doesn't tag a scene
        val weights = FloatArray(lines.size) { Lewd.lineWeight(lines[it].text) }
        val hotLines = lines.filterIndexed { i, _ -> weights[i] >= 0.5f }
        val hotText = hotLines.joinToString("\n") { it.text }
        for ((c, r) in acts) {
            val n = r.findAll(if (c.group == "Themes") all else hotText).count()
            val need = when (c) {
                AdultCategory.PUBLIC, AdultCategory.BDSM, AdultCategory.NONCON, AdultCategory.VOYEUR -> 2
                else -> 1
            }
            if (n >= need) cats += c
        }

        // who is in it: those who speak in the hot part, and those named there more than once
        val spoke = LinkedHashMap<String, Int>()
        for ((i, l) in lines.withIndex()) if (l.speaker != null && l.speaker in cast.names) spoke.merge(l.speaker, if (weights[i] >= 0.5f) 2 else 1, Int::plus)
        val named = HashMap<String, Int>()
        val votes = cast.nameIndex ?: GenderVotes(cast.names.filterValues { it.substringBefore(' ').lowercase() !in COMMON_WORDS })
        for (l in hotLines) votes.mentions(l.text, named)
        val narrated = lines.indices.count { i -> lines[i].speaker == null && weights[i] >= 0.5f && firstPerson.containsMatchIn(lines[i].text) }
        val people = LinkedHashSet<String>()
        spoke.entries.sortedByDescending { it.value }.forEach { (k, v) -> if (v >= 2 || k == cast.protagonist) people += k }
        // first-person narration is the protagonist telling it, not them taking part (an NTR scene is often told that way)
        val narratedOnly = cast.protagonist != null && narrated >= 2 && cast.protagonist !in people
        if (narratedOnly) people += cast.protagonist!!
        // named but silent: someone the others are doing it with ("Lisa's mouth..."), counted when
        // talked about a lot; never enough on their own to make a group
        val voiced = people.size - if (narratedOnly) 1 else 0
        named.entries.sortedByDescending { it.value }.forEach { (k, v) -> if (v >= (if (voiced >= 2) 4 else 2) && k !in people) people += k }
        val counted = if (narratedOnly) people.filter { it != cast.protagonist } else people.toList()
        val active = counted.size
        val women = counted.count { cast.gender[it] == 1 }
        val men = counted.count { cast.gender[it] == -1 }
        val total = counted.size
        when {
            groupWords.containsMatchIn(all) || (active >= 4 && total >= 4) || (men >= 3 && women >= 1 && active >= 3) -> cats += AdultCategory.GROUP
            threeWords.containsMatchIn(all) || (total == 3 && active >= 2) || (total >= 4 && active >= 2) -> cats += AdultCategory.THREESOME
            total <= 1 && AdultCategory.SOLO in cats -> Unit
            else -> cats += AdultCategory.COUPLE
        }
        // solo only when nobody else takes part, or it's what the scene is about
        if (AdultCategory.SOLO in cats && total >= 2 && (acts.first { it.first == AdultCategory.SOLO }.second.findAll(hotText).count() < 3)) cats -= AdultCategory.SOLO
        if (total >= 2 && women >= 2 && men == 0 && counted.none { cast.gender[it] == 0 }) cats += AdultCategory.LESBIAN
        if (total >= 2 && men >= 2 && women == 0 && counted.none { cast.gender[it] == 0 }) { cats += AdultCategory.GAY; cats -= AdultCategory.VAGINAL }
        if (men == 2 && women == 1 && total == 3) cats += AdultCategory.MMF
        if (women == 2 && men == 1 && total == 3) cats += AdultCategory.FFM
        if (cast.protagonist != null && cast.protagonist in counted && counted.count { it in cast.partners } >= 2) cats += AdultCategory.HAREM
        val pairs = counted.let { l -> l.flatMapIndexed { i, a -> l.drop(i + 1).map { b -> setOf(a, b) } } }
        if (pairs.any { it in cast.family } || (familyWords.findAll(hotText).count() >= 2 && pairs.isNotEmpty())) cats += AdultCategory.INCEST
        val rel = relationship(all, counted, cast)
        val relationshipTags = setOf(AdultCategory.CHEATING, AdultCategory.SWINGING, AdultCategory.CUCKOLD)
        val said = relationshipTags.filter { it in cats }.toSet()
        if (rel != null || said.size > 1) {
            cats -= relationshipTags
            cats += rel ?: when {
                AdultCategory.SWINGING in said && cast.protagonist != null && cast.protagonist in counted -> AdultCategory.SWINGING
                AdultCategory.CUCKOLD in said && (cast.protagonist == null || cast.protagonist !in counted) -> AdultCategory.CUCKOLD
                else -> AdultCategory.CHEATING
            }
        }
        val p = cast.protagonist
        if (p != null && p !in counted && AdultCategory.VOYEUR !in cats && narrated == 0 && lines.any { it.speaker == p }) {
            // the protagonist talks but isn't part of it: watching
            if (lines.count { it.speaker == p } <= 3) cats += AdultCategory.VOYEUR
        }
        // file NTR and swinging under the protagonist even when they only narrate or are left out
        if (p != null && p !in people && (AdultCategory.CHEATING in cats || AdultCategory.SWINGING in cats || AdultCategory.CUCKOLD in cats)) people += p
        // nothing explicit at all: kissing and touching only
        if (cats.none { it.group == "Acts" } && weights.none { it >= 1.5f }) cats += AdultCategory.FOREPLAY
        return SceneClass(cats, people.toList(), Lewd.minorCue.containsMatchIn(all))
    }

    internal val COMMON_WORDS = setOf(
        "dick", "will", "may", "june", "april", "rose", "lily", "grace", "faith", "hope", "joy", "mark", "bill", "sky", "summer",
        "autumn", "dawn", "honey", "candy", "angel", "bunny", "kitty", "max", "rich", "bob", "sue", "pat", "art", "jack", "frank",
        "chase", "hunter", "boss", "mom", "dad", "sis", "bro", "master", "mistress", "unknown", "girl", "guy", "man", "woman",
    )
    private val TITLE_WORDS = setOf(
        "Lord", "Lady", "Ser", "Sir", "Mr", "Mrs", "Ms", "Miss", "Dr", "King", "Queen", "Prince", "Princess", "Maester", "Grand",
        "Septa", "Septon", "Khal", "Magister", "Uncle", "Aunt", "Captain", "Colonel", "General", "Major", "Father", "Mother",
        "Brother", "Sister", "Master", "Mistress", "Madam", "Madame", "Monsieur", "Professor", "Doctor", "Duke", "Duchess", "Count", "Countess",
    )
    /** A name's first word after any titles ("Lord Eddard Stark" -> "Eddard"). */
    internal fun firstName(n: String): String = n.split(' ').map { it.trimEnd('.') }.firstOrNull { it !in TITLE_WORDS } ?: n.substringBefore(' ')
    private val CAPITALISED = Regex("""\b\p{Lu}[\p{L}'\-]{2,30}""")
    private val she = rx("""\b(she|her|hers|herself)\b""")
    private val he = rx("""\b(he|him|his|himself)\b""")
    private val femaleLabel = rx("""\b(mother|mom|sister|daughter|aunt|niece|grandmother|wife|girlfriend|fianc[ée]e|stepmother|stepsister|half-sister|mistress|queen|princess|lady|girl|woman|miss|mrs|ms)\b""")
    private val maleLabel = rx("""\b(father|dad|brother|son|uncle|nephew|grandfather|husband|boyfriend|fianc[ée]|stepfather|stepbrother|half-brother|master|king|prince|guy|man|mr|sir)\b""")

    /**
     * Gender of each character from how the story talks about them: pronouns in lines that name
     * exactly one character, and the relationship labels they hold. Returns +1 female, -1 male.
     */
    class GenderVotes(private val names: Map<String, String>) {
        private val votes = HashMap<String, Int>()
        /** First name → key, for names only one character has ("Lord Eddard" is found as "Eddard"). */
        private val byFirst: Map<String, String> = names.entries
            .mapNotNull { (k, n) -> firstName(n).takeIf { it.length >= 3 && it[0].isUpperCase() }?.let { it to k } }
            .groupBy({ it.first }, { it.second }).filterValues { it.size == 1 }.mapValues { it.value.single() }

        /** The character a capitalised word names ("SANSA" in a heading or list reads as "Sansa"). */
        private fun keyOf(word: String): String? = byFirst[word]
            ?: if (word.length >= 3 && word.all { !it.isLetter() || it.isUpperCase() }) byFirst[word[0] + word.substring(1).lowercase()] else null

        /** Where characters are named in [text], in order. */
        fun named(text: String): List<Pair<IntRange, String>> = CAPITALISED.findAll(text).mapNotNull { m -> keyOf(m.value)?.let { m.range to it } }.toList()

        fun line(text: String) {
            // capitalised words looked up by name: one pass over the line, whatever the size of the cast
            var key: String? = null; var end = -1
            for (m in CAPITALISED.findAll(text)) {
                val k = keyOf(m.value) ?: continue
                if (key != null && key != k) return // two people named: can't tell who the pronoun is
                if (key == null) end = m.range.last + 1
                key = k
            }
            val k = key ?: return
            val after = text.substring(end)
            val f = she.findAll(after).count(); val m = he.findAll(after).count()
            if (f > 0 && m == 0) votes.merge(k, 1, Int::plus) else if (m > 0 && f == 0) votes.merge(k, -1, Int::plus)
        }

        /** How often each character is named in [text] (by first name). */
        fun mentions(text: String, into: MutableMap<String, Int>) {
            for (m in CAPITALISED.findAll(text)) keyOf(m.value)?.let { into.merge(it, 1, Int::plus) }
        }

        fun label(key: String, label: String, weight: Int = 3) {
            if (femaleLabel.containsMatchIn(label)) votes.merge(key, weight, Int::plus)
            else if (maleLabel.containsMatchIn(label)) votes.merge(key, -weight, Int::plus)
        }

        fun result(): Map<String, Int> = votes.mapValues { (_, v) -> if (v >= 2) 1 else if (v <= -2) -1 else 0 }
    }
}
