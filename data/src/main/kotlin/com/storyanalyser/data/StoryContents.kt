package com.storyanalyser.data

/**
 * A scene of the story as the reader sees it: one label's own dialogue, from where it starts until
 * it ends or jumps away. Events nested inside it (a label it calls, or jumps to from inside a
 * choice) are separate events, shown as links.
 */
data class StoryEvent(
    val index: Int,
    val seq: Long,
    val end: Long,
    val label: String,
    val title: String,
    val lines: Int,
    val group: Int,
    /** False for content the flow from `start` never reaches (extras, cut content, replays). */
    val reached: Boolean,
    /** Speakers by how much they talk here. */
    val speakers: List<String> = emptyList(),
    /** First picture shown in the event (a still; a video's poster). */
    val picture: String? = null,
)

/** Episode / chapter / day, script file or label family the events are listed under. */
data class EventGroup(val index: Int, val title: String, val events: List<StoryEvent>) {
    val lines: Int get() = events.sumOf { it.lines }
    val reached: Boolean get() = events.any { it.reached }
}

class StoryContents(val groups: List<EventGroup>) {
    val events: List<StoryEvent> = groups.flatMap { it.events }.sortedBy { it.seq }
    private val byLabel = events.associateBy { it.label }
    private val bySeq = events.associateBy { it.seq }

    fun byLabel(label: String?): StoryEvent? = label?.let { byLabel[it] }
    fun at(seq: Long): StoryEvent? = bySeq[seq]

    /** The innermost event whose own range holds [seq]. */
    fun containing(seq: Long): StoryEvent? {
        var lo = 0; var hi = events.size - 1; var at = -1
        while (lo <= hi) { val m = (lo + hi) / 2; if (events[m].seq <= seq) { at = m; lo = m + 1 } else hi = m - 1 }
        var i = at
        while (i >= 0) { if (events[i].end > seq) return events[i]; i-- }
        return events.getOrNull(at)
    }

    /** Neighbours in reading order (by position in the story). */
    fun previous(e: StoryEvent): StoryEvent? = events.getOrNull(events.indexOf(e) - 1)
    fun next(e: StoryEvent): StoryEvent? = events.getOrNull(events.indexOf(e) + 1)

    /** Events whose range starts inside [e] (shown as links while reading [e]). */
    fun nestedIn(e: StoryEvent): Map<Long, StoryEvent> =
        events.filter { it.seq > e.seq && it.seq < e.end }.associateBy { it.seq }

