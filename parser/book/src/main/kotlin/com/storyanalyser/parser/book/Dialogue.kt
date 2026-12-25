package com.storyanalyser.parser.book

/**
 * Turns prose into dialogue lines: finds the quotations in each paragraph and who says them.
 *
 * Speakers are found in this order, most certain first:
 * 1. a speech tag with a name (`"…," said Anna` / `Anna asked, "…"`),
 * 2. a speech tag with a pronoun (`she whispered`), resolved to the people in the conversation,
 * 3. a sentence in the same paragraph whose subject is a person (`Anna smiled. "…"`),
 * 4. turn-taking: in a run of quoted paragraphs, two people alternate.
 * Lines found by 3 and 4 are marked as guesses.
 */
class Dialogue private constructor(private val style: QuoteStyle, val cast: Cast) {

    enum class QuoteStyle { CURLY_DOUBLE, STRAIGHT_DOUBLE, CURLY_SINGLE, GUILLEMET, GUILLEMET_REVERSED, LOW_HIGH, DASH }

    data class Seg(val quote: Boolean, val text: String, val closed: Boolean = true)

    /** One output line: [speaker] null for narration. [sure] false for guessed speakers. */
    data class Line(val speaker: Person?, val text: String, val sure: Boolean, val page: Int)

    class Person(val id: String, var name: String) {
        val aliases = LinkedHashSet<String>()
        var gender = 0 // 1 male, 2 female, 0 unknown
        var speeches = 0
        var mentions = 0
        override fun toString() = name
    }

    // ------------------------------------------------------------------ quotes

    fun split(p: String): List<Seg> = split(p, style)

    // ------------------------------------------------------------------ attribution

    /**
     * Reads a chapter: attributes each paragraph in order, then revisits runs of quoted paragraphs
     * and fills the unattributed ones by turn-taking from the nearest certain line on either side.
     */
    fun chapter(paras: List<Pair<String, Int>>): List<List<Line>> {
        val r = Reader()
        val out = paras.map { (t, page) -> r.read(t, page) }.toMutableList()
        fun speakerOf(i: Int): Line? = out[i].firstOrNull { it.speaker != null }
        var i = 0
        while (i < out.size) {
            if (speakerOf(i) == null) { i++; continue }
            var j = i
            while (j + 1 < out.size && speakerOf(j + 1) != null && out[j + 1].size <= 3) j++
            if (j > i) fixRun(out, i, j)
            i = j + 1
        }
        return out
    }

    private fun fixRun(out: MutableList<List<Line>>, from: Int, to: Int) {
        val idx = (from..to).toList()
        val spk = idx.map { k -> out[k].first { it.speaker != null } }
        val anchors = idx.indices.filter { spk[it].sure }
        if (anchors.isEmpty()) return
        // only two-person exchanges alternate reliably
        if (anchors.mapNotNull { spk[it].speaker }.toSet().size != 2) return
        fun other(a: Int): Person? {
            val me = spk[a].speaker
            return anchors.map { spk[it].speaker }.firstOrNull { it != me && it != null }
                ?: anchors.sortedBy { kotlin.math.abs(it - a) }.map { spk[it].speaker }.firstOrNull { it != me }
        }
        for (k in idx.indices) {
            if (spk[k].sure) continue
            val before = anchors.lastOrNull { it < k }
            val after = anchors.firstOrNull { it > k }
            val a = listOfNotNull(before, after).minByOrNull { kotlin.math.abs(it - k) } ?: continue
            val pred = if ((k - a) % 2 == 0) spk[a].speaker else other(a)
            if (pred == null || pred == spk[k].speaker) continue
            val old = spk[k].speaker
            out[from + k] = out[from + k].map { if (it.speaker === old) it.copy(speaker = pred) else it }
        }
    }

