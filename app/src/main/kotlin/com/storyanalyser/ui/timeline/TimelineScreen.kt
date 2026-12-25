package com.storyanalyser.ui.timeline

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CallSplit
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FormatItalic
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Whatshot
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.OutlinedFlag
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.runtime.mutableStateMapOf
import com.storyanalyser.StoryApp
import com.storyanalyser.data.EventBounds
import com.storyanalyser.data.StoryContents
import com.storyanalyser.data.StoryEvent
import com.storyanalyser.data.BranchMode
import com.storyanalyser.data.PlayItem
import com.storyanalyser.data.PlayOptions
import com.storyanalyser.data.Selections
import com.storyanalyser.data.WalkKey
import com.storyanalyser.data.db.TimelineEntity
import com.storyanalyser.ui.Dest
import com.storyanalyser.ui.GameCtx
import com.storyanalyser.ui.KeptState
import com.storyanalyser.ui.LocalSnacks
import com.storyanalyser.ui.Navigator
import com.storyanalyser.ui.components.AccentButton
import com.storyanalyser.ui.components.Avatar
import com.storyanalyser.ui.components.BarIcon
import com.storyanalyser.ui.components.SkeletonList
import com.storyanalyser.ui.components.StorySwitch
import com.storyanalyser.ui.components.StoryTopBar
import com.storyanalyser.ui.components.TitleText
import com.storyanalyser.ui.share.ShareKind
import com.storyanalyser.ui.share.ShareSheet
import com.storyanalyser.ui.theme.Story
import com.storyanalyser.ui.theme.avatarColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the timeline shows: the list of scenes (null), one scene, or the whole story in one list. */
private sealed interface Reading {
    data class Event(val ev: StoryEvent, val target: Long? = null, val nonce: Long = System.nanoTime()) : Reading
    data object Whole : Reading
    /** Adult scenes one after another (from the adult-scenes screen). */
    data class Adult(val queue: com.storyanalyser.ui.AdultQueue, val index: Int, val nonce: Long = System.nanoTime()) : Reading {
        val span: Pair<Long, Long> get() = queue.scenes[index]
    }
}

