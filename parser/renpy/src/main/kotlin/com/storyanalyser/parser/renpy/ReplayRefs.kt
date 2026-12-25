package com.storyanalyser.parser.renpy

import com.storyanalyser.parser.renpy.rpyc.PyInstance

/**
 * Scene replay galleries name their scenes as strings: `Replay("lisa_bj")`, or lists of labels
 * (`replay_items = ["wetdreams2", "sheilafuck1", ...]`) handed to `Replay(item)`. A file that uses
 * `Replay(` (or `renpy.call_replay`) has its quoted names collected; the scanner keeps those that
 * are labels.
 */
object ReplayRefs {
    private val uses = Regex("""\bReplay\s*\(|call_replay\s*\(""")
    private val quoted = Regex("""["']([A-Za-z_][A-Za-z0-9_./\-]{1,80})["']""")

    fun scan(text: String): List<String> {
        if (!uses.containsMatchIn(text)) return emptyList()
        return quoted.findAll(text).map { it.groupValues[1] }.distinct().take(20_000).toList()
    }

    /** All strings of an unpickled `.rpyc` (screen code and python sources included), then [scan]. */
    fun scanPickle(root: Any?): List<String> {
        val texts = ArrayList<CharSequence>() // only looked at: joining a whole script's strings costs megabytes
        val seen = java.util.IdentityHashMap<Any, Boolean>()
        val stack = ArrayDeque<Any?>()
        stack.addLast(root)
        var budget = 2_000_000
        while (stack.isNotEmpty() && budget-- > 0) {
            val x = stack.removeLast() ?: continue
            when (x) {
                is String -> { if (x.length in 2..20_000) texts += x }
                is CharSequence -> texts += x
                is ByteArray -> Unit
                else -> {
                    if (seen.put(x, true) != null) continue
                    when (x) {
                        is PyInstance -> { x.attrs.values.forEach(stack::addLast); x.listItems?.forEach(stack::addLast); x.dictItems?.forEach { (k, v) -> stack.addLast(k); stack.addLast(v) }; stack.addLast(x.rawState); x.args.forEach(stack::addLast) }
                        is Map<*, *> -> x.forEach { (k, v) -> stack.addLast(k); stack.addLast(v) }
                        is Iterable<*> -> x.forEach(stack::addLast)
                        is Array<*> -> x.forEach(stack::addLast)
                    }
                }
            }
        }
        if (texts.none { it.contains("eplay") && uses.containsMatchIn(it) }) return emptyList()
        return quoted.findAll(texts.joinToString("\n")).map { it.groupValues[1] }.distinct().take(20_000).toList()
    }
}
