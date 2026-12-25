package com.storyanalyser.parser.renpy.rpy

import com.storyanalyser.parser.renpy.ProfileExtractor
import com.storyanalyser.parser.renpy.ScreenActions

import com.storyanalyser.core.model.CallNode
import com.storyanalyser.core.model.CharacterDef
import com.storyanalyser.core.model.ChoiceNode
import com.storyanalyser.core.model.Engine
import com.storyanalyser.core.model.IfBranch
import com.storyanalyser.core.model.IfNode
import com.storyanalyser.core.model.ImageDecl
import com.storyanalyser.core.model.JumpNode
import com.storyanalyser.core.model.LabelNode
import com.storyanalyser.core.model.MenuNode
import com.storyanalyser.core.model.ParsedScript
import com.storyanalyser.core.model.PythonNode
import com.storyanalyser.core.model.ReturnNode
import com.storyanalyser.core.model.SayNode
import com.storyanalyser.core.model.SceneNode
import com.storyanalyser.core.model.ShowNode
import com.storyanalyser.core.model.StoryNode
import com.storyanalyser.core.model.WhileNode
import com.storyanalyser.parser.renpy.RenPyText
import com.storyanalyser.parser.renpy.Speakers

/**
 * Parses Ren'Py `.rpy` source into the story IR.
 *
 * Only the statements that matter for the story are interpreted; everything else (screens,
 * transforms, styles, audio...) is skipped together with its block. Unknown or malformed lines
 * are recorded as warnings and skipped; this class never throws on bad input.
 */
class RpyParser(private val path: String) {
    private val characters = ArrayList<CharacterDef>()
    private val images = ArrayList<ImageDecl>()
    private val warnings = ArrayList<String>()
    private var globalLabel: String? = null

    fun parse(text: String): ParsedScript {
        val tree = RpyLexer.parseTree(text)
        val nodes = parseBlock(tree)
        if (listFields) ProfileExtractor.labelled(text).forEach { (label, v) -> asked += ProfileExtractor.ask(label, v, 0) }
        return ParsedScript(path, Engine.RENPY, nodes + asked, characters.toList(), images.toList(), warnings.toList(), replayRefs = com.storyanalyser.parser.renpy.ReplayRefs.scan(text))
    }

    private fun parseBlock(blocks: List<Block>): List<StoryNode> {
        val out = ArrayList<StoryNode>()
        var i = 0
        while (i < blocks.size) {
            val b = blocks[i]
            try {
                val toks = PyTokenizer.tokenize(b.line.text)
                if (toks.isEmpty()) { i++; continue }
                if (toks[0].isName("if")) {
                    // Gather the elif/else chain that follows.
                    val branches = ArrayList<IfBranch>()
                    branches += IfBranch(condition(b.line.text, toks, 1), parseBlock(b.children))
                    var j = i + 1
                    while (j < blocks.size) {
                        val nb = blocks[j]
                        val nt = PyTokenizer.tokenize(nb.line.text)
                        if (nt.isEmpty()) break
                        if (nt[0].isName("elif")) {
                            branches += IfBranch(condition(nb.line.text, nt, 1), parseBlock(nb.children))
                        } else if (nt[0].isName("else")) {
                            branches += IfBranch(null, parseBlock(nb.children)); j++; break
                        } else break
                        j++
                    }
                    out += IfNode(b.line.line, branches)
                    i = j
                    continue
                }
                statement(b, toks, out)
            } catch (e: Exception) {
                warnings += "line ${b.line.line}: ${e.javaClass.simpleName}: ${e.message}"
            }
            i++
        }
        return out
    }

    /** Text between token [from] and the trailing ':' (exclusive). */
    private fun condition(text: String, toks: List<Token>, from: Int): String {
        if (from >= toks.size) return ""
        val endIdx = if (toks.last().isOp(":")) toks.last().start else text.length
        return text.substring(toks[from].start, endIdx.coerceAtLeast(toks[from].start)).trim()
    }

    private fun rest(text: String, toks: List<Token>, from: Int): String =
        if (from >= toks.size) "" else text.substring(toks[from].start).trim().removeSuffix(":").trim()

