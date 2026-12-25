package com.storyanalyser.ui.timeline

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import com.storyanalyser.data.db.TimelineEntity
import kotlinx.coroutines.delay
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.storyanalyser.data.EventGroup
import com.storyanalyser.data.StoryContents
import com.storyanalyser.data.StoryEvent
import com.storyanalyser.data.StoryContentsNames
import com.storyanalyser.image.GameImage
import com.storyanalyser.ui.GameCtx
import com.storyanalyser.ui.components.Avatar
import com.storyanalyser.ui.components.SkeletonList
import com.storyanalyser.ui.theme.Story

/**
 * The timeline's table of contents: the story's events (scenes) listed under episodes / chapters /
 * days, or under the script files / label families they come from when the game has no episodes.
 * Tapping an event opens just that event.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TimelineContents(
    ctx: GameCtx,
    contents: StoryContents?,
    continueAt: StoryEvent?,
    expanded: SnapshotStateMap<Int, Boolean>,
    query: String,
    onQuery: (String) -> Unit,
    pictures: Boolean,
    state: LazyListState,
    onOpen: (StoryEvent) -> Unit,
    onWhole: () -> Unit,
    modifier: Modifier = Modifier,
    gallery: Map<String, List<String>> = emptyMap(),
    onOpenGallery: (List<String>, Int) -> Unit = { _, _ -> },
    /** Lines containing a text: how many, and the first ones (in story order). */
    searchLines: suspend (String) -> Pair<Int, List<TimelineEntity>> = { 0 to emptyList() },
    /** Opens the scene with this line, scrolled to it. */
    onOpenLine: (Long) -> Unit = {},
) {
    val s = Story.colors
    if (contents == null) { SkeletonList(modifier = modifier); return }
    val q = query.trim()
    var lineHits by remember { mutableStateOf<Pair<String, Pair<Int, List<TimelineEntity>>>?>(null) }
    var allScenes by remember(q) { mutableStateOf(false) }
    LaunchedEffect(q) {
        if (q.length < 2) { lineHits = null; return@LaunchedEffect }
        delay(300)
        lineHits = q to searchLines(q)
    }
    val singleGroup = contents.groups.size == 1
    fun isOpen(g: EventGroup) = expanded[g.index] ?: (singleGroup || g.index == continueAt?.group || (continueAt == null && g.index == 0))
    Column(modifier.fillMaxSize()) {
    // the search stays at the top while the list scrolls
    Row(Modifier.fillMaxWidth().background(s.bg).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SearchField(query, onQuery, "Search dialogue and scenes", Modifier.weight(1f), round = true)
        Row(
            Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).border(1.dp, s.line, RoundedCornerShape(24.dp)).clickable(onClick = onWhole).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Icons.AutoMirrored.Outlined.MenuBook, null, Modifier.size(18.dp), tint = s.accentText)
            Text("Read all", style = MaterialTheme.typography.labelLarge, color = s.accentText)
        }
    }
    LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(bottom = 32.dp)) {
        if (continueAt != null && q.isEmpty()) item(key = "continue") {
            ContinueCard(ctx, contents, continueAt, pictures) { onOpen(continueAt) }
        }
        if (contents.events.isEmpty()) {
            item(key = "empty") { Text("No scenes with dialogue in this game.", Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = s.faint) }
        } else if (q.isNotEmpty()) {
            val hits = contents.events.filter { it.title.contains(q, true) || it.label.contains(q, true) || contents.groups[it.group].title.contains(q, true) }
            if (hits.isNotEmpty()) {
                item(key = "hits") { SectionLabel("${hits.size} scene${if (hits.size == 1) "" else "s"}") }
                val shown = if (allScenes || hits.size <= 4) hits else hits.take(3)
                items(shown, key = { "e${it.seq}" }) { ev -> EventRow(ctx, ev, contents.groups[ev.group].title, pictures, current = ev == continueAt) { onOpen(ev) } }
                if (shown.size < hits.size) item(key = "moreScenes") {
                    Text(
                        "Show all ${hits.size} scenes", Modifier.fillMaxWidth().clickable { allScenes = true }.padding(horizontal = 20.dp, vertical = 12.dp),
                        style = MaterialTheme.typography.labelLarge, color = s.accentText,
                    )
                }
            }
            val lh = lineHits?.takeIf { it.first == q }?.second
            when {
                q.length < 2 -> Unit
                lh == null -> item(key = "linesLoading") { SectionLabel("Searching dialogue…") }
                else -> {
                    val (count, lines) = lh
                    item(key = "linesHead") {
                        SectionLabel(
                            when {
                                count == 0 -> if (hits.isEmpty()) "Nothing found for \u201C$q\u201D" else "No lines say \u201C$q\u201D"
                                count > lines.size -> "$count lines · first ${lines.size} shown"
                                else -> "$count line${if (count == 1) "" else "s"}"
                            },
                        )
                    }
                    items(lines, key = { "l${it.seq}" }) { line ->
                        LineHit(ctx, line, q, contents.containing(line.seq)) { onOpenLine(line.seq) }
                    }
                }
            }
        } else {
            contents.groups.forEach { full ->
                // one- and two-line scenes (a refusal line, a "not enough money" note) are noise in a table of contents
                val shown = full.events.filter { it.lines >= MIN_LISTED || it == continueAt }
                if (shown.isEmpty()) return@forEach
                val g = full.copy(events = shown)
                val open = isOpen(g)
                stickyHeader(key = "g${g.index}") {
                    GroupHeader(g, open, isCurrent = g.index == continueAt?.group) { expanded[g.index] = !open }
                }
                if (open) items(g.events, key = { "e${it.seq}" }) { ev -> EventRow(ctx, ev, null, pictures, current = ev == continueAt, number = g.events.indexOf(ev) + 1) { onOpen(ev) } }
            }
            if (gallery.isNotEmpty()) {
                val open = expanded[GALLERY] ?: false
                val total = gallery.values.sumOf { it.size }
                stickyHeader(key = "gallery") {
                    GroupHeader(EventGroup(GALLERY, "Gallery & extras", emptyList()), open, isCurrent = false, subtitle = "${gallery.size} folders · $total pictures not shown in the story") { expanded[GALLERY] = !open }
                }
                if (open) items(gallery.entries.toList(), key = { "f${it.key}" }) { (folder, files) ->
                    GalleryRow(ctx, folder, files, pictures) { onOpenGallery(files, 0) }
                }
            }
        }
    }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.labelMedium, color = Story.colors.faint)
}

