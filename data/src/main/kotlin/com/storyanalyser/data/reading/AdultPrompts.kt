package com.storyanalyser.data.reading

import com.storyanalyser.domain.AdultCategory
import org.json.JSONArray
import org.json.JSONObject

/** What the readers are asked about a story's adult scenes, and how their answers are taken in. */
object AdultPrompts {
    const val SYSTEM = "You index works of fiction for their owner's private library: which stretches of a book or game are sex scenes, who is in them and of what kind they are. " +
        "You read every line, understand what is really happening, and describe it in neutral catalogue language without explicit wording. You answer with JSON only."

    private val KINDS = AdultCategory.entries.joinToString("\n") { "${it.key}: ${meaning(it)}" }
    private fun meaning(c: AdultCategory) = when (c) {
        AdultCategory.SOLO -> "one person alone, masturbation"
        AdultCategory.COUPLE -> "two people"
        AdultCategory.GROUP -> "four or more people, or several with one"
        AdultCategory.FOREPLAY -> "kissing, touching or undressing only, nothing further"
        AdultCategory.VOYEUR -> "someone secretly watches or is filmed. Not when the protagonist is meant to watch their own partner"
        AdultCategory.PUBLIC -> "in a public place or where they may be caught, or showing oneself"
        AdultCategory.INCEST -> "people in this scene are family, step-family or adoptive family to each other in this story. A pet name is not enough"
        AdultCategory.CHEATING -> "the protagonist hides this from their own partner. Not swinging, and not cuckold"
        AdultCategory.CUCKOLD -> "the protagonist's partner is with someone else and the protagonist did not agree (NTR). The protagonist is left out or only finds out"
        AdultCategory.NETORI -> "the protagonist takes someone who already has a partner"
        AdultCategory.CNC -> "they agreed beforehand to act as if one of them does not agree. Not noncon"
        AdultCategory.NONCON -> "someone does not or cannot agree, is forced, drugged, asleep or blackmailed into it. Not cnc"
        AdultCategory.BONDAGE -> "tied, cuffed or bound. Can be with bdsm"
        AdultCategory.SLEEP -> "someone is asleep or passed out"
        AdultCategory.HYPNOSIS -> "hypnosis or mind control, not just a slow corruption"
        AdultCategory.CROSSDRESS -> "crossdressing, sissy or feminization"
        AdultCategory.DENIAL -> "orgasm denial or edging, they are stopped from finishing"
        AdultCategory.SEXWORK -> "paying for it, escort or prostitution, everyone involved an adult"
        AdultCategory.TEACHER -> "teacher and student, both adults in this story"
        AdultCategory.SIZE -> "the size itself is the point: hyper, giant, or too big"
        AdultCategory.TRANSFORM -> "someone's body changes, including gender bend"
        AdultCategory.BDSM -> "bondage, dominance and submission, pain"
        AdultCategory.FEMDOM -> "a woman dominates"
        AdultCategory.CORRUPTION -> "someone is step by step turned to things they refused before"
        AdultCategory.PREGNANCY -> "someone is already pregnant. Wanting to breed, with nobody pregnant yet, is breeding"
        AdultCategory.BREEDING -> "the point is to breed or knock someone up. Not the same as pregnancy"
        AdultCategory.PEGGING -> "a strap-on used on someone. Femdom only when they are also dominated"
        AdultCategory.CUCKQUEAN -> "a woman watches her own partner with someone else. If the protagonist is the one left out, also follow the cuckold rule"
        AdultCategory.GANGBANG -> "several people with one, in turn or at once. Also group"
        AdultCategory.CHOKING -> "a hand on the throat or breath play, not choking on something"
        AdultCategory.APHRODISIAC -> "a drug or potion that makes them want it. Not the same as drunk"
        AdultCategory.SLAVE -> "kept and used as a sex slave. Everyone involved is an adult. Not one free use line"
        AdultCategory.MPREG -> "a man is pregnant"
        AdultCategory.HEAT -> "an animal-like heat or rut. Both are adults"
        AdultCategory.HANDS_BREASTS_FEET -> "done with hands, breasts or feet"
        AdultCategory.FACIAL -> "finishing on someone's body or face"
        AdultCategory.CREAMPIE -> "finishing inside"
        AdultCategory.SWINGING -> "the protagonist and a partner knowingly share, swap, or the protagonist wants the partner with someone else. Not a secret"
        AdultCategory.THREESOME -> "exactly three people taking part"
        else -> c.label.lowercase()
    }