@Composable
fun TimelineScreen(app: StoryApp, ctx: GameCtx, nav: Navigator, openDrawer: () -> Unit, dest: Dest.Timeline) {
    val s = Story.colors
    val snacks = LocalSnacks.current
    val scope = rememberCoroutineScope()
    val narration by app.prefs.narration.collectAsState()
    val pictures by app.prefs.pictures.collectAsState()
    var viewing by remember { mutableStateOf<Pair<List<PlayItem.Picture>, Int>?>(null) }
    /** The one video playing inline (tap another to switch). */
    var playingVideo by remember { mutableStateOf<String?>(null) }
    val allDefault by app.prefs.allBranchesDefault.collectAsState()

    // kept while the app runs: leaving for another screen and coming back finds the reader as it was
    var mode by KeptState.remember("tl:mode:${ctx.id}") { if (allDefault) BranchMode.ALL_BRANCHES else BranchMode.PLAYTHROUGH }
    var selections by remember(ctx.id) { mutableStateOf(app.prefs.selections(ctx.id)) }
    var collapsed by KeptState.remember("tl:collapsed:${ctx.id}") { setOf<String>() }
    var start by remember(ctx.id) { mutableStateOf<WalkKey?>(null) }
    var highlight by remember { mutableStateOf<Long?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var matchCount by remember { mutableStateOf(0) }
    var navigator by remember { mutableStateOf(false) }
    var share by remember { mutableStateOf(false) }
    var galleryOpen by KeptState.remember("tl:galleryOpen:${ctx.id}") { false }
    var preparing by remember { mutableStateOf(true) }

    val opts = PlayOptions(mode, narration, collapsed, selections, pictures = pictures, patch = ctx.game.patch())

    // ---- scenes list / reader state
    var reading by KeptState.remember("tl:reading:${ctx.id}") { null as Reading? }
    /** Where the reader was when this screen was left, to come back to. */
    var resumeSeq by KeptState.remember("tl:resume:${ctx.id}") { null as Long? }
    /** The navigation request already handled (coming back to it must not open it again). */
    var handledNonce by KeptState.remember("tl:nonce:${ctx.id}") { 0L }
    var contents by remember(ctx.id) { mutableStateOf<StoryContents?>(null) }
    var gallery by remember(ctx.id) { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    LaunchedEffect(ctx.id, ctx.game.analysisVersion, ctx.game.lastScanAt) {
        contents = app.repository.contents(ctx.id)
        gallery = app.repository.gallery(ctx.id)
    }
    val expanded = KeptState.remember("tl:expanded:${ctx.id}") { mutableStateMapOf<Int, Boolean>() }.value
    var contentsQuery by KeptState.remember("tl:query:${ctx.id}") { "" }
    val contentsState = KeptState.remember("tl:contentsList:${ctx.id}") { androidx.compose.foundation.lazy.LazyListState() }.value
    /** Where the reader was last (for "Continue reading"). */
    var lastSeq by remember(ctx.id) { mutableStateOf(ctx.game.readingSeq.takeIf { it > 0 }) }
    val event = (reading as? Reading.Event)?.ev
    /** Opened from another screen (a character's line): back returns there, not to the scenes list. */
    var backToCaller by KeptState.remember("tl:back:${ctx.id}") { false }
    val adultRead = reading as? Reading.Adult
    val bounds = remember(event, contents, adultRead) {
        adultRead?.let { EventBounds(it.span.first, it.span.second + 1) } ?: event?.let { e -> EventBounds(e.seq, e.end, contents?.nestedIn(e).orEmpty()) }
    }

    fun saveSelections(sel: Selections) { selections = sel; app.prefs.saveSelections(ctx.id, sel) }

    /** Opens the reader at [seq], answering the choices needed to reach it. */
    suspend fun jump(seq: Long, flash: Boolean) {
        val r = app.repository.jumpTo(ctx.id, opts.copy(collapsed = emptySet()), seq)
        if (r == null) {
            snacks.show("Not reachable in a play-through", "Show all branches", onAction = { mode = BranchMode.ALL_BRANCHES; scope.launch { jump(seq, flash) } })
            return
        }
        saveSelections(r.second)
        start = r.first
        if (flash) highlight = seq
    }

    // Opens the scene a line belongs to, scrolled to the line.
    suspend fun openLine(target: Long, fromSearch: Boolean) {
        val c = contents ?: app.repository.contents(ctx.id).also { contents = it }
        val row = app.repository.timelineAt(ctx.id, target)
        val ev = c.byLabel(row?.label)?.takeIf { target >= it.seq && target < it.end } ?: c.containing(target)
        backToCaller = !fromSearch && nav.canGoBack
        reading = if (ev != null) Reading.Event(ev, target) else Reading.Whole.also { preparing = true; jump(target, flash = true); preparing = false }
    }
    // Opened with a line to show (from a character's dialogue): open the scene it belongs to.
    LaunchedEffect(ctx.id, dest.nonce) {
        app.repository.warmUp(ctx.id)
        if (handledNonce == dest.nonce) return@LaunchedEffect
        handledNonce = dest.nonce
        dest.adult?.let { q -> if (contents == null) contents = app.repository.contents(ctx.id); backToCaller = true; reading = Reading.Adult(q, q.index); return@LaunchedEffect }
        val target = dest.jumpSeq ?: return@LaunchedEffect
        openLine(target, fromSearch = false)
    }
    LaunchedEffect(highlight) { if (highlight != null) { delay(2600); highlight = null } }
    LaunchedEffect(query) {
        delay(250)
        matchCount = app.repository.countMatches(ctx.id, query)
    }

    val startKey = start
    val listState = rememberLazyListState()
    /**
     * Keeps the reader in place when a choice or tab changes: the item that was tapped (any of its
     * possible keys — a pending choice becomes an answered one), its list index and its offset on screen.
     */
    var anchor by remember { mutableStateOf<Triple<List<String>, Int, Int>?>(null) }
    // Opening a scene: from its start, or scrolled to the line asked for (its choices answered).
    LaunchedEffect(reading) {
        val r = reading
        // coming back to this screen: where it was left
        val resume = resumeSeq
        resumeSeq = null
        when (r) {
            is Reading.Event -> {
                preparing = true
                start = null
                val t = r.target ?: resume
                if (t != null) {
                    val b = EventBounds(r.ev.seq, r.ev.end, (contents ?: app.repository.contents(ctx.id)).nestedIn(r.ev))
                    var hit = app.repository.eventJump(ctx.id, opts.copy(collapsed = emptySet()), r.ev, b, t)
                    if (hit == null && mode == BranchMode.PLAYTHROUGH) {
                        mode = BranchMode.ALL_BRANCHES
                        hit = app.repository.eventJump(ctx.id, opts.copy(mode = BranchMode.ALL_BRANCHES, collapsed = emptySet()), r.ev, b, t)
                        snacks.show("Showing all branches to reach this line")
                    }
                    if (hit != null) {
                        saveSelections(hit.first)
                        anchor = Triple(listOf("l$t", "n$t", "g$t", "v$t", "m$t"), hit.second, if (r.target != null) 160 else 0)
                        if (r.target != null) highlight = t
                    }
                }
                start = WalkKey(r.ev.seq)
                listState.requestScrollToItem(0) // the list may not be on screen yet: no suspending scroll
                preparing = false
            }
            is Reading.Adult -> {
                preparing = true
                start = null
                val from = resume?.takeIf { it in r.span.first..r.span.second } ?: r.span.first
                val hit = app.repository.jumpTo(ctx.id, opts.copy(collapsed = emptySet()), from)
                if (hit != null) { saveSelections(hit.second); start = hit.first } else start = WalkKey(from)
                listState.requestScrollToItem(0)
                preparing = false
            }
            Reading.Whole -> if (start == null || resume != null) {
                preparing = true
                (resume ?: lastSeq)?.let { jump(it, flash = false) } ?: run { start = WalkKey(0) }
                preparing = false
            }
            null -> Unit
        }
    }
    val flow = remember(ctx.id, opts, startKey, bounds, reading != null) {
        if (reading == null) null
        else startKey?.let { app.repository.playthrough(ctx.id, opts, it, initialLoad = (anchor?.second ?: 0) + 120, bounds = bounds) }
    }
    val items = (flow ?: kotlinx.coroutines.flow.emptyFlow()).collectAsLazyPagingItems()
    val headerItems = if (event != null) 1 else if (startKey != null && startKey.cursor > 0) 1 else 0
    fun anchorOn(vararg keys: String) {
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key in keys }
        val idx = items.itemSnapshotList.indexOfFirst { it?.key in keys }
        if (idx >= 0) anchor = Triple(keys.toList(), idx, info?.offset ?: 0)
    }
    LaunchedEffect(anchor, items.itemCount) {
        val a = anchor ?: return@LaunchedEffect
        val idx = items.itemSnapshotList.indexOfFirst { it?.key in a.first }
        if (idx >= 0) {
            listState.scrollToItem(idx + headerItems)
            if (a.third != 0) listState.scrollBy(-a.third.toFloat())
            anchor = null
        }
    }

    // Remember where the reader is (first visible scene/line).
    fun rememberPosition() {
        if (reading == null) return
        val idx = (listState.firstVisibleItemIndex - headerItems).coerceAtLeast(0)
        val snap = items.itemSnapshotList
        val seq = (idx until minOf(snap.size, idx + 8)).firstNotNullOfOrNull { snap.getOrNull(it)?.let(::seqOf) } ?: event?.seq
        if (seq != null) { lastSeq = seq; app.appScope.launch { app.repository.setReadingPosition(ctx.id, seq) } }
    }
    fun closeReader() { rememberPosition(); reading = null; start = null; anchor = null; contentsState.requestScrollToItem(0) }
    fun openEvent(ev: StoryEvent, target: Long? = null) { rememberPosition(); playingVideo = null; backToCaller = false; reading = Reading.Event(ev, target) }
    fun back() { if (backToCaller) { rememberPosition(); backToCaller = false; nav.back() } else closeReader() }
    BackHandler(enabled = reading != null) { back() }
    DisposableEffect(ctx.id) { onDispose { rememberPosition(); if (reading != null) resumeSeq = lastSeq } }

    var outline by remember(ctx.id) { mutableStateOf<com.storyanalyser.data.GameRepository.Outline?>(null) }
    LaunchedEffect(ctx.id, ctx.game.analysisVersion, ctx.game.lastScanAt) { outline = app.repository.outline(ctx.id) }
    val currentSeq by remember(items) {
        derivedStateOf {
            val i = (listState.firstVisibleItemIndex - headerItems).coerceAtLeast(0)
            val snap = items.itemSnapshotList
            (i until minOf(snap.size, i + 8)).firstNotNullOfOrNull { snap.getOrNull(it)?.let(::seqOf) }
        }
    }
    val crumbs by remember(items) { derivedStateOf { items.itemSnapshotList.items.filterIsInstance<PlayItem.Made>() } }
    val currentScene by remember(items) {
        derivedStateOf {
            val first = listState.firstVisibleItemIndex
            val snap = items.itemSnapshotList
            var found: PlayItem.Scene? = null
            var i = minOf(first, snap.size - 1)
            while (i >= 0) { val it = snap.getOrNull(i); if (it is PlayItem.Scene) { found = it; break }; i-- }
            found?.takeIf { listState.firstVisibleItemIndex > snap.indexOf(it) || listState.firstVisibleItemScrollOffset > 0 }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            StoryTopBar(
                title = {
                    when (val r = reading) {
                        null -> TitleText("Timeline")
                        Reading.Whole -> TitleText("Whole story")
                        is Reading.Event -> Text(r.ev.title, style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        is Reading.Adult -> Text("${r.queue.title} · ${r.index + 1} of ${r.queue.scenes.size}", style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                leading = {
                    if (reading == null) BarIcon(Icons.Outlined.Menu, "Open navigation", openDrawer)
                    else BarIcon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", { back() })
                },
                actions = {
                    val aiOn by app.prefs.ai.collectAsState()
                    if (aiOn.enabled && event != null) BarIcon(Icons.Outlined.AutoAwesome, "Ask AI about this scene", {
                        rememberPosition(); nav.go(com.storyanalyser.ui.Dest.Ai(com.storyanalyser.data.ai.ContextPin.Scene(event)))
                    })
                    BarIcon(Icons.Outlined.PhotoLibrary, "Gallery", { galleryOpen = true })
                    BarIcon(Icons.Outlined.Share, "Share", { share = true })
                    Box {
                        BarIcon(Icons.Outlined.MoreVert, "More", { menuOpen = true })
                        DropdownMenu(menuOpen, { menuOpen = false }, containerColor = s.surface) {
                            MenuToggle(Icons.Outlined.Search, "Search", null) { menuOpen = false; searching = true }
                            MenuToggle(Icons.Outlined.CallSplit, "Show all branches", mode == BranchMode.ALL_BRANCHES) {
                                menuOpen = false
                                mode = if (mode == BranchMode.ALL_BRANCHES) BranchMode.PLAYTHROUGH else BranchMode.ALL_BRANCHES
                                start = event?.let { WalkKey(it.seq) } ?: WalkKey(0)
                                snacks.show(if (mode == BranchMode.ALL_BRANCHES) "Showing all branches" else "Play-through mode")
                            }
                            MenuToggle(Icons.Outlined.FormatItalic, "Show narration", narration) { app.prefs.setNarration(!narration) }
                            val adultOn by app.prefs.adult.collectAsState()
                            if (adultOn && event != null) MenuToggle(Icons.Outlined.Whatshot, "Mark as adult scene", null) {
                                menuOpen = false
                                scope.launch {
                                    app.repository.editAdultScenes(ctx.id, "+${event.seq}\t${event.end - 1}")
                                    snacks.show("Added to Adult scenes")
                                }
                            }
                            MenuToggle(Icons.Outlined.Image, "Show pictures", pictures) { app.prefs.setPictures(!pictures) }
                            if (ctx.game.patchDetected || ctx.game.patchConditions > 0) {
                                MenuToggle(Icons.Outlined.Extension, "Patch content", ctx.game.patchOn) {
                                    menuOpen = false
                                    val on = !ctx.game.patchOn
                                    scope.launch {
                                        app.repository.setPatch(ctx.id, on)
                                        // relationships and names depend on the patch branches: re-analyse (no re-parse)
                                        app.scans.start(com.storyanalyser.data.scan.GameSource(ctx.game.sourceUri, ctx.game.sourceKind, ctx.game.displayName))
                                        start = event?.let { WalkKey(it.seq) } ?: WalkKey(0)
                                        snacks.show(if (on) "Following patched dialogue" else "Following unpatched dialogue")
                                    }
                                }
                            }
                        }
                    }
                },
            )
            if (reading == null) {
                TimelineContents(
                    ctx, contents, lastSeq?.let { contents?.containing(it) }, expanded, contentsQuery, { contentsQuery = it }, pictures, contentsState,
                    onOpen = { openEvent(it) },
                    onWhole = { start = null; reading = Reading.Whole },
                    gallery = gallery,
                    searchLines = { app.repository.searchStory(ctx.id, it) },
                    onOpenLine = { seq -> scope.launch { openLine(seq, fromSearch = true) } },
                    onOpenGallery = { files, _ ->
                        // the folder these pictures are in; a mixed group opens at the top
                        KeptState.get("gallery:path:${ctx.id}") { null as String? }.value = files.map { it.substringBeforeLast('/', "") }.distinct().singleOrNull()
                        KeptState.get("gallery:story:${ctx.id}") { false }.value = false
                        galleryOpen = true
                    },
                    modifier = Modifier.weight(1f),
                )
            } else {
            AnimatedVisibility(searching) {
                Row(Modifier.padding(start = 16.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SearchField(query, { query = it }, "Search this play-through", Modifier.weight(1f))
                    Text(if (query.isBlank()) "" else "$matchCount found", style = MaterialTheme.typography.bodySmall, color = s.faint, modifier = Modifier.width(64.dp), textAlign = TextAlign.End)
                    IconButton(onClick = { searching = false; query = "" }) { Icon(Icons.Outlined.Close, "Close search") }
                }
            }
            // Choices made so far (play-through) or the mode hint.
            Row(
                Modifier.fillMaxWidth().height(48.dp).drawBehind {
                    drawLine(s.line, Offset(0f, size.height), Offset(size.width, size.height), 1f)
                    drawLine(s.lineSoft, Offset(0f, 0f), Offset(size.width, 0f), 1f)
                }.padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Outlined.CallSplit, null, Modifier.size(18.dp), tint = s.accent)
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    when {
                        mode == BranchMode.ALL_BRANCHES -> Text("Showing all branches as tabs", style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = s.faint)
                        crumbs.isEmpty() -> Text("No choices made yet", style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = s.faint)
                        else -> crumbs.forEachIndexed { i, c ->
                            Crumb(i + 1, optionText(c.option.text).first) {
                                val idx = items.itemSnapshotList.indexOf(c)
                                if (idx >= 0) scope.launch { listState.animateScrollToItem(idx) }
                            }
                        }
                    }
                }
                val canReset = mode == BranchMode.PLAYTHROUGH && selections.choices.isNotEmpty()
                Row(
                    Modifier.height(48.dp).clip(RoundedCornerShape(8.dp)).clickable(enabled = canReset) {
                        saveSelections(Selections()); start = event?.let { WalkKey(it.seq) } ?: WalkKey(0); scope.launch { listState.scrollToItem(0) }
                    }.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    val c = if (canReset) s.accentText else s.accentText.copy(alpha = 0.4f)
                    Icon(Icons.Outlined.Refresh, null, Modifier.size(16.dp), tint = c)
                    Text("Reset", style = MaterialTheme.typography.labelLarge, color = c)
                }
            }

            Box(Modifier.weight(1f)) {
                if (preparing || (items.loadState.refresh is LoadState.Loading && items.itemCount == 0 && anchor == null)) {
                    SkeletonList()
                } else {
                    LazyColumn(state = listState, contentPadding = PaddingValues(start = 12.dp, end = if (mode == BranchMode.ALL_BRANCHES) 30.dp else 12.dp, top = 8.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (adultRead != null) item(key = "adultIntro") {
                            val ev = contents?.containing(adultRead.span.first)
                            Text(
                                listOfNotNull(ev?.title, ev?.let { contents?.groups?.getOrNull(it.group)?.title }).joinToString(" · ").uppercase(),
                                Modifier.fillMaxWidth().padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.sp), color = s.accentText,
                            )
                        } else if (event != null) item(key = "intro") {
                            val c = contents
                            val group = c?.groups?.getOrNull(event.group)
                            val pos = group?.events?.indexOf(event)?.let { "scene ${it + 1} of ${group.events.size}" } ?: ""
                            var pages by remember(event.seq) { mutableStateOf<IntRange?>(null) }
                            LaunchedEffect(event.seq) { if (ctx.game.engine == "BOOK") pages = app.repository.pageRange(ctx.id, event.seq, event.end - 1) }
                            EventIntro(event, group?.title ?: "", pos, c?.previous(event), pages) { c?.previous(event)?.let { openEvent(it) } }
                        } else if (startKey != null && startKey.cursor > 0) item(key = "earlier") {
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { start = WalkKey(0) }.padding(10.dp),
                                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Outlined.KeyboardArrowUp, null, tint = s.accentText, modifier = Modifier.size(18.dp))
                                Text("Show from the beginning", style = MaterialTheme.typography.labelLarge, color = s.accentText)
                            }
                        }
                        items(items.itemCount, key = items.itemKey { it.key }, contentType = items.itemContentType { it::class.simpleName }) { i ->
                            val item = items[i] ?: return@items
                            PlayRow(
                                item, ctx, query, highlight,
                                onToggleScene = { label -> (items[i] as? PlayItem.Scene)?.let { anchorOn(it.key) }; collapsed = if (label in collapsed) collapsed - label else collapsed + label },
                                onPick = { menuSeq, idx -> anchorOn("p$menuSeq", "c$menuSeq"); saveSelections(selections.copy(choices = selections.choices + (menuSeq to idx))) },
                                onChange = { menuSeq -> anchorOn("c$menuSeq", "p$menuSeq"); saveSelections(selections.copy(choices = selections.choices.filterKeys { it < menuSeq })) },
                                onTab = { headSeq, idx -> anchorOn("t$headSeq"); selections = selections.copy(tabs = selections.tabs + (headSeq to idx)).also { app.prefs.saveSelections(ctx.id, it) } },
                                onRef = { target ->
                                    val ev = contents?.containing(target)
                                    if (event != null && ev != null) openEvent(ev, target.takeIf { it != ev.seq })
                                    else scope.launch { jump(target, flash = false) }
                                },
                                onEvent = { openEvent(it) },
                                onOpenPicture = { list, at -> playingVideo = null; viewing = list to at },
                                playingVideo = playingVideo,
                                onPlayVideo = { key -> playingVideo = key },
                            )
                        }
                        val ended = items.loadState.append.endOfPaginationReached && items.loadState.refresh is LoadState.NotLoading
                        if (adultRead != null && ended && items.itemCount > 0) item(key = "adultOutro") {
                            val q = adultRead.queue
                            val nextIdx = adultRead.index + 1
                            val nextEv = q.scenes.getOrNull(nextIdx)?.let { contents?.containing(it.first) }
                            EventOutro(
                                nextEv?.let { it.copy(title = it.title) }, if (nextIdx < q.scenes.size) "${q.title} · ${nextIdx + 1} of ${q.scenes.size}" else null,
                                onNext = { if (nextIdx < q.scenes.size) { rememberPosition(); reading = Reading.Adult(q, nextIdx) } },
                                onContents = { back() },
                                endText = "End of this adult scene", listText = "Back to the list",
                            )
                        }
                        if (event != null && ended && items.itemCount > 0 && items.peek(items.itemCount - 1) !is PlayItem.Pending) item(key = "outro") {
                            val next = contents?.next(event)
                            EventOutro(next, next?.let { n -> contents?.groups?.getOrNull(n.group)?.title?.takeIf { n.group != event.group } }, onNext = { next?.let { openEvent(it) } }, onContents = { closeReader() })
                        }
                        if (items.loadState.append is LoadState.Loading) item(key = "more") {
                            Text("Loading…", Modifier.fillMaxWidth().padding(12.dp), textAlign = TextAlign.Center, color = s.faint, style = MaterialTheme.typography.bodySmall)
                        }
                        if (items.itemCount == 0 && items.loadState.refresh is LoadState.NotLoading) item(key = "empty") {
                            Text("No dialogue in this game's timeline.", Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = s.faint)
                        }
                    }
                    // Whole-story scroller (all-branches view: every position is reachable).
                    val ol = outline
                    if (reading == Reading.Whole && mode == BranchMode.ALL_BRANCHES && ol != null && ol.maxSeq > 0) {
                        TimelineScrollbar(ol, currentSeq, listState.isScrollInProgress, Modifier.align(Alignment.TopEnd).padding(top = 52.dp, bottom = 84.dp)) { seq ->
                            scope.launch { jump(seq, flash = false); listState.scrollToItem(0) }
                        }
                    }
                    // Pinned header for the scene being read.
                    if (event == null) currentScene?.let { sc ->
                        SceneHeader(sc, pinned = true) { collapsed = if (sc.label in collapsed) collapsed - sc.label else collapsed + sc.label }
                    }
                }
            }
            }
        }
        // Back to the scenes list.
        if (reading != null) Box(
            Modifier.align(Alignment.BottomEnd).padding(16.dp).size(56.dp)
                .drawBehind { drawRoundRect(s.accent.copy(alpha = 0.25f), topLeft = Offset(-10f, -10f), size = Size(size.width + 20f, size.height + 20f), cornerRadius = CornerRadius(56f)) }
                .clip(RoundedCornerShape(16.dp)).background(s.surface).border(1.dp, s.accent, RoundedCornerShape(16.dp))
                .clickable { closeReader() },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.AutoMirrored.Outlined.FormatListBulleted, "All scenes", tint = s.accentText) }
    }

    if (navigator) SceneNavigator(app, ctx, mode, onDismiss = { navigator = false }) { seq ->
        navigator = false
        scope.launch { jump(seq, flash = false); listState.scrollToItem(0) }
    }
    if (share) ShareSheet(app, ctx, ShareKind.DIALOGUE, null, onDismiss = { share = false })
    if (galleryOpen) GallerySheet(app, ctx.id, onGoTo = { seq -> galleryOpen = false; scope.launch { openLine(seq, fromSearch = true) } }) { galleryOpen = false }
    viewing?.let { (list, at) ->
        // all pictures loaded so far, so the viewer can swipe through the scene's CGs
        val loaded = items.itemSnapshotList.items.flatMap { when (it) { is PlayItem.Picture -> listOf(it); is PlayItem.Pictures -> it.items; else -> emptyList() } }
        val start = if (reading == null) -1 else loaded.indexOfFirst { it.key == list[at].key && it.asset == list[at].asset }
        PictureViewer(ctx.id, if (start >= 0) loaded else list, if (start >= 0) start else at) { viewing = null }
    }
}

private fun seqOf(p: PlayItem): Long? = when (p) {
    is PlayItem.Scene -> p.seq
    is PlayItem.Line -> p.e.seq
    is PlayItem.Narration -> p.e.seq
    is PlayItem.Marker -> p.e.seq
    is PlayItem.Made -> p.menu.seq
    is PlayItem.Pending -> p.menu.seq
    is PlayItem.Tabs -> p.head.seq
    is PlayItem.Ref -> p.e.seq
    is PlayItem.Picture -> p.e.seq
    is PlayItem.Pictures -> p.head.seq
    is PlayItem.End -> null
    is PlayItem.EventLink -> p.event.seq
}

/** Splits "Home  [if met]" into ("Home", "if met"). */
fun optionText(raw: String): Pair<String, String?> {
    val i = raw.indexOf("  [if ")
    return if (i < 0) raw to null else raw.substring(0, i) to raw.substring(i + 3).removeSuffix("]")
}

@Composable
private fun MenuToggle(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, on: Boolean?, onClick: () -> Unit) {
    Row(Modifier.width(236.dp).heightIn(min = 48.dp).clickable(onClick = onClick).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(icon, null, Modifier.size(20.dp))
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (on != null) StorySwitch(on)
    }
}

@Composable
fun SearchField(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, round: Boolean = false) {
    val s = Story.colors
    OutlinedTextField(
        value, onChange, modifier.heightIn(min = 44.dp), singleLine = true,
        placeholder = { Text(placeholder, style = MaterialTheme.typography.bodyMedium, color = s.faint) },
        leadingIcon = { Icon(Icons.Outlined.Search, null, tint = s.faint, modifier = Modifier.size(18.dp)) },
        trailingIcon = if (value.isEmpty()) null else ({
            IconButton(onClick = { onChange("") }) { Icon(Icons.Outlined.Close, "Clear", tint = s.faint, modifier = Modifier.size(18.dp)) }
        }),
        shape = RoundedCornerShape(if (round) 26.dp else 12.dp),
        textStyle = MaterialTheme.typography.bodyMedium,
        keyboardOptions = KeyboardOptions.Default,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = s.accent, unfocusedBorderColor = s.line, focusedContainerColor = s.surface, unfocusedContainerColor = s.surface, cursorColor = s.accent,
        ),
    )
}