/** A line that contains the search text: who says it, the line with the text marked, and its scene. */
@Composable
private fun LineHit(ctx: GameCtx, line: TimelineEntity, q: String, ev: StoryEvent?, onClick: () -> Unit) {
    val s = Story.colors
    val narration = line.speakerKey == null
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (narration) Box(Modifier.size(32.dp)) else Avatar(ctx.avatar(line.speakerKey), 32.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                if (narration) "Narration" else ctx.name(line.speakerKey),
                style = MaterialTheme.typography.labelLarge, color = if (narration) s.faint else s.accentText, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                highlight(excerpt(line.text, q), q, s.accentTint, s.text), style = MaterialTheme.typography.bodyMedium,
                maxLines = 3, overflow = TextOverflow.Ellipsis, color = if (narration) s.muted else s.text,
            )
            if (ev != null) Text(ev.title, style = MaterialTheme.typography.labelMedium, color = s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Long lines are cut so the match stays in view. */
private fun excerpt(text: String, q: String): String {
    val at = text.indexOf(q, ignoreCase = true)
    if (at < 90 || text.length <= 160) return text
    val from = text.lastIndexOf(' ', at - 40).let { if (it < 0) at - 40 else it + 1 }.coerceAtLeast(0)
    return "\u2026" + text.substring(from)
}

private fun highlight(text: String, q: String, bg: androidx.compose.ui.graphics.Color, fg: androidx.compose.ui.graphics.Color) = buildAnnotatedString {
    var i = 0
    while (true) {
        val at = text.indexOf(q, i, ignoreCase = true)
        if (at < 0 || q.isEmpty()) { append(text.substring(i)); break }
        append(text.substring(i, at))
        withStyle(SpanStyle(background = bg, color = fg, fontWeight = FontWeight.SemiBold)) { append(text.substring(at, at + q.length)) }
        i = at + q.length
    }
}

private const val MIN_LISTED = 3
private const val GALLERY = -1

/** A folder of pictures the story doesn't show: opens them in the viewer. */
@Composable
private fun GalleryRow(ctx: GameCtx, folder: String, files: List<String>, pictures: Boolean, onClick: () -> Unit) {
    val s = Story.colors
    val title = folder.removePrefix("game/").removePrefix("images/").split('/').takeLast(2).joinToString(" › ") { StoryContentsNames.humanize(it) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).clickable(onClick = onClick).padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val shape = RoundedCornerShape(10.dp)
        Box(Modifier.size(72.dp, 50.dp).clip(shape).background(s.surface).border(1.dp, s.line, shape), contentAlignment = Alignment.Center) {
            Text("${files.size}", style = MaterialTheme.typography.labelLarge, color = s.faint)
            if (pictures) files.firstOrNull { !com.storyanalyser.data.CgResolver.VIDEO.containsMatchIn(it) }?.let {
                AsyncImage(GameImage(ctx.id, it), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${files.size} pictures", style = MaterialTheme.typography.labelMedium, color = s.faint)
        }
        Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(18.dp), tint = s.faint)
    }
}

@Composable
private fun ContinueCard(ctx: GameCtx, contents: StoryContents, ev: StoryEvent, pictures: Boolean, onClick: () -> Unit) {
    val s = Story.colors
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp).clip(shape)
            .background(Brush.horizontalGradient(listOf(s.accentTint, s.surface))).border(1.dp, s.accentEdge, shape)
            .clickable(onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Thumb(ctx, ev, pictures, 88.dp, 60.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("CONTINUE READING", style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.1.sp, fontSize = 10.5.sp), color = s.accentText)
            Text(ev.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(contents.groups[ev.group].title, style = MaterialTheme.typography.bodySmall, color = s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(20.dp)).background(s.accentFill), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.PlayArrow, "Continue", tint = s.onAccentFill)
        }
    }
}