    private fun statement(b: Block, toks: List<Token>, out: MutableList<StoryNode>) {
        val text = b.line.text
        val line = b.line.line
        val first = toks[0]

        if (first.isOp("$")) {
            val src = text.substring(first.end).trim()
            CharacterExpr.scanPython(src, path, line, characters, images)
            out += PythonNode(line, src.take(MAX_PY))
            out += ProfileExtractor.scan(src, line)
            Regex("""renpy\.call_screen\(\s*["']([\w.]+)["']""").findAll(src).forEach { out += com.storyanalyser.core.model.ScreenCallNode(line, it.groupValues[1]) }
            return
        }
        if (first.type == TokType.STRING) {
            sayFrom(toks, line)?.let(out::add)
            return
        }
        if (first.type != TokType.NAME) {
            warnings += "line $line: unrecognised statement: ${text.take(120).replace('\n', ' ')}"
            return
        }

        when (first.text) {
            "label" -> label(b, toks)?.let(out::add)
            "menu" -> {
                // `menu some_name:` can be jumped to like a label: the compiler puts one before it
                val (name, _) = dottedName(toks, 1)
                if (name.isNotEmpty()) {
                    val full = qualify(name)
                    if (!name.startsWith(".")) globalLabel = full.substringBefore('.')
                    out += LabelNode(line, full, emptyList())
                }
                out += menu(b, toks)
            }
            "elif", "else" -> out += IfNode(line, listOf(IfBranch(if (first.text == "else") null else condition(text, toks, 1), parseBlock(b.children))))
            "while" -> out += WhileNode(line, condition(text, toks, 1), parseBlock(b.children))
            "jump" -> jump(text, toks, line)?.let(out::add)
            "call" -> if (toks.getOrNull(1)?.isName("screen") == true) {
                toks.getOrNull(2)?.takeIf { it.type == TokType.NAME }?.let { out += com.storyanalyser.core.model.ScreenCallNode(line, it.text) }
            } else call(text, toks, line)?.let(out::add)
            "screen" -> { screen(b, toks)?.let(out::add); asks(b) }
            "return" -> out += ReturnNode(line)
            "scene" -> out += SceneNode(line, imageName(text, toks, 1))
            "show" -> {
                val second = toks.getOrNull(1)
                if (second != null && !second.isName("screen") && !second.isName("text") && !second.isName("layer")) {
                    imageName(text, toks, 1)?.let { out += ShowNode(line, it) }
                }
            }
            "define", "default" -> out += define(text, toks, line)
            "image" -> image(b, toks)
            "init" -> init(b, toks, out)
            "python" -> out += scanPythonBlock(b)
            in SKIPPED_STATEMENTS -> Unit
            else -> {
                val say = sayFrom(toks, line)
                if (say != null) out += say
                // Unknown statements (custom user statements) are ignored silently.
            }
        }
    }

    // --- say -------------------------------------------------------------------------------------

    private fun sayFrom(toks: List<Token>, line: Int): SayNode? {
        val t0 = toks[0]
        if (t0.type == TokType.STRING) {
            val t1 = toks.getOrNull(1)
            return if (t1 != null && t1.type == TokType.STRING) {
                Speakers.say(line, t0.text, t1.value, emptyList())
            } else {
                Speakers.say(line, null, t0.value, emptyList())
            }
        }
        if (t0.type != TokType.NAME || t0.text in KEYWORDS) return null
        var i = 1
        val who = StringBuilder(t0.text)
        while (i + 1 < toks.size && toks[i].isOp(".") && toks[i + 1].type == TokType.NAME) {
            who.append('.').append(toks[i + 1].text); i += 2
        }
        val attrs = ArrayList<String>()
        while (i < toks.size) {
            val t = toks[i]
            when {
                t.type == TokType.STRING -> return Speakers.say(line, who.toString(), t.value, attrs)
                t.type == TokType.NAME || t.type == TokType.NUMBER -> attrs += t.text
                t.isOp("-") && i + 1 < toks.size && toks[i + 1].type == TokType.NAME -> { attrs += "-" + toks[i + 1].text; i++ }
                t.isOp("@") -> Unit
                else -> return null
            }
            i++
        }
        return null
    }

    // --- labels / flow ---------------------------------------------------------------------------

