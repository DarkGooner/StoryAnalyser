package com.storyanalyser.data

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.sqlite.db.SimpleSQLiteQuery
import com.storyanalyser.data.db.CharacterEntity
import com.storyanalyser.data.db.DialogueLineEntity
import com.storyanalyser.data.db.FileRow
import com.storyanalyser.data.db.FtsCallback
import com.storyanalyser.data.db.GameEntity
import com.storyanalyser.data.db.RelationshipEntity
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.data.db.TimelineEntity
import com.storyanalyser.domain.TimelineKind

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.emitAll

/**
 * UI-facing read access. Every list is paged by key (id or seq), never by OFFSET, so scrolling
 * deep into a million-row table costs the same as the first page.
 */
class GameRepository(private val db: StoryDatabase, private val irStore: com.storyanalyser.data.scan.IrStore) {
    private val dao = db.readDao()
    private val story = db.storyDao()
    private val lineCountCache = java.util.concurrent.ConcurrentHashMap<Long, Map<String?, Int>>()

    private val sayKinds = listOf(TimelineKind.SAY.ordinal, TimelineKind.NARRATION.ordinal)

    // ---- play-through reader -------------------------------------------------------------------

    private suspend fun lineCounts(gameId: Long): Map<String?, Int> = lineCountCache.getOrPut(gameId) {
        story.lineCountsByLabel(gameId, sayKinds).associate { it.label to it.n }
    }

    /** Clears per-game caches after a rescan. */
    fun invalidate(gameId: Long) { lineCountCache.remove(gameId); mediaCache.remove(gameId); outlineCache.remove(gameId); contentsCache.remove(gameId); animCache.remove(gameId); speakerSeqCache.remove(gameId) }

    /** Lets go of everything kept only for speed; it is read again when needed. */
    fun trim() { listOf(lineCountCache, mediaCache, outlineCache, contentsCache, animCache, speakerSeqCache, pageCache).forEach { it.clear() } }

    /** [initialLoad]: items to load at once (large enough to reach an item the reader must stay on). */
    fun playthrough(gameId: Long, opts: PlayOptions, start: WalkKey = WalkKey(0), initialLoad: Int = 120, bounds: EventBounds? = null): Flow<PagingData<PlayItem>> = kotlinx.coroutines.flow.flow {
        val counts = lineCounts(gameId)
        val vars = withContext(Dispatchers.IO) { irStore.readVars(gameId) }
        emitAll(
            Pager(PagingConfig(pageSize = 60, prefetchDistance = 120, enablePlaceholders = false, initialLoadSize = initialLoad.coerceIn(120, 20_000))) {
                // A fresh walker per source: walkers keep a small read-ahead chunk.
                PlaythroughSource(PlaythroughWalker(story, gameId, opts, counts, vars, bounds), start)
            }.flow,
        )
    }

    suspend fun warmUp(gameId: Long) { lineCounts(gameId) }

    // ---- animated images ------------------------------------------------------------------------

    private val animCache = java.util.concurrent.ConcurrentHashMap<Long, Map<Int, List<String>>>()

    /** The frames of an animated image shown in the timeline (`PlayItem.Picture.animation`). */
    suspend fun animationFrames(gameId: Long, id: Int): List<String> =
        (animCache[gameId] ?: withContext(Dispatchers.IO) { irStore.readAnimations(gameId) }.also { animCache[gameId] = it })[id].orEmpty()

    /** Pictures the story never shows, by folder (galleries, bonus art, phone pictures...). */
    suspend fun gallery(gameId: Long): Map<String, List<String>> = withContext(Dispatchers.IO) { irStore.readGallery(gameId) }

    // ---- books ----------------------------------------------------------------------------------

    private val pageCache = java.util.concurrent.ConcurrentHashMap<Long, Pair<Long, java.util.TreeMap<Long, Int>>>()

    /** Books: the page a timeline entry is on, or null for games. */
    suspend fun pageOf(gameId: Long, seq: Long): Int? {
        val stamp = java.io.File(irStore.dir(gameId), "pages.tsv").lastModified()
        val m = pageCache[gameId]?.takeIf { it.first == stamp }?.second
            ?: withContext(Dispatchers.IO) { irStore.readPages(gameId) }.also { pageCache[gameId] = stamp to it }
        return m.floorEntry(seq)?.value
    }

    /** Books: first and last page of the timeline stretch [from, to]. */
    suspend fun pageRange(gameId: Long, from: Long, to: Long): IntRange? {
        val a = pageOf(gameId, from) ?: return null
        val b = pageOf(gameId, to) ?: a
        return minOf(a, b)..maxOf(a, b)
    }

    fun forgetPages(gameId: Long) { pageCache.remove(gameId) }

    /** One saved stretch of a book: timeline [start, end], its pages and a title. */
    data class SavedPages(val start: Long, val end: Long, val pages: IntRange, val title: String)

    suspend fun savedPages(gameId: Long): List<SavedPages> = withContext(Dispatchers.IO) {
        irStore.readSavedPages(gameId).mapNotNull { l ->
            val p = l.split('\t')
            if (p.size < 5) null else SavedPages(p[0].toLong(), p[1].toLong(), p[2].toInt()..p[3].toInt(), p[4])
        }
    }

