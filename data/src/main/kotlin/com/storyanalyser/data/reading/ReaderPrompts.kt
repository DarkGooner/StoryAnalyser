package com.storyanalyser.data.reading

import com.storyanalyser.data.ai.AiClient
import com.storyanalyser.domain.RelationType
import org.json.JSONArray
import org.json.JSONObject

/** Names people go by in the notes and the answers, and back to character keys. */
class Cast(entries: List<Pair<String, String>>) {
    /** key to the one name used for it everywhere; two characters with the same name get their key added. */
    val names: Map<String, String>
    /** What the person playing set about their version of the story; goes with every question. */
    var given: String = ""
    /** Something to know about the names in the lines. */
    var note: String = ""
    private val byName = HashMap<String, String>()

    init {
        val taken = HashSet<String>()
        names = entries.associate { (key, name) ->
            val n = name.trim().ifEmpty { key }
            key to (if (taken.add(n.lowercase())) n else "$n ($key)".also { taken.add(it.lowercase()) })
        }
        names.forEach { (k, n) -> byName[n.lowercase()] = k }
    }

    fun name(key: String): String = names[key] ?: key.removePrefix("~")
    /** Null for someone who isn't in the cast, and for a stand-in without a name ("???"). */
    fun key(name: String): String? = if (name.none { it.isLetter() }) null else name.trim().trim('"').lowercase().let { byName[it] ?: byName[it.trim('[', ']')] ?: byName["[$it]"] }
}

/** Everything said to the model, and how its answers are taken in. Nothing here looks at words of the story: the model reads, the app only keeps the books. */
object ReaderPrompts {
    const val SYSTEM = "You are a careful reader who keeps complete, exact notes on a story. You read every line in order, understand what is happening, and write down only what the text supports, " +
        "always with the numbers of the lines that show it. You never use outside knowledge of the story. You answer with JSON only."

    private val KINDS = "family, romance, friend, rival, acquaintance"

    /** The notes so far as text, within [budget] characters: recent parts in full, older ones shortened first. */
    fun notes(n: StoryNotes, cast: Cast, budget: Int, only: Set<String>? = null): String {
        val sb = StringBuilder()
        if (n.links.isNotEmpty()) {
            sb.append("RELATIONSHIPS SO FAR:\n")
            for (l in n.links) if (only == null || l.a in only || l.b in only) sb.append("R").append(l.id).append(": ").append(link(l, cast)).append('\n')
        }
        val people = n.people.filterKeys { only == null || it in only }
        if (people.isNotEmpty()) {
            sb.append("\nPEOPLE SO FAR:\n")
            val room = budget / 2
            var used = 0
            for ((k, f) in people.entries.sortedByDescending { it.value.size }) {
                val line = "- ${cast.name(k)}: " + f.joinToString("; ") { it.text }
                val cut = if (used + line.length > room) line.take(220) else line
                used += cut.length; sb.append(cut).append('\n')
            }
        }
        val read = n.parts.filter { it.summary.isNotEmpty() }
        if (read.isNotEmpty()) {
            sb.append("\nTHE STORY SO FAR:\n")
            var room = (budget - sb.length).coerceAtLeast(budget / 4)
            // newest first when deciding what stays whole
            val kept = HashMap<Int, String>()
            for (p in read.asReversed()) {
                val t = if (p.summary.length <= room) p.summary else p.summary.take(minOf(260, maxOf(room, 120))) + "…"
                kept[p.index] = t; room -= t.length
            }
            for (p in read) sb.append("Part ").append(p.index + 1).append(" (").append(p.title).append("): ").append(kept[p.index]).append('\n')
        }
        return sb.toString()
    }

    fun link(l: StoryNotes.Link, cast: Cast): String =
        "${cast.name(l.a)} is ${cast.name(l.b)}'s ${l.aIs}; ${cast.name(l.b)} is ${cast.name(l.a)}'s ${l.bIs} [${l.kind}${if (l.state.isNotEmpty()) ", ${l.state}" else ""}] — ${l.why}"