@Composable
private fun Crumb(n: Int, label: String, onClick: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.height(32.dp).clip(RoundedCornerShape(8.dp)).background(s.accentTint).border(1.dp, s.accentFill, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick).padding(start = 4.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(20.dp).clip(RoundedCornerShape(6.dp)).background(s.accentFill), contentAlignment = Alignment.Center) {
            Text("$n", style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp), color = s.onAccentFill)
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = s.onAccentFill, maxLines = 1)
    }
}

@Composable
private fun SceneHeader(sc: PlayItem.Scene, pinned: Boolean, onToggle: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).background(if (pinned) s.surface else s.bg)
            .drawBehind {
                drawLine(if (pinned) s.line else s.lineSoft, Offset(0f, size.height), Offset(size.width, size.height), 1f)
                if (pinned) drawRect(s.accent, size = Size(3.dp.toPx(), size.height))
            }
            .clickable(onClick = onToggle).padding(start = 16.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(sc.title, style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sc.title != sc.label) Text("label ${sc.label}:", style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace), color = s.accentText.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text("${sc.lines} lines", style = MaterialTheme.typography.labelSmall, color = s.faint)
        Icon(if (sc.collapsed) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess, null, tint = s.muted)
    }
}

@Composable
private fun PlayRow(
    item: PlayItem,
    ctx: GameCtx,
    query: String,
    highlight: Long?,
    onToggleScene: (String) -> Unit,
    onPick: (Long, Int) -> Unit,
    onChange: (Long) -> Unit,
    onTab: (Long, Int) -> Unit,
    onOpenPicture: (List<PlayItem.Picture>, Int) -> Unit = { _, _ -> },
    playingVideo: String? = null,
    onPlayVideo: (String) -> Unit = {},
    onEvent: (StoryEvent) -> Unit = {},
    onRef: (Long) -> Unit,
) {
    val s = Story.colors
    val q = query.trim()
    when (item) {
        is PlayItem.Scene -> SceneHeader(item, pinned = false) { onToggleScene(item.label) }
        is PlayItem.Line -> {
            val match = q.isNotEmpty() && item.e.text.contains(q, ignoreCase = true)
            val dim = q.isNotEmpty() && !match
            LineBubble(ctx, item.e, match = match, flash = highlight == item.e.seq, dim = dim)
        }
        is PlayItem.Narration -> {
            val dim = q.isNotEmpty() && !item.e.text.contains(q, ignoreCase = true)
            Text(
                item.e.text, Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp),
                style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic, lineHeight = 21.sp),
                color = s.muted.copy(alpha = if (dim) 0.35f else 1f), textAlign = TextAlign.Center,
            )
        }
        is PlayItem.Marker -> Text(
            if (item.e.kind == com.storyanalyser.domain.TimelineKind.SECTION.ordinal) item.e.text else "— ${markerText(item.e.text)} —",
            Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelMedium, color = s.faint, textAlign = TextAlign.Center,
        )
        is PlayItem.Pending -> PendingChoice(item, onPick)
        is PlayItem.Made -> MadeChoice(item, onChange)
        is PlayItem.Tabs -> BranchTabs(item, onTab)
        is PlayItem.Picture -> PictureCard(ctx.id, item, playing = playingVideo == item.key, onPlay = { onPlayVideo(item.key) }) { onOpenPicture(listOf(item), 0) }
        is PlayItem.Pictures -> VariantStrip(ctx.id, item) { i -> onOpenPicture(item.items, i) }
        is PlayItem.Ref -> Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(enabled = item.e.targetSeq != null) { item.e.targetSeq?.let(onRef) }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(16.dp), tint = if (item.e.targetSeq != null) s.accentText else s.faint)
            Spacer(Modifier.width(6.dp))
            val verb = if (item.e.kind == com.storyanalyser.domain.TimelineKind.CALL_REF.ordinal) "Calls" else "Continues at"
            Text("$verb ${item.e.text}", style = MaterialTheme.typography.labelLarge, color = if (item.e.targetSeq != null) s.accentText else s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        is PlayItem.EventLink -> EventLinkRow(item.event) { onEvent(item.event) }
        is PlayItem.End -> Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Outlined.OutlinedFlag, null, tint = s.faint, modifier = Modifier.size(18.dp))
            Text(item.text, style = MaterialTheme.typography.labelMedium, color = s.faint)
        }
    }
}

