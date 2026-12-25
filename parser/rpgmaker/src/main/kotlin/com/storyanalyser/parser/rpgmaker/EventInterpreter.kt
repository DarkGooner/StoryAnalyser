package com.storyanalyser.parser.rpgmaker

import com.storyanalyser.core.model.CallNode
import com.storyanalyser.core.model.ChoiceNode
import com.storyanalyser.core.model.IfBranch
import com.storyanalyser.core.model.IfNode
import com.storyanalyser.core.model.JumpNode
import com.storyanalyser.core.model.LabelNode
import com.storyanalyser.core.model.MenuNode
import com.storyanalyser.core.model.PictureCue
import com.storyanalyser.core.model.PythonNode
import com.storyanalyser.core.model.ReturnNode
import com.storyanalyser.core.model.SayNode
import com.storyanalyser.core.model.SceneNode
import com.storyanalyser.core.model.ShowNode
import com.storyanalyser.core.model.StoryNode
import com.storyanalyser.core.model.WhileNode

/** One event command, from JSON (MV/MZ) or Marshal (XP/VX/Ace). */
data class RmCommand(val code: Int, val indent: Int, val params: List<Any?>)

/**
 * Converts an RPG Maker event command list into the story IR.
 *
 * Event lists are flat with an `indent` per command; nested blocks (choice branches,
 * conditional branches, loops) are rebuilt from the indent levels. Each nested block is closed by
 * a code-0 command one level deeper. Unknown commands are skipped.
 *
 * [scope] names the owning event page (e.g. `map:3/ev:5/p:1`) and qualifies event-local labels.
 */
class EventInterpreter(private val ctx: RmContext, private val scope: String) {

    fun convert(list: Any?): List<StoryNode> {
        val cmds = Rm.list(list).mapNotNull { c ->
            val m = Rm.map(c) ?: return@mapNotNull null
            RmCommand(Rm.int(m["code"]), Rm.int(m["indent"]), Rm.list(m["parameters"]))
        }
        if (cmds.isEmpty()) return emptyList()
        val out = ArrayList<StoryNode>()
        var i = 0
        // Parse top level; tolerate stray end markers by continuing until the list is exhausted.
        while (i < cmds.size) {
            val (nodes, next) = block(cmds, i, cmds[i].indent, depth = 0)
            out += nodes
            i = if (next <= i) i + 1 else next
        }
        return out
    }

