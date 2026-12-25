package com.storyanalyser.ui.tree

import com.storyanalyser.ui.KeptState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Undo
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ZoomOutMap
import androidx.compose.material.icons.outlined.AddLink
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storyanalyser.StoryApp
import com.storyanalyser.domain.RelationType
import com.storyanalyser.ui.GameCtx
import com.storyanalyser.ui.LocalSnacks
import com.storyanalyser.ui.Navigator
import com.storyanalyser.ui.components.Avatar
import com.storyanalyser.ui.components.BarIcon
import com.storyanalyser.ui.components.EmptyState
import com.storyanalyser.ui.components.StoryTopBar
import com.storyanalyser.ui.components.TitleText
import com.storyanalyser.ui.share.ShareKind
import com.storyanalyser.ui.share.ShareSheet
import com.storyanalyser.ui.share.treeRenderer
import com.storyanalyser.ui.theme.Story
import com.storyanalyser.ui.theme.color
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt


@Composable
fun TreeScreen(app: StoryApp, ctx: GameCtx, nav: Navigator, openDrawer: () -> Unit) {
    val s = Story.colors
    val density = LocalDensity.current.density
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snacks = LocalSnacks.current

    var layout by remember { mutableStateOf(app.prefs.treeLayout) }
    var filter by KeptState.remember("tree:filter:${ctx.id}") { TreeFilter() }
    var legend by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf(!app.prefs.treeHintShown) }
    var selected by remember { mutableStateOf<String?>(null) }
    var sheet by remember { mutableStateOf<String?>(null) } // prot | filter | share | addChar | addRel
    var overflow by remember { mutableStateOf(false) }

    val saved by remember(ctx.id, layout) { app.repository.positions(ctx.id, layout) }.collectAsState(initial = emptyList())
    val dragging = remember { mutableStateMapOf<String, Offset>() }
    val graph = remember(ctx.characters, ctx.relationships, ctx.protagonist, filter, layout) { buildGraph(ctx, filter, layout) }
    val pos: Map<String, Offset> = remember(graph, saved, dragging.toMap()) {
        val m = HashMap(graph?.auto ?: emptyMap())
        saved.forEach { if (it.charKey in m) m[it.charKey] = Offset(it.x, it.y) }
        m.putAll(dragging)
        m
    }
    val geo = remember(graph, pos) { graph?.geometry(pos) }

    var zoom by KeptState.remember("tree:zoom:${ctx.id}") { 1f }
    var pan by KeptState.remember("tree:pan:${ctx.id}") { Offset.Zero }
    /** What the view was last fitted to: coming back to the same tree keeps your zoom and position. */
    var fittedFor by KeptState.remember("tree:fitted:${ctx.id}") { null as Any? }
    var viewport by remember { mutableStateOf(Size.Zero) }
    val anim = remember { Animatable(0f) }

    fun fit(animate: Boolean = true, initial: Boolean = false) {
        if (pos.isEmpty() || viewport == Size.Zero) return
        val xs = pos.values.map { it.x }; val ys = pos.values.map { it.y }
        val x0 = xs.min() - 110; val x1 = xs.max() + 80; val y0 = ys.min() - 60; val y1 = ys.max() + 50
        val vw = viewport.width / density; val vh = viewport.height / density
        val z = min(1.1f, min((vw - 20) / (x1 - x0), (vh - 120) / (y1 - y0))).coerceIn(0.3f, 2.5f)
        val targetPan = Offset(viewport.width / 2 - (x0 + x1) / 2 * z * density, viewport.height / 2 - (y0 + y1) / 2 * z * density)
        if (initial && z < 0.6f) {
            // Too big to read when fitted: open readable, around the protagonist; "Fit" shows it all.
            val root = graph?.root?.let { pos[it] } ?: Offset.Zero
            val rz = 0.8f
            val top = graph?.gen?.values?.minOrNull()?.let { it * 150f } ?: 0f
            zoom = rz
            pan = if (layout == "tree") Offset(viewport.width / 2 - root.x * rz * density, 130 * density - (min(top, root.y) - 40) * rz * density)
            else Offset(viewport.width / 2 - root.x * rz * density, viewport.height / 2 - root.y * rz * density)
            return
        }
        if (!animate) { zoom = z; pan = targetPan; return }
        val z0 = zoom; val p0 = pan
        scope.launch {
            anim.snapTo(0f)
            anim.animateTo(1f, tween(400)) { zoom = z0 + (z - z0) * value; pan = p0 + (targetPan - p0) * value }
        }
    }
    fun zoomAt(c: Offset, f: Float) {
        val z = (zoom * f).coerceIn(0.3f, 2.5f)
        val world = (c - pan) / zoom
        pan = c - world * z; zoom = z
    }

    LaunchedEffect(graph?.nodes, viewport, layout) {
        val k = Triple(graph?.nodes, viewport, layout)
        if (fittedFor == k) return@LaunchedEffect
        fit(animate = false, initial = true)
        fittedFor = k
    }
    // Register the PNG renderer for the share sheet while the tree is on screen.
    DisposableEffect(graph, pos) {
        val g = graph
        treeRenderer = if (g == null) null else ({ renderTreePng(context, ctx, g, pos) })
        onDispose { treeRenderer = null }
    }

    Column(Modifier.fillMaxSize()) {
        StoryTopBar(
            title = { Text("Character Tree", style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leading = { BarIcon(Icons.Outlined.Menu, "Open navigation", openDrawer) },
            actions = {
                val p = ctx.protagonist
                if (p != null) Row(
                    Modifier.padding(horizontal = 2.dp).height(32.dp).clip(RoundedCornerShape(8.dp)).background(s.accentTint)
                        .border(1.dp, s.accentEdge, RoundedCornerShape(8.dp)).clickable { sheet = "prot" }.padding(start = 4.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // Compact chip: the protagonist's avatar opens the picker (name shown in the sheet and on the canvas).
                    Avatar(ctx.avatar(p), 24.dp, ring = 1.dp)
                    Icon(Icons.Outlined.ExpandMore, "Change protagonist", Modifier.size(16.dp), tint = s.onAccentFill)
                }
                BarIcon(Icons.Outlined.FilterList, "Filter", { sheet = "filter" }, badge = filter.active)
                Box {
                    BarIcon(Icons.Outlined.MoreVert, "More", { overflow = true })
                    DropdownMenu(overflow, { overflow = false }, containerColor = s.surface) {
                        DropdownMenuItem({ Text("Share or export") }, leadingIcon = { Icon(Icons.Outlined.Share, null) }, onClick = { overflow = false; sheet = "share" })
                        DropdownMenuItem({ Text("Add character") }, leadingIcon = { Icon(Icons.Outlined.PersonAdd, null) }, onClick = { overflow = false; sheet = "addChar" })
                        DropdownMenuItem({ Text("Add relationship") }, leadingIcon = { Icon(Icons.Outlined.AddLink, null) }, onClick = { overflow = false; sheet = "addRel" })
                        DropdownMenuItem({ Column { Text("Story and reading progress"); Text("Where these relationships come from", style = MaterialTheme.typography.labelSmall, color = s.faint) } }, leadingIcon = { Icon(Icons.Outlined.AutoStories, null) }, onClick = {
                            overflow = false; nav.go(com.storyanalyser.ui.Dest.Story)
                        })
                        if (app.prefs.ai.value.enabled) DropdownMenuItem({ Text("Suggest relationships with AI") }, leadingIcon = { Icon(Icons.Outlined.AutoAwesome, null) }, onClick = {
                            overflow = false; nav.go(com.storyanalyser.ui.Dest.Ai(action = "relations"))
                        })
                        DropdownMenuItem({ Text("Find faces in game pictures") }, leadingIcon = { Icon(Icons.Outlined.Face, null) }, onClick = { overflow = false; sheet = "faces" })
                    }
                }
            },
        )
        // the story being read: how far, how long, and what is left
        val notes = com.storyanalyser.ui.story.rememberNotes(app, ctx.id)
        val reading = com.storyanalyser.ui.story.rememberReadingTask(app, ctx.id)
        com.storyanalyser.ui.story.ReadingCard(app, ctx, notes, reading, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), compact = true, nav = nav)
        // Legend: the protagonist's relations by kind; a tab shows only that kind
        val cats = remember(ctx.characters, ctx.relationships, ctx.protagonist, filter.hideMinor, filter.showKnows) {
            ctx.treeRoot()?.let { ctx.categoriesAround(it, filter) }.orEmpty()
        }
        LegendTabs(filter.category, cats, onPick = { filter = filter.copy(category = it) })
        BoxWithConstraints(
            Modifier.weight(1f).fillMaxSize().clipToBounds()
                .drawBehind { drawRect(Brush.radialGradient(listOf(s.section.copy(alpha = 0.55f), Color.Transparent), center = Offset(size.width / 2, size.height * 0.46f), radius = size.minDimension * 0.75f)) },
        ) {
            val vw = constraints.maxWidth.toFloat(); val vh = constraints.maxHeight.toFloat()
            LaunchedEffect(vw, vh) { viewport = Size(vw, vh) }
            // Canvas: pans and zooms; dotted grid moves with it.
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(Unit) {
                        detectTransformGestures { centroid, panChange, zoomChange, _ ->
                            val z = (zoom * zoomChange).coerceIn(0.3f, 2.5f)
                            val world = (centroid - pan) / zoom
                            pan = centroid - world * z + panChange
                            zoom = z
                        }
                    }
                    .pointerInput(Unit) { detectTapGestures(onDoubleTap = { zoomAt(it, 1.6f) }) }
                    .drawBehind {
                        val step = 24.dp.toPx() * zoom.coerceIn(0.6f, 1.6f)
                        val dot = s.text.copy(alpha = 0.07f)
                        var x = pan.x % step; while (x < size.width) { var y = pan.y % step; while (y < size.height) { drawCircle(dot, 1.dp.toPx(), Offset(x, y)); y += step }; x += step }
                    },
            ) {
                val g = graph?.takeIf { it.edges.isNotEmpty() } // alone, the protagonist's card would sit under the message
                if (g != null) Box(
                    Modifier.graphicsLayer { translationX = pan.x; translationY = pan.y; scaleX = zoom; scaleY = zoom; transformOrigin = TransformOrigin(0f, 0f) },
                ) {
                    val gm = geo
                    // Cluster frames, acquaintance rings, then connectors.
                    Canvas(Modifier.size(1.dp)) {
                        if (gm != null) {
                            for (f in gm.frames) {
                                val c = if (f.group.id == "knows") s.muted else f.group.type.color()
                                val tl = Offset(f.rect.left, f.rect.top) * density
                                val sz = Size(f.rect.width * density, f.rect.height * density)
                                drawRoundRect(c.copy(alpha = 0.06f), tl, sz, CornerRadius(18.dp.toPx()))
                                drawRoundRect(c.copy(alpha = 0.35f), tl, sz, CornerRadius(18.dp.toPx()), style = Stroke(1.dp.toPx()))
                            }
                            for (r in gm.rings) {
                                drawOval(
                                    s.muted.copy(alpha = 0.45f), Offset(-r.rx, -r.ry) * density, Size(2 * r.rx * density, 2 * r.ry * density),
                                    style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f))),
                                )
                            }
                            for (sh in gm.edges) {
                                val path = Path()
                                val p = sh.points.map { it * density }
                                path.moveTo(p[0].x, p[0].y)
                                if (sh.curve) path.quadraticTo(p[1].x, p[1].y, p[2].x, p[2].y)
                                else for (i in 1 until p.size) path.lineTo(p[i].x, p[i].y)
                                val corner = PathEffect.cornerPathEffect(14.dp.toPx())
                                val effect = if (sh.dashed) PathEffect.chainPathEffect(PathEffect.dashPathEffect(floatArrayOf(10f, 8f)), corner) else corner
                                val c = if (sh.edge == null && sh.faint) s.muted else sh.type.color()
                                drawPath(path, c, alpha = if (sh.faint) 0.5f else 0.9f, style = Stroke(2.dp.toPx(), pathEffect = effect))
                            }
                        }
                    }
                    if (gm != null) {
                        for (f in gm.frames) {
                            val c = if (f.group.id == "knows") s.muted else f.group.type.color()
                            Text(
                                "${f.group.title} · ${f.group.members.size}",
                                Modifier.offset { IntOffset(((f.rect.left + 14) * density).roundToInt(), ((f.rect.top + 9) * density).roundToInt()) },
                                style = MaterialTheme.typography.labelMedium, color = c,
                            )
                        }
                        for (r in gm.rings) Text(
                            r.title,
                            Modifier.centerAt(0f, -r.ry * density).clip(RoundedCornerShape(50)).background(s.bg).border(1.dp, s.line, RoundedCornerShape(50))
                                .padding(horizontal = 10.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelMedium, color = s.muted,
                        )
                    }
                    // Nodes
                    for (k in g.nodes) {
                        val p = pos[k] ?: continue
                        val isRoot = k == g.root
                        val r = g.roles[k]
                        val role = r?.text ?: ""
                        val roleColor = if (isRoot) s.accentText else r?.type?.color() ?: s.muted
                        val isDragging = k in dragging
                        Row(
                            Modifier
                                .offset { IntOffset(((p.x - CARD_W / 2) * density).roundToInt(), ((p.y - CARD_H / 2) * density).roundToInt()) }
                                .size(CARD_W.dp, CARD_H.dp)
                                .graphicsLayer { val sc = if (isDragging) 1.07f else 1f; scaleX = sc; scaleY = sc }
                                .drawBehind {
                                    if (isRoot) drawRoundRect(s.accent.copy(alpha = 0.35f), topLeft = Offset(-14f, -14f), size = Size(size.width + 28f, size.height + 28f), cornerRadius = CornerRadius(60f))
                                }
                                .clip(RoundedCornerShape(14.dp)).background(s.surface)
                                .border(
                                    if (isRoot || isDragging || selected == k) 1.5.dp else 1.dp,
                                    when { isRoot -> s.accent; isDragging -> s.accentText; selected == k -> s.accentText.copy(alpha = 0.8f); else -> s.line },
                                    RoundedCornerShape(14.dp),
                                )
                                .pointerInput(k, layout) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { dragging[k] = pos[k] ?: p; if (hint) { hint = false; app.prefs.treeHintShown = true } },
                                        onDrag = { change, amount -> change.consume(); dragging[k] = (dragging[k] ?: p) + amount / density },
                                        onDragEnd = {
                                            val fin = dragging[k]
                                            if (fin != null) scope.launch { app.repository.savePosition(ctx.id, layout, k, fin.x, fin.y); dragging.remove(k) }
                                        },
                                        onDragCancel = { dragging.remove(k) },
                                    )
                                }
                                .pointerInput(k) { detectTapGestures(onTap = { selected = k }) }
                                .padding(start = 8.dp, end = 10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            Avatar(ctx.avatar(k), 36.dp)
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(shortName(ctx.name(k)), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(role, style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp), color = roleColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    // Labels last, so no card can hide them (placement avoids cards anyway).
                    if (gm != null) {
                        // Edge labels: only where the card doesn't already say it.
                        for (sh in gm.edges) {
                            val label = sh.label ?: continue
                            val e = sh.edge ?: continue
                            val c = e.type.color()
                            Text(
                                label,
                                Modifier.centerAt(sh.labelAt.x * density, sh.labelAt.y * density).clip(RoundedCornerShape(50)).background(s.bg)
                                    .border(1.dp, c, RoundedCornerShape(50)).clickable { selected = e.b }.padding(horizontal = 8.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp), color = c, maxLines = 1,
                            )
                        }
                    }
                }
            }

            if (graph == null || graph.edges.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (filter.active) EmptyState(Icons.Outlined.Hub, "No relationships match", "Every relationship type is filtered out.", "Reset filters") { filter = TreeFilter() }
                else if (reading != null) EmptyState(Icons.Outlined.Hub, "Reading the story", "Relationships appear here as the AI understands them.", "See the story so far") { nav.go(com.storyanalyser.ui.Dest.Story) }
                else if (notes == null || notes.partsDone == 0) EmptyState(Icons.Outlined.AutoStories, "The story hasn't been read yet", "The app no longer guesses relationships. The AI reads the whole story and fills this tree with what it finds, each with the lines that show it.", "Read the story with AI") {
                    nav.go(com.storyanalyser.ui.Dest.Setup)
                }
                else EmptyState(Icons.Outlined.Hub, "No relationships found", "Add the ones you know.", "Add relationship") { sheet = "addRel" }
            }

            // Layout toggle (top-right)
            Row(Modifier.align(Alignment.TopEnd).padding(12.dp).clip(RoundedCornerShape(10.dp)).background(s.surface.copy(alpha = 0.92f)).border(1.dp, s.line, RoundedCornerShape(10.dp))) {
                SegButton(Icons.Outlined.AccountTree, "Tree", layout == "tree") { layout = "tree"; app.prefs.treeLayout = "tree" }
                SegButton(Icons.Outlined.Hub, "Radial", layout == "radial") { layout = "radial"; app.prefs.treeLayout = "radial" }
            }
            // Minimap (bottom-left)
            if (graph != null && graph.edges.isNotEmpty() && pos.isNotEmpty()) Minimap(pos, graph.root, pan, zoom, viewport, density, Modifier.align(Alignment.BottomStart).padding(12.dp)) { world ->
                pan = Offset(viewport.width / 2 - world.x * density * zoom, viewport.height / 2 - world.y * density * zoom)
            }
            // Zoom / fit / reset (bottom-right)
            Column(Modifier.align(Alignment.BottomEnd).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RoundTool(Icons.Outlined.Add, "Zoom in") { zoomAt(Offset(viewport.width / 2, viewport.height / 2), 1.35f) }
                RoundTool(Icons.Outlined.ZoomOutMap, "Fit to screen") { fit() }
                RoundTool(Icons.Outlined.Restore, "Reset layout") {
                    scope.launch { app.repository.resetPositions(ctx.id, layout); fit(); snacks.show("Layout reset") }
                }
            }
            // Characters still without a picture (and not set to "No picture"); the chip can be closed for good.
            var chipClosed by remember(ctx.id) { mutableStateOf(app.prefs.facesChipDismissed(ctx.id)) }
            val noPicture = graph?.nodes.orEmpty().count { k -> ctx.byKey[k]?.pictureDecided == false }
            if (noPicture > 0 && !chipClosed && !graph?.edges.isNullOrEmpty()) Row(
                Modifier.align(Alignment.TopCenter).padding(top = 64.dp).clip(RoundedCornerShape(50)).background(s.surface.copy(alpha = 0.95f))
                    .border(1.dp, s.line, RoundedCornerShape(50)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.clickable { sheet = "faces" }.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Outlined.Face, null, Modifier.size(16.dp), tint = s.accentText)
                    Text(if (noPicture == 1) "1 without a picture · Find face" else "$noPicture without pictures · Find faces", style = MaterialTheme.typography.labelMedium, color = s.text)
                }
                Box(Modifier.size(32.dp).clip(CircleShape).clickable { chipClosed = true; app.prefs.dismissFacesChip(ctx.id) }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Close, "Hide", Modifier.size(15.dp), tint = s.muted)
                }
            }
            if (hint && graph != null && graph.edges.isNotEmpty()) Text(
                "Long-press a card to move it",
                Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp).clip(RoundedCornerShape(50)).background(s.surface.copy(alpha = 0.9f)).padding(horizontal = 12.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelSmall, color = s.muted,
            )
        }
    }

    selected?.let { k -> NodeSheet(app, ctx, nav, k, onDismiss = { selected = null }) }
    when (sheet) {
        "prot" -> ProtagonistSheet(app, ctx, onDismiss = { sheet = null }) { snacks.show("Tree rebuilt around ${ctx.name(it)}") }
        "filter" -> FilterSheet(ctx, filter, graph?.nodes?.size ?: 0, onChange = { filter = it }, onDismiss = { sheet = null; fit() })
        "share" -> ShareSheet(app, ctx, ShareKind.TREE, null, onDismiss = { sheet = null })
        "addChar" -> AddCharacterDialog(app, ctx, onDismiss = { sheet = null }) { key -> sheet = null; selected = key }
        "addRel" -> RelationshipEditor(app, ctx, null, ctx.protagonist, onDismiss = { sheet = null })
        "faces" -> {
            // characters on the graph without a picture first; if everyone has one, offer them all
            val nodes = graph?.nodes.orEmpty()
            val missing = nodes.filter { k -> ctx.byKey[k]?.pictureDecided == false }
            com.storyanalyser.face.FaceConfirmSheet(app, ctx, missing.ifEmpty { nodes }, onDismiss = { sheet = null }) { n ->
                if (n > 0) snacks.show(if (n == 1) "Picture saved" else "$n pictures saved")
            }
        }
    }
}

