package com.storyanalyser.data.reading

/**
 * Puts the story's own words into a line: `[mia_rel]` as Ren'Py writes them, `[Mia rel]` and
 * `variable #12` as RPG Maker lines show their variables, and names the player changed (keys that
 * begin with [NAME] and go on with the game's own name).
 */
class WordFiller(private val vars: Map<String, String>) {
    private val names = vars.filterKeys { it.startsWith(NAME) }.mapKeys { it.key.removePrefix(NAME) }
    private val named = if (names.isEmpty()) null else Regex("(?<![\\p{L}\\p{N}])(?:" + names.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) } + ")(?![\\p{L}\\p{N}])")
    private val numbered = vars.keys.any { it.startsWith("variable #") }

    fun fill(text: String): String {
        if (vars.isEmpty()) return text
        var t = text
        if ('[' in t) t = SLOT.replace(t) { m -> val k = m.groupValues[1]; vars[k.substringAfterLast('.')] ?: vars[k] ?: m.value }
        if (numbered && "variable #" in t) t = NUMBER.replace(t) { m -> vars[m.value] ?: m.value }
        if (named != null) t = named.replace(t) { m -> names.getValue(m.value) }
        return t
    }

    companion object {
        const val NAME = "~name~"
        private val SLOT = Regex("""\[([^\[\]\n]{1,60}?)(?:![a-z]+)?\]""")
        private val NUMBER = Regex("""variable #\d+""")
    }
}
