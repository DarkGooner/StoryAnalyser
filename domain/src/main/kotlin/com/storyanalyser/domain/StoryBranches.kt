package com.storyanalyser.domain

/**
 * Decides which `if` blocks are part of the story (shown to the reader as branches) and which are
 * plumbing (replay mode, platform / supporter checks, GUI state, image-only variants), and for the
 * latter which branch an ordinary play-through takes. Works on condition source text, so it is
 * engine-neutral; Ren'Py conditions are additionally checked against the variables the story sets.
 */
object StoryBranches {
    private val SYSTEM_PREFIXES = listOf("config.", "gui.", "preferences.", "renpy.", "store._", "_preferences", "achievement",
        "steam", "build.", "style.", "im.", "ui.", "layout.", "audio.", "_")

    fun isSystemName(ident: String): Boolean {
        val l = ident.lowercase()
        return SYSTEM_PREFIXES.any { l.startsWith(it) } || l in setOf("main_menu", "mobile", "android", "ios", "web", "pc", "touch", "is_patreon", "patreon", "dev", "debug", "demo")
    }

    /** Assignments in a code line: names set by `=`, `+=`, `-=`... (`$ a = 1; b += 2`). */
    fun assignedNames(code: String): List<String> =
        ASSIGN.findAll(code).map { it.groupValues[1] }.filter { !isSystemName(it) }.toList()

    /** Variables a condition reads (not function names, not keywords, not string contents). */
    fun readNames(cond: String): List<String> {
        val noStrings = cond.replace(Regex(""""[^"]*"|'[^']*'"""), " ")
        return IDENT.findAll(noStrings).filter { m ->
            val after = noStrings.substring(m.range.last + 1).trimStart()
            !after.startsWith("(") && m.value !in KEYWORDS && !m.value[0].isDigit()
        }.map { it.value }.toList()
    }

    /**
     * True when the condition reads any game variable. Only engine / platform state (replay mode,
     * `renpy.*`, `config.*`, supporter builds, function checks) is plumbing: a game variable can be set
     * from places the timeline does not show (screens, free roam, init code), so it is never hidden.
     */
    @Suppress("UNUSED_PARAMETER")
    fun isStory(cond: String, storyVars: Set<String> = emptySet()): Boolean =
        readNames(cond).any { n -> !isSystemName(n) }

    /**
     * Branch an ordinary play-through takes for plumbing conditions: system flags, checks and
     * comparisons read as false (not replaying, not a supporter build...), `not` flips them.
     * Returns the branch index, or [conditions].size when none runs.
     */
    fun defaultPick(conditions: List<String>): Int {
        for ((i, c) in conditions.withIndex()) {
            if (c == "else") return i
            if (eval(c) == true) return i
        }
        return conditions.size
    }

    private fun eval(c0: String): Boolean? {
        val c = c0.trim()
        if (c.isEmpty()) return null
        if (c.startsWith("(") && matchingParen(c, 0) == c.length - 1) return eval(c.substring(1, c.length - 1))
        splitTop(c, " or ").takeIf { it.size > 1 }?.let { parts -> val v = parts.map(::eval); return if (v.any { it == true }) true else if (v.all { it == false }) false else null }
        splitTop(c, " and ").takeIf { it.size > 1 }?.let { parts -> val v = parts.map(::eval); return if (v.any { it == false }) false else if (v.all { it == true }) true else null }
        if (c.startsWith("not ")) return eval(c.substring(4))?.not()
        if (c == "True") return true
        if (c == "False" || c == "None") return false
        return false // a flag, call or comparison on system state: off by default
    }

    private fun matchingParen(s: String, open: Int): Int {
        var d = 0
        for (i in open until s.length) { if (s[i] == '(') d++ else if (s[i] == ')') { d--; if (d == 0) return i } }
        return -1
    }

    private fun splitTop(s: String, sep: String): List<String> {
        val out = ArrayList<String>(); var depth = 0; var start = 0; var i = 0
        while (i < s.length) {
            when (s[i]) { '(', '[' -> depth++; ')', ']' -> depth-- }
            if (depth == 0 && s.startsWith(sep, i)) { out += s.substring(start, i); i += sep.length; start = i; continue }
            i++
        }
        out += s.substring(start)
        return out
    }

    private val ASSIGN = Regex("""(?:^|[;\n$]|\s)([A-Za-z_][\w.]*)\s*(?:\+=|-=|\*=|/=|=(?!=))""")
    private val IDENT = Regex("""[A-Za-z_][\w.]*""")
    private val KEYWORDS = setOf("and", "or", "not", "in", "is", "True", "False", "None", "if", "else", "lambda")
}
