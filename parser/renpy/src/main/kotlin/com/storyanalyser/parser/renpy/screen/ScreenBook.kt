package com.storyanalyser.parser.renpy.screen

import com.storyanalyser.core.io.ByteArraySource
import com.storyanalyser.core.io.RandomAccessSource
import com.storyanalyser.core.io.Spooler
import com.storyanalyser.core.io.VirtualEntry
import com.storyanalyser.core.io.VirtualFileSystem
import com.storyanalyser.core.model.AssetKinds
import com.storyanalyser.parser.renpy.RenPyPaths
import com.storyanalyser.parser.renpy.rpa.RpaArchive
import com.storyanalyser.parser.renpy.rpy.Block
import com.storyanalyser.parser.renpy.rpy.PyTokenizer
import com.storyanalyser.parser.renpy.rpy.RpyLexer
import com.storyanalyser.parser.renpy.rpy.TokType
import com.storyanalyser.parser.renpy.rpyc.Py
import com.storyanalyser.parser.renpy.rpyc.PyClass
import com.storyanalyser.parser.renpy.rpyc.PyInstance
import com.storyanalyser.parser.renpy.rpyc.RpycReader
import java.io.File

/** One statement of a screen, the same for `.rpy` and `.rpyc`: `text "Hi" style "x"`, `if a:`, `$ x = 1`... */
class SNode(
    val kind: String,
    val args: List<String> = emptyList(),
    val props: Map<String, String> = emptyMap(),
    val children: List<SNode> = emptyList(),
    /** `if`/`showif`: condition (null: else) and what it shows. */
    val branches: List<Pair<String?, SNode>> = emptyList(),
)

class SScreen(val name: String, val params: List<Pair<String, String?>>, val body: SNode)
class SStyle(val parent: String?, val props: Map<String, String>)

/** Where the story opens a screen: the last picture put on screen before, by the game's name for it. */
class SUse(val image: String?)

/** Steps of an ATL block: properties set, `on <event>` blocks, pictures. */
class SAtl(val props: List<Pair<String, String>>, val on: Map<String, SAtl>, val pictures: List<String>)

/**
 * The parts of a Ren'Py game that say how its screens look: screens, styles, transforms, images and
 * starting values. Expressions are kept as text; [ScreenStage] works out the simple ones.
 */