    fun part(story: String, n: StoryNotes, cast: Cast, castList: String, transcript: String, part: Int, total: Int, notesBudget: Int): String =
        """
        |STORY: $story — part ${part + 1} of $total
        |
        |CAST (use these names exactly; number = how many lines they speak in the whole story):
        |$castList
        |
        |YOUR NOTES FROM THE EARLIER PARTS:
        |${notes(n, cast, notesBudget).ifEmpty { "(this is the first part)" }}
        |
        |THE NEXT PART OF THE STORY. Each line starts with its number. "NAME: text" is speech (a line in parentheses is that person's thought), a line without a name is narration or the main character's view.
        |[choice]/[option] mark where the player chooses: options are alternatives, not things that all happen. [if …] marks a version shown only in that case.
        |$transcript
        |
        |Read all of it, then update your notes. Answer with this JSON and nothing else:
        |{"title":"short title for this part",
        | "summary":"what happens in this part, start to end, in 8-14 sentences: who does what, why, what is learned, decided or changed, and how scenes lead into each other. Say when something depends on a choice",
        | "events":[{"line":123,"text":"one important thing that happens"}],
        | "people":[{"name":"","facts":[{"text":"new fact: who they are, age if stated, job, past, wishes, secrets, what they did","line":123}]}],
        | "relationships":[{"a":"","b":"","a_is":"what a is to b","b_is":"what b is to a","kind":"$KINDS","state":"" or "past" or "one-sided" or "secret" or "pretended" or "uncertain","why":"one sentence on what in the story shows it","lines":[123,130]}],
        | "changed":[{"id":"R4","a":"","b":"","a_is":"what a is now","b_is":"what b is now","kind":"","state":"","why":"what changed or was wrong","lines":[140],"was_wrong":false}],
        | "again":[{"id":"R2","lines":[150]}]}
        |
        |RULES
        |- events: 6-15, in order.
        |- people: only NEW facts. Include people who are only talked about.
        |- relationships: only NEW ties between two people that matter to them or the story: family, love, sex, friendship, rivalry, work, school, living together. Someone met once in passing is a fact, not a relationship.
        |- Understand, don't match words. "Mom", "sis", "daddy", "bro" can be a joke, a nickname, a role-play or about someone else. A joke, insult, lie or wish is not a relationship. Work out who is really speaking and about whom.
        |- a_is and b_is say what each one IS to the other, as a person telling the story would put it in one to three words: a_is "mother", b_is "son"; a_is "ex-girlfriend", b_is "ex-boyfriend"; a_is "landlady", b_is "tenant"; a_is "childhood friend"; a_is "casual lover". Never name an event ("first date", "party guest", "sexual partner last night"): name where the two stand.
        |- The same two people can have a family tie, a friendship and a romance at once, each on its own. Friends who fall in love keep the friendship and get a NEW romance entry.
        |- If one tie moved on within its kind (dating → broken up → together again, strangers → friends) or ended, use "changed" with its R number instead of adding another; set was_wrong true only when your earlier note was mistaken. Use "again" when this part clearly shows a known tie once more.
        |- state: leave it empty for a tie that simply holds now. "past": it is over. "one-sided": only one of them feels it. "uncertain": the story itself leaves open whether it is true.
        |- Stories with choices have versions that exclude each other. What happens only after one option or in one ending (they marry, break up, someone dies) does not change the tie itself: keep the tie as it stands on the way there, and write the outcome as a fact ("in the ending where …").
        |- Never put a name in a_is or b_is ("Lara's lover"): just "lover".
        |- "???", "Girl", "Guy" and the like are people not named yet. If you can tell who it is, use the real name. Never write a relationship with someone unnamed.
        |- lines: the numbers of the lines that prove it, copied from above. Nothing without a line.
        """.trimMargin()

    private val TIE_RULES = """
        |- Understand, don't match words. "Mom", "sis", "daddy", "bro" can be a joke, a nickname, a role-play or about someone else. A joke, insult, lie or wish is not a relationship. Work out who is really speaking and about whom.
        |- a_is and b_is say what each one IS to the other, as a person telling the story would put it in one to three words: a_is "mother", b_is "son"; a_is "ex-girlfriend", b_is "ex-boyfriend"; a_is "landlady", b_is "tenant"; a_is "childhood friend"; a_is "casual lover". Never name an event ("first date", "party guest") and never put a name in it ("Lara's lover").
        |- The same two people can have a family tie, a friendship and a romance at once, each on its own.
        |- kind: exactly one of $KINDS. Husband and wife, relatives and in-laws are "family"; lovers, exes and engaged people "romance"; work, school and neighbours "acquaintance".
        |- state: empty for a tie that simply holds. "past": it is over. "one-sided": only one of them feels it. "uncertain": the story itself leaves open whether it is true.
        |- "???", "Girl", "Guy" and the like are people not named yet. If you can tell who it is, use the real name. Never write a relationship with someone unnamed.""".trimMargin()

