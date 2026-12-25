package com.storyanalyser.ui.chars

import com.storyanalyser.ui.KeptState
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CallSplit
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PersonOff
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Sort
import androidx.compose.material.icons.outlined.SpeakerNotesOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.storyanalyser.StoryApp
import com.storyanalyser.data.db.CharacterEntity
import com.storyanalyser.data.db.KeyCount
import com.storyanalyser.data.db.TimelineEntity
import com.storyanalyser.ui.Dest
import com.storyanalyser.ui.GameCtx
import com.storyanalyser.ui.LocalSnacks
import com.storyanalyser.ui.Navigator
import com.storyanalyser.ui.components.Avatar
import com.storyanalyser.ui.components.AvatarSpec
import com.storyanalyser.ui.components.BarIcon
import com.storyanalyser.ui.components.EmptyState
import com.storyanalyser.ui.components.RadioDot
import com.storyanalyser.ui.components.SelectChip
import com.storyanalyser.ui.components.SheetTitle
import com.storyanalyser.ui.components.SkeletonList
import com.storyanalyser.ui.components.StorySheet
import com.storyanalyser.ui.components.StoryTopBar
import com.storyanalyser.ui.components.Tag
import com.storyanalyser.ui.components.TitleText
import com.storyanalyser.ui.components.avatar
import com.storyanalyser.ui.share.ShareKind
import com.storyanalyser.ui.share.ShareSheet
import com.storyanalyser.ui.theme.Story
import com.storyanalyser.ui.theme.avatarColors
import com.storyanalyser.ui.timeline.SearchField
import kotlinx.coroutines.launch

/** Role line under a name: relationship to the protagonist, or "Protagonist". */
fun GameCtx.roleOf(key: String?): String? = when {
    key == null -> null
    key == protagonist -> "Protagonist"
    else -> relationToProtagonist(key)
}

// ---- list -------------------------------------------------------------------------------------------

@Composable
fun CharactersScreen(app: StoryApp, ctx: GameCtx, nav: Navigator, openDrawer: () -> Unit) {
    val s = Story.colors
    var q by KeptState.remember("chars:q:${ctx.id}") { "" }
    var byName by KeptState.remember("chars:byName:${ctx.id}") { false }
    var share by remember { mutableStateOf(false) }
    val speaking = ctx.characters.filter { (it.lineCount > 0 || it.userCreated) && !it.hidden }
    val list = speaking.filter { q.isBlank() || it.displayName.contains(q.trim(), ignoreCase = true) }
        .let { l -> if (byName) l.sortedBy { it.displayName.lowercase() } else l.sortedByDescending { it.lineCount } }
    val max = (speaking.maxOfOrNull { it.lineCount } ?: 1).coerceAtLeast(1)

    Column(Modifier.fillMaxSize()) {
        StoryTopBar(
            title = { TitleText("Character Dialogue") },
            leading = { BarIcon(Icons.Outlined.Menu, "Open navigation", openDrawer) },
            actions = { BarIcon(Icons.Outlined.Share, "Share", { share = true }) },
        )
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SearchField(q, { q = it }, "Search characters", Modifier.fillMaxWidth(), round = true)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectChip(if (byName) "Name" else "Most lines", true, { byName = !byName }, icon = Icons.Outlined.Sort)
                Text("${list.size} characters", style = MaterialTheme.typography.bodySmall, color = s.faint)
            }
        }
        if (ctx.characters.isEmpty()) { SkeletonList(); return@Column }
        LazyColumn(state = KeptState.remember("chars:list:${ctx.id}") { androidx.compose.foundation.lazy.LazyListState() }.value, contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "narration") {
                CharRow(AvatarSpec("narration", "Narration"), "Narration", "Lines with no speaker", null, 0f, italic = true) { nav.go(Dest.Detail(null, "Narration")) }
            }
            items(list, key = { it.charKey }) { c ->
                CharRow(c.avatar(), c.displayName, ctx.roleOf(c.charKey) ?: c.profile, c.lineCount, c.lineCount.toFloat() / max) {
                    nav.go(Dest.Detail(c.charKey, c.displayName))
                }
            }
            if (list.isEmpty()) item { EmptyState(Icons.Outlined.PersonOff, "No characters match", "Try a first name, or clear the search.") }
        }
    }
    if (share) ShareSheet(app, ctx, ShareKind.CHARACTERS, null, onDismiss = { share = false })
}

@Composable
private fun CharRow(av: AvatarSpec, name: String, role: String?, count: Int?, bar: Float, italic: Boolean = false, onClick: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 68.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Avatar(av, 44.dp)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium.copy(fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (role != null) Text(role, style = MaterialTheme.typography.bodySmall, color = s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (count != null) Column(Modifier.width(76.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(com.storyanalyser.ui.home.plural(count, "line"), style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp))
            Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(s.lineSoft)) {
                Box(Modifier.fillMaxWidth(bar.coerceIn(0.02f, 1f)).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(s.accent))
            }
        }
    }
}