    /**
     * How cheating and swinging are chosen. Repeated next to the kind list: a fast model (DeepSeek Flash)
     * follows a short rule beside the answer better than a definition further up.
     */
    private val REL = """
        |TAG cuckold, cheating AND swinging FROM THE PROTAGONIST (the block "AROUND THE PROTAGONIST"). Never more than one of these three:
        |- Only the protagonist with their own partner: none of the three.
        |- Partner with someone else, protagonist not taking part and they did not agree: cuckold. Not cheating, not swinging.
        |- Protagonist taking part with their partner and someone else, or they agreed, arranged it, or asked to watch: swinging.
        |- Protagonist with someone who is not a partner, while they have a partner who was not told: cheating. If that partner agreed: swinging.
        |- netori when the protagonist takes someone who already has a partner. It can sit beside cheating.
        |- ntr, netorare and cuckold are the key cuckold. hotwife, netorase and sharing on purpose are swinging.
        |- incest only when people in the scene are family in that block or the lines say so, including step-family. A pet name is not enough.
        |- cuckquean when a woman is the one left watching her partner. If the protagonist is that woman, the relationship tag is still cuckold.
        |- cnc is agreed play. noncon is when someone does not or cannot agree. Not both.
        |- people: those taking part. Not the protagonist when they only narrate or are left out. Do name their place in title and what.""".trimMargin()

    /** Who the default protagonist is, who they are with, and what the story reading already established. */
    class Viewpoint(val text: String)

    fun viewpoint(cast: Cast, hero: String?, partners: List<String>, family: List<String>, ties: List<String>, overview: String): Viewpoint {
        val sb = StringBuilder("AROUND THE PROTAGONIST\n")
        if (hero == null) {
            sb.append("No protagonist is set. Tag cheating and swinging only when these lines themselves say someone is unfaithful or that a couple agreed to share. Do not guess it from the kind of story.\n")
        } else {
            sb.append("The protagonist is ").append(cast.name(hero)).append(", the player's character. Judge every scene from their place in it.\n")
            sb.append(if (partners.isEmpty()) "No partner is recorded for them. Do not invent one.\n" else "Partner (love interest of the protagonist; use these names): " + partners.joinToString("; ") + "\n")
            if (family.isNotEmpty()) sb.append("Family of the protagonist: ").append(family.joinToString("; ")).append('\n')
            if (overview.isNotEmpty()) sb.append("Story so far: ").append(overview.take(900)).append('\n')
            if (ties.isNotEmpty()) {
                sb.append("Ties already read (the lines of this scene still decide):\n")
                ties.take(10).forEach { sb.append("- ").append(it.take(280)).append('\n') }
            }
        }
        return Viewpoint(sb.toString().trimEnd())
    }

    private val WHAT_COUNTS = """
        |- A scene is a stretch where sexual activity really happens in the story, whoever tells it and in whatever words, crude, poetic or old-fashioned: sex of any kind, sexual touching, masturbation, undressing or posing that is meant to arouse, also in a dream, a memory or a video someone watches.
        |- Not a scene: talking, joking, boasting or thinking about sex, a plan or an offer, swearing, a kiss or an embrace that leads to nothing, nudity without anything sexual, a doctor's examination, birth.
        |- Judge by what happens, not by single words. A sex scene can be told without one explicit word, and a page full of dirty words can be just an argument.""".trimMargin()

    /** One part of the story, read for its scenes. */
    fun find(story: String, castList: String, before: String, transcript: String, part: Int, total: Int, around: String = ""): String =
        """
        |STORY: $story — part ${part + 1} of $total.
        |
        |CAST (use these names exactly; number = lines spoken in the whole story):
        |$castList
        |${if (around.isEmpty()) "" else "\n$around\n"}
        |${if (before.isEmpty()) "" else "\nJUST BEFORE THIS PART (only so you know where you are):\n$before\n"}
        |YOUR PART. Each line starts with its number. "NAME: text" is speech, a line without a name is narration.
        |[choice]/[option] mark where a player chooses; [if …] marks a version shown only in that case; === starts a scene or chapter.
        |$transcript
        |
        |Find every sex scene in your part. Answer with this JSON and nothing else:
        |{"scenes":[{"from":123,"to":180,"title":"3 to 7 neutral words, and the protagonist's place in it","what":"one plain sentence: the protagonist's place (taking part, left out, or agreeing), who else, and where","people":["names of those taking part, not of those only mentioned"],"kinds":["keys from the list"],"shown":"yes" or "implied"}]}
        |
        |SCENES
        |$WHAT_COUNTS
        |- from: the line where it turns sexual, its lead-in included. to: the last line that belongs to it. Both copied from the numbers above. If it is already going on when your part begins, use the first number; if it goes on after your part ends, the last.
        |- One scene per occasion, from its lead-in to its end: other people, another place or another time is another scene. Changing position, a pause, or choices about what to do next and how to finish are still the same scene: don't cut it into pieces.
        |- Options that lead to sex with different people, or on different occasions, are separate scenes.
        |- shown "implied": the text skips over it, but makes clear that it happens there.
        |- kinds: all that clearly apply, only these keys:
        |$KINDS
        |
        |$REL
        |- "scenes":[] when there are none.
        """.trimMargin()

    /** A scene put to the second reader. */
    class Item(val id: String, val found: AdultNotes.Found, val excerpt: String)