    suspend fun setSaved(gameId: Long, s: SavedPages, saved: Boolean) = withContext(Dispatchers.IO) {
        val keep = irStore.readSavedPages(gameId).filter { it.substringBefore('\t') != s.start.toString() }
        irStore.writeSavedPages(gameId, if (saved) keep + "${s.start}\t${s.end}\t${s.pages.first}\t${s.pages.last}\t${s.title.replace('\t', ' ')}" else keep)
    }

    // ---- adult scenes ----------------------------------------------------------------------------

    /** The AI's reading of the story for its adult scenes, or null when it wasn't started. */
    suspend fun adultNotes(gameId: Long): com.storyanalyser.data.reading.AdultNotes? = withContext(Dispatchers.IO) { com.storyanalyser.data.reading.AdultNotes.fromJson(irStore.readAdultNotes(gameId)) }

    /**
     * The story's adult scenes in story order: the ones the AI found once it has read the story, until
     * then the phone's quick look; minus those the user removed, plus those they marked.
     */
    suspend fun adultScenes(gameId: Long): List<AdultScene> = withContext(Dispatchers.IO) {
        val edits = irStore.readAdultEdits(gameId)
        val removed = edits.filter { it.startsWith("-") }.mapNotNull { it.drop(1).toLongOrNull() }.toSet()
        val notes = com.storyanalyser.data.reading.AdultNotes.fromJson(irStore.readAdultNotes(gameId))
        val read = notes?.takeIf { it.complete }
        val found = (read?.scenes ?: irStore.readAdultScenes(gameId)).filter { s -> removed.none { if (read != null) it in s.start..s.end else it == s.start } }
        val added = edits.filter { it.startsWith("+") }.mapNotNull { l ->
            val p = l.drop(1).split('\t')
            val a = p[0].toLongOrNull() ?: return@mapNotNull null
            val e = p.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
            if (found.any { a in it.start..it.end }) return@mapNotNull null
            val rows = db.scanDao().timelineChunk(gameId, a, listOf(TimelineKind.SAY.ordinal, TimelineKind.NARRATION.ordinal), 2000).filter { it.seq <= e }
            val people = rows.mapNotNull { it.speakerKey }.distinct()
            AdultScene(a, e, 0f, true, setOf("user"), p.getOrNull(2)?.split(',')?.filter { it.isNotEmpty() }?.toSet().orEmpty(), people.take(8), rows.size)
        }
        (found + added).sortedBy { it.start }
    }

    /** Records the user's correction ("-start", "+start\tend"); kept across re-analysis. */
    suspend fun editAdultScenes(gameId: Long, line: String) = withContext(Dispatchers.IO) {
        val key = line.take(1) + line.drop(1).substringBefore('\t')
        val keep = irStore.readAdultEdits(gameId).filter { (it.take(1) + it.drop(1).substringBefore('\t')) != key }
        irStore.writeAdultEdits(gameId, keep + line)
    }

    /** A picture or video of the game for the gallery: [seq] where the story shows it (-1: not in the story). */
    data class GalleryPicture(val seq: Long, val asset: String, val poster: String?, val folder: String?)

    /**
     * Every picture and video the story shows, in story order (each once), with the extra pictures
     * of each moment right after it; then the ones the story never shows, by folder.
     */
    suspend fun galleryPictures(gameId: Long): Pair<List<GalleryPicture>, List<GalleryPicture>> = withContext(Dispatchers.IO) {
        val seen = HashSet<String>()
        val story = ArrayList<GalleryPicture>()
        var from = 0L
        val kinds = listOf(TimelineKind.SCENE.ordinal, TimelineKind.SHOW.ordinal)
        while (true) {
            val chunk = db.scanDao().timelineChunk(gameId, from, kinds, 5000)
            if (chunk.isEmpty()) break
            for (r in chunk) {
                val a = r.attrs ?: continue
                if (!a.startsWith("img=") || ";sprite" in a) continue
                val img = a.removePrefix("img=").substringBefore(';')
                val poster = a.substringAfter(";poster=", "").substringBefore(';').ifEmpty { null }
                if (";hide" !in a && seen.add(img)) story += GalleryPicture(r.seq, img, poster, null)
                // a composed screen: its layers too
                a.substringAfter(";stage=", "").substringBefore(';').split('|').drop(1).forEach { l ->
                    l.split(',', limit = 8).getOrNull(7)?.let { if (seen.add(it)) story += GalleryPicture(r.seq, it, null, null) }
                }
                a.substringAfter(";more=", "").substringBefore(';').split('|').filter { it.isNotEmpty() }.forEach { m ->
                    if (seen.add(m)) story += GalleryPicture(r.seq, m, null, null)
                }
            }
            from = chunk.last().seq + 1
        }
        val extras = irStore.readGallery(gameId).flatMap { (folder, files) -> files.filter { seen.add(it) }.map { GalleryPicture(-1, it, null, folder) } }
        story to extras
    }