/** Visual-novel text box: avatar + "Name | Relationship" tag + text. */
@Composable
fun LineBubble(ctx: GameCtx, e: TimelineEntity, match: Boolean = false, flash: Boolean = false, dim: Boolean = false) {
    val s = Story.colors
    val key = e.speakerKey
    // the line's own portrait (Ren'Py side image for its expression), else the character's avatar
    val av = ctx.avatar(key).let { a -> e.attrs?.substringAfter(";face=", "")?.ifEmpty { null }?.let { f -> a.copy(asset = f, faceIndex = null, customFile = null) } ?: a }
    val colors = avatarColors(av.key, av.color)
    val rel = ctx.relationToProtagonist(key)
    // books: the reader was not sure who says this line
    val guess = e.attrs?.substringBefore(';')?.split(' ')?.contains("guess") == true
    val tag = (if (rel != null) "${ctx.name(key)}  |  $rel" else ctx.name(key)) + if (guess) " · guess" else ""
    val edge = when { flash -> s.accent; match -> s.accentText.copy(alpha = 0.7f); else -> s.line }
    Row(Modifier.fillMaxWidth().then(if (dim) Modifier.padding(0.dp) else Modifier), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Avatar(av, 40.dp, modifier = Modifier.padding(top = 12.dp))
        Box(Modifier.weight(1f).padding(top = 11.dp)) {
            Text(
                e.text,
                Modifier.fillMaxWidth()
                    .then(if (flash) Modifier.drawBehind { drawRoundRect(s.accent.copy(alpha = 0.25f), topLeft = Offset(-12f, -12f), size = Size(size.width + 24f, size.height + 24f), cornerRadius = CornerRadius(40f)) } else Modifier)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Brush.verticalGradient(listOf(s.surface, s.surface.copy(alpha = 0.7f).compositeOverBg(s.bg))))
                    .border(if (flash || match) 1.5.dp else 1.dp, edge, RoundedCornerShape(12.dp))
                    .padding(start = 14.dp, end = 14.dp, top = 17.dp, bottom = 12.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = s.text.copy(alpha = if (dim) 0.35f else 1f),
            )
            Row(
                Modifier.padding(start = 12.dp).offset(y = (-11).dp).clip(RoundedCornerShape(6.dp)).background(s.accentTint)
                    .border(1.dp, s.accentEdge, RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 2.dp),
            ) {
                Text(tag, style = MaterialTheme.typography.labelMedium, color = colors.tag, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private fun Color.compositeOverBg(bg: Color): Color = androidx.compose.ui.graphics.lerp(bg, this, this.alpha).copy(alpha = 1f)


@Composable
private fun PendingChoice(item: PlayItem.Pending, onPick: (Long, Int) -> Unit) {
    val s = Story.colors
    Column(
        Modifier.fillMaxWidth().padding(2.dp)
            .drawBehind { drawRoundRect(s.accent.copy(alpha = 0.16f), topLeft = Offset(-16f, -16f), size = Size(size.width + 32f, size.height + 32f), cornerRadius = CornerRadius(70f)) }
            .clip(RoundedCornerShape(16.dp))
            .background(Brush.verticalGradient(listOf(s.section.copy(alpha = 0.8f), s.accentTint)))
            .border(1.dp, s.accentEdge, RoundedCornerShape(16.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.CallSplit, null, Modifier.size(14.dp), tint = s.accentText)
            Spacer(Modifier.width(6.dp))
            Text("MAKE A CHOICE", style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp, fontSize = 10.5.sp), color = s.accentText)
        }
        if (item.menu.text.isNotBlank() && item.menu.text != "Choice") {
            Text(item.menu.text, Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 4.dp), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        }
        item.options.forEachIndexed { i, o ->
            val (label, cond) = optionText(o.text)
            Column(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).background(s.bg.copy(alpha = 0.7f))
                    .border(1.dp, s.accent, RoundedCornerShape(12.dp)).clickable { onPick(item.menu.seq, i) }.padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Text(label, style = MaterialTheme.typography.bodyMedium, color = s.accentText, textAlign = TextAlign.Center)
                if (cond != null) Text(cond, style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace), color = s.faint)
            }
        }
    }
}

@Composable
private fun MadeChoice(item: PlayItem.Made, onChange: (Long) -> Unit) {
    val s = Story.colors
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (item.menu.text.isNotBlank() && item.menu.text != "Choice") Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.CallSplit, null, Modifier.size(13.dp), tint = s.faint); Spacer(Modifier.width(5.dp))
            Text(item.menu.text, style = MaterialTheme.typography.bodySmall, color = s.faint, textAlign = TextAlign.Center)
        }
        Row(
            Modifier.heightIn(min = 48.dp)
                .drawBehind { drawRoundRect(s.accent.copy(alpha = 0.14f), topLeft = Offset(-10f, -10f), size = Size(size.width + 20f, size.height + 20f), cornerRadius = CornerRadius(40f)) }
                .clip(RoundedCornerShape(12.dp)).background(s.accentFill).border(1.dp, s.accentEdge, RoundedCornerShape(12.dp)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Check, null, Modifier.padding(start = 14.dp).size(16.dp), tint = s.onAccentFill)
            Text(optionText(item.option.text).first, Modifier.padding(start = 6.dp, end = 6.dp).weight(1f, fill = false), style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.5.sp), color = s.onAccentFill)
            Box(Modifier.height(48.dp).width(1.dp).background(s.accentEdge))
            Box(Modifier.height(48.dp).clickable { onChange(item.menu.seq) }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                Text("Change", style = MaterialTheme.typography.labelLarge, color = s.accentText)
            }
        }
    }
}