    private fun label(b: Block, toks: List<Token>): LabelNode? {
        val (name, next) = dottedName(toks, 1)
        var i = next
        if (name.isEmpty()) { warnings += "line ${b.line.line}: label without name"; return null }
        val full = qualify(name)
        if (!name.startsWith(".")) globalLabel = full.substringBefore('.')
        var params: String? = null
        if (i < toks.size && toks[i].isOp("(")) {
            val close = matching(toks, i)
            params = b.line.text.substring(toks[i].start, toks[close].end)
        }
        return LabelNode(b.line.line, full, parseBlock(b.children), params)
    }

    private fun qualify(name: String): String =
        if (name.startsWith(".")) (globalLabel ?: "") + name else name

    private fun matching(toks: List<Token>, open: Int): Int {
        var depth = 0
        for (k in open until toks.size) {
            if (toks[k].isOp("(") || toks[k].isOp("[") || toks[k].isOp("{")) depth++
            if (toks[k].isOp(")") || toks[k].isOp("]") || toks[k].isOp("}")) { depth--; if (depth == 0) return k }
        }
        return toks.size - 1
    }

    private fun labelName(toks: List<Token>, from: Int): Pair<String, Int>? {
        val (name, next) = dottedName(toks, from)
        return if (name.isEmpty()) null else qualify(name) to next
    }

    /** `name`, `name.local` or `.local`; stops at the first token that does not continue the name. */
    private fun dottedName(toks: List<Token>, from: Int): Pair<String, Int> {
        var i = from
        val sb = StringBuilder()
        if (i < toks.size && toks[i].isOp(".")) { sb.append('.'); i++ }
        if (i >= toks.size || toks[i].type != TokType.NAME) return "" to from
        sb.append(toks[i].text); i++
        while (i + 1 < toks.size && toks[i].isOp(".") && toks[i + 1].type == TokType.NAME) {
            sb.append('.').append(toks[i + 1].text); i += 2
        }
        return sb.toString() to i
    }

    private fun jump(text: String, toks: List<Token>, line: Int): JumpNode? {
        if (toks.getOrNull(1)?.isName("expression") == true) return JumpNode(line, rest(text, toks, 2), true)
        val (name, _) = labelName(toks, 1) ?: return null
        return JumpNode(line, name)
    }

    private fun call(text: String, toks: List<Token>, line: Int): CallNode? {
        val second = toks.getOrNull(1) ?: return null
        if (second.isName("screen")) return null
        if (second.isName("expression")) {
            var end = toks.size
            for (k in 2 until toks.size) if (toks[k].isName("pass") || toks[k].isName("from")) { end = k; break }
            val expr = if (end > 2) text.substring(toks[2].start, toks[end - 1].end) else ""
            return CallNode(line, expr.trim(), true)
        }
        val (name, _) = labelName(toks, 1) ?: return null
        return CallNode(line, name)
    }

    private fun menu(b: Block, toks: List<Token>): MenuNode {
        val name = toks.getOrNull(1)?.takeIf { it.type == TokType.NAME }?.text
        var caption: SayNode? = null
        val choices = ArrayList<ChoiceNode>()
        for (child in b.children) {
            try {
                val ct = PyTokenizer.tokenize(child.line.text)
                if (ct.isEmpty() || ct[0].isName("set")) continue
                val endsWithColon = ct.last().isOp(":")
                if (ct[0].type == TokType.STRING && (endsWithColon || child.children.isNotEmpty())) {
                    val ifIdx = ct.indexOfFirst { it.isName("if") }
                    val cond = if (ifIdx > 0) condition(child.line.text, ct, ifIdx + 1) else null
                    choices += ChoiceNode(child.line.line, RenPyText.display(ct[0].value), cond, parseBlock(child.children))
                } else if (caption == null) {
                    caption = sayFrom(ct, child.line.line)
                }
            } catch (e: Exception) {
                warnings += "line ${child.line.line}: bad menu item: ${e.message}"
            }
        }
        return MenuNode(b.line.line, name, caption, choices)
    }

    // --- scene/show ------------------------------------------------------------------------------

