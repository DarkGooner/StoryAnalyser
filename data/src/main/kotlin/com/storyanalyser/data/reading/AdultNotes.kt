package com.storyanalyser.data.reading

import com.storyanalyser.data.AdultScene
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the AI found when it read a story for its adult scenes: saved while it reads, so a stopped reading goes on.
 * [hash]: the text it was read from. [own]: the player's own words and relationships at that time.
 */
class AdultNotes(var hash: Int = 0, var own: Int = 0) {
    enum class Stage { READING, CHECKING, DONE }

    /** [status]: "" not read yet, "read", "unread" (no model would). */
    class Part(val index: Int, var status: String = "", var model: String = "", var error: String = "")
    /** A stretch one reader took for a scene, before the second reading. [quick]: found by the phone, not by a reader. */
    class Found(val part: Int, val start: Long, val end: Long, val title: String, val what: String, val kinds: Set<String>, val people: List<String>, val implied: Boolean, val quick: Boolean = false, var asked: Int = 0) {
        val id get() = "$start-$end"
    }

    var stage = Stage.READING
    val parts = ArrayList<Part>()
    val found = ArrayList<Found>()
    /** Scenes both readings agree on. */
    val scenes = ArrayList<AdultScene>()
    /** [Found.id]s the second reading has answered for. */
    val settled = LinkedHashSet<String>()
    /** Scenes nobody would judge. */
    var unjudged = 0
    var elapsedMs = 0L

    val partsDone get() = parts.count { it.status.isNotEmpty() }
    val unread get() = parts.filter { it.status == "unread" }
    val complete get() = stage == Stage.DONE

    fun toJson(): String = JSONObject().put("v", 1).put("hash", hash).put("own", own).put("stage", stage.name).put("elapsed", elapsedMs).put("unjudged", unjudged)
        .put("parts", arr(parts) { JSONObject().put("i", it.index).put("st", it.status).put("m", it.model).put("e", it.error) })
        .put("found", arr(found) { JSONObject().put("p", it.part).put("s", it.start).put("e", it.end).put("t", it.title).put("w", it.what).put("k", JSONArray(it.kinds.toList())).put("who", JSONArray(it.people)).put("im", it.implied).put("q", it.quick).put("a", it.asked) })
        .put("scenes", JSONArray(scenes.map { it.encode() })).put("settled", JSONArray(settled.toList())).toString()

    companion object {
        private fun <T> arr(l: List<T>, f: (T) -> JSONObject) = JSONArray().apply { l.forEach { put(f(it)) } }
        private fun JSONArray?.objs(): List<JSONObject> = this?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
        private fun JSONArray?.strs(): List<String> = this?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()

        fun fromJson(text: String?): AdultNotes? = runCatching {
            val o = JSONObject(text ?: return null)
            AdultNotes(o.getInt("hash"), o.optInt("own")).apply {
                stage = Stage.valueOf(o.getString("stage")); elapsedMs = o.optLong("elapsed"); unjudged = o.optInt("unjudged")
                o.optJSONArray("parts").objs().forEach { parts += Part(it.getInt("i"), it.optString("st"), it.optString("m"), it.optString("e")) }
                o.optJSONArray("found").objs().forEach { found += Found(it.getInt("p"), it.getLong("s"), it.getLong("e"), it.optString("t"), it.optString("w"), it.optJSONArray("k").strs().toSet(), it.optJSONArray("who").strs(), it.optBoolean("im"), it.optBoolean("q"), it.optInt("a")) }
                o.optJSONArray("scenes").strs().forEach { s -> AdultScene.decode(s)?.let { scenes += it } }
                settled += o.optJSONArray("settled").strs()
            }
        }.getOrNull()
    }
}
