package com.storyanalyser.parser.renpy.rpyc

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
import com.storyanalyser.parser.renpy.rpy.CharacterExpr
import com.storyanalyser.parser.renpy.rpy.PyTokenizer

/**
 * Converts the unpickled `renpy.ast` node graph to the story IR ("decompiling" the parts that matter).
 * Works for Ren'Py 6.x (Python 2 pickles) through 8.x (Python 3). Unknown node types are skipped,
 * except that their `block` (if any) is still walked so custom statements do not hide dialogue.
 */
class RpycAstConverter(private val path: String) {
    private val characters = ArrayList<CharacterDef>()
    private val images = ArrayList<ImageDecl>()
    private val warnings = ArrayList<String>()
    private var unknownTypes = HashSet<String>()

    /** Translation id of each dialogue line, from Ren'Py's `Translate` / `TranslateSay` nodes. */
    val translateIds: MutableMap<SayNode, String> = java.util.IdentityHashMap()

    fun convert(statements: List<Any?>): ParsedScript {
        val nodes = block(statements, depth = 0)
        if (unknownTypes.isNotEmpty()) warnings += "Skipped node types: ${unknownTypes.sorted().joinToString()}"
        val replay = runCatching { com.storyanalyser.parser.renpy.ReplayRefs.scanPickle(statements) }.getOrDefault(emptyList())
        return ParsedScript(path, Engine.RENPY, nodes + asked(), characters.toList(), images.toList(), warnings.toList(), replayRefs = replay)
    }

    private fun block(x: Any?, depth: Int): List<StoryNode> {
        if (depth > MAX_DEPTH) { warnings += "Nesting too deep; truncated"; return emptyList() }
        val out = ArrayList<StoryNode>()
        val saved = group
        group = ArrayList()
        try {
            for (item in Py.list(x)) {
                val node = item as? PyInstance ?: continue
                try {
                    node(node, out, depth)
                } catch (e: Exception) {
                    warnings += "line ${line(node)}: ${node.cls.name}: ${e.message}"
                }
                // statements translated together with the next line (`voice`, `nvl clear`...)
                when {
                    node.cls.name == "Say" || node.cls.name == "TranslateSay" -> Unit
                    Py.bool(node["translatable"]) -> group += (Py.str(node["line"]) ?: "")
                    else -> group.clear()
                }
            }
        } finally {
            group = saved
        }
        return out
    }

    // ---- translation ids, worked out like Ren'Py's translation Restructurer ----------------------
    // Compiled scripts usually keep plain Say nodes: Ren'Py gives each line its id when the game
    // loads, from the last label and an MD5 of the line's code. tl/ files refer to lines by that id.
    private var group = ArrayList<String>()

    /** Fields on screens the player types into, and labels of fields listed in the code. */
    private val asked = ArrayList<StoryNode>()
    private val labels = ArrayList<Pair<String, String>>()
    private var listFields = false
    fun asked(): List<StoryNode> = asked + if (listFields) labels.map { (l, v) -> ProfileExtractor.ask(l, v, 0) } else emptyList()
    private var tlLabel: String? = null
    private var tlAlternate: String? = null
    private val usedIds = HashSet<String>()

    private fun onLabel(n: PyInstance) {
        if (Py.bool(n["hide"])) return
        val name = Py.str(n["name"]) ?: return
        if (name.startsWith("_")) tlAlternate = name else { tlLabel = name; tlAlternate = null }
    }

    private fun uniqueId(label: String?, digest: String): String {
        val base = if (label == null) digest else label.replace(".", "_") + "_" + digest
        var id = base
        var i = 0
        while (id in usedIds) { i++; id = base + "_" + i }
        return id
    }

    private fun computedId(n: PyInstance): String? = runCatching {
        if (n["arguments"] != null) return@runCatching null // their code form is not reproduced
        val parts = ArrayList<String>()
        Py.str(n["who"])?.takeIf { it.isNotEmpty() }?.let(parts::add)
        n["attributes"]?.let { a -> Py.list(a).mapNotNull(Py::str).forEach(parts::add) }
        Py.list(n["temporary_attributes"]).mapNotNull(Py::str).takeIf { it.isNotEmpty() }?.let { parts += "@"; parts += it }
        parts += encodeSay(Py.str(n["what"]) ?: "")
        if (n["interact"] != null && !Py.bool(n["interact"])) parts += "nointeract"
        val explicit = Py.bool(n["explicit_identifier"])
        if (explicit) Py.str(n["identifier"])?.let { parts += "id"; parts += it }
        Py.str(n["with_"])?.takeIf { it.isNotEmpty() }?.let { parts += "with"; parts += it }
        val md5 = java.security.MessageDigest.getInstance("MD5")
        for (c in group + parts.joinToString(" ")) md5.update((c + "\r\n").toByteArray(Charsets.UTF_8))
        val digest = md5.digest().let { d -> buildString(8) { for (i in 0..3) { val b = d[i].toInt() and 0xFF; append(HEX[b ushr 4]).append(HEX[b and 15]) } } }
        val id = if (explicit) Py.str(n["identifier"]) ?: uniqueId(tlLabel, digest) else uniqueId(tlLabel, digest)
        usedIds += id
        val alt = tlAlternate?.let { uniqueId(it, digest) }?.also { usedIds += it }
        if (alt == null) id else "$id\u0000$alt"
    }.getOrNull().also { group.clear() }

