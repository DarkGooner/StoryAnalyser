package com.storyanalyser.ui.timeline

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.storyanalyser.StoryApp
import com.storyanalyser.data.GameRepository.MediaFile
import com.storyanalyser.data.PlayItem
import com.storyanalyser.data.db.TimelineEntity
import com.storyanalyser.image.GameImage
import com.storyanalyser.image.GameVideoFrame
import com.storyanalyser.ui.KeptState
import com.storyanalyser.ui.theme.Story
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class Sort(val label: String) { NAME("Name"), NAME_DOWN("Name, Z to A"), STORY("Story order"), SIZE("Largest first") }

/** Splits names into text and numbers so "cg_2" comes before "cg_10". */
private val natural = Comparator<String> { a, b ->
    var i = 0; var j = 0
    while (i < a.length && j < b.length) {
        if (a[i].isDigit() && b[j].isDigit()) {
            var x = i; while (x < a.length && a[x].isDigit()) x++
            var y = j; while (y < b.length && b[y].isDigit()) y++
            val m = a.substring(i, x).trimStart('0'); val n = b.substring(j, y).trimStart('0')
            if (m.length != n.length) return@Comparator m.length - n.length
            val c = m.compareTo(n); if (c != 0) return@Comparator c
            i = x; j = y
        } else {
            val c = a[i].lowercaseChar().compareTo(b[j].lowercaseChar()); if (c != 0) return@Comparator c
            i++; j++
        }
    }
    (a.length - i) - (b.length - j)
}

/** A folder's name, what is directly in it, and how much is below it. */
private class Folder(val path: String) {
    val name: String get() = path.substringAfterLast('/').ifEmpty { "All files" }
    val folders = java.util.TreeMap<String, Folder>(natural)
    val files = ArrayList<MediaFile>()
    var total = 0
    val cover: MediaFile? get() = files.firstOrNull { !it.video } ?: folders.values.firstNotNullOfOrNull { it.cover } ?: files.firstOrNull()

    companion object {
        fun tree(all: List<MediaFile>): Folder {
            val root = Folder("")
            for (f in all) {
                var at = root; at.total++
                if (f.folder.isNotEmpty()) for (p in f.folder.split('/')) { at = at.folders.getOrPut(p) { Folder(if (at.path.isEmpty()) p else "${at.path}/$p") }; at.total++ }
                at.files += f
            }
            return root
        }
    }

    fun find(p: String): Folder? = if (p.isEmpty()) this else p.split('/').fold(this as Folder?) { f, n -> f?.folders?.get(n) }
}

/**
 * Every picture and video file of the game, browsed like a file explorer: folders with a path bar on
 * top, or everything below a folder in one long grid; grid or list, names on or off, search, sorting,
 * a fast scroller, and hold to preview. Nothing is left out, interface art included. "In the story"
 * keeps the pictures the story shows, in its order.
 */