    /** One picture or video file for the folder gallery. [seq]: where the story shows it, -1 when it doesn't. */
    data class MediaFile(val path: String, val size: Long, val video: Boolean, val seq: Long, val poster: String?) {
        val name: String get() = path.substringAfterLast('/')
        val folder: String get() = path.substringBeforeLast('/', "")
    }

    private val LOOK_BACK = 60L
    private val mediaCache = java.util.concurrent.ConcurrentHashMap<Long, List<MediaFile>>()

    /** Every picture and video file of the game, by path: nothing is filtered out. */
    suspend fun allMedia(gameId: Long): List<MediaFile> = mediaCache[gameId] ?: withContext(Dispatchers.IO) {
        val shown = galleryPictures(gameId).first.associateBy { it.asset }
        val paths = db.scanDao().allAssets(gameId)
        val stills = paths.filter { com.storyanalyser.core.model.AssetKinds.classify(it.path) == com.storyanalyser.core.model.AssetKind.IMAGE }
            .groupBy { it.path.substringAfterLast('/').substringBeforeLast('.').lowercase() }
        paths.mapNotNull { a ->
            val k = com.storyanalyser.core.model.AssetKinds.classify(a.path)
            // book pages and drawn pictures have no file ending; everything listed is a picture or a video
            val video = k == com.storyanalyser.core.model.AssetKind.VIDEO
            if (k == com.storyanalyser.core.model.AssetKind.AUDIO) return@mapNotNull null
            val s = shown[a.path]
            MediaFile(a.path, a.size, video, s?.seq ?: -1, if (video) s?.poster ?: stills[a.path.substringAfterLast('/').substringBeforeLast('.').lowercase()]?.firstOrNull()?.path else null)
        }.also { mediaCache[gameId] = it }
    }

    suspend fun setup(gameId: Long) = withContext(Dispatchers.IO) { irStore.readSetup(gameId) }
    /** Keeps the player's own words and relationships, set before the story is read; text and names follow at once. */
    suspend fun saveSetup(gameId: Long, words: Map<String, String>, scanner: com.storyanalyser.data.scan.GameScanner, asked: Map<String, String> = emptyMap(), was: Map<String, String> = emptyMap()) {
        withContext(Dispatchers.IO) { irStore.writeSetup(gameId, com.storyanalyser.data.reading.StorySetup(words, true, asked, was)) }
        scanner.applySetup(gameId)
    }

    /** What the AI model noted while reading the story, or null when it wasn't read. */
    suspend fun storyNotes(gameId: Long): com.storyanalyser.data.reading.StoryNotes? = withContext(Dispatchers.IO) { com.storyanalyser.data.reading.StoryNotes.fromJson(irStore.readStoryNotes(gameId)) }

    /** What stands for a scene in a list: a picture, or a video ([poster]: a still the game has for it). */
    data class ScenePicture(val path: String, val video: Boolean, val poster: String? = null)

    /**
     * The picture of a stretch of the story: the first still shown in it, else its first video, else
     * what was already on screen when it began. Null when the screen is empty or black.
     */
    suspend fun scenePicture(gameId: Long, start: Long, end: Long): ScenePicture? = withContext(Dispatchers.IO) {
        val kinds = listOf(TimelineKind.SCENE.ordinal, TimelineKind.SHOW.ordinal)
        fun of(attrs: String?): ScenePicture? {
            val a = attrs?.takeIf { it.startsWith("img=") && ";sprite" !in it && ";hide" !in it } ?: return null
            val path = a.removePrefix("img=").substringBefore(';')
            return ScenePicture(path, CgResolver.VIDEO.containsMatchIn(path), a.substringAfter(";poster=", "").substringBefore(';').ifEmpty { null })
        }
        val shown = db.scanDao().timelineChunk(gameId, start, kinds, 60).filter { it.seq <= end }.mapNotNull { of(it.attrs) }
        shown.firstOrNull { !it.video } ?: shown.firstOrNull() ?: run {
            // the last thing put on screen shortly before; a sprite over it doesn't replace it
            val before = db.scanDao().timelineChunk(gameId, (start - LOOK_BACK).coerceAtLeast(0), kinds, LOOK_BACK.toInt()).filter { it.seq < start && ";sprite" !in it.attrs.orEmpty() }
            of(before.lastOrNull()?.attrs)
        }
    }

    /** The lines of a stretch of the story (for the AI check). */
    suspend fun linesBetween(gameId: Long, start: Long, end: Long, limit: Int = 400): List<com.storyanalyser.data.db.TimelineEntity> = withContext(Dispatchers.IO) {
        db.scanDao().timelineChunk(gameId, start, listOf(TimelineKind.SAY.ordinal, TimelineKind.NARRATION.ordinal), limit).takeWhile { it.seq <= end }
    }

    // ---- table of contents (events grouped by episode / chapter / file) -------------------------

    private val contentsCache = java.util.concurrent.ConcurrentHashMap<Long, StoryContents>()

