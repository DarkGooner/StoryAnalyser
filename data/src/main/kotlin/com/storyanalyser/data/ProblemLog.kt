package com.storyanalyser.data

import com.storyanalyser.core.io.Problems
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One entry of the log; the same thing happening again only raises [count]. */
data class Problem(val area: String, val file: String?, val kind: Problems.Kind, val reason: String, val detail: String?, val count: Int, val time: Long)

/**
 * What could not be read, parsed or shown, per game, kept on the device until it is fixed or
 * cleared. [file] says where a game's log is stored ([APP] for what belongs to no game).
 */
class ProblemLog(private val file: (Long) -> File) {
    private class Book(val list: LinkedHashMap<String, Problem> = LinkedHashMap(), val left: HashMap<String, Int> = HashMap())
    private val books = HashMap<Long, Book>()
    private val dirty = HashSet<Long>()
    private val writer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "problems").apply { isDaemon = true } }

    /** The game being scanned: reports that don't know their game belong to it. */
    @Volatile var scanning: Long? = null

    private val _version = MutableStateFlow(0)
    /** Goes up with every change. */
    val version: StateFlow<Int> = _version

    fun add(r: Problems.Report) {
        val game = r.game ?: scanning ?: APP
        synchronized(this) {
            val b = book(game)
            val reason = clean(r.reason).take(400); val name = r.file?.let { clean(it).take(300) }
            val key = "${r.area}|$name|$reason"
            val old = b.list.remove(key)
            if (old == null && b.list.values.count { it.area == r.area } >= PER_AREA) { b.left.merge(r.area, 1, Int::plus); changed(game); return }
            b.list[key] = Problem(r.area, name, r.kind, reason, r.detail?.let { clean(it).take(4000) } ?: old?.detail, (old?.count ?: 0) + 1, System.currentTimeMillis())
            changed(game)
        }
    }

    fun list(game: Long): List<Problem> = synchronized(this) { book(game).list.values.toList() }

    /** Entries that didn't fit, by area. */
    fun left(game: Long): Map<String, Int> = synchronized(this) { HashMap(book(game).left) }

    /** Things that failed or were cut short, without the notes. */
    fun faults(game: Long): Int = synchronized(this) { book(game).list.values.count { it.kind != Problems.Kind.NOTE } }

    fun remove(game: Long, which: (Problem) -> Boolean) = synchronized(this) {
        val b = book(game)
        val areas = b.list.values.filter(which).map { it.area }.toSet()
        if (b.list.values.removeAll(which)) { areas.forEach { a -> if (b.list.values.none { it.area == a }) b.left.remove(a) }; changed(game) }
    }

    fun clear(game: Long) = synchronized(this) { books[game] = Book(); changed(game) }

    /** Forgets a game that was deleted, with its file. */
    fun drop(game: Long) = synchronized(this) { books.remove(game); dirty.remove(game); file(game).delete(); _version.value++ }

    private fun changed(game: Long) {
        _version.value++
        if (dirty.add(game)) runCatching { writer.schedule({ save(game) }, 700, TimeUnit.MILLISECONDS) }
    }

    private fun save(game: Long) {
        val text = synchronized(this) { if (!dirty.remove(game)) return; books[game]?.let(::json) ?: return }
        runCatching {
            val f = file(game)
            if (game != APP && f.parentFile?.isDirectory != true) return // the game is gone
            f.parentFile?.mkdirs(); val t = File(f.path + ".tmp"); t.writeText(text); if (!t.renameTo(f)) { f.delete(); t.renameTo(f) }
        }
    }

    /** Writes everything now (the app is about to end). */
    fun flush() { synchronized(this) { dirty.toList() }.forEach(::save) }

    private fun book(game: Long): Book = books.getOrPut(game) {
        val b = Book()
        runCatching {
            val f = file(game); if (!f.isFile) return@runCatching
            val o = JSONObject(f.readText()); val a = o.getJSONArray("list")
            for (i in 0 until a.length()) a.getJSONObject(i).let { x ->
                val p = Problem(x.getString("area"), x.optString("file").ifEmpty { null }, Problems.Kind.valueOf(x.getString("kind")), x.getString("reason"), x.optString("detail").ifEmpty { null }, x.optInt("count", 1), x.optLong("time"))
                b.list["${p.area}|${p.file}|${p.reason}"] = p
            }
            o.optJSONObject("left")?.let { l -> l.keys().forEach { b.left[it] = l.getInt(it) } }
        }
        b
    }

    private fun json(b: Book) = JSONObject().put("list", JSONArray().apply {
        b.list.values.forEach { p -> put(JSONObject().put("area", p.area).put("file", p.file.orEmpty()).put("kind", p.kind.name).put("reason", p.reason).put("detail", p.detail.orEmpty()).put("count", p.count).put("time", p.time)) }
    }).put("left", JSONObject().apply { b.left.forEach { (k, v) -> put(k, v) } }).toString()

    /** The whole log as text to send to someone: [head] first, then the game's entries, then the app's own. */
    fun text(head: List<String>, game: Long?): String = buildString {
        head.forEach { appendLine(it) }
        fun part(id: Long, title: String) {
            val all = list(id); if (all.isEmpty()) return
            appendLine(); appendLine("##### $title")
            for (k in Problems.Kind.entries) {
                val of = all.filter { it.kind == k }; if (of.isEmpty()) continue
                appendLine(); appendLine("== ${title(k)} (${of.size}) ==")
                for ((area, ps) in of.groupBy { it.area }) for (p in ps) {
                    appendLine("[$area] ${p.file ?: "-"}${if (p.count > 1) "  x${p.count}" else ""}"); appendLine("    ${p.reason}")
                    p.detail?.lines()?.forEach { appendLine("    | $it") }
                }
            }
            left(id).forEach { (a, n) -> appendLine("[$a] and $n more that didn't fit") }
        }
        if (game != null) part(game, "This game")
        part(APP, "The app")
        if (list(APP).isEmpty() && (game == null || list(game).isEmpty())) { appendLine(); appendLine("Nothing recorded.") }
    }

    companion object {
        const val APP = 0L
        private const val PER_AREA = 200

        fun title(k: Problems.Kind) = when (k) { Problems.Kind.UNREAD -> "Not read"; Problems.Kind.PARTLY -> "Partly read"; Problems.Kind.NOTE -> "Notes" }

        private val SECRET = Regex("""(?i)\b(nvapi-|sk-|gsk_|ak_|hf_|AIza|xai-)[A-Za-z0-9_\-]{6,}|\b(bearer\s+)[A-Za-z0-9._\-]{8,}|([?&](?:api_?key|key|token)=)[^&\s"']+|("?(?:api[_-]?key|authorization)"?\s*[:=]\s*"?)[A-Za-z0-9._\-]{8,}""")
        /** API keys never get into the log, whatever a server or an error message repeats. */
        fun clean(s: String): String = SECRET.replace(s) { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }.orEmpty() + "***" }
    }
}
