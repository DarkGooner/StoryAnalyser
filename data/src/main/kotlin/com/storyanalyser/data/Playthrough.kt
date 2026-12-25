package com.storyanalyser.data

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.storyanalyser.data.db.StoryDao
import com.storyanalyser.data.db.TimelineEntity
import com.storyanalyser.domain.TimelineKind

/** How menus are presented: gated by the reader's choices, or every menu as switchable tabs. */
enum class BranchMode { PLAYTHROUGH, ALL_BRANCHES }

/**
 * Reader state: chosen option per menu (by the menu's timeline seq) and the selected tab for
 * conditionals / all-branches menus. Index == option count means "skip" for a conditional.
 */
data class Selections(
    val choices: Map<Long, Int> = emptyMap(),
    val tabs: Map<Long, Int> = emptyMap(),
)

data class PlayOptions(
    val mode: BranchMode = BranchMode.PLAYTHROUGH,
    val narration: Boolean = true,
    val collapsed: Set<String> = emptySet(),
    val selections: Selections = Selections(),
    /** Show CGs / pictures inline (off: scene changes stay one-line markers). */
    val pictures: Boolean = true,
    /** Content-patch state: `if` blocks it decides follow it silently instead of showing tabs. */
    val patch: com.storyanalyser.domain.PatchFlags? = null,
)

/** One row of the reader. */
sealed interface PlayItem {
    val key: String

    data class Scene(val label: String, val title: String, val seq: Long, val lines: Int, val collapsed: Boolean) : PlayItem {
        override val key get() = "h$seq"
    }
    data class Line(val e: TimelineEntity) : PlayItem { override val key get() = "l${e.seq}" }
    data class Narration(val e: TimelineEntity) : PlayItem { override val key get() = "n${e.seq}" }
    data class Marker(val e: TimelineEntity) : PlayItem { override val key get() = "m${e.seq}" }

    /** A menu waiting for the reader; nothing after it is shown until they choose. */
    data class Pending(val menu: TimelineEntity, val options: List<TimelineEntity>) : PlayItem { override val key get() = "p${menu.seq}" }

    /** A menu already answered: shows the pick with a "Change" action. */
    data class Made(val menu: TimelineEntity, val option: TimelineEntity, val index: Int) : PlayItem { override val key get() = "c${menu.seq}" }

    /** A menu or conditional shown as tabs (all-branches mode, and `if` blocks). */
    data class Tabs(val head: TimelineEntity, val labels: List<String>, val selected: Int, val isCondition: Boolean) : PlayItem {
        override val key get() = "t${head.seq}"
    }
    data class Ref(val e: TimelineEntity) : PlayItem { override val key get() = "r${e.seq}" }

    /** A CG / picture shown at this point of the story. */
    data class Picture(
        val e: TimelineEntity, val asset: String, val poster: String? = null,
        /** Id of an animated image's frame list (see `GameRepository.animationFrames`), and its length. */
        val animation: Int? = null, val frameCount: Int = 0,
        /** The whole screen at this moment, when the game layers pictures (see [Stage]). */
        val stage: Stage? = null,
    ) : PlayItem {
        override val key get() = "g${e.seq}"
        val isVideo: Boolean get() = CgResolver.VIDEO.containsMatchIn(asset)
    }

    /** A screen composed of layered pictures: [w]×[h] game pixels, bottom layer first. */
    data class Stage(val w: Int, val h: Int, val layers: List<Layer>) {
        /** [origin] 0 = x/y is the top-left corner, 1 = the centre; scales in percent; opacity 0..255. */
        data class Layer(val asset: String, val origin: Int, val x: Float, val y: Float, val scaleX: Float, val scaleY: Float, val opacity: Int, val blend: Int)

        companion object {
            /** From a row's `;stage=W,H|o,x,y,sx,sy,a,b,asset|...`. */
            fun of(attrs: String?): Stage? {
                val v = attrs?.substringAfter(";stage=", "")?.substringBefore(';')?.ifEmpty { null } ?: return null
                val parts = v.split('|')
                val size = parts[0].split(',')
                val w = size.getOrNull(0)?.toIntOrNull() ?: return null
                val h = size.getOrNull(1)?.toIntOrNull() ?: return null
                val layers = parts.drop(1).mapNotNull { l ->
                    val f = l.split(',', limit = 8)
                    if (f.size < 8) return@mapNotNull null
                    Layer(f[7], f[0].toIntOrNull() ?: 0, f[1].toFloatOrNull() ?: 0f, f[2].toFloatOrNull() ?: 0f, f[3].toFloatOrNull() ?: 100f, f[4].toFloatOrNull() ?: 100f, f[5].toIntOrNull() ?: 255, f[6].toIntOrNull() ?: 0)
                }
                return if (layers.isEmpty()) null else Stage(w, h, layers)
            }
        }
    }