    suspend fun contents(gameId: Long): StoryContents = contentsCache[gameId] ?: withContext(Dispatchers.IO) {
        val scan = db.scanDao()
        val labels = story.labelEntries(gameId, TimelineKind.LABEL.ordinal, "%", 200_000)
        val section = story.timelineRaw(SimpleSQLiteQuery("SELECT * FROM timeline WHERE game_id = ? AND kind = ? ORDER BY seq LIMIT 1", arrayOf<Any>(gameId, TimelineKind.SECTION.ordinal))).firstOrNull()?.seq
        val files = scan.labelLocations(gameId).associate { it.name to it.scriptPath }
        val speakers = HashMap<String, MutableList<Pair<String, Int>>>()
        story.countsRaw(SimpleSQLiteQuery(
            "SELECT label || char(31) || speaker_key AS k, COUNT(*) AS n FROM timeline WHERE game_id = ? AND kind = ? AND speaker_key IS NOT NULL AND label IS NOT NULL GROUP BY label, speaker_key",
            arrayOf<Any>(gameId, TimelineKind.SAY.ordinal),
        )).forEach { kc -> val k = kc.k ?: return@forEach; speakers.getOrPut(k.substringBefore('\u001f')) { ArrayList() } += k.substringAfter('\u001f') to kc.n }
        // first still of each event (a video's poster stands in for the video)
        val pictures = HashMap<String, String>()
        story.labelAttrsRaw(SimpleSQLiteQuery(
            "SELECT label, attrs, seq FROM timeline WHERE game_id = ? AND attrs LIKE 'img=%' AND attrs NOT LIKE '%;sprite%' AND attrs NOT LIKE '%;hide%' AND label IS NOT NULL ORDER BY seq",
            arrayOf<Any>(gameId),
        )).forEach { r ->
            val label = r.label ?: return@forEach
            if (label in pictures) return@forEach
            val a = r.attrs ?: return@forEach
            val img = a.removePrefix("img=").substringBefore(';')
            val still = if (CgResolver.VIDEO.containsMatchIn(img)) a.substringAfter(";poster=", "").substringBefore(';').ifEmpty { null } else img
            if (still != null) pictures[label] = still
        }
        StoryContents.build(
            labels, lineCounts(gameId), section, scan.maxSeq(gameId), files,
            speakers.mapValues { (_, v) -> v.sortedByDescending { it.second }.map { it.first } }, pictures,
        ).also { contentsCache[gameId] = it }
    }

    /**
     * Opening [event] at [targetSeq]: answers the choices inside the event that lead to the target
     * (and earlier unanswered ones with their first option), and says how many reader items come
     * before it, so the list can open scrolled to it. Null when the target can't be shown.
     */
    suspend fun eventJump(gameId: Long, opts: PlayOptions, event: StoryEvent, bounds: EventBounds, targetSeq: Long): Pair<Selections, Int>? {
        val choices = opts.selections.choices.toMutableMap()
        val tabs = opts.selections.tabs.toMutableMap()
        for (h in story.enclosing(gameId, targetSeq, listOf(TimelineKind.MENU.ordinal, TimelineKind.IF.ordinal))) {
            if (h.seq < event.seq) continue
            val isMenu = h.kind == TimelineKind.MENU.ordinal
            val kids = story.children(gameId, h.seq, h.endSeq ?: continue, if (isMenu) TimelineKind.OPTION.ordinal else TimelineKind.BRANCH.ordinal, h.depth + 1)
            val idx = kids.indexOfFirst { it.seq < targetSeq && (it.endSeq ?: Long.MAX_VALUE) > targetSeq }
            if (idx < 0) continue
            if (isMenu && opts.mode == BranchMode.PLAYTHROUGH) choices[h.seq] = idx else tabs[h.seq] = idx
        }
        val picked = HashMap<Long, Int>()
        val sel = Selections(choices, tabs)
        val walker = PlaythroughWalker(story, gameId, opts.copy(selections = sel, collapsed = emptySet()), lineCounts(gameId), bounds = bounds)
        val page = walker.walk(WalkKey(event.seq), Int.MAX_VALUE, stopAt = targetSeq, autoChoose = true, picked = picked)
        page.next ?: return null
        return Selections(choices + picked, tabs) to page.items.size
    }

    /** The whole story at a glance: where choices and top-level scenes are (scrollbar ticks). */
    class Outline(val maxSeq: Long, val choices: LongArray, val chapters: List<Pair<Long, String>>) {
        /**
         * Big divisions for the scrollbar: labels named like episodes / chapters / days / acts / parts
         * ("episode001", "chapter_2", "Day 3"), first occurrence of each number; else none.
         */
        val majors: List<Pair<Long, String>> by lazy {
            val rx = Regex("""(?i)^(?:ep|episode|chapter|chap|ch|day|act|part|week|month|route)[ _-]?0*(\d{1,3})(?:$|[ _-]?[a-z]?$)""")
            val seen = HashSet<String>()
            val found = chapters.mapNotNull { (seq, name) ->
                rx.find(name.trim())?.let { m -> val n = m.groupValues[1]; if (seen.add(n)) seq to n else null }
            }
            if (found.size >= 2) found else emptyList()
        }
        /** The scene a position belongs to. */
        fun chapterAt(seq: Long): String? {
            var lo = 0; var hi = chapters.size - 1; var best: String? = null
            while (lo <= hi) { val m = (lo + hi) / 2; if (chapters[m].first <= seq) { best = chapters[m].second; lo = m + 1 } else hi = m - 1 }
            return best
        }
    }
    private val outlineCache = java.util.concurrent.ConcurrentHashMap<Long, Outline>()