@Composable
fun GallerySheet(app: StoryApp, gameId: Long, onGoTo: (Long) -> Unit, onClose: () -> Unit) {
    val s = Story.colors
    val scope = rememberCoroutineScope()
    var all by remember(gameId) { mutableStateOf<List<MediaFile>?>(null) }
    LaunchedEffect(gameId) { all = app.repository.allMedia(gameId) }
    val root = remember(all) { all?.let { Folder.tree(it) } }
    var storyOnly by KeptState.remember("gallery:story:$gameId") { false }
    var folder by KeptState.remember("gallery:path:$gameId") { null as String? }
    var recursive by KeptState.remember("gallery:deep:$gameId") { false }
    var sort by KeptState.remember("gallery:sort:$gameId") { Sort.NAME }
    var query by KeptState.remember("gallery:query:$gameId") { "" }
    var searching by remember { mutableStateOf(query.isNotEmpty()) }
    var asList by remember { mutableStateOf(app.prefs.galleryList) }
    var names by remember { mutableStateOf(app.prefs.galleryNames) }
    var sortMenu by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<Int?>(null) }
    var preview by remember { mutableStateOf<MediaFile?>(null) }

    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // a game with one folder at the top ("game") opens inside it
        val top = remember(root) { var f = root; while (f != null && f.files.isEmpty() && f.folders.size == 1) f = f.folders.values.first(); f?.path ?: "" }
        val path = folder ?: top
        val here = remember(root, path) { root?.find(path) ?: root }
        fun up() { folder = path.substringBeforeLast('/', "") }
        val canUp = !storyOnly && path != top && path.isNotEmpty()
        BackHandler(enabled = searching || canUp) { if (searching) { searching = false; query = "" } else up() }

        val flat = storyOnly || recursive || query.isNotBlank()
        val files = remember(all, here, flat, storyOnly, query, sort) {
            val base = when {
                storyOnly -> all.orEmpty().filter { it.seq >= 0 }
                flat -> all.orEmpty().filter { path.isEmpty() || it.path.startsWith("$path/") }
                else -> here?.files.orEmpty()
            }.let { l -> if (query.isBlank()) l else query.trim().lowercase().split(' ').let { w -> l.filter { f -> f.path.lowercase().let { p -> w.all { it in p } } } } }
            when (if (storyOnly && sort == Sort.NAME) Sort.STORY else sort) {
                Sort.NAME -> base.sortedWith(compareBy(natural) { it.path })
                Sort.NAME_DOWN -> base.sortedWith(compareBy(natural) { f: MediaFile -> f.path }.reversed())
                Sort.STORY -> base.sortedWith(compareBy({ if (it.seq < 0) Long.MAX_VALUE else it.seq }, { it.path }))
                Sort.SIZE -> base.sortedByDescending { it.size }
            }
        }
        val folders = if (flat) emptyList() else here?.folders?.values?.toList().orEmpty()
        val grid = KeptState.remember("gallery:scroll:$gameId:$storyOnly:$recursive:$path:$asList") { LazyGridState() }.value

        Box(Modifier.fillMaxSize().background(s.bg)) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ if (canUp) up() else onClose() }) { Icon(if (canUp) Icons.AutoMirrored.Outlined.ArrowBack else Icons.Outlined.Close, if (canUp) "Up one folder" else "Close", tint = s.text) }
                    if (searching) SearchField(query, { query = it }, "Search file names", Modifier.weight(1f))
                    else Text(if (storyOnly) "In the story" else if (path == top) "Gallery" else here?.name ?: "Gallery", Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton({ searching = !searching; if (!searching) query = "" }) { Icon(if (searching) Icons.Outlined.Close else Icons.Outlined.Search, if (searching) "Close search" else "Search files", tint = s.text) }
                    if (!searching) {
                        IconButton({ names = !names; app.prefs.galleryNames = names }) { Icon(Icons.Outlined.TextFields, "File names", tint = if (names) s.accentText else s.muted) }
                        IconButton({ asList = !asList; app.prefs.galleryList = asList }) { Icon(if (asList) Icons.Outlined.GridView else Icons.Outlined.ViewAgenda, if (asList) "Show as grid" else "Show as list", tint = s.text) }
                        Box {
                            IconButton({ sortMenu = true }) { Icon(Icons.AutoMirrored.Outlined.Sort, "Sort", tint = s.text) }
                            DropdownMenu(sortMenu, { sortMenu = false }, containerColor = s.surface) { Sort.entries.forEach { o -> DropdownMenuItem({ Text(o.label, color = if (o == sort) s.accentText else s.text) }, onClick = { sort = o; sortMenu = false }) } }
                        }
                    }
                }
                if (all == null) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = s.accent) }; return@Column }
                val inStory = remember(all) { all!!.count { it.seq >= 0 } }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("All files · ${all!!.size}", !storyOnly) { storyOnly = false }
                    Chip("In the story · $inStory", storyOnly) { storyOnly = true }
                    if (!storyOnly) Chip("Include subfolders", recursive, Icons.Outlined.AccountTree) { recursive = !recursive }
                }
                if (!storyOnly) PathBar(path, top) { folder = it }
                if (files.isEmpty() && folders.isEmpty()) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(if (query.isNotBlank()) "No file name matches" else "Nothing here", color = s.faint) }; return@Column }
                Box(Modifier.fillMaxSize()) {
                    LazyVerticalGrid(if (asList) GridCells.Fixed(1) else GridCells.Adaptive(108.dp), Modifier.fillMaxSize().testTag("gallery-grid"), grid, contentPadding = PaddingValues(4.dp, 4.dp, 4.dp, 28.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(folders, key = { "d/" + it.path }, contentType = { "folder" }) { f -> if (asList) FolderRow(gameId, f) { folder = f.path } else FolderTile(gameId, f) { folder = f.path } }
                        itemsIndexed(files, key = { _, f -> f.path }, contentType = { _, _ -> "file" }) { i, f ->
                            MediaTile(gameId, f, asList, names, if (flat) f.folder.removePrefix(path).trim('/') else null, onClick = { viewing = i }, onHold = { preview = f }, onRelease = { preview = null })
                        }
                        item(key = "count", span = { GridItemSpan(maxLineSpan) }) {
                            val v = files.count { it.video }
                            Text(listOfNotNull(folders.size.takeIf { it > 0 }?.let { "$it folder${if (it == 1) "" else "s"}" }, "${files.size - v} picture${if (files.size - v == 1) "" else "s"}", "$v video${if (v == 1) "" else "s"}").joinToString(" · "), Modifier.padding(12.dp), style = MaterialTheme.typography.labelMedium, color = s.faint)
                        }
                    }
                    FastScrollbar(grid, folders.size + files.size, Modifier.align(Alignment.CenterEnd)) { i -> scope.launch { grid.scrollToItem(i) } }
                }
            }
            preview?.let { HoldPreview(gameId, it) }
        }
        viewing?.let { at ->
            val items = remember(files) { files.map { f -> PlayItem.Picture(TimelineEntity(gameId, f.seq, 0, 0, "", null, null, -1, null, null), f.path, f.poster) } }
            PictureViewer(gameId, items, at, onGoTo = { pic -> viewing = null; onGoTo(pic.e.seq) }) { viewing = null }
        }
    }
}

