package com.storyanalyser.parser.renpy.rpy

import com.storyanalyser.core.model.CharacterDef
import com.storyanalyser.core.model.ImageDecl
import com.storyanalyser.parser.renpy.RenPyText

/** A statically understood call argument. */
sealed interface ArgValue {
    data class Str(val value: String) : ArgValue
    object NoneValue : ArgValue
    data class Bool(val value: Boolean) : ArgValue
    data class Expr(val source: String) : ArgValue
}

data class PyCall(
    val callee: String,
    val positional: List<ArgValue>,
    val keywords: Map<String, ArgValue>,
)

/**
 * Recognises `Character(...)`-style calls in Ren'Py `define` statements and Python blocks,
 * without evaluating anything.
 */
object CharacterExpr {
    private val characterCallees = setOf(
        "Character", "DynamicCharacter", "ADVCharacter", "NVLCharacter", "ADVSpeaker", "NVLSpeaker", "SpeakingCharacter",
    )
    private val imageExts = listOf(".png", ".jpg", ".jpeg", ".webp", ".avif", ".bmp", ".gif")

    /** Parses a call starting at [from] (`Name(.Name)* ( args )`). Returns the call and the index after `)`. */
    fun parseCall(src: String, toks: List<Token>, from: Int): Pair<PyCall, Int>? {
        var i = from
        if (i >= toks.size || toks[i].type != TokType.NAME) return null
        val callee = StringBuilder(toks[i].text)
        i++
        while (i + 1 < toks.size && toks[i].isOp(".") && toks[i + 1].type == TokType.NAME) {
            callee.append('.').append(toks[i + 1].text); i += 2
        }
        if (i >= toks.size || !toks[i].isOp("(")) return null
        i++
        val positional = ArrayList<ArgValue>()
        val keywords = LinkedHashMap<String, ArgValue>()
        while (i < toks.size && !toks[i].isOp(")")) {
            // One argument: tokens up to the next top-level ',' or ')'.
            var depth = 0
            var j = i
            while (j < toks.size) {
                val t = toks[j]
                if (t.type == TokType.OP) {
                    if (t.text in OPEN) depth++
                    else if (t.text in CLOSE) { if (depth == 0) break; depth-- }
                    else if (t.text == "," && depth == 0) break
                }
                j++
            }
            val arg = toks.subList(i, j)
            if (arg.size >= 2 && arg[0].type == TokType.NAME && arg[1].isOp("=")) {
                keywords[arg[0].text] = value(src, arg.subList(2, arg.size))
            } else if (arg.isNotEmpty() && !arg[0].isOp("*") && !arg[0].isOp("**")) {
                positional += value(src, arg)
            }
            i = j
            if (i < toks.size && toks[i].isOp(",")) i++
        }
        return PyCall(callee.toString(), positional, keywords) to (i + 1)
    }

    private val OPEN = setOf("(", "[", "{")
    private val CLOSE = setOf(")", "]", "}")

    private fun value(src: String, t: List<Token>): ArgValue {
        if (t.isEmpty()) return ArgValue.Expr("")
        if (t.size == 1) {
            val a = t[0]
            return when {
                a.type == TokType.STRING -> ArgValue.Str(a.value)
                a.isName("None") -> ArgValue.NoneValue
                a.isName("True") -> ArgValue.Bool(true)
                a.isName("False") -> ArgValue.Bool(false)
                else -> ArgValue.Expr(a.text)
            }
        }
        // _("Name"), __("Name"), _p("""...""")
        if (t.size == 4 && t[0].type == TokType.NAME && t[0].text in setOf("_", "__", "_p") &&
            t[1].isOp("(") && t[2].type == TokType.STRING && t[3].isOp(")")
        ) return ArgValue.Str(t[2].value)
        // implicit concatenation "a" "b"
        if (t.all { it.type == TokType.STRING }) return ArgValue.Str(t.joinToString("") { it.value })
        return ArgValue.Expr(src.substring(t.first().start, t.last().end))
    }

    fun isCharacterCallee(callee: String) = callee.substringAfterLast('.') in characterCallees

    /** Builds a [CharacterDef] from a recognised call; null if it isn't a character constructor. */
    fun toCharacter(id: String, call: PyCall, sourcePath: String, line: Int): CharacterDef? {
        if (!isCharacterCallee(call.callee)) return null
        val dynamicCallee = call.callee.endsWith("DynamicCharacter")
        val nameArg = call.positional.firstOrNull() ?: call.keywords["name"]
        val dynamicKw = (call.keywords["dynamic"] as? ArgValue.Bool)?.value == true
        var dynamic = dynamicCallee || dynamicKw
        val name: String? = when (nameArg) {
            is ArgValue.Str -> RenPyText.display(nameArg.value)
            is ArgValue.Expr -> { dynamic = true; nameArg.source }
            else -> null
        }
        if (name != null && name.contains('[')) dynamic = true
        val image = (call.keywords["image"] as? ArgValue.Str)?.value
        val color = ((call.keywords["color"] ?: call.keywords["who_color"]) as? ArgValue.Str)?.value
        return CharacterDef(
            id = id, name = name, imageTag = image, color = color, isDynamicName = dynamic,
            sourcePath = sourcePath, line = line,
        )
    }