    /** Attribution state that carries over between paragraphs of a chapter. */
    inner class Reader {
        private val recent = ArrayDeque<Person>() // most recent first
        private var prevSpeaker: Person? = null
        private var partner: Person? = null
        private var lastQuotePara = -10
        private var para = 0
        private var openQuote = false
        /** A narration paragraph ending in "said," / ":" introduces the quote in the next one. */
        private var lead: String? = null

        fun read(text: String, page: Int): List<Line> {
            para++
            val segs0 = split(text)
            val leadIn = lead
            lead = null
            val segs = if (leadIn != null && segs0.firstOrNull()?.quote == true) listOf(Seg(false, leadIn)) + segs0 else segs0
            val out = ArrayList<Line>()
            if (segs.none { it.quote }) {
                mentionsIn(text).forEach(::mention)
                if (text.length > 400) { partner = null } // a long stretch of narration ends the exchange
                openQuote = false
                val t = text.trimEnd()
                if (t.endsWith(',') || t.endsWith(':') || t.endsWith('—') || t.endsWith("--")) lead = t
                return listOf(Line(null, text, true, page))
            }
            val consecutive = lastQuotePara == para - 1
            val continuation = openQuote && segs.first().quote
            val narr = segs.filter { !it.quote }
            var speaker: Person? = null
            var sure = true
            var tagSegs = emptySet<Seg>()

            if (continuation) speaker = prevSpeaker
            if (speaker == null) {
                val cue = cue(segs)
                if (cue != null) { speaker = cue.first; sure = cue.second; tagSegs = cue.third }
            }
            val addressees = addresseesOf(segs)
            if (speaker == null) {
                sure = false
                val p = partner
                speaker = when {
                    consecutive && p != null && p != prevSpeaker -> p
                    else -> narr.flatMap { mentionsIn(it.text) }.firstOrNull { it != prevSpeaker }
                        ?: recent.firstOrNull { it != prevSpeaker && it !in addressees }.takeIf { consecutive }
                }
            }
            if (speaker != null && speaker in addressees && !sure) {
                // the quote speaks to this person, so it is the other one speaking
                speaker = listOfNotNull(partner, prevSpeaker).firstOrNull { it != speaker && it !in addressees } ?: speaker
            }
            // output: quotes (joined across speech tags) and the narration that is more than a tag
            val buf = StringBuilder()
            fun flushQuote() { if (buf.isNotEmpty()) { out += Line(speaker, buf.toString().trim(), sure, page); buf.setLength(0) } }
            for (s in segs) {
                if (leadIn != null && s === segs.first() && segs !== segs0) continue
                if (s.quote) { if (buf.isNotEmpty()) buf.append(' '); buf.append(s.text.trim()); continue }
                val t = s.text.trim().trim(',', ' ')
                if (t.isEmpty() || t.all { !it.isLetterOrDigit() }) continue
                if (s in tagSegs || isTagOnly(t)) continue
                flushQuote()
                out += Line(null, s.text.trim(), true, page)
            }
            flushQuote()

            segs0.filter { !it.quote }.forEach { mentionsIn(it.text).forEach(::mention) }
            if (speaker != null) {
                speaker.speeches++
                if (speaker != prevSpeaker) { partner = prevSpeaker; prevSpeaker = speaker }
                mention(speaker)
            }
            if (addressees.size == 1 && addressees.first() != speaker) partner = addressees.first()
            lastQuotePara = para
            openQuote = !segs.last { it.quote }.closed
            segs0.lastOrNull()?.takeIf { !it.quote }?.text?.trimEnd()?.let { t ->
                if (t.endsWith(',') || t.endsWith(':') || t.endsWith('—') || t.endsWith("--")) lead = t
            }
            return out
        }

        private fun mention(p: Person) {
            recent.remove(p)
            recent.addFirst(p)
            if (recent.size > 8) recent.removeLast()
        }

        /** (speaker, sure, segments used as the tag) */
        private fun cue(segs: List<Seg>): Triple<Person, Boolean, Set<Seg>>? {
            // the tag after a quote first, then one leading into a quote
            val order = segs.indices.filter { !segs[it].quote && it > 0 && segs[it - 1].quote } +
                segs.indices.filter { !segs[it].quote && it + 1 < segs.size && segs[it + 1].quote && !(it > 0 && segs[it - 1].quote) }
            for (i in order) {
                val s = segs[i]
                val ref = speech(s.text, after = i > 0 && segs[i - 1].quote, before = i + 1 < segs.size && segs[i + 1].quote) ?: continue
                val who = when (ref) {
                    is Ref.Named -> ref.p
                    is Ref.Pron -> resolvePronoun(ref.gender, segs, s.text.substring(0, ref.at.coerceIn(0, s.text.length)), avoidPrev = false)
                    is Ref.Role -> resolvePronoun(ref.gender, segs, "", avoidPrev = true)
                } ?: continue
                return Triple(who, ref !is Ref.Role, setOf(s))
            }
            // a sentence about someone in the same paragraph ("Anna smiled.")
            for (s in segs) {
                if (s.quote) continue
                beat(s.text)?.let { return Triple(it, false, emptySet()) }
            }
            return null
        }

        private fun resolvePronoun(g: Int, segs: List<Seg>, before: String, avoidPrev: Boolean): Person? {
            if (g == NARRATOR) return cast.narrator()
            val addressees = addresseesOf(segs)
            // the nearest person of that gender named just before the pronoun ("Anna ..., she said")
            mentionsIn(before).lastOrNull { it.gender == g && it !in addressees }?.let { return it }
            if (avoidPrev) {
                listOfNotNull(partner, prevSpeaker).firstOrNull { it != prevSpeaker && (it.gender == g || it.gender == 0) && it !in addressees }?.let { return it }
            }
            val inTalk = listOfNotNull(prevSpeaker, partner).filter { it.gender == g || it.gender == 0 }
            val sameTurn = lastQuotePara == para - 1
            if (inTalk.size == 1 && inTalk[0].gender == g) {
                val only = inTalk[0]
                // "she said" right after she spoke: she goes on, unless the quote is addressed to her
                if (only !in addressees) return only
            }
            if (inTalk.size == 2) {
                val other = inTalk.firstOrNull { it != prevSpeaker }
                if (sameTurn && other != null && other !in addressees) return other
            }
            // nearest person of that gender in this paragraph's narration, then recently
            segs.filter { !it.quote }.flatMap { mentionsIn(it.text) }.firstOrNull { it.gender == g && it !in addressees }?.let { return it }
            recent.firstOrNull { it.gender == g && it !in addressees }?.let { return it }
            // nobody known to be he/she: someone whose gender is unknown
            return (listOfNotNull(prevSpeaker, partner).filter { sameTurn.not() || it != prevSpeaker } + recent).firstOrNull { it.gender == 0 && it !in addressees }
        }

        private fun addresseesOf(segs: List<Seg>): Set<Person> {
            val out = HashSet<Person>()
            for (s in segs) if (s.quote) {
                val t = s.text.trim()
                // "Lizzy, ..." / "..., Mr. Darcy." / "..., my dear Jane, ..."
                vocative.findAll(t).forEach { m -> cast.find(m.groupValues[1].ifEmpty { m.groupValues[2] })?.let(out::add) }
            }
            return out
        }
    }

    // ---------------------------------------------------------------- patterns

    private val nameRe = Cast.NAME
    private val verbs = Cast.VERBS
    private val adverb = """(?:\s+\w+ly)?"""

