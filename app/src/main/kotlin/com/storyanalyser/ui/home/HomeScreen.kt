package com.storyanalyser.ui.home

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import com.storyanalyser.ui.LocalSnacks
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.CallSplit
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.storyanalyser.StoryApp
import com.storyanalyser.core.model.Engine
import com.storyanalyser.data.db.GameEntity
import com.storyanalyser.data.scan.ScanPhase
import com.storyanalyser.image.GameImage
import com.storyanalyser.scan.ScanUiState
import com.storyanalyser.ui.Dest
import com.storyanalyser.ui.GameCtx
import com.storyanalyser.ui.LocalImporter
import com.storyanalyser.ui.Navigator
import com.storyanalyser.ui.components.AccentButton
import com.storyanalyser.ui.components.BarIcon
import com.storyanalyser.ui.components.QuietButton
import com.storyanalyser.ui.components.SheetTitle
import com.storyanalyser.ui.components.StorySheet
import com.storyanalyser.ui.components.StoryTopBar
import com.storyanalyser.ui.components.Tag
import com.storyanalyser.ui.components.TitleText
import com.storyanalyser.ui.share.ShareSheet
import com.storyanalyser.ui.share.ShareKind
import com.storyanalyser.ui.theme.Story
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
fun HomeScreen(app: StoryApp, ctx: GameCtx?, nav: Navigator, openDrawer: () -> Unit) {
    val scan by app.scans.state.collectAsState()
    val games by remember { app.repository.games() }.collectAsState(initial = null)
    val snacks = LocalSnacks.current
    var pendingRemoval by remember { mutableStateOf(setOf<Long>()) }
    var showShare by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // A finished import becomes the open project (unless it produced nothing usable).
    LaunchedEffect(scan?.workId, scan?.running) {
        val s = scan ?: return@LaunchedEffect
        if (!s.running && s.gameId != null && (s.status == "OK" || s.status == "PARTIAL")) {
            app.prefs.setCurrentGame(s.gameId)
            app.scans.dismiss()
            if (s.status == "PARTIAL") snacks.show("Imported · some files could not be read", "Log") { nav.go(Dest.Log(s.gameId)) }
        }
    }
    // Open the most recent project when nothing is selected yet.
    LaunchedEffect(games, ctx) {
        if (ctx == null && app.prefs.currentGame.value == null) {
            games?.firstOrNull { it.scanStatus == "OK" || it.scanStatus == "PARTIAL" }?.let { app.prefs.setCurrentGame(it.id) }
        }
    }

    val s = scan
    val state = when {
        s != null && s.running -> "processing"
        s != null && !s.running && s.status != "OK" && s.status != "PARTIAL" -> "error"
        ctx != null -> "summary"
        games.isNullOrEmpty() -> "empty"
        else -> "summary"
    }
    val title = when (state) { "processing" -> "Importing"; "error" -> "Import failed"; "summary" -> "Home"; else -> "Story Analyser" }

    Column(Modifier.fillMaxSize()) {
        StoryTopBar(
            title = { TitleText(title) },
            leading = { BarIcon(Icons.Outlined.Menu, "Open navigation", openDrawer) },
            actions = {
                val about = if (state == "error") s?.gameId else ctx?.id
                BarIcon(Icons.Outlined.Info, "Log", { nav.go(Dest.Log(about)) }, badge = com.storyanalyser.ui.log.unseenProblems(app, about))
                if (state == "summary" && ctx != null) BarIcon(Icons.Outlined.Share, "Share", { showShare = true })
            },
        )
        when (state) {
            "processing" -> Processing(s!!, onCancel = { app.scans.cancel() })
            "error" -> ErrorState(s!!, onRetry = { app.scans.dismiss() }, onHome = { app.scans.dismiss() }, onLog = { nav.go(Dest.Log(s.gameId)) })
            "empty" -> EmptyHome()
            else -> Summary(
                app, ctx, games.orEmpty().filter { it.id !in pendingRemoval }, nav,
                onRemove = { g ->
                    pendingRemoval = pendingRemoval + g.id
                    snacks.show(
                        "Removed “${g.displayName}”", "Undo",
                        onDismiss = {
                            scope.launch {
                                app.repository.delete(g.id); app.prefs.forgetGame(g.id); app.assets.forget(g.id)
                                pendingRemoval = pendingRemoval - g.id
                            }
                        },
                        onAction = { pendingRemoval = pendingRemoval - g.id },
                    )
                },
            )
        }
    }
    if (showShare && ctx != null) ShareSheet(app, ctx, ShareKind.PROJECT, null, onDismiss = { showShare = false })
}

