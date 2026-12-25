package com.storyanalyser.parser.rpgmaker

/** Who said a message box, as far as it can be told statically. */
data class Speaker(val actorId: Int? = null, val name: String? = null) {
    val id: String? get() = actorId?.let { "actor:$it" }
    val isNone: Boolean get() = actorId == null && name == null

    companion object {
        val NONE = Speaker()
    }
}

/**
 * RPG Maker message text handling: control codes and speaker detection.
 *
 * Speaker detection order (first hit wins):
 * 1. MZ "speaker name" field of Show Text;
 * 2. name-box codes used by popular message plugins (`\n<Name>`, `\nl<Name>`, `\nr<Name>`, `\nc<Name>`);
 * 3. a first line that is only a name — an actor's name, `\N[n]`, or a bracketed / colon-terminated short name;
 * 4. `Name: text` on the first line when Name is a known actor;
 * 5. the face graphic, when exactly one actor uses that face.
 */
object RmText {
    private val nameBox = Regex("""\\n[lrc]?<([^>]{1,40})>""", RegexOption.IGNORE_CASE)
    private val actorCode = Regex("""\\N\[(\d+)\]""", RegexOption.IGNORE_CASE)
    private val partyCode = Regex("""\\P\[(\d+)\]""", RegexOption.IGNORE_CASE)
    private val varCode = Regex("""\\V\[(\d+)\]""", RegexOption.IGNORE_CASE)
    private val bracketCode = Regex("""\\[A-Za-z]+\[[^\]]*\]""")
    private val angleCode = Regex("""\\[A-Za-z]+<[^>]*>""")
    private val symbolCode = Regex("""\\[{}.|!><^$]""")
    private val letterCode = Regex("""\\[A-Za-z]+""")
    private val bracketed = Regex("""^(?:【(.{1,30})】|\[(.{1,30})\]|<(.{1,30})>|「(.{1,30})」:?)$""")
    private val colonOnly = Regex("""^(.{1,24})[:：]$""")
    private val inlineName = Regex("""^([^:：]{1,24})[:：]\s*(.+)$""")

    /** Display text: actor/variable codes resolved, formatting codes removed. */
    fun clean(s: String, ctx: RmContext): String {
        var t = s.replace("\\\\", "\u0000")
        t = actorCode.replace(t) { ctx.actorName(it.groupValues[1].toInt()) }
        t = partyCode.replace(t) { "[party member ${it.groupValues[1]}]" }
        t = varCode.replace(t) { ctx.variableName(it.groupValues[1].toInt()) }
        t = nameBox.replace(t, "")
        t = bracketCode.replace(t, "")
        t = angleCode.replace(t, "")
        t = symbolCode.replace(t, "")
        t = letterCode.replace(t, "")
        return t.replace('\u0000', '\\').lines().joinToString("\n") { it.trim() }.trim()
    }

    /** Resolves a name that may itself contain `\N[n]`. */
    private fun nameToSpeaker(raw: String, ctx: RmContext): Speaker {
        val m = actorCode.matchEntire(raw.trim())
        if (m != null) return Speaker(actorId = m.groupValues[1].toInt())
        val name = clean(raw, ctx)
        if (name.isEmpty()) return Speaker.NONE
        ctx.actorByName(name)?.let { return Speaker(actorId = it.id) }
        return Speaker(name = name)
    }

    /**
     * @param lines raw message lines (401 parameters)
     * @return the speaker and the remaining raw lines (a name-only first line is removed)
     */
    fun speaker(
        lines: List<String>,
        faceName: String?,
        faceIndex: Int,
        mzSpeakerName: String?,
        ctx: RmContext,
    ): Pair<Speaker, List<String>> {
        if (!mzSpeakerName.isNullOrBlank()) return nameToSpeaker(mzSpeakerName, ctx) to lines

        val joined = lines.joinToString("\n")
        nameBox.find(joined)?.let { return nameToSpeaker(it.groupValues[1], ctx) to lines }

        if (lines.size >= 2) {
            val first = lines[0].trim()
            if (actorCode.matchEntire(first) != null) return nameToSpeaker(first, ctx) to lines.drop(1)
            val cleanFirst = clean(first, ctx)
            if (cleanFirst.isNotEmpty()) {
                ctx.actorByName(cleanFirst)?.let { return Speaker(actorId = it.id) to lines.drop(1) }
                bracketed.matchEntire(cleanFirst)?.let { m ->
                    val n = m.groupValues.drop(1).first { it.isNotEmpty() }
                    return nameToSpeaker(n, ctx) to lines.drop(1)
                }
                colonOnly.matchEntire(cleanFirst)?.let { m ->
                    return nameToSpeaker(m.groupValues[1], ctx) to lines.drop(1)
                }
            }
        }
        lines.firstOrNull()?.let { first ->
            inlineName.matchEntire(clean(first, ctx))?.let { m ->
                ctx.actorByName(m.groupValues[1])?.let { a ->
                    val rest = listOf(m.groupValues[2]) + lines.drop(1)
                    return Speaker(actorId = a.id) to rest
                }
            }
        }
        ctx.actorByFace(faceName, faceIndex)?.let { return Speaker(actorId = it.id) to lines }
        return Speaker.NONE to lines
    }
}