    /** Parses commands at [indent] starting at [start]. Returns the nodes and the index after the block. */
    private fun block(cmds: List<RmCommand>, start: Int, indent: Int, depth: Int): Pair<List<StoryNode>, Int> {
        val out = ArrayList<StoryNode>()
        if (depth > 200) return out to cmds.size
        var i = start
        while (i < cmds.size) {
            val c = cmds[i]
            if (c.indent < indent) break
            if (c.indent > indent) { i++; continue } // orphaned deeper command
            val line = i + 1
            when (c.code) {
                0 -> return out to (i + 1)
                101 -> {
                    val raw = ArrayList<String>()
                    val faceName: String?
                    val faceIndex: Int
                    var mzName: String? = null
                    if (ctx.isXp) {
                        faceName = null; faceIndex = 0
                        Rm.str(c.params.getOrNull(0))?.let(raw::add)
                    } else {
                        faceName = Rm.str(c.params.getOrNull(0))
                        faceIndex = Rm.int(c.params.getOrNull(1))
                        mzName = Rm.str(c.params.getOrNull(4))
                    }
                    var j = i + 1
                    while (j < cmds.size && cmds[j].code == 401 && cmds[j].indent == indent) {
                        raw += Rm.str(cmds[j].params.getOrNull(0)) ?: ""
                        j++
                    }
                    say(raw, faceName, faceIndex, mzName, line)?.let(out::add)
                    i = j
                    continue
                }
                105 -> {
                    val raw = ArrayList<String>()
                    var j = i + 1
                    while (j < cmds.size && cmds[j].code == 405 && cmds[j].indent == indent) {
                        raw += Rm.str(cmds[j].params.getOrNull(0)) ?: ""; j++
                    }
                    val text = RmText.clean(raw.joinToString("\n"), ctx)
                    if (text.isNotEmpty()) out += SayNode(line, null, null, text, raw.joinToString("\n"))
                    i = j
                    continue
                }
                102 -> {
                    val (menu, next) = choices(cmds, i, indent, depth)
                    out += menu
                    i = next
                    continue
                }
                111 -> {
                    val branches = ArrayList<IfBranch>()
                    val (body, afterBody) = block(cmds, i + 1, indent + 1, depth + 1)
                    branches += IfBranch(condition(c.params), body)
                    var j = afterBody
                    if (j < cmds.size && cmds[j].code == 411 && cmds[j].indent == indent) {
                        val (elseBody, afterElse) = block(cmds, j + 1, indent + 1, depth + 1)
                        branches += IfBranch(null, elseBody)
                        j = afterElse
                    }
                    if (j < cmds.size && cmds[j].code == 412 && cmds[j].indent == indent) j++
                    out += IfNode(line, branches)
                    i = j
                    continue
                }
                112 -> {
                    val (body, after) = block(cmds, i + 1, indent + 1, depth + 1)
                    var j = after
                    if (j < cmds.size && cmds[j].code == 413 && cmds[j].indent == indent) j++
                    out += WhileNode(line, "true", body)
                    i = j
                    continue
                }
                115 -> out += ReturnNode(line)
                117 -> {
                    val id = Rm.int(c.params.getOrNull(0))
                    out += CallNode(line, "common:$id")
                }
                118 -> Rm.str(c.params.getOrNull(0))?.let { out += LabelNode(line, "$scope#$it", emptyList()) }
                119 -> Rm.str(c.params.getOrNull(0))?.let { out += JumpNode(line, "$scope#$it") }
                121 -> {
                    val a = Rm.int(c.params.getOrNull(0)); val b = Rm.int(c.params.getOrNull(1))
                    val v = if (Rm.int(c.params.getOrNull(2)) == 0) "ON" else "OFF"
                    out += PythonNode(line, (a..b).take(8).joinToString("; ") { "${ctx.switchName(it)} = $v" })
                }
                122 -> controlVariables(c.params)?.let { out += PythonNode(line, it) }
                123 -> out += PythonNode(line, "self switch ${Rm.str(c.params.getOrNull(0))} = ${if (Rm.int(c.params.getOrNull(1)) == 0) "ON" else "OFF"}")
                201 -> {
                    val byVariable = Rm.int(c.params.getOrNull(0)) != 0
                    val mapId = Rm.int(c.params.getOrNull(1))
                    out += if (byVariable) JumpNode(line, "map:${ctx.variableName(mapId)}", isExpression = true)
                    else JumpNode(line, "map:$mapId")
                }
                231 -> Rm.str(c.params.getOrNull(1))?.takeIf { it.isNotBlank() }?.let { out += ShowNode(line, "picture $it" + cue(PictureCue.Op.SHOW, c.params).encode()) }
                232 -> out += ShowNode(line, "picture-move" + cue(PictureCue.Op.MOVE, c.params).encode())
                235 -> out += ShowNode(line, "picture-erase" + PictureCue(PictureCue.Op.ERASE, Rm.int(c.params.getOrNull(0)), screenW = ctx.screenW, screenH = ctx.screenH).encode())
                // CG-like screens: parallax backgrounds and movies (Change Parallax / Play Movie)
                284 -> Rm.str(c.params.getOrNull(0))?.takeIf { it.isNotBlank() }?.let { out += SceneNode(line, "parallax $it") }
                261 -> Rm.str(c.params.getOrNull(0))?.takeIf { it.isNotBlank() }?.let { out += ShowNode(line, "movie $it") }
                320, 324 -> {
                    val what = if (c.code == 320) "name" else "nickname"
                    out += PythonNode(line, "${ctx.actorName(Rm.int(c.params.getOrNull(0)))}.$what = \"${Rm.str(c.params.getOrNull(1))}\"")
                }
                355 -> {
                    val sb = StringBuilder(Rm.str(c.params.getOrNull(0)) ?: "")
                    var j = i + 1
                    while (j < cmds.size && cmds[j].code == 655 && cmds[j].indent == indent) {
                        sb.append('\n').append(Rm.str(cmds[j].params.getOrNull(0)) ?: ""); j++
                    }
                    out += PythonNode(line, sb.toString().take(500))
                    // pictures shown from script: $gameScreen.showPicture(1, "CG_01", ...)
                    scriptPictures(sb.toString()).forEach { out += ShowNode(line, it) }
                    i = j
                    continue
                }
                else -> Unit // movement, audio, screen effects, battle processing...
            }
            i++
        }
        return out to i
    }

