package com.storyanalyser.data.ai

/**
 * Books: the model decides who says the quotations the book reader could only guess. It reads a
 * stretch of the chapter (narration, attributed lines and the guessed ones marked [Qn]) and names
 * a speaker from the cast for each [Qn].
 */
object SpeakerCheck {
    /** One line of a passage: [speaker] the known speaker's name (null for narration), [ask] its [Qn] number when guessed. */
    data class Line(val text: String, val speaker: String?, val ask: Int?)

    fun prompt(cast: List<String>, lines: List<Line>): String {
        val body = StringBuilder()
        for (l in lines) {
            when {
                l.ask != null -> body.append("[Q").append(l.ask).append("] “").append(l.text).append("”\n")
                l.speaker != null -> body.append(l.speaker).append(": “").append(l.text).append("”\n")
                else -> body.append(l.text).append('\n')
            }
        }
        return """
            |Below is a passage from a novel, with its narration and dialogue. Lines with a known speaker start with the name.
            |For every line marked [Qn], decide who says it, using the narration and the turn-taking of the conversation.
            |Pick the name from this cast list, or "unknown" if no one in the list says it:
            |${cast.joinToString(", ")}
            |Reply with JSON only, for example {"Q1": "Anna", "Q2": "Tom"}.
            |
            |PASSAGE:
            |$body
        """.trimMargin()
    }

    suspend fun check(ep: AiEndpoint, cast: List<String>, lines: List<Line>): Map<Int, String>? {
        val answer = runCatching {
            AiClient.complete(
                // a short labelling task: thinking only slows it down and can use up the answer's room
                ep.copy(reasoning = "off"),
                listOf(ChatMessage("system", "You attribute quotations in novels to their speakers. Reply with JSON only."), ChatMessage("user", prompt(cast, lines))),
                temperature = 0.1f, maxTokens = 2048,
            )
        }.getOrNull() ?: return null
        return parse(answer)
    }

    private val pair = Regex(""""\s*[Qq]?(\d+)\s*"\s*:\s*"([^"]*)"""")

    fun parse(answer: String): Map<Int, String>? {
        val text = AiClient.stripThinking(answer)
        if ('{' !in text) return null
        val out = HashMap<Int, String>()
        for (m in pair.findAll(text)) {
            val v = m.groupValues[2].trim()
            if (v.isNotEmpty()) out[m.groupValues[1].toInt()] = v
        }
        return out.takeIf { it.isNotEmpty() }
    }
}
