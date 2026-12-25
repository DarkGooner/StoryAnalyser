package com.storyanalyser.domain

import com.storyanalyser.core.model.ProfileNode
import com.storyanalyser.core.model.CallNode
import com.storyanalyser.core.model.ChoiceNode
import com.storyanalyser.core.model.IfNode
import com.storyanalyser.core.model.JumpNode
import com.storyanalyser.core.model.LabelNode
import com.storyanalyser.core.model.MenuNode
import com.storyanalyser.core.model.ParsedScript
import com.storyanalyser.core.model.PythonNode
import com.storyanalyser.core.model.ReturnNode
import com.storyanalyser.core.model.SayKind
import com.storyanalyser.core.model.SayNode
import com.storyanalyser.core.model.SceneNode
import com.storyanalyser.core.model.ShowNode
import com.storyanalyser.core.model.StoryNode
import com.storyanalyser.core.model.WhileNode
import java.util.IdentityHashMap

enum class TimelineKind {
    /** A label/chapter start. */
    LABEL,
    /** Spoken line. */
    SAY,
    /** Line without a speaker. */
    NARRATION,
    /** Start of a choice menu ([TimelineEntry.endSeq] = after the last option). */
    MENU,
    /** One option of a menu ([TimelineEntry.endSeq] = end of its branch). */
    OPTION,
    /** Start of a conditional block. */
    IF,
    /** One branch of a conditional (`text` = condition or "else"). */
    BRANCH,
    SCENE,
    SHOW,
    /** A script statement (variable changes etc.); hidden by default in the UI. */
    CODE,
    /** Flow continues at a label already shown earlier ([TimelineEntry.targetSeq]). */
    JUMP_REF,
    /** Call of a label already shown earlier. */
    CALL_REF,
    /** `return` / end of the game path. */
    END,
    /** Section header, e.g. "Not reached from the start". */
    SECTION,
}

data class TimelineEntry(
    val seq: Long,
    val kind: TimelineKind,
    /** Outline nesting depth (menus and conditionals indent their branches). */
    val depth: Int,
    val text: String,
    val speakerId: String? = null,
    val speakerName: String? = null,
    /** Source script and the dialogue ordinal within it (position in [ParsedScript.sayNodes]) for SAY/NARRATION. */
    val scriptPath: String? = null,
    val ordinal: Int = -1,
    /** Label that contains this entry. */
    val label: String? = null,
    val targetSeq: Long? = null,
    val attributes: List<String> = emptyList(),
    /** Text of the innermost choice option this entry belongs to (null on the common path). */
    val route: String? = null,
)

/** Receives timeline entries in order. [setEnd] is called once a MENU/OPTION/IF/BRANCH block is complete. */
interface TimelineSink {
    fun emit(entry: TimelineEntry)
    fun setEnd(seq: Long, endSeq: Long)
}

/** Where a label lives: the script and the path of child-list steps to reach it. */
data class LabelLocation(val scriptPath: String, val path: String)

/** Read access to stored scripts; implemented over the database (blobs + labels table) or in memory. */
interface ScriptStore {
    fun scriptPaths(): List<String>
    /** Entry labels declared by the game (e.g. RPG Maker start map); empty to use Ren'Py defaults. */
    fun entryPoints(): List<String>
    fun load(path: String): ParsedScript?
    fun locate(label: String): LabelLocation?
    /** Screens by name (free roam, maps, phones): their buttons drive `call screen`. */
    fun screen(name: String): com.storyanalyser.core.model.ScreenNode? = null
}

/** Computes label locations for [ScriptStore.locate]. Path syntax: `top[/list.index]*`. */
object LabelIndex {
    fun of(script: ParsedScript): List<Pair<LabelNode, String>> {
        val out = ArrayList<Pair<LabelNode, String>>()
        script.nodes.forEachIndexed { i, n -> visit(n, i.toString(), out) }
        return out
    }

    private fun visit(n: StoryNode, path: String, out: MutableList<Pair<LabelNode, String>>) {
        if (n is LabelNode) out += n to path
        childLists(n).forEachIndexed { li, list ->
            list.forEachIndexed { ni, c -> visit(c, "$path/$li.$ni", out) }
        }
    }

