package com.storyanalyser.data

/** A sex scene of a game: a stretch of its timeline, what kind it is and who is in it. */
data class AdultScene(
    val start: Long,
    val end: Long,
    val score: Float,
    val certain: Boolean,
    /** Which signals found it: ai (read), user (marked), or the phone's quick look: text, pictures, label, replay, switch. */
    val signals: Set<String>,
    /** [com.storyanalyser.domain.AdultCategory] keys. */
    val categories: Set<String>,
    val people: List<String>,
    val lines: Int,
    /** What the AI calls it and says about it; empty for scenes it hasn't read. */
    val title: String = "",
    val what: String = "",
) {
    fun encode(): String = listOf(
        start.toString(), end.toString(), "%.2f".format(java.util.Locale.ROOT, score), if (certain) "1" else "0",
        signals.joinToString(","), categories.joinToString(","), people.joinToString(","), lines.toString(), title.replace(Regex("\\s+"), " "), what.replace(Regex("\\s+"), " "),
    ).joinToString("\t")

    companion object {
        fun decode(line: String): AdultScene? {
            val p = line.split('\t')
            if (p.size < 8) return null
            fun set(s: String) = s.split(',').filter { it.isNotEmpty() }.toSet()
            return AdultScene(
                p[0].toLongOrNull() ?: return null, p[1].toLongOrNull() ?: return null, p[2].toFloatOrNull() ?: 0f, p[3] == "1",
                set(p[4]), set(p[5]), p[6].split(',').filter { it.isNotEmpty() }, p[7].toIntOrNull() ?: 0, p.getOrElse(8) { "" }, p.getOrElse(9) { "" },
            )
        }
    }
}