    suspend fun outline(gameId: Long): Outline = outlineCache[gameId] ?: withContext(Dispatchers.IO) {
        val dao = db.scanDao()
        val rows = dao.outlineRows(gameId, com.storyanalyser.domain.TimelineKind.MENU.ordinal, com.storyanalyser.domain.TimelineKind.LABEL.ordinal)
        Outline(
            dao.maxSeq(gameId),
            rows.filter { it.kind == com.storyanalyser.domain.TimelineKind.MENU.ordinal }.map { it.seq }.toLongArray(),
            rows.filter { it.kind == com.storyanalyser.domain.TimelineKind.LABEL.ordinal && !it.text.startsWith("_") }.map { it.seq to it.text },
        ).also { outlineCache[gameId] = it }
    }

    /**
     * Computes where the reader must start to show [targetSeq], answering the menus and
     * conditionals that enclose it (and, in play-through mode, earlier unanswered menus with their
     * first option). Returns null when the target cannot be reached in a play-through.
     */
    suspend fun jumpTo(gameId: Long, opts: PlayOptions, targetSeq: Long): Pair<WalkKey, Selections>? {
        val choices = opts.selections.choices.toMutableMap()
        val tabs = opts.selections.tabs.toMutableMap()
        for (h in story.enclosing(gameId, targetSeq, listOf(TimelineKind.MENU.ordinal, TimelineKind.IF.ordinal))) {
            val isMenu = h.kind == TimelineKind.MENU.ordinal
            val kids = story.children(gameId, h.seq, h.endSeq ?: continue, if (isMenu) TimelineKind.OPTION.ordinal else TimelineKind.BRANCH.ordinal, h.depth + 1)
            val idx = kids.indexOfFirst { it.seq < targetSeq && (it.endSeq ?: Long.MAX_VALUE) > targetSeq }
            if (idx < 0) continue
            if (isMenu && opts.mode == BranchMode.PLAYTHROUGH) choices[h.seq] = idx else tabs[h.seq] = idx
        }
        val sel = Selections(choices, tabs)
        val picked = HashMap<Long, Int>()
        val walker = PlaythroughWalker(story, gameId, opts.copy(selections = sel, collapsed = emptySet()), lineCounts(gameId))
        val page = walker.walk(WalkKey(0), Int.MAX_VALUE, stopAt = targetSeq, autoChoose = true, picked = picked, emit = false)
        val key = page.next ?: return null
        return key to Selections(choices + picked, tabs)
    }

    suspend fun scenes(gameId: Long, filter: String, limit: Int = 3000): List<TimelineEntity> =
        story.labelEntries(gameId, TimelineKind.LABEL.ordinal, "%${filter.replace("%", "")}%", limit)

    suspend fun sceneLineCount(gameId: Long, label: String?): Int = lineCounts(gameId)[label] ?: 0

    suspend fun countMatches(gameId: Long, q: String): Int =
        if (q.isBlank()) 0 else story.countMatching(gameId, sayKinds, "%${q.trim()}%")

    suspend fun timelineAt(gameId: Long, seq: Long) = story.timelineAt(gameId, seq)

    /** Lines (dialogue and narration) containing [q], in story order: the count and the first [limit]. */
    suspend fun searchStory(gameId: Long, q: String, limit: Int = 300): Pair<Int, List<TimelineEntity>> = withContext(Dispatchers.IO) {
        val t = q.trim()
        if (t.length < 2) return@withContext 0 to emptyList()
        val like = "%" + t.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        val hits = story.matching(gameId, sayKinds, like, limit)
        (if (hits.size < limit) hits.size else story.countMatching(gameId, sayKinds, "%$t%")) to hits
    }

    fun stats(gameId: Long) = story.stats(gameId, TimelineKind.MENU.ordinal, TimelineKind.LABEL.ordinal)

    // ---- character detail ------------------------------------------------------------------------

    /** A speaker's lines in play order, optionally narrowed to one scene/route and a text query. Null key = narration. */
    fun speakerLines(gameId: Long, key: String?, label: String?, route: String?, routeCommon: Boolean, q: String): Flow<PagingData<TimelineEntity>> =
        Pager(PagingConfig(pageSize = 80, prefetchDistance = 160, enablePlaceholders = false)) {
            SeqSource { after, limit ->
                val sql = StringBuilder("SELECT * FROM timeline WHERE game_id = ? AND seq > ? ")
                val args = arrayListOf<Any>(gameId, after)
                if (key == null) { sql.append("AND kind = ? "); args += TimelineKind.NARRATION.ordinal }
                else { sql.append("AND speaker_key = ? AND kind = ? "); args += key; args += TimelineKind.SAY.ordinal }
                if (label != null) { sql.append("AND label = ? "); args += label }
                if (routeCommon) sql.append("AND route IS NULL ") else if (route != null) { sql.append("AND route = ? "); args += route }
                if (q.isNotBlank()) { sql.append("AND text LIKE ? "); args += "%${q.trim()}%" }
                sql.append("ORDER BY seq LIMIT ?"); args += limit
                story.timelineRaw(SimpleSQLiteQuery(sql.toString(), args.toTypedArray()))
            }
        }.flow