    fun childLists(n: StoryNode): List<List<StoryNode>> = when (n) {
        is LabelNode -> listOf(n.body)
        is MenuNode -> listOf(n.choices)
        is ChoiceNode -> listOf(n.body)
        is IfNode -> n.branches.map { it.body }
        is WhileNode -> listOf(n.body)
        else -> emptyList()
    }
}

/** Simple in-memory store (tests, small games). */
class MemoryScriptStore(scripts: List<ParsedScript>) : ScriptStore {
    private val byPath = scripts.associateBy { it.path }
    private val paths = scripts.map { it.path }
    private val labels = HashMap<String, LabelLocation>().also { m ->
        for (s in scripts) for ((l, p) in LabelIndex.of(s)) m.putIfAbsent(l.name, LabelLocation(s.path, p))
    }
    override fun scriptPaths() = paths
    override fun entryPoints() = byPath.values.flatMap { it.entryPoints }
    override fun load(path: String) = byPath[path]
    override fun locate(label: String) = labels[label]
    private val screens = scripts.flatMap { it.nodes }.filterIsInstance<com.storyanalyser.core.model.ScreenNode>().associateBy { it.name }
    override fun screen(name: String) = screens[name]
}

/**
 * Linearises a game's script graph into the "as seen in game" timeline.
 *
 * The walk starts at the entry labels and follows fall-through, jumps and calls. Every menu option
 * and every conditional branch is walked in order (an outline of all branches); each label is
 * expanded only the first time it is reached, later arrivals become JUMP_REF/CALL_REF entries that
 * point back to it, so loops terminate and every line appears exactly once. Labels never reached
 * from the start are appended afterwards under a SECTION header.
 *
 * Uses an explicit cursor stack (no recursion), so very long jump chains cannot overflow the stack.
 * Scripts are loaded on demand from [ScriptStore], so the whole game never has to be in memory.
 */
class FlowEngine(private val store: ScriptStore, private val sink: TimelineSink) {

    private class Script(val path: String, val script: ParsedScript, val executedTop: java.util.BitSet) {
        val ordinals = IdentityHashMap<SayNode, Int>().also { m -> script.sayNodes().forEachIndexed { i, s -> m[s] = i } }
    }

    private enum class Type { SEQ, BRANCH, CALL, ROOT, MENU, IF }

    private class Cursor(
        val type: Type,
        val script: Script?,
        val list: List<StoryNode>,
        var idx: Int,
        val depth: Int,
        val isTop: Boolean = false,
        /** For MENU/IF cursors: the node being expanded and the seq of its header entry. */
        val node: StoryNode? = null,
        val headerSeq: Long = -1,
        var label: String? = null,
        /** For BRANCH cursors: seq of the OPTION/BRANCH entry to close. */
        val openSeq: Long = -1,
        /** For BRANCH cursors of menu options: the option text (the "route"). */
        val route: String? = null,
    )