    // after a quote: ", said Anna" / ", Anna said" / " Anna asked her sister."
    private val tagAfterVerbFirst = Regex("""^[\s,;:—–-]*(?:$verbs)$adverb\s+($nameRe)""")
    private val tagAfterNameFirst = Regex("""^[\s,;:—–-]*($nameRe)$adverb\s+(?:$verbs)\b""")
    // before a quote: "Anna said, " / "Then Anna turned to him and said:"
    private val tagBefore = Regex("""(?:^|[.!?]\s+|\b(?:then|and|but|when|as|so)\s+)($nameRe)$adverb\s+(?:$verbs)\b[^.!?]{0,40}[,:]?\s*$""")
    private val pronAfter1 = Regex("""^[\s,;:—–-]*(?:$verbs)$adverb\s+(he|she|I)\b""", RegexOption.IGNORE_CASE)
    private val pronAfter2 = Regex("""^[\s,;:—–-]*(he|she|I)$adverb\s+(?:$verbs)\b""", RegexOption.IGNORE_CASE)
    private val pronBefore = Regex("""(?:^|[.!?]\s+|\b(?:then|and|but)\s+)(he|she|I)$adverb\s+(?:$verbs)\b[^.!?]{0,40}[,:]?\s*$""", RegexOption.IGNORE_CASE)
    private val beatRe = Regex("""(?:^|[.!?]\s+)($nameRe)(?:'s|’s)?\s+[a-z]""")
    private val vocative = Regex("""(?:^(?:(?:[Mm]y|[Oo]h|O|[Aa]h)\s+(?:(?:dear|darling|love|sweet|poor|good|dearest)\s+)?)?($nameRe)\s*,|,\s*(?:my\s+(?:dear|darling|love|sweet|poor|good|dearest)\s+)?($nameRe)\s*[,.!?;—-])""")
    private val tagOnly = Regex("""^[\s,;:—–-]*(?:(?:$verbs)$adverb\s+\S+(?:\s+\S+){0,4}|\S+(?:\s+\S+){0,3}$adverb\s+(?:$verbs)(?:\s+\S+){0,4})[\s.,;:!?—–-]*$""", RegexOption.IGNORE_CASE)

    sealed interface Ref {
        data class Named(val p: Person) : Ref
        /** [at]: where the pronoun is in the tag text. */
        data class Pron(val gender: Int, val at: Int) : Ref
        data class Role(val gender: Int) : Ref
    }

    private val roleRe = Regex("""^(?:his|her|their|the|my|our|a|an|this|that|its)\s+(?:[a-z]+\s+){0,2}?(wife|husband|mother|father|sister|brother|aunt|uncle|daughter|son|niece|nephew|girl|boy|lady|gentleman|woman|man|queen|king|princess|prince|mistress|master|maid|servant|lad|lass|widow|bride|groom|grandmother|grandfather|cousin|friend|companion|stranger|visitor|guest|host|hostess|landlady|landlord|doctor|nurse|officer|soldier|old one|young one)\b""")
    private val femaleRoles = setOf("wife", "mother", "sister", "aunt", "daughter", "niece", "girl", "lady", "woman", "queen", "princess", "mistress", "maid", "lass", "widow", "bride", "grandmother", "hostess", "landlady", "nurse")
    private val maleRoles = setOf("husband", "father", "brother", "uncle", "son", "nephew", "boy", "gentleman", "man", "king", "prince", "master", "lad", "groom", "grandfather", "host", "landlord", "soldier")
    private val verbAny = Regex("""\b(?:$verbs)\b""")
    private val wordRe = Regex("""[\p{L}'’]+""")
    private val prepositions = setOf("at", "to", "with", "for", "of", "by", "on", "upon", "towards", "toward", "from", "into", "about", "after", "before", "behind", "near", "like", "than", "in", "over", "under", "through", "without", "against", "beside", "between", "among", "unto", "round", "around")
    private val subordinators = setOf("when", "while", "whilst", "as", "if", "till", "until", "though", "although", "because", "since", "before", "after", "whom", "that", "which", "who", "whose", "where", "unless", "whether", "once")

