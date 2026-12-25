package com.storyanalyser.domain

/**
 * Books: the words novels use for sex. Prose rarely uses the explicit vocabulary of adult games
 * ("he thrust himself inside her", "his manhood", "the wetness between her thighs"), so paragraphs
 * are also weighed with these phrases. [act] marks the sex itself, not only nudity or desire.
 */
object ProseLewd {
    private fun re(s: String) = Regex(s, RegexOption.IGNORE_CASE)

    private val acts = listOf(
        re("""\b(?:thrust|thrusting|thrusts|pushed|pushing|slid|sliding|eased|drove|plunged|buried)\s+(?:himself|herself|deep(?:er)?|hard(?:er)?|again)?\s*(?:inside|into)\s+(?:her|him)\b"""),
        re("""\b(?:he|she)\s+was\s+inside\s+(?:her|him)\b|\binside\s+her,?\s+(?:moving|thrusting|filling|hard)"""),
        re("""\bentered\s+her\b(?!\s+(?:room|chamber|tent|hall|house|solar|cell|presence|service))"""),
        re("""\b(?:took|take|taken|taking)\s+(?:her|his)\s+(?:maidenhead|virginity|maidenhood)\b|\bdeflower"""),
        re("""\b(?:spill(?:ed|ing|s)?|spent)\s+(?:his\s+|himself\s+)?(?:seed|inside)\b|\bhis\s+seed\b"""),
        re("""\b(?:(?:he|she|they)\s+climax(?:ed)?|(?:her|his)\s+climax|to\s+(?:a\s+)?climax|orgasm\w*|came\s+inside)\b"""),
        re("""\b(?:rode|riding|ride)\s+(?:him|her)\b(?!\s+(?:down|out|off|away|hard\s+for|through))|\bstraddl\w+\s+(?:him|her|his)\b"""),
        re("""\bmount(?:ed|ing|s)?\s+her\b(?=\s*(?:[,.;!?]|from\s+behind|again|like))"""),
        re("""\b(?:fuck(?:ed|ing|s)?|coupled\s+with\s+(?:her|him)|rutt(?:ed|ing)|swiv(?:ed|ing)|tupp(?:ed|ing))\b"""),
        re("""\b(?:her|his)\s+(?:legs|thighs)\s+(?:wrapped|locked|tight(?:ened)?)\s+around\s+(?:him|her|his)\b"""),
    )

    private val weights: List<Pair<Regex, Float>> = listOf(
        re("""\b(?:his|her|a\s+man's|the\s+man's)\s+(?:manhood|member|shaft|cock|prick|sex|womanhood|mound|cunt|quim|nether\s+lips)\b""") to 1.5f,
        re("""\b(?:between|parted|spread|opened)\s+(?:her|his)\s+(?:thighs|legs)\b|\bher\s+(?:thighs|legs)\s+(?:parted|spread|open(?:ed)?)\b""") to 1.0f,
        re("""\bwet(?:ness)?\b[^.]{0,40}\b(?:thighs|legs|sex|her)\b""") to 1.0f,
        re("""\bnipples?\b""") to 1.0f,
        re("""\b(?:kiss|kissed|kissing|licked|sucked|suckled|tongue)\b[^.]{0,30}\b(?:breasts?|nipples?|thighs|belly|between)\b""") to 1.0f,
        re("""\b(?:stroked|caressed|fondled|cupped|squeezed|kneaded|touched)\s+(?:her|his)\s+(?:breasts?|bottom|buttocks|thighs|sex|manhood|cock)\b""") to 1.0f,
        re("""\bbreasts?\b""") to 0.5f,
        re("""\b(?:naked|nude|undress(?:ed|ing)?|stripped|disrobed|unlaced)\b""") to 0.5f,
        re("""\b(?:moan(?:ed|s|ing)?|gasp(?:ed|s|ing)?|groan(?:ed|s|ing)?|whimper(?:ed|s|ing)?|cried\s+out)\b""") to 0.4f,
        re("""\b(?:lust|aroused|arousal|desire[ds]?|hungry\s+for\s+(?:him|her))\b""") to 0.3f,
        re("""\b(?:made|making|make)\s+love\s+to\s+(?:her|him)\b[^.]{0,60}\b(?:bed|naked|kiss)""") to 1.0f,
        re("""\b(?:bedded|bed\s+(?:her|him)|took\s+(?:her|him)\s+to\s+(?:bed|his\s+bed|her\s+bed))\b""") to 0.6f,
        re("""\b(?:both|were)\s+naked\b|\bsoft,?\s+wet\s+sounds\b""") to 1.0f,
        re("""\b(?:pushed|pressed|pinned)\s+her\s+(?:up\s+)?against\s+(?:a|the)\s+wall\b""") to 0.6f,
        re("""\b(?:hips?)\b[^.]{0,30}\b(?:moved|moving|rocking|rocked|bucking|bucked|ground|grinding|rose\s+to\s+meet)\b""") to 0.8f,
    )

    /** Bodies in a sexual way: genitals, nipples, between the thighs, two people naked together. */
    private val intimate = listOf(
        re("""\b(?:his|her|a\s+man's|the\s+man's)\s+(?:manhood|member|shaft|cock|prick|sex|womanhood|mound|cunt|quim)\b"""),
        re("""\bnipples?\b"""),
        re("""\b(?:between|parted|spread)\s+her\s+(?:thighs|legs)\b|\bwetness\b"""),
        re("""\b(?:both|were)\s+naked\b|\bnaked\s+(?:together|beneath\s+him|on\s+top|in\s+(?:his|her)\s+bed)\b|\bsoft,?\s+wet\s+sounds\b"""),
    )

    fun intimate(text: String): Boolean = intimate.any { it.containsMatchIn(text) }

    /** The sex itself: someone inside someone, love made, a climax. */
    fun act(text: String): Boolean = acts.any { it.containsMatchIn(text) }

    fun weight(text: String): Float {
        var w = 0f
        for ((r, v) in weights) if (r.containsMatchIn(text)) w += v
        if (act(text)) w += 1.5f
        return w
    }
}
