package com.storyanalyser.parser.renpy

import com.storyanalyser.core.io.UnsupportedFormatException
import com.storyanalyser.parser.renpy.rpyc.LimitedInputStream
import com.storyanalyser.parser.renpy.rpyc.PickleReader
import com.storyanalyser.parser.renpy.rpyc.Py
import com.storyanalyser.parser.renpy.rpyc.PyBytes
import com.storyanalyser.parser.renpy.rpyc.PyInstance
import com.storyanalyser.parser.renpy.rpyc.PyTuple
import com.storyanalyser.parser.renpy.rpyc.RenPyPickleFactory
import java.io.InputStream
import java.util.zip.InflaterInputStream
import java.util.zip.ZipInputStream

/**
 * Texts kept in a Ren'Py save (`1-1-LT1.save`, a zip whose `log` is a pickle of the game's variables)
 * or in its `persistent` file. Only values are read; nothing of the game runs.
 */
object RenPySave {
    private const val MAX = 256L * 1024 * 1024
    private const val MAX_TEXT = 200

    /** Variable (`mia_rel`, `persistent.mia_rel`) → its text. */
    fun texts(input: InputStream): Map<String, String> {
        val ins = input.buffered()
        ins.mark(4)
        val a = ins.read(); val b = ins.read(); ins.reset()
        return when {
            a == 'P'.code && b == 'K'.code -> {
                val zip = ZipInputStream(ins)
                while (true) {
                    val e = zip.nextEntry ?: throw UnsupportedFormatException("no game data in this file")
                    if (e.name == "log") return roots(PickleReader(LimitedInputStream(zip, MAX), RenPyPickleFactory()).load())
                }
                @Suppress("UNREACHABLE_CODE") emptyMap()
            }
            a == 0x78 -> persistent(PickleReader(LimitedInputStream(InflaterInputStream(ins), MAX), RenPyPickleFactory()).load())
            else -> throw UnsupportedFormatException("not a Ren'Py save")
        }
    }

    private fun text(v: Any?): String? = when (v) { is String -> v; is PyBytes -> v.decode(); else -> null }?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_TEXT }

    /** `(roots, log)`; the roots are named `store.mia_rel`. */
    private fun roots(x: Any?): Map<String, String> {
        val m = (if (x is PyTuple) x.getOrNull(0) else x) as? Map<*, *> ?: throw UnsupportedFormatException("unknown kind of Ren'Py save")
        val out = LinkedHashMap<String, String>()
        for ((k, v) in m) {
            val n = Py.str(k)?.removePrefix("store.") ?: continue
            if (n.startsWith("_")) continue
            text(v)?.let { out[n] = it }
            // characters and other objects of the game that hold a name: `mia.name`
            (v as? PyInstance)?.attrs?.forEach { (f, y) -> if (!f.startsWith("_")) text(y)?.let { out.putIfAbsent("$n.$f", it) } }
        }
        return out
    }

    private fun persistent(x: Any?): Map<String, String> {
        val i = x as? PyInstance ?: throw UnsupportedFormatException("unknown kind of Ren'Py save")
        return i.attrs.filterKeys { !it.startsWith("_") }.mapNotNull { (k, v) -> text(v)?.let { "persistent.$k" to it } }.toMap()
    }
}