/** The folders on the way here; tap one to go back to it. */
@Composable
private fun PathBar(path: String, top: String, onOpen: (String) -> Unit) {
    val s = Story.colors
    val scroll = rememberScrollState()
    LaunchedEffect(path) { scroll.scrollTo(scroll.maxValue) }
    val parts = path.split('/').filter { it.isNotEmpty() }
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val base = top.split('/').filter { it.isNotEmpty() }.size
        // a folder whose parent holds nothing else still shows where it is
        for (i in (base - 1).coerceAtLeast(0) until parts.size) {
            val last = i == parts.lastIndex
            Text(parts[i], Modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled = !last) { onOpen(parts.take(i + 1).joinToString("/")) }.padding(horizontal = 4.dp, vertical = 8.dp), style = MaterialTheme.typography.labelMedium, color = if (last) s.accentText else s.muted)
            if (!last) Text("/", style = MaterialTheme.typography.labelMedium, color = s.faint)
        }
    }
}

@Composable
private fun FolderTile(gameId: Long, f: Folder, onClick: () -> Unit) {
    val s = Story.colors
    Column(Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(bottom = 4.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(s.surface).border(1.dp, s.line, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
            f.cover?.let { Still(gameId, it, Modifier.fillMaxSize().then(Modifier), 0.45f) }
            Icon(Icons.Outlined.Folder, null, Modifier.size(34.dp), tint = Color.White)
        }
        Text(f.name, Modifier.padding(start = 4.dp, top = 4.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("${f.total}", Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelSmall, color = s.faint)
    }
}

@Composable
private fun FolderRow(gameId: Long, f: Folder, onClick: () -> Unit) {
    val s = Story.colors
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)).background(s.surface), contentAlignment = Alignment.Center) { f.cover?.let { Still(gameId, it, Modifier.fillMaxSize(), 0.45f) }; Icon(Icons.Outlined.Folder, null, tint = Color.White) }
        Column { Text(f.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis); Text("${f.total} files", style = MaterialTheme.typography.bodySmall, color = s.faint) }
    }
}

/** A picture, or a video's frame; [alpha] dims it behind a folder icon. */
@Composable
private fun Still(gameId: Long, f: MediaFile, modifier: Modifier, alpha: Float = 1f, scale: ContentScale = ContentScale.Crop, onFail: () -> Unit = {}) {
    val model: Any = if (!f.video) GameImage(gameId, f.path) else f.poster?.let { GameImage(gameId, it) } ?: GameVideoFrame(gameId, f.path)
    AsyncImage(model, null, modifier, alpha = alpha, contentScale = scale, onError = { onFail() })
}

