package com.storyanalyser.ui.adult

import com.storyanalyser.ui.KeptState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.Whatshot
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.storyanalyser.StoryApp
import com.storyanalyser.data.AdultScene
import com.storyanalyser.data.GameRepository.ScenePicture
import com.storyanalyser.data.StoryContents
import com.storyanalyser.domain.AdultCategory
import com.storyanalyser.image.GameImage
import com.storyanalyser.ui.AdultQueue
import com.storyanalyser.ui.Dest
import com.storyanalyser.ui.GameCtx
import com.storyanalyser.ui.LocalSnacks
import com.storyanalyser.ui.Navigator
import com.storyanalyser.ui.components.Avatar
import com.storyanalyser.ui.components.BarIcon
import com.storyanalyser.ui.components.EmptyState
import com.storyanalyser.ui.components.SkeletonList
import com.storyanalyser.ui.components.StoryTopBar
import com.storyanalyser.ui.components.TitleText
import com.storyanalyser.ui.theme.Story
import kotlinx.coroutines.launch

/**
 * The game's sex scenes, by kind: tabs for each category, a filter by character, and a reader that
 * plays the chosen ones back to back. Long-press a scene to remove it from the list.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AdultScreen(app: StoryApp, ctx: GameCtx, nav: Navigator, openDrawer: () -> Unit) {
    val s = Story.colors
    val snacks = LocalSnacks.current
    val scope = rememberCoroutineScope()
    var scenes by remember(ctx.id) { mutableStateOf<List<AdultScene>?>(null) }
    var contents by remember(ctx.id) { mutableStateOf<StoryContents?>(null) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(ctx.id, ctx.game.analysisVersion, ctx.game.lastScanAt, reload) {
        contents = app.repository.contents(ctx.id)
        scenes = app.repository.adultScenes(ctx.id)
    }
    /** Each scene's picture, looked up once so rows keep their height while scrolling (scene start → picture or none). */
    val pictures = remember(ctx.id) { androidx.compose.runtime.mutableStateMapOf<Long, ScenePicture?>() }
    LaunchedEffect(scenes) { for (sc in scenes.orEmpty()) if (sc.start !in pictures) pictures[sc.start] = app.repository.scenePicture(ctx.id, sc.start, sc.end) }
    var category by KeptState.remember("adult:cat:${ctx.id}") { null as AdultCategory? }
    var person by KeptState.remember("adult:person:${ctx.id}") { null as String? }
    var onlyCertain by KeptState.remember("adult:certain:${ctx.id}") { false }
    var query by KeptState.remember("adult:q:${ctx.id}") { "" }
    val listState = KeptState.remember("adult:list:${ctx.id}") { androidx.compose.foundation.lazy.LazyListState() }.value
    /** Lines of each scene that contain the search text (scene start → count). */
    var lineHits by remember(ctx.id) { mutableStateOf<Pair<String, Map<Long, Int>>?>(null) }
    var removing by remember { mutableStateOf<AdultScene?>(null) }
    // books: pages of each scene, the saved ones, and export
    val isBook = ctx.game.engine == "BOOK"
    var saved by remember(ctx.id) { mutableStateOf<List<com.storyanalyser.data.GameRepository.SavedPages>>(emptyList()) }
    var onlySaved by KeptState.remember("adult:saved:${ctx.id}") { false }
    LaunchedEffect(ctx.id, reload) { if (isBook) saved = app.repository.savedPages(ctx.id) }
    var exportFormat by remember { mutableStateOf<com.storyanalyser.book.BookExport.Format?>(null) }
    LaunchedEffect(ctx.id) { if (isBook) exportFormat = com.storyanalyser.book.BookExport.formatOf(app, ctx.id) }
    val exporter = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument(exportFormat?.mime ?: "application/epub+zip"),
    ) { uri ->
        if (uri != null) app.appScope.launch {
            val r = runCatching { com.storyanalyser.book.BookExport.export(app, ctx.id, saved, uri) }
            snacks.show(r.fold({ n -> "Exported $n page${if (n == 1) "" else "s"}" }, { "Export failed: ${it.message}" }))
        }
    }

    // the on-device picture check: finds scenes told by pictures (and flashbacks of them)
    val key = com.storyanalyser.ai.PictureCheck.jobKey(ctx.id)
    var picTick by remember { mutableStateOf(0) }
    LaunchedEffect(key) { while (true) { kotlinx.coroutines.delay(700); picTick++ } }
    val picTask = remember(picTick) { app.ai.running[key] }
    var picRan by remember(ctx.id) { mutableStateOf(false) }
    LaunchedEffect(picTask == null) { if (picTask == null && picRan) { picRan = false; reload++ } }
    val rated = remember(ctx.id, reload) { app.irStore.readPictureScores(ctx.id).size }
    fun checkPictures() {
        picRan = true
        app.ai.backgroundJob(key, ctx.id, "Checking pictures · ${ctx.game.displayName}") { st -> app.pictureCheck.run(ctx.id, st) }
            ?: snacks.show("Already checking")
    }
    // the AI's reading
    val v by app.adultReading.version.collectAsState()
    var notes by remember(ctx.id) { mutableStateOf<com.storyanalyser.data.reading.AdultNotes?>(null) }
    LaunchedEffect(ctx.id, v) {
        val was = notes?.complete
        notes = app.repository.adultNotes(ctx.id)
        if (notes?.complete != was) reload++
    }
    val finding = remember(picTick, v) { app.adultReading.running(ctx.id) }
    fun find(fresh: Boolean = false) {
        if (!app.reading.ready) { snacks.show("Connect an AI model in Settings › AI first"); return }
        if (fresh) app.adultReading.forget(ctx.id)
        if (!app.adultReading.start(ctx.game)) snacks.show("Already looking")
    }

    Column(Modifier.fillMaxSize()) {
        StoryTopBar(
            title = { TitleText("Adult scenes") },
            leading = { BarIcon(Icons.Outlined.Menu, "Open navigation", openDrawer) },
            actions = {
                var menu by remember { mutableStateOf(false) }
                Box {
                    BarIcon(Icons.Outlined.MoreVert, "More", { menu = true })
                    DropdownMenu(menu, { menu = false }, containerColor = s.surface) {
                        DropdownMenuItem(
                            { Column { Text(if (rated == 0) "Check pictures" else "Check pictures again"); Text(if (rated == 0) "On this phone; finds scenes told by pictures" else "$rated rated · rates new ones", style = MaterialTheme.typography.labelSmall, color = s.faint) } },
                            leadingIcon = { Icon(Icons.Outlined.Image, null) }, enabled = picTask == null, onClick = { menu = false; checkPictures() },
                        )
                        if (notes != null) DropdownMenuItem(
                            { Column { Text("Find scenes again"); Text("Reads the story from the start", style = MaterialTheme.typography.labelSmall, color = s.faint) } },
                            leadingIcon = { Icon(Icons.Outlined.AutoAwesome, null) }, enabled = finding == null, onClick = { menu = false; find(fresh = true) },
                        )
                        if (isBook) DropdownMenuItem(
                            { Column { Text("Export saved pages"); Text(if (saved.isEmpty()) "Save scenes with the bookmark first" else "${saved.size} saved · ${(exportFormat ?: com.storyanalyser.book.BookExport.Format.EPUB).ext.uppercase()}", style = MaterialTheme.typography.labelSmall, color = s.faint) } },
                            leadingIcon = { Icon(Icons.Outlined.FileDownload, null) }, enabled = saved.isNotEmpty(),
                            onClick = { menu = false; val f = exportFormat ?: com.storyanalyser.book.BookExport.Format.EPUB; exporter.launch("${ctx.game.displayName} - saved pages.${f.ext}") },
                        )
                    }
                }
            },
        )
        // running checks: one slim line each
        picTask?.let { t -> SlimProgress(t.progress(), null) { app.ai.stopBackground(key) } }
        FindCard(app, ctx, notes, finding, app.adultReading.problems[ctx.id], quick = scenes.orEmpty().count { "ai" !in it.signals && "user" !in it.signals }, Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) { find() }
        val all = scenes
        if (all == null) { SkeletonList(); return@Column }
        if (all.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(Icons.Outlined.Whatshot, if (notes?.complete == true) "No adult scenes" else "Nothing found yet", (if (notes?.complete == true) "The AI read the whole story." else "Let the AI read the story to find them.") + " You can mark one yourself from the timeline (⋮ → Mark as adult scene).")
            }
            return@Column
        }
        // search: the scene's title, chapter, people and kinds, and the words of its lines
        val q = query.trim()
        LaunchedEffect(q, all) {
            if (q.length < 2) { lineHits = null; return@LaunchedEffect }
            kotlinx.coroutines.delay(300)
            val (_, lines) = app.repository.searchStory(ctx.id, q, limit = 5000)
            val starts = all.map { it.start }.toLongArray()
            val m = HashMap<Long, Int>()
            for (l in lines) {
                var i = java.util.Arrays.binarySearch(starts, l.seq)
                if (i < 0) i = -i - 2
                if (i >= 0 && l.seq <= all[i].end) m.merge(all[i].start, 1, Int::plus)
            }
            lineHits = q to m
        }
        val hitsNow = lineHits?.takeIf { it.first == q }?.second
        fun matches(sc: AdultScene): Boolean {
            if (q.length < 2) return true
            val ev = contents?.containing(sc.start)
            val text = listOfNotNull(sc.title, sc.what, ev?.title, ev?.let { contents?.groups?.getOrNull(it.group)?.title }).joinToString(" ") + " " +
                sc.people.joinToString(" ") { ctx.name(it) } + " " + sc.categories.mapNotNull { AdultCategory.of(it)?.label }.joinToString(" ")
            return text.contains(q, true) || (hitsNow?.get(sc.start) ?: 0) > 0
        }
        val savedStarts = saved.map { it.start }.toSet()
        val base = all.filter { (!onlyCertain || it.certain || all.all { x -> x.certain }) && (!onlySaved || it.start in savedStarts) && (person == null || person in it.people) && matches(it) }
        val shown = base.filter { category == null || category!!.key in it.categories }

        Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 2.dp)) {
            com.storyanalyser.ui.timeline.SearchField(query, { query = it }, "Search scenes, people, kinds, lines", Modifier.fillMaxWidth(), round = true)
        }
        if (q.length >= 2 && hitsNow == null) Text("Searching the lines…", Modifier.padding(start = 20.dp, top = 4.dp), style = MaterialTheme.typography.labelMedium, color = s.faint)
        // one row: read them all, who, how sure, then every kind with how many scenes
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Tab(if (shown.size == 1) "Read this scene" else "Read all ${shown.size}", null, true, icon = Icons.AutoMirrored.Outlined.MenuBook) {
                if (shown.isNotEmpty()) nav.go(Dest.Timeline(adult = AdultQueue(shown.map { it.start to it.end }, 0, category?.label ?: "Adult scenes")))
            }
            var open by remember { mutableStateOf(false) }
            Box {
                Tab(person?.let { ctx.name(it) } ?: "Everyone", null, person != null, trailing = true) { open = true }
                DropdownMenu(open, { open = false }, containerColor = s.surface) {
                    DropdownMenuItem({ Text("Everyone") }, onClick = { person = null; open = false })
                    all.flatMap { it.people }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(40).forEach { (k, n) ->
                        DropdownMenuItem({ Text("${ctx.name(k)} · $n") }, leadingIcon = { Avatar(ctx.avatar(k), 26.dp, ring = 1.dp) }, onClick = { person = k; open = false })
                    }
                }
            }
            if (all.any { !it.certain }) Tab(if (notes?.complete == true) "Hide implied" else "Only certain", null, onlyCertain) { onlyCertain = !onlyCertain }
            if (isBook) Tab("Saved", saved.size, onlySaved) { onlySaved = !onlySaved }
            Box(Modifier.width(1.dp).height(24.dp).background(s.line))
            Tab("All", base.size, category == null) { category = null }
            for (c in AdultCategory.entries) {
                val n = base.count { c.key in it.categories }
                if (n > 0 || category == c) Tab(c.label, n, category == c) { category = if (category == c) null else c }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (shown.isEmpty()) item(key = "none") { Text(if (q.length >= 2) "No scenes match \u201C$q\u201D" else "No scenes of this kind", Modifier.fillMaxWidth().padding(32.dp), color = s.faint) }
            items(shown, key = { it.start }) { sc ->
                val ev = contents?.containing(sc.start)
                SceneCard(app, ctx, sc, pictures[sc.start], sc.title.ifEmpty { ev?.title ?: "Scene" }, if (sc.title.isNotEmpty()) ev?.title else contents?.groups?.getOrNull(ev?.group ?: -1)?.title, hitsNow?.get(sc.start),
                    book = isBook, saved = sc.start in savedStarts,
                    onSave = { pages, on ->
                        scope.launch {
                            app.repository.setSaved(ctx.id, com.storyanalyser.data.GameRepository.SavedPages(sc.start, sc.end, pages, sc.title.ifEmpty { ev?.title ?: "Scene" }), on)
                            saved = app.repository.savedPages(ctx.id)
                            snacks.show(if (on) "Saved ${pagesText(pages)}" else "Removed from saved pages")
                        }
                    },
                    onClick = { nav.go(Dest.Timeline(adult = AdultQueue(shown.map { it.start to it.end }, shown.indexOf(sc), category?.label ?: "Adult scenes"))) },
                    onLongClick = { removing = sc },
                )
            }
        }
    }
    removing?.let { sc ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Not an adult scene?") },
            text = { Text("Removes it from this list. It stays removed when the game is analysed again.") },
            confirmButton = { TextButton({ scope.launch { app.repository.editAdultScenes(ctx.id, "-${sc.start}"); reload++ }; removing = null }) { Text("Remove") } },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel") } },
            containerColor = s.surface,
        )
    }
}