    suspend fun speakerBreakdown(gameId: Long, key: String?, column: String): List<com.storyanalyser.data.db.KeyCount> {
        require(column == "label" || column == "route")
        val where = if (key == null) "kind = ${TimelineKind.NARRATION.ordinal}" else "speaker_key = ? AND kind = ${TimelineKind.SAY.ordinal}"
        val args = if (key == null) arrayOf<Any>(gameId) else arrayOf<Any>(gameId, key)
        return story.countsRaw(SimpleSQLiteQuery("SELECT $column AS k, COUNT(*) AS n FROM timeline WHERE game_id = ? AND $where GROUP BY $column ORDER BY MIN(seq)", args))
    }

    /**
     * Who speaks within three lines of [key] most often. Computed from the game's speaker sequence
     * (cached) rather than with a self-join, which SQLite plans badly on big games (minutes).
     */
    suspend fun talksMostWith(gameId: Long, key: String, limit: Int = 3): List<com.storyanalyser.data.db.KeyCount> = withContext(Dispatchers.IO) {
        val seq = speakerSequence(gameId)
        val target = seq.keys.indexOf(key).takeIf { it >= 0 } ?: return@withContext emptyList()
        val counts = IntArray(seq.keys.size)
        val k = seq.order
        for (i in k.indices) if (k[i] == target) {
            for (j in maxOf(0, i - 3)..minOf(k.size - 1, i + 3)) if (k[j] != target) counts[k[j]]++
        }
        counts.withIndex().filter { it.value > 0 }.sortedByDescending { it.value }.take(limit).map { com.storyanalyser.data.db.KeyCount(seq.keys[it.index], it.value) }
    }

    private class SpeakerSequence(val keys: List<String>, val order: IntArray)
    private val speakerSeqCache = java.util.concurrent.ConcurrentHashMap<Long, SpeakerSequence>()

    private suspend fun speakerSequence(gameId: Long): SpeakerSequence = speakerSeqCache[gameId] ?: run {
        val rows = story.labelAttrsRaw(SimpleSQLiteQuery(
            "SELECT speaker_key AS label, NULL AS attrs, seq FROM timeline WHERE game_id = ? AND kind = ? AND speaker_key IS NOT NULL ORDER BY seq",
            arrayOf<Any>(gameId, TimelineKind.SAY.ordinal),
        ))
        val index = LinkedHashMap<String, Int>()
        val order = IntArray(rows.size) { i -> index.getOrPut(rows[i].label!!) { index.size } }
        SpeakerSequence(index.keys.toList(), order).also { speakerSeqCache[gameId] = it }
    }

    // ---- editing -----------------------------------------------------------------------------------

    suspend fun rename(gameId: Long, key: String, name: String?) = story.rename(gameId, key, name?.trim()?.ifEmpty { null })
    suspend fun setCustomAvatar(gameId: Long, key: String, uri: String?) = story.setCustomAvatar(gameId, key, uri)
    suspend fun setAvatarAsset(gameId: Long, key: String, asset: String?) { story.setAvatarAsset(gameId, key, asset, null); story.setCustomAvatar(gameId, key, null) }
    suspend fun setHidden(gameId: Long, key: String, hidden: Boolean) = story.setHidden(gameId, key, hidden)
    suspend fun setProfile(gameId: Long, key: String, profile: String?) = story.setProfile(gameId, key, profile?.trim()?.ifEmpty { null })
    suspend fun setProtagonist(gameId: Long, key: String) = story.setProtagonist(gameId, key)

    /** Follow (or ignore) content-patch branches; the next scan re-derives names and relationships. */
    suspend fun setPatch(gameId: Long, on: Boolean) = withContext(Dispatchers.IO) {
        val g = db.scanDao().game(gameId) ?: return@withContext
        val override = if (on == g.patchDetected) null else if (on) "on" else "off"
        db.scanDao().updateGame(g.copy(patchOverride = override, derivedDirty = true))
    }

    suspend fun addCharacter(gameId: Long, name: String): String {
        val key = "user:" + java.util.UUID.randomUUID().toString().take(8)
        story.insertCharacter(CharacterEntity(gameId, key, name.trim(), userCreated = true))
        return key
    }
    suspend fun deleteUserCharacter(gameId: Long, key: String) = story.deleteUserCharacter(gameId, key)

    suspend fun saveRelationship(r: RelationshipEntity): Long =
        if (r.id == 0L) story.insertRelationship(r.copy(isAuto = false)) else { story.updateRelationship(r.copy(isAuto = false)); r.id }
    suspend fun deleteRelationship(id: Long) = story.deleteRelationship(id)