/** Places the element so its centre is at (x, y) in the parent (px). */
@Composable
private fun LegendTabs(selected: RelationType?, cats: Map<String, Set<RelationType>>, onPick: (RelationType?) -> Unit) {
    val s = Story.colors
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        @Composable
        fun tab(t: RelationType?, count: Int) {
            val on = selected == t
            Row(
                Modifier.height(36.dp).clip(RoundedCornerShape(18.dp))
                    .background(if (on) s.accentTint else s.surface)
                    .border(1.dp, if (on) s.accentEdge else s.line, RoundedCornerShape(18.dp))
                    .clickable { onPick(t) }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                if (t != null) Canvas(Modifier.size(16.dp, 2.dp)) {
                    drawLine(t.color(), Offset(0f, 1f), Offset(size.width, 1f), 2.5.dp.toPx(), pathEffect = if (t == RelationType.NEUTRAL) PathEffect.dashPathEffect(floatArrayOf(6f, 5f)) else null)
                }
                Text(t?.plural ?: "Everyone", style = MaterialTheme.typography.labelLarge, color = if (on) s.onAccentFill else s.text)
                Text("$count", style = MaterialTheme.typography.labelMedium, color = if (on) s.onAccentFill.copy(alpha = 0.75f) else s.faint)
            }
        }
        tab(null, cats.size)
        for (t in RelationType.entries) {
            val n = cats.values.count { t in it }
            if (n > 0 || selected == t) tab(t, n)
        }
    }
}