    /** One part read on its own, at the same time as the others; [before] is how the previous part ended. */
    fun alone(story: String, castList: String, before: String, transcript: String, part: Int, total: Int): String =
        """
        |STORY: $story — part ${part + 1} of $total. Other readers take the other parts; your notes will be joined with theirs in story order.
        |
        |CAST (use these names exactly; number = how many lines they speak in the whole story):
        |$castList
        |${if (before.isEmpty()) "" else "\nJUST BEFORE THIS PART (only so you know where you are; take no notes on it):\n$before\n"}
        |YOUR PART. Each line starts with its number. "NAME: text" is speech (a line in parentheses is that person's thought), a line without a name is narration or the main character's view.
        |[choice]/[option] mark where the player chooses: options are alternatives, not things that all happen. [if …] marks a version shown only in that case.
        |$transcript
        |
        |Read all of it, then write your notes as this JSON and nothing else:
        |{"title":"short title for this part",
        | "summary":"what happens, start to end, in 8-14 sentences: who does what, why, what is learned, decided or changed, and how scenes lead into each other. Say when something depends on a choice or belongs to one ending",
        | "events":[{"line":123,"text":"one important thing that happens"}],
        | "people":[{"name":"","facts":[{"text":"who they are, age if stated, job, past, wishes, secrets, what they did","line":123}]}],
        | "relationships":[{"a":"","b":"","a_is":"what a is to b","b_is":"what b is to a","kind":"$KINDS","state":"" or "past" or "one-sided" or "secret" or "pretended" or "uncertain","why":"one sentence on what in this part shows it","lines":[123,130]}]}
        |
        |RULES
        |- events: 6-15, in order.
        |- people: the facts this part brings out, also about people who are only talked about. At most 6 each, the telling ones.
        |- relationships: ties between two people that matter to them or the story: family, love, sex, friendship, rivalry, work, school, living together, as they stand in THIS part. Someone met once in passing is a fact, not a relationship.
        |$TIE_RULES
        |- lines: the numbers of the lines that prove it, copied from above. Nothing without a line.
        """.trimMargin()

    /** Two people and every note the parts took on them, with the lines those rest on. */
    class Pair2(val id: String, val a: String, val b: String, val notes: List<StoryNotes.Tie>, val excerpt: String)

    /**
     * How each pair stands over the whole story, decided by a reader who sees what every part noted
     * on the two, the story's own lines, and a summary of everything else.
     */
    fun settle(story: String, pairs: List<Pair2>, n: StoryNotes, cast: Cast, budget: Int): String {
        val parts = n.parts.filter { it.summary.isNotEmpty() }
        val each = (budget / parts.size.coerceAtLeast(1)).coerceAtLeast(200)
        val sb = StringBuilder("STORY: $story\n\nWHAT HAPPENS, part by part:\n")
        for (p in parts) sb.append("Part ").append(p.index + 1).append(" (").append(p.title).append("): ").append(p.summary.take(each)).append('\n')
        sb.append(cast.given.ifEmpty { "" }.let { if (it.isEmpty()) "" else "\n$it\n" }).append("\nEach part was read by a different reader. Below are pairs of people: what each reader noted on the two (5.2 = part 5, note 2), and the story's own lines behind the notes. The notes can be wrong; the lines are the story.\n")
        for (x in pairs) {
            sb.append("\n### ").append(x.id).append(": ").append(cast.name(x.a)).append(" and ").append(cast.name(x.b)).append('\n')
            for (t in x.notes) sb.append(t.ref).append(": ").append(cast.name(t.a)).append(" = ").append(t.aIs).append(", ").append(cast.name(t.b)).append(" = ").append(t.bIs)
                .append(" [").append(t.kind).append(if (t.state.isNotEmpty()) ", ${t.state}" else "").append("] — ").append(t.why).append('\n')
            sb.append("Lines:\n").append(x.excerpt)
        }
        sb.append(
            """
            |
            |For every pair decide what the two really are to each other over the whole story.
            |Answer with JSON only: {"pairs":[{"id":"P1","ties":[{"who":{"Anna":"ex-girlfriend","Ben":"ex-boyfriend"},"kind":"$KINDS","state":"" or "past" or "one-sided" or "secret" or "pretended" or "uncertain","why":"one or two sentences: how it began, how it changed, where it stands","from":["1.2","5.2"]}],"because":"only when ties is empty: why there is nothing"}]}
            |- Every pair once. Usually one tie; two or three when they are of different kinds (sister and rival, friend and lover). Never two of the same kind.
            |- who: the two names, each with what THAT person is: Anna is the ex-girlfriend, Ben is the ex-boyfriend. One to three words, a plain noun as on a family tree ("lover", "foster mother", "boss", "blackmailer", "imaginary friend"), never a sentence, never "his" or "her".
            |- from: the note numbers this tie rests on.
            |- ties: [] when the lines show no lasting tie: a joke, a role-play, a misread speaker, a passing meeting.
            |- Follow it through the story: strangers who become lovers are lovers; a couple that breaks up for good is "past"; someone revealed as sister is a sister. Later parts know more than earlier ones.
            |- Stories with choices have versions that exclude each other. What happens only after one option or in one ending (they marry, break up, someone dies) does not change the tie: give it as it stands on the way there, and put the outcome in "why".
            |- state: empty for a tie that simply holds.
            |""".trimMargin(),
        )
        return sb.append(TIE_RULES).toString()
    }