class ScreenBook(
    val screens: Map<String, SScreen>, val styles: Map<String, SStyle>, val vars: Map<String, String>,
    val transforms: Map<String, SAtl>, val images: Map<String, String>, val width: Int, val height: Int,
    /** Font files the screens use: the game's name for it -> the copy. */
    val fonts: Map<String, File>,
    /** Screens the story opens (`show screen`, `call screen`), the first time each. */
    val uses: Map<String, SUse> = emptyMap(),
) {
    /** The screens that let the player type something. */
    val typed: List<String> by lazy { screens.values.filter { s -> any(s.body) { it.kind == "input" } }.map { it.name } }

    companion object {
        const val DEFAULT_FONT = "DejaVuSans.ttf"
        const val MAX_SCRIPT = 64L * 1024 * 1024

        fun any(n: SNode, test: (SNode) -> Boolean): Boolean = test(n) || n.children.any { any(it, test) } || n.branches.any { any(it.second, test) }

        /** Reads every script of a game for its screens. [fontDir]: where fonts are copied to. */
        fun load(fs: VirtualFileSystem, tempDir: File, fontDir: File, problem: (String, Throwable) -> Unit = { _, _ -> }): ScreenBook {
            class Src(val path: String, val prio: Int, val open: () -> RandomAccessSource)
            val chosen = HashMap<String, Src>()
            val fontFiles = HashMap<String, () -> java.io.InputStream>()
            val open = ArrayList<RandomAccessSource>()
            fun offer(path: String, prio: Int, src: () -> RandomAccessSource) {
                val k = RenPyPaths.scriptKey(path)
                if (chosen[k].let { it == null || it.prio < prio }) chosen[k] = Src(path, prio, src)
            }
            fun loose(e: VirtualEntry): RandomAccessSource = if (e.isRandomAccess) e.openSource() else ByteArraySource(e.openStream().use { it.readBytes() })
            try {
                val archives = ArrayList<Pair<String, VirtualEntry>>(); val rpi = HashMap<String, VirtualEntry>()
                for (e in fs.entries()) {
                    // the engine's own font, used where a game names none
                    val raw = e.path.replace('\\', '/').lowercase()
                    if (raw.endsWith("common/dejavusans.ttf") || raw.endsWith("x-common/x-dejavusans.ttf")) fontFiles.putIfAbsent(DEFAULT_FONT.lowercase()) { e.openStream() }
                    val p = RenPyPaths.logical(e.path) ?: continue
                    when (AssetKinds.extensionOf(p)) {
                        "rpy" -> if (e.size <= MAX_SCRIPT) offer(p, 4) { loose(e) }
                        "rpyc" -> if (e.size <= MAX_SCRIPT) offer(p, 3) { loose(e) }
                        "rpa" -> archives += p to e
                        "rpi" -> rpi[p.substringBeforeLast('.').lowercase()] = e
                        "ttf", "otf", "ttc" -> fontFiles[p.lowercase()] = { e.openStream() }
                    }
                }
                for ((p, e) in archives) runCatching {
                    val src = Spooler.randomAccess(e, tempDir).also { open += it }
                    val idx = rpi[p.substringBeforeLast('.').lowercase()]
                    val a = if (idx != null && !RpaArchive.isRpa(src)) RpaArchive.openV1(src, Spooler.randomAccess(idx, tempDir).also { open += it }) else RpaArchive.open(src)
                    val dir = RenPyPaths.dirOf(p)
                    for (m in a.entries.values) {
                        val l = RenPyPaths.logical(RenPyPaths.join(dir, m.path)) ?: continue
                        when (AssetKinds.extensionOf(l)) {
                            "rpy" -> if (m.size <= MAX_SCRIPT) offer(l, 2) { a.openSource(m, MAX_SCRIPT) }
                            "rpyc" -> if (m.size <= MAX_SCRIPT) offer(l, 1) { a.openSource(m, MAX_SCRIPT) }
                            "ttf", "otf", "ttc" -> fontFiles.putIfAbsent(l.lowercase()) { a.openStream(m) }
                        }
                    }
                }.onFailure { problem(p, it) }
                val b = Builder()
                // a few files at a time; their parts are put together in the order of the files
                val pool = java.util.concurrent.Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors().coerceIn(1, 3)) { r -> Thread(null, r, "screens", 16L shl 20).apply { isDaemon = true } }
                try {
                    chosen.values.sortedBy { it.path }.map { s ->
                        pool.submit(java.util.concurrent.Callable { val one = Builder()
                            runCatching { s.open().use { src -> if (s.path.endsWith(".rpy", true)) one.source(String(src.openStream(0, src.size).use { it.readBytes() }, Charsets.UTF_8)) else one.compiled(RpycReader.readStatements(src)) } }.onFailure { problem(s.path, it) }
                            one })
                    }.forEach { b.add(it.get()) }
                } finally { pool.shutdownNow(); pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS) }
                return b.build { name ->
                    val want = name.replace('\\', '/').trimStart('/').lowercase()
                    val hit = fontFiles["game/$want"] ?: fontFiles[want] ?: fontFiles["game/fonts/$want"] ?: fontFiles.entries.firstOrNull { it.key.endsWith("/$want") }?.value ?: return@build null
                    val f = File(fontDir.apply { mkdirs() }, want.replace(Regex("[^a-z0-9.]"), "_"))
                    runCatching { hit().use { i -> f.outputStream().use { o -> i.copyTo(o) } }; f }.getOrNull()
                }
            } finally { open.forEach { runCatching { it.close() } } }
        }
    }

    /** Collects the statements of all files. */
    class Builder {
        private val screens = LinkedHashMap<String, SScreen>(); private val styles = LinkedHashMap<String, SStyle>()
        private val vars = LinkedHashMap<String, String>(); private val transforms = LinkedHashMap<String, SAtl>()
        private val images = LinkedHashMap<String, String>()
        private val uses = LinkedHashMap<String, SUse>()
        private var w = 0; private var h = 0

        /** The parts of a file that comes after this one's. */
        fun add(o: Builder) {
            o.screens.forEach { (k, v) -> screens.putIfAbsent(k, v) }; o.vars.forEach { (k, v) -> vars.putIfAbsent(k, v) }; o.transforms.forEach { (k, v) -> transforms.putIfAbsent(k, v) }
            o.images.forEach { (k, v) -> images.putIfAbsent(k, v) }; o.uses.forEach { (k, v) -> uses.putIfAbsent(k, v) }
            o.styles.forEach { (k, v) -> addStyle(k, v.parent, v.props) }
            if (o.w > 0) { w = o.w; h = o.h }
        }

        fun build(font: (String) -> File?): ScreenBook {
            vars["config.screen_width"]?.trim()?.toIntOrNull()?.let { if (w == 0) w = it }; vars["config.screen_height"]?.trim()?.toIntOrNull()?.let { if (h == 0) h = it }
            val names = linkedSetOf(DEFAULT_FONT)
            val quoted = Regex("""["']([^"']+\.(?:ttf|otf|ttc))["']""", RegexOption.IGNORE_CASE)
            vars.values.forEach { v -> quoted.findAll(v).forEach { names += it.groupValues[1] } }
            styles.values.forEach { s -> s.props.values.forEach { v -> quoted.findAll(v).forEach { names += it.groupValues[1] } } }
            return ScreenBook(screens, styles, vars, transforms, images, w.takeIf { it > 0 } ?: 1280, h.takeIf { it > 0 } ?: 720, names.take(20).mapNotNull { n -> font(n)?.let { n to it } }.toMap(), uses)
        }

        private fun python(src: String) {
            Regex("""\bgui\.init\(\s*(\d+)\s*,\s*(\d+)""").find(src)?.let { w = it.groupValues[1].toInt(); h = it.groupValues[2].toInt() }
            if ('=' !in src) return
            for (l in RpyLexer.logicalLines(src)) if (l.indent == 0) PLAIN.matchEntire(l.text)?.let { vars.putIfAbsent(it.groupValues[1].removePrefix("store."), it.groupValues[2]) }
        }

        // ---- .rpy ------------------------------------------------------------------------------

        fun source(text: String) {
            if (!WANTED.containsMatchIn(text)) return
            val lines = RpyLexer.logicalLines(text)
            top(RpyLexer.blocks(lines), "")
            var image: String? = null
            for (l in lines) {
                SHOWN.find(l.text)?.let { m -> image = m.groupValues[1].trim() } ?: opened(l.text).forEach { uses.putIfAbsent(it, SUse(image)) }
            }
        }

        /** The screens a statement of the story opens. */
        private fun opened(t: String): List<String> = if ("screen" !in t) emptyList() else OPENS.findAll(t).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toList()

        private var lastImage: String? = null
        private fun flow(list: List<Any?>, d: Int) {
            if (d > 100) return
            for (x in list) {
                val n = x as? PyInstance ?: continue
                when (n.cls.name) {
                    "Scene", "Show" -> Py.list(Py.list(n["imspec"]).firstOrNull()).joinToString(" ") { Py.str(it) ?: "" }.takeIf { it.isNotBlank() }?.let { lastImage = it }
                    "UserStatement" -> opened(Py.str(n["line"]) ?: "").forEach { uses.putIfAbsent(it, SUse(lastImage)) }
                    "Python" -> code(n["code"])?.let { opened(it) }?.forEach { uses.putIfAbsent(it, SUse(lastImage)) }
                    "If" -> Py.list(n["entries"]).forEach { flow(Py.list(Py.list(it).getOrNull(1)), d + 1) }
                    "Menu" -> Py.list(n["items"]).forEach { flow(Py.list(Py.list(it).getOrNull(2)), d + 1) }
                    "Label", "While", "Init", "Translate" -> flow(Py.list(n["block"]), d + 1)
                }
            }
        }

        private fun top(blocks: List<Block>, store: String) {
            for (b in blocks) {
                val t = b.line.text
                when (WORD.find(t)?.value) {
                    "init" -> when {
                        Regex("""init\s+(?:offset\b.*|-?\d+\s*:|:)""").matches(t) -> top(b.children, store)
                        "python" in t -> pyBlock(b)
                        else -> Regex("""init\s+-?\d+\s+(.+)""").matchEntire(t)?.let { top(listOf(Block(b.line.copy(text = it.groupValues[1]), b.children)), store) }
                    }
                    "python" -> pyBlock(b)
                    "define", "default" -> DEF.matchEntire(t)?.let { vars.putIfAbsent(it.groupValues[1].removePrefix("store."), it.groupValues[2]) }
                    "$" -> Unit
                    "style" -> style(b)
                    "transform" -> Regex("""transform\s+(?:-?\d+\s+)?([\w.]+)\s*(?:\(.*\))?\s*:""", RegexOption.DOT_MATCHES_ALL).matchEntire(t)?.let { transforms.putIfAbsent(it.groupValues[1], atl(b.children)) }
                    "image" -> {
                        val m = Regex("""image\s+([^=:]+?)\s*=\s*(.+)""", RegexOption.DOT_MATCHES_ALL).matchEntire(t)
                        if (m != null) images.putIfAbsent(m.groupValues[1].trim(), m.groupValues[2])
                        else Regex("""image\s+([^=:]+?)\s*:""").matchEntire(t)?.let { i -> atl(b.children).pictures.firstOrNull()?.let { p -> images.putIfAbsent(i.groupValues[1].trim(), p) } }
                    }
                    "screen" -> Regex("""screen\s+(\w+)\s*(?:\((.*)\))?\s*:""", RegexOption.DOT_MATCHES_ALL).matchEntire(t)?.let { m ->
                        val body = node("screen", emptyList(), emptyMap(), b.children)
                        if (body.props["variant"].let { it == null || it == "None" }) screens.putIfAbsent(m.groupValues[1], SScreen(m.groupValues[1], params(m.groupValues[2]), body))
                    }
                }
            }
        }

        private fun pyBlock(b: Block) {
            val base = b.children.minOfOrNull { it.line.indent } ?: return
            python(b.children.filter { it.line.indent == base }.joinToString("\n") { it.line.text })
        }

        private fun params(s: String): List<Pair<String, String?>> = split(s, ",").mapNotNull { p ->
            val n = p.substringBefore('=').trim().takeIf { Regex("\\w+").matches(it) } ?: return@mapNotNull null
            n to if ('=' in p) p.substringAfter('=').trim() else null
        }

        private fun split(s: String, sep: String): List<String> {
            val out = ArrayList<String>(); var depth = 0; var from = 0
            for (t in PyTokenizer.tokenize(s)) if (t.type == TokType.OP) when (t.text) { "(", "[", "{" -> depth++; ")", "]", "}" -> depth--; sep -> if (depth == 0) { out += s.substring(from, t.start); from = t.end } }
            out += s.substring(from); return out
        }

        private fun style(b: Block) {
            val m = Regex("""style\s+(\w+)\s*(.*?):?""", RegexOption.DOT_MATCHES_ALL).matchEntire(b.line.text) ?: return
            var rest = m.groupValues[2].trim(); var parent: String? = null
            Regex("""^(?:is|take)\s+(\w+)\s*""").find(rest)?.let { parent = it.groupValues[1]; rest = rest.substring(it.range.last + 1) }
            val props = LinkedHashMap<String, String>()
            if (rest.isNotEmpty()) props += pairs(rest)
            for (c in b.children) { val i = Regex("""^is\s+(\w+)$""").find(c.line.text); if (i != null) parent = i.groupValues[1] else props += pairs(c.line.text) }
            addStyle(m.groupValues[1], parent, props)
        }

        private fun addStyle(name: String, parent: String?, props: Map<String, String>) {
            if (props["variant"].let { it != null && it != "None" }) return
            val old = styles[name]
            styles[name] = if (old == null) SStyle(parent, props) else SStyle(parent ?: old.parent, old.props + props)
        }

        /** `size 30 color "#fff"`: names with the expression after each. */
        private fun pairs(s: String): Map<String, String> = header(s, 0).second

        /** Positional expressions, then `name expression` pairs. */
        private fun header(s: String, positional: Int): Pair<List<String>, Map<String, String>> {
            val t = PyTokenizer.tokenize(s.trimEnd().removeSuffix(":"))
            var p = 0
            fun closing(): Int { var d = 0; while (p < t.size) { if (t[p].type == TokType.OP) when (t[p].text) { "(", "[", "{" -> d++; ")", "]", "}" -> if (--d == 0) return p++ }; p++ }; return t.size - 1 }
            fun expr(): String? {
                val from = p
                while (p < t.size) {
                    while (p < t.size && (t[p].isOp("-") || t[p].isOp("+") || t[p].isName("not"))) p++
                    if (p >= t.size) return null
                    if (t[p].isOp("(") || t[p].isOp("[") || t[p].isOp("{")) closing()
                    else if (t[p].type == TokType.STRING) while (p < t.size && t[p].type == TokType.STRING) p++
                    else if (t[p].type == TokType.OP) return null
                    else p++
                    while (p < t.size) if (t[p].isOp(".")) p += 2 else if (t[p].isOp("(") || t[p].isOp("[")) { if (t[p].start > 0 && t[p].isOp("(") && s[t[p].start - 1] == ' ' && t[p - 1].type == TokType.NUMBER) break; closing() } else break
                    if (p < t.size && (t[p].type == TokType.OP && t[p].text in OPS || t[p].isName("and") || t[p].isName("or") || t[p].isName("in"))) { p++; continue }
                    // "a if b else c" without brackets
                    if (p < t.size && (t[p].isName("if") || t[p].isName("else"))) { p++; continue }
                    break
                }
                return if (p > from) s.substring(t[from].start, t[minOf(p, t.size) - 1].end) else null
            }
            val args = ArrayList<String>()
            while (args.size < positional && p < t.size) args += expr() ?: break
            val out = LinkedHashMap<String, String>()
            while (p < t.size && t[p].type == TokType.NAME) {
                val n = t[p++].text
                if (n == "at") { // several transforms, separated by commas
                    val l = ArrayList<String>(); while (true) { l += expr() ?: break; if (p < t.size && t[p].isOp(",")) p++ else break }
                    out[n] = l.joinToString(", ", "(", ",)"); continue
                }
                val first = expr() ?: break; val more = arrayListOf(first) // `action Hide("a"), Show("b")`
                while (p < t.size && t[p].isOp(",")) { p++; more += expr() ?: break }
                out[n] = if (more.size == 1) first else more.joinToString(", ", "(", ")")
            }
            return args to out
        }

        private fun node(kind: String, args: List<String>, props: Map<String, String>, blocks: List<Block>): SNode {
            val own = LinkedHashMap(props); val kids = ArrayList<SNode>()
            var i = 0
            while (i < blocks.size) {
                val b = blocks[i]; val t = b.line.text; val word = WORD.find(t)?.value ?: ""
                val rest = t.substring(word.length.coerceAtMost(t.length)).trim()
                when {
                    word == "has" -> { // everything after it goes inside
                        val k = WORD.find(rest)?.value ?: "fixed"
                        kids += node(k, emptyList(), pairs(rest.substring(k.length)), b.children + blocks.drop(i + 1)); return SNode(kind, args, own, kids)
                    }
                    word == "if" || word == "showif" -> {
                        val br = ArrayList<Pair<String?, SNode>>()
                        br += rest.removeSuffix(":").trim() to node("block", emptyList(), emptyMap(), b.children)
                        while (i + 1 < blocks.size) {
                            val n = blocks[i + 1].line.text
                            if (Regex("^elif\\b").containsMatchIn(n)) br += n.removePrefix("elif").trim().removeSuffix(":") to node("block", emptyList(), emptyMap(), blocks[i + 1].children)
                            else if (Regex("^else\\s*:").containsMatchIn(n)) br += null to node("block", emptyList(), emptyMap(), blocks[i + 1].children)
                            else break
                            i++
                        }
                        kids += SNode("if", branches = br)
                    }
                    word == "for" -> Regex("""(.+?)\s+in\s+(.+?):?""", RegexOption.DOT_MATCHES_ALL).matchEntire(rest)?.let { m ->
                        kids += node("for", listOf(Regex("""\s+index\s+.*$""").replace(m.groupValues[1], ""), m.groupValues[2].let { Regex("""\s+index\s+[^:]+$""").replace(it, "") }), emptyMap(), b.children)
                    }
                    word == "$" -> kids += SNode("python", listOf(rest))
                    word == "python" -> kids += SNode("python", listOf(b.children.joinToString("\n") { it.line.text }))
                    word == "default" -> DEF.matchEntire(t)?.let { kids += SNode("default", listOf(it.groupValues[1], it.groupValues[2])) }
                    word == "use" -> Regex("""(\w+)\s*(?:\((.*)\))?.*""", RegexOption.DOT_MATCHES_ALL).matchEntire(rest)?.let { m -> kids += node("use", listOf(m.groupValues[1]) + split(m.groupValues[2], ",").filter { it.isNotBlank() }.map { it.trim() }, emptyMap(), b.children) }
                    word in POSITIONAL -> {
                        var r = rest
                        if (word == "add" || word == "text") Unit
                        val (a, pr) = header(r, POSITIONAL.getValue(word))
                        kids += node(word, a, pr, b.children)
                    }
                    word in SKIPPED -> Unit
                    word == "at" || Regex("""^\w+\s+\S""").containsMatchIn(t) -> pairs(t).forEach { (k, v) -> own.putIfAbsent(k, v) }
                }
                i++
            }
            return SNode(kind, args, own, kids)
        }

        private fun atl(blocks: List<Block>): SAtl {
            val props = ArrayList<Pair<String, String>>(); val on = LinkedHashMap<String, SAtl>(); val pics = ArrayList<String>()
            for (b in blocks) {
                val t = b.line.text
                val ev = Regex("""^on\s+([\w,\s]+):$""").matchEntire(t)
                when {
                    ev != null -> ev.groupValues[1].split(',').forEach { on[it.trim()] = atl(b.children) }
                    t == "parallel:" || t.startsWith("block") || t.startsWith("contains:") -> atl(b.children).let { props += it.props; pics += it.pictures }
                    t.startsWith("choice") -> if (pics.isEmpty() && props.isEmpty()) atl(b.children).let { props += it.props; pics += it.pictures }
                    t.startsWith("\"") || t.startsWith("'") -> header(t, 1).first.firstOrNull()?.let { pics += it }
                    Regex("""^(repeat|pause|pass|function|event|time)\b.*|^[\d.]+$""").matches(t) -> Unit
                    else -> pairs(WARP.replaceFirst(t, "")).forEach { (k, v) -> props += k to v }
                }
            }
            return SAtl(props, on, pics)
        }

        // ---- .rpyc -----------------------------------------------------------------------------

        fun compiled(statements: List<Any?>, depth: Int = 0) {
            if (depth > 4) return
            if (depth == 0) { lastImage = null; flow(statements, 0) }
            for (x in statements) {
                val n = x as? PyInstance ?: continue
                when (n.cls.name) {
                    "Init" -> compiled(Py.list(n["block"]), depth + 1)
                    "Define", "Default" -> {
                        if (n["index"] != null || Py.str(n["operator"]).let { it != null && it != "=" }) continue
                        val st = (Py.str(n["store"]) ?: "store").removePrefix("store").removePrefix(".")
                        code(n["code"])?.let { vars.putIfAbsent((if (st.isEmpty()) "" else "$st.") + (Py.str(n["varname"]) ?: return@let), it) }
                    }
                    "Python", "EarlyPython" -> code(n["code"])?.let(::python)
                    "Style" -> addStyle(Py.str(n["style_name"]) ?: continue, Py.str(n["parent"]), (n["properties"] as? Map<*, *>).orEmpty().entries.associate { (k, v) -> (Py.str(k) ?: "") to (Py.str(v) ?: "None") } + (Py.str(n["variant"])?.let { mapOf("variant" to it) } ?: emptyMap()))
                    "Transform" -> transforms.putIfAbsent(Py.str(n["varname"]) ?: continue, atl(n["atl"]))
                    "Image" -> {
                        val name = Py.list(n["imgname"]).joinToString(" ") { Py.str(it) ?: "" }
                        (code(n["code"]) ?: atl(n["atl"]).pictures.firstOrNull())?.let { images.putIfAbsent(name, it) }
                    }
                    "Screen" -> {
                        val s = n["screen"] as? PyInstance ?: continue
                        val name = Py.str(s["name"]) ?: continue
                        if (Py.str(s["variant"]).let { it != null && it != "None" }) continue
                        screens.putIfAbsent(name, SScreen(name, params(s["parameters"]), SNode("screen", emptyList(), keywords(s), kids(s, 0))))
                    }
                }
            }
        }

        private fun code(c: Any?) = com.storyanalyser.parser.renpy.rpyc.RpycAstConverter.pyCodeSource(c)

        private fun params(p: Any?): List<Pair<String, String?>> {
            val i = p as? PyInstance ?: return emptyList()
            val m = i["parameters"]
            if (m is Map<*, *>) return m.entries.map { (k, v) -> (Py.str(k) ?: "") to Py.str((v as? PyInstance)?.get("default")) }
            return Py.list(m).map { t -> Py.list(t).let { (Py.str(it.getOrNull(0)) ?: "") to Py.str(it.getOrNull(1)) } }
        }

        private fun keywords(n: PyInstance): Map<String, String> = Py.list(n["keyword"]).associate { kv -> Py.list(kv).let { (Py.str(it.getOrNull(0)) ?: "") to (Py.str(it.getOrNull(1)) ?: "None") } }
        private fun kids(n: PyInstance, d: Int): List<SNode> = if (d > 60) emptyList() else Py.list(n["children"]).mapNotNull { (it as? PyInstance)?.let { c -> sl(c, d + 1) } }

        private fun sl(n: PyInstance, d: Int): SNode? = when (n.cls.name) {
            "SLIf", "SLShowIf" -> SNode("if", branches = Py.list(n["entries"]).mapNotNull { e -> Py.list(e).let { p -> (p.getOrNull(1) as? PyInstance)?.let { b -> Py.str(p.getOrNull(0)) to SNode("block", emptyList(), keywords(b), kids(b, d + 1)) } } })
            "SLFor" -> SNode("for", listOf(Py.str(n["variable"]) ?: "_", Py.str(n["expression"]) ?: "[]"), emptyMap(), kids(n, d))
            "SLPython" -> code(n["code"])?.let { SNode("python", listOf(it)) }
            "SLDefault" -> SNode("default", listOf(Py.str(n["variable"]) ?: "_", Py.str(n["expression"]) ?: "None"))
            "SLUse" -> Py.str(n["target"])?.let { t ->
                val a = (n["args"] as? PyInstance)?.get("arguments").let(Py::list).map { Py.list(it).let { p -> Py.str(p.getOrNull(0)).let { k -> (if (k != null) "$k=" else "") + Py.str(p.getOrNull(1)) } } }
                SNode("use", listOf(t) + a, emptyMap(), (n["block"] as? PyInstance)?.let { kids(it, d + 1) }.orEmpty())
            }
            "SLTransclude" -> SNode("transclude")
            "SLBlock" -> SNode("block", emptyList(), keywords(n), kids(n, d))
            "SLDisplayable" -> {
                val f = (n["displayable"] as? PyClass)?.name ?: Py.str(n["displayable"]) ?: ""
                val st = Py.str(n["style"])
                val kind = when {
                    f == "sl2add" -> "add"
                    f == "Text" -> "text"; f == "_textbutton" -> "textbutton"; f == "_label" -> "label"; f == "_imagebutton" || f == "ImageButton" -> "imagebutton"
                    f == "Input" -> "input"; f == "Null" -> "null"; f == "Button" -> "button"; f == "Grid" -> "grid"
                    f == "Window" -> if (st == "frame") "frame" else "window"
                    f == "MultiBox" -> if (st == "vbox" || st == "hbox") st else "fixed"
                    "viewport" in f.lowercase() -> "viewport"; "vpgrid" in f.lowercase() -> "vpgrid"; f == "Side" || f == "side" -> "side"
                    f == "Transform" -> "transform"
                    else -> null
                }
                kind?.let { SNode(it, Py.list(n["positional"]).map { p -> Py.str(p) ?: "None" }, keywords(n), kids(n, d)) }
            }
            else -> null
        }

        private fun atl(x: Any?): SAtl {
            val props = ArrayList<Pair<String, String>>(); val on = LinkedHashMap<String, SAtl>(); val pics = ArrayList<String>()
            fun walk(v: Any?, d: Int) {
                val n = v as? PyInstance ?: return
                if (d > 20) return
                when (n.cls.name) {
                    "RawBlock" -> Py.list(n["statements"]).forEach { walk(it, d + 1) }
                    "RawMultipurpose" -> {
                        Py.list(n["expressions"]).forEach { e -> Py.str(Py.list(e).firstOrNull())?.let { if (it.startsWith("\"") || it.startsWith("'")) pics += it } }
                        Py.list(n["properties"]).forEach { p -> Py.list(p).let { props += (Py.str(it.getOrNull(0)) ?: "") to (Py.str(it.getOrNull(1)) ?: "None") } }
                    }
                    "RawOn" -> (n["handlers"] as? Map<*, *>)?.forEach { (k, b) -> on[Py.str(k) ?: ""] = atl(b) }
                    "RawParallel" -> Py.list(n["blocks"]).forEach { walk(it, d + 1) }
                    "RawChoice" -> walk(Py.list(Py.list(n["choices"]).firstOrNull()).getOrNull(1), d + 1)
                    "RawChild" -> Py.list(n["children"]).forEach { walk(it, d + 1) }
                }
            }
            walk(x, 0)
            return SAtl(props, on, pics)
        }

        private companion object {
            val SHOWN = Regex("""^(?:scene|show)\s+(?!screen\b|layer\b|text\b|expression\b)([\w][\w\- ]*?)(?=\s+(?:with|at|as|behind|onlayer|zorder)\b|\s*:?$)""")
            val OPENS = Regex("""\b(?:show|call)\s+screen\s+(\w+)|renpy\.(?:show|call)_screen\(\s*["'](\w+)""")
            val WANTED = Regex("""(?m)^\s*(?:screen|style|define|default|transform|image|init|python|show|call)\b""")
            val WORD = Regex("""^(?:[A-Za-z_]\w*|\$)""")
            val PLAIN = Regex("""([A-Za-z_][\w.]*)\s*=(?!=)\s*(.+)""", RegexOption.DOT_MATCHES_ALL)
            val DEF = Regex("""(?:define|default)\s+(?:-?\d+\s+)?([\w.]+)\s*=\s*(.+)""", RegexOption.DOT_MATCHES_ALL)
            val WARP = Regex("""^(?:warp\s+\S+|linear|ease|easein|easeout|ease\w+_\w+)\s+[\d.]+\s*""")
            val OPS = setOf("+", "-", "*", "/", "//", "%", "==", "!=", "<", ">", "<=", ">=")
            val POSITIONAL = mapOf("fixed" to 0, "vbox" to 0, "hbox" to 0, "window" to 0, "frame" to 0, "button" to 0, "input" to 0, "viewport" to 0, "vpgrid" to 0, "imagebutton" to 0,
                "null" to 0, "grid" to 2, "text" to 1, "label" to 1, "textbutton" to 1, "add" to 1, "side" to 1, "transform" to 0, "block" to 0)
            val SKIPPED = setOf("bar", "vbar", "timer", "key", "on", "mousearea", "drag", "draggroup", "imagemap", "hotspot", "hotbar", "pass", "nearrect", "dismiss", "areapicker", "transclude", "while", "continue", "break")
        }
    }
}
