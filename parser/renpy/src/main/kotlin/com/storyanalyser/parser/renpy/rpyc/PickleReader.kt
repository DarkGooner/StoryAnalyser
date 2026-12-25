package com.storyanalyser.parser.renpy.rpyc

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.math.BigInteger

class PickleException(message: String) : IOException(message)

/**
 * Hooks that decide what GLOBAL/REDUCE/NEWOBJ/BUILD produce. The default never runs code;
 * it only builds inert [PyInstance]s (see [DefaultPickleFactory]).
 */
interface PickleObjectFactory {
    fun global(module: String, name: String): Any
    fun call(callable: Any?, args: PyTuple): Any?
    fun newObj(cls: Any?, args: PyTuple, kwargs: Map<*, *>?): Any?
    fun build(obj: Any?, state: Any?): Any?
}

/**
 * Safe, streaming Python unpickler (protocols 0–5).
 *
 * Reads sequentially from [input] (typically an `InflaterInputStream`), so the compressed data is
 * never fully buffered. Lengths are validated against [maxObjectBytes] so a corrupt or hostile file
 * cannot make us allocate gigabytes.
 */
class PickleReader(
    input: InputStream,
    private val factory: PickleObjectFactory = DefaultPickleFactory(),
    private val maxObjectBytes: Int = 64 * 1024 * 1024,
) {
    private val ins = if (input is java.io.BufferedInputStream) input else input.buffered(64 * 1024)
    private val stack = ArrayList<Any?>(256)
    private val marks = IntArrayStack()
    private val memo = HashMap<Long, Any?>()

    fun load(): Any? {
        while (true) {
            val op = ins.read()
            when (op) {
                -1 -> throw EOFException("Pickle ended without STOP")
                0x80 -> u8() // PROTO
                0x95 -> skipN(8) // FRAME
                '.'.code -> return if (stack.isEmpty()) null else pop() // STOP
                '('.code -> marks.push(stack.size)
                '0'.code -> pop()
                '1'.code -> popMark()
                '2'.code -> push(top())
                'N'.code -> push(null)
                0x88 -> push(true)
                0x89 -> push(false)
                'I'.code -> {
                    val s = readLine()
                    push(when (s) { "01" -> true; "00" -> false; else -> parseInt(s) })
                }
                'J'.code -> push(i32().toLong())
                'K'.code -> push(u8().toLong())
                'M'.code -> push((u8() or (u8() shl 8)).toLong())
                'L'.code -> push(parseInt(readLine().removeSuffix("L")))
                0x8a -> push(decodeLong(readN(u8())))
                0x8b -> push(decodeLong(readN(checkLen(i32().toLong()))))
                'F'.code -> push(readLine().toDoubleOrNull() ?: 0.0)
                'G'.code -> push(java.lang.Double.longBitsToDouble(readN(8).fold(0L) { a, b -> (a shl 8) or (b.toLong() and 0xFF) }))
                'S'.code -> push(PyBytes(unquotePy2(readLine())))
                'T'.code -> push(PyBytes(readN(checkLen(i32().toLong()))))
                'U'.code -> push(PyBytes(readN(u8())))
                'V'.code -> push(rawUnicodeEscape(readLine()))
                'X'.code -> push(String(readN(checkLen(u32())), Charsets.UTF_8))
                0x8c -> push(String(readN(u8()), Charsets.UTF_8))
                0x8d -> push(String(readN(checkLen(i64())), Charsets.UTF_8))
                'B'.code -> push(PyBytes(readN(checkLen(u32()))))
                'C'.code -> push(PyBytes(readN(u8())))
                0x8e, 0x96 -> push(PyBytes(readN(checkLen(i64()))))
                ']'.code -> push(ArrayList<Any?>())
                'a'.code -> { val v = pop(); append(top(), listOf(v)) }
                'e'.code -> { val items = popMark(); append(top(), items) }
                'l'.code -> push(ArrayList(popMark()))
                ')'.code -> push(PyTuple(emptyList()))
                't'.code -> push(PyTuple(popMark()))
                0x85 -> push(PyTuple(listOf(pop())))
                0x86 -> { val b = pop(); val a = pop(); push(PyTuple(listOf(a, b))) }
                0x87 -> { val c = pop(); val b = pop(); val a = pop(); push(PyTuple(listOf(a, b, c))) }
                '}'.code -> push(LinkedHashMap<Any?, Any?>())
                'd'.code -> push(pairsToMap(popMark(), LinkedHashMap()))
                's'.code -> { val v = pop(); val k = pop(); setItems(top(), listOf(k, v)) }
                'u'.code -> { val items = popMark(); setItems(top(), items) }
                0x8f -> push(LinkedHashSet<Any?>())
                0x90 -> { val items = popMark(); @Suppress("UNCHECKED_CAST") (top() as? MutableSet<Any?>)?.addAll(items) }
                0x91 -> push(LinkedHashSet(popMark()))
                'c'.code -> { val m = readLine(); val n = readLine(); push(factory.global(m, n)) }
                0x93 -> { val n = Py.str(pop()) ?: ""; val m = Py.str(pop()) ?: ""; push(factory.global(m, n)) }
                'R'.code -> {
                    val args = pop()
                    val fn = pop()
                    push(factory.call(fn, args as? PyTuple ?: PyTuple(Py.list(args))))
                }
                'b'.code -> { val state = pop(); val obj = pop(); push(factory.build(obj, state)) }
                'i'.code -> {
                    val m = readLine(); val n = readLine()
                    push(factory.newObj(factory.global(m, n), PyTuple(popMark()), null))
                }
                'o'.code -> {
                    val items = popMark()
                    if (items.isEmpty()) throw PickleException("OBJ without class")
                    push(factory.newObj(items[0], PyTuple(items.drop(1)), null))
                }
                0x81 -> {
                    val args = pop(); val cls = pop()
                    push(factory.newObj(cls, args as? PyTuple ?: PyTuple(Py.list(args)), null))
                }
                0x92 -> {
                    val kw = pop(); val args = pop(); val cls = pop()
                    push(factory.newObj(cls, args as? PyTuple ?: PyTuple(Py.list(args)), kw as? Map<*, *>))
                }
                'p'.code -> memo[readLine().toLong()] = top()
                'q'.code -> memo[u8().toLong()] = top()
                'r'.code -> memo[u32()] = top()
                0x94 -> memo[memo.size.toLong()] = top()
                'g'.code -> push(memoGet(readLine().toLong()))
                'h'.code -> push(memoGet(u8().toLong()))
                'j'.code -> push(memoGet(u32()))
                'P'.code -> push(PyPersistent(readLine()))
                'Q'.code -> push(PyPersistent(pop()))
                0x82 -> push(PyClass("copyreg.extension", u8().toString()))
                0x83 -> push(PyClass("copyreg.extension", (u8() or (u8() shl 8)).toString()))
                0x84 -> push(PyClass("copyreg.extension", i32().toString()))
                else -> throw PickleException("Unsupported pickle opcode 0x${op.toString(16)}")
            }
        }
    }

    // --- stack helpers --------------------------------------------------------------------------

    private fun push(v: Any?) { stack.add(v) }
    private fun pop(): Any? {
        if (stack.isEmpty()) throw PickleException("Stack underflow")
        return stack.removeAt(stack.size - 1)
    }
    private fun top(): Any? {
        if (stack.isEmpty()) throw PickleException("Stack underflow")
        return stack[stack.size - 1]
    }
    private fun popMark(): List<Any?> {
        if (marks.isEmpty()) throw PickleException("MARK missing")
        val m = marks.pop()
        if (m > stack.size) throw PickleException("Corrupt MARK")
        val sub = ArrayList(stack.subList(m, stack.size))
        while (stack.size > m) stack.removeAt(stack.size - 1)
        return sub
    }
    private fun memoGet(k: Long): Any? {
        if (!memo.containsKey(k)) throw PickleException("Memo key $k missing")
        return memo[k]
    }

    @Suppress("UNCHECKED_CAST")
    private fun append(target: Any?, items: List<Any?>) {
        when (target) {
            is MutableList<*> -> (target as MutableList<Any?>).addAll(items)
            is MutableSet<*> -> (target as MutableSet<Any?>).addAll(items)
            is PyInstance -> (target.listItems ?: ArrayList<Any?>().also { target.listItems = it }).addAll(items)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun setItems(target: Any?, kv: List<Any?>) {
        when (target) {
            is MutableMap<*, *> -> pairsToMap(kv, target as MutableMap<Any?, Any?>)
            is PyInstance -> pairsToMap(kv, target.dictItems ?: LinkedHashMap<Any?, Any?>().also { target.dictItems = it })
        }
    }

    private fun pairsToMap(kv: List<Any?>, into: MutableMap<Any?, Any?>): MutableMap<Any?, Any?> {
        var i = 0
        while (i + 1 < kv.size) { into[kv[i]] = kv[i + 1]; i += 2 }
        return into
    }

    // --- primitive readers ----------------------------------------------------------------------

    private fun u8(): Int {
        val b = ins.read()
        if (b < 0) throw EOFException()
        return b
    }
    private fun i32(): Int = u8() or (u8() shl 8) or (u8() shl 16) or (u8() shl 24)
    private fun u32(): Long = i32().toLong() and 0xFFFFFFFFL
    private fun i64(): Long = u32() or (u32() shl 32)

    private fun checkLen(n: Long): Int {
        if (n < 0 || n > maxObjectBytes) throw PickleException("Object length $n exceeds limit")
        return n.toInt()
    }

    private fun readN(n: Int): ByteArray {
        val out = ByteArray(n)
        var done = 0
        while (done < n) {
            val r = ins.read(out, done, n - done)
            if (r < 0) throw EOFException("Truncated pickle")
            done += r
        }
        return out
    }

    private fun skipN(n: Int) { readN(n) }

    private fun readLine(): String {
        val sb = StringBuilder()
        while (true) {
            val b = ins.read()
            if (b < 0) throw EOFException()
            if (b == '\n'.code) break
            if (sb.length > maxObjectBytes) throw PickleException("Line too long")
            sb.append(b.toChar())
        }
        return sb.toString().removeSuffix("\r")
    }

    private fun parseInt(s: String): Any {
        val t = s.trim()
        return t.toLongOrNull() ?: runCatching { BigInteger(t) }.getOrElse { 0L }
    }

    private fun decodeLong(le: ByteArray): Any {
        if (le.isEmpty()) return 0L
        val be = le.reversedArray()
        val bi = BigInteger(be) // two's complement, big endian
        return if (bi.bitLength() < 64) bi.toLong() else bi
    }

    /** Python 2 `repr()` of a str: 'abc\n' -> bytes. */
    private fun unquotePy2(s: String): ByteArray {
        var t = s
        if (t.length >= 2 && (t[0] == '\'' || t[0] == '"') && t.last() == t[0]) t = t.substring(1, t.length - 1)
        val out = java.io.ByteArrayOutputStream(t.length)
        var i = 0
        while (i < t.length) {
            val c = t[i]
            if (c != '\\' || i + 1 >= t.length) { out.write(c.code and 0xFF); i++; continue }
            val e = t[i + 1]
            i += 2
            when (e) {
                'n' -> out.write('\n'.code); 't' -> out.write('\t'.code); 'r' -> out.write('\r'.code)
                '\\' -> out.write('\\'.code); '\'' -> out.write('\''.code); '"' -> out.write('"'.code)
                'x' -> { out.write(t.substring(i, minOf(i + 2, t.length)).toIntOrNull(16) ?: 0); i += 2 }
                in '0'..'7' -> {
                    var j = i - 1
                    while (j < t.length && j < i + 2 && t[j] in '0'..'7') j++
                    out.write(t.substring(i - 1, j).toInt(8) and 0xFF); i = j
                }
                else -> { out.write('\\'.code); out.write(e.code and 0xFF) }
            }
        }
        return out.toByteArray()
    }

    /** Python `raw-unicode-escape` used by protocol-0 UNICODE. */
    private fun rawUnicodeEscape(s: String): String {
        if (!s.contains('\\')) return String(s.toByteArray(Charsets.ISO_8859_1), Charsets.ISO_8859_1)
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (s[i] == '\\' && i + 1 < s.length && (s[i + 1] == 'u' || s[i + 1] == 'U')) {
                val len = if (s[i + 1] == 'u') 4 else 8
                val hex = s.substring(i + 2, minOf(i + 2 + len, s.length))
                val cp = hex.toIntOrNull(16)
                if (cp != null && hex.length == len) { sb.appendCodePoint(cp); i += 2 + len; continue }
            }
            sb.append(s[i]); i++
        }
        return sb.toString()
    }

    private class IntArrayStack {
        private var data = IntArray(32)
        private var size = 0
        fun push(v: Int) { if (size == data.size) data = data.copyOf(size * 2); data[size++] = v }
        fun pop(): Int = data[--size]
        fun isEmpty() = size == 0
    }
}

/** Builds inert objects and understands the handful of builtins that pickles commonly reference. */
open class DefaultPickleFactory : PickleObjectFactory {
    override fun global(module: String, name: String): Any = PyClass(module, name)

    override fun call(callable: Any?, args: PyTuple): Any? {
        val cls = callable as? PyClass ?: return PyInstance(PyClass("?", "?"), args.items)
        return when (cls.qualified) {
            "copy_reg._reconstructor", "copyreg._reconstructor" -> {
                val baseState = args.getOrNull(2)
                newObj(args.getOrNull(0), PyTuple(listOfNotNull(baseState)), null)
            }
            "copy_reg.__newobj__", "copyreg.__newobj__" -> newObj(args.getOrNull(0), PyTuple(args.drop(1)), null)
            "__builtin__.set", "builtins.set", "__builtin__.frozenset", "builtins.frozenset" ->
                LinkedHashSet(Py.list(args.getOrNull(0)))
            "__builtin__.list", "builtins.list" -> ArrayList(Py.list(args.getOrNull(0)))
            "__builtin__.tuple", "builtins.tuple" -> PyTuple(Py.list(args.getOrNull(0)))
            "__builtin__.dict", "builtins.dict", "collections.OrderedDict" -> {
                val m = LinkedHashMap<Any?, Any?>()
                (args.getOrNull(0) as? Map<*, *>)?.let { m.putAll(it) }
                Py.list(args.getOrNull(0)).forEach { kv -> val p = Py.list(kv); if (p.size == 2) m[p[0]] = p[1] }
                m
            }
            "_codecs.encode", "codecs.encode" -> {
                val s = Py.str(args.getOrNull(0)) ?: ""
                val cs = runCatching { charset(Py.str(args.getOrNull(1)) ?: "latin1") }.getOrDefault(Charsets.ISO_8859_1)
                PyBytes(s.toByteArray(cs))
            }
            "__builtin__.bytearray", "builtins.bytearray", "__builtin__.bytes", "builtins.bytes" -> {
                when (val a = args.getOrNull(0)) {
                    is PyBytes -> a
                    is String -> PyBytes(a.toByteArray(runCatching { charset(Py.str(args.getOrNull(1)) ?: "latin1") }.getOrDefault(Charsets.ISO_8859_1)))
                    else -> PyBytes(Py.list(a).map { (Py.long(it) ?: 0).toByte() }.toByteArray())
                }
            }
            "__builtin__.unicode", "builtins.str", "__builtin__.str" -> Py.str(args.getOrNull(0)) ?: ""
            else -> newObj(cls, args, null)
        }
    }

    override fun newObj(cls: Any?, args: PyTuple, kwargs: Map<*, *>?): Any? = when (cls) {
        is PyClass -> PyInstance(cls, args.items)
        else -> PyInstance(PyClass("?", "?"), args.items)
    }

    override fun build(obj: Any?, state: Any?): Any? {
        if (obj !is PyInstance) return obj
        when (state) {
            is Map<*, *> -> state.forEach { (k, v) -> Py.str(k)?.let { obj.attrs[it] = v } }
            is PyTuple -> {
                val dictState = state.getOrNull(0) as? Map<*, *>
                val slotState = state.getOrNull(1) as? Map<*, *>
                if (state.size == 2 && (dictState != null || state[0] == null) && (slotState != null || state[1] == null)) {
                    dictState?.forEach { (k, v) -> Py.str(k)?.let { obj.attrs[it] = v } }
                    slotState?.forEach { (k, v) -> Py.str(k)?.let { obj.attrs[it] = v } }
                } else {
                    obj.rawState = state
                }
            }
            else -> obj.rawState = state
        }
        return obj
    }
}