    private fun encodeSay(s: String): String {
        val e = s.replace("\\", "\\\\").replace("\n", "\\n").replace("\"", "\\\"")
        return "\"" + DOUBLE_SPACE.replace(e) { "\\ " } + "\""
    }

    private fun line(n: PyInstance): Int = Py.long(n["linenumber"])?.toInt() ?: 0

    private fun node(n: PyInstance, out: MutableList<StoryNode>, depth: Int) {
        val ln = line(n)
        when (n.cls.name) {
            "Label" -> {
                onLabel(n)
                out += LabelNode(ln, Py.str(n["name"]) ?: "?", block(n["block"], depth + 1), paramsOf(n["parameters"]))
            }
            "Say", "TranslateSay" -> {
                if (n.cls.name == "TranslateSay" && n["language"] != null) return
                val s = say(n, ln)
                val computed = computedId(n)
                (idOf(n) ?: computed)?.let { translateIds[s] = it }
                out += s
            }
            "Menu" -> out += menu(n, ln, depth)
            "If" -> {
                val entries = Py.list(n["entries"])
                val branches = entries.mapIndexed { idx, e ->
                    val p = Py.list(e)
                    val cond = Py.str(p.getOrNull(0))?.trim()
                    val isElse = idx == entries.lastIndex && entries.size > 1 && cond == "True"
                    IfBranch(if (isElse) null else cond, block(p.getOrNull(1), depth + 1))
                }
                out += IfNode(ln, branches)
            }
            "While" -> out += WhileNode(ln, Py.str(n["condition"]) ?: "", block(n["block"], depth + 1))
            "Jump" -> out += JumpNode(ln, Py.str(n["target"]) ?: "", Py.bool(n["expression"]))
            "Call" -> out += CallNode(ln, Py.str(n["label"]) ?: "", Py.bool(n["expression"]))
            "Return" -> out += ReturnNode(ln)
            "Scene" -> out += SceneNode(ln, imspecName(n["imspec"]))
            "Show" -> imspecName(n["imspec"])?.let { out += ShowNode(ln, it) }
            "Python", "EarlyPython" -> {
                val src = pyCodeSource(n["code"]) ?: return
                CharacterExpr.scanPython(src, path, ln, characters, images)
                if (src.length < 200_000) labels += ProfileExtractor.labelled(src)
                if (!src.contains('\n') && !Py.bool(n["hide"])) out += PythonNode(ln, src.trim().take(500))
                out += ProfileExtractor.scan(src, ln)
                Regex("""renpy\.call_screen\(\s*["']([\w.]+)["']""").findAll(src).forEach { out += com.storyanalyser.core.model.ScreenCallNode(ln, it.groupValues[1]) }
            }
            "Init" -> {
                // Definitions only; keep labels in case a game nests them (rare).
                block(n["block"], depth + 1).filter { it is LabelNode || it is com.storyanalyser.core.model.ProfileNode || it is com.storyanalyser.core.model.ScreenNode }.forEach(out::add)
            }
            "Define", "Default" -> out += define(n, ln)
            "Screen" -> screen(n, ln)?.let(out::add)
            "UserStatement" -> {
                // `call screen x(...)`: the story waits on that screen's buttons
                Regex("""^\s*call\s+screen\s+([\w.]+)""").find(Py.str(n["line"]) ?: "")?.let { out += com.storyanalyser.core.model.ScreenCallNode(ln, it.groupValues[1]) }
            }
            "Image" -> image(n, ln)
            "Translate" -> if (n["language"] == null) {
                val inner = block(n["block"], depth + 1)
                idOf(n)?.let { id -> inner.forEach { if (it is SayNode) translateIds[it] = id } }
                out += inner
            }
            in IGNORED -> Unit
            else -> {
                unknownTypes += n.cls.qualified
                if (n["block"] is List<*>) out += block(n["block"], depth + 1)
            }
        }
    }

    /** "identifier" plus, when Ren'Py kept one, "\u0000alternate" (the id older Ren'Py versions gave the line). */
    private fun idOf(n: PyInstance): String? {
        val id = Py.str(n["identifier"]) ?: return null
        val alt = Py.str(n["alternate"])?.takeIf { it.isNotEmpty() && it != id }
        return if (alt == null) id else "$id\u0000$alt"
    }