    /** Facts that say the same thing twice, noted by readers who didn't know of each other. */
    fun repeats(people: List<Pair<String, List<Pair<Int, String>>>>): String =
        "Notes on people in a story, taken by several readers who did not see each other's notes. Some facts are there twice in other words.\n" +
            people.joinToString("\n") { (name, facts) -> "\n$name\n" + facts.joinToString("\n") { "${it.first}. ${it.second}" } } +
            "\n\nFor each person, find the facts that add nothing to an earlier one about the same person. Keep the fuller one. Answer with JSON only: {\"drop\":[12,31]}"

    /** Second reading: only the evidence, with the lines around it, and a plain question per tie. */
    fun check(story: String, items: List<Pair<StoryNotes.Link, String>>, cast: Cast, n: StoryNotes): String {
        val sb = StringBuilder("STORY: $story\n\n${cast.given}\n\nAnother reader noted these ties between people. Check each one against the story's own lines. Be strict: the notes may be wrong.\n")
        for ((l, excerpt) in items) {
            sb.append("\n### R").append(l.id).append(": ").append(link(l, cast)).append('\n')
            if (l.checked == "doubt") sb.append("(One reader said no to this one. Look again: is there really nothing of this kind between them, or is only the label wrong?)\n")
            for (k in listOf(l.a, l.b)) n.people[k]?.take(8)?.let { f -> sb.append("Notes on ").append(cast.name(k)).append(": ").append(f.joinToString("; ") { it.text }.take(700)).append('\n') }
            sb.append("Lines:\n").append(excerpt)
        }
        sb.append(
            """
            |
            |For each R number decide:
            |- "yes": the lines (with the notes) really show this tie, the right way round.
            |- "fix": there is a tie but it is described wrongly: name both people again as a and b, and give the right a_is, b_is, kind and state. Look closely at who is which: a man is not a "girlfriend", the older one is not the "daughter".
            |  If only the label is wrong (it says "ex" but they are together, "friend" but they are lovers), that is "fix", not "no".
            |- "no": these two have no such kind of tie at all: a joke, a nickname, role-play, a misread speaker, or a meeting with no lasting tie.
            |Also "fix" when a_is or b_is names an event or is vague ("sexual partner", "first date"): say what they are to each other in one to three words.
            |because: with "yes" and "no" a short reason. With "fix" it is shown to people reading about the story: one sentence on what the two are to each other and how that came about, never about lines, notes or what is missing.
            |Answer with JSON only: {"checks":[{"id":"R1","verdict":"yes","because":"short reason"},{"id":"R2","verdict":"fix","a":"","b":"","a_is":"what a is","b_is":"what b is","kind":"$KINDS","state":"","because":""}]}
            """.trimMargin(),
        )
        return sb.toString()
    }

    fun overview(story: String, n: StoryNotes, cast: Cast, budget: Int): String =
        """
        |STORY: $story
        |
        |${cast.given}
        |
        |These are complete notes from reading the whole story in order.
        |${notes(n, cast, budget)}
        |
        |Write the summary of the whole story. Answer with JSON only:
        |{"overview":"the whole story from beginning to where it stops, in 4-8 paragraphs separated by \n\n: the premise, the main line of events in order, the important side stories, secrets and turning points, and where things stand at the end",
        | "people":[{"name":"","who":"one or two sentences: who they are and their part in the story"}]}
        |people: everyone who matters, most important first. Use only these notes.
        """.trimMargin()

