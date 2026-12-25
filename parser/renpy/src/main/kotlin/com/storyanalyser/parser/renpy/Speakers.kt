package com.storyanalyser.parser.renpy

import com.storyanalyser.core.model.SayKind
import com.storyanalyser.core.model.SayNode
import com.storyanalyser.parser.renpy.rpy.PyTokenizer
import com.storyanalyser.parser.renpy.rpy.TokType

/** Turns the Ren'Py `who` expression into a [SayNode] speaker. Shared by the .rpy and .rpyc paths. */
object Speakers {
    /** Built-in characters that mean "no speaker". */
    private val narrators = setOf("narrator", "centered", "vcentered", "nvl_narrator", "adv_narrator")

    fun say(line: Int, who: String?, what: String, attributes: List<String>): SayNode {
        val text = RenPyText.display(what)
        val w = who?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            w == null || w in narrators || w == "None" ->
                SayNode(line, null, null, text, what, attributes)
            w == "extend" ->
                SayNode(line, null, null, text, what, attributes, SayKind.EXTEND)
            w.startsWith("\"") || w.startsWith("'") || w.first().lowercaseChar() in "rub" && w.length > 1 && (w[1] == '"' || w[1] == '\'') -> {
                val tok = PyTokenizer.tokenize(w).firstOrNull { it.type == TokType.STRING }
                SayNode(line, null, tok?.let { RenPyText.display(it.value) } ?: w, text, what, attributes)
            }
            else -> SayNode(line, w.removePrefix("store."), null, text, what, attributes)
        }
    }
}