@Composable
private fun MediaTile(gameId: Long, f: MediaFile, list: Boolean, names: Boolean, where: String?, onClick: () -> Unit, onHold: () -> Unit, onRelease: () -> Unit) {
    val s = Story.colors
    val click by rememberUpdatedState(onClick)
    val hold by rememberUpdatedState(onHold)
    val release by rememberUpdatedState(onRelease)
    var failed by remember(f.path) { mutableStateOf(false) }
    val gestures = Modifier.semantics { contentDescription = f.name.substringBeforeLast('.'); onClick { click(); true } }.pointerInput(f.path) {
        var held = false
        detectTapGestures(
            onTap = { click() },
            onLongPress = { held = true; hold() },
            onPress = { held = false; tryAwaitRelease(); if (held) release() },
        )
    }
    Column(gestures.fillMaxWidth()) {
        Box((if (list) Modifier.fillMaxWidth().heightIn(min = 60.dp) else Modifier.fillMaxWidth().aspectRatio(1f)).clip(RoundedCornerShape(if (list) 0.dp else 4.dp)).background(s.surface), contentAlignment = Alignment.Center) {
            Still(gameId, f, if (list) Modifier.fillMaxWidth() else Modifier.fillMaxSize(), scale = if (list) ContentScale.FillWidth else ContentScale.Crop) { failed = true }
            if (f.video) Icon(Icons.Outlined.PlayCircle, "Video", Modifier.size(if (list) 52.dp else 30.dp), tint = Color.White)
            // a file that can't be drawn (or a video without a frame) still shows, with its name
            if (names && !list || failed) Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 4.dp, vertical = 2.dp)) {
                Text(f.name, style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (names && !where.isNullOrEmpty()) Text(where, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (list && names) Text(if (where.isNullOrEmpty()) f.name else "$where/${f.name}", Modifier.padding(horizontal = 10.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall, color = s.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** While a tile is held: the file at full width over a blurred copy of itself; videos play, muted. */
@Composable
private fun HoldPreview(gameId: Long, f: MediaFile) {
    Box(Modifier.fillMaxSize().background(Color.Black).testTag("hold-preview"), contentAlignment = Alignment.Center) {
        Still(gameId, f, Modifier.fillMaxSize().blur(32.dp), 0.6f)
        if (f.video) VideoPlayer(gameId, f.path, Modifier.fillMaxWidth().fillMaxHeight(0.9f))
        else Still(gameId, f, Modifier.fillMaxWidth().fillMaxHeight(0.9f), scale = ContentScale.Fit)
    }
}

/** Drag to run through thousands of files; shows while the grid moves. */
@Composable
private fun FastScrollbar(grid: LazyGridState, count: Int, modifier: Modifier, onGo: (Int) -> Unit) {
    val s = Story.colors
    val visibleCount by remember(grid) { derivedStateOf { grid.layoutInfo.visibleItemsInfo.size } }
    if (count <= visibleCount || count == 0) return
    var dragging by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    var drag by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(grid.isScrollInProgress, dragging) { if (grid.isScrollInProgress || dragging) shown = true else { delay(1200); shown = false } }
    AnimatedVisibility(shown, modifier, enter = fadeIn(), exit = fadeOut()) {
        BoxWithConstraints(Modifier.fillMaxHeight().width(30.dp)) {
            val h = constraints.maxHeight.toFloat()
            val density = LocalDensity.current
            val thumb = (h * visibleCount / count).coerceAtLeast(with(density) { 48.dp.toPx() }).coerceAtMost(h)
            val range = (count - visibleCount).coerceAtLeast(1)
            val rest = (h - thumb) * (grid.firstVisibleItemIndex.toFloat() / range).coerceIn(0f, 1f)
            val latest by rememberUpdatedState(Triple(rest, h - thumb, range))
            val go by rememberUpdatedState(onGo)
            Box(
                Modifier.align(Alignment.TopEnd).offset { androidx.compose.ui.unit.IntOffset(0, (if (dragging) drag else rest).roundToInt()) }.width(30.dp).height(with(density) { thumb.toDp() })
                    .pointerInput(Unit) {
                        detectDragGestures(onDragStart = { drag = latest.first; dragging = true }, onDragEnd = { dragging = false }, onDragCancel = { dragging = false }) { ch, d ->
                            ch.consume(); drag = (drag + d.y).coerceIn(0f, latest.second.coerceAtLeast(0f))
                            go((drag / latest.second.coerceAtLeast(1f) * latest.third).roundToInt())
                        }
                    },
                contentAlignment = Alignment.CenterEnd,
            ) { Box(Modifier.padding(end = 4.dp).width(if (dragging) 10.dp else 6.dp).fillMaxHeight().clip(RoundedCornerShape(5.dp)).background(s.accent)) }
        }
    }
}

@Composable
private fun Chip(text: String, on: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.height(34.dp).clip(RoundedCornerShape(17.dp)).background(if (on) s.accentTint else s.surface).border(1.dp, if (on) s.accentEdge else s.line, RoundedCornerShape(17.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        icon?.let { Icon(it, null, Modifier.size(16.dp), tint = if (on) s.onAccentFill else s.muted) }
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (on) s.onAccentFill else s.text, maxLines = 1)
    }
}