/** Finding the scenes with the AI: start, progress, what couldn't be read. Nothing once it is all done. */
@Composable
private fun FindCard(
    app: StoryApp, ctx: GameCtx, n: com.storyanalyser.data.reading.AdultNotes?, task: com.storyanalyser.ai.AiTask?, problem: String?, quick: Int, modifier: Modifier, find: () -> Unit,
) {
    val s = Story.colors
    val shape = RoundedCornerShape(16.dp)
    val models = app.reading.pool().readers.joinToString(", ") { com.storyanalyser.data.reading.ModelPool.short(it.model).removeSuffix(":free") }
    @Composable fun small(t: String, color: androidx.compose.ui.graphics.Color = s.muted) = Text(t, style = MaterialTheme.typography.bodySmall, color = color, maxLines = 5, overflow = TextOverflow.Ellipsis)
    val done = n?.complete == true
    if (task == null && done && n!!.unread.isEmpty() && n.unjudged == 0) {
        Text("Read by AI", modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelMedium, color = s.faint)
        return
    }
    Column(modifier.fillMaxWidth().clip(shape).background(s.surface).border(1.dp, s.line, shape).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (task != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(task.answer.status ?: "Starting", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                TextButton({ app.adultReading.stop(ctx.id) }) { Text("Stop", color = s.accentText) }
            }
            val f = n?.let { com.storyanalyser.ai.AdultReading.fraction(it) } ?: 0f
            LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth(), color = s.accent, trackColor = s.line)
            small("With $models", s.faint)
            problem?.let { small(it, s.accentText) }
        } else {
            val started = n != null && n.partsDone > 0
            Text(
                when {
                    done -> "${n!!.unread.size + n.unjudged} part${if (n.unread.size + n.unjudged == 1) "" else "s"} of the story could not be read or checked"
                    started -> "Stopped at part ${n!!.partsDone} of ${n.parts.size}"
                    else -> "Find scenes with AI"
                },
                style = MaterialTheme.typography.titleSmall,
            )
            if (!started) small("The AI reads the whole story, understands what happens, and lists each scene with who is in it and what kind it is." + (if (quick > 0) " Until then you see this phone's quick look, which only goes by words and pictures." else "") + " The text is sent to: ${models.ifEmpty { "no model yet (Settings › AI)" }}.")
            problem?.let { small("Stopped: $it", s.accentText) }
            com.storyanalyser.ui.components.AccentButton(if (done) "Try those again" else if (started) "Continue" else "Find scenes", find, Modifier.fillMaxWidth(), height = 44.dp)
        }
    }
}