    /** Who a speech tag names: a person, a pronoun or a role ("his wife"). */
    private fun speech(t: String, after: Boolean, before: Boolean): Ref? {
        if (after) {
            val head = t.trimStart(' ', ',', ';', ':', '—', '–', '-')
            val off = t.length - head.length
            // "said Anna" / "said she" / "said his wife"
            Regex("""^(?:$verbs)(?:\s+\w+ly)?\s+""").find(head)?.let { v ->
                val rest = head.substring(v.range.last + 1)
                refAt(rest, off + v.range.last + 1)?.let { return it }
            }
            // "Anna said" / "she said" / "his wife said": the subject right before the first speech verb
            val firstVerb = verbAny.find(head)
            if (firstVerb != null && firstVerb.range.first < 60 && !head.substring(0, firstVerb.range.first).contains(Regex("""[.!?]"""))) {
                subjectBefore(head, firstVerb.range.first)?.let { return shift(it, off) }
            }
        }
        if (before) {
            val last = lastSentence(t)
            val off = t.length - last.length
            val v = verbAny.findAll(last).lastOrNull()
            if (v != null && last.substring(v.range.last + 1).trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }.size <= 7) {
                // "Anna said, ..." / "replied Anna:" before the quote
                Regex("""^(?:\s+\w+ly)?\s+""").find(last.substring(v.range.last + 1))?.let { sp ->
                    val after2 = last.substring(v.range.last + 1 + sp.value.length)
                    nameAtStart(after2)?.let { return Ref.Named(it) }
                }
                subjectBefore(last, v.range.first)?.let { return shift(it, off) }
            }
        }
        return null
    }

    private fun shift(r: Ref, off: Int): Ref = if (r is Ref.Pron) r.copy(at = r.at + off) else r

    private fun refAt(rest: String, off: Int): Ref? {
        nameAtStart(rest)?.let { return Ref.Named(it) }
        Regex("""^(he|she|I)\b""").find(rest)?.let { return Ref.Pron(genderOf(it.value), off) }
        roleRe.find(rest)?.let { m -> roleGender(m.groupValues[1])?.let { return Ref.Role(it) } }
        return null
    }

    private fun nameAtStart(s0: String): Person? {
        val s = s0.removePrefix("the ").removePrefix("The ")
        return nameRegex.find(s)?.takeIf { it.range.first == 0 }?.let { cast.find(it.value) }
    }

    private fun genderOf(p: String) = when (p.lowercase()) { "he" -> 1; "she" -> 2; else -> NARRATOR }
    private fun roleGender(r: String) = when (r) { in femaleRoles -> 2; in maleRoles -> 1; else -> null }

    /** The subject of the verb at [verbAt]: the nearest name or he/she/I before it, skipping objects and subordinate clauses. */
    private fun subjectBefore(s0: String, verbAt: Int): Ref? {
        // blank out parenthetical asides, keeping positions
        val s = Regex("""\([^()]*\)""").replace(s0) { " ".repeat(it.value.length) }
        val words = wordRe.findAll(s.substring(0, verbAt)).toList()
        var i = words.size - 1
        while (i >= 0) {
            val w = words[i]
            val prev = words.getOrNull(i - 1)?.value?.lowercase()
            val prev2 = words.getOrNull(i - 2)?.value?.lowercase()
            val lw = w.value.lowercase()
            val blocked = prev in prepositions || prev in subordinators || prev2 in subordinators && prev in setOf("he", "she", "i")
            if (lw == "he" || lw == "she" || w.value == "I") {
                if (!blocked) return Ref.Pron(genderOf(lw), w.range.first)
            } else if (w.value[0].isUpperCase()) {
                // the start of a name ending at this word
                val m = nameRegex.findAll(s.substring(0, w.range.last + 1)).lastOrNull()
                if (m != null && m.range.last == w.range.last) {
                    val p = cast.find(m.value)
                    val firstIdx = words.indexOfFirst { it.range.first >= m.range.first }
                    val before1 = words.getOrNull(firstIdx - 1)?.value?.lowercase()
                    val after = s.substring(m.range.last + 1)
                    val relative = Regex("""^\s*,?\s*(?:who|whom|whose|which)\b""").containsMatchIn(after) && i < words.size - 1
                    if (p != null && !relative && before1 !in prepositions && before1 !in subordinators && !after.startsWith("’s") && !after.startsWith("'s")) return Ref.Named(p)
                    i = firstIdx - 1
                    continue
                }
            } else if (i >= 1) {
                roleRe.find(words[i - 1].value.lowercase() + " " + lw)?.let { r -> if (prev2 !in prepositions) roleGender(r.groupValues[1])?.let { return Ref.Role(it) } }
            }
            i--
        }
        return null
    }

    private val leadVerb = Regex("""\b(?:$verbs)\b(?:\s+\S+){0,3}\s*[,:—-]*\s*$""")
    private val sentenceEnd = Regex("""[.!?](?=\s+["“‘\p{Lu}])""")
    private fun lastSentence(t: String): String = sentenceEnd.findAll(t.trimEnd()).lastOrNull()?.let { t.substring(it.range.last + 1) } ?: t

    private fun beat(t: String): Person? = beatRe.findAll(t).firstNotNullOfOrNull { cast.find(it.groupValues[1]) }

    private fun isTagOnly(t: String) = t.split(' ').size <= 10 && tagOnly.matches(t)

    private val nameRegex = Regex(nameRe)

    fun mentionsIn(t: String): List<Person> = nameRegex.findAll(t).mapNotNull { cast.find(it.value) }.toList()

    companion object {
        const val NARRATOR = 3

        /** Builds the cast from the whole book (all chapters' paragraphs), then the dialogue reader. */
        fun of(paragraphs: List<String>): Dialogue {
            val style = detectStyle(paragraphs)
            val segs = paragraphs.map { split(it, style) }
            return Dialogue(style, Cast.discover(segs))
        }

        fun detectStyle(paras: List<String>): QuoteStyle {
            var curly = 0; var straight = 0; var single = 0; var guil = 0; var guilR = 0; var low = 0; var dash = 0
            for (p in paras.take(4000)) {
                curly += p.count { it == '“' }
                straight += p.count { it == '"' } / 2
                for (i in p.indices) if (p[i] == '‘' && (i == 0 || !p[i - 1].isLetterOrDigit())) single++
                val t = p.trimStart()
                if (t.startsWith('«')) guil++
                if (t.startsWith('»')) guilR++
                low += p.count { it == '„' }
                if (t.startsWith('—') || t.startsWith('―') || t.startsWith("– ")) dash++
            }
            val scores = listOf(
                QuoteStyle.CURLY_DOUBLE to curly, QuoteStyle.STRAIGHT_DOUBLE to straight, QuoteStyle.CURLY_SINGLE to single,
                QuoteStyle.GUILLEMET to guil * 2, QuoteStyle.GUILLEMET_REVERSED to guilR * 2, QuoteStyle.LOW_HIGH to low, QuoteStyle.DASH to dash * 2,
            )
            return scores.maxBy { it.second }.first
        }

        fun split(p: String, style: QuoteStyle): List<Seg> {
            if (style == QuoteStyle.DASH) return splitDash(p)
            val out = ArrayList<Seg>()
            val sb = StringBuilder()
            var inQ = false
            fun emit(closed: Boolean = true) {
                if (sb.isNotEmpty()) { out += Seg(inQ, sb.toString(), closed); sb.setLength(0) }
            }
            for (i in p.indices) {
                val c = p[i]
                val prev = if (i > 0) p[i - 1] else ' '
                val next = if (i + 1 < p.length) p[i + 1] else ' '
                val opens = when (style) {
                    QuoteStyle.CURLY_DOUBLE -> c == '“'
                    QuoteStyle.STRAIGHT_DOUBLE -> c == '"' && !inQ
                    QuoteStyle.CURLY_SINGLE -> c == '‘' && !prev.isLetterOrDigit()
                    QuoteStyle.GUILLEMET -> c == '«'
                    QuoteStyle.GUILLEMET_REVERSED -> c == '»'
                    QuoteStyle.LOW_HIGH -> c == '„'
                    QuoteStyle.DASH -> false
                }
                val closes = inQ && when (style) {
                    QuoteStyle.CURLY_DOUBLE -> c == '”'
                    QuoteStyle.STRAIGHT_DOUBLE -> c == '"'
                    QuoteStyle.CURLY_SINGLE -> c == '’' && !next.isLetterOrDigit() && prev != ' '
                    QuoteStyle.GUILLEMET -> c == '»'
                    QuoteStyle.GUILLEMET_REVERSED -> c == '«'
                    QuoteStyle.LOW_HIGH -> c == '“' || c == '”'
                    QuoteStyle.DASH -> false
                }
                when {
                    !inQ && opens -> { emit(); inQ = true }
                    closes -> { emit(); inQ = false }
                    else -> sb.append(c)
                }
            }
            if (inQ) emit(closed = false) else emit()
            return out.filter { it.text.isNotBlank() || it.quote }
        }

        /** "— Speech, — said Anna. — More speech." */
        private fun splitDash(p: String): List<Seg> {
            val t = p.trimStart()
            if (!(t.startsWith('—') || t.startsWith('―') || t.startsWith("– "))) return listOf(Seg(false, p))
            val parts = t.drop(1).split(Regex("""\s+[—―–]\s+"""))
            return parts.mapIndexed { i, s -> Seg(i % 2 == 0, s) }.filter { it.text.isNotBlank() }
        }
    }
}