    /** A `Say` / `TranslateSay` node as a dialogue line, whatever its language. */
    fun sayOf(n: PyInstance): SayNode = say(n, line(n))

    private fun say(n: PyInstance, ln: Int): SayNode {
        val attrs = Py.list(n["attributes"]).mapNotNull(Py::str) +
            Py.list(n["temporary_attributes"]).mapNotNull(Py::str)
        return Speakers.say(ln, Py.str(n["who"]), Py.str(n["what"]) ?: "", attrs)
    }

    private fun menu(n: PyInstance, ln: Int, depth: Int): MenuNode {
        var caption: SayNode? = null
        val choices = ArrayList<ChoiceNode>()
        for (item in Py.list(n["items"])) {
            val p = Py.list(item)
            val label = Py.str(p.getOrNull(0)) ?: continue
            val cond = Py.str(p.getOrNull(1))?.trim()
            val blk = p.getOrNull(2)
            if (blk == null) {
                if (caption == null) caption = Speakers.say(ln, null, label, emptyList())
            } else {
                choices += ChoiceNode(ln, RenPyText.display(label), cond?.takeIf { it != "True" }, block(blk, depth + 1))
            }
        }
        // A named menu (`menu chapter_choice:`) compiles to a Label node followed by the Menu.
        return MenuNode(ln, null, caption, choices)
    }

    /** A compiled screen (SL2): every button that leads somewhere, with the `if` it sits under. */
    private fun screen(n: PyInstance, ln: Int): com.storyanalyser.core.model.ScreenNode? {
        val sl = n["screen"] as? PyInstance ?: return null
        val name = Py.str(sl["name"]) ?: return null
        val buttons = ArrayList<com.storyanalyser.core.model.ScreenButton>()
        var label = ""
        fun walk(x: Any?, cond: String?, depth: Int) {
            if (depth > 60 || buttons.size > 400) return
            when (x) {
                is PyInstance -> {
                    val cls = x.cls.name
                    if (cls == "SLIf" || cls == "SLShowIf") {
                        var prev = ArrayList<String>()
                        for (e in Py.list(x["entries"])) {
                            val p = Py.list(e)
                            val c = Py.str(p.getOrNull(0))?.trim()?.takeIf { it.isNotEmpty() && it != "True" && it != "None" }
                            val here = when {
                                c != null -> (prev.map { "not ($it)" } + c).joinToString(" and ")
                                prev.isNotEmpty() -> prev.joinToString(" and ") { "not ($it)" }
                                else -> null
                            }
                            walk(p.getOrNull(1), listOfNotNull(cond, here).joinToString(" and ").ifEmpty { null }, depth + 1)
                            if (c != null) prev += c
                        }
                        return
                    }
                    val kw = HashMap<String, String>()
                    for (pair in Py.list(x["keyword"])) {
                        val t = Py.list(pair)
                        val k = Py.str(t.getOrNull(0)) ?: continue
                        Py.str(t.getOrNull(1))?.let { kw[k] = it }
                    }
                    val action = kw["action"] ?: kw["clicked"]
                    // what the screen lets the player type, with the text just before the field
                    kw["value"]?.let { v ->
                        if (ProfileExtractor.fieldsFromList(v)) listFields = true
                        ProfileExtractor.fields(v).forEach { asked += ProfileExtractor.ask(label, it, ln) }
                    }
                    if (action == null) Py.list(x["positional"]).firstOrNull()?.let { ScreenActions.literal(Py.str(it)) }?.let { label = it }
                    if (action != null) {
                        val text = Py.list(x["positional"]).firstOrNull()?.let { ScreenActions.literal(Py.str(it)) }
                        val image = ScreenActions.literal(kw["idle"]) ?: ScreenActions.literal(kw["auto"])?.replace("%s", "") ?: ScreenActions.literal(kw["hover"])
                        ScreenActions.target(action)?.let { (t, isCall) ->
                            buttons += com.storyanalyser.core.model.ScreenButton(
                                ScreenActions.caption(text, ScreenActions.literal(kw["alt"]), ScreenActions.literal(kw["tooltip"]), image, t), t, isCall, cond,
                            )
                        }
                    }
                    walk(x["children"], cond, depth + 1)
                    walk(x["block"], cond, depth + 1)
                }
                is List<*> -> x.forEach { walk(it, cond, depth + 1) }
                else -> Py.list(x).takeIf { it.isNotEmpty() }?.forEach { walk(it, cond, depth + 1) }
            }
        }
        walk(sl["children"], null, 0)
        return com.storyanalyser.core.model.ScreenNode(ln, name, buttons)
    }

