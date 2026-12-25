package com.storyanalyser.data.reading

import com.storyanalyser.data.db.RelationshipEntity
import com.storyanalyser.domain.RelationType
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the AI model wrote down while reading a story from start to end: a summary of every part, the
 * key events, facts about each person, and how people are tied to each other. Every event, fact and
 * tie names the timeline lines ([TimelineEntity.seq]) it rests on.
 */
class StoryNotes {
    enum class Stage { READING, CHECKING, SUMMING, DONE }

    /** One stretch of the story sent in one request. [status]: "" (not yet), "read", "unread" (no model would answer). */
    class Part(val index: Int, val from: Long, val to: Long, var title: String = "", var summary: String = "", var status: String = "", var model: String = "", var error: String = "") {
        /** Ties this part shows, before all parts are joined. */
        val ties = ArrayList<Tie>()
    }
    /** A tie as one part shows it; [ref] ("5.2" = part 5, second) is how the joining step points at it. */
    class Tie(val ref: String, val a: String, val b: String, val aIs: String, val bIs: String, val kind: String, val state: String, val why: String, val lines: List<Long>)
    data class Event(val part: Int, val seq: Long, val text: String)
    data class Fact(val text: String, val seq: Long?)

    /**
     * How [a] and [b] (character keys) are tied: "[a] is the [aIs] of [b]", "[b] is the [bIs] of [a]".
     * [kind] is a [RelationType] key. [checked]: "" (not yet), "ok" (a second reading of the lines agreed), "doubt" (one said no; asked once more).
     */
    class Link(
        val id: Int, var a: String, var b: String, var aIs: String, var bIs: String, var kind: String,
        var state: String, var why: String, var part: Int, var checked: String = "",
    ) {
        val lines = LinkedHashSet<Long>()
        /** How it changed as the story went on ("part 3: strangers → lovers"). */
        val history = ArrayList<String>()
        val pair: Set<String> get() = setOf(a, b)
    }

    var stage = Stage.READING
    var hash = 0
    /** Parts were read side by side and joined afterwards. */
    var sideBySide = false
    var joined = false
    var elapsedMs = 0L
    var nextLinkId = 1
    var overview = ""
    var language = ""
    val parts = ArrayList<Part>()
    val events = ArrayList<Event>()
    /** By character key; people who never speak are kept under "~name". */
    val people = LinkedHashMap<String, ArrayList<Fact>>()
    /** One line on who each person is, written at the end. */
    val who = LinkedHashMap<String, String>()
    val links = ArrayList<Link>()
    /** Ties the second reading rejected, so the user can see what was dropped and why. */
    val dropped = ArrayList<String>()

    val partsDone: Int get() = parts.count { it.status.isNotEmpty() }
    val unread: List<Part> get() = parts.filter { it.status == "unread" }
    val complete: Boolean get() = stage == Stage.DONE

    fun toJson(): String = JSONObject()
        .put("v", 1).put("stage", stage.name).put("hash", hash).put("side", sideBySide).put("joined", joined).put("elapsed", elapsedMs).put("nextLink", nextLinkId).put("overview", overview)
        .put("parts", arr(parts) { JSONObject().put("i", it.index).put("from", it.from).put("to", it.to).put("title", it.title).put("sum", it.summary).put("st", it.status).put("model", it.model).put("err", it.error)
            .put("ties", arr(it.ties) { t -> JSONObject().put("r", t.ref).put("a", t.a).put("b", t.b).put("ai", t.aIs).put("bi", t.bIs).put("k", t.kind).put("st", t.state).put("why", t.why).put("lines", JSONArray(t.lines)) }) })
        .put("events", arr(events) { JSONObject().put("p", it.part).put("s", it.seq).put("t", it.text) })
        .put("people", JSONObject().apply { people.forEach { (k, v) -> put(k, arr(v) { JSONObject().put("t", it.text).put("s", it.seq ?: -1) }) } })
        .put("who", JSONObject().apply { who.forEach { (k, v) -> put(k, v) } })
        .put("links", arr(links) { l ->
            JSONObject().put("id", l.id).put("a", l.a).put("b", l.b).put("ai", l.aIs).put("bi", l.bIs).put("k", l.kind).put("st", l.state).put("why", l.why).put("p", l.part)
                .put("ck", l.checked).put("lines", JSONArray(l.lines.toList())).put("h", JSONArray(l.history.toList()))
        })
        .put("dropped", JSONArray(dropped.toList())).toString()

