package com.storyanalyser.parser.renpy.screen

import com.storyanalyser.parser.renpy.rpy.PyTokenizer
import com.storyanalyser.parser.renpy.rpy.TokType
import com.storyanalyser.parser.renpy.rpy.Token

/** Something the evaluator can't work out without running the game. The caller leaves that part out. */
class Unknown(what: String) : RuntimeException(what, null, false, false)

/** `SetScreenVariable("page", 2)` and the like: only noted, never run. */
data class Act(val name: String, val args: List<Any?>, val kw: Map<String, Any?> = emptyMap())

/** What can be drawn. */
sealed interface Disp {
    data class Solid(val color: Long) : Disp
    /** A file or the name of an image. */
    data class Pic(val name: String, val w: Int? = null, val h: Int? = null, /** Used when the first isn't there. */ val others: List<String> = emptyList()) : Disp
    /** A picture whose borders keep their size when it is stretched. */
    data class Frame(val pic: Disp, val left: Int, val top: Int, val right: Int, val bottom: Int) : Disp
    data class Changed(val child: Disp, val props: Map<String, Any?>) : Disp
    data class Stack(val w: Int, val h: Int, val parts: List<Triple<Any?, Any?, Disp>>) : Disp
    data object Empty : Disp
}

/** Borders(l, t, r, b). */
data class Borders(val l: Any?, val t: Any?, val r: Any?, val b: Any?) { val padding get() = listOf(l, t, r, b) }

/** Names an expression can see. [get] throws [Unknown] for a name it doesn't have. */
fun interface Scope { fun get(name: String): Any? }

/**
 * Works out the simple Python found in screens (comparisons, lists, `%` texts, `enumerate`...).
 * It only computes on inert values: it has no way to call code of the game, open files or loop forever.
 */
object PyEval {
    internal sealed interface Ex
    private class Lit(val v: Any?) : Ex
    private class FStr(val s: String) : Ex
    private class Nam(val n: String) : Ex
    private class Seq(val items: List<Ex>) : Ex
    private class Dic(val items: List<Pair<Ex, Ex>>) : Ex
    private class Attr(val o: Ex, val n: String) : Ex
    private class Idx(val o: Ex, val i: Ex) : Ex
    private class Slice(val o: Ex, val a: Ex?, val b: Ex?) : Ex
    private class Call(val f: Ex, val args: List<Ex>, val kw: List<Pair<String, Ex>>) : Ex
    private class Un(val op: String, val x: Ex) : Ex
    private class Bin(val op: String, val a: Ex, val b: Ex) : Ex
    private class Cmp(val first: Ex, val rest: List<Pair<String, Ex>>) : Ex
    private class Tern(val c: Ex, val a: Ex, val b: Ex) : Ex
    private class Comp(val out: Ex, val names: List<String>, val src: Ex, val cond: Ex?) : Ex

    private val cache = java.util.concurrent.ConcurrentHashMap<String, Any>()
    private const val MAX_ITEMS = 2000

    fun eval(src: String, scope: Scope): Any? {
        if (cache.size > 20_000) cache.clear()
        val ex = cache.getOrPut(src) { runCatching { Parser(src).whole() }.getOrElse { it } }
        if (ex !is Ex) throw Unknown(src)
        return try { run(ex, scope, 0) } catch (e: Unknown) { throw e } catch (e: RuntimeException) { throw Unknown(src) }
    }

    fun evalOrNull(src: String?, scope: Scope): Any? = if (src == null) null else try { eval(src, scope) } catch (e: Unknown) { null }