// ---- empty ------------------------------------------------------------------------------------------

@Composable
private fun EmptyHome() {
    val s = Story.colors
    val importer = LocalImporter.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp)) {
        // Illustration: a glowing avatar and a visual-novel text box with an unknown speaker.
        Box(
            Modifier.padding(top = 24.dp, bottom = 32.dp).fillMaxWidth().height(200.dp).clip(RoundedCornerShape(20.dp))
                .background(Brush.verticalGradient(listOf(s.lineSoft, s.bg)))
                .drawBehind { drawCircle(Brush.radialGradient(listOf(s.section, Color.Transparent), center = Offset(size.width * 0.3f, size.height * 0.2f), radius = size.width * 0.6f)) }
                .border(1.dp, s.line, RoundedCornerShape(20.dp)),
        ) {
            Icon(Icons.Outlined.AutoStories, null, Modifier.align(Alignment.TopEnd).padding(22.dp).size(60.dp), tint = s.accentEdge)
            Box(
                Modifier.padding(start = 22.dp, top = 30.dp).size(46.dp).drawBehind { drawCircle(s.accent.copy(alpha = 0.35f), radius = size.minDimension) }
                    .clip(CircleShape).background(s.accentFill).border(2.dp, s.accentEdge, CircleShape),
            )
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(18.dp)) {
                Box(
                    Modifier.padding(start = 12.dp).offset(y = 9.dp).clip(RoundedCornerShape(6.dp)).background(s.accentTint)
                        .border(1.dp, s.accentEdge, RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 2.dp),
                ) { Text("???", style = MaterialTheme.typography.labelMedium, color = s.accentText) }
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(s.surface.copy(alpha = 0.9f))
                        .border(1.dp, s.accentFill, RoundedCornerShape(12.dp)).padding(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(Modifier.fillMaxWidth(0.88f).height(7.dp).clip(RoundedCornerShape(4.dp)).background(s.line))
                    Box(Modifier.fillMaxWidth(0.62f).height(7.dp).clip(RoundedCornerShape(4.dp)).background(s.lineSoft))
                }
            }
        }
        Text("Analyse a game's story", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Import a visual novel or RPG and see its cast, every branch and every line in one place.",
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp), color = s.muted, modifier = Modifier.padding(top = 8.dp, bottom = 28.dp),
        )
        AccentButton("Import game folder", importer.folder, Modifier.fillMaxWidth(), icon = Icons.Outlined.FolderOpen, height = 56.dp)
        Spacer(Modifier.height(12.dp))
        QuietButton("Import ZIP / APK / archive", importer.file, Modifier.fillMaxWidth(), icon = Icons.Outlined.FolderZip, height = 56.dp)
        Text(
            "Supports Ren'Py (.rpy, .rpyc, .rpa) and RPG Maker XP, VX, VX Ace, MV and MZ. Everything stays on this device.",
            style = MaterialTheme.typography.bodySmall, color = s.faint, modifier = Modifier.padding(top = 16.dp, bottom = 32.dp),
        )
    }
}


// ---- processing -------------------------------------------------------------------------------------

private val STEPS = listOf("Extracting", "Parsing scripts", "Detecting characters", "Building story graph")

private fun stepOf(p: ScanPhase?): Int = when (p) {
    null, ScanPhase.INDEXING -> 0
    ScanPhase.PARSING -> 1
    ScanPhase.CHARACTERS -> 2
    ScanPhase.TIMELINE, ScanPhase.SEARCH_INDEX, ScanPhase.RELATIONSHIPS -> 3
    ScanPhase.DONE -> 4
}