    /**
     * The ties as rows of the character tree. Only what the reading established: ties still waiting
     * for their second check are marked, rejected ones are gone. [userPairs] were set by the user.
     */
    fun rows(gameId: Long, userPairs: Set<Set<String>>, hero: String? = null, textOf: (Long) -> String?): List<RelationshipEntity> =
        links.filter { it.pair !in userPairs && it.a != it.b }.map { l ->
            val head = MARK + (if (l.checked == "ok") "checked" else "not double-checked yet") + "\u001f" + l.state + "\u001f" + l.why.replace('\n', ' ')
            val cites = l.lines.toList().takeLast(8).mapNotNull { s -> textOf(s)?.let { "@$s\t${it.replace('\n', ' ')}" } }
            // seen from the protagonist: "Mia is the childhood friend of Matt", not the other way round
            val turn = l.a == hero && l.bIs.isNotEmpty()
            RelationshipEntity(
                0, gameId, if (turn) l.b else l.a, if (turn) l.a else l.b, if (turn) l.bIs else l.aIs, l.kind, isAuto = true, confidence = if (l.checked == "ok") 1f else 0.7f,
                evidence = (listOf(head) + cites).joinToString("\n"),
            )
        }

    companion object {
        /** Starts the evidence of a tie found by reading the story. */
        const val MARK = "Read: "

        /** A tree row's evidence taken apart: checked or not, its state ("past", "secret"...), the reason, and the lines. */
        class Evidence(val checked: String, val state: String, val why: String, val lines: List<Pair<Long?, String>>)

        fun evidence(text: String?): Evidence {
            val l = text.orEmpty().split('\n').filter { it.isNotBlank() }
            val head = l.firstOrNull()?.takeIf { it.startsWith(MARK) }?.removePrefix(MARK)?.split('\u001f')
            val lines = (if (head != null) l.drop(1) else l).map { c ->
                if (c.startsWith("@") && '\t' in c) c.substring(1, c.indexOf('\t')).toLongOrNull() to c.substringAfter('\t') else null to c
            }
            return Evidence(head?.getOrNull(0).orEmpty(), head?.getOrNull(1).orEmpty(), head?.getOrNull(2).orEmpty(), lines)
        }

        private fun <T> arr(l: Collection<T>, f: (T) -> JSONObject) = JSONArray().apply { l.forEach { put(f(it)) } }
        private fun JSONArray?.objs(): List<JSONObject> = this?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()

        fun fromJson(s: String?): StoryNotes? = runCatching {
            val o = JSONObject(s!!)
            StoryNotes().apply {
                stage = Stage.valueOf(o.getString("stage")); hash = o.getInt("hash"); sideBySide = o.optBoolean("side"); joined = o.optBoolean("joined"); elapsedMs = o.optLong("elapsed"); nextLinkId = o.optInt("nextLink", 1); overview = o.optString("overview")
                o.optJSONArray("parts").objs().forEach { parts += Part(it.getInt("i"), it.getLong("from"), it.getLong("to"), it.optString("title"), it.optString("sum"), it.optString("st"), it.optString("model"), it.optString("err")).apply {
                    it.optJSONArray("ties").objs().forEach { t -> ties += Tie(t.getString("r"), t.getString("a"), t.getString("b"), t.getString("ai"), t.optString("bi"), t.optString("k"), t.optString("st"), t.optString("why"), t.optJSONArray("lines")?.let { a -> (0 until a.length()).map { i -> a.getLong(i) } }.orEmpty()) }
                } }
                o.optJSONArray("events").objs().forEach { events += Event(it.getInt("p"), it.getLong("s"), it.getString("t")) }
                o.optJSONObject("people")?.let { p -> p.keys().forEach { k -> people[k] = ArrayList(p.optJSONArray(k).objs().map { Fact(it.getString("t"), it.optLong("s", -1).takeIf { x -> x >= 0 }) }) } }
                o.optJSONObject("who")?.let { w -> w.keys().forEach { k -> who[k] = w.optString(k) } }
                o.optJSONArray("links").objs().forEach { j ->
                    links += Link(j.getInt("id"), j.getString("a"), j.getString("b"), j.getString("ai"), j.optString("bi"), j.optString("k", "neutral"), j.optString("st"), j.optString("why"), j.optInt("p"), j.optString("ck")).apply {
                        j.optJSONArray("lines")?.let { a -> for (i in 0 until a.length()) lines += a.getLong(i) }
                        j.optJSONArray("h")?.let { a -> for (i in 0 until a.length()) history += a.getString(i) }
                    }
                }
                o.optJSONArray("dropped")?.let { a -> for (i in 0 until a.length()) dropped += a.getString(i) }
            }
        }.getOrNull()
    }
}