    /** `a = 1`, `a, b = x`, `a += 1`: what the names become. Other statements do nothing. */
    fun assign(src: String, scope: Scope): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        val sc = Scope { n -> if (n in out) out[n] else scope.get(n) }
        for (l in com.storyanalyser.parser.renpy.rpy.RpyLexer.logicalLines(src)) {
            if (l.indent > 0) continue
            val m = ASSIGN.matchEntire(l.text) ?: continue
            val names = m.groupValues[1].trim('(', ')', ' ').split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val v = try { eval(if (m.groupValues[2].isEmpty()) m.groupValues[3] else "${m.groupValues[1]} ${m.groupValues[2]} (${m.groupValues[3]})", sc) } catch (e: Unknown) { continue }
            if (names.size == 1 && ',' !in m.groupValues[1]) out[names[0]] = v else (v as? List<*>)?.let { vs -> names.forEachIndexed { i, n -> if (i < vs.size) out[n] = vs[i] } }
        }
        return out
    }
    private val ASSIGN = Regex("""(\(?[A-Za-z_][\w.]*(?:\s*,\s*[A-Za-z_][\w.]*)*\s*,?\)?)\s*([-+*/]?)=(?!=)\s*(.+)""", RegexOption.DOT_MATCHES_ALL)

    // ---- parsing ---------------------------------------------------------------------------------

    private class Parser(private val src: String) {
        private val t: List<Token> = PyTokenizer.tokenize(src)
        private var p = 0
        private fun op(o: String) = p < t.size && t[p].isOp(o)
        private fun name(n: String) = p < t.size && t[p].isName(n)
        private fun eat(o: String) { if (!op(o)) throw Unknown(src); p++ }

        fun whole(): Ex { if (t.isEmpty()) throw Unknown(src); val e = tuple(); if (p < t.size) throw Unknown(src); return e }

        private fun tuple(): Ex {
            val first = tern()
            if (!op(",")) return first
            val l = arrayListOf(first)
            while (op(",")) { p++; if (p >= t.size || t[p].type == TokType.OP && t[p].text in ")]}") break; l += tern() }
            return Seq(l)
        }
        private fun tern(): Ex {
            if (name("lambda")) throw Unknown(src)
            val a = or()
            if (!name("if")) return a
            p++; val c = or(); if (!name("else")) throw Unknown(src); p++
            return Tern(c, a, tern())
        }
        private fun or(): Ex { var a = and(); while (name("or")) { p++; a = Bin("or", a, and()) }; return a }
        private fun and(): Ex { var a = not(); while (name("and")) { p++; a = Bin("and", a, not()) }; return a }
        private fun not(): Ex = if (name("not")) { p++; Un("not", not()) } else cmp()
        private fun cmp(): Ex {
            val a = arith()
            val rest = ArrayList<Pair<String, Ex>>()
            while (p < t.size) {
                val o = when {
                    t[p].type == TokType.OP && t[p].text in CMP -> t[p].text
                    name("in") -> "in"
                    name("is") -> if (p + 1 < t.size && t[p + 1].isName("not")) { p++; "!=" } else "=="
                    name("not") && p + 1 < t.size && t[p + 1].isName("in") -> { p++; "not in" }
                    else -> break
                }
                p++; rest += o to arith()
            }
            return if (rest.isEmpty()) a else Cmp(a, rest)
        }
        private fun arith(): Ex { var a = term(); while (op("+") || op("-")) { val o = t[p++].text; a = Bin(o, a, term()) }; return a }
        private fun term(): Ex { var a = unary(); while (op("*") || op("/") || op("//") || op("%")) { val o = t[p++].text; a = Bin(o, a, unary()) }; return a }
        private fun unary(): Ex = if (op("-") || op("+")) Un(t[p++].text, unary()) else { val a = trail(); if (op("**")) { p++; Bin("**", a, unary()) } else a }

        private fun trail(): Ex {
            var e = atom()
            while (p < t.size) {
                e = when {
                    op(".") -> { p++; Attr(e, t[p++].text) }
                    op("(") -> { p++; call(e) }
                    op("[") -> {
                        p++
                        val a = if (op(":")) null else tern()
                        if (op(":")) { p++; val b = if (op("]")) null else tern(); eat("]"); Slice(e, a, b) } else { eat("]"); Idx(e, a!!) }
                    }
                    else -> return e
                }
            }
            return e
        }
        private fun call(f: Ex): Ex {
            val args = ArrayList<Ex>(); val kw = ArrayList<Pair<String, Ex>>()
            while (!op(")")) {
                if (p >= t.size || op("*") || op("**")) throw Unknown(src)
                if (t[p].type == TokType.NAME && p + 1 < t.size && t[p + 1].isOp("=")) { val n = t[p].text; p += 2; kw += n to tern() } else args += tern()
                if (op(",")) p++ else if (!op(")")) throw Unknown(src)
            }
            p++
            return Call(f, args, kw)
        }
        private fun atom(): Ex {
            if (p >= t.size) throw Unknown(src)
            val k = t[p++]
            return when (k.type) {
                TokType.NUMBER -> Lit(number(k.text))
                TokType.STRING -> {
                    val f = src.substring(k.start, k.end).takeWhile { it != '"' && it != '\'' && it != '`' }.contains('f', ignoreCase = true)
                    var s = k.value; var isF = f
                    while (p < t.size && t[p].type == TokType.STRING) { s += t[p].value; if (src[t[p].start].lowercaseChar() == 'f') isF = true; p++ }
                    if (isF) FStr(s) else Lit(s)
                }
                TokType.NAME -> when (k.text) { "True" -> Lit(true); "False" -> Lit(false); "None" -> Lit(null); else -> Nam(k.text) }
                else -> when (k.text) {
                    "(" -> { if (op(")")) { p++; Seq(emptyList()) } else { val e = tuple(); eat(")"); e } }
                    "[" -> list()
                    "{" -> dict()
                    else -> throw Unknown(src)
                }
            }
        }
        private fun list(): Ex {
            if (op("]")) { p++; return Seq(emptyList()) }
            val first = tern()
            if (name("for")) {
                p++
                val names = ArrayList<String>()
                while (!name("in")) { if (p >= t.size) throw Unknown(src); if (t[p].type == TokType.NAME) names += t[p].text; p++ }
                p++
                val from = or(); val cond = if (name("if")) { p++; or() } else null
                eat("]"); return Comp(first, names, from, cond)
            }
            val l = arrayListOf(first)
            while (op(",")) { p++; if (op("]")) break; l += tern() }
            eat("]"); return Seq(l)
        }
        private fun dict(): Ex {
            val l = ArrayList<Pair<Ex, Ex>>()
            while (!op("}")) { val k = tern(); eat(":"); l += k to tern(); if (op(",")) p++ else if (!op("}")) throw Unknown(src) }
            p++; return Dic(l)
        }
        private fun number(s: String): Any {
            val c = s.replace("_", "")
            return if (c.startsWith("0x", true)) c.substring(2).toLong(16) else c.toLongOrNull() ?: c.toDouble()
        }
        companion object { val CMP = setOf("==", "!=", "<", ">", "<=", ">=") }
    }

    // ---- values ----------------------------------------------------------------------------------

    fun truth(v: Any?): Boolean = when (v) {
        null -> false; is Boolean -> v; is Long -> v != 0L; is Double -> v != 0.0; is String -> v.isNotEmpty()
        is Collection<*> -> v.isNotEmpty(); is Map<*, *> -> v.isNotEmpty(); else -> true
    }
    /** `str(v)`. */
    fun text(v: Any?): String = when (v) {
        null -> "None"; true -> "True"; false -> "False"
        is Double -> if (v == Math.rint(v) && Math.abs(v) < 1e15) "%.1f".format(java.util.Locale.ROOT, v) else v.toString()
        is List<*> -> v.joinToString(", ", "[", "]") { if (it is String) "'$it'" else text(it) }
        else -> v.toString()
    }
    fun num(v: Any?): Double = when (v) { is Long -> v.toDouble(); is Double -> v; is Boolean -> if (v) 1.0 else 0.0; else -> throw Unknown("number") }
    private fun long(v: Any?): Long = when (v) { is Long -> v; is Double -> v.toLong(); is Boolean -> if (v) 1 else 0; is String -> v.trim().toLongOrNull() ?: throw Unknown("int"); else -> throw Unknown("int") }
    private fun items(v: Any?): List<Any?> = when (v) { is List<*> -> v; is Map<*, *> -> v.keys.toList(); is Set<*> -> v.toList(); is String -> v.map { it.toString() }; else -> throw Unknown("list") }
    private fun same(a: Any?, b: Any?) = if (a is Number && b is Number) num(a) == num(b) else a == b
    private fun compare(a: Any?, b: Any?): Int = if (a is String && b is String) a.compareTo(b) else num(a).compareTo(num(b))

    private fun dotted(e: Ex): String? = when (e) { is Nam -> e.n; is Attr -> dotted(e.o)?.let { "$it.${e.n}" }; else -> null }

    private fun run(e: Ex, s: Scope, d: Int): Any? {
        if (d > 60) throw Unknown("too deep")
        fun r(x: Ex) = run(x, s, d + 1)
        return when (e) {
            is Lit -> e.v
            is FStr -> Regex("""\{([^{}]+)\}""").replace(e.s) { m -> text(eval(m.groupValues[1].substringBefore('!').substringBefore(':'), s)) }
            is Nam -> s.get(e.n)
            is Seq -> e.items.map(::r)
            is Dic -> e.items.associateTo(LinkedHashMap()) { (k, v) -> r(k) to r(v) }
            is Tern -> if (truth(r(e.c))) r(e.a) else r(e.b)
            is Un -> when (e.op) { "not" -> !truth(r(e.x)); "-" -> when (val v = r(e.x)) { is Long -> -v; else -> -num(v) }; else -> r(e.x) }
            is Bin -> when (e.op) { "or" -> r(e.a).let { if (truth(it)) it else r(e.b) }; "and" -> r(e.a).let { if (!truth(it)) it else r(e.b) }; else -> math(e.op, r(e.a), r(e.b)) }
            is Cmp -> {
                var a = r(e.first)
                for ((o, x) in e.rest) {
                    val b = r(x)
                    val ok = when (o) {
                        "==" -> same(a, b); "!=" -> !same(a, b); "<" -> compare(a, b) < 0; ">" -> compare(a, b) > 0; "<=" -> compare(a, b) <= 0; ">=" -> compare(a, b) >= 0
                        else -> (if (b is String) b.contains(a as String) else items(b).any { same(it, a) }) == (o == "in")
                    }
                    if (!ok) return false
                    a = b
                }
                true
            }
            is Attr -> dotted(e)?.let { n -> try { return s.get(n.removePrefix("store.")) } catch (u: Unknown) { null } } ?: when (val o = r(e.o)) {
                is Borders -> if (e.n == "padding") o.padding else throw Unknown(e.n)
                is Map<*, *> -> if (e.n in o) o[e.n] else throw Unknown(e.n)
                else -> throw Unknown(e.n)
            }
            is Idx -> when (val o = r(e.o)) {
                is Map<*, *> -> { val k = r(e.i); if (o.containsKey(k)) o[k] else throw Unknown("key") }
                is List<*> -> { val i = long(r(e.i)).toInt(); o[if (i < 0) o.size + i else i] }
                is String -> { val i = long(r(e.i)).toInt(); o[if (i < 0) o.length + i else i].toString() }
                else -> throw Unknown("index")
            }
            is Slice -> {
                val o = r(e.o); val n = if (o is String) o.length else items(o).size
                fun at(x: Ex?, def: Int) = if (x == null) def else long(r(x)).toInt().let { if (it < 0) n + it else it }.coerceIn(0, n)
                val a = at(e.a, 0); val b = at(e.b, n).coerceAtLeast(a)
                if (o is String) o.substring(a, b) else items(o).subList(a, b)
            }
            is Comp -> items(r(e.src)).take(MAX_ITEMS).mapNotNull { v ->
                val own = if (e.names.size == 1) mapOf(e.names[0] to v) else e.names.zip(items(v)).toMap()
                val sc = Scope { n -> if (n in own) own[n] else s.get(n) }
                if (e.cond != null && !truth(run(e.cond, sc, d + 1))) null else arrayOf(run(e.out, sc, d + 1))
            }.map { it[0] }
            is Call -> call(e, s, d)
        }
    }

    private fun math(op: String, a: Any?, b: Any?): Any? {
        if (op == "%" && a is String) return percent(a, b)
        if (op == "+" && a is String && b is String) return if (a.length + b.length > 100_000) throw Unknown("long") else a + b
        if (op == "+" && a is List<*> && b is List<*>) return if (a.size + b.size > MAX_ITEMS) throw Unknown("long") else a + b
        if (op == "*" && a is String && b is Long) return a.repeat(b.coerceIn(0, 200).toInt())
        if (op == "+" && a is Disp) return a
        if (a is Long && b is Long) when (op) {
            "+" -> return a + b; "-" -> return a - b; "*" -> return a * b; "//" -> return Math.floorDiv(a, b); "%" -> return Math.floorMod(a, b)
        }
        val x = num(a); val y = num(b)
        return when (op) {
            "+" -> x + y; "-" -> x - y; "*" -> x * y; "/" -> if (y == 0.0) throw Unknown("/0") else x / y; "//" -> Math.floor(x / y); "%" -> x - y * Math.floor(x / y)
            "**" -> Math.pow(x, y).let { if (a is Long && b is Long && b >= 0 && it < 1e15) it.toLong() else it }
            else -> throw Unknown(op)
        }
    }

    private fun percent(f: String, v: Any?): String {
        val args = if (v is List<*>) v else listOf(v)
        var i = 0
        return Regex("""%(?:\((\w+)\))?([-+0 #]*\d*(?:\.\d+)?)([sdifr%])""").replace(f) { m ->
            if (m.groupValues[3] == "%") "%" else {
                val x = if (m.groupValues[1].isNotEmpty()) (v as Map<*, *>)[m.groupValues[1]] else args[i++]
                when (m.groupValues[3]) {
                    "d", "i" -> "%${m.groupValues[2]}d".format(java.util.Locale.ROOT, long(x))
                    "f" -> "%${m.groupValues[2]}f".format(java.util.Locale.ROOT, num(x))
                    else -> text(x)
                }
            }
        }
    }

    private fun call(e: Call, s: Scope, d: Int): Any? {
        val name = dotted(e.f)?.removePrefix("store.")
        val a by lazy { e.args.map { run(it, s, d + 1) } }
        val kw by lazy { e.kw.associate { (k, v) -> k to run(v, s, d + 1) } }
        when (name) {
            "getattr" -> { val o = e.args[0]; val key = run(e.args[1], s, d + 1) as String; val pre = dotted(o)?.let { if (it == "store") "" else "$it." } ?: throw Unknown("getattr")
                return try { s.get(pre + key) } catch (u: Unknown) { if (e.args.size > 2) run(e.args[2], s, d + 1) else throw u } }
            "hasattr" -> return try { s.get((dotted(e.args[0])?.let { if (it == "store") "" else "$it." } ?: "") + run(e.args[1], s, d + 1)); true } catch (u: Unknown) { false }
            "_", "__", "_p", "renpy.translate_string", "renpy.substitute" -> return a[0]
            "len" -> return a[0].let { if (it is String) it.length.toLong() else if (it is Map<*, *>) it.size.toLong() else items(it).size.toLong() }
            "range", "xrange" -> { val (x, y, z) = when (a.size) { 1 -> Triple(0L, long(a[0]), 1L); 2 -> Triple(long(a[0]), long(a[1]), 1L); else -> Triple(long(a[0]), long(a[1]), long(a[2])) }
                if (z == 0L) throw Unknown("range"); return (if (z > 0) x until y step z else x downTo y + 1 step -z).take(MAX_ITEMS).toList() }
            "enumerate" -> { val from = long(a.getOrNull(1) ?: kw["start"] ?: 0L); return items(a[0]).mapIndexed { i, v -> listOf(from + i, v) } }
            "zip" -> { val l = a.map(::items); return List(l.minOf { it.size }) { i -> l.map { it[i] } } }
            "min", "max" -> { val l = if (a.size == 1) items(a[0]) else a; return if (name == "min") l.minWithOrNull(::compare) else l.maxWithOrNull(::compare) }
            "sum" -> return items(a[0]).fold(0L as Any?) { x, y -> math("+", x, y) }
            "str", "unicode" -> return text(a[0])
            "int" -> return long(a[0]); "float" -> return if (a[0] is String) (a[0] as String).toDouble() else num(a[0])
            "bool" -> return truth(a[0])
            "round" -> return if (a.size > 1) num(a[0]) else Math.rint(num(a[0])).toLong()
            "abs" -> return a[0].let { if (it is Long) Math.abs(it) else Math.abs(num(it)) }
            "list", "tuple", "RevertableList" -> return if (a.isEmpty()) emptyList<Any?>() else items(a[0])
            "set" -> return if (a.isEmpty()) emptyList<Any?>() else items(a[0]).distinct()
            "dict" -> return if (a.isEmpty()) kw else a[0]
            "sorted" -> return items(a[0]).sortedWith(::compare); "reversed" -> return items(a[0]).reversed()
            "any" -> return items(a[0]).any(::truth); "all" -> return items(a[0]).all(::truth)
            "renpy.variant", "renpy.seen_label", "renpy.is_skipping", "renpy.in_rollback" -> return false
            "renpy.has_image", "renpy.loadable", "renpy.has_screen" -> return true
            "gui.scale" -> return long(a[0])
            // things that can be drawn
            "Solid" -> return Disp.Solid(Colors.of(a[0]) ?: throw Unknown("color"))
            "Color" -> return a.firstOrNull() ?: kw["color"] ?: throw Unknown("color")
            "Null" -> return Disp.Empty
            "Image", "im.Image", "renpy.displayable", "im.MatrixColor", "im.Flip", "im.Grayscale", "im.Blur", "im.Alpha" -> return disp(a[0])
            "im.Scale" -> return disp(a[0]).let { if (it is Disp.Pic) it.copy(w = long(a[1]).toInt(), h = long(a[2]).toInt()) else it }
            "im.FactorScale" -> return Disp.Changed(disp(a[0]), mapOf("zoom" to num(a[1])))
            "Transform", "At" -> return Disp.Changed(disp(a.firstOrNull() ?: kw["child"] ?: throw Unknown("child")), kw)
            "Crop", "im.Crop" -> return disp(a.last())
            "Borders" -> return Borders(a[0], a[1], a[2], a[3])
            "Frame" -> {
                val b = a.getOrNull(1)
                fun n(i: Int, k: String) = (a.getOrNull(i) ?: kw[k])?.let { long(it).toInt() }
                return if (b is Borders) Disp.Frame(disp(a[0]), long(b.l).toInt(), long(b.t).toInt(), long(b.r).toInt(), long(b.b).toInt())
                else { val l = n(1, "left") ?: n(1, "xborder") ?: 0; val t = n(2, "top") ?: n(2, "yborder") ?: l; Disp.Frame(disp(a[0]), l, t, n(3, "right") ?: l, n(4, "bottom") ?: t) }
            }
            "Composite", "LiveComposite" -> {
                val (w, h) = items(a[0]).map { long(it).toInt() }
                return Disp.Stack(w, h, a.drop(1).chunked(2).filter { it.size == 2 }.map { (at, x) -> Triple(items(at)[0], items(at)[1], disp(x)) })
            }
        }
        // methods of texts, lists and dicts
        if (e.f is Attr && name?.let { it.first().isUpperCase() } != true) {
            val o = try { run(e.f.o, s, d + 1) } catch (u: Unknown) { UNKNOWN }
            if (o is String) return when (e.f.n) {
                "upper" -> o.uppercase(); "lower" -> o.lowercase(); "strip" -> o.trim(); "title" -> o.split(' ').joinToString(" ") { it.lowercase().replaceFirstChar(Char::uppercase) }
                "capitalize" -> o.lowercase().replaceFirstChar(Char::uppercase); "replace" -> o.replace(a[0] as String, a[1] as String)
                "startswith" -> o.startsWith(a[0] as String); "endswith" -> o.endsWith(a[0] as String); "split" -> if (a.isEmpty()) o.split(' ') else o.split(a[0] as String)
                "join" -> items(a[0]).joinToString(o) { it as String }
                "format" -> { var i = 0; Regex("""\{(\w*)(?::[^}]*)?\}""").replace(o) { m -> val k = m.groupValues[1]; text(when { k.isEmpty() -> a[i++]; k.toIntOrNull() != null -> a[k.toInt()]; else -> kw.getValue(k) }) } }
                else -> throw Unknown(e.f.n)
            }
            if (o is Map<*, *>) return when (e.f.n) { "get" -> if (o.containsKey(a[0])) o[a[0]] else a.getOrNull(1); "items" -> o.entries.map { listOf(it.key, it.value) }; "keys" -> o.keys.toList(); "values" -> o.values.toList(); else -> throw Unknown(e.f.n) }
            if (o is List<*>) return when (e.f.n) { "index" -> o.indexOfFirst { same(it, a[0]) }.toLong(); "count" -> o.count { same(it, a[0]) }.toLong(); else -> throw Unknown(e.f.n) }
            throw Unknown(name ?: e.f.n)
        }
        // an action: kept as what it says, with the arguments that can be known
        val last = name?.substringAfterLast('.') ?: throw Unknown("call")
        if (!last.first().isUpperCase()) throw Unknown(name)
        fun arg(x: Ex): Any? = dotted(x)?.takeIf { it == "store" || it == "persistent" }?.let { UNKNOWN_OBJ(it) } ?: try { run(x, s, d + 1) } catch (u: Unknown) { UNKNOWN }
        return Act(last, e.args.map(::arg), e.kw.associate { (k, v) -> k to arg(v) })
    }

    /** An argument whose value isn't known. */
    data object UNKNOWN
    /** The `store` or `persistent` object itself. */
    data class UNKNOWN_OBJ(val name: String)

    fun disp(v: Any?): Disp = when (v) {
        is Disp -> v
        null -> Disp.Empty
        is String -> if (v.startsWith("#")) Disp.Solid(Colors.of(v) ?: throw Unknown("color")) else Disp.Pic(v)
        is List<*> -> disp(v.firstOrNull()).let { d -> if (d is Disp.Pic) d.copy(others = v.drop(1).filterIsInstance<String>()) else d }
        else -> throw Unknown("displayable")
    }
}

/** Colours as 0xAARRGGBB. */
object Colors {
    fun of(v: Any?): Long? = when (v) {
        is String -> v.trim().removePrefix("#").let { h ->
            val f = if (h.length == 3 || h.length == 4) h.map { "$it$it" }.joinToString("") else h
            if (!f.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) null
            else when (f.length) { 6 -> 0xFF000000L or f.toLong(16); 8 -> (f.substring(6).toLong(16) shl 24) or f.substring(0, 6).toLong(16); else -> null }
        }
        is List<*> -> v.map { (it as? Number)?.toLong()?.coerceIn(0, 255) ?: return null }.let { c -> if (c.size < 3) null else ((c.getOrNull(3) ?: 255L) shl 24) or (c[0] shl 16) or (c[1] shl 8) or c[2] }
        is Disp.Solid -> v.color
        else -> null
    }
}
