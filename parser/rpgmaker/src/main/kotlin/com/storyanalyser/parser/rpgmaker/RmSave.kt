package com.storyanalyser.parser.rpgmaker

import com.storyanalyser.core.io.BoundedInputStream
import com.storyanalyser.core.io.RandomAccessSource
import com.storyanalyser.core.io.Spooler
import com.storyanalyser.core.io.UnsupportedFormatException
import com.storyanalyser.core.io.VirtualFileSystem
import com.storyanalyser.core.model.AssetKinds
import com.storyanalyser.parser.rpgmaker.json.JsonReader
import com.storyanalyser.parser.rpgmaker.marshal.MarshalReader
import com.storyanalyser.parser.rpgmaker.rgss.RgssArchive
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.InflaterInputStream

/** Names in an RPG Maker save: actors (id → name) and variables that hold a text (number → text). */
class RmSave(val actors: Map<Int, String>, val variables: Map<Int, String>) {
    /** The names a game gives its variables, by number. */
    class Tables(val variables: List<String?>) {
        /** How a line of the story shows variable [n] ([RmContext.variableName] without its brackets). */
        fun key(n: Int): String = variables.getOrNull(n)?.takeIf { it.isNotBlank() } ?: "variable #$n"
    }

    companion object {
        private const val MAX = 128 * 1024 * 1024

        /** MV `.rpgsave`, MZ `.rmmzsave`, VX Ace / VX `.rvdata2` `.rvdata`, XP `.rxdata`. */
        fun read(bytes: ByteArray): RmSave {
            if (bytes.size < 4) throw UnsupportedFormatException("not an RPG Maker save")
            val roots: List<Any?> = when {
                bytes[0].toInt() == 4 && bytes[1].toInt() == 8 -> marshal(bytes)
                else -> listOf(JsonReader.parse(json(bytes)))
            }
            val actors = LinkedHashMap<Int, String>(); val vars = LinkedHashMap<Int, String>()
            fun data(x: Any?): Any? = plain(Rm.map(x)?.let { Rm.get(it, "_data", "data") })
            fun each(x: Any?, act: (Int, Any?) -> Unit) { if (x is List<*>) x.forEachIndexed(act) else (x as? Map<*, *>)?.forEach { (k, v) -> Rm.long(k)?.let { act(it.toInt(), v) } } }
            var known = false
            fun walk(x: Any?, key: String, depth: Int) {
                val m = Rm.map(x) ?: return
                val cls = Rm.str(m["@"]) ?: Rm.str(m[MarshalReader.CLASS_KEY]) ?: ""
                when {
                    cls == "Game_Variables" || key == "variables" -> { known = true; each(data(m)) { i, v -> (v as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= 200 }?.let { vars[i] = it } } }
                    cls == "Game_Actors" || key == "actors" -> { known = true; each(data(m)) { i, v ->
                        val a = Rm.map(v) ?: return@each
                        val name = Rm.str(Rm.get(a, "_name", "name"))?.trim()?.takeIf { it.isNotEmpty() } ?: return@each
                        actors[Rm.long(Rm.get(a, "_actorId", "actor_id"))?.toInt() ?: i] = name
                    } }
                    depth < 2 -> m.forEach { (k, v) -> walk(v, k as? String ?: "", depth + 1) }
                }
            }
            roots.forEach { walk(it, "", 0) }
            if (!known) throw UnsupportedFormatException("not an RPG Maker save")
            return RmSave(actors, vars)
        }

        /** MV writes lists as `{"@c": 5, "@a": [...]}`. */
        private fun plain(x: Any?): Any? = if (x is Map<*, *> && x.containsKey("@a")) x["@a"] else x

        /** Several values written one after another. */
        private fun marshal(bytes: ByteArray): List<Any?> {
            val ins = BoundedInputStream(ByteArrayInputStream(bytes), MAX.toLong()).buffered(64 * 1024)
            val out = ArrayList<Any?>()
            while (true) {
                ins.mark(1); if (ins.read() < 0) break; ins.reset()
                // what can be read before something unknown is still good
                try { out += MarshalReader(ins).read() } catch (e: java.io.IOException) { if (out.isEmpty()) throw e else break }
            }
            return out
        }

        private fun json(bytes: ByteArray): String {
            val text = String(bytes, Charsets.UTF_8).trim().trimStart('\uFEFF')
            if (text.startsWith("{")) return text
            if (text.length < 100_000_000 && text.all { it in BASE64 }) return lzBase64(text)?.takeIf { it.startsWith("{") } ?: throw UnsupportedFormatException("not an RPG Maker save")
            // MZ: compressed bytes written as if they were characters
            val packed = if (bytes[0].toInt() == 0x78) runCatching { inflate(bytes) }.getOrNull() else null
            return packed ?: runCatching { inflate(ByteArray(text.length) { text[it].code.toByte() }) }.getOrNull() ?: throw UnsupportedFormatException("not an RPG Maker save")
        }
        private fun inflate(b: ByteArray) = InflaterInputStream(ByteArrayInputStream(b)).use { i -> BoundedInputStream(i, MAX.toLong()).readBytes().toString(Charsets.UTF_8) }.takeIf { it.startsWith("{") }

        private const val BASE64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/="

        /** The published LZ-String format (6 bits per character), which MV uses for its saves. */
        fun lzBase64(s: String): String? {
            val code = IntArray(128) { -1 }.also { a -> BASE64.forEachIndexed { i, c -> a[c.code] = i } }
            var index = 0; var position = 32; var value = if (s.isEmpty()) return "" else code[s[0].code]
            index = 1
            fun bits(n: Int): Int {
                var r = 0; var p = 1
                repeat(n) {
                    val bit = value and position; position = position shr 1
                    if (position == 0) { position = 32; value = if (index < s.length) code[s[index].code] else 0; index++ }
                    if (bit > 0) r = r or p
                    p = p shl 1
                }
                return r
            }
            val dict = ArrayList<String>().apply { add(""); add(""); add("") }
            val first = when (bits(2)) { 0 -> bits(8).toChar().toString(); 1 -> bits(16).toChar().toString(); else -> return "" }
            dict += first
            val out = StringBuilder(first)
            var w = first; var enlarge = 4; var num = 3
            while (true) {
                if (index > s.length + 1) return null
                var c = bits(num)
                when (c) {
                    0 -> { dict += bits(8).toChar().toString(); c = dict.size - 1; enlarge-- }
                    1 -> { dict += bits(16).toChar().toString(); c = dict.size - 1; enlarge-- }
                    2 -> return out.toString()
                }
                if (enlarge == 0) { enlarge = 1 shl num; num++ }
                val entry = if (c < dict.size) dict[c] else if (c == dict.size) w + w[0] else return null
                out.append(entry)
                if (out.length > MAX) return null
                dict += w + entry[0]; enlarge--
                w = entry
                if (enlarge == 0) { enlarge = 1 shl num; num++ }
            }
        }

        /** The names of the game's variables, from its System file (loose or in its archive). */
        fun tables(fs: VirtualFileSystem, tempDir: File): Tables {
            val want = Regex("""(?:^|/)data/system\.(json|rxdata|rvdata|rvdata2)$""", RegexOption.IGNORE_CASE)
            var open: RandomAccessSource? = null
            try {
                var best: Pair<String, () -> java.io.InputStream>? = null
                for (e in fs.entries()) {
                    val p = e.path.replace('\\', '/')
                    if (want.containsMatchIn(p) && best.let { it == null || p.length < it.first.length }) best = p to { e.openStream() }
                    else if (best == null && AssetKinds.extensionOf(p) in setOf("rgssad", "rgss2a", "rgss3a")) runCatching {
                        val src = Spooler.randomAccess(e, tempDir); open = src
                        val a = RgssArchive.open(src)
                        a.entries.firstOrNull { want.containsMatchIn(it.path.replace('\\', '/')) }?.let { m -> best = m.path to { a.openStream(m) } }
                    }
                }
                val (p, f) = best ?: return Tables(emptyList())
                val sys = f().use { i -> if (p.endsWith("json", true)) JsonReader(i.reader(Charsets.UTF_8).buffered()).read() else MarshalReader(i).read() }
                return Tables(RmContext.namesFrom(Rm.map(sys)?.get("variables")))
            } finally { runCatching { open?.close() } }
        }
    }
}
