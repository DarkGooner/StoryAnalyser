package com.storyanalyser.core.model

/**
 * A change to a numbered picture slot on a game screen that layers pictures (RPG Maker's Show /
 * Move / Erase Picture): a body in slot 2, a face in slot 3, eyes in slot 4 make one scene. Parsers
 * append it to a [ShowNode]'s text after [MARK]; the scanner replays the cues in story order to
 * compose the whole screen at each moment.
 *
 * Position, scale and opacity are null when the game computes them at run time (from a variable or
 * a script): the picture then keeps its previous value, or sits at the default.
 */
data class PictureCue(
    val op: Op,
    val slot: Int,
    /** 0 = x/y is the picture's top-left corner, 1 = its centre. */
    val origin: Int? = null,
    val x: Double? = null,
    val y: Double? = null,
    /** Percent. */
    val scaleX: Double? = null,
    val scaleY: Double? = null,
    /** 0..255. */
    val opacity: Int? = null,
    /** 0 normal, 1 add, 2 multiply, 3 screen. */
    val blend: Int? = null,
    /** The game's screen size, the space x/y are in. */
    val screenW: Int = 816,
    val screenH: Int = 624,
) {
    enum class Op { SHOW, MOVE, ERASE }

    fun encode(): String = buildString {
        append(MARK).append(op.name.lowercase()).append(' ').append(slot)
        fun put(k: String, v: Any?) { if (v != null) append(' ').append(k).append(num(v)) }
        put("o", origin); put("x", x); put("y", y); put("sx", scaleX); put("sy", scaleY); put("a", opacity); put("b", blend)
        append(" W").append(screenW).append(" H").append(screenH)
    }

    private fun num(v: Any): String = if (v is Double && v == Math.floor(v) && !v.isInfinite()) v.toLong().toString() else v.toString()

    companion object {
        const val MARK = " @@"

        /** `picture NAME @@show 3 ...` → (`picture NAME`, cue); text without a cue → (text, null). */
        fun split(text: String): Pair<String, PictureCue?> {
            val at = text.indexOf(MARK)
            if (at < 0) return text to null
            return text.substring(0, at) to parse(text.substring(at + MARK.length))
        }

        fun parse(s: String): PictureCue? {
            val parts = s.trim().split(' ').filter { it.isNotEmpty() }
            val op = when (parts.getOrNull(0)) { "show" -> Op.SHOW; "move" -> Op.MOVE; "erase" -> Op.ERASE; else -> return null }
            val slot = parts.getOrNull(1)?.toIntOrNull() ?: return null
            val kv = HashMap<String, String>()
            for (p in parts.drop(2)) {
                val k = p.takeWhile { it.isLetter() }
                if (k.isNotEmpty()) kv[k] = p.substring(k.length)
            }
            return PictureCue(
                op, slot, kv["o"]?.toIntOrNull(), kv["x"]?.toDoubleOrNull(), kv["y"]?.toDoubleOrNull(),
                kv["sx"]?.toDoubleOrNull(), kv["sy"]?.toDoubleOrNull(), kv["a"]?.toIntOrNull(), kv["b"]?.toIntOrNull(),
                kv["W"]?.toIntOrNull() ?: 816, kv["H"]?.toIntOrNull() ?: 624,
            )
        }
    }
}
