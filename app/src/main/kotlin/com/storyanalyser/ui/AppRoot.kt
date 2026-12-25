package com.storyanalyser.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Whatshot
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.storyanalyser.StoryApp
import com.storyanalyser.core.model.Engine
import com.storyanalyser.data.db.CharacterEntity
import com.storyanalyser.data.db.GameEntity
import com.storyanalyser.data.db.RelationshipEntity
import com.storyanalyser.ui.chars.CharacterDetailScreen
import com.storyanalyser.ui.chars.CharactersScreen
import com.storyanalyser.ui.components.AvatarSpec
import com.storyanalyser.ui.home.Cover
import com.storyanalyser.ui.home.HomeScreen
import com.storyanalyser.ui.settings.SettingsScreen
import com.storyanalyser.ui.theme.Story
import com.storyanalyser.ui.timeline.TimelineScreen
import com.storyanalyser.ui.tree.TreeScreen
import kotlinx.coroutines.launch

sealed interface Dest {
    data object Home : Dest
    data object Tree : Dest
    /** [jumpSeq]: open the reader at this timeline entry. */
    data class Timeline(val jumpSeq: Long? = null, val nonce: Long = System.nanoTime(), val adult: AdultQueue? = null) : Dest
    /** The AI's reading of the story: summary, parts, people. */
    data object Story : Dest
    data object Adult : Dest
    /** What the player decides about their version of the story before it is read. */
    data object Setup : Dest
    data object Chars : Dest
    data class Detail(val key: String?, val name: String) : Dest
    data object Settings : Dest
    /** What couldn't be read or shown; without a game, only what concerns the app. */
    data class Log(val gameId: Long?) : Dest
    /** AI chat; [pin] adds a character or scene to its context, [action] "relations" proposes tree relationships. */
    data class Ai(val pin: com.storyanalyser.data.ai.ContextPin? = null, val action: String? = null, val nonce: Long = System.nanoTime()) : Dest
}

/** Everything screens need about the open game, collected once at the root. */
/** Adult scenes to read one after another: [index] is the one opened. */
data class AdultQueue(val scenes: List<Pair<Long, Long>>, val index: Int, val title: String)

data class GameCtx(
    val game: GameEntity,
    val characters: List<CharacterEntity>,
    val relationships: List<RelationshipEntity>,
) {
    val id: Long get() = game.id
    val protagonist: String? get() = game.protagonistKey
    val byKey: Map<String, CharacterEntity> = characters.associateBy { it.charKey }
    val engineName: String get() = runCatching { Engine.valueOf(game.engine).displayName }.getOrDefault(game.engine)

    fun name(key: String?): String = when {
        key == null -> "Narration"
        else -> byKey[key]?.displayName ?: key.removePrefix("name:")
    }

    fun avatar(key: String?): AvatarSpec {
        val c = key?.let { byKey[it] }
        return if (c != null && c.noPicture) AvatarSpec(c.charKey, c.displayName, c.color)
        else if (c != null) AvatarSpec(c.charKey, c.displayName, c.color, c.gameId, c.avatarAsset, c.avatarFaceIndex, c.customAvatarUri)
        else AvatarSpec(key ?: "narration", name(key))
    }

    /** "Sister" for a character relative to the protagonist ("[key] is the Sister of [protagonist]"). */
    fun relationToProtagonist(key: String?): String? {
        val p = protagonist ?: return null
        if (key == null || key == p) return null
        return relationships.filter { it.fromKey == key && it.toKey == p }.maxByOrNull { if (it.isAuto) it.confidence else 2f }?.label
    }
}

class Navigator(private val stack: MutableList<Dest>, private val onRoot: () -> Unit = {}) {
    val current: Dest get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1
    fun go(d: Dest) {
        if (stack.last()::class == d::class && d !is Dest.Detail && d !is Dest.Timeline && d !is Dest.Ai) return
        stack += d
    }
    /** Top-level destinations from the drawer replace the stack above Home. */
    fun top(d: Dest) {
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        if (d != Dest.Home) stack += d
    }
    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
}