    /** Show / Move Picture parameters: id, (name), origin, by-variable, x, y, scale x, scale y, opacity, blend. */
    private fun cue(op: PictureCue.Op, p: List<Any?>): PictureCue {
        val direct = Rm.int(p.getOrNull(3)) == 0
        fun d(i: Int) = Rm.long(p.getOrNull(i))?.toDouble() ?: (p.getOrNull(i) as? Number)?.toDouble()
        return PictureCue(
            op, Rm.int(p.getOrNull(0)), origin = Rm.int(p.getOrNull(2)),
            x = if (direct) d(4) else null, y = if (direct) d(5) else null,
            scaleX = d(6), scaleY = d(7), opacity = d(8)?.toInt(), blend = d(9)?.toInt(),
            screenW = ctx.screenW, screenH = ctx.screenH,
        )
    }

    /**
     * Pictures handled from script: `$gameScreen.showPicture(1, "CG_01", 0, 0, 0, 100, 100, 255, 0)`,
     * `movePicture(...)`, `erasePicture(1)`. Arguments that aren't plain numbers stay unknown.
     */
    private fun scriptPictures(src: String): List<String> {
        val out = ArrayList<String>()
        val call = Regex("""\b(showPicture|movePicture|erasePicture)\s*\(([^()]*(?:\([^()]*\)[^()]*)*)\)""")
        for (m in call.findAll(src)) {
            val args = m.groupValues[2].split(',').map { it.trim() }
            fun n(i: Int) = args.getOrNull(i)?.toDoubleOrNull()
            val slot = n(0)?.toInt() ?: continue
            when (m.groupValues[1]) {
                "showPicture" -> {
                    val name = args.getOrNull(1)?.let { Regex("""^["'](.+)["']$""").find(it)?.groupValues?.get(1) } ?: continue
                    out += "picture $name" + PictureCue(PictureCue.Op.SHOW, slot, n(2)?.toInt() ?: 0, n(3), n(4), n(5), n(6), n(7)?.toInt(), n(8)?.toInt(), ctx.screenW, ctx.screenH).encode()
                }
                "movePicture" -> out += "picture-move" + PictureCue(PictureCue.Op.MOVE, slot, n(1)?.toInt(), n(2), n(3), n(4), n(5), n(6)?.toInt(), n(7)?.toInt(), ctx.screenW, ctx.screenH).encode()
                else -> out += "picture-erase" + PictureCue(PictureCue.Op.ERASE, slot, screenW = ctx.screenW, screenH = ctx.screenH).encode()
            }
        }
        return out
    }

    private fun say(raw: List<String>, faceName: String?, faceIndex: Int, mzName: String?, line: Int): SayNode? {
        val (speaker, lines) = RmText.speaker(raw, faceName, faceIndex, mzName, ctx)
        val rawText = lines.joinToString("\n")
        val text = RmText.clean(rawText, ctx)
        if (text.isEmpty()) return null
        return SayNode(line, speaker.id, if (speaker.id == null) speaker.name else null, text, rawText)
    }

