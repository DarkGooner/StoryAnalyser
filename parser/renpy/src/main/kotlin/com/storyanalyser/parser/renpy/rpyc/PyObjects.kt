package com.storyanalyser.parser.renpy.rpyc

/**
 * Inert representations of unpickled Python values. Nothing here can execute code:
 * classes are only names, and "instances" are bags of attributes.
 *
 * Mapping: None→null, bool→Boolean, int→Long/BigInteger, float→Double, str→String,
 * bytes/py2-str→[PyBytes], list→ArrayList, tuple→[PyTuple], dict→LinkedHashMap, set→LinkedHashSet.
 */
data class PyClass(val module: String, val name: String) {
    val qualified: String get() = "$module.$name"
}

class PyInstance(val cls: PyClass, val args: List<Any?> = emptyList()) {
    val attrs = LinkedHashMap<String, Any?>()
    var listItems: MutableList<Any?>? = null
    var dictItems: MutableMap<Any?, Any?>? = null
    /** State that was neither a dict nor a (dict, slots) pair, e.g. PyCode's tuple state. */
    var rawState: Any? = null

    /**
     * An attribute; newer Ren'Py versions turn fields into properties backed by `_name` (Label.name
     * became `_name` in 8.2), so the underscore form is the fallback — and the other way round.
     */
    operator fun get(name: String): Any? =
        attrs[name] ?: (if (name.startsWith("_")) attrs[name.removePrefix("_")] else attrs["_$name"])
    override fun toString() = "<${cls.qualified} ${attrs.keys}>"
}

class PyTuple(val items: List<Any?>) : List<Any?> by items {
    override fun equals(other: Any?) = other is PyTuple && other.items == items
    override fun hashCode() = items.hashCode()
    override fun toString() = items.joinToString(", ", "(", ")")
}

class PyBytes(val bytes: ByteArray) {
    /** Py2 `str` holds UTF-8 in practice; fall back to Latin-1 for arbitrary binary. */
    fun decode(): String {
        val dec = Charsets.UTF_8.newDecoder()
        return try {
            dec.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (e: java.nio.charset.CharacterCodingException) {
            String(bytes, Charsets.ISO_8859_1)
        }
    }

    override fun equals(other: Any?) = other is PyBytes && other.bytes.contentEquals(bytes)
    override fun hashCode() = bytes.contentHashCode()
    override fun toString() = "b'${decode()}'"
}

data class PyPersistent(val id: Any?)

/** Lenient accessors used by converters. */
object Py {
    fun str(x: Any?): String? = when (x) {
        null -> null
        is String -> x
        is PyBytes -> x.decode()
        is PyInstance -> x.args.firstOrNull()?.let(::str)
        else -> x.toString()
    }

    fun list(x: Any?): List<Any?> = when (x) {
        null -> emptyList()
        is PyTuple -> x.items
        is List<*> -> x
        is Set<*> -> x.toList()
        is PyInstance -> x.listItems ?: (x.args.firstOrNull() as? List<*>) ?: emptyList()
        else -> emptyList()
    }

    fun long(x: Any?): Long? = when (x) {
        is Long -> x
        is Int -> x.toLong()
        is Boolean -> if (x) 1 else 0
        is java.math.BigInteger -> x.toLong()
        is Double -> x.toLong()
        is String -> x.trim().toLongOrNull()
        else -> null
    }

    fun bool(x: Any?): Boolean = when (x) {
        null -> false
        is Boolean -> x
        is Long -> x != 0L
        is String -> x.isNotEmpty()
        else -> true
    }

    fun attr(x: Any?, name: String): Any? = (x as? PyInstance)?.attrs?.get(name)

    fun bytes(x: Any?): ByteArray = when (x) {
        null -> ByteArray(0)
        is PyBytes -> x.bytes
        is String -> x.toByteArray(Charsets.ISO_8859_1)
        else -> ByteArray(0)
    }
}