@Composable
private fun SlimProgress(text: String, progress: Float?, onStop: (() -> Unit)?) {
    val s = Story.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = s.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (onStop != null) TextButton(onStop) { Text("Stop") }
        }
        if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = s.accent)
        else LinearProgressIndicator(Modifier.fillMaxWidth(), color = s.accent)
    }
}

@Composable
private fun Tab(text: String, count: Int?, on: Boolean, trailing: Boolean = false, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.height(36.dp).clip(RoundedCornerShape(18.dp)).background(if (on) s.accentTint else s.surface)
            .border(1.dp, if (on) s.accentEdge else s.line, RoundedCornerShape(18.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(16.dp), tint = if (on) s.onAccentFill else s.text)
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (on) s.onAccentFill else s.text)
        if (count != null) Text("$count", style = MaterialTheme.typography.labelMedium, color = if (on) s.onAccentFill.copy(alpha = 0.75f) else s.faint)
        if (trailing) Icon(Icons.Outlined.ExpandMore, null, Modifier.size(16.dp), tint = s.faint)
    }
}

/**
 * A scene as a full-width card: its picture (or a still of its video) behind the text, darkened
 * towards the bottom. The card grows with its text, so nothing is cut off; without a picture it is
 * plain and only as tall as the text.
 */
@OptIn(ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SceneCard(
    app: StoryApp, ctx: GameCtx, sc: AdultScene, picture: ScenePicture?, title: String, group: String?, lineMatches: Int?,
    book: Boolean = false, saved: Boolean = false, onSave: (IntRange, Boolean) -> Unit = { _, _ -> },
    onClick: () -> Unit, onLongClick: () -> Unit,
) {
    val s = Story.colors
    var pages by remember(sc.start) { mutableStateOf<IntRange?>(null) }
    LaunchedEffect(sc.start) { if (book) pages = app.repository.pageRange(ctx.id, sc.start, sc.end) }
    // a picture that can't be opened leaves the plain card
    var broken by remember(sc.start, picture) { mutableStateOf(false) }
    val pic = picture?.takeUnless { broken }
    val model: Any? = pic?.let { p -> if (!p.video) GameImage(ctx.id, p.path) else p.poster?.let { GameImage(ctx.id, it) } ?: com.storyanalyser.image.GameVideoFrame(ctx.id, p.path) }
    val onPicture = model != null
    val strong = if (onPicture) Color.White else s.text
    val soft = if (onPicture) Color.White.copy(alpha = 0.86f) else s.muted
    val faint = if (onPicture) Color.White.copy(alpha = 0.72f) else s.faint
    val shape = RoundedCornerShape(16.dp)
    val implied = "ai" in sc.signals && !sc.certain
    Box(
        Modifier.fillMaxWidth().then(if (onPicture) Modifier.heightIn(min = 200.dp) else Modifier).clip(shape).background(s.surface).border(1.dp, s.line, shape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.BottomStart,
    ) {
        if (model != null) {
            AsyncImage(model, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop, onError = { broken = true })
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(0f to SCRIM.copy(alpha = 0.15f), 0.42f to SCRIM.copy(alpha = 0.72f), 1f to SCRIM.copy(alpha = 0.94f))))
        }
        Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = if (onPicture) 56.dp else 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!onPicture && implied) Badge("Implied", null, false)
            Text(title, style = MaterialTheme.typography.titleMedium, color = strong)
            if (sc.what.isNotEmpty()) Text(sc.what, style = MaterialTheme.typography.bodyMedium, color = soft)
            val cats = sc.categories.mapNotNull { AdultCategory.of(it) }.sortedBy { it.ordinal }
            if (cats.isNotEmpty()) FlowRow(Modifier.padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (c in cats) Text(
                    c.label, Modifier.clip(RoundedCornerShape(12.dp)).background(if (onPicture) Color(0xE63A3358) else s.accentTint).padding(horizontal = 9.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelMedium, color = if (onPicture) Color(0xFFD9D0FF) else s.onAccentFill,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val who = sc.people.take(4)
                if (who.isNotEmpty()) Box(Modifier.width((24 + 15 * (who.size - 1)).dp).height(24.dp)) {
                    who.forEachIndexed { i, k -> Avatar(ctx.avatar(k), 24.dp, ring = 1.dp, modifier = Modifier.offset(x = (15 * i).dp)) }
                }
                val meta = listOfNotNull(
                    lineMatches?.let { "$it line${if (it == 1) "" else "s"} match" },
                    pages?.let { pagesText(it) },
                    group, if (sc.lines > 0) "${sc.lines} line${if (sc.lines == 1) "" else "s"}" else null,
                    if ("user" in sc.signals) "marked by you" else if ("ai" !in sc.signals) "quick look" else null,
                )
                Text(meta.joinToString(" · "), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = faint)
                if (book) {
                    val p = pages
                    androidx.compose.material3.IconButton({ if (p != null) onSave(p, !saved) }, enabled = p != null) {
                        Icon(if (saved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder, if (saved) "Remove from saved pages" else "Save these pages", tint = if (saved) s.accentText else faint)
                    }
                }
            }
        }
        if (onPicture) Row(Modifier.align(Alignment.TopEnd).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (implied) Badge("Implied", null, true)
            if (pic!!.video) Badge("Video", Icons.Outlined.Videocam, true)
        }
    }
}

/** Behind text on a picture, whatever the theme. */
private val SCRIM = Color(0xFF12131C)

@Composable
private fun Badge(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector?, onPicture: Boolean) {
    val s = Story.colors
    val color = if (onPicture) Color.White else s.muted
    Row(
        Modifier.clip(RoundedCornerShape(12.dp)).background(if (onPicture) SCRIM.copy(alpha = 0.75f) else s.lineSoft).padding(horizontal = 9.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(13.dp), tint = color)
        Text(text, style = MaterialTheme.typography.labelSmall, color = color)
    }
}

private fun pagesText(r: IntRange) = if (r.first == r.last) "p. ${r.first}" else "pp. ${r.first}–${r.last}"