@Composable
private fun GroupHeader(g: EventGroup, open: Boolean, isCurrent: Boolean, subtitle: String? = null, onToggle: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).background(s.bg)
            .drawBehind {
                drawLine(s.lineSoft, Offset(0f, size.height), Offset(size.width, size.height), 1f)
                if (isCurrent) drawRect(s.accent, size = Size(3.dp.toPx(), size.height))
            }
            .clickable(onClick = onToggle).padding(start = 20.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(g.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (g.reached) s.text else s.muted)
            val bits = listOfNotNull(
                "${g.events.size} scene${if (g.events.size == 1) "" else "s"}",
                "${"%,d".format(g.lines)} lines",
                "not reached from the start".takeIf { !g.reached },
            )
            Text(subtitle ?: bits.joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = s.faint)
        }
        Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (open) "Collapse" else "Expand", tint = s.muted)
    }
}

@Composable
private fun EventRow(ctx: GameCtx, ev: StoryEvent, groupTitle: String?, pictures: Boolean, current: Boolean, number: Int? = null, onClick: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp)
            .then(if (current) Modifier.background(s.accentTint.copy(alpha = 0.5f)) else Modifier)
            .clickable(onClick = onClick).padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Thumb(ctx, ev, pictures, 72.dp, 50.dp, number)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(ev.title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp), maxLines = 2, overflow = TextOverflow.Ellipsis, color = if (ev.reached) s.text else s.muted)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val who = ev.speakers.filter { it != ctx.protagonist }.take(3)
                if (who.isNotEmpty()) Box(Modifier.width((22 + 15 * (who.size - 1)).dp).height(22.dp)) {
                    who.forEachIndexed { i, k -> Avatar(ctx.avatar(k), 22.dp, ring = 1.dp, modifier = Modifier.offset(x = (15 * i).dp)) }
                }
                val meta = listOfNotNull(groupTitle, "${ev.lines} line${if (ev.lines == 1) "" else "s"}", "not reached".takeIf { !ev.reached })
                Text(meta.joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (ev.title != ev.label) Text(ev.label, style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace), color = s.faint.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(18.dp), tint = s.faint)
    }
}