    /** Small LRU of decoded scripts; cursors keep the scripts they walk alive on their own. */
    private val scripts = object : LinkedHashMap<String, Script>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Script>?) = size > CACHE
    }
    /** Which top-level nodes of each script ran; kept outside the LRU so eviction loses nothing. */
    private val topBits = HashMap<String, java.util.BitSet>()
    private val labelSeq = HashMap<String, Long>()
    private val stack = ArrayList<Cursor>()
    private var seq = 0L

    fun run(entryPoints: List<String>) {
        val entries = entryPoints.ifEmpty { defaultEntries() }
        for (e in entries) {
            if (e in labelSeq) continue
            val loc = store.locate(e) ?: continue
            startRoot()
            pushTarget(loc)
            drain()
        }
        // Everything not reached from the start, in file order.
        var sectionEmitted = false
        for (path in store.scriptPaths()) {
            val s = script(path) ?: continue
            for (i in s.script.nodes.indices) {
                if (s.executedTop[i]) continue
                val n = s.script.nodes[i]
                if (n is LabelNode && n.name in labelSeq) continue
                if (!hasContent(n)) { s.executedTop[i] = true; continue }
                if (!sectionEmitted) {
                    emit(TimelineKind.SECTION, 0, "Not reached from the start")
                    sectionEmitted = true
                }
                startRoot()
                stack += Cursor(Type.SEQ, s, s.script.nodes, i, 0, isTop = true)
                drain()
            }
        }
    }

    private fun defaultEntries(): List<String> {
        val out = ArrayList(store.entryPoints())
        if (out.isNotEmpty()) return out
        // The story begins at `start`. `splashscreen` is only logos before the main menu, so it is
        // walked first only when there is no `start` at all; otherwise it lands in "not reached".
        if (store.locate("start") != null) out += "start"
        else if (store.locate("splashscreen") != null) out += "splashscreen"
        return out
    }

    private fun hasContent(n: StoryNode): Boolean {
        var found = false
        com.storyanalyser.core.model.StoryNodes.walk(listOf(n)) { if (it is SayNode || it is MenuNode) found = true }
        return found
    }

    private fun script(path: String): Script? {
        scripts[path]?.let { return it }
        val parsed = store.load(path) ?: return null
        val s = Script(path, parsed, topBits.getOrPut(path) { java.util.BitSet() })
        scripts[path] = s
        return s
    }

    private fun startRoot() {
        stack.clear()
        stack += Cursor(Type.ROOT, null, emptyList(), 0, 0)
    }

    /**
     * Pushes cursors so execution continues at [loc]: the label itself, then whatever follows it in its
     * block, then whatever follows each enclosing container (a menu continues after the menu, not into
     * its next option).
     */
    private fun pushTarget(loc: LabelLocation): Boolean {
        val s = script(loc.scriptPath) ?: return false
        val steps = loc.path.split('/')
        var list: List<StoryNode> = s.script.nodes
        var idx = steps[0].toIntOrNull() ?: return false
        var depth = stack.lastOrNull()?.depth ?: 0
        var inChoices = false
        val pending = ArrayList<Cursor>()
        for (k in 1 until steps.size) {
            if (idx !in list.indices) return false
            val node = list[idx]
            val parts = steps[k].split('.')
            val li = parts.getOrNull(0)?.toIntOrNull() ?: return false
            val ni = parts.getOrNull(1)?.toIntOrNull() ?: return false
            if (!inChoices) pending += Cursor(Type.SEQ, s, list, idx + 1, depth, isTop = list === s.script.nodes)
            val lists = LabelIndex.childLists(node)
            if (li !in lists.indices) return false
            list = lists[li]
            idx = ni
            inChoices = node is MenuNode
            depth += when (node) {
                is LabelNode -> 0
                is IfNode -> 2
                else -> 1
            }
        }
        if (idx !in list.indices) return false
        stack += pending
        stack += Cursor(Type.SEQ, s, list, idx, depth, isTop = list === s.script.nodes)
        return true
    }

    private fun markTop(s: Script, idx: Int) {
        s.executedTop.set(idx)
    }

    private fun currentLabel(): String? {
        for (i in stack.indices.reversed()) stack[i].label?.let { return it }
        return null
    }

    private fun currentRoute(): String? {
        for (i in stack.indices.reversed()) stack[i].route?.let { return it }
        return null
    }

    private fun emit(
        kind: TimelineKind, depth: Int, text: String, speakerId: String? = null, speakerName: String? = null,
        path: String? = null, ordinal: Int = -1, target: Long? = null, attributes: List<String> = emptyList(),
        label: String? = currentLabel(),
    ): Long {
        val s = seq++
        sink.emit(TimelineEntry(s, kind, depth, text, speakerId, speakerName, path, ordinal, label, target, attributes, currentRoute()))
        return s
    }

    /** Ends the current path: abandon everything up to the nearest BRANCH/CALL/ROOT boundary. */
    private fun endPath() {
        while (stack.isNotEmpty()) {
            val c = stack.last()
            if (c.type == Type.BRANCH || c.type == Type.CALL || c.type == Type.ROOT) {
                c.idx = c.list.size
                return
            }
            stack.removeAt(stack.size - 1)
            if (c.openSeq >= 0) sink.setEnd(c.openSeq, seq) // a label left by a jump ends here
        }
    }

    private fun drain() {
        while (stack.isNotEmpty()) {
            val c = stack.last()
            when (c.type) {
                Type.MENU -> { stepMenu(c); continue }
                Type.IF -> { stepIf(c); continue }
                else -> Unit
            }
            if (c.idx >= c.list.size) {
                stack.removeAt(stack.size - 1)
                if (c.openSeq >= 0) sink.setEnd(c.openSeq, seq)
                continue
            }
            val node = c.list[c.idx]
            if (c.isTop && c.script != null) markTop(c.script, c.idx)
            c.idx++
            exec(c, node)
        }
    }

    /** Menus already built from a screen: a screen shown again (free-roam loops) links back to it. */
    private val screenSeq = HashMap<String, Long>()

    /**
     * `call screen x`: the player picks one of the screen's buttons, so it reads like a menu whose
     * options jump to / call the buttons' labels. One usable button just continues there; a screen
     * without story buttons (a warning, a stats page) changes nothing.
     */
    private fun callScreen(c: Cursor, node: com.storyanalyser.core.model.ScreenCallNode) {
        // a screen whose only button opens another screen: follow the chain, but stop at a loop
        // (A → B → A, or a screen that re-shows itself) instead of recursing forever
        if (!screenHops.add(node.screen)) return
        try { callScreenOnce(c, node) } finally { screenHops.remove(node.screen) }
    }

    private val screenHops = HashSet<String>()

    private fun callScreenOnce(c: Cursor, node: com.storyanalyser.core.model.ScreenCallNode) {
        val sc = store.screen(node.screen) ?: return
        screenSeq[node.screen]?.let { prev ->
            emit(TimelineKind.JUMP_REF, c.depth, "Back to ${node.screen}", target = prev)
            endPath(); return
        }
        val usable = sc.buttons.filter { b ->
            if (b.target.startsWith("screen:")) store.screen(b.target.removePrefix("screen:")) != null else store.locate(b.target) != null
        }.distinctBy { it.target }
        if (usable.isEmpty()) return
        fun body(b: com.storyanalyser.core.model.ScreenButton): List<StoryNode> = listOf(
            when {
                b.target.startsWith("screen:") -> com.storyanalyser.core.model.ScreenCallNode(node.line, b.target.removePrefix("screen:"))
                b.isCall -> CallNode(node.line, b.target)
                else -> JumpNode(node.line, b.target)
            },
        )
        if (usable.size == 1) { exec(c, body(usable[0]).single()); return }
        screenSeq[node.screen] = seq
        exec(c, MenuNode(node.line, "screen:${node.screen}", null, usable.map { ChoiceNode(node.line, it.caption, it.condition, body(it)) }))
    }

    private fun exec(c: Cursor, node: StoryNode) {
        val s = c.script
        when (node) {
            is LabelNode -> {
                val prev = labelSeq[node.name]
                if (prev != null) {
                    emit(TimelineKind.JUMP_REF, c.depth, node.title ?: node.name, target = prev)
                    endPath()
                    return
                }
                val ls = emit(TimelineKind.LABEL, c.depth, node.title ?: node.name, label = node.name)
                labelSeq[node.name] = ls
                // the label's own extent (until its body ends or it jumps away) is recorded as its end
                stack += Cursor(Type.SEQ, s, node.body, 0, c.depth, label = node.name, openSeq = ls)
            }
            is SayNode -> say(c, node)
            is MenuNode -> {
                node.caption?.let { say(c, it) }
                val h = emit(TimelineKind.MENU, c.depth, node.caption?.text ?: node.name?.takeIf { it.startsWith("screen:") }?.let { "Choose where to go" } ?: "Choice")
                stack += Cursor(Type.MENU, s, emptyList(), 0, c.depth, node = node, headerSeq = h)
            }
            is IfNode -> {
                val h = emit(TimelineKind.IF, c.depth, node.branches.firstOrNull()?.condition ?: "")
                stack += Cursor(Type.IF, s, emptyList(), 0, c.depth, node = node, headerSeq = h)
            }
            is WhileNode -> {
                val h = emit(TimelineKind.BRANCH, c.depth, "while ${node.condition}")
                stack += Cursor(Type.BRANCH, s, node.body, 0, c.depth + 1, openSeq = h)
            }
            is JumpNode -> {
                if (node.isExpression) {
                    emit(TimelineKind.JUMP_REF, c.depth, "jump ${node.target}")
                    endPath(); return
                }
                val prev = labelSeq[node.target]
                if (prev != null) {
                    emit(TimelineKind.JUMP_REF, c.depth, node.target, target = prev)
                    endPath(); return
                }
                val loc = store.locate(node.target)
                endPath()
                if (loc == null || !pushTarget(loc)) {
                    emit(TimelineKind.JUMP_REF, c.depth, "${node.target} (not found)")
                }
            }
            is CallNode -> {
                val prev = if (node.isExpression) null else labelSeq[node.target]
                val loc = if (node.isExpression) null else store.locate(node.target)
                when {
                    prev != null -> emit(TimelineKind.CALL_REF, c.depth, node.target, target = prev)
                    loc == null -> emit(TimelineKind.CALL_REF, c.depth, if (node.isExpression) "call ${node.target}" else "${node.target} (not found)")
                    else -> {
                        stack += Cursor(Type.CALL, s, emptyList(), 0, c.depth)
                        if (!pushTarget(loc)) emit(TimelineKind.CALL_REF, c.depth, "${node.target} (not found)")
                    }
                }
            }
            is ReturnNode -> {
                // Inside a call: back to the caller. Otherwise this path of the story ends here.
                val inCall = stack.asReversed().takeWhile { it.type != Type.BRANCH && it.type != Type.ROOT }.any { it.type == Type.CALL }
                if (!inCall) emit(TimelineKind.END, c.depth, "End")
                endPath()
            }
            is SceneNode -> emit(TimelineKind.SCENE, c.depth, node.image ?: "")
            is ShowNode -> emit(TimelineKind.SHOW, c.depth, node.image)
            is PythonNode -> emit(TimelineKind.CODE, c.depth, node.source)
            is ProfileNode -> Unit // read by the scanner straight from the IR
            is com.storyanalyser.core.model.ScreenNode -> Unit // definitions, used through ScreenCallNode
            is com.storyanalyser.core.model.ScreenCallNode -> callScreen(c, node)
            is ChoiceNode -> Unit // only reachable through MenuNode
        }
    }

    private fun say(c: Cursor, node: SayNode) {
        val narration = node.isNarration
        val kind = if (narration && node.kind != SayKind.EXTEND) TimelineKind.NARRATION else TimelineKind.SAY
        emit(
            kind, c.depth, node.text, node.speakerId, node.speakerName,
            c.script?.path, c.script?.ordinals?.get(node) ?: -1, attributes = node.attributes,
        )
    }

    private fun stepMenu(c: Cursor) {
        val menu = c.node as MenuNode
        if (c.idx >= menu.choices.size) {
            stack.removeAt(stack.size - 1)
            sink.setEnd(c.headerSeq, seq)
            return
        }
        val choice = menu.choices[c.idx++]
        val text = if (choice.condition != null) "${choice.text}  [if ${choice.condition}]" else choice.text
        val o = emit(TimelineKind.OPTION, c.depth + 1, text)
        stack += Cursor(Type.BRANCH, c.script, choice.body, 0, c.depth + 2, openSeq = o, route = choice.text)
    }

    private fun stepIf(c: Cursor) {
        val node = c.node as IfNode
        if (c.idx >= node.branches.size) {
            stack.removeAt(stack.size - 1)
            sink.setEnd(c.headerSeq, seq)
            return
        }
        val b = node.branches[c.idx++]
        val o = emit(TimelineKind.BRANCH, c.depth + 1, b.condition ?: "else")
        stack += Cursor(Type.BRANCH, c.script, b.body, 0, c.depth + 2, openSeq = o)
    }

    companion object {
        private const val CACHE = 48
    }
}