/** Snackbar helper available to every screen. */
class Snacks(private val host: SnackbarHostState, private val scope: kotlinx.coroutines.CoroutineScope) {
    fun show(text: String, action: String? = null, onDismiss: () -> Unit = {}, onAction: () -> Unit = {}) {
        scope.launch {
            host.currentSnackbarData?.dismiss()
            when (host.showSnackbar(text, action, duration = SnackbarDuration.Short)) {
                SnackbarResult.ActionPerformed -> onAction()
                SnackbarResult.Dismissed -> onDismiss()
            }
        }
    }
}

val LocalSnacks = staticCompositionLocalOf<Snacks> { error("no snacks") }

/** Opens the system pickers (folder / file) and starts an import. */
class Importer(val folder: () -> Unit, val file: () -> Unit)

val LocalImporter = staticCompositionLocalOf<Importer> { error("no importer") }

@Composable
fun AppRoot(app: StoryApp) {
    val context = LocalContext.current
    val stack = remember { mutableStateListOf<Dest>(Dest.Home) }
    val nav = remember { Navigator(stack) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackHost = remember { SnackbarHostState() }
    val snacks = remember { Snacks(snackHost, scope) }

    val currentId by app.prefs.currentGame.collectAsState()
    val gameFlow = remember(currentId) { currentId?.let { app.repository.game(it) } }
    val game by (gameFlow ?: kotlinx.coroutines.flow.flowOf(null)).collectAsState(initial = null)
    val chars by remember(currentId) { currentId?.let { app.repository.characters(it) } ?: kotlinx.coroutines.flow.flowOf(emptyList()) }
        .collectAsState(initial = emptyList())
    val rels by remember(currentId) { currentId?.let { app.repository.relationships(it) } ?: kotlinx.coroutines.flow.flowOf(emptyList()) }
        .collectAsState(initial = emptyList())
    val ctx = game?.let { GameCtx(it, chars, rels) }
    // Games analysed by an older version of the app are re-analysed once (no re-parse), so new
    // features (pictures, codex, branch cleanup...) reach games imported earlier.
    LaunchedEffect(game?.id, game?.analysisVersion) {
        val g = game ?: return@LaunchedEffect
        if (g.analysisVersion < com.storyanalyser.data.scan.GameScanner.ANALYSIS_VERSION && (g.scanStatus == "OK" || g.scanStatus == "PARTIAL") &&
            app.scans.state.value?.running != true) {
            app.scans.start(StoryApp.sourceOf(g))
        }
    }

    val openChat by app.openAiChat.collectAsState()
    LaunchedEffect(openChat) {
        val g = openChat ?: return@LaunchedEffect
        app.openAiChat.value = null
        if (app.prefs.currentGame.value != g) app.prefs.setCurrentGame(g)
        if (nav.current !is Dest.Ai) nav.go(Dest.Ai())
    }

    val notifyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun persist(uri: Uri) {
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }
    fun beforeImport() {
        if (Build.VERSION.SDK_INT >= 33) notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        nav.top(Dest.Home)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) { persist(uri); beforeImport(); app.scans.start(StoryApp.sourceForTree(context, uri)) }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { persist(uri); beforeImport(); app.scans.start(StoryApp.sourceForDocument(context, uri)) }
    }
    val importer = remember { Importer({ folderPicker.launch(null) }, { filePicker.launch(arrayOf("*/*")) }) }

    BackHandler(enabled = drawer.isOpen || nav.canGoBack) {
        if (drawer.isOpen) scope.launch { drawer.close() } else nav.back()
    }
    val openDrawer: () -> Unit = { scope.launch { drawer.open() } }
    val current = stack.last()

    CompositionLocalProvider(LocalSnacks provides snacks, LocalImporter provides importer) {
        ModalNavigationDrawer(
            drawerState = drawer,
            gesturesEnabled = drawer.isOpen || current !is Dest.Tree,
            drawerContent = {
                DrawerContent(app, ctx, current) { d ->
                    scope.launch { drawer.close() }
                    if (d != Dest.Home && d != Dest.Settings && ctx == null) snacks.show("Import a game first") else nav.top(d)
                }
            },
        ) {
            Box(Modifier.fillMaxSize().background(Story.colors.bg).systemBarsPadding()) {
                when (val d = current) {
                    Dest.Home -> HomeScreen(app, ctx, nav, openDrawer)
                    Dest.Settings -> SettingsScreen(app, openDrawer, nav)
                    is Dest.Log -> com.storyanalyser.ui.log.LogScreen(app, d.gameId, nav)
                    else -> if (ctx == null) HomeScreen(app, null, nav, openDrawer) else when (d) {
                        Dest.Tree -> TreeScreen(app, ctx, nav, openDrawer)
                        is Dest.Timeline -> TimelineScreen(app, ctx, nav, openDrawer, d)
                        Dest.Chars -> CharactersScreen(app, ctx, nav, openDrawer)
                        is Dest.Detail -> CharacterDetailScreen(app, ctx, nav, d)
                        is Dest.Ai -> com.storyanalyser.ui.ai.AiScreen(app, ctx, nav, openDrawer, d)
                        Dest.Story -> com.storyanalyser.ui.story.StoryScreen(app, ctx, nav, openDrawer)
                        Dest.Setup -> com.storyanalyser.ui.story.SetupScreen(app, ctx, nav)
                        Dest.Adult -> com.storyanalyser.ui.adult.AdultScreen(app, ctx, nav, openDrawer)
                        else -> Unit
                    }
                }
                if (ctx != null && current !is Dest.Setup && current !is Dest.Log) com.storyanalyser.ui.story.SetupPrompt(app, ctx, nav)
                SnackbarHost(snackHost, Modifier.align(Alignment.BottomCenter).padding(12.dp))
            }
        }
    }
}