private fun Modifier.centerAt(x: Float, y: Float) = layout { m, c ->
    val p = m.measure(c.copy(minWidth = 0, minHeight = 0))
    layout(0, 0) { p.place((x - p.width / 2f).roundToInt(), (y - p.height / 2f).roundToInt()) }
}

@Composable
private fun OverlayButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.height(40.dp).clip(RoundedCornerShape(10.dp)).background(s.surface.copy(alpha = 0.92f)).border(1.dp, s.line, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

@Composable
private fun SegButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, on: Boolean, onClick: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.height(40.dp).background(if (on) s.accentFill else Color.Transparent).clickable(onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(icon, null, Modifier.size(16.dp), tint = if (on) s.onAccentFill else s.muted)
        Text(label, style = MaterialTheme.typography.labelMedium, color = if (on) s.onAccentFill else s.muted)
    }
}

@Composable
private fun RoundTool(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    val s = Story.colors
    Box(
        Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(s.surface).border(1.dp, s.line, RoundedCornerShape(14.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(20.dp)) }
}

@Composable
private fun Minimap(pos: Map<String, Offset>, root: String, pan: Offset, zoom: Float, viewport: Size, density: Float, modifier: Modifier, onJump: (Offset) -> Unit) {
    val s = Story.colors
    val xs = pos.values.map { it.x }; val ys = pos.values.map { it.y }
    val bx0 = xs.min() - 160; val bx1 = xs.max() + 160; val by0 = ys.min() - 120; val by1 = ys.max() + 120
    Box(
        modifier.size(100.dp, 76.dp).clip(RoundedCornerShape(10.dp)).background(s.surface.copy(alpha = 0.92f)).border(1.dp, s.line, RoundedCornerShape(10.dp))
            .pointerInput(pos) {
                detectTapGestures { t ->
                    val ms = min(size.width / (bx1 - bx0), size.height / (by1 - by0))
                    val ox = (size.width - (bx1 - bx0) * ms) / 2; val oy = (size.height - (by1 - by0) * ms) / 2
                    onJump(Offset(bx0 + (t.x - ox) / ms, by0 + (t.y - oy) / ms))
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val ms = min(size.width / (bx1 - bx0), size.height / (by1 - by0))
            val ox = (size.width - (bx1 - bx0) * ms) / 2; val oy = (size.height - (by1 - by0) * ms) / 2
            fun m(p: Offset) = Offset(ox + (p.x - bx0) * ms, oy + (p.y - by0) * ms)
            pos.forEach { (k, p) -> drawCircle(if (k == root) s.accent else s.muted, 3.dp.toPx(), m(p)) }
            val v0 = Offset(-pan.x / zoom / density, -pan.y / zoom / density)
            val vs = Size(viewport.width / zoom / density * ms, viewport.height / zoom / density * ms)
            val tl = m(v0)
            drawRoundRect(s.accent.copy(alpha = 0.1f), tl, vs, CornerRadius(3.dp.toPx()))
            drawRoundRect(s.accent, tl, vs, CornerRadius(3.dp.toPx()), style = Stroke(1.dp.toPx()))
        }
    }
}
