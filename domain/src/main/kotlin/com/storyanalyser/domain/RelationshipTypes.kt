package com.storyanalyser.domain

/** Relationship categories used for edge colours, filters and the legend. */
enum class RelationType(val label: String) {
    FAMILY("Family"),
    ROMANCE("Love interest"),
    FRIEND("Friend"),
    ACQUAINTANCE("Acquaintance"),
    RIVAL("Rival"),
    /** Knows them; no strong relationship. */
    NEUTRAL("Knows");

    /** Name of a group of characters with this relation. */
    val plural: String get() = when (this) {
        FAMILY -> "Family"; ROMANCE -> "Love interests"; FRIEND -> "Friends"; ACQUAINTANCE -> "Acquaintances"; RIVAL -> "Rivals"; NEUTRAL -> "Knows"
    }

    val key: String get() = name.lowercase()

    companion object {
        fun of(key: String?): RelationType = entries.firstOrNull { it.key == key } ?: NEUTRAL

        private val family = setOf(
            "sister", "brother", "stepsister", "stepbrother", "step-sister", "step-brother",
            "half-sister", "half-brother", "twin", "twin sister", "twin brother", "step-sibling",
            "stepmother", "stepfather", "step-mother", "step-father", "mother", "father", "parent",
            "daughter", "son", "child", "stepdaughter", "stepson", "stepchild",
            "aunt", "uncle", "cousin", "niece", "nephew",
            "grandmother", "grandfather", "granddaughter", "grandson", "grandchild",
            "great-grandmother", "great-grandfather", "great-granddaughter", "great-grandson",
            "mother-in-law", "father-in-law", "sister-in-law", "brother-in-law", "daughter-in-law", "son-in-law",
            "family", "sibling",
        )
        private val romance = setOf(
            "love interest", "wife", "husband", "girlfriend", "boyfriend", "fiancé(e)", "fiancee", "fiance", "crush", "partner",
            "lover", "first love", "romance", "spouse", "ex", "ex-girlfriend", "ex-boyfriend", "ex-wife", "ex-husband",
        )
        private val friend = setOf(
            "friend", "best friend", "classmate", "roommate", "childhood friend", "buddy", "ally",
            "companion", "teammate", "party member", "senpai", "kouhai",
        )
        private val rival = setOf("rival", "enemy", "nemesis", "old rival", "antagonist", "archrival")
        private val acquaintance = listOf(
            "acquaintance", "coworker", "co-worker", "colleague", "boss", "employer", "employee", "manager", "neighbour", "neighbor",
            "teacher", "student", "professor", "sensei", "shishou", "landlord", "landlady", "tenant", "client", "customer", "doctor", "patient",
            "mentor", "coach", "trainer", "assistant", "secretary", "agent", "photographer", "model", "maid", "butler", "servant", "subordinate",
            "master", "mistress",
        )
        private val romanceWords = Regex("""\b(lover|love interest|girlfriend|boyfriend|crush|fianc\w*|romance|romantic|affair|sex(ual)?|intimate|wife|husband|spouse|partner|harem|mistress)\b""")
        private val familyWords = Regex("""\b(step-?|half-?|great-?)?(sister|brother|mother|father|mom|mum|dad|daughter|son|aunt|uncle|cousin|niece|nephew|sibling|parent|child|grand\w*|twin|in-law|family)\b""")

        /** Best-effort category for a free-text label (user labels are matched by their words). */
        fun guess(label: String): RelationType {
            val l = label.trim().lowercase()
            return when {
                l in family || family.any { l.endsWith(" $it") || l.startsWith("$it ") } -> FAMILY
                l in romance || romance.any { l.contains(it) && it.length > 3 } -> ROMANCE
                l in rival || l.contains("rival") || l.contains("enemy") -> RIVAL
                l in friend || l.contains("friend") -> FRIEND
                acquaintance.any { l == it || l.contains(it) } -> ACQUAINTANCE
                else -> NEUTRAL
            }
        }

        /**
         * Every category a label speaks of: "Stepsister & lover" is family and a love interest
         * (some stories have relationships inside the family; both show up).
         */
        fun guessAll(label: String): Set<RelationType> {
            val l = label.trim().lowercase()
            val out = LinkedHashSet<RelationType>()
            out += guess(l)
            if (familyWords.containsMatchIn(l)) out += FAMILY
            if (romanceWords.containsMatchIn(l) && !l.startsWith("ex") && "ex-" !in l) out += ROMANCE
            if (out.size > 1) out -= NEUTRAL
            return out
        }
    }
}