/** The event's first picture, or its number when there is none (or pictures are off). */
@Composable
private fun Thumb(ctx: GameCtx, ev: StoryEvent, pictures: Boolean, w: androidx.compose.ui.unit.Dp, h: androidx.compose.ui.unit.Dp, number: Int? = null) {
    val s = Story.colors
    val shape = RoundedCornerShape(10.dp)
    Box(Modifier.size(w, h).clip(shape).background(s.surface).border(1.dp, s.line, shape), contentAlignment = Alignment.Center) {
        if (number != null) Text("$number", style = MaterialTheme.typography.labelLarge, color = s.faint)
        if (pictures && ev.picture != null) AsyncImage(GameImage(ctx.id, ev.picture!!), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

/** First card of an opened event: where it sits in the story and a way back to the one before. */
@Composable
fun EventIntro(ev: StoryEvent, group: String, position: String, previous: StoryEvent?, pages: IntRange? = null, onPrevious: () -> Unit) {
    val s = Story.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (previous != null) Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onPrevious).padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Outlined.ExpandLess, null, Modifier.size(18.dp), tint = s.accentText)
            Spacer(Modifier.width(6.dp))
            Text("Previous: ${previous.title}", style = MaterialTheme.typography.labelLarge, color = s.accentText, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(s.surface).border(1.dp, s.line, RoundedCornerShape(14.dp))
                .drawBehind { drawRect(s.accent, size = Size(3.dp.toPx(), size.height)) }.padding(start = 16.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text("$group · $position".uppercase(), style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.sp, fontSize = 10.5.sp), color = s.accentText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(ev.title, style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp))
            Text(
                (if (pages != null) listOf(if (pages.first == pages.last) "page ${pages.first}" else "pages ${pages.first}–${pages.last}", "${ev.lines} lines")
                else listOfNotNull("${ev.lines} lines", "not reached from the start".takeIf { !ev.reached }, "label ${ev.label}")).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium, color = s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Last card of an opened event: on to the next one, or back to the list. */
@Composable
fun EventOutro(next: StoryEvent?, nextGroup: String?, onNext: () -> Unit, onContents: () -> Unit, endText: String = "End of this scene", listText: String = "All scenes") {
    val s = Story.colors
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(endText, style = MaterialTheme.typography.labelMedium, color = s.faint)
        if (next != null) Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(s.accentTint).border(1.dp, s.accentEdge, RoundedCornerShape(14.dp))
                .clickable(onClick = onNext).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("NEXT SCENE" + (nextGroup?.let { " · ${it.uppercase()}" } ?: ""), style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.sp, fontSize = 10.5.sp), color = s.accentText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(next.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, tint = s.accentText)
        }
        Text(
            listText, Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onContents).padding(horizontal = 16.dp, vertical = 12.dp),
            style = MaterialTheme.typography.labelLarge, color = s.accentText,
        )
    }
}

/** A scene that starts inside the one being read (called, or jumped to from a choice). */
@Composable
fun EventLinkRow(ev: StoryEvent, onOpen: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).border(1.dp, s.line, RoundedCornerShape(12.dp)).clickable(onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(16.dp), tint = s.accentText)
        Column(Modifier.weight(1f)) {
            Text("Continues in another scene", style = MaterialTheme.typography.labelSmall, color = s.faint)
            Text(ev.title, style = MaterialTheme.typography.bodyMedium, color = s.accentText, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text("${ev.lines} lines", style = MaterialTheme.typography.labelSmall, color = s.faint)
    }
}