@Composable
private fun BranchTabs(item: PlayItem.Tabs, onTab: (Long, Int) -> Unit) {
    val s = Story.colors
    // Player choices are a tinted accent card (easy to spot while flinging); conditions a quieter outlined one.
    val isChoice = !item.isCondition
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(if (isChoice) s.accentTint else s.surface.copy(alpha = 0.5f))
            .border(if (isChoice) 1.5.dp else 1.dp, if (isChoice) s.accent else s.line, shape)
            .drawBehind { if (isChoice) drawRect(s.accent, size = Size(4.dp.toPx(), size.height)) }
            .padding(top = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val prompt = item.head.text.takeIf { isChoice && it.isNotBlank() && it != "Choice" }
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.CallSplit, null, Modifier.size(15.dp), tint = if (isChoice) s.accentText else s.faint); Spacer(Modifier.width(6.dp))
            Text(
                if (isChoice) "CHOICE · ${item.labels.size} options" else "Depends on earlier choices",
                style = MaterialTheme.typography.labelMedium, color = if (isChoice) s.accentText else s.faint,
            )
        }
        if (prompt != null) Text(prompt, Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.bodyMedium, color = s.text)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
            item.labels.forEachIndexed { i, l ->
                val sel = i == item.selected
                Box(
                    Modifier.heightIn(min = 48.dp).clickable { onTab(item.head.seq, i) }
                        .drawBehind { if (sel) drawRect(s.accent, topLeft = Offset(0f, size.height - 3.dp.toPx()), size = Size(size.width, 3.dp.toPx())) }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        optionText(l).first, style = MaterialTheme.typography.labelLarge,
                        color = if (sel) s.onAccentFill else s.muted, maxLines = 1,
                        fontWeight = if (sel) androidx.compose.ui.text.font.FontWeight.SemiBold else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun SceneNavigator(app: StoryApp, ctx: GameCtx, mode: BranchMode, onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    val s = Story.colors
    var q by remember { mutableStateOf("") }
    var list by remember { mutableStateOf<List<TimelineEntity>?>(null) }
    LaunchedEffect(q) { delay(200); list = app.repository.scenes(ctx.id, q.trim()) }
    com.storyanalyser.ui.components.StorySheet(onDismiss) {
        Text("Jump to scene", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 20.dp, bottom = 12.dp))
        SearchField(q, { q = it }, "Search scenes or labels", Modifier.fillMaxWidth().padding(horizontal = 16.dp), round = true)
        Spacer(Modifier.height(8.dp))
        val l = list
        when {
            l == null -> SkeletonList(rows = 4)
            l.isEmpty() -> Text("No scenes match", Modifier.fillMaxWidth().padding(24.dp), textAlign = TextAlign.Center, color = s.faint)
            else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                items(l, key = { it.seq }) { e ->
                    val i = l.indexOf(e)
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { onPick(e.seq) }.padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(s.accentTint), contentAlignment = Alignment.Center) {
                            Text("${i + 1}", style = MaterialTheme.typography.labelMedium, color = s.accentText)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(e.text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("label ${e.label ?: e.text}", style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace), color = s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, tint = s.faint, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}


/** `"gui/content_warning.png"` → `content_warning`; `bg park night` stays as is. */
internal fun markerText(raw: String): String {
    val t = raw.trim()
    if (t.length >= 2 && (t.first() == '"' || t.first() == '\'') && t.last() == t.first()) {
        return t.substring(1, t.length - 1).substringAfterLast('/').substringBeforeLast('.').replace('_', ' ')
    }
    return t
}
