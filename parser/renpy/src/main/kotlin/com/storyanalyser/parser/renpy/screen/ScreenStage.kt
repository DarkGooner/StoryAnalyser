package com.storyanalyser.parser.renpy.screen

/** What a screen is showing now: its own variables, and the game's variables its buttons changed. */
data class StageState(val screen: Map<String, Any?> = emptyMap(), val store: Map<String, Any?> = emptyMap())

/** A word the player types on a screen: the variable's name and the text the screen puts before it. */
data class StageField(val name: String, val label: String)

/** A picture of the game found by [ScreenStage.find]. */
data class StagePicture(val path: String, val w: Int, val h: Int)

/** One thing of a screen, with its look worked out. */
class El(
    val kind: String, val p: Map<String, Any?>, val kids: List<El> = emptyList(), val text: String = "", val disp: Disp? = null,
    val acts: List<Act> = emptyList(), val field: StageField? = null, val pad: Map<String, Any?> = emptyMap(),
    /** Variables this text says (`She is my [rel]`), with the words before each. */
    val says: List<StageField> = emptyList(),
)

/** One thing at its place, in the game's own pixels. */
class Placed(
    val el: El, val x: Double, val y: Double, val w: Double, val h: Double,
    val picture: StagePicture? = null, val solid: Long? = null, val frame: Disp.Frame? = null, val text: String? = null,
    val rotate: Double = 0.0, val alpha: Double = 1.0,
    /** The part of the screen it may draw on (inside a scrolling area). */
    val clip: List<Double>? = null,
) {
    val acts get() = el.acts
    val field get() = el.field
    fun moved(dx: Double, dy: Double, a: Double = 1.0, c: List<Double>? = null): Placed {
        val own = clip?.let { listOf(it[0] + dx, it[1] + dy, it[2] + dx, it[3] + dy) }
        val both = if (own == null) c else if (c == null) own else listOf(maxOf(own[0], c[0]), maxOf(own[1], c[1]), minOf(own[2], c[2]), minOf(own[3], c[3]))
        return Placed(el, x + dx, y + dy, w, h, picture, solid, frame, text, rotate, alpha * a, both)
    }
}

/** The size of a text in the game's pixels, no wider than [maxW]. */
fun interface TextSizer { fun size(text: String, props: Map<String, Any?>, maxW: Double): Pair<Double, Double> }

/**
 * Draws a game's screen without running the game: works out its simple expressions, applies the
 * game's styles and places everything as Ren'Py would. What can't be worked out is left out.
 */
