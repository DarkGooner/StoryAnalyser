package com.storyanalyser.core.io

/**
 * Where any part of the app reports what it could not read, parse or show, instead of leaving it out
 * silently. The app puts a [listener] here that keeps the log; without one, reports go nowhere.
 * Reporting never fails and never throws.
 */
object Problems {
    enum class Kind {
        /** A file or step that gave nothing. */
        UNREAD,
        /** Read, but some of it was left out. */
        PARTLY,
        /** Worth knowing when looking for a cause; not a fault by itself. */
        NOTE,
    }

    /** [game] is null when the reporter doesn't know it (the file system layer). */
    class Report(val game: Long?, val area: String, val file: String?, val kind: Kind, val reason: String, val detail: String?)

    @Volatile var listener: ((Report) -> Unit)? = null

    fun report(area: String, file: String?, kind: Kind, reason: String, error: Throwable? = null, detail: String? = null, game: Long? = null) {
        val l = listener ?: return
        try {
            val why = if (error == null) reason else if (reason.isEmpty()) describe(error) else "$reason: ${describe(error)}"
            l(Report(game, area, file, kind, why, listOfNotNull(detail?.takeIf { it.isNotBlank() }, error?.let(::trace)).joinToString("\n").ifEmpty { null }))
        } catch (t: Throwable) { /* a log must never break what it watches */ }
    }

    /** What went wrong in one line: the kind of error and its message. */
    fun describe(t: Throwable): String {
        val name = t.javaClass.simpleName.ifEmpty { "Error" }
        val msg = t.message?.lineSequence()?.firstOrNull()?.trim()?.take(300)
        val cause = t.cause?.takeIf { it !== t && it.message != t.message && t.message?.contains(it.message ?: "\u0000") != true }
        return (if (msg.isNullOrEmpty()) name else if (t is UnsupportedFormatException) msg else "$name: $msg") + (cause?.let { " (from ${it.javaClass.simpleName}: ${it.message?.take(160)})" } ?: "")
    }

    /** The places in the app's own code an error passed through. */
    fun trace(t: Throwable): String {
        val out = ArrayList<String>(); var e: Throwable? = t; var depth = 0
        while (e != null && depth++ < 4) {
            val st = e.stackTrace
            val own = st.filter { it.className.startsWith("com.storyanalyser") }.take(8)
            out += "at " + (listOfNotNull(st.firstOrNull()?.takeIf { it !in own }) + own).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
            e = e.cause?.takeIf { it !== e }
        }
        return out.joinToString("\n")
    }

    /** Size and first bytes: enough to recognise a format or an encryption nobody has met yet. */
    fun look(size: Long, open: () -> java.io.InputStream): String {
        val b = try { open().use { i -> ByteArray(24).let { a -> var n = 0; while (n < a.size) { val k = i.read(a, n, a.size - n); if (k <= 0) break; n += k }; a.copyOf(n) } } } catch (t: Throwable) { return "$size bytes; can't be opened: ${describe(t)}" }
        return "$size bytes; starts with " + b.joinToString(" ") { "%02X".format(it) } + " \"" + b.map { c -> c.toInt().toChar().let { if (it in ' '..'~') it else '.' } }.joinToString("") + "\""
    }
}