@Composable
private fun DrawerContent(app: StoryApp, ctx: GameCtx?, current: Dest, go: (Dest) -> Unit) {
    val s = Story.colors
    ModalDrawerSheet(
        drawerContainerColor = s.surface,
        drawerShape = RoundedCornerShape(topEnd = 18.dp, bottomEnd = 18.dp),
        modifier = Modifier.width(300.dp),
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding().padding(12.dp)) {
            Row(Modifier.padding(start = 8.dp, top = 12.dp, end = 8.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                if (ctx != null) {
                    Cover(ctx.game, Modifier.size(56.dp, 74.dp), corner = 9)
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(ctx.game.displayName, style = MaterialTheme.typography.titleMedium.copy(fontSize = MaterialTheme.typography.titleLarge.fontSize * 0.85f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("${ctx.engineName} · ${ctx.game.characterCount} characters", style = MaterialTheme.typography.bodySmall, color = s.muted, modifier = Modifier.padding(top = 4.dp))
                    }
                } else {
                    Box(Modifier.size(56.dp, 74.dp).clip(RoundedCornerShape(9.dp)).border(1.dp, s.line, RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Image, null, tint = s.faint)
                    }
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text("No game loaded", style = MaterialTheme.typography.titleMedium)
                        Text("Import a game to explore it", style = MaterialTheme.typography.bodySmall, color = s.faint, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
            val items = listOf(
                Triple(Dest.Home, "Home", Icons.Outlined.Home),
                Triple(Dest.Story, "Story", Icons.Outlined.AutoStories),
                Triple(Dest.Tree, "Character Tree", Icons.Outlined.AccountTree),
                Triple(Dest.Timeline(), "Timeline", Icons.Outlined.Route),
                Triple(Dest.Chars, "Character Dialogue", Icons.AutoMirrored.Outlined.Chat),
            )
            val ai by app.prefs.ai.collectAsState()
            val adult by app.prefs.adult.collectAsState()
            val all = items +
                (if (adult) listOf(Triple(Dest.Adult, "Adult scenes", Icons.Outlined.Whatshot)) else emptyList()) +
                (if (ai.enabled) listOf(Triple(Dest.Ai(), "Ask AI", Icons.Outlined.AutoAwesome)) else emptyList())
            for ((d, label, icon) in all) {
                val active = d::class == current::class || (d == Dest.Chars && current is Dest.Detail)
                DrawerItem(label, icon, active, enabled = ctx != null || d == Dest.Home) { go(d) }
            }
            Spacer(Modifier.weight(1f))
            com.storyanalyser.ui.components.FadeRule(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            DrawerItem("Settings", Icons.Outlined.Settings, current is Dest.Settings, true) { go(Dest.Settings) }
        }
    }
}

@Composable
private fun DrawerItem(label: String, icon: ImageVector, active: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(28.dp))
            .background(if (active) s.accentFill else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val c = if (active) s.onAccentFill else if (enabled) s.text else s.text.copy(alpha = 0.4f)
        Icon(icon, null, tint = c)
        Text(label, style = MaterialTheme.typography.labelLarge.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize), color = c)
    }
}