// ---- detail -----------------------------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CharacterDetailScreen(app: StoryApp, ctx: GameCtx, nav: Navigator, dest: Dest.Detail) {
    val s = Story.colors
    val key = dest.key
    val c: CharacterEntity? = key?.let { ctx.byKey[it] }
    val name = c?.displayName ?: dest.name
    val av = if (c != null) c.avatar() else AvatarSpec("narration", "—")
    val colors = avatarColors(av.key, av.color)
    val snacks = LocalSnacks.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var scene by KeptState.remember("detail:scene:${ctx.id}:$key") { null as String? }
    var route by KeptState.remember("detail:route:${ctx.id}:$key") { null as String? }
    var commonOnly by KeptState.remember("detail:common:${ctx.id}:$key") { false }
    var searching by KeptState.remember("detail:searching:${ctx.id}:$key") { false }
    var q by KeptState.remember("detail:q:${ctx.id}:$key") { "" }
    var scenes by remember(key) { mutableStateOf<List<KeyCount>>(emptyList()) }
    var routes by remember(key) { mutableStateOf<List<KeyCount>>(emptyList()) }
    var talks by remember(key) { mutableStateOf<List<KeyCount>>(emptyList()) }
    var picker by remember { mutableStateOf<String?>(null) }
    var lineSheet by remember { mutableStateOf<TimelineEntity?>(null) }
    var share by remember { mutableStateOf(false) }

    LaunchedEffect(ctx.id, key) {
        scenes = app.repository.speakerBreakdown(ctx.id, key, "label")
        routes = app.repository.speakerBreakdown(ctx.id, key, "route")
        talks = if (key != null) app.repository.talksMostWith(ctx.id, key) else emptyList()
    }
    val flow = remember(ctx.id, key, scene, route, commonOnly, q) { app.repository.speakerLines(ctx.id, key, scene, route, commonOnly, q) }
    val lines = flow.collectAsLazyPagingItems()
    val listState = KeptState.remember("detail:list:${ctx.id}:$key") { androidx.compose.foundation.lazy.LazyListState() }.value
    val barAlpha by remember { derivedStateOf { if (listState.firstVisibleItemIndex > 0) 1f else (listState.firstVisibleItemScrollOffset / 200f).coerceIn(0f, 1f) } }
    val total = c?.lineCount ?: scenes.sumOf { it.n }
    val sceneTitles = remember(scenes) { scenes.associate { it.k to it.k } }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "header") {
                Column(
                    Modifier.fillMaxWidth().drawBehind {
                        drawRect(Brush.radialGradient(listOf(colors.glow, Color.Transparent), center = Offset(size.width * 0.15f, 0f), radius = size.width * 1.1f))
                    }.padding(start = 20.dp, end = 20.dp, top = 72.dp, bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Avatar(av, 104.dp, ring = 2.dp, glow = true)
                    Text(name, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 26.sp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ctx.roleOf(key)?.let { Tag(it) }
                        Text("${com.storyanalyser.ui.home.plural(total, "line")} · ${com.storyanalyser.ui.home.plural(scenes.size, "scene")}", style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp), color = s.muted)
                    }
                    c?.profile?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = s.muted) }
                    if (talks.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Talks most with", style = MaterialTheme.typography.bodySmall, color = s.faint)
                        Spacer(Modifier.width(10.dp))
                        Row {
                            talks.forEach { t ->
                                val k = t.k ?: return@forEach
                                Box(Modifier.offset(x = (-6 * talks.indexOf(t)).dp).clip(CircleShape).border(2.dp, s.bg, CircleShape).clickable { nav.go(Dest.Detail(k, ctx.name(k))) }) {
                                    Avatar(ctx.avatar(k), 34.dp)
                                }
                            }
                        }
                        Text(talks.mapNotNull { it.k }.joinToString(", ") { ctx.name(it).substringBefore(' ') }, style = MaterialTheme.typography.bodySmall, color = s.text.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            stickyHeader(key = "filters") {
                Column(Modifier.fillMaxWidth().background(s.bg).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp).drawBehind {
                    drawLine(s.lineSoft, Offset(-100f, size.height + 10f), Offset(size.width + 100f, size.height + 10f), 1f)
                }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (searching) SearchField(q, { q = it }, "Search lines", Modifier.fillMaxWidth())
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SelectChip(scene ?: "All scenes", scene != null, { picker = "scene" }, icon = Icons.Outlined.Movie, trailing = Icons.Outlined.ExpandMore)
                        SelectChip(if (commonOnly) "Common" else route ?: "All routes", route != null || commonOnly, { picker = "route" }, icon = Icons.Outlined.CallSplit, trailing = Icons.Outlined.ExpandMore)
                    }
                }
            }
            items(lines.itemCount, key = lines.itemKey { it.seq }) { i ->
                val l = lines[i] ?: return@items
                val prev = if (i > 0) lines.peek(i - 1) else null
                if (prev == null || prev.label != l.label) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(l.label ?: "—", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(scenes.firstOrNull { it.k == l.label }?.let { "${it.n} lines" } ?: "", style = MaterialTheme.typography.labelSmall, color = s.faint)
                    }
                }
                Column(
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(Brush.verticalGradient(listOf(s.surface, androidx.compose.ui.graphics.lerp(s.bg, s.surface, 0.7f))))
                        .border(1.dp, s.line, RoundedCornerShape(12.dp))
                        .combinedClickable(onClick = { lineSheet = l }, onLongClick = { lineSheet = l })
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Text(l.text, style = MaterialTheme.typography.bodyLarge)
                    Row(Modifier.padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Outlined.Movie, null, Modifier.size(12.dp), tint = s.faint)
                        Text(l.label ?: "", style = MaterialTheme.typography.labelSmall, color = s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        Text("•", style = MaterialTheme.typography.labelSmall, color = s.line)
                        Text(l.route?.let { com.storyanalyser.ui.timeline.optionText(it).first } ?: "Common", style = MaterialTheme.typography.labelSmall, color = if (l.route != null) s.accentText else s.faint, maxLines = 1)
                    }
                }
            }
            if (lines.itemCount == 0 && lines.loadState.refresh is LoadState.NotLoading) item {
                EmptyState(Icons.Outlined.SpeakerNotesOff, "No dialogue found", "No lines match these filters.", "Clear filters") { scene = null; route = null; commonOnly = false; q = "" }
            }
            item { Text("Tap a line for more", Modifier.fillMaxWidth().padding(8.dp), style = MaterialTheme.typography.labelSmall, color = s.faint.copy(alpha = 0.7f), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
        }
        // Top bar fades in with the name once the header scrolls away.
        StoryTopBar(
            modifier = Modifier.background(s.bg.copy(alpha = barAlpha)),
            title = {
                Row(Modifier.graphicsAlpha(barAlpha), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Avatar(av, 32.dp); Text(name, style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
            leading = { BarIcon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", nav::back) },
            actions = {
                val aiOn by app.prefs.ai.collectAsState()
                if (aiOn.enabled && dest.key != null) BarIcon(Icons.Outlined.AutoAwesome, "Ask AI about $name", {
                    nav.go(com.storyanalyser.ui.Dest.Ai(com.storyanalyser.data.ai.ContextPin.Character(dest.key, name)))
                })
                BarIcon(Icons.Outlined.Search, "Search lines", { searching = !searching; if (!searching) q = "" })
                BarIcon(Icons.Outlined.Share, "Share", { share = true })
            },
        )
    }

    picker?.let { p ->
        StorySheet(onDismiss = { picker = null }) {
            if (p == "scene") {
                SheetTitle("Filter by scene")
                PickRow("All scenes", total, scene == null) { scene = null; picker = null }
                LazyColumn(Modifier.heightIn(max = 480.dp)) {
                    items(scenes.filter { it.k != null }, key = { it.k!! }) { sc -> PickRow(sc.k!!, sc.n, scene == sc.k) { scene = sc.k; picker = null } }
                }
            } else {
                SheetTitle("Filter by route")
                PickRow("All routes", total, route == null && !commonOnly) { route = null; commonOnly = false; picker = null }
                routes.forEach { r ->
                    if (r.k == null) PickRow("Common (no branch)", r.n, commonOnly) { route = null; commonOnly = true; picker = null }
                    else PickRow(com.storyanalyser.ui.timeline.optionText(r.k!!).first, r.n, route == r.k) { route = r.k; commonOnly = false; picker = null }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
    lineSheet?.let { l ->
        StorySheet(onDismiss = { lineSheet = null }) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                com.storyanalyser.ui.timeline.LineBubble(ctx, l)
                Text(listOfNotNull(l.label, l.route?.let { com.storyanalyser.ui.timeline.optionText(it).first } ?: "Common").joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = s.faint, modifier = Modifier.padding(start = 54.dp, top = 6.dp, bottom = 12.dp))
                SheetAction(Icons.Outlined.Route, "Show in Timeline") { lineSheet = null; nav.go(Dest.Timeline(jumpSeq = l.seq)) }
                SheetAction(Icons.Outlined.ContentCopy, "Copy") {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("line", "${ctx.name(l.speakerKey)}: ${l.text}"))
                    lineSheet = null; snacks.show("Line copied")
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
    if (share) ShareSheet(app, ctx, ShareKind.CHARACTER_LINES, key, onDismiss = { share = false })
}

private fun Modifier.graphicsAlpha(a: Float) = this.graphicsLayer { alpha = a }

@Composable
fun PickRow(label: String, count: Int?, on: Boolean, onClick: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = onClick).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        RadioDot(on)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (count != null) Text("$count", style = MaterialTheme.typography.bodySmall, color = s.faint)
    }
}

@Composable
fun SheetAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, null, tint = Story.colors.accent)
        Text(label, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp))
    }
}