    private val videoExts = listOf(".webm", ".mp4", ".ogv", ".mkv", ".avi", ".mpg", ".mpeg", ".m4v", ".mov")

    /**
     * What an `image x = ...` declaration displays. A `Movie(play="a.webm", start_image="a.webp")`
     * (or `image=`) plays the clip, with the still as poster: returned as `"<video>|<poster>"`.
     * Otherwise the first image-looking literal.
     */
    fun declaredAsset(src: String): String? {
        if (Regex("""\bMovie\s*\(""").containsMatchIn(src)) {
            val strings = Regex(""""([^"]+)"|'([^']+)'""").findAll(src).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toList()
            val play = Regex("""\bplay\s*=\s*["']([^"']+)["']""").find(src)?.groupValues?.get(1)
                ?: strings.firstOrNull { s -> videoExts.any { s.lowercase().endsWith(it) } }
            val poster = Regex("""\b(?:start_image|image)\s*=\s*["']([^"']+)["']""").find(src)?.groupValues?.get(1)
                ?: strings.firstOrNull { looksLikeImage(it) }
            if (play != null) return if (poster != null) "$play|$poster" else play
        }
        return firstImagePath(PyTokenizer.tokenize(src))
    }

    /**
     * An expression that is just another image's name (`"ep1_room_a"`), as in ATL frames and aliases,
     * marked with `@` so the resolver looks it up by name. Colours (`"#000"`) and code are skipped.
     */
    fun imageNameRef(expr: String): String? {
        val toks = PyTokenizer.tokenize(expr).filter { it.type != TokType.NEWLINE }
        if (toks.size != 1 || toks[0].type != TokType.STRING) return null
        val v = toks[0].value.trim()
        if (v.isEmpty() || v.startsWith("#") || !Regex("""[A-Za-z0-9_ ]+""").matches(v)) return null
        return "@$v"
    }

    /**
     * The asset of an ATL image from its frames: the single frame, or `anim*f1*f2*...` for an
     * animation (frames in order, repeats removed), which the resolver turns into a frame list.
     */
    fun atlAsset(frames: List<String>): String? {
        val distinct = frames.distinct()
        if (distinct.isEmpty()) return null
        if (distinct.size == 1) return distinct[0]
        return ANIM_PREFIX + distinct.take(400).joinToString("*")
    }
    const val ANIM_PREFIX = "anim*"

    /** First string literal in [toks] that looks like an image file path. */
    fun firstImagePath(toks: List<Token>): String? =
        toks.firstOrNull { it.type == TokType.STRING && looksLikeImage(it.value) }?.value

    fun looksLikeImage(s: String): Boolean {
        val l = s.lowercase()
        return imageExts.any { l.endsWith(it) }
    }

    /**
     * Scans Python source (a `python:` block, `$` line or rpyc `PyCode`) for
     * `name = Character(...)` assignments and `renpy.image("name", "file.png")` calls.
     */
    fun scanPython(
        source: String,
        sourcePath: String,
        baseLine: Int,
        characters: MutableList<CharacterDef>,
        images: MutableList<ImageDecl>? = null,
    ) {
        if (!source.contains("Character") && !source.contains("image")) return
        val toks = PyTokenizer.tokenize(source, multiline = true)
        var i = 0
        while (i < toks.size) {
            val atStmtStart = i == 0 || toks[i - 1].type == TokType.NEWLINE || toks[i - 1].isOp(";")
            if (atStmtStart && toks[i].type == TokType.NAME) {
                // dotted target
                var j = i + 1
                val target = StringBuilder(toks[i].text)
                while (j + 1 < toks.size && toks[j].isOp(".") && toks[j + 1].type == TokType.NAME) {
                    target.append('.').append(toks[j + 1].text); j += 2
                }
                if (j < toks.size && toks[j].isOp("=")) {
                    parseCall(source, toks, j + 1)?.let { (call, end) ->
                        val id = target.toString().removePrefix("store.")
                        toCharacter(id, call, sourcePath, baseLine + toks[i].line)?.let(characters::add)
                        i = end; return@let
                    }
                } else if (images != null && target.toString() == "renpy.image") {
                    parseCall(source, toks, i)?.let { (call, _) ->
                        val nm = (call.positional.getOrNull(0) as? ArgValue.Str)?.value
                        val file = (call.positional.getOrNull(1) as? ArgValue.Str)?.value?.takeIf(::looksLikeImage)
                        if (nm != null) images += ImageDecl(nm, file, baseLine + toks[i].line)
                    }
                }
            }
            i++
        }
    }
}