    /** Records characters; returns profile entries found in the value (bio objects, contact dicts...). */
    private fun define(n: PyInstance, ln: Int): List<com.storyanalyser.core.model.StoryNode> {
        val varname = Py.str(n["varname"]) ?: return emptyList()
        val store = Py.str(n["store"]) ?: "store"
        val src = pyCodeSource(n["code"]) ?: return emptyList()
        labels += ProfileExtractor.labelled(src)
        val id = if (store == "store") varname else "${store.removePrefix("store.")}.$varname"
        if (id.startsWith("config.") || id.startsWith("gui.")) return emptyList()
        val toks = PyTokenizer.tokenize(src)
        CharacterExpr.parseCall(src, toks, 0)?.let { (call, _) ->
            CharacterExpr.toCharacter(id, call, path, ln)?.let { characters += it; return emptyList() }
        }
        return ProfileExtractor.scan("$varname = $src", ln) + ProfileExtractor.startingText(id, src, ln)
    }

    private fun image(n: PyInstance, ln: Int) {
        val name = Py.list(n["imgname"]).mapNotNull(Py::str).joinToString(" ")
        if (name.isEmpty()) return
        val src = pyCodeSource(n["code"])
        val asset = src?.let { CharacterExpr.declaredAsset(it) }
            ?: atlAsset(n["atl"])
        images += ImageDecl(name, asset, ln)
    }

    /** An ATL image: its frames (file paths, or other images' names) in order; see [CharacterExpr.atlAsset]. */
    private fun atlAsset(atl: Any?): String? {
        if (atl == null) return null
        val frames = ArrayList<String>()
        fun walk(x: Any?, depth: Int) {
            if (x == null || depth > 10 || frames.size > 400) return
            when (x) {
                is String -> {
                    (CharacterExpr.firstImagePath(PyTokenizer.tokenize(x)) ?: CharacterExpr.imageNameRef(x.trim().substringBefore(" with ").trim()))?.let { frames += it }
                }
                is PyInstance -> { x.attrs.values.forEach { walk(it, depth + 1) }; x.listItems?.forEach { walk(it, depth + 1) } }
                is List<*> -> x.forEach { walk(it, depth + 1) }
                is Map<*, *> -> x.values.forEach { walk(it, depth + 1) }
                else -> Unit
            }
        }
        walk(atl, 0)
        return CharacterExpr.atlAsset(frames)
    }

    /** ATL blocks hold expressions as PyExpr strings such as `"eileen.png"`; find the first one. */
    private fun deepFindImageLiteral(x: Any?, depth: Int, names: Boolean = false): String? {
        if (x == null || depth > 8) return null
        return when (x) {
            is String -> if (names) CharacterExpr.imageNameRef(x) else CharacterExpr.firstImagePath(PyTokenizer.tokenize(x))
            is PyInstance -> x.attrs.values.firstNotNullOfOrNull { deepFindImageLiteral(it, depth + 1, names) }
                ?: x.listItems?.firstNotNullOfOrNull { deepFindImageLiteral(it, depth + 1, names) }
            is List<*> -> x.firstNotNullOfOrNull { deepFindImageLiteral(it, depth + 1, names) }
            is Map<*, *> -> x.values.firstNotNullOfOrNull { deepFindImageLiteral(it, depth + 1, names) }
            else -> null
        }
    }

    /** `imspec = (name_tuple, expression, tag, at_list, layer, zorder, behind)` */
    private fun imspecName(imspec: Any?): String? {
        val p = Py.list(imspec)
        if (p.isEmpty()) return null
        Py.str(p.getOrNull(1))?.let { return it }
        return Py.list(p[0]).mapNotNull(Py::str).joinToString(" ").ifEmpty { null }
    }

    private fun paramsOf(x: Any?): String? {
        val inst = x as? PyInstance ?: return null
        val names = Py.list(inst["parameters"]).mapNotNull { Py.str(Py.list(it).getOrNull(0)) ?: Py.str(Py.attr(it, "name")) }
        return if (names.isEmpty()) null else names.joinToString(", ", "(", ")")
    }

    companion object {
        private const val MAX_DEPTH = 200
        private const val HEX = "0123456789abcdef"

        private val DOUBLE_SPACE = Regex("(?<= ) ")
        private val IGNORED = setOf(
            "Pass", "With", "Hide", "ShowLayer", "Camera", "PostUserStatement", "Transform",
            "Style", "Testcase", "RPY", "EndTranslate", "TranslateString", "TranslatePython", "TranslateBlock",
            "TranslateEarlyBlock", "Return_", "PostParsePython",
        )

        /** `PyCode` pickles its state as `(version, source, location, mode[, py])`. */
        fun pyCodeSource(code: Any?): String? {
            val inst = code as? PyInstance ?: return Py.str(code)
            Py.str(inst["source"])?.let { return it }
            val raw = inst.rawState
            if (raw is List<*> && raw.size >= 2) return Py.str(raw[1])
            return null
        }
    }
}
