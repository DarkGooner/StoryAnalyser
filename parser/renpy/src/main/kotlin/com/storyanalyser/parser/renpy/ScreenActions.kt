package com.storyanalyser.parser.renpy

import com.storyanalyser.core.model.ScreenButton

/**
 * Reads where a screen button leads from its `action` expression, for any of the common ways games
 * write it:
 * `Jump("x")`, `Call("x")`, `Function(renpy.call, label="x")`, `Function(renpy.jump, "x")`,
 * `[SetVariable(...), Jump("x")]`, `If(cond, Jump("x"), ...)`, `Start("x")`, `ui.callsinnewcontext("x")`,
 * `Show("other_screen")` / `ShowMenu("other_screen")` (→ `screen:other_screen`).
 */
object ScreenActions {
    private val STR = """["']([\w.]+)["']"""
    private val PATTERNS = listOf(
        Regex("""\bJump\(\s*(?:label\s*=\s*)?$STR""") to false,
        Regex("""\bCall\(\s*(?:label\s*=\s*)?$STR""") to true,
        Regex("""\bStart\(\s*(?:label\s*=\s*)?$STR""") to false,
        Regex("""\bFunction\(\s*renpy\.call(?:_in_new_context)?\s*,\s*(?:label\s*=\s*)?$STR""") to true,
        Regex("""\bFunction\(\s*renpy\.jump\s*,\s*(?:label\s*=\s*)?$STR""") to false,
        Regex("""\brenpy\.call(?:_in_new_context)?\(\s*(?:label\s*=\s*)?$STR""") to true,
        Regex("""\brenpy\.jump\(\s*(?:label\s*=\s*)?$STR""") to false,
        Regex("""\bcallsinnewcontext\(\s*$STR""") to true,
    )
    private val SHOW_SCREEN = Regex("""\b(?:Show|ShowMenu|ShowTransient|ToggleScreen)\(\s*$STR""")

    /** (target, isCall) for an action, or null when the button doesn't move the story. */
    fun target(action: String): Pair<String, Boolean>? {
        var best: Triple<Int, String, Boolean>? = null
        for ((rx, isCall) in PATTERNS) {
            val m = rx.find(action) ?: continue
            if (best == null || m.range.first < best.first) best = Triple(m.range.first, m.groupValues[1], isCall)
        }
        best?.let { return it.second to it.third }
        SHOW_SCREEN.find(action)?.let { return "screen:${it.groupValues[1]}" to true }
        return null
    }

    /** A button's caption: explicit text first, else a readable form of its image or target name. */
    fun caption(text: String?, alt: String?, tooltip: String?, image: String?, target: String): String {
        listOf(alt, tooltip, text).firstOrNull { !it.isNullOrBlank() }?.let { return RenPyText.display(it).trim() }
        val base = (image ?: target.removePrefix("screen:")).substringAfterLast('/').substringBeforeLast('.')
        val words = base.split(Regex("""[_\s.\-]+|(?<=[a-z])(?=[A-Z])|(?<=\d)(?=[A-Za-z])|(?<=[A-Za-z])(?=\d)""")).map { it.lowercase() }
            .filter { it.isNotEmpty() && it !in NOISE && !Regex("""^\d+$""").matches(it) }
        val text2 = words.joinToString(" ").ifBlank { base }
        return text2.replaceFirstChar { it.uppercase() }
    }

    private val NOISE = setOf("idle", "hover", "insensitive", "selected", "button", "btn", "img", "image", "icon", "freeroam", "free", "roam",
        "fr", "imagebutton", "ib", "screen", "scr", "bg", "ui", "gui", "action", "goto", "go", "to", "ch", "chapter", "ep", "episode",
        "day", "part", "pt", "d", "p", "s", "a", "b")

    fun button(caption: String, action: String, condition: String?): ScreenButton? {
        val (t, isCall) = target(action) ?: return null
        return ScreenButton(caption, t, isCall, condition)
    }

    /** Strips `_("x")` / quotes from a caption expression; null if it is not a plain string. */
    fun literal(expr: String?): String? {
        val e = expr?.trim() ?: return null
        val m = Regex("""^(?:_{1,2}\(\s*)?(?:[rRuUbB]?)(["'])(.*)\1\s*\)?$""", RegexOption.DOT_MATCHES_ALL).find(e) ?: return null
        return m.groupValues[2]
    }
}