    // ---- answers -----------------------------------------------------------------------------------

    /** The JSON object in an answer, or null when there is none (a refusal, an apology, a cut-off reply). */
    fun json(answer: String): JSONObject? {
        val t = AiClient.stripThinking(answer)
        val a = t.indexOf('{'); val b = t.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        return runCatching { JSONObject(t.substring(a, b + 1)) }.getOrNull()
    }

    private fun JSONArray?.objs(): List<JSONObject> = this?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
    private fun JSONObject.str(k: String): String = (opt(k) as? String ?: "").trim()
    private fun JSONObject.nums(k: String, valid: (Long) -> Boolean): List<Long> = optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull { num(a.opt(it)) } }.orEmpty().filter(valid)
    private fun num(x: Any?): Long? = when (x) { is Number -> x.toLong(); is String -> x.trim().trimStart('#').toLongOrNull(); else -> null }
    private fun kind(s: String): String {
        val k = s.lowercase()
        return RelationType.entries.firstOrNull { it.key == k }?.key
            // "family/romance", "marriage": the first kind it names, or what such a word stands for
            ?: RelationType.entries.filter { it.key in k }.minByOrNull { k.indexOf(it.key) }?.key
            ?: RelationType.guess(k).takeIf { it != RelationType.NEUTRAL }?.key ?: RelationType.ACQUAINTANCE.key
    }
    private fun JSONObject.ref(): Int? = str("id").removePrefix("R").toIntOrNull() ?: (opt("id") as? Number)?.toInt()
    /** What [l].a and [l].b are, whichever way round the answer lists the two; null when it names other people. */
    private fun sides(o: JSONObject, l: StoryNotes.Link, cast: Cast): Pair<String, String>? {
        val a = noun(o.str("a_is"), cast); val b = noun(o.str("b_is"), cast)
        val ka = cast.key(o.str("a")); val kb = cast.key(o.str("b"))
        return when {
            ka == null && kb == null -> a to b
            (ka == null || ka == l.a) && (kb == null || kb == l.b) -> a to b
            (ka == null || ka == l.b) && (kb == null || kb == l.a) -> b to a
            else -> null
        }
    }
    private fun state(s: String) = s.lowercase().takeIf { it in setOf("past", "one-sided", "secret", "pretended", "uncertain") } ?: ""
    /** "Lara's lover" is "Lover": the row already says whose. */
    private fun noun(s: String, cast: Cast): String {
        val t = s.trim().trimEnd('.')
        val own = t.indexOf("'s ").takeIf { it > 0 && cast.key(t.substring(0, it)) != null }
        return (if (own != null) t.substring(own + 3) else t).take(48).replaceFirstChar { it.uppercase() }
    }

    /**
     * Takes one part's answer into the notes. Lines the model names that are not in the part are
     * dropped, and a tie left with no line is not taken. Returns false when the answer isn't usable.
     */
    fun takePart(n: StoryNotes, p: StoryNotes.Part, o: JSONObject, cast: Cast, valid: (Long) -> Boolean): Boolean {
        val summary = o.str("summary")
        if (summary.length < 40) return false
        p.title = o.str("title").take(90).ifEmpty { "Part ${p.index + 1}" }
        p.summary = summary
        o.optJSONArray("events").objs().forEach { e -> num(e.opt("line"))?.takeIf(valid)?.let { s -> e.str("text").takeIf { it.isNotEmpty() }?.let { n.events += StoryNotes.Event(p.index, s, it) } } }
        o.optJSONArray("people").objs().forEach { q ->
            val name = q.str("name").ifEmpty { return@forEach }
            if (name.none { it.isLetter() }) return@forEach
            val key = cast.key(name) ?: "~$name"
            val list = n.people.getOrPut(key) { ArrayList() }
            q.optJSONArray("facts").objs().forEach { f -> f.str("text").takeIf { t -> t.isNotEmpty() && list.none { it.text.equals(t, true) } }?.let { list += StoryNotes.Fact(it, num(f.opt("line"))?.takeIf(valid)) } }
        }
        o.optJSONArray("changed").objs().forEach { c ->
            val l = n.links.firstOrNull { it.id == c.ref() } ?: return@forEach
            val lines = c.nums("lines", valid)
            if (lines.isEmpty()) return@forEach
            val (na, nb) = sides(c, l, cast) ?: return@forEach
            val newKind = c.str("kind").ifEmpty { null }?.let(::kind)
            // friends who became lovers are still friends: another kind of tie is a second tie
            if (newKind != null && newKind != l.kind && l.kind != RelationType.ACQUAINTANCE.key && c.opt("was_wrong") != true && na.isNotEmpty()) {
                val same = n.links.firstOrNull { it.pair == l.pair && it.kind == newKind }
                if (same != null) same.lines += lines
                else n.links += StoryNotes.Link(n.nextLinkId++, l.a, l.b, na, nb.ifEmpty { na }, newKind, state(c.str("state")), c.str("why").take(300), p.index).apply { this.lines += lines }
                return@forEach
            }
            val before = l.aIs + if (l.state.isNotEmpty()) " (${l.state})" else ""
            if (na.isNotEmpty()) l.aIs = na
            if (nb.isNotEmpty()) l.bIs = nb
            if (c.str("kind").isNotEmpty()) l.kind = kind(c.str("kind"))
            l.state = state(c.str("state"))
            c.str("why").takeIf { it.isNotEmpty() }?.let { l.why = it.take(300) }
            val after = l.aIs + if (l.state.isNotEmpty()) " (${l.state})" else ""
            if (before != after) l.history += "Part ${p.index + 1}: $before → $after"
            l.lines += lines; l.checked = ""
        }
        o.optJSONArray("again").objs().forEach { c -> n.links.firstOrNull { it.id == c.ref() }?.let { it.lines += c.nums("lines", valid).take(4) } }
        o.optJSONArray("relationships").objs().forEach { r ->
            val a = cast.key(r.str("a")) ?: return@forEach
            val b = cast.key(r.str("b")) ?: return@forEach
            val aIs = noun(r.str("a_is"), cast); val bIs = noun(r.str("b_is"), cast)
            val lines = r.nums("lines", valid)
            if (a == b || aIs.isEmpty() || lines.isEmpty()) return@forEach
            val k = kind(r.str("kind"))
            // the same two people and the same kind of tie is one tie, however often it is reported
            val same = n.links.firstOrNull { it.pair == setOf(a, b) && it.kind == k }
            if (same != null) { same.lines += lines; return@forEach }
            n.links += StoryNotes.Link(n.nextLinkId++, a, b, aIs, bIs.ifEmpty { aIs }, k, state(r.str("state")), r.str("why").take(300), p.index).apply { this.lines += lines }
        }
        return true
    }

    /** Takes the notes of a part read on its own. */
    fun takeAlone(n: StoryNotes, p: StoryNotes.Part, o: JSONObject, cast: Cast, valid: (Long) -> Boolean): Boolean {
        val found = o.optJSONArray("relationships").objs()
        o.remove("relationships"); o.remove("changed"); o.remove("again")
        if (!takePart(n, p, o, cast, valid)) return false
        p.ties.clear()
        for (r in found) {
            val a = cast.key(r.str("a")) ?: continue
            val b = cast.key(r.str("b")) ?: continue
            val aIs = noun(r.str("a_is"), cast); val bIs = noun(r.str("b_is"), cast)
            val lines = r.nums("lines", valid)
            if (a == b || aIs.isEmpty() || lines.isEmpty()) continue
            p.ties += StoryNotes.Tie("${p.index + 1}.${p.ties.size + 1}", a, b, aIs, bIs.ifEmpty { aIs }, kind(r.str("kind")), state(r.str("state")), r.str("why").take(300), lines)
        }
        return true
    }

    /** Takes the settled pairs. Returns the ids answered for; pairs with nothing between them are listed as dropped by the caller. */
    fun takeSettled(n: StoryNotes, o: JSONObject, pairs: List<Pair2>, cast: Cast): Map<String, String?> {
        val done = HashMap<String, String?>()
        for (x in o.optJSONArray("pairs").objs()) {
            val p = pairs.firstOrNull { it.id == x.str("id") } ?: continue
            if (p.id in done) continue
            var taken = 0
            for (r in x.optJSONArray("ties").objs()) {
                val who = r.optJSONObject("who")?.let { w -> w.keys().asSequence().mapNotNull { name -> cast.key(name)?.let { it to noun(w.optString(name), cast) } }.toMap() }
                val a = p.a; val b = p.b
                if (who == null || who.keys != setOf(a, b)) continue
                var aIs = who.getValue(a); var bIs = who.getValue(b).ifEmpty { aIs }
                // what every part called the one must not end up on the other ("Matt, ex-girlfriend")
                fun called(who: String, label: String) = p.notes.count { t -> (if (t.a == who) t.aIs else t.bIs).equals(label, true) }
                if (!aIs.equals(bIs, true) && called(a, aIs) + called(b, bIs) < called(a, bIs) + called(b, aIs)) { val x = aIs; aIs = bIs; bIs = x }
                // a sentence is not a label: the last part's own word for it, if that is short
                fun brief(who: String, label: String) = if (label.split(' ').size <= 4) label else p.notes.map { t -> if (t.a == who) t.aIs else t.bIs }.lastOrNull { it.split(' ').size <= 3 } ?: label
                aIs = brief(a, aIs); bIs = brief(b, bIs)
                val k = kind(r.str("kind"))
                if (setOf(a, b) != setOf(p.a, p.b) || a == b || aIs.isEmpty() || n.links.any { it.pair == setOf(a, b) && it.kind == k }) continue
                val named = r.optJSONArray("from")?.let { f -> (0 until f.length()).map { f.opt(it).toString().trim() } }.orEmpty()
                val from = p.notes.filter { it.ref in named }.ifEmpty { p.notes.filter { it.kind == k } }.ifEmpty { p.notes }
                n.links += StoryNotes.Link(n.nextLinkId++, a, b, aIs, bIs, k, state(r.str("state")), r.str("why").take(400), from.first().ref.substringBefore('.').toInt() - 1, "ok").apply {
                    for (t in from) {
                        lines += t.lines
                        val label = if (t.a == a) t.aIs else t.bIs
                        if (history.lastOrNull()?.substringAfter(": ") != label) history += "Part ${t.ref.substringBefore('.')}: $label"
                    }
                }
                taken++
            }
            done[p.id] = if (taken > 0) null else x.str("because").ifEmpty { "nothing lasting in their lines" }
        }
        return done
    }

    fun numbers(o: JSONObject, k: String): Set<Int> = o.optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull { num(a.opt(it))?.toInt() } }.orEmpty().toSet()

    /** The second reading's verdicts. Returns the ids it answered for. */
    fun takeChecks(n: StoryNotes, o: JSONObject, cast: Cast): Set<Int> {
        val done = HashSet<Int>()
        o.optJSONArray("checks").objs().forEach { c ->
            val l = n.links.firstOrNull { it.id == c.ref() } ?: return@forEach
            when (c.str("verdict").lowercase()) {
                "yes" -> l.checked = "ok"
                "fix" -> {
                    val before = l.aIs
                    sides(c, l, cast)?.let { (a, b) -> if (a.isNotEmpty()) l.aIs = a; if (b.isNotEmpty()) l.bIs = b }
                    if (c.str("kind").isNotEmpty()) l.kind = kind(c.str("kind"))
                    l.state = state(c.str("state"))
                    if (before != l.aIs) l.history += "Corrected on second reading: $before → ${l.aIs}"
                    c.str("because").takeIf { it.isNotEmpty() }?.let { l.why = it.take(300) }
                    l.checked = "ok"
                }
                // a tie with several lines behind it isn't thrown out on one opinion
                "no" -> if (l.lines.size >= 3 && l.checked != "doubt") l.checked = "doubt" else { n.dropped += "${cast.name(l.a)} – ${cast.name(l.b)} (${l.aIs}): ${c.str("because").take(200)}"; n.links.remove(l) }
                else -> return@forEach
            }
            done += l.id
        }
        // a correction can turn one tie into another that is already there
        val seen = HashSet<Pair<Set<String>, String>>()
        n.links.sortedByDescending { it.lines.size }.forEach { if (!seen.add(it.pair to it.kind)) n.links.remove(it) }
        return done
    }

    fun takeOverview(n: StoryNotes, o: JSONObject, cast: Cast): Boolean {
        val t = o.str("overview")
        if (t.length < 80) return false
        n.overview = t
        n.who.clear()
        o.optJSONArray("people").objs().forEach { p -> p.str("name").takeIf { it.isNotEmpty() }?.let { n.who[cast.key(it) ?: "~$it"] = p.str("who") } }
        return true
    }
}