    private fun imageName(text: String, toks: List<Token>, from: Int): String? {
        if (toks.getOrNull(from)?.isName("expression") == true) {
            val stop = (from + 1 until toks.size).firstOrNull { toks[it].type == TokType.NAME && toks[it].text in IMSPEC_STOP } ?: toks.size
            return if (stop > from + 1) text.substring(toks[from + 1].start, toks[stop - 1].end) else null
        }
        val parts = ArrayList<String>()
        var i = from
        while (i < toks.size) {
            val t = toks[i]
            if (t.type == TokType.NAME && t.text in IMSPEC_STOP) break
            if (t.type == TokType.NAME || t.type == TokType.NUMBER) parts += t.text
            else if (t.isOp("-") && i + 1 < toks.size) { parts += "-" + toks[i + 1].text; i++ }
            else break
            i++
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" ")
    }

    // --- definitions -----------------------------------------------------------------------------

    private fun define(text: String, toks: List<Token>, line: Int): List<com.storyanalyser.core.model.StoryNode> {
        var i = 1
        if (i < toks.size && (toks[i].type == TokType.NUMBER || toks[i].isOp("-"))) {
            while (i < toks.size && (toks[i].type == TokType.NUMBER || toks[i].isOp("-"))) i++
        }
        val target = StringBuilder()
        while (i < toks.size && (toks[i].type == TokType.NAME || toks[i].isOp("."))) {
            target.append(toks[i].text); i++
        }
        if (i >= toks.size || !(toks[i].isOp("=") || toks[i].isOp("|=") || toks[i].isOp("+="))) return emptyList()
        val id = target.toString().removePrefix("store.")
        if (id.isEmpty() || id.startsWith("config.") || id.startsWith("gui.")) return emptyList()
        CharacterExpr.parseCall(text, toks, i + 1)?.let { (call, _) ->
            CharacterExpr.toCharacter(id, call, path, line)?.let { characters += it; return emptyList() }
        }
        return if (i + 1 < toks.size) text.substring(toks[i + 1].start).let { v -> ProfileExtractor.scan("$id = $v", line) + ProfileExtractor.startingText(id, v, line) } else emptyList()
    }

    private fun image(b: Block, toks: List<Token>) {
        val nameParts = ArrayList<String>()
        var i = 1
        while (i < toks.size && (toks[i].type == TokType.NAME || toks[i].type == TokType.NUMBER)) {
            nameParts += toks[i].text; i++
        }
        if (nameParts.isEmpty()) return
        var asset = if (i < toks.size && toks[i].isOp("=") && i + 1 < toks.size) CharacterExpr.declaredAsset(b.line.text.substring(toks[i + 1].start)) else null
        if (asset == null && b.children.isNotEmpty()) {
            // ATL block: first image-looking string literal.
            // ATL block: its frames, file paths or other images' names (`"ep1_room_a" with dissolve`)
            asset = CharacterExpr.atlAsset(flatten(b.children).mapNotNull {
                CharacterExpr.firstImagePath(PyTokenizer.tokenize(it.text)) ?: CharacterExpr.imageNameRef(it.text.trim().substringBefore(" with ").trim())
            })
        }
        if (asset == null && i < toks.size && toks[i].isOp("=") && i + 1 < toks.size) {
            // `image a = "b"` (an alias) or `image a = im.Grayscale("b")`
            asset = CharacterExpr.imageNameRef(b.line.text.substring(toks[i + 1].start).trim())
        }
        images += ImageDecl(nameParts.joinToString(" "), asset, b.line.line)
    }

    private fun init(b: Block, toks: List<Token>, out: MutableList<StoryNode>) {
        if (toks.any { it.isName("python") }) { out += scanPythonBlock(b); return }
        // `init:` block: definitions only, but keep labels (so jumps resolve) and profile entries.
        parseBlock(b.children).filter { it is LabelNode || it is com.storyanalyser.core.model.ProfileNode || it is com.storyanalyser.core.model.ScreenNode }.forEach(out::add)
    }

    /** What a screen lets the player type, each with the text just before the field. */
    private fun asks(b: Block) {
        var label = ""
        for (l in flatten(b.children)) {
            Regex("""^text\s+_?\(?\s*(["'])((?:\\.|(?!\1).)*)\1""").find(l.text.trim())?.let { label = it.groupValues[2] }
            if (ProfileExtractor.fieldsFromList(l.text)) listFields = true
            ProfileExtractor.fields(l.text).forEach { asked += ProfileExtractor.ask(label, it, l.line) }
        }
    }
    private val asked = ArrayList<StoryNode>()
    private var listFields = false