@Composable
private fun Processing(scan: ScanUiState, onCancel: () -> Unit) {
    val s = Story.colors
    val p = scan.progress
    val step = stepOf(p?.phase)
    val overall = ((step + if (step == 1) (p?.fraction ?: 0f) else 0f) / 4f).coerceIn(0f, 1f)
    val shown by animateFloatAsState(overall, tween(500), label = "progress")
    Column(Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                Modifier.size(56.dp, 72.dp).clip(RoundedCornerShape(10.dp)).background(Brush.linearGradient(listOf(s.sectionGlow, s.lineSoft)))
                    .border(1.dp, s.line, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Outlined.FolderZip, null, tint = s.accentText) }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Tag(p?.engine ?: "Detecting engine", icon = Icons.Outlined.Code)
                Text(scan.source.displayName, style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row {
                Text(if (step >= 4) "Done" else STEPS[step] + "…", style = MaterialTheme.typography.bodySmall, color = s.muted, modifier = Modifier.weight(1f))
                Text("${(shown * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = s.muted)
            }
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(s.lineSoft)) {
                Box(
                    Modifier.fillMaxWidth(shown).fillMaxHeight()
                        .drawBehind { drawRect(s.accent.copy(alpha = 0.35f), topLeft = Offset(0f, -6f), size = androidx.compose.ui.geometry.Size(size.width, size.height + 12f)) }
                        .clip(RoundedCornerShape(2.dp)).background(s.accent),
                )
            }
        }
        Column {
            STEPS.forEachIndexed { i, name ->
                val done = i < step; val cur = i == step
                val sub = when {
                    done && i == 0 -> "Game files indexed"
                    done && i == 1 -> "Scripts parsed"
                    done && i == 2 -> "Speakers and portraits linked"
                    cur && i == 0 -> p?.currentPath?.let { "Reading ${it.substringAfterLast('/')}" } ?: "Working…"
                    cur && i == 1 -> p?.let { "${it.filesDone} / ${it.filesTotal} files" + (it.etaMillis?.let { e -> " · about ${eta(e)} left" } ?: "") } ?: "Working…"
                    cur && i == 3 -> p?.let { pr -> if (pr.phase == ScanPhase.RELATIONSHIPS && pr.currentPath != null) "Analysing ${pr.currentPath}…" else pr.phase.label } ?: "Working…"
                    cur -> "Working…"
                    else -> "Waiting"
                }
                Row(Modifier.heightIn(min = 56.dp).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                        when {
                            done -> Icon(Icons.Outlined.CheckCircle, null, tint = s.accent, modifier = Modifier.size(22.dp))
                            cur -> CircularProgressIndicator(Modifier.size(18.dp), color = s.accentText, strokeWidth = 2.dp)
                            else -> Icon(Icons.Outlined.RadioButtonUnchecked, null, tint = s.line, modifier = Modifier.size(22.dp))
                        }
                    }
                    Column(Modifier.then(if (done || cur) Modifier else Modifier.padding(0.dp)), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(name, style = MaterialTheme.typography.titleMedium, color = if (done || cur) s.text else s.text.copy(alpha = 0.5f))
                        Text(sub, style = MaterialTheme.typography.bodySmall, color = s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Text("Imports keep running in the background. A cancelled import resumes where it stopped.", style = MaterialTheme.typography.bodySmall, color = s.faint)
        QuietButton("Cancel", onCancel, Modifier.fillMaxWidth(), height = 48.dp)
    }
}

fun plural(n: Int, word: String) = "%,d %s".format(n, if (n == 1) word else word + "s")

private fun eta(ms: Long): String {
    val sec = ms / 1000
    return when { sec < 60 -> "${sec}s"; sec < 3600 -> "${sec / 60}m ${sec % 60}s"; else -> "${sec / 3600}h ${(sec % 3600) / 60}m" }
}

// ---- error ------------------------------------------------------------------------------------------

@Composable
private fun ErrorState(scan: ScanUiState, onRetry: () -> Unit, onHome: () -> Unit, onLog: () -> Unit) {
    val s = Story.colors
    val importer = LocalImporter.current
    val (icon, title, body) = when (scan.status) {
        "ENCRYPTED" -> Triple(Icons.Outlined.Lock, "Encrypted archive – unable to read",
            "This game's archives use custom encryption. Unpack the game first, then import the folder instead.")
        "NO_DIALOGUE" -> Triple(Icons.Outlined.SearchOff, "No dialogue found",
            "The game parsed, but no dialogue was found. Its text may live in a plugin, an encrypted file or an unsupported format.")
        "NOT_A_GAME" -> Triple(Icons.Outlined.SearchOff, "No game found here",
            "Pick the game's own folder (the one with game/, www/, data/ or Game.exe), or its .apk / .zip.")
        else -> Triple(Icons.Outlined.ErrorOutline, "Import failed", scan.error ?: "Something went wrong while reading the game.")
    }
    Column(Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 40.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(s.lineSoft).border(1.dp, s.line, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(32.dp), tint = s.muted)
        }
        Text(title, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 24.sp), modifier = Modifier.padding(top = 10.dp))
        Text(body, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp), color = s.muted)
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(s.surface).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("File", style = MaterialTheme.typography.bodySmall, color = s.faint, maxLines = 1)
                Text(scan.source.displayName, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
            Row { Text("Stopped at", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = s.faint, maxLines = 1); Text(STEPS.getOrElse(if (scan.status == "NO_DIALOGUE" || scan.status == "ENCRYPTED") 2 else scan.failedStep.coerceAtMost(3)) { STEPS[0] }, style = MaterialTheme.typography.bodySmall) }
        }
        Spacer(Modifier.weight(1f))
        AccentButton(if (scan.status == "ENCRYPTED") "Import game folder" else "Try another game", { onRetry(); importer.folder() }, Modifier.fillMaxWidth())
        QuietButton("See the log", onLog, Modifier.fillMaxWidth(), icon = Icons.Outlined.Info, height = 48.dp)
        QuietButton("Back to home", onHome, Modifier.fillMaxWidth(), height = 48.dp)
    }
}

