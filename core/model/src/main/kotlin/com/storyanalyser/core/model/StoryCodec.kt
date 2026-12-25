package com.storyanalyser.core.model

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/**
 * Compact, versioned binary form of a [ParsedScript] (deflate-compressed).
 *
 * The database keeps one blob per source file so the flow engine can re-read any script without
 * re-parsing the game, and so incremental re-scans only touch changed files.
 */
object StoryCodec {
    private const val MAGIC = 0x5349 // "SI"
    private const val VERSION = 2

    fun encode(script: ParsedScript): ByteArray {
        val bos = ByteArrayOutputStream(4096)
        val def = Deflater(Deflater.BEST_SPEED)
        try {
            DataOutputStream(DeflaterOutputStream(bos, def, 8192)).use { Writer(it).script(script) }
        } finally {
            def.end()
        }
        return bos.toByteArray()
    }

    fun decode(bytes: ByteArray): ParsedScript = decode(bytes.inputStream())

    fun decode(input: InputStream): ParsedScript {
        val inf = java.util.zip.Inflater()
        try {
            return DataInputStream(InflaterInputStream(input, inf, 8192).buffered(16 * 1024)).use { Reader(it).script() }
        } finally {
            inf.end()
        }
    }

    private class Writer(val o: DataOutputStream) {
        fun script(s: ParsedScript) {
            o.writeShort(MAGIC); o.writeByte(VERSION)
            str(s.path); varint(s.engine.ordinal)
            strList(s.entryPoints)
            varint(s.characters.size)
            for (c in s.characters) {
                str(c.id); optStr(c.name); optStr(c.imageTag); optStr(c.color); o.writeBoolean(c.isDynamicName)
                optStr(c.avatarAsset); varint((c.avatarFaceIndex ?: -1) + 1); optStr(c.profile); str(c.sourcePath); varint(c.line)
            }
            varint(s.images.size)
            for (i in s.images) { str(i.name); optStr(i.assetPath); varint(i.line) }
            nodes(s.nodes)
            strList(s.replayRefs)
        }

        fun nodes(list: List<StoryNode>) {
            varint(list.size)
            for (n in list) node(n)
        }

        fun node(n: StoryNode) {
            when (n) {
                is LabelNode -> { tag(1, n.line); str(n.name); optStr(n.parameters); optStr(n.title); nodes(n.body) }
                is SayNode -> { tag(2, n.line); say(n) }
                is MenuNode -> {
                    tag(3, n.line); optStr(n.name)
                    o.writeBoolean(n.caption != null); n.caption?.let { varint(it.line); say(it) }
                    varint(n.choices.size)
                    for (c in n.choices) { varint(c.line); str(c.text); optStr(c.condition); nodes(c.body) }
                }
                is ChoiceNode -> { tag(4, n.line); str(n.text); optStr(n.condition); nodes(n.body) }
                is IfNode -> {
                    tag(5, n.line); varint(n.branches.size)
                    for (b in n.branches) { optStr(b.condition); nodes(b.body) }
                }
                is WhileNode -> { tag(6, n.line); str(n.condition); nodes(n.body) }
                is JumpNode -> { tag(7, n.line); str(n.target); o.writeBoolean(n.isExpression) }
                is CallNode -> { tag(8, n.line); str(n.target); o.writeBoolean(n.isExpression) }
                is ReturnNode -> tag(9, n.line)
                is SceneNode -> { tag(10, n.line); optStr(n.image) }
                is ShowNode -> { tag(11, n.line); str(n.image) }
                is PythonNode -> { tag(12, n.line); str(n.source) }
                is ScreenNode -> {
                    tag(14, n.line); str(n.name); varint(n.buttons.size)
                    n.buttons.forEach { b -> str(b.caption); str(b.target); o.writeBoolean(b.isCall); optStr(b.condition) }
                }
                is ScreenCallNode -> { tag(15, n.line); str(n.screen) }
                is ProfileNode -> {
                    tag(13, n.line); optStr(n.name); optStr(n.category); strList(n.texts); optStr(n.image)
                    optStr(n.assignedTo); optStr(n.targetVar); optStr(n.guard); optStr(n.characterId)
                }
            }
        }

        fun say(s: SayNode) {
            optStr(s.speakerId); optStr(s.speakerName); str(s.text)
            optStr(if (s.rawText == s.text) null else s.rawText)
            strList(s.attributes); varint(s.kind.ordinal)
        }