    /** `screen name(...):` — every button that leads somewhere, with the `if` it sits under. */
    private fun screen(b: Block, toks: List<Token>): com.storyanalyser.core.model.ScreenNode? {
        val name = toks.getOrNull(1)?.takeIf { it.type == TokType.NAME }?.text ?: return null
        val buttons = ArrayList<com.storyanalyser.core.model.ScreenButton>()
        val buttonWords = setOf("textbutton", "imagebutton", "button", "hotspot", "mousearea", "hotbar")
        fun allText(x: Block): String = buildString { append(x.line.text); x.children.forEach { append('\n'); append(allText(it)) } }
        fun walk(blocks: List<Block>, cond: String?, depth: Int) {
            if (depth > 40) return
            val prev = ArrayList<String>()
            for (c in blocks) {
                val t = c.line.text.trim()
                val first = t.substringBefore(' ').substringBefore(':')
                when (first) {
                    "if", "showif", "elif", "else" -> {
                        if (first == "if" || first == "showif") prev.clear()
                        val own = if (first == "else") null else t.substringAfter(' ').removeSuffix(":").trim()
                        val here = (prev.map { "not ($it)" } + listOfNotNull(own)).joinToString(" and ").ifEmpty { null }
                        walk(c.children, listOfNotNull(cond, here).joinToString(" and ").ifEmpty { null }, depth + 1)
                        if (own != null) prev += own
                    }
                    in buttonWords -> {
                        val all = allText(c)
                        val action = Regex("""(?:^|\s)(?:action|clicked)\s+(.+)""").find(all)?.groupValues?.get(1) ?: continue
                        val target = ScreenActions.target(action) ?: continue
                        fun prop(k: String) = Regex("""(?:^|\s)$k\s+(_{0,2}\(?\s*["'][^"']*["']\s*\)?)""").find(all)?.groupValues?.get(1)?.let(ScreenActions::literal)
                        val text = if (first == "textbutton") Regex("""^textbutton\s+(_{0,2}\(?\s*["'][^"']*["']\s*\)?)""").find(t)?.groupValues?.get(1)?.let(ScreenActions::literal) else null
                        val image = prop("idle") ?: prop("auto")?.replace("%s", "") ?: prop("hover")
                        buttons += com.storyanalyser.core.model.ScreenButton(
                            ScreenActions.caption(text, prop("alt"), prop("tooltip"), image, target.first), target.first, target.second, cond,
                        )
                    }
                    else -> walk(c.children, cond, depth + 1)
                }
            }
        }
        walk(b.children, null, 0)
        return com.storyanalyser.core.model.ScreenNode(b.line.line, name, buttons)
    }

    private fun scanPythonBlock(b: Block): List<com.storyanalyser.core.model.ProfileNode> {
        val lines = flatten(b.children)
        if (lines.isEmpty()) return emptyList()
        val src = lines.joinToString("\n") { it.text }
        CharacterExpr.scanPython(src, path, lines.first().line, characters, images)
        // keep indentation (for if/else guards) and one physical line per logical line
        val indented = lines.joinToString("\n") { " ".repeat(it.indent) + it.text.replace('\n', ' ') }
        return ProfileExtractor.scan(indented, lines.first().line)
    }

    private fun flatten(blocks: List<Block>): List<LogicalLine> {
        val out = ArrayList<LogicalLine>()
        val stack = ArrayDeque<Block>()
        blocks.asReversed().forEach(stack::addLast)
        while (stack.isNotEmpty()) {
            val x = stack.removeLast()
            out += x.line
            x.children.asReversed().forEach(stack::addLast)
        }
        return out
    }

    companion object {
        private const val MAX_PY = 500

        /** Statements that are ignored together with their block. */
        private val SKIPPED_STATEMENTS = setOf(
            "transform", "style", "translate", "testcase", "layeredimage", "hide", "with", "pause",
            "play", "stop", "queue", "voice", "window", "nvl", "camera", "pass", "rpy", "early", "on", "at",
            "show_layer",
        )

        /** Words that can never be a speaker. */
        val KEYWORDS = SKIPPED_STATEMENTS + setOf(
            "label", "menu", "if", "elif", "else", "while", "for", "jump", "call", "return", "scene", "show",
            "define", "default", "image", "init", "python", "set", "expression",
        )

        private val IMSPEC_STOP = setOf("onlayer", "at", "with", "as", "behind", "zorder")
    }
}