    private fun choices(cmds: List<RmCommand>, start: Int, indent: Int, depth: Int): Pair<MenuNode, Int> {
        val c = cmds[start]
        val labels = Rm.list(c.params.getOrNull(0)).map { Rm.str(it) ?: "" }
        val result = ArrayList<com.storyanalyser.core.model.ChoiceNode>()
        var i = start + 1
        while (i < cmds.size) {
            val w = cmds[i]
            if (w.indent != indent) { if (w.indent < indent) break; i++; continue }
            when (w.code) {
                402, 403 -> {
                    val text = if (w.code == 403) "(Cancel)" else {
                        Rm.str(w.params.getOrNull(1)) ?: labels.getOrNull(Rm.int(w.params.getOrNull(0))) ?: "?"
                    }
                    val (body, after) = block(cmds, i + 1, indent + 1, depth + 1)
                    result += ChoiceNode(i + 1, RmText.clean(text, ctx), null, body)
                    i = after
                }
                404 -> { i++; break }
                else -> break
            }
        }
        return MenuNode(start + 1, null, null, result) to i
    }

    private val ops = listOf("==", ">=", "<=", ">", "<", "!=")

    private fun condition(p: List<Any?>): String {
        fun at(k: Int) = p.getOrNull(k)
        return when (Rm.int(at(0))) {
            0 -> "${ctx.switchName(Rm.int(at(1)))} is ${if (Rm.int(at(2)) == 0) "ON" else "OFF"}"
            1 -> {
                val rhs = if (Rm.int(at(2)) == 0) Rm.str(at(3)) ?: "0" else ctx.variableName(Rm.int(at(3)))
                "${ctx.variableName(Rm.int(at(1)))} ${ops.getOrElse(Rm.int(at(4))) { "?" }} $rhs"
            }
            2 -> "self switch ${Rm.str(at(1))} is ${if (Rm.int(at(2)) == 0) "ON" else "OFF"}"
            3 -> "timer ${if (Rm.int(at(2)) == 0) ">=" else "<="} ${Rm.int(at(1))}s"
            4 -> {
                val who = ctx.actorName(Rm.int(at(1)))
                when (Rm.int(at(2))) {
                    0 -> "$who is in the party"
                    1 -> "$who's name is \"${Rm.str(at(3))}\""
                    else -> "$who condition #${Rm.int(at(2))} (${Rm.str(at(3))})"
                }
            }
            7 -> "gold ${listOf(">=", "<=", "<").getOrElse(Rm.int(at(2))) { "?" }} ${Rm.str(at(1))}"
            8 -> "party has item #${Rm.int(at(1))}"
            12 -> "script: ${Rm.str(at(1))?.take(200)}"
            else -> "condition type ${Rm.int(at(0))}"
        }
    }

    private fun controlVariables(p: List<Any?>): String? {
        val a = Rm.int(p.getOrNull(0)); val b = Rm.int(p.getOrNull(1))
        val op = listOf("=", "+=", "-=", "*=", "/=", "%=").getOrElse(Rm.int(p.getOrNull(2))) { "=" }
        val operand = when (Rm.int(p.getOrNull(3))) {
            0 -> Rm.str(p.getOrNull(4)) ?: "0"
            1 -> ctx.variableName(Rm.int(p.getOrNull(4)))
            2 -> "random(${Rm.str(p.getOrNull(4))}..${Rm.str(p.getOrNull(5))})"
            4 -> Rm.str(p.getOrNull(4))?.take(200) ?: "script"
            else -> "game data"
        }
        return (a..b).take(8).joinToString("; ") { "${ctx.variableName(it)} $op $operand" }
    }

    companion object {
        /** Number of commands in a list that carry story content; used to skip empty pages. */
        fun hasContent(list: Any?): Boolean = Rm.list(list).any { c ->
            Rm.int(Rm.map(c)?.get("code")) in setOf(101, 102, 105, 111, 117, 201, 355)
        }
    }
}
