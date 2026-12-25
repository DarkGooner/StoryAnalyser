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
        AdultCategory.VOYEUR -> "someone secretly watches, films or is watched"
        AdultCategory.PUBLIC -> "in a public place or where they may be caught, or showing oneself"
        AdultCategory.INCEST -> "the people having sex are family, step-family or adoptive family to each other in this story"
        AdultCategory.CHEATING -> "someone in it is in a relationship with another person who doesn't agree or know"
        AdultCategory.NONCON -> "someone does not or cannot agree, is forced, drugged, asleep or blackmailed into it"
        AdultCategory.BDSM -> "bondage, dominance and submission, pain"
        AdultCategory.FEMDOM -> "a woman dominates"
        AdultCategory.CORRUPTION -> "someone is step by step turned to things they refused before"
        AdultCategory.PREGNANCY -> "pregnant partner, or making pregnant is the point"
        AdultCategory.HANDS_BREASTS_FEET -> "done with hands, breasts or feet"
        AdultCategory.FACIAL -> "finishing on someone's body or face"
        AdultCategory.CREAMPIE -> "finishing inside"
        AdultCategory.SWINGING -> "partners share each other knowingly"
        else -> c.label.lowercase()
    }

    private val WHAT_COUNTS = """
        |- A scene is a stretch where sexual activity really happens in the story, whoever tells it and in whatever words, crude, poetic or old-fashioned: sex of any kind, sexual touching, masturbation, undressing or posing that is meant to arouse, also in a dream, a memory or a video someone watches.
        |- Not a scene: talking, joking, boasting or thinking about sex, a plan or an offer, swearing, a kiss or an embrace that leads to nothing, nudity without anything sexual, a doctor's examination, birth.
        |- Judge by what happens, not by single words. A sex scene can be told without one explicit word, and a page full of dirty words can be just an argument.""".trimMargin()

    /** One part of the story, read for its scenes. */
    fun find(story: String, castList: String, before: String, transcript: String, part: Int, total: Int): String =
        """
        |STORY: $story — part ${part + 1} of $total.
        |
        |CAST (use these names exactly; number = lines spoken in the whole story):
        |$castList
        |${if (before.isEmpty()) "" else "\nJUST BEFORE THIS PART (only so you know where you are):\n$before\n"}
        |YOUR PART. Each line starts with its number. "NAME: text" is speech, a line without a name is narration.
        |[choice]/[option] mark where a player chooses; [if …] marks a version shown only in that case; === starts a scene or chapter.
        |$transcript
        |
        |Find every sex scene in your part. Answer with this JSON and nothing else:
        |{"scenes":[{"from":123,"to":180,"title":"3 to 7 neutral words: who and where","what":"one plain sentence: who, where, and how it comes about","people":["names of those taking part, not of those only mentioned"],"kinds":["keys from the list"],"shown":"yes" or "implied"}]}
        |
        |SCENES
        |$WHAT_COUNTS
        |- from: the line where it turns sexual, its lead-in included. to: the last line that belongs to it. Both copied from the numbers above. If it is already going on when your part begins, use the first number; if it goes on after your part ends, the last.
        |- One scene per occasion, from its lead-in to its end: other people, another place or another time is another scene. Changing position, a pause, or choices about what to do next and how to finish are still the same scene: don't cut it into pieces.
        |- Options that lead to sex with different people, or on different occasions, are separate scenes.
        |- shown "implied": the text skips over it, but makes clear that it happens there.
        |- kinds: all that clearly apply, only these keys:
        |$KINDS
        |- "scenes":[] when there are none.
        """.trimMargin()

    /** A scene put to the second reader. */
    class Item(val id: String, val found: AdultNotes.Found, val excerpt: String)

    /** The second reading: is it really one, exactly where, and of what kind? */
    fun check(story: String, items: List<Item>, cast: Cast, facts: (String) -> List<String>): String {
        val sb = StringBuilder("STORY: $story\n\n")
        if (cast.given.isNotEmpty()) sb.append(cast.given).append("\n\n")
        if (cast.note.isNotEmpty()) sb.append(cast.note).append("\n\n")
        val who = items.flatMap { it.found.people }.distinct()
        if (who.isNotEmpty()) {
            sb.append("WHAT IS KNOWN ABOUT THE PEOPLE:\n")
            for (k in who) {
                val f = facts(k)
                sb.append("- ").append(cast.name(k)).append(": ").append(if (f.isEmpty()) "nothing noted" else f.joinToString("; ").take(700)).append('\n')
            }
        }
        sb.append("\nAnother reader marked these stretches of the story as sex scenes. Check each one against the lines. […] means lines left out in the middle of a long stretch; [picture: …] is the file name of a picture shown there.\n")
        for (x in items) {
            sb.append("\n### ").append(x.id).append(if (x.found.title.isEmpty()) "" else ": ${x.found.title}").append(if (x.found.what.isEmpty()) "" else " — ${x.found.what}").append(if (x.found.people.isEmpty()) "" else " (people: ${x.found.people.joinToString { cast.name(it) }})").append("\n").append(x.excerpt).append('\n')
        }
        sb.append(
            """
            |
            |For every S number answer in this JSON and nothing else:
            |{"checks":[{"id":"S1","sexual":"yes" or "implied" or "no","people":["everyone taking part"],"kinds":["keys"],"title":"3 to 7 neutral words","what":"one plain sentence without explicit wording"}]}
            |
            |$WHAT_COUNTS
            |- sexual "implied": the text skips over it but makes clear that it happens there.
            |- people: keep the other reader's names (that reader knew the whole chapter) unless the lines clearly show someone else. Cast names exactly as above.
            |- kinds: all that clearly apply to this stretch, and nothing the lines don't show. Only these keys:
            |$KINDS
            |""".trimMargin(),
        )
        return sb.toString()
    }

    // ---- answers -----------------------------------------------------------------------------------

    private fun JSONArray?.objs(): List<JSONObject> = this?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
    private fun JSONObject.str(k: String): String = (opt(k) as? String ?: "").trim()
    private fun JSONObject.strs(k: String): List<String> = optJSONArray(k)?.let { a -> (0 until a.length()).map { a.opt(it).toString().trim() } }.orEmpty()
    private fun num(x: Any?): Long? = when (x) { is Number -> x.toLong(); is String -> x.trim().trimStart('#').substringBefore(' ').toLongOrNull(); else -> null }
    fun kinds(l: List<String>): Set<String> = l.map { it.lowercase().trim().replace(' ', '_') }.filter { AdultCategory.of(it) != null }.toSet()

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