/** The people of a book, found from speech tags and frequent names. */
class Cast private constructor(val people: List<Dialogue.Person>, private val byAlias: Map<String, Dialogue.Person>, namedNarrator: Dialogue.Person?) {
    /** The "I" of a first-person book: the person others call by name but who is never "said X". */
    private var narratorPerson: Dialogue.Person? = namedNarrator
    private val extra = ArrayList<Dialogue.Person>()

    fun find(raw: String): Dialogue.Person? {
        val k = key(raw)
        return byAlias[k] ?: byAlias[key(stripTitle(raw))]?.takeIf { titleOf(raw) == null || compatible(titleOf(raw)!!, it) }
    }

    fun narrator(): Dialogue.Person = narratorPerson ?: Dialogue.Person("narrator", "Narrator").also { narratorPerson = it; extra += it }

    val all: List<Dialogue.Person> get() = people + extra

    private fun compatible(title: String, p: Dialogue.Person): Boolean {
        val g = TITLE_GENDER[title.lowercase().trimEnd('.')] ?: return true
        return p.gender == 0 || p.gender == g
    }

    companion object {
        private const val TITLES = "Mr|Mrs|Ms|Miss|Mx|Dr|Sir|Lady|Lord|Ser|Dame|Master|Mistress|Madam|Madame|Mme|Mlle|Monsieur|Captain|Capt|Colonel|Col|General|Major|Lieutenant|Sergeant|Professor|Prof|Father|Mother|Brother|Sister|Aunt|Uncle|King|Queen|Prince|Princess|Duke|Duchess|Count|Countess|Baron|Baroness|Maester|Septa|Septon|Reverend|Rev|Inspector|Detective|Officer|Doctor|Nurse|Grandma|Grandpa|Granny|Mistress|Senor|Señor|Senora|Señora|Herr|Frau|Fräulein"

        /** A name: optional title, then one to three capitalised words. */
        const val NAME = """(?:(?:$TITLES)\.?\s+)?\p{Lu}[\p{L}'’-]*\p{L}(?:\s+(?:(?:de|van|von|du|le|la|of|the)\s+)?\p{Lu}[\p{L}'’-]*\p{L}){0,2}"""

        const val VERBS = "said|says|say|asked|asks|replied|replies|cried|cries|answered|answers|whispered|whispers|shouted|shouts|muttered|mutters|exclaimed|exclaims|added|adds|continued|continues|began|begins|observed|returned|rejoined|remarked|murmured|murmurs|called|calls|yelled|yells|screamed|screams|moaned|moans|gasped|gasps|groaned|groans|sighed|sighs|breathed|breathes|purred|purrs|laughed|laughs|growled|growls|hissed|hisses|panted|pants|begged|begs|pleaded|pleads|demanded|demands|insisted|insists|told|tells|admitted|admits|agreed|agrees|interrupted|interrupts|explained|explains|repeated|repeats|declared|declares|thought|thinks|wondered|wonders|snapped|snaps|mumbled|mumbles|giggled|giggles|teased|teases|ordered|orders|commanded|commands|protested|protests|suggested|suggests|inquired|enquired|inquires|enquires|responded|responds|retorted|retorts|stammered|stammers|stuttered|stutters|sobbed|sobs|whimpered|whimpers|grunted|grunts|chuckled|chuckles|snarled|snarls|urged|urges|warned|warns|promised|promises|offered|offers|went on|cut in|spoke|speaks|concluded|resumed|persisted|ventured|objected|assented|faltered|exclaimed|returned|pursued|answered|called out|shouted out|cried out|said softly|breathed out|chattered|chatters|supplied|supplies|piped|pipes|drawled|drawls|sneered|sneers|scoffed|scoffs|croaked|croaks|whined|whines|wailed|wails|roared|roars|bellowed|bellows|thundered|barked|barks|cooed|coos|crooned|lisped|quavered|mused|muses|reasoned|argued|argues|countered|counters|conceded|confessed|confesses|ventured|hazarded|volunteered|prompted|corrected|reminded|reminds|assured|assures|informed|announced|announces|sang|sings|intoned|joined in|put in|broke in|struck in|chimed in|chimed|explained|smiled|grinned|shrugged|nodded|sniffed|snorted|scolded|cautioned|exclaimed|ejaculated|soothed|coaxed|stormed|raged|squealed|shrieked|howled|blurted|blurted out|gushed|flashed|flared|faltered|stammered out|whispered back|called back|shouted back|cried out|answered back|said again|went on|spoke up|asked again|added quickly|asked quietly"

        private val TITLE_GENDER: Map<String, Int> = buildMap {
            "mr sir lord ser master monsieur father brother uncle king prince duke count baron septon herr senor señor grandpa".split(' ').forEach { put(it, 1) }
            "mrs ms miss lady dame mistress madam madame mme mlle mother sister aunt queen princess duchess countess baroness septa frau fräulein senora señora grandma granny nurse".split(' ').forEach { put(it, 2) }
        }
        private val NICKNAMES: List<Pair<String, String>> = """
            lizzy elizabeth|lizzie elizabeth|eliza elizabeth|liz elizabeth|beth elizabeth|betsy elizabeth|bess elizabeth|libby elizabeth|
            kate katherine|katie katherine|kathy katherine|cathy catherine|kitty catherine|maggie margaret|meg margaret|peggy margaret|
            jenny jennifer|jen jennifer|annie anne|nan anne|nancy anne|molly mary|polly mary|sally sarah|sadie sarah|patty martha|
            jack john|johnny john|jim james|jimmy james|jamie james|bill william|will william|willy william|billy william|
            bob robert|bobby robert|rob robert|dick richard|rick richard|ricky richard|ned edward|ted edward|eddie edward|
            ed edward|ned eddard|dany daenerys|tom thomas|tommy thomas|harry henry|hal henry|hank henry|charlie charles|chuck charles|fred frederick|freddie frederick|
            sam samuel|sammy samuel|ben benjamin|benny benjamin|joe joseph|joey joseph|mike michael|mick michael|nick nicholas|
            dan daniel|danny daniel|tony anthony|alex alexander|sandy alexander|andy andrew|drew andrew|matt matthew|pete peter|
            phil philip|steve stephen|walt walter|wally walter|larry lawrence|gerry gerald|jerry gerald|greg gregory|chris christopher|
            becky rebecca|becca rebecca|vicky victoria|tori victoria|sue susan|susie susan|suzy susan|liza elizabeth|lucy lucia|
            fanny frances|frankie frances|franny frances|di diana|abby abigail|gabby gabrielle|ellie eleanor|nell eleanor|nelly eleanor|
            dolly dorothy|dot dorothy|dottie dorothy|jo josephine|josie josephine|tess theresa|tessa theresa|trish patricia|patty patricia|
            tilly matilda|maud matilda|izzy isabella|bella isabella|emmy emily|em emma|ally alice|allie alice|teddy theodore|theo theodore
        """.split('|').map { it.trim().split(Regex("""\s+""")) }.filter { it.size == 2 }.map { it[0] to it[1] }

        private val titleRe = Regex("""^($TITLES)\.?\s+""")
        private val stop = (
            "I The A An And But Or So Then Now Yes No Oh Ah Well Why What Who When Where How This That These Those There Here It He She We They You His Her Its Our Their My Your " +
                "If As At In On Of For To By With From Not Do Did Does Is Was Are Were Be Been Has Had Have Will Would Shall Should Can Could May Might Must Let Come Go Good Dear Poor Sir Madam Lord Lady God Heaven Christ Jesus " +
                "Monday Tuesday Wednesday Thursday Friday Saturday Sunday January February March April June July August September October November December " +
                "Grace Majesty Highness Lordship Ladyship Worship Excellency Chapter Book Part Volume Mr Mrs Miss Ms Dr Hm Hmm Mm Mmm Uh Um Hey Hi Hello Okay OK Please Thank Thanks Sorry Perhaps Indeed Nothing Everything Something Anything Nobody Everybody Somebody Everyone Someone Anyone " +
                "English French German Spanish Italian Russian American British London Paris Christmas Sunday Easter All Some Every Each Any One Two Three Four Five Six Seven Eight Nine Ten Once After Before While Though Although Because Since Until Unless Yet Still Just Only Even Very Too Also Again Never Always Often Sometimes Soon Later Today Tonight Tomorrow Yesterday Mother Father Mom Mum Dad Daddy Mummy Mommy Papa Mama"
            ).split(' ').toSet()

        fun key(s: String): String = s.replace('’', '\'').removeSuffix("'s").trim().lowercase().replace(Regex("""\s+"""), " ").replace(".", "")
        fun stripTitle(s: String): String = titleRe.replace(s.trim(), "")
        fun titleOf(s: String): String? = titleRe.find(s.trim())?.groupValues?.get(1)

        fun discover(paragraphs: List<List<Dialogue.Seg>>): Cast {
            val name = Regex(NAME)
            val verbs = VERBS
            val tagA = Regex("""^[\s,;:—–-]*(?:$verbs)(?:\s+\w+ly)?\s+(?:the\s+)?($NAME)""")
            val tagB = Regex("""^[\s,;:—–-]*($NAME)(?:\s+\w+ly)?\s+(?:$verbs)\b""")
            val tagC = Regex("""($NAME)(?:\s+\w+ly)?\s+(?:$verbs)\b[^.!?]{0,40}[,:]?\s*$""")
            val speech = HashMap<String, Int>()
            val vocatives = HashMap<String, Int>()
            var firstPerson = 0
            val iTag = Regex("""(?:^[\s,;:—–-]*(?:$verbs)\s+I\b|\bI\s+(?:$verbs)\b)""")
            val vocRe = Regex("""(?:^(?:(?:[Mm]y|[Oo]h|O|[Aa]h)\s+(?:(?:dear|darling|love|sweet|poor|good|dearest)\s+)?)?($NAME)\s*,|,\s*(?:my\s+(?:dear|darling|love|sweet|poor|good|dearest)\s+)?($NAME)\s*[,.!?;—-])""")
            val mid = HashMap<String, Int>()
            val any = HashMap<String, Int>()
            val form = HashMap<String, String>() // key -> first spelling
            val genderVotes = HashMap<String, IntArray>()
            val pronoun = Regex("""\b(he|him|his|himself|she|her|hers|herself)\b""", RegexOption.IGNORE_CASE)
            val placeAfter = HashMap<String, Int>()
            // "the Wall", "the Hand", "House Stark", "the Starks": things and families, not people
            val notPerson = HashMap<String, Int>()
            val thingBefore = Regex("""\b(?:the|The|House|house)\s+$""")
            val nextPron = Regex("""(?:^|[.!?]\s+)($NAME)\s+[a-z][^.!?“"]*[.!?]\s+(He|She|His|Her)\b""")
            val placePrep = Regex("""\b(?:at|in|to|from|near|into|towards|toward|through|round|around|across|reach|reached|leave|left|visit|visited|of)\s+$""", RegexOption.IGNORE_CASE)

            fun clean(raw: String): String? {
                var s = raw.trim().removeSuffix("’s").removeSuffix("'s")
                // drop a leading stop word ("But Anna" -> "Anna")
                val first = s.substringBefore(' ')
                if (' ' in s && first in stop && titleOf(s) == null) s = s.substringAfter(' ')
                if (s.length < 2 || s in stop || stripTitle(s).isEmpty()) return null
                if (Regex("""(?:'|’)(?:ve|m|ll|d|re|s|t)$""").containsMatchIn(s) || s.startsWith("I'") || s.startsWith("I’")) return null
                if (s.split(' ').all { it in stop }) return null
                return s
            }
            fun count(map: HashMap<String, Int>, raw: String) {
                val s = clean(raw) ?: return
                val k = key(s)
                form.putIfAbsent(k, s)
                map[k] = (map[k] ?: 0) + 1
            }
            for (segs in paragraphs) {
                for ((i, s) in segs.withIndex()) {
                    val t = s.text
                    if (s.quote) vocRe.findAll(t.trim()).forEach { m -> clean(m.groupValues[1].ifEmpty { m.groupValues[2] })?.let { c -> vocatives[key(c)] = (vocatives[key(c)] ?: 0) + 1 } }
                    if (!s.quote && ((i > 0 && segs[i - 1].quote) || (i + 1 < segs.size && segs[i + 1].quote)) && iTag.containsMatchIn(t)) firstPerson++
                    if (!s.quote) {
                        // "Anna came in. She was tired." -> Anna is a she
                        for (m in nextPron.findAll(t)) clean(m.groupValues[1])?.let { c ->
                            val v = genderVotes.getOrPut(key(c)) { IntArray(2) }
                            if (m.groupValues[2] == "He" || m.groupValues[2] == "His") v[0]++ else v[1]++
                        }
                        val after = i > 0 && segs[i - 1].quote
                        val before = i + 1 < segs.size && segs[i + 1].quote
                        if (after) (tagA.find(t) ?: tagB.find(t))?.let { count(speech, it.groupValues[1]) }
                        if (before) tagC.find(t)?.let { count(speech, it.groupValues[1]) }
                    }
                    for (m in name.findAll(t)) {
                        val st = m.range.first
                        // sentence-initial words are capitalised anyway; only mid-sentence ones count
                        var j = st - 1
                        while (j >= 0 && (t[j] == ' ' || t[j] == ' ')) j--
                        val initial = j < 0 || t[j] in ".!?\"“”‘’'—:([" || (s.quote && j < 0)
                        count(any, m.value)
                        if (!initial || titleOf(m.value) != null) {
                            count(mid, m.value)
                            if (titleOf(m.value) == null && thingBefore.containsMatchIn(t.substring(maxOf(0, st - 7), st))) clean(m.value)?.let { c -> notPerson[key(c)] = (notPerson[key(c)] ?: 0) + 1 }
                            if (titleOf(m.value) == null && placePrep.containsMatchIn(t.substring(maxOf(0, st - 12), st))) clean(m.value)?.let { c -> placeAfter[key(c)] = (placeAfter[key(c)] ?: 0) + 1 }
                            if (!s.quote) {
                                // gender: the first pronoun after the name in the same sentence
                                val restEnd = t.indexOfAny(charArrayOf('.', '!', '?', '“', '"'), m.range.last + 1).let { if (it < 0) t.length else it }
                                val rest = t.substring(m.range.last + 1, restEnd)
                                if (name.find(rest) == null) pronoun.find(rest)?.let { p ->
                                    val c = clean(m.value) ?: return@let
                                    val v = genderVotes.getOrPut(key(c)) { IntArray(2) }
                                    if (p.value.lowercase().startsWith("h") && p.value.lowercase() != "her" && p.value.lowercase() != "hers" && p.value.lowercase() != "herself") v[0]++ else v[1]++
                                }
                            }
                        }
                    }
                }
            }
            val accepted = (speech.keys + mid.keys).filter { k ->
                val sp = speech[k] ?: 0
                val md = mid[k] ?: 0
                val place = (placeAfter[k] ?: 0) * 10 > md * 4 && md >= 5 // "at Longbourn", "to London"
                val thing = (notPerson[k] ?: 0) * 10 > md * 3 && md >= 5 && sp * 4 < md // "said the Hatter" is a person
                // a family name used in the plural ("the Starks") is a house, unless people are called it alone
                val house = ' ' !in k && ((mid[k + "s"] ?: 0) + (mid[k + "es"] ?: 0)) * 3 >= md && md >= 5 && sp * 4 < md
                !place && !thing && !house && ((sp >= 1 && sp + md >= 3) || (sp >= 1 && (any[k] ?: 0) >= 2) || (sp >= 2) || md >= 25)
            }.toSet()

            // group spellings of one person: "Mr. Darcy" / "Darcy", "Elizabeth Bennet" / "Elizabeth"
            val parent = HashMap<String, String>()
            fun root(k: String): String { var x = k; while (parent[x] != null && parent[x] != x) x = parent[x]!!; return x }
            fun voted(k: String): Int = genderVotes[k]?.let { v -> if (v[0] >= 2 && v[0] > v[1] * 2) 1 else if (v[1] >= 2 && v[1] > v[0] * 2) 2 else 0 } ?: 0
            fun genderKey(k: String): Int = titleOf(form[k] ?: "")?.let { TITLE_GENDER[it.lowercase()] } ?: voted(k)
            fun union(a: String, b: String) {
                val ga = genderKey(a); val gb = genderKey(b)
                if (ga != 0 && gb != 0 && ga != gb) return // "Mrs. Archer" is not Newland Archer
                val ra = root(a); val rb = root(b); if (ra != rb) parent[rb] = ra
            }
            val cores = HashMap<String, MutableSet<String>>() // bare name -> titled/full forms using it
            for (k in accepted) {
                val f = form[k] ?: k
                val core = key(stripTitle(f))
                if (core != k) cores.getOrPut(core) { HashSet() } += k
                val toks = core.split(' ')
                if (toks.size > 1) {
                    cores.getOrPut(toks.first()) { HashSet() } += k
                    cores.getOrPut(toks.last()) { HashSet() } += k
                }
            }
            fun genderOfTitle(k: String): Int? = titleOf(form[k] ?: "")?.let { TITLE_GENDER[it.lowercase()] }
            for ((core, users) in cores) {
                val titledGenders = users.mapNotNull { genderOfTitle(it) }.toSet()
                val distinctFull = users.map { key(stripTitle(form[it] ?: it)) }.filter { ' ' in it }.toSet()
                val ambiguous = titledGenders.size > 1 || distinctFull.size > 1 ||
                    users.count { titleOf(form[it] ?: "") != null && key(stripTitle(form[it]!!)) == core } > 1 && titledGenders.size != 1
                if (ambiguous) {
                    val sameCore = users.filter { key(stripTitle(form[it] ?: it)) == core }
                    val males = sameCore.filter { genderOfTitle(it) == 1 }.map { key(stripTitle(form[it]!!)) to it }
                    val v = genderVotes[core]
                    val femaleVoted = v != null && v[1] >= 2 && v[1] > v[0] * 2
                    if (core in accepted && distinctFull.size <= 1 && !femaleVoted) {
                        val male = sameCore.filter { genderOfTitle(it) == 1 }.maxByOrNull { (mid[it] ?: 0) + (speech[it] ?: 0) }
                        if (male != null && males.isNotEmpty()) union(male, core)
                    }
                    continue
                }
                users.forEach { if (core in accepted) union(core, it) else union(users.first(), it) }
            }
            val groups = accepted.groupBy { root(it) }
            val people = ArrayList<Dialogue.Person>()
            val byAlias = HashMap<String, Dialogue.Person>()
            for ((_, keys) in groups) {
                val best = keys.maxBy { (speech[it] ?: 0) * 3 + (mid[it] ?: 0) }
                val p = Dialogue.Person("b:" + best.replace(' ', '_'), form[best] ?: best)
                keys.forEach { p.aliases += form[it] ?: it; byAlias[it] = p }
                p.speeches = keys.sumOf { speech[it] ?: 0 }
                p.mentions = keys.sumOf { mid[it] ?: 0 }
                val tg = keys.mapNotNull { genderOfTitle(it) }
                var m = 0; var f = 0
                keys.forEach { k -> genderVotes[k]?.let { m += it[0]; f += it[1] } }
                p.gender = when {
                    tg.isNotEmpty() && tg.all { it == 1 } -> 1
                    tg.isNotEmpty() && tg.all { it == 2 } -> 2
                    (m >= 2 && m >= f * 2) || (m >= 1 && f == 0) -> 1
                    (f >= 2 && f >= m * 2) || (f >= 1 && m == 0) -> 2
                    else -> 0
                }
                people += p
            }
            // a bare surname or first name shared by nobody else points to its person too
            for (p in people.toList()) for (a in p.aliases.toList()) {
                val core = key(stripTitle(a))
                for (tok in core.split(' ')) if (tok.length > 2 && byAlias[tok] == null && cores[tok]?.let { u -> u.all { byAlias[it] == p } } == true) byAlias[tok] = p
            }
            // nicknames: "Lizzy" is the person called "Elizabeth" (not one only ever titled, like "Lady Catherine")
            for ((nick, full) in NICKNAMES) {
                val pn = byAlias[nick] ?: continue
                val pf = byAlias[full] ?: continue
                if (pn === pf || titleOf(pn.name) != null) continue
                if (pn.aliases.any { key(stripTitle(it)).split(' ').first() != nick }) continue
                if (pf.aliases.none { titleOf(it) == null && key(it).split(' ').first() == full }) continue
                pf.aliases += pn.aliases
                pf.speeches += pn.speeches
                pf.mentions += pn.mentions
                for ((k, v) in byAlias.entries.toList()) if (v === pn) byAlias[k] = pf
                people.remove(pn)
                // the name people use most is the one to show
                if (pn.speeches + pn.mentions > (pf.speeches + pf.mentions) / 2) pf.name = pn.name
            }
            people.sortByDescending { it.speeches * 3 + it.mentions }
            var narrator: Dialogue.Person? = null
            val thirdPerson = speech.values.sum()
            if (firstPerson >= 8 && firstPerson * 5 >= thirdPerson) {
                // the narrator is addressed by name but is never the subject of "said X"
                val best = vocatives.entries.filter { (k, v) -> v >= 5 && (speech[k] ?: 0) * 4 < v }.maxByOrNull { it.value }
                narrator = best?.let { byAlias[it.key] } ?: best?.let { e ->
                    Dialogue.Person("b:" + e.key.replace(' ', '_'), form[e.key] ?: e.key).also { p -> p.aliases += form[e.key] ?: e.key; byAlias[e.key] = p; people += p }
                }
            }
            return Cast(people, byAlias, narrator)
        }
    }
}