    fun positions(gameId: Long, layout: String) = story.positions(gameId, layout)
    suspend fun savePosition(gameId: Long, layout: String, key: String, x: Float, y: Float) =
        story.savePosition(com.storyanalyser.data.db.NodePositionEntity(gameId, layout, key, x, y))
    suspend fun resetPositions(gameId: Long, layout: String) = story.clearPositions(gameId, layout)

    suspend fun asset(gameId: Long, path: String) = story.asset(gameId, path)
    suspend fun findImages(gameId: Long, q: String) = story.findAssets(gameId, "%${q.trim()}%", 400)
        .filter { com.storyanalyser.core.model.AssetKinds.classify(it.logicalPath) == com.storyanalyser.core.model.AssetKind.IMAGE }.take(300)

    /** Game images likely to show [key], best first (see [FaceCandidates]). */
    suspend fun faceCandidates(gameId: Long, key: String): List<String> = withContext(Dispatchers.IO) {
        val dao = db.scanDao()
        val c = dao.charactersOf(gameId).firstOrNull { it.charKey == key } ?: return@withContext emptyList()
        val names = listOfNotNull(c.displayName, c.name, key.substringAfter(':').takeIf { it.length >= 3 })
        val tags = listOfNotNull(c.imageTag, key.takeIf { !it.contains(':') })
        FaceCandidates.rank(dao.assetPaths(gameId), names, tags, dao.imagesOf(gameId).map { it.name to it.assetPath?.let { a -> if (a.startsWith(CgResolver.ANIM)) a.removePrefix(CgResolver.ANIM).substringBefore('*') else a.substringAfterLast('|') } })
    }
    suspend fun allCharacters(gameId: Long) = story.allCharacters(gameId)
    suspend fun allRelationships(gameId: Long) = story.allRelationships(gameId)

    /** Streams every line in play order to [out] as JSON or CSV (filtered to one speaker when [speaker] is set). */
    suspend fun exportDialogue(gameId: Long, speaker: String?, csv: Boolean, out: java.io.Writer, names: Map<String, String>) {
        var after = -1L
        var first = true
        if (csv) out.write("seq,speaker,text,label,route\n") else out.write("[\n")
        while (true) {
            val sql = StringBuilder("SELECT * FROM timeline WHERE game_id = ? AND seq > ? AND kind IN (?, ?) ")
            val args = arrayListOf<Any>(gameId, after, TimelineKind.SAY.ordinal, TimelineKind.NARRATION.ordinal)
            if (speaker != null) { sql.append("AND speaker_key = ? "); args += speaker }
            sql.append("ORDER BY seq LIMIT 2000")
            val rows = story.timelineRaw(SimpleSQLiteQuery(sql.toString(), args.toTypedArray()))
            if (rows.isEmpty()) break
            for (r in rows) {
                val who = r.speakerKey?.let { names[it] ?: it.removePrefix("name:") } ?: ""
                if (csv) {
                    out.write(listOf(r.seq.toString(), who, r.text, r.label ?: "", r.route ?: "").joinToString(",") { csvCell(it) })
                    out.write("\n")
                } else {
                    if (!first) out.write(",\n")
                    out.write("  {\"seq\":${r.seq},\"speaker\":${json(who)},\"text\":${json(r.text)},\"label\":${json(r.label)},\"route\":${json(r.route)}}")
                }
                first = false
            }
            after = rows.last().seq
        }
        if (!csv) out.write("\n]\n")
        out.flush()
    }

    fun games(): Flow<List<GameEntity>> = dao.games()
    fun game(id: Long): Flow<GameEntity?> = dao.gameFlow(id)
    fun characters(gameId: Long): Flow<List<CharacterEntity>> = dao.characters(gameId)
    fun relationships(gameId: Long): Flow<List<RelationshipEntity>> = dao.relationships(gameId)
    suspend fun files(gameId: Long): List<FileRow> = dao.files(gameId)

    /** Lines of one speaker (null key = narration) in source order. */
    fun lines(gameId: Long, speakerKey: String?): Flow<PagingData<DialogueLineEntity>> = pager {
        KeyedSource { after, limit ->
            if (speakerKey == null) dao.narrationAfter(gameId, after, limit) else dao.linesAfter(gameId, speakerKey, after, limit)
        }
    }

    /**
     * Full-text search; [speakerKey] / [fileId] narrow the results. Returns an empty stream for blank queries.
     */
    fun search(gameId: Long, query: String, speakerKey: String?, fileId: Long?): Flow<PagingData<DialogueLineEntity>> {
        val match = FtsCallback.matchExpression(query)
        return pager {
            KeyedSource { after, limit ->
                if (match == null) return@KeyedSource emptyList()
                val sql = StringBuilder(
                    "SELECT d.* FROM ${FtsCallback.TABLE} f JOIN dialogue_lines d ON d.id = f.rowid " +
                        "WHERE ${FtsCallback.TABLE} MATCH ? AND d.game_id = ? AND d.id > ?",
                )
                val args = arrayListOf<Any>(match, gameId, after)
                if (speakerKey != null) { sql.append(" AND d.speaker_key = ?"); args += speakerKey }
                if (fileId != null) { sql.append(" AND d.file_id = ?"); args += fileId }
                sql.append(" ORDER BY d.id LIMIT ?"); args += limit
                dao.search(SimpleSQLiteQuery(sql.toString(), args.toTypedArray()))
            }
        }
    }