    companion object {
        private val MAJOR = Regex("""(?i)^(ep|episode|chapter|chap|ch|day|act|part|week|month|season|book|arc)[ _.-]?0*(\d{1,3})(?:$|[ _.-]?[a-z]?$)""")
        private val WORD = mapOf(
            "ep" to "Episode", "episode" to "Episode", "chapter" to "Chapter", "chap" to "Chapter", "ch" to "Chapter",
            "day" to "Day", "act" to "Act", "part" to "Part", "week" to "Week", "month" to "Month", "season" to "Season", "book" to "Book", "arc" to "Arc",
        )

        /**
         * Builds the table of contents. Groups, first that fits the game:
         * 1. labels named like episodes / chapters / days (`ep03`, `chapter_2`, `day 5`) — each starts a group;
         * 2. script files (`script_loc/loc10_school.rpy` → "Loc 10 school"), when there are several;
         * 3. label families (`ep1_bar`, `ep1_home` → "Ep 1"), when that gives a sensible number of groups;
         * 4. one group.
         *
         * @param labels LABEL rows of the timeline (seq order) with their extents in `endSeq`
         * @param lineCounts dialogue lines directly in each label
         * @param section seq of the "not reached from the start" marker, if any
         * @param files label name → script path
         */
        fun build(
            labels: List<com.storyanalyser.data.db.TimelineEntity>,
            lineCounts: Map<String?, Int>,
            section: Long?,
            maxSeq: Long,
            files: Map<String, String>,
            speakers: Map<String, List<String>> = emptyMap(),
            pictures: Map<String, String> = emptyMap(),
        ): StoryContents {
            val rows = labels.sortedBy { it.seq }.filter { r ->
                val name = r.label ?: r.text
                !name.startsWith("_") && (lineCounts[name] ?: 0) > 0
            }
            if (rows.isEmpty()) return StoryContents(emptyList())
            val starts = rows.map { it.seq }
            fun fallbackEnd(i: Int): Long {
                val next = starts.getOrNull(i + 1) ?: (maxSeq + 1)
                return if (section != null && rows[i].seq < section && section < next) section else next
            }
            data class Raw(val row: com.storyanalyser.data.db.TimelineEntity, val name: String, val end: Long)
            val raws = rows.mapIndexed { i, r -> Raw(r, r.label ?: r.text, r.endSeq?.takeIf { it > r.seq } ?: fallbackEnd(i)) }

            // ---- grouping
            val keys: List<String>
            val titles = LinkedHashMap<String, String>()
            // episode-like labels mark where a group starts, even when they hold no dialogue themselves
            val majorStarts = labels.sortedBy { it.seq }.mapNotNull { r ->
                val name = (r.label ?: r.text).trim()
                MAJOR.find(name)?.let { m -> r.seq to "${WORD[m.groupValues[1].lowercase()] ?: "Part"} ${m.groupValues[2].toInt()}" }
            }.distinctBy { it.second }.sortedBy { it.first }
            if (majorStarts.size >= 2) {
                titles["_pre"] = "Before it begins"
                keys = raws.map { r ->
                    var k = "_pre"
                    for ((seq, title) in majorStarts) { if (seq <= r.row.seq) k = title else break }
                    titles.putIfAbsent(k, k)
                    k
                }
            } else {
                val byFile = raws.map { files[it.name] ?: "" }
                val distinctFiles = byFile.filter { it.isNotEmpty() }.toSet()
                val families = raws.map { family(it.name) }
                val familyCount = families.toSet().size
                when {
                    distinctFiles.size >= 2 -> {
                        keys = byFile.map { it.ifEmpty { "_other" } }
                        keys.forEach { k -> titles.putIfAbsent(k, if (k == "_other") "Other scenes" else fileTitle(k)) }
                    }
                    familyCount in 2..80 && familyCount * 3 <= raws.size -> {
                        keys = families
                        keys.forEach { k -> titles.putIfAbsent(k, humanize(k)) }
                    }
                    else -> {
                        keys = raws.map { "_all" }
                        titles["_all"] = "Story"
                    }
                }
            }

            // groups in order of first appearance; unreached-only groups after reached ones
            val order = LinkedHashMap<String, MutableList<Int>>()
            raws.indices.forEach { i -> order.getOrPut(keys[i]) { ArrayList() } += i }
            fun reached(r: Raw) = section == null || r.row.seq < section
            val sorted = order.entries.sortedWith(compareBy({ e -> if (e.value.any { reached(raws[it]) }) 0 else 1 }, { e -> raws[e.value.first()].row.seq }))
            val groups = ArrayList<EventGroup>()
            var idx = 0
            sorted.forEachIndexed { gi, (k, members) ->
                val evs = members.map { i ->
                    val r = raws[i]
                    StoryEvent(
                        index = idx++, seq = r.row.seq, end = r.end, label = r.name, title = eventTitle(r.row.text, r.name),
                        lines = lineCounts[r.name] ?: 0, group = gi, reached = reached(r),
                        speakers = speakers[r.name].orEmpty(), picture = pictures[r.name],
                    )
                }
                groups += EventGroup(gi, titles[k] ?: humanize(k), evs)
            }
            return StoryContents(groups)
        }

        /** `ep1_bar_night` → `ep1`; `loc21_charlo_tea` → `loc21`; `Chapter2Start` → `chapter2`. */
        internal fun family(name: String): String {
            val n = name.trim()
            val head = n.split('_', ' ', '.', '-').firstOrNull { it.isNotEmpty() } ?: n
            val camel = Regex("""^[A-Za-z]+\d*""").find(head)?.value ?: head
            return camel.lowercase()
        }

        /** `game/script_loc/loc10_school.rpy` → "Loc 10 school". */
        internal fun fileTitle(path: String): String = humanize(path.substringAfterLast('/').substringAfterLast('!').substringBeforeLast('.'))

        internal fun humanize(s: String): String {
            val t = s.replace(Regex("""([a-z])([A-Z])"""), "$1 $2")
                .replace(Regex("""([A-Za-z])(\d)"""), "$1 $2")
                .replace(Regex("""(\d)([A-Za-z])"""), "$1 $2")
                .replace(Regex("""[_\-.]+"""), " ").replace(Regex("""\s+"""), " ").trim()
            return t.replaceFirstChar { it.uppercase() }
        }

        /** A label's display title: its own title when it has one, else its name made readable. */
        internal fun eventTitle(text: String, name: String): String = if (text.isNotBlank() && text != name) text else humanize(name)
    }
}

/** Display names for folders and labels. */
object StoryContentsNames {
    fun humanize(s: String): String = StoryContents.humanize(s)
}