        fun tag(t: Int, line: Int) { o.writeByte(t); varint(line) }

        fun varint(v: Int) {
            var x = v
            while (x and 0x7F.inv() != 0) { o.writeByte((x and 0x7F) or 0x80); x = x ushr 7 }
            o.writeByte(x)
        }

        fun str(s: String) {
            val b = s.toByteArray(Charsets.UTF_8)
            varint(b.size); o.write(b)
        }

        fun optStr(s: String?) { if (s == null) varint(0) else { val b = s.toByteArray(Charsets.UTF_8); varint(b.size + 1); o.write(b) } }

        fun strList(l: List<String>) { varint(l.size); l.forEach(::str) }
    }

    private class Reader(val i: DataInputStream) {
        fun script(): ParsedScript {
            if (i.readUnsignedShort() != MAGIC) throw IOException("Not a story blob")
            val v = i.readUnsignedByte()
            if (v != VERSION && v != 1) throw IOException("Unsupported story blob version $v")
            val path = str()
            val engine = Engine.entries.getOrElse(varint()) { Engine.UNKNOWN }
            val entries = strList()
            val chars = List(varint()) {
                CharacterDef(
                    id = str(), name = optStr(), imageTag = optStr(), color = optStr(), isDynamicName = i.readBoolean(),
                    avatarAsset = optStr(), avatarFaceIndex = (varint() - 1).takeIf { it >= 0 }, profile = optStr(),
                    sourcePath = str(), line = varint(),
                )
            }
            val images = List(varint()) { ImageDecl(str(), optStr(), varint()) }
            val nodes = nodes()
            val replay = if (v >= 2) strList() else emptyList()
            return ParsedScript(path, engine, nodes, chars, images, entryPoints = entries, replayRefs = replay)
        }

        fun nodes(): List<StoryNode> {
            val n = varint()
            val out = ArrayList<StoryNode>(n)
            repeat(n) { out += node() }
            return out
        }

        fun node(): StoryNode {
            val t = i.readUnsignedByte()
            val line = varint()
            return when (t) {
                1 -> {
                    val name = str(); val params = optStr(); val title = optStr()
                    LabelNode(line, name, nodes(), params, title)
                }
                2 -> say(line)
                3 -> {
                    val name = optStr()
                    val caption = if (i.readBoolean()) say(varint()) else null
                    val choices = List(varint()) { ChoiceNode(varint(), str(), optStr(), nodes()) }
                    MenuNode(line, name, caption, choices)
                }
                4 -> ChoiceNode(line, str(), optStr(), nodes())
                5 -> IfNode(line, List(varint()) { IfBranch(optStr(), nodes()) })
                6 -> WhileNode(line, str(), nodes())
                7 -> JumpNode(line, str(), i.readBoolean())
                8 -> CallNode(line, str(), i.readBoolean())
                9 -> ReturnNode(line)
                10 -> SceneNode(line, optStr())
                11 -> ShowNode(line, str())
                12 -> PythonNode(line, str())
                14 -> ScreenNode(line, str(), List(varint()) { ScreenButton(str(), str(), i.readBoolean(), optStr()) })
                15 -> ScreenCallNode(line, str())
                13 -> ProfileNode(line, optStr(), optStr(), strList(), optStr(), optStr(), optStr(), optStr(), optStr())
                else -> throw IOException("Unknown node tag $t")
            }
        }

        fun say(line: Int): SayNode {
            val id = optStr(); val name = optStr(); val text = str(); val raw = optStr()
            val attrs = strList(); val kind = SayKind.entries.getOrElse(varint()) { SayKind.NORMAL }
            return SayNode(line, id, name, text, raw ?: text, attrs, kind)
        }

        fun varint(): Int {
            var shift = 0
            var result = 0
            while (shift < 35) {
                val b = i.readUnsignedByte()
                result = result or ((b and 0x7F) shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
            throw IOException("Bad varint")
        }

        fun str(): String {
            val n = varint()
            if (n < 0 || n > 64 * 1024 * 1024) throw IOException("Bad string length")
            val b = ByteArray(n); i.readFully(b); return String(b, Charsets.UTF_8)
        }

        fun optStr(): String? {
            val n = varint()
            if (n == 0) return null
            val b = ByteArray(n - 1); i.readFully(b); return String(b, Charsets.UTF_8)
        }

        fun strList(): List<String> = List(varint()) { str() }
    }
}