    /** Timeline starting around [startSeq]; scrolls both ways. */
    fun timeline(gameId: Long, startSeq: Long, kinds: Set<TimelineKind>): Flow<PagingData<TimelineEntity>> {
        val k = kinds.map { it.ordinal }
        return Pager(PagingConfig(pageSize = 100, prefetchDistance = 200, enablePlaceholders = false, initialLoadSize = 200)) {
            TimelineSource(startSeq) { from, backward, limit ->
                if (backward) dao.timelineBackward(gameId, from, k, limit).asReversed() else dao.timelineForward(gameId, from, k, limit)
            }
        }.flow
    }

    suspend fun timelineSeqOf(line: DialogueLineEntity): Long? = dao.seqOfLine(line.gameId, line.fileId, line.ordinal)

    suspend fun chapters(gameId: Long, filter: String): List<TimelineEntity> =
        dao.labels(gameId, TimelineKind.LABEL.ordinal, "%${filter.replace("%", "").replace("_", "")}%")

    suspend fun setReadingPosition(gameId: Long, seq: Long) = dao.setReadingSeq(gameId, seq)

    suspend fun character(gameId: Long, key: String) = dao.character(gameId, key)

    suspend fun delete(gameId: Long) {
        dao.deleteGame(gameId)
        irStore.deleteGame(gameId)
    }

    private fun <T : Any> pager(factory: () -> PagingSource<Long, T>) =
        Pager(PagingConfig(pageSize = 100, prefetchDistance = 200, enablePlaceholders = false), pagingSourceFactory = factory).flow
}

/** Forward-only keyset paging over rows ordered by id. */
private class KeyedSource<T : Any>(
    private val load: suspend (afterId: Long, limit: Int) -> List<T>,
) : PagingSource<Long, T>() {
    override suspend fun load(params: LoadParams<Long>): LoadResult<Long, T> = try {
        val after = params.key ?: 0L
        val rows = load(after, params.loadSize)
        val last = rows.lastOrNull()?.let(::idOf)
        LoadResult.Page(rows, prevKey = null, nextKey = if (rows.size < params.loadSize || last == null) null else last)
    } catch (e: Exception) {
        LoadResult.Error(e)
    }

    private fun idOf(row: T): Long = when (row) {
        is DialogueLineEntity -> row.id
        else -> error("unsupported row type")
    }

    override fun getRefreshKey(state: PagingState<Long, T>): Long? = null
}

/** Forward keyset paging over timeline rows by seq. */
private class SeqSource(
    private val load: suspend (afterSeq: Long, limit: Int) -> List<TimelineEntity>,
) : PagingSource<Long, TimelineEntity>() {
    override suspend fun load(params: LoadParams<Long>): LoadResult<Long, TimelineEntity> = try {
        val rows = load(params.key ?: -1L, params.loadSize)
        LoadResult.Page(rows, null, rows.lastOrNull()?.seq?.takeIf { rows.size >= params.loadSize })
    } catch (e: Exception) {
        LoadResult.Error(e)
    }
    override fun getRefreshKey(state: PagingState<Long, TimelineEntity>): Long? = null
}

/** Bidirectional keyset paging over timeline seq; the initial key is the reading position. */
private class TimelineSource(
    private val start: Long,
    private val load: suspend (from: Long, backward: Boolean, limit: Int) -> List<TimelineEntity>,
) : PagingSource<Long, TimelineEntity>() {
    override suspend fun load(params: LoadParams<Long>): LoadResult<Long, TimelineEntity> = try {
        when (params) {
            is LoadParams.Prepend -> {
                val rows = load(params.key, true, params.loadSize)
                LoadResult.Page(rows, prevKey = rows.firstOrNull()?.seq?.takeIf { rows.size >= params.loadSize }, nextKey = null)
            }
            else -> {
                val from = params.key ?: start
                val rows = load(from, false, params.loadSize)
                val first = rows.firstOrNull()?.seq
                LoadResult.Page(
                    rows,
                    prevKey = if (first != null && first > 0) first else null,
                    nextKey = rows.lastOrNull()?.seq?.plus(1)?.takeIf { rows.size >= params.loadSize },
                )
            }
        }
    } catch (e: Exception) {
        LoadResult.Error(e)
    }

    override fun getRefreshKey(state: PagingState<Long, TimelineEntity>): Long? =
        state.anchorPosition?.let { state.closestItemToPosition(it)?.seq }
}

fun json(s: String?): String {
    if (s == null) return "null"
    val sb = StringBuilder("\"")
    for (c in s) when {
        c == '"' -> sb.append("\\\"")
        c == '\\' -> sb.append("\\\\")
        c == '\n' -> sb.append("\\n")
        c == '\r' -> sb.append("\\r")
        c == '\t' -> sb.append("\\t")
        c < ' ' -> sb.append("\\u%04x".format(c.code))
        else -> sb.append(c)
    }
    return sb.append('"').toString()
}

fun csvCell(s: String): String =
    if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