    /** Image-only alternatives of one moment (outfit / story-state variants): all of them. */
    data class Pictures(val head: TimelineEntity, val items: List<Picture>, val related: Boolean = false) : PlayItem {
        override val key get() = (if (related) "m" else "v") + head.seq
    }
    data class End(val seq: Long, val text: String) : PlayItem { override val key get() = "e$seq" }

    /** Another event that starts inside the one being read (a called scene, a jump from a choice). */
    data class EventLink(val event: StoryEvent) : PlayItem { override val key get() = "x${event.seq}" }
}

/** Reading one event: rows from [start] up to [end]; events starting inside are shown as links and skipped. */
data class EventBounds(val start: Long, val end: Long, val nested: Map<Long, StoryEvent> = emptyMap())

/** Where the walk stands: next seq to read and the branch frames to unwind (end → resume). */
data class WalkKey(val cursor: Long, val frames: List<Pair<Long, Long>> = emptyList())

data class WalkPage(val items: List<PlayItem>, val next: WalkKey?)

/**
 * Walks the stored timeline the way a reader plays it: inside a menu only the chosen option is
 * entered (then the walk resumes after the menu); an unanswered menu stops the walk. Conditionals
 * show the selected branch. Reads the table in chunks, so any game size streams in pages.
 */
class PlaythroughWalker(
    private val dao: StoryDao,
    private val gameId: Long,
    private val opts: PlayOptions,
    private val lineCounts: Map<String?, Int>,
    /** Story variables for `[name]` interpolation in text (empty: leave text as written). */
    private val vars: Map<String, String> = emptyMap(),
    private val bounds: EventBounds? = null,
) {
    private val filler = com.storyanalyser.data.reading.WordFiller(vars)
    private fun t(e: TimelineEntity): TimelineEntity =
        filler.fill(e.text).let { if (it == e.text) e else e.copy(text = it) }
    private val chunk = ArrayList<TimelineEntity>()
    private var chunkFrom = -1L

    private suspend fun rowAtOrAfter(seq: Long): TimelineEntity? {
        if (chunkFrom < 0 || seq < chunkFrom || chunk.isEmpty() || seq > chunk.last().seq) {
            chunk.clear()
            chunk += dao.timelineFrom(gameId, seq, 400)
            chunkFrom = seq
            if (chunk.isEmpty()) return null
        }
        // binary search inside the chunk
        var lo = 0; var hi = chunk.size - 1
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (chunk[mid].seq < seq) lo = mid + 1 else hi = mid
        }
        return chunk[lo].takeIf { it.seq >= seq } ?: run {
            chunk.clear(); chunk += dao.timelineFrom(gameId, seq, 400); chunkFrom = seq; chunk.firstOrNull()
        }
    }

    /**
     * Produces up to [limit] items from [key]. With [stopAt] the walk ends just before that seq
     * (used to compute the key for jumping), and [autoChoose] answers unanswered menus with their
     * first option, recording the picks in [picked].
     */
    suspend fun walk(
        key: WalkKey,
        limit: Int,
        stopAt: Long? = null,
        autoChoose: Boolean = false,
        picked: MutableMap<Long, Int>? = null,
        emit: Boolean = true,
    ): WalkPage {
        val out = ArrayList<PlayItem>()
        var cur = key.cursor
        val frames = key.frames.toMutableList()
        var collapsedLabel: String? = null
        var lastSpeaker: String? = null
        var lastPicture: String? = null
        fun pictureOf(r: TimelineEntity): String? {
            val a = r.attrs ?: return null
            if (!opts.pictures || !a.startsWith("img=") || a.contains(";sprite") || a.contains(";hide")) return null
            // a composed screen is a picture of its own: two moments with the same bottom layer differ
            return a.removePrefix("img=").substringBefore(';') + (a.substringAfter(";stage=", "").substringBefore(';').ifEmpty { null }?.let { "\u0000$it" } ?: "")
        }
        fun posterOf(r: TimelineEntity): String? = r.attrs?.substringAfter(";poster=", "")?.substringBefore(';')?.ifEmpty { null }
        fun pictureItem(r: TimelineEntity, pic: String): PlayItem.Picture {
            val a = r.attrs.orEmpty()
            val anim = a.substringAfter(";anim=", "").substringBefore(';').toIntOrNull()
            return PlayItem.Picture(r, pic.substringBefore('\u0000'), posterOf(r), anim, a.substringAfter(";frames=", "").substringBefore(';').toIntOrNull() ?: 0, PlayItem.Stage.of(a))
        }
        var produced = 0
        while (produced < limit) {
            while (frames.isNotEmpty() && cur >= frames.last().first) cur = frames.removeAt(frames.lastIndex).second
            if (stopAt != null && cur >= stopAt) return WalkPage(out, WalkKey(cur, frames))
            if (bounds != null && cur >= bounds.end) return WalkPage(out, null)
            val row = rowAtOrAfter(cur) ?: return WalkPage(out, null)
            if (bounds != null && row.seq >= bounds.end) return WalkPage(out, null)
            if (frames.isNotEmpty() && row.seq >= frames.last().first) { cur = row.seq; continue }
            if (stopAt != null && row.seq >= stopAt) return WalkPage(out, WalkKey(row.seq, frames))
            cur = row.seq + 1
            val kind = TimelineKind.entries.getOrNull(row.kind) ?: continue
            val hidden = collapsedLabel != null && row.label == collapsedLabel
            fun add(item: PlayItem) { if (emit) out += item; produced++ }
            /** Pictures of the same moment the scripts don't name directly (see GameScanner.placeUnshownMedia). */
            fun addMore(r: TimelineEntity) {
                val more = r.attrs?.substringAfter(";more=", "")?.substringBefore(';')?.split('|')?.filter { it.isNotEmpty() }.orEmpty()
                if (more.isNotEmpty()) add(PlayItem.Pictures(r, more.map { PlayItem.Picture(r, it) }, related = true))
            }
            when (kind) {
                TimelineKind.LABEL -> {
                    if (bounds != null) {
                        if (row.seq == bounds.start) continue // the event's own title is shown above the list
                        val inner = bounds.nested[row.seq]
                        if (inner != null) {
                            if (!hidden) add(PlayItem.EventLink(inner))
                            cur = maxOf(cur, inner.end)
                            continue
                        }
                    }
                    val name = row.label ?: row.text
                    val isCollapsed = name in opts.collapsed
                    collapsedLabel = if (isCollapsed) name else null
                    val lines = lineCounts[name] ?: 0
                    // Helper labels (`_call_x_21` return points) and labels without dialogue are plumbing.
                    if (isCollapsed || (!name.startsWith("_") && lines > 0)) add(PlayItem.Scene(name, row.text, row.seq, lines, isCollapsed))
                }
                TimelineKind.SAY -> {
                    // `extend` lines have no speaker of their own: they continue the previous one.
                    val r = if (row.speakerKey == null && lastSpeaker != null) row.copy(speakerKey = lastSpeaker) else row
                    if (r.speakerKey != null) lastSpeaker = r.speakerKey
                    if (!hidden) add(if (r.speakerKey == null) PlayItem.Narration(t(r)) else PlayItem.Line(t(r)))
                }
                TimelineKind.NARRATION -> if (!hidden && opts.narration) add(PlayItem.Narration(t(row)))
                TimelineKind.CODE -> if (!hidden) pictureOf(row)?.let { pic -> if (pic != lastPicture) { lastPicture = pic; add(pictureItem(row, pic)); addMore(row) } }
                TimelineKind.SCENE, TimelineKind.SHOW -> if (!hidden) {
                    val pic = pictureOf(row)
                    when {
                        pic != null -> if (pic != lastPicture) { lastPicture = pic; add(pictureItem(row, pic)); addMore(row) }
                        kind == TimelineKind.SCENE && row.text.isNotBlank() && !isPlainScene(row.text) -> add(PlayItem.Marker(row))
                    }
                }
                // links back to helper labels without dialogue (location cards, menus screens...) are noise
                TimelineKind.JUMP_REF, TimelineKind.CALL_REF -> if (!hidden && !row.text.startsWith("_") && (lineCounts.isEmpty() || (lineCounts[row.text] ?: 0) > 0)) add(PlayItem.Ref(row))
                TimelineKind.END -> {
                    add(PlayItem.End(row.seq, "End of script · return"))
                    if (opts.mode == BranchMode.PLAYTHROUGH) return WalkPage(out, null)
                }
                TimelineKind.SECTION -> {
                    // Content never reached from the start is not part of a play-through.
                    if (opts.mode == BranchMode.PLAYTHROUGH) {
                        if (out.lastOrNull() !is PlayItem.End) add(PlayItem.End(row.seq, "End of the reachable story"))
                        return WalkPage(out, null)
                    }
                    add(PlayItem.Marker(row))
                }
                TimelineKind.MENU -> {
                    val end = row.endSeq ?: continue
                    // The menu's question is shown inside the choice card, not again as a line above it.
                    val prev = out.lastOrNull()
                    if ((prev is PlayItem.Narration && prev.e.text == row.text) || (prev is PlayItem.Line && prev.e.text == row.text)) {
                        out.removeAt(out.lastIndex); produced--
                    }
                    val options = dao.children(gameId, row.seq, end, TimelineKind.OPTION.ordinal, row.depth + 1).map(::t)
                    if (options.isEmpty()) { cur = end; continue }
                    if (opts.mode == BranchMode.ALL_BRANCHES) {
                        val sel = (opts.selections.tabs[row.seq] ?: 0).coerceIn(0, options.lastIndex)
                        add(PlayItem.Tabs(row, options.map { it.text }, sel, isCondition = false))
                        frames += (options[sel].endSeq ?: end) to end
                        cur = options[sel].seq + 1
                    } else {
                        var sel = opts.selections.choices[row.seq]
                        if (sel == null && autoChoose) { sel = 0; picked?.put(row.seq, 0) }
                        if (sel == null) {
                            add(PlayItem.Pending(t(row), options))
                            return WalkPage(out, null)
                        }
                        val s = sel.coerceIn(0, options.lastIndex)
                        add(PlayItem.Made(t(row), options[s], s))
                        frames += (options[s].endSeq ?: end) to end
                        cur = options[s].seq + 1
                    }
                }
                TimelineKind.IF -> {
                    val end = row.endSeq ?: continue
                    val branches = dao.children(gameId, row.seq, end, TimelineKind.BRANCH.ordinal, row.depth + 1)
                    if (branches.isEmpty()) { cur = end; continue }
                    val hasElse = branches.last().text == "else"
                    val labels = branches.map { if (it.text == "else") "otherwise" else "if ${it.text}" } +
                        (if (hasElse) emptyList() else listOf("otherwise (skip)"))
                    val userSel = opts.selections.tabs[row.seq]
                    // Image-only alternatives: show every variant (nothing is skipped), then carry on after the block.
                    if (userSel == null && opts.pictures && row.attrs?.contains(";variants") == true) {
                        val pics = dao.timelineFrom(gameId, row.seq + 1, 2000).takeWhile { it.seq < end }
                            .filter { it.kind == TimelineKind.SCENE.ordinal || it.kind == TimelineKind.SHOW.ordinal || it.kind == TimelineKind.CODE.ordinal }
                            .mapNotNull { r -> pictureOf(r)?.let { pictureItem(r, it) } }.distinctBy { it.asset to it.stage }
                        if (pics.isNotEmpty() && !hidden) { add(PlayItem.Pictures(row, pics)); lastPicture = pics.last().asset }
                        cur = end
                        continue
                    }
                    // Patch flags and non-story plumbing (replay checks, image-only variants...) are followed silently.
                    val autoSel = if (userSel == null) opts.patch?.pick(branches.map { it.text })
                        ?: row.attrs?.takeIf { it.startsWith("auto=") }?.removePrefix("auto=")?.substringBefore(';')?.toIntOrNull() else null
                    val sel = (userSel ?: autoSel ?: 0).coerceIn(0, labels.lastIndex)
                    if (!hidden && autoSel == null) add(PlayItem.Tabs(row, labels, sel, isCondition = true))
                    if (sel < branches.size) {
                        frames += (branches[sel].endSeq ?: end) to end
                        cur = branches[sel].seq + 1
                    } else {
                        cur = end
                    }
                }
                else -> Unit // OPTION/BRANCH headers are consumed above; SHOW/CODE are not reader content
            }
        }
        return WalkPage(out, WalkKey(cur, frames))
    }
}

/** Forward-only paging over a walk. The reader starts at the beginning or at a computed jump key. */
class PlaythroughSource(
    private val walker: PlaythroughWalker,
    private val start: WalkKey,
) : PagingSource<WalkKey, PlayItem>() {
    override suspend fun load(params: LoadParams<WalkKey>): LoadResult<WalkKey, PlayItem> = try {
        val page = walker.walk(params.key ?: start, params.loadSize)
        LoadResult.Page(page.items, prevKey = null, nextKey = page.next)
    } catch (e: Exception) {
        LoadResult.Error(e)
    }

    override fun getRefreshKey(state: PagingState<WalkKey, PlayItem>): WalkKey? = null
}

/** `scene black`, `scene white`, `scene expression "#000"`: a cut to a plain colour, not a place. */
internal fun isPlainScene(text: String): Boolean {
    val t = text.trim().trim('"', '\'').lowercase()
    return t in setOf("black", "white", "bg black", "bg white", "#000", "#000000", "#fff", "#ffffff", "solid black", "blackscreen", "black_screen") ||
        t.startsWith("solid(") || Regex("""^#[0-9a-f]{3,8}$""").matches(t)
}