    /** The second reading: is it really one, exactly where, and of what kind? */
    fun check(story: String, items: List<Item>, cast: Cast, facts: (String) -> List<String>, around: String = "", hero: String? = null): String {
        val sb = StringBuilder("STORY: $story\n\n")
        if (around.isNotEmpty()) sb.append(around).append("\n\n")
        if (cast.given.isNotEmpty()) sb.append(cast.given).append("\n\n")
        if (cast.note.isNotEmpty()) sb.append(cast.note).append("\n\n")
        val who = (items.flatMap { it.found.people } + listOfNotNull(hero)).distinct()
        if (who.isNotEmpty()) {
            sb.append("WHAT IS KNOWN ABOUT THE PEOPLE:\n")
            for (k in who) {
                val f = facts(k)
                sb.append("- ").append(cast.name(k))
                if (k == hero) sb.append(" — the protagonist")
                sb.append(": ").append(if (f.isEmpty()) "nothing noted" else f.joinToString("; ").take(900)).append('\n')
            }
        }
        sb.append("\nAnother reader marked these stretches of the story as sex scenes. Check each one against the lines. […] means lines left out in the middle of a long stretch; [picture: …] is the file name of a picture shown there. Lines marked (before) are the lead-in: that is where an agreement or a secret is usually said.\n")
        for (x in items) {
            sb.append("\n### ").append(x.id).append(if (x.found.title.isEmpty()) "" else ": ${x.found.title}").append(if (x.found.what.isEmpty()) "" else " — ${x.found.what}").append(if (x.found.people.isEmpty()) "" else " (people: ${x.found.people.joinToString { cast.name(it) }})").append("\n").append(x.excerpt).append('\n')
        }
        sb.append(
            """
            |
            |For every S number answer in this JSON and nothing else:
            |{"checks":[{"id":"S1","sexual":"yes" or "implied" or "no","people":["everyone taking part"],"kinds":["keys"],"title":"3 to 7 neutral words, and the protagonist's place in it","what":"one plain sentence: the protagonist's place (taking part, left out, or agreeing), who else, and where"}]}
            |
            |$WHAT_COUNTS
            |- sexual "implied": the text skips over it but makes clear that it happens there.
            |- people: those taking part. Keep the other reader's names (that reader knew the whole chapter) unless the lines clearly show someone else. Cast names exactly as above. Leave the protagonist out of people when they only narrate or are not there, and say that in title and what.
            |- kinds: all that clearly apply to this stretch, and nothing the lines don't show. Only these keys:
            |$KINDS
            |
            |$REL
            |""".trimMargin(),
        )
        return sb.toString()
    }

    // ---- answers -----------------------------------------------------------------------------------

    private fun JSONArray?.objs(): List<JSONObject> = this?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
    private fun JSONObject.str(k: String): String = (opt(k) as? String ?: "").trim()
    /** A list, or one string: Flash sometimes writes "cheating, swinging" instead of an array. */
    private fun JSONObject.strs(k: String): List<String> = when (val v = opt(k)) {
        is JSONArray -> (0 until v.length()).map { v.opt(it).toString().trim() }
        is String -> v.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
        else -> emptyList()
    }
    private fun num(x: Any?): Long? = when (x) { is Number -> x.toLong(); is String -> x.trim().trimStart('#').substringBefore(' ').toLongOrNull(); else -> null }
    fun kinds(l: List<String>): Set<String> = l.flatMap { it.split(',', ';') }.mapNotNull { AdultCategory.fromModel(it)?.key }.toSet()

    /** Takes a part's answer: [valid] are the line numbers of the part. A scene that names none of them is not taken. */
    fun takeFound(n: AdultNotes, p: AdultNotes.Part, o: JSONObject, cast: Cast, valid: java.util.TreeSet<Long>) {
        n.found.removeAll { it.part == p.index }
        for (s in o.optJSONArray("scenes").objs()) {
            val a = num(s.opt("from")) ?: continue
            val b = num(s.opt("to")) ?: a
            // numbers of headings and the like: the next real line inside
            val from = valid.ceiling(minOf(a, b)) ?: continue
            val to = valid.floor(maxOf(a, b)) ?: continue
            if (to < from) continue
            n.found += AdultNotes.Found(p.index, from, to, s.str("title").take(90), s.str("what").take(300), kinds(s.strs("kinds")), s.strs("people").mapNotNull { cast.key(it) }.distinct(), s.str("shown").lowercase() == "implied")
        }
    }
    class Verdict(val sexual: String, val people: List<String>, val kinds: Set<String>, val title: String, val what: String)

    fun takeChecks(o: JSONObject, cast: Cast): Map<String, Verdict> = o.optJSONArray("checks").objs().mapNotNull { c ->
        val sexual = when (val v = c.opt("sexual")) { true -> "yes"; false -> "no"; else -> v?.toString()?.lowercase()?.trim().orEmpty() }
        if (sexual !in setOf("yes", "implied", "no")) null
        else c.str("id") to Verdict(sexual, c.strs("people").mapNotNull { cast.key(it) }.distinct(), kinds(c.strs("kinds")), c.str("title").take(90), c.str("what").take(300))
    }.toMap()
}