class ScreenStage(
    val book: ScreenBook,
    /** The player's words so far, by short variable name. */
    private val words: Map<String, String>,
    /** Texts of variables the scripts only set while the story runs. */
    private val known: Map<String, String> = emptyMap(),
    private val find: (String) -> StagePicture?,
) {
    /** What was left out because it couldn't be worked out or found, for the log. */
    val missed: MutableSet<String> = java.util.Collections.synchronizedSet(LinkedHashSet())
    private fun miss(what: String) { if (missed.size < 60) missed += what.replace('\n', ' ').take(200) }

    private val values = HashMap<String, Any?>()
    private val working = HashSet<String>()

    /** The game's own value of a variable, before any change. */
    private fun game(name: String): Any? {
        if (name in values) return values[name]
        val src = book.vars[name] ?: throw Unknown(name)
        if (!working.add(name) || working.size > 40) throw Unknown(name)
        // inside `define gui.x = y`, y may be another name of gui
        val pre = name.substringBeforeLast('.', "")
        try { return PyEval.eval(src) { n -> if (pre.isNotEmpty() && "$pre.$n" in book.vars && "$pre.$n" != name) game("$pre.$n") else global(n, StageState()) }.also { values[name] = it } } finally { working -= name }
    }

    private fun global(name: String, st: StageState): Any? {
        if (name in st.store) return st.store[name]
        val short = name.removePrefix("persistent.")
        words[short.substringAfterLast('.')]?.let { w -> if (name in book.vars || short in book.vars || name.startsWith("persistent.") || short == name) return w }
        if (name in book.vars) return game(name)
        return when (name) {
            "config.screen_width" -> book.width.toLong(); "config.screen_height" -> book.height.toLong()
            "persistent", "store", "gui", "renpy", "config", "style" -> throw Unknown(name)
            else -> known[name.substringAfterLast('.')] ?: if (name.startsWith("persistent.")) null else throw Unknown(name)
        }
    }

    // ---- what a screen holds -------------------------------------------------------------------

    private inner class Run(val state: StageState, args: Map<String, Any?>) {
        val made = LinkedHashMap<String, Any?>() // `default`s met for the first time
        val base = args
        var left = 4000

        fun scope(local: Map<String, Any?>) = Scope { n ->
            when (n) { in local -> local[n]; in state.screen -> state.screen[n]; in made -> made[n]; in base -> base[n]; else -> global(n, state) }
        }

        fun fill(t: String, sc: Scope): String {
            if ('[' !in t) return t
            val out = StringBuilder(); var i = 0
            while (i < t.length) {
                val c = t[i]
                if (c == '[' && i + 1 < t.length && t[i + 1] == '[') { out.append('['); i += 2; continue }
                if (c != '[') { out.append(c); i++; continue }
                var d = 0; var j = i
                while (j < t.length) { if (t[j] == '[') d++ else if (t[j] == ']' && --d == 0) break; j++ }
                if (j >= t.length) { out.append(t, i, t.length); break }
                val raw = t.substring(i + 1, j); val m = Regex("""^(.*?)(![a-z]+)?(:[^\]\[]*)?$""", RegexOption.DOT_MATCHES_ALL).find(raw)!!
                val v = try { PyEval.eval(m.groupValues[1], sc).let { x -> val f = m.groupValues[3]; if (f.isNotEmpty() && x is Number) runCatching { "%${f.drop(1)}".format(java.util.Locale.ROOT, if (f.endsWith("f")) PyEval.num(x) else x) }.getOrDefault(PyEval.text(x)) else PyEval.text(x) } } catch (e: Unknown) { "…" }
                val flag = m.groupValues[2]
                val once = if ("i" in flag || '[' in v && v.length < 400 && v != t) runCatching { if (v.contains(raw)) v else fill(v, sc) }.getOrDefault(v) else v
                out.append(when { "u" in flag -> once.uppercase(); "l" in flag -> once.lowercase(); "c" in flag -> once.replaceFirstChar(Char::uppercase); else -> once })
                i = j + 1
            }
            return out.toString()
        }

        /** The statements' things; [local] grows with `$` and loops. */
        fun list(nodes: List<SNode>, local: MutableMap<String, Any?>, prefix: String?, inside: List<El>?): List<El> {
            val out = ArrayList<El>()
            for (n in nodes) {
                if (--left < 0) break
                val sc = scope(local)
                when (n.kind) {
                    "default" -> if (n.args[0] !in state.screen && n.args[0] !in base) PyEval.evalOrNull(n.args[1], sc).let { made.putIfAbsent(n.args[0], it) }
                    "python" -> PyEval.assign(n.args[0], sc).forEach { (k, v) -> local[k] = v }
                    "for" -> {
                        val items = (PyEval.evalOrNull(n.args[1], sc) as? List<*>) ?: emptyList<Any?>().also { miss("for ${n.args[0]} in ${n.args[1]}") }
                        val names = n.args[0].trim('(', ')', ' ').split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        for (v in items.take(300)) {
                            if (names.size == 1) local[names[0]] = v else (v as? List<*>)?.let { l -> names.forEachIndexed { i, x -> local[x.trim('(', ')', ' ')] = l.getOrNull(i) } }
                            out += list(n.children, local, prefix, inside)
                        }
                    }
                    "if" -> {
                        val hit = n.branches.firstOrNull { (c, _) -> c == null || try { PyEval.truth(PyEval.eval(c, sc)) } catch (e: Unknown) { miss("if $c"); false } }?.second
                        val shown = hit?.let { list(it.children, local, prefix, inside) }.orEmpty()
                        // a button that turns into a text field when pressed is that field
                        val typed = n.branches.filter { it.second !== hit }.firstNotNullOfOrNull { (_, b) -> input(b, sc) }
                        val at = if (typed != null && shown.none(::hasInput)) shown.indexOfFirst { e -> e.acts.isNotEmpty() } else -1
                        out += if (at < 0) shown else shown.mapIndexed { i, e -> if (i == at) El(e.kind, e.p, e.kids, e.text, e.disp, e.acts, StageField(typed!!, ""), e.pad) else e }
                    }
                    "use" -> {
                        val s = book.screens[n.args[0]] ?: continue
                        val a = HashMap<String, Any?>(); var i = 0
                        s.params.forEach { (k, d) -> d?.let { a[k] = PyEval.evalOrNull(it, sc) } }
                        for (x in n.args.drop(1)) { val k = Regex("""^(\w+)\s*=(?!=)\s*""").find(x); if (k != null) a[k.groupValues[1]] = PyEval.evalOrNull(x.substring(k.range.last + 1), sc) else s.params.getOrNull(i++)?.let { a[it.first] = PyEval.evalOrNull(x, sc) } }
                        val given = list(n.children, local, prefix, inside)
                        out += list(s.body.children, HashMap(local).apply { putAll(a) }, s.body.props["style_prefix"]?.let { PyEval.evalOrNull(it, sc) as? String } ?: prefix, given)
                    }
                    "transclude" -> out += inside.orEmpty()
                    "block" -> out += list(n.children, local, prefix, inside)
                    else -> out += el(n, local, prefix, inside) ?: continue
                }
            }
            return out
        }

        private fun hasInput(e: El): Boolean = e.kind == "input" || e.kids.any(::hasInput)

        /** The variable an `input` under [n] writes to. */
        fun input(n: SNode, sc: Scope): String? {
            if (n.kind == "input") return variable(PyEval.evalOrNull(n.props["value"], sc) as? Act)
            return n.children.firstNotNullOfOrNull { input(it, sc) } ?: n.branches.firstNotNullOfOrNull { input(it.second, sc) }
        }

        fun variable(a: Act?): String? = when (a?.name) {
            "VariableInputValue" -> a.args.getOrNull(0) ?: a.kw["variable"]
            "FieldInputValue" -> a.args.getOrNull(1) ?: a.kw["field"]
            "ScreenVariableInputValue", "LocalVariableInputValue" -> (a.args.getOrNull(0) ?: a.kw["variable"] as? String)?.let { v -> passedOn[v] ?: v }
            else -> null
        }?.let { (it as? String)?.substringAfterLast('.') }

        private fun props(n: SNode, sc: Scope, kind: String, prefix: String?): Map<String, Any?> {
            val named = (n.props["style"]?.let { PyEval.evalOrNull(it, sc.plus(it)) } as? String) ?: if (prefix != null) "${prefix}_$kind" else kind
            val out = LinkedHashMap(look(named, sc))
            out["~style"] = named
            n.props.forEach { (k, v) -> if (k !in OWN) set(out, k, v, sc) }
            n.props["at"]?.let { at -> transforms(at, sc).forEach { (k, v) -> out[k] = if (k in ADD && out[k] is Number && v is Number) v else v } }
            return out
        }

        fun set(out: MutableMap<String, Any?>, key: String, src: String, sc: Scope) {
            if (key == "properties") { (runCatching { properties(src, sc) }.getOrNull())?.let(out::putAll); return }
            val v = try { PyEval.eval(src, sc) } catch (e: Unknown) { return }
            val k = key.removePrefix("idle_")
            when (k) {
                "align" -> pair(v) { a, b -> out["xpos"] = a; out["xanchor"] = a; out["ypos"] = b; out["yanchor"] = b }
                "xalign" -> { out["xpos"] = v; out["xanchor"] = v }; "yalign" -> { out["ypos"] = v; out["yanchor"] = v }
                "pos" -> pair(v) { a, b -> out["xpos"] = a; out["ypos"] = b }
                "anchor" -> pair(v) { a, b -> out["xanchor"] = a; out["yanchor"] = b }
                "offset" -> pair(v) { a, b -> out["xoffset"] = a; out["yoffset"] = b }
                "xycenter" -> pair(v) { a, b -> out["xpos"] = a; out["xanchor"] = 0.5; out["ypos"] = b; out["yanchor"] = 0.5 }
                "xcenter" -> { out["xpos"] = v; out["xanchor"] = 0.5 }; "ycenter" -> { out["ypos"] = v; out["yanchor"] = 0.5 }
                "xysize", "maximum_size" -> pair(v) { a, b -> out["xsize"] = a; out["ysize"] = b }
                "maximum" -> pair(v) { a, b -> out["xmaximum"] = a; out["ymaximum"] = b }
                "minimum" -> pair(v) { a, b -> out["xminimum"] = a; out["yminimum"] = b }
                "area" -> (v as? List<*>)?.takeIf { it.size == 4 }?.let { out["xpos"] = it[0]; out["ypos"] = it[1]; out["xsize"] = it[2]; out["ysize"] = it[3]; out["xanchor"] = 0L; out["yanchor"] = 0L }
                "padding", "margin" -> {
                    val l = (v as? Borders)?.padding ?: v as? List<*> ?: return
                    val (a, b, c, d) = if (l.size == 4) l else listOf(l[0], l[1], l[0], l[1])
                    out["left_$k"] = a; out["top_$k"] = b; out["right_$k"] = c; out["bottom_$k"] = d
                }
                "xpadding" -> { out["left_padding"] = v; out["right_padding"] = v }; "ypadding" -> { out["top_padding"] = v; out["bottom_padding"] = v }
                "xmargin" -> { out["left_margin"] = v; out["right_margin"] = v }; "ymargin" -> { out["top_margin"] = v; out["bottom_margin"] = v }
                "width" -> out["xsize"] = v; "height" -> out["ysize"] = v
                "text_align" -> out["textalign"] = v
                else -> out[k] = v
            }
        }

        private inline fun pair(v: Any?, f: (Any?, Any?) -> Unit) { val l = v as? List<*> ?: return; if (l.size >= 2) f(l[0], l[1]) }

        /** `gui.text_properties("button")` and `gui.button_properties("button")`, as the engine defines them. */
        private fun properties(src: String, sc: Scope): Map<String, Any?> {
            val m = Regex("""gui\.(text|button)_properties\(\s*(?:["'](\w+)["'])?""").find(src) ?: return (PyEval.eval(src, sc) as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value }.orEmpty()
            val kind = m.groupValues[2]; val out = LinkedHashMap<String, Any?>()
            fun g(n: String) = try { global("gui.$n", state) } catch (e: Unknown) { null }
            if (m.groupValues[1] == "text") {
                val pre = if (kind.isEmpty()) "" else "${kind}_"
                g("${pre}text_font")?.let { out["font"] = it }; g("${pre}text_size")?.let { out["size"] = it }
                g("${pre}text_xalign")?.let { out["xpos"] = it; out["xanchor"] = it; out["textalign"] = it }
                (g("${pre}text_idle_color") ?: g("${pre}text_color") ?: if ("accent" in src) g("accent_color") else null)?.let { out["color"] = it }
                LOOKS.forEach { k -> g("${pre}text_$k")?.let { v -> out[k] = v } }
                g("${pre}text_selected_color")?.let { out["selected_color"] = it }
            } else {
                g("${kind}_width")?.let { out["xsize"] = it }; g("${kind}_height")?.let { out["ysize"] = it }
                g("${kind}_borders")?.let { b -> (b as? Borders)?.let { out["left_padding"] = it.l; out["top_padding"] = it.t; out["right_padding"] = it.r; out["bottom_padding"] = it.b
                    out["background"] = PyEval.evalOrNull("Frame([\"gui/button/${kind.removeSuffix("_button")}_[prefix_]background.png\", \"gui/button/[prefix_]background.png\"], gui.${kind}_borders)", sc) } }
            }
            return out
        }

        private fun look(name: String, sc: Scope, depth: Int = 0): Map<String, Any?> {
            if (depth > 30) return emptyMap()
            val own = book.styles[name]
            val parent = own?.parent ?: when {
                name == "default" -> null
                name in BUILT -> BUILT.getValue(name)
                '_' in name -> name.substringAfter('_')
                else -> "default"
            }
            val out = LinkedHashMap<String, Any?>()
            if (name == "default") { set(out, "properties", "gui.text_properties(\"\")", sc) }
            parent?.let { out.putAll(look(it, sc, depth + 1)) }
            // where a thing stands and its own size are not those of what it holds
            own?.props?.forEach { (k, v) -> set(out, k, v, sc) }
            return out
        }

        private fun transforms(src: String, sc: Scope): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            fun put(a: SAtl) { a.props.forEach { (k, v) -> set(out, k, v, sc) }; for (e in listOf("start", "show", "appear", "default", "idle")) a.on[e]?.let(::put) }
            // names of transforms, or Transform(...)
            for (m in Regex("""(?<![\w."'])([A-Za-z_][\w.]*)\s*(\((?:[^()]|\([^()]*\))*\))?""").findAll(src)) {
                val n = m.groupValues[1]
                if (n == "Transform") (PyEval.evalOrNull("Transform(Null(), " + m.groupValues[2].drop(1), sc) as? Disp.Changed)?.props?.forEach { (k, v) -> set(out, k, "_v_") { v } }
                else book.transforms[n]?.let(::put) ?: STOCK[n]?.let { p -> p.forEach { (k, v) -> out[k] = v } }
            }
            if ((out["alpha"] as? Number)?.toDouble()?.let { it < 0.15 } == true) out.remove("alpha") // a blink or fade caught at its end
            return out
        }

        private fun el(n: SNode, local: MutableMap<String, Any?>, prefix0: String?, inside: List<El>?): El? {
            val sc = scope(local)
            val prefix = (n.props["style_prefix"] ?: n.props["style_group"])?.let { PyEval.evalOrNull(it, sc) as? String } ?: prefix0
            val kind = if (n.kind == "textbutton" || n.kind == "imagebutton") "button" else n.kind
            var p = props(n, sc, kind, prefix)
            val acts = actions(n.props["action"] ?: n.props["clicked"], sc)
            val selected = n.props["selected"]?.let { PyEval.evalOrNull(it, sc) == true } ?: (acts.isNotEmpty() && acts.any { isSet(it) == true } && acts.none { isSet(it) == false })
            val state = if (selected) "selected_" else "~"
            p = LinkedHashMap(p).apply { p.keys.filter { it.startsWith(state) }.forEach { k -> put(k.removePrefix("selected_").removePrefix("idle_"), p[k]) } }
            val says = ArrayList<StageField>()
            fun text(i: Int = 0): String? = n.args.getOrNull(i)?.let { a -> try { PyEval.eval(a, sc).also { t -> if (t is String) SAID.findAll(t).forEach { m -> says += StageField(m.groupValues[1].substringAfterLast('.'), fill(t.substring(0, m.range.first).substringAfterLast('\n'), sc)) } }.let { fill(it as? String ?: PyEval.text(it), sc) } } catch (e: Unknown) { miss("text $a"); null } }
            fun inner() = labelled(list(n.children, LinkedHashMap(local), prefix, inside))
            fun textLook(): Map<String, Any?> {
                val st = (n.props["text_style"]?.let { PyEval.evalOrNull(it, sc) } as? String) ?: "${p["~style"]}_text"
                val t = LinkedHashMap(look(st, sc))
                if (selected) t["selected_color"]?.let { t["color"] = it }
                n.props.forEach { (k, v) -> if (k.startsWith("text_") && k != "text_style") set(t, k.removePrefix("text_"), v, sc) }
                return t
            }
            return when (n.kind) {
                "text" -> text()?.let { El("text", p, text = it, says = says) }
                "label" -> text()?.let { El("window", p, listOf(El("text", textLook(), text = it))) }
                "textbutton" -> El("button", p, listOf(El("text", textLook(), text = text() ?: return null)), acts = acts)
                "add" -> {
                    val d = try { PyEval.disp(PyEval.eval(n.args.firstOrNull() ?: return null, sc)) } catch (e: Unknown) { miss("add ${n.args[0]}"); return null }
                    El("image", p, disp = filled(d, sc))
                }
                "imagebutton" -> {
                    val auto = n.props["auto"]?.let { PyEval.evalOrNull(it, sc) as? String }?.replace("%s", if (selected) "selected_idle" else "idle")
                    val d = (if (selected) n.props["selected_idle"] else null) ?: n.props["idle"]
                    val pic = try { if (d != null) PyEval.disp(PyEval.eval(d, sc)) else Disp.Pic(auto ?: return null) } catch (e: Unknown) { return null }
                    El("button", p, listOf(El("image", emptyMap(), disp = filled(pic, sc))), acts = acts)
                }
                "input" -> {
                    val v = variable(PyEval.evalOrNull(n.props["value"], sc) as? Act) ?: if ("value" in n.props) return null else ""
                    El("input", p, text = (if (v.isEmpty()) words[""] else try { PyEval.text(sc.get(v)).takeIf { it != "None" } } catch (e: Unknown) { words[v] }).orEmpty(), field = StageField(v, ""))
                }
                "null" -> El("null", p)
                "grid" -> El("grid", p + ("cols" to PyEval.evalOrNull(n.args.getOrNull(0), sc)), inner())
                "vpgrid" -> El("viewport", p, listOf(El("grid", mapOf("cols" to (p["cols"] ?: 1L), "spacing" to p["spacing"]), inner())))
                "button" -> El("button", p, inner(), acts = acts)
                else -> El(n.kind, p, inner())
            }
        }

        private fun filled(d: Disp, sc: Scope): Disp = when (d) {
            is Disp.Pic -> d.copy(name = fill(d.name.replace("[prefix_]", "idle_"), sc)); is Disp.Changed -> d.copy(child = filled(d.child, sc))
            is Disp.Stack -> d.copy(parts = d.parts.map { Triple(it.first, it.second, filled(it.third, sc)) }); else -> d
        }

        /** Gives a field the text that stands before it in the same row. */
        private fun labelled(l: List<El>): List<El> = l.mapIndexed { i, e ->
            fun tell(x: El, before: String): El = if (x.field != null) (if (x.field.label.isEmpty() && before.isNotBlank()) El(x.kind, x.p, x.kids, x.text, x.disp, x.acts, StageField(x.field.name, before), x.pad) else x)
                else if (x.kids.size == 1 && x.kind != "text") El(x.kind, x.p, listOf(tell(x.kids[0], before)), x.text, x.disp, x.acts, x.field, x.pad) else x
            tell(e, l.subList(0, i).lastOrNull { it.kind == "text" }?.text.orEmpty())
        }

        private fun actions(src: String?, sc: Scope): List<Act> {
            fun flat(v: Any?): List<Act> = when (v) { is Act -> if (v.name == "If") flat(if (PyEval.truth(v.args.getOrNull(0))) v.args.getOrNull(1) ?: v.kw["true"] else v.args.getOrNull(2) ?: v.kw["false"]) else listOf(v); is List<*> -> v.flatMap(::flat); else -> emptyList() }
            return flat(PyEval.evalOrNull(src, sc))
        }

        private fun isSet(a: Act): Boolean? = when (a.name) {
            "SetScreenVariable", "SetLocalVariable", "SetVariable" -> (a.args.getOrNull(0) as? String)?.let { n -> val v = a.args.getOrNull(1); try { scope(emptyMap()).get(n).let { it == v || it is Number && v is Number && PyEval.num(it) == PyEval.num(v) } } catch (e: Unknown) { false } }
            else -> null
        }
    }

    private fun Scope.plus(@Suppress("UNUSED_PARAMETER") s: String) = this

    /** Screen variables handed to the game when the player confirms: `SetVariable("mc_name", typed)`. */
    private var passedOn: Map<String, String> = emptyMap()

    private fun passed(n: SNode, out: MutableMap<String, String>) {
        n.props["action"]?.let { a -> Regex("""Set(?:Variable|Field)\(\s*(?:\w+\s*,\s*)?["']([\w.]+)["']\s*,\s*([A-Za-z_]\w*)\s*(?:\.strip\(\))?\s*\)""").findAll(a).forEach { out.putIfAbsent(it.groupValues[2], it.groupValues[1]) } }
        n.children.forEach { passed(it, out) }; n.branches.forEach { passed(it.second, out) }
    }

    /** What [screen] shows in [state]; the state returned also holds the screen's own starting values. */
    fun show(screen: String, state: StageState = StageState(), args: Map<String, Any?> = emptyMap()): Pair<El, StageState>? {
        val s = book.screens[screen] ?: return null
        passedOn = HashMap<String, String>().also { passed(s.body, it) }
        val a = HashMap<String, Any?>()
        s.params.forEach { (k, d) -> if (d != null) a[k] = PyEval.evalOrNull(d) { n -> global(n, state) } }
        val run = Run(state, a + args)
        val prefix = (s.body.props["style_prefix"] ?: s.body.props["style_group"])?.let { PyEval.evalOrNull(it, run.scope(emptyMap())) as? String }
        val kids = run.list(s.body.children, HashMap(), prefix, null)
        return El("fixed", emptyMap(), kids) to StageState(run.made + state.screen, state.store)
    }

    /** The screen a button opens, and what the button changes before that. */
    fun next(screen: String, acts: List<Act>, st: StageState): Pair<String, StageState>? {
        val to = acts.lastOrNull { it.name == "Show" || it.name == "ShowTransient" }?.args?.getOrNull(0) as? String ?: return null
        return if (to == screen || to !in book.screens) null else to to StageState(emptyMap(), (press(acts, st) ?: st).store)
    }

    /** The words that can be typed on the screen a button opens ("Edit"). */
    fun opens(screen: String, acts: List<Act>, st: StageState): List<String> {
        val (to, s) = next(screen, acts, st) ?: return emptyList()
        val (el, _) = show(to, s) ?: return emptyList()
        val out = ArrayList<String>()
        fun walk(e: El) { e.field?.let { if (it.name.isNotEmpty()) out += it.name }; e.kids.forEach(::walk) }
        walk(el); return out
    }

    /** Everything on a screen that lets the player set a word: fields, buttons that give one, and words with a button that opens their field. */
    fun fields(screen: String, el: El, st: StageState): List<StageField> {
        val out = LinkedHashMap<String, StageField>(); val open = HashSet<String>()
        fun buttons(e: El) { if (e.acts.isNotEmpty()) open += opens(screen, e.acts, st); e.kids.forEach(::buttons) }
        buttons(el)
        fun walk(e: El) {
            e.field?.let { out.putIfAbsent(it.name, it) }
            e.says.forEach { if (it.name in open) out.putIfAbsent(it.name, it) }
            if (e.field == null) e.acts.filter { it.name == "SetVariable" && it.args.getOrNull(1) is String }.forEach { a -> (a.args[0] as? String)?.substringAfterLast('.')?.let { n -> if (n in words || n in known || n in book.vars) out.putIfAbsent(n, StageField(n, "")) } }
            e.kids.forEach(::walk)
        }
        walk(el); return out.values.toList()
    }

    /** The text a variable starts with, when it is a text. */
    fun text(name: String): String? = try { global(name, StageState()) as? String } catch (e: Unknown) { null }

    /** What pressing a button changes; null when it closes the screen or does something else. */
    fun press(acts: List<Act>, st: StageState): StageState? {
        var s = st; var did = false
        fun value(n: String): Any? = if (n in s.screen) s.screen[n] else try { global(n, s) } catch (e: Unknown) { null }
        for (a in acts) {
            val n = a.args.getOrNull(0) as? String
            when (a.name) {
                "SetScreenVariable", "SetLocalVariable" -> if (n != null && a.args.getOrNull(1) != PyEval.UNKNOWN) { s = s.copy(screen = s.screen + (n to a.args.getOrNull(1))); did = true }
                "ToggleScreenVariable", "ToggleLocalVariable" -> if (n != null) { s = s.copy(screen = s.screen + (n to toggled(a, 1, value(n)))); did = true }
                "SetVariable" -> if (n != null && a.args.getOrNull(1) != PyEval.UNKNOWN) { s = s.copy(store = s.store + (n to a.args.getOrNull(1))); did = true }
                "ToggleVariable" -> if (n != null) { s = s.copy(store = s.store + (n to toggled(a, 1, value(n)))); did = true }
                "SetField", "ToggleField" -> {
                    val o = (a.args.getOrNull(0) as? PyEval.UNKNOWN_OBJ)?.name ?: continue; val f = a.args.getOrNull(1) as? String ?: continue
                    val key = if (o == "store") f else "$o.$f"
                    s = s.copy(store = s.store + (key to if (a.name == "SetField") a.args.getOrNull(2) else toggled(a, 2, value(key)))); did = true
                }
            }
        }
        return if (did) s else null
    }
    private fun toggled(a: Act, at: Int, now: Any?): Any? = if (a.args.size > at + 1) (if (now == a.args[at]) a.args[at + 1] else a.args[at]) else !PyEval.truth(now)

    /** One state of a screen with the fields it shows. */
    class Page(val screen: String, val state: StageState, val fields: List<StageField>)

    /**
     * The states of a screen where the player can type, found by pressing its buttons one after the
     * other: a game may hide the fields behind "Continue" or behind a tab per person.
     */
    fun pages(screen: String): List<Page> {
        val out = ArrayList<Page>(); val seen = HashSet<StageState>(); val had = HashSet<List<String>>()
        val queue = ArrayDeque<StageState>().apply { add(StageState()) }
        var tries = 0
        while (queue.isNotEmpty() && tries++ < 150) {
            val (el, st) = show(screen, queue.removeFirst()) ?: return out
            if (!seen.add(st)) continue
            val fields = fields(screen, el, st); val buttons = ArrayList<List<Act>>()
            fun walk(e: El) { if (e.acts.isNotEmpty() && e.field == null) buttons += e.acts; e.kids.forEach(::walk) }
            walk(el)
            if (fields.isNotEmpty() && had.add(fields.map { it.name })) out += Page(screen, st, fields)
            buttons.mapNotNull { press(it, st) }.filter { it.store == st.store }.forEach { if (it !in seen) queue += it }
        }
        return out
    }

    // ---- where things stand ----------------------------------------------------------------------

    private class Laid(val w: Double, val h: Double, val items: List<Placed>)

    /** Everything on the screen at its place, back to front. */
    fun place(root: El, sizer: TextSizer): List<Placed> = lay(root, book.width.toDouble(), book.height.toDouble(), sizer, 0).items

    private fun n(v: Any?, of: Double): Double? = when (v) { is Long -> v.toDouble(); is Double -> if (Math.abs(v) <= 1.0) v * of else v; is Int -> v.toDouble(); else -> null }
    private fun px(v: Any?): Double = when (v) { is Number -> v.toDouble(); else -> 0.0 }

    private fun put(l: Laid, p: Map<String, Any?>, w: Double, h: Double): Laid {
        val x = (n(p["xpos"], w) ?: 0.0) - (n(p["xanchor"], l.w) ?: 0.0) + px(p["xoffset"])
        val y = (n(p["ypos"], h) ?: 0.0) - (n(p["yanchor"], l.h) ?: 0.0) + px(p["yoffset"])
        return if (x == 0.0 && y == 0.0) l else Laid(l.w, l.h, l.items.map { it.moved(x, y) })
    }

    private fun lay(e: El, availW: Double, availH: Double, t: TextSizer, d: Int): Laid {
        if (d > 60) return Laid(0.0, 0.0, emptyList())
        val p = e.p
        val ml = px(p["left_margin"]); val mt = px(p["top_margin"]); val mr = px(p["right_margin"]); val mb = px(p["bottom_margin"])
        val setW = n(p["xsize"], availW); val setH = n(p["ysize"], availH)
        val maxW = setW ?: minOf(availW, n(p["xmaximum"], availW) ?: availW); val maxH = setH ?: minOf(availH, n(p["ymaximum"], availH) ?: availH)
        fun size(w: Double, h: Double) = maxOf(setW ?: if (p["xfill"] == true) maxW else w, n(p["xminimum"], availW) ?: 0.0) to maxOf(setH ?: if (p["yfill"] == true) maxH else h, n(p["yminimum"], availH) ?: 0.0)
        val alpha = (p["alpha"] as? Number)?.toDouble() ?: 1.0
        val laid = when (e.kind) {
            "text", "input" -> {
                val shown = if (e.kind == "input") e.text.ifEmpty { " " } else e.text
                // a text is as wide as its words: `xsize` only says where its lines break
                val (w, h) = t.size(shown, p, maxW)
                Laid(w, h, listOf(Placed(e, 0.0, 0.0, w, h, text = shown)))
            }
            "null" -> Laid(setW ?: 0.0, setH ?: 0.0, emptyList())
            "image" -> image(e, e.disp ?: Disp.Empty, p, setW, setH, availW, availH, 0)
            "vbox" -> {
                val gap = px(p["spacing"]); val rows = ArrayList<Laid>(); var y = 0.0
                for ((i, k) in e.kids.withIndex()) { val l = lay(k, maxW, maxOf(0.0, maxH - y), t, d + 1); rows += l; y += l.h + if (i == 0 && p["first_spacing"] != null) px(p["first_spacing"]) else gap }
                val (w, h) = size(rows.maxOfOrNull { it.w } ?: 0.0, maxOf(0.0, y - gap))
                y = 0.0
                Laid(w, h, rows.flatMapIndexed { i, l -> val at = put(l, e.kids[i].p, w, l.h).items.map { it.moved(0.0, y) }; y += l.h + if (i == 0 && p["first_spacing"] != null) px(p["first_spacing"]) else gap; at })
            }
            "hbox" -> {
                val gap = px(p["spacing"]); val wrap = p["box_wrap"] == true
                val lines = arrayListOf(ArrayList<Pair<El, Laid>>()); var x = 0.0
                for (k in e.kids) {
                    var l = lay(k, if (wrap) maxW else maxOf(0.0, maxW - x), maxH, t, d + 1)
                    if (wrap && x > 0 && x + l.w > maxW) { lines += ArrayList<Pair<El, Laid>>(); x = 0.0; l = lay(k, maxW, maxH, t, d + 1) }
                    lines.last() += k to l; x += l.w + gap
                }
                val out = ArrayList<Placed>(); var y = 0.0; var wide = 0.0
                for (ln in lines) {
                    val tall = ln.maxOfOrNull { it.second.h } ?: 0.0; x = 0.0
                    for ((k, l) in ln) { out += put(l, k.p, l.w, tall).items.map { it.moved(x, y) }; x += l.w + gap }
                    wide = maxOf(wide, x - gap); y += tall + px(p["box_wrap_spacing"])
                }
                val (w, h) = size(maxOf(0.0, wide), y); Laid(w, h, out)
            }
            "grid" -> {
                val cols = (p["cols"] as? Number)?.toInt()?.coerceIn(1, 50) ?: 1
                val gx = px(p["xspacing"] ?: p["spacing"]); val gy = px(p["yspacing"] ?: p["spacing"])
                val cells = e.kids.map { lay(it, maxW, maxH, t, d + 1) }
                val cw = cells.maxOfOrNull { it.w } ?: 0.0; val ch = cells.maxOfOrNull { it.h } ?: 0.0
                val rows = (cells.size + cols - 1) / cols
                Laid(cols * cw + (cols - 1) * gx, rows * ch + maxOf(0, rows - 1) * gy, cells.flatMapIndexed { i, l -> put(l, e.kids[i].p, cw, ch).items.map { it.moved((i % cols) * (cw + gx), (i / cols) * (ch + gy)) } })
            }
            "window", "frame", "button" -> {
                val pl = px(p["left_padding"]); val pt = px(p["top_padding"]); val pr = px(p["right_padding"]); val pb = px(p["bottom_padding"])
                val iw = maxOf(0.0, maxW - ml - mr - pl - pr); val ih = maxOf(0.0, maxH - mt - mb - pt - pb)
                val kids = e.kids.map { lay(it, iw, ih, t, d + 1) }
                val (w, h) = size((kids.maxOfOrNull { it.w } ?: 0.0) + pl + pr + ml + mr, (kids.maxOfOrNull { it.h } ?: 0.0) + pt + pb + mt + mb)
                val bg = p["background"]?.let { b -> runCatching { PyEval.disp(b) }.getOrNull() }?.let { image(e, it, emptyMap(), w - ml - mr, h - mt - mb, w, h, 0) }?.items.orEmpty().map { it.moved(ml, mt) }
                val inner = kids.flatMapIndexed { i, l -> put(l, e.kids[i].p, w - ml - mr - pl - pr, h - mt - mb - pt - pb).items.map { it.moved(ml + pl, mt + pt) } }
                val hit = if (e.acts.isNotEmpty() || e.field != null) listOf(Placed(e, 0.0, 0.0, w, h)) else emptyList()
                Laid(w, h, bg + inner + hit)
            }
            else -> { // fixed, viewport, side, transform and the screen itself
                val kids = e.kids.map { lay(it, maxW, if (e.kind == "viewport") 100_000.0 else maxH, t, d + 1) }
                val fit = p["xfit"] == true || p["fit_first"] == true || e.kind == "side" || e.kind == "transform"
                val w = setW ?: if (fit) kids.maxOfOrNull { it.w } ?: 0.0 else maxW; val h = setH ?: if (fit || p["yfit"] == true) kids.maxOfOrNull { it.h } ?: 0.0 else maxH
                val inside = kids.flatMapIndexed { i, l -> put(l, e.kids[i].p, w, h).items }
                Laid(w, h, if (e.kind == "viewport") inside.map { it.moved(0.0, 0.0, 1.0, listOf(0.0, 0.0, w, h)) } else inside)
            }
        }
        val faded = if (alpha < 1.0) Laid(laid.w, laid.h, laid.items.map { it.moved(0.0, 0.0, alpha) }) else laid
        return if (d == 0) put(faded, p, availW, availH) else faded
    }

    private fun image(e: El, disp: Disp, p: Map<String, Any?>, setW: Double?, setH: Double?, availW: Double, availH: Double, d: Int): Laid {
        if (d > 8) return Laid(0.0, 0.0, emptyList())
        val zoom = (p["zoom"] as? Number)?.toDouble() ?: 1.0
        val zx = zoom * ((p["xzoom"] as? Number)?.toDouble()?.let(Math::abs) ?: 1.0); val zy = zoom * ((p["yzoom"] as? Number)?.toDouble()?.let(Math::abs) ?: 1.0)
        val turn = (p["rotate"] as? Number)?.toDouble() ?: 0.0
        fun one(w: Double, h: Double, make: (Double, Double, Double, Double) -> Placed): Laid {
            if (turn == 0.0) return Laid(w, h, listOf(make(0.0, 0.0, w, h)))
            val s = Math.hypot(w, h) // the engine makes a turned picture as big as its diagonal
            return Laid(s, s, listOf(make((s - w) / 2, (s - h) / 2, w, h)))
        }
        return when (disp) {
            Disp.Empty -> Laid(setW ?: 0.0, setH ?: 0.0, emptyList())
            is Disp.Solid -> one((setW ?: availW) * zx, (setH ?: availH) * zy) { x, y, w, h -> Placed(e, x, y, w, h, solid = disp.color, rotate = turn) }
            is Disp.Pic -> {
                val f = (listOf(disp.name) + disp.others).firstNotNullOfOrNull { find(it.replace("[prefix_]", "idle_")) }
                if (f == null) {
                    val src = book.images[disp.name] ?: run { miss("picture ${disp.name} isn't among the game's files"); null } ?: return Laid(setW ?: 0.0, setH ?: 0.0, emptyList())
                    val v = try { PyEval.disp(PyEval.eval(src) { n -> global(n, StageState()) }) } catch (u: Unknown) { return Laid(setW ?: 0.0, setH ?: 0.0, emptyList()) }
                    return if (v == disp) Laid(0.0, 0.0, emptyList()) else image(e, v, p, setW, setH, availW, availH, d + 1)
                }
                val w = disp.w?.toDouble() ?: f.w.toDouble(); val h = disp.h?.toDouble() ?: f.h.toDouble()
                val (sw, sh) = when { // `xysize` stretches unless `fit` says otherwise
                    setW != null && setH != null -> when (p["fit"]) { "contain" -> minOf(setW / w, setH / h).let { w * it to h * it }; "cover" -> maxOf(setW / w, setH / h).let { w * it to h * it }; else -> setW to setH }
                    setW != null -> setW to h; setH != null -> w to setH; else -> w to h
                }
                one(sw * zx, sh * zy) { x, y, a, b -> Placed(e, x, y, a, b, picture = f, rotate = turn) }
            }
            is Disp.Frame -> {
                val w = setW ?: availW; val h = setH ?: availH
                val inner = image(e, disp.pic, emptyMap(), w, h, w, h, d + 1)
                Laid(w, h, inner.items.map { Placed(e, it.x, it.y, it.w, it.h, it.picture, it.solid, disp, null, it.rotate, it.alpha) })
            }
            is Disp.Changed -> {
                val q = p + disp.props.filterKeys { it !in p }
                fun s(k: String) = q[k] ?: (disp.props[if (k == "xsize") "size" else "ysize_"] as? List<*>)?.getOrNull(0) ?: (disp.props["xysize"] as? List<*>)?.getOrNull(if (k == "xsize") 0 else 1) ?: if (k == "ysize") (disp.props["size"] as? List<*>)?.getOrNull(1) else null
                image(e, disp.child, q, setW ?: n(s("xsize"), availW), setH ?: n(s("ysize"), availH), availW, availH, d + 1)
            }
            is Disp.Stack -> {
                val parts = disp.parts.flatMap { (x, y, c) -> image(e, c, emptyMap(), null, null, disp.w.toDouble(), disp.h.toDouble(), d + 1).items.map { it.moved(px(x), px(y)) } }
                val kx = (setW ?: (disp.w * zx)) / disp.w.coerceAtLeast(1); val ky = (setH ?: (disp.h * zy)) / disp.h.coerceAtLeast(1)
                Laid(disp.w * kx, disp.h * ky, parts.map { Placed(e, it.x * kx, it.y * ky, it.w * kx, it.h * ky, it.picture, it.solid, it.frame, it.text, it.rotate, it.alpha) })
            }
        }
    }

    private companion object {
        /** Not a matter of looks. */
        val OWN = setOf("style", "style_prefix", "style_group", "style_suffix", "at", "action", "clicked", "hovered", "unhovered", "id", "value", "auto", "idle", "hover", "selected", "selected_idle", "selected_hover", "insensitive", "sensitive", "default", "length", "allow", "exclude", "text_style", "changed", "focus", "tooltip", "alt", "keysym", "modal", "zorder", "tag", "layer")
        val ADD = setOf("xoffset", "yoffset")
        val SAID = Regex("""\[([A-Za-z_][\w.]*)(?:![a-z]+)?\]""")
        val LOOKS = listOf("outlines", "bold", "italic", "underline", "line_spacing", "kerning")
        /** The engine's own styles whose parent isn't what the name's end says. */
        val BUILT = mapOf("text" to "default", "vbox" to "default", "hbox" to "default", "fixed" to "default", "grid" to "default", "window" to "default", "frame" to "default", "button" to "default", "input" to "default",
            "button_text" to "default", "label" to "window", "label_text" to "default", "viewport" to "default", "vpgrid" to "default", "null" to "default", "image" to "default", "add" to "default", "side" to "default", "transform" to "default", "image_button" to "default")
        val STOCK = mapOf("center" to mapOf("xpos" to 0.5, "xanchor" to 0.5, "ypos" to 1.0, "yanchor" to 1.0), "truecenter" to mapOf("xpos" to 0.5, "xanchor" to 0.5, "ypos" to 0.5, "yanchor" to 0.5),
            "left" to mapOf("xpos" to 0.0, "xanchor" to 0.0, "ypos" to 1.0, "yanchor" to 1.0), "right" to mapOf("xpos" to 1.0, "xanchor" to 1.0, "ypos" to 1.0, "yanchor" to 1.0), "topleft" to emptyMap(), "topright" to mapOf("xpos" to 1.0, "xanchor" to 1.0))
    }
}