// ---- summary ----------------------------------------------------------------------------------------

@Composable
fun Cover(game: GameEntity, modifier: Modifier, corner: Int = 12) {
    val s = Story.colors
    Box(
        modifier.clip(RoundedCornerShape(corner.dp))
            .background(Brush.verticalGradient(listOf(s.section, s.lineSoft)))
            .border(1.dp, s.accentFill, RoundedCornerShape(corner.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Outlined.AutoStories, null, Modifier.size(36.dp), tint = s.accentText.copy(alpha = 0.8f))
        if (game.coverAsset != null) {
            AsyncImage(GameImage(game.id, game.coverAsset!!), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Summary(app: StoryApp, ctx: GameCtx?, games: List<GameEntity>, nav: Navigator, onRemove: (GameEntity) -> Unit) {
    val s = Story.colors
    val importer = LocalImporter.current
    var importSheet by remember { mutableStateOf(false) }
    val stats by remember(ctx?.id) { ctx?.let { app.repository.stats(it.id) } ?: kotlinx.coroutines.flow.flowOf(null) }.collectAsState(initial = null)
    Box(Modifier.fillMaxSize()) {
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            if (ctx != null) {
                item {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Cover(ctx.game, Modifier.size(96.dp, 128.dp))
                        Column(Modifier.padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Tag(ctx.engineName, icon = Icons.Outlined.Code)
                            Text(ctx.game.displayName, style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, lineHeight = 26.sp), maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Text(StoryApp.displayPath(ctx.game), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                item {
                    val st = stats
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatChip(Icons.Outlined.Groups, st?.characters?.toString() ?: "–", if (st?.characters == 1) "character" else "characters")
                        StatChip(Icons.Outlined.ChatBubbleOutline, st?.lines?.let { "%,d".format(it) } ?: "–", if (st?.lines == 1L) "dialogue line" else "dialogue lines")
                        StatChip(Icons.Outlined.CallSplit, st?.choices?.let { "%,d".format(it) } ?: "–", if (st?.choices == 1) "choice" else "choices")
                        StatChip(Icons.Outlined.Movie, st?.scenes?.let { "%,d".format(it) } ?: "–", if (st?.scenes == 1) "scene" else "scenes")
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ExploreCard(Icons.Outlined.AccountTree, "Character Tree", "${plural(stats?.characters ?: 0, "character")} · ${plural(stats?.relationships ?: 0, "relationship")}") { nav.go(Dest.Tree) }
                        ExploreCard(Icons.Outlined.Route, "Timeline", "${plural(stats?.scenes ?: 0, "scene")} · ${plural(stats?.choices ?: 0, "choice point")}") { nav.go(Dest.Timeline()) }
                        ExploreCard(Icons.AutoMirrored.Outlined.Chat, "Character Dialogue", "Every line, grouped by speaker") { nav.go(Dest.Chars) }
                        if (ctx.game.engine == "BOOK") BookSpeakersCard(app, ctx)
                    }
                }
            }
            item {
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.Bottom) {
                    Text("Recent projects", style = MaterialTheme.typography.titleSmall, color = s.muted, modifier = Modifier.weight(1f))
                    Text("Swipe left to remove", style = MaterialTheme.typography.labelSmall, color = s.faint.copy(alpha = 0.7f))
                }
            }
            if (games.isEmpty()) item { Text("No recent projects.", style = MaterialTheme.typography.bodyMedium, color = s.faint) }
            items(games, key = { it.id }) { g -> RecentRow(app, g, isOpen = g.id == ctx?.id, onRemove = { onRemove(g) }, onLog = { nav.go(Dest.Log(g.id)) }) }
        }
        Row(
            Modifier.align(Alignment.BottomEnd).padding(16.dp).height(56.dp)
                .drawBehind { drawRoundRect(s.accent.copy(alpha = 0.25f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(40f), topLeft = Offset(-12f, -12f), size = androidx.compose.ui.geometry.Size(size.width + 24f, size.height + 24f)) }
                .clip(RoundedCornerShape(16.dp)).background(s.surface).border(1.dp, s.accent, RoundedCornerShape(16.dp))
                .clickable { importSheet = true }.padding(start = 16.dp, end = 20.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Outlined.Add, null, tint = s.accentText)
            Text("Import", style = MaterialTheme.typography.titleMedium, color = s.accentText)
        }
    }
    if (importSheet) {
        StorySheet(onDismiss = { importSheet = false }) {
            SheetTitle("Import a game")
            ImportOption(Icons.Outlined.FolderOpen, "Game folder", "The folder with game/, www/, data/ or Game.exe") { importSheet = false; importer.folder() }
            ImportOption(Icons.Outlined.FolderZip, "ZIP, APK or archive", ".zip, .apk, .rpa, Game.rgss3a…") { importSheet = false; importer.file() }
            val books by app.prefs.books.collectAsState()
            if (books) ImportOption(Icons.AutoMirrored.Outlined.MenuBook, "Book", "EPUB, PDF or text file") { importSheet = false; importer.file() }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ImportOption(icon: ImageVector, title: String, sub: String, onClick: () -> Unit) {
    val s = Story.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(s.lineSoft), contentAlignment = Alignment.Center) { Icon(icon, null, tint = s.text) }
        Column { Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp)); Text(sub, style = MaterialTheme.typography.bodySmall, color = s.faint) }
    }
}

@Composable
private fun StatChip(icon: ImageVector, n: String, label: String) {
    val s = Story.colors
    Row(
        Modifier.height(32.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, s.line, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, Modifier.size(16.dp), tint = s.accent)
        Text(n, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold))
        Text(label, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Normal), color = s.muted)
    }
}

/** Books: lets the AI decide the speakers the reader guessed (Settings › Book support). */
@Composable
private fun BookSpeakersCard(app: StoryApp, ctx: GameCtx) {
    val s = Story.colors
    val snacks = LocalSnacks.current
    val on by app.prefs.bookAi.collectAsState()
    val ai by app.prefs.ai.collectAsState()
    if (!on) return
    val key = com.storyanalyser.ai.BookSpeakers.jobKey(ctx.id)
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(key) { while (true) { kotlinx.coroutines.delay(700); tick++ } }
    val task = remember(tick) { app.ai.running[key] }
    var guessed by remember(ctx.id, ctx.game.lastScanAt) { mutableStateOf<Int?>(null) }
    LaunchedEffect(ctx.id, ctx.game.lastScanAt, task == null) { guessed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.db.scanDao().guessedLines(ctx.id) } }
    val sub = when {
        task != null -> task.progress()
        !ai.ready -> "Connect an AI model in Settings first"
        guessed == 0 -> "Every speaker is settled"
        else -> "${guessed ?: "…"} lines are guesses · the model decides who says them"
    }
    ExploreCard(Icons.Outlined.AutoAwesome, if (task != null) "Checking speakers…" else "Check unsure speakers with AI", sub) {
        when {
            task != null -> app.ai.stopAll()
            !ai.ready -> snacks.show("Connect an AI model in Settings › AI first")
            guessed == 0 -> snacks.show("Nothing left to check")
            else -> app.ai.backgroundJob(key, ctx.id, "Checking speakers · ${ctx.game.displayName}") { st -> com.storyanalyser.ai.BookSpeakers(app).run(ctx.id, st) }
                ?: snacks.show("Already checking")
        }
    }
}

@Composable
private fun ExploreCard(icon: ImageVector, title: String, sub: String, onClick: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).clip(RoundedCornerShape(14.dp)).background(s.surface).clickable(onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(s.accentTint).border(1.dp, s.accentFill, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = s.accentText)
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp))
            Text(sub, style = MaterialTheme.typography.bodySmall, color = s.muted, modifier = Modifier.padding(top = 3.dp))
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = s.faint)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecentRow(app: StoryApp, g: GameEntity, isOpen: Boolean, onRemove: () -> Unit, onLog: () -> Unit) {
    val s = Story.colors
    val snacks = LocalSnacks.current
    var menu by remember { mutableStateOf(false) }
    val state = rememberSwipeToDismissBoxState(confirmValueChange = { v -> if (v == SwipeToDismissBoxValue.EndToStart) { onRemove(); true } else false })
    val usable = g.scanStatus == "OK" || g.scanStatus == "PARTIAL"
    val meta = when (g.scanStatus) {
        "NO_DIALOGUE" -> "No dialogue found"
        "ENCRYPTED" -> "Encrypted archive"
        "INCOMPLETE", "RUNNING" -> "Import interrupted · tap to resume"
        else -> "${g.characterCount} characters · " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(g.lastScanAt))
    }
    SwipeToDismissBox(
        state = state, enableDismissFromStartToEnd = false,
        backgroundContent = {
            Row(
                Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(Color(0xFFCE514D).copy(alpha = 0.35f)).padding(end = 20.dp),
                horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Delete, null, tint = Color(0xFFFDC9C4)); Spacer(Modifier.width(6.dp))
                Text("Remove", color = Color(0xFFFDC9C4), style = MaterialTheme.typography.labelLarge)
            }
        },
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 68.dp).clip(RoundedCornerShape(12.dp))
                .background(if (isOpen) s.accentTint else s.bg)
                .clickable {
                    if (usable) app.prefs.setCurrentGame(g.id) else app.scans.start(StoryApp.sourceOf(g))
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Cover(g, Modifier.size(38.dp, 50.dp), corner = 7)
            Column(Modifier.weight(1f)) {
                Text(g.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${runCatching { Engine.valueOf(g.engine).displayName }.getOrDefault(g.engine)} · $meta",
                    style = MaterialTheme.typography.bodySmall, color = if (usable) s.faint else Color(0xFFE69688), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More", tint = s.faint) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Rescan changed files") }, leadingIcon = { Icon(Icons.Outlined.Refresh, null) }, onClick = {
                        menu = false; app.scans.start(StoryApp.sourceOf(g)); snacks.show("Rescanning ${g.displayName}")
                    })
                    DropdownMenuItem({ Text("Log") }, leadingIcon = { Icon(Icons.Outlined.Info, null) }, onClick = { menu = false; onLog() })
                    DropdownMenuItem({ Text("Remove") }, leadingIcon = { Icon(Icons.Outlined.Delete, null) }, onClick = { menu = false; onRemove() })
                }
            }
        }
    }
}
