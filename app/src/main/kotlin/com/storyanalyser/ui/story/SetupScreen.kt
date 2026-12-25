package com.storyanalyser.ui.story

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.storyanalyser.StoryApp
import com.storyanalyser.data.db.RelationshipEntity
import com.storyanalyser.data.reading.GameScreens
import com.storyanalyser.data.reading.StorySetup
import com.storyanalyser.data.scan.GameScanner
import com.storyanalyser.ui.Dest
import com.storyanalyser.ui.GameCtx
import com.storyanalyser.ui.LocalSnacks
import com.storyanalyser.ui.Navigator
import com.storyanalyser.ui.components.AccentButton
import com.storyanalyser.ui.components.Avatar
import com.storyanalyser.ui.components.BarIcon
import com.storyanalyser.ui.components.QuietButton
import com.storyanalyser.ui.components.SelectChip
import com.storyanalyser.ui.components.StoryTopBar
import com.storyanalyser.ui.components.TitleText
import com.storyanalyser.ui.theme.Story
import com.storyanalyser.ui.tree.RelationshipEditor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Before the story is read: the words the game lets the player choose, and relationships they
 * already know (for any game or book). The AI reads the story with these as given.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetupScreen(app: StoryApp, ctx: GameCtx, nav: Navigator) {
    val s = Story.colors
    val snacks = LocalSnacks.current
    val scope = rememberCoroutineScope()
    var blanks by remember(ctx.id) { mutableStateOf<List<StorySetup.Blank>?>(null) }
    val words = remember(ctx.id) { mutableStateMapOf<String, String>() }
    var editing by remember { mutableStateOf<RelationshipEntity?>(null) }
    var adding by remember { mutableStateOf(false) }
    val notes = rememberNotes(app, ctx.id)
    // the game's own screens for these words, when they can be drawn
    var screens by remember(ctx.id) { mutableStateOf<GameScreens.Set?>(null) }
    var drawing by remember(ctx.id) { mutableStateOf(false) }
    var asList by remember(ctx.id) { mutableStateOf(false) }
    LaunchedEffect(ctx.id) {
        words.putAll(app.repository.setup(ctx.id).words)
        val b = app.scanner.blanks(ctx.id)
        blanks = b
        drawing = b.isNotEmpty() && ctx.game.engine == "RENPY"
        if (drawing) screens = try { app.gameScreens.of(ctx.id, b)?.takeIf { it.pages.isNotEmpty() } } catch (e: CancellationException) { throw e } catch (e: Exception) { com.storyanalyser.core.io.Problems.report("Name screen", null, com.storyanalyser.core.io.Problems.Kind.UNREAD, "The game's own screens can't be drawn", e, game = ctx.id); null }
        // what the game itself puts there, when the lines alone didn't tell
        screens?.let { set ->
            val told = set.pages.flatMap { it.fields }.filter { plainText(it.label).length > 2 }.associate { it.name to plainText(it.label) }
            blanks = withContext(Dispatchers.Default) { b.map { x -> StorySetup.Blank(x.name, told[x.name] ?: x.question, x.default.ifEmpty { set.start(x.name).orEmpty() }, x.options, x.uses, x.sample, x.isName) } }
        }
        drawing = false
    }
    val given = ctx.relationships.filter { it.evidence == StorySetup.MARK && !it.isAuto }
    fun save(then: suspend () -> Unit) = scope.launch {
        // only what differs from the game's own word is the player's
        val own = words.mapValues { it.value.trim() }.filter { (k, v) -> v.isNotEmpty() && v != blanks.orEmpty().firstOrNull { it.name == k }?.default }
        app.repository.saveSetup(ctx.id, own, app.scanner, blanks.orEmpty().filter { it.name in own && it.question.isNotEmpty() }.associate { it.name to it.question },
            blanks.orEmpty().filter { it.name in own && it.name.startsWith("actor:") }.associate { it.name to it.default })
        then()
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        StoryTopBar(title = { TitleText("Your version of the story") }, leading = { BarIcon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", { nav.back() }) })
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text(
                    "What you set here is a fact for the AI: it reads the whole story with it in mind and keeps it in the character tree. You can leave everything as it is.",
                    style = MaterialTheme.typography.bodyMedium, color = s.muted,
                )
            }
            if (ctx.game.engine == "RENPY" || ctx.game.engine.startsWith("RPGMAKER")) item(key = "save") {
                SaveCard(app, ctx, ready = blanks != null) { found ->
                    if (ctx.game.engine != "RENPY") blanks = app.scanner.blanks(ctx.id, found.keys)
                    words.putAll(found)
                }
            }
            val drawn = screens?.takeUnless { asList }
            val list = blanks?.filter { b -> drawn == null || drawn.pages.none { p -> p.fields.any { it.name == b.name } } }
            if (drawing) item { Text("Drawing the game's own screen…", style = MaterialTheme.typography.bodySmall, color = s.faint) }
            screens?.let { set ->
                item(key = "how") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SelectChip("As in the game", !asList, { asList = false }); SelectChip("As a list", asList, { asList = true })
                    }
                }
                if (!asList) item(key = "stage") { GameScreenPanel(app, ctx, set, blanks.orEmpty(), words) { k, v -> words[k] = v } }
            }
            if (list == null) item { Text("Looking for things the game lets you choose…", style = MaterialTheme.typography.bodySmall, color = s.faint) }
            else if (list.isNotEmpty()) {
                item { Text(if (drawn != null) "Also chosen in the game" else "The game lets you choose", style = MaterialTheme.typography.titleSmall, color = s.accentText) }
                items(list, key = { "b" + it.name }) { b ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(b.title(), style = MaterialTheme.typography.titleSmall)
                        OutlinedTextField(
                            words[b.name] ?: b.default, { words[b.name] = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            label = { Text(if (':' in b.name) "Name or word" else b.name.replace('_', ' ')) },
                            supportingText = { if (b.uses > 0) Text("In ${b.uses} line${if (b.uses == 1) "" else "s"}: “${b.sample}”", maxLines = 2) },
                        )
                        if (b.options.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            b.options.forEach { o -> SelectChip(o, (words[b.name] ?: b.default) == o, { words[b.name] = o }) }
                        }
                    }
                }
            }
            item { Text("Relationships you already know", style = MaterialTheme.typography.titleSmall, color = s.accentText, modifier = Modifier.padding(top = 8.dp)) }
            items(given, key = { "r" + it.id }) { r ->
                Row(Modifier.fillMaxWidth().clickable { editing = r }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Avatar(ctx.avatar(r.fromKey), 36.dp)
                    Text("${ctx.name(r.fromKey)} is the ${r.label.lowercase()} of ${ctx.name(r.toKey)}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text("Edit", style = MaterialTheme.typography.labelMedium, color = s.accentText)
                }
            }
            item { SelectChip("Add a relationship", false, { adding = true }, icon = Icons.Outlined.Add) }
            item(key = "mode") { Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { ReadMode(app) } }
        }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val again = notes != null && notes.partsDone > 0
            QuietButton("Only save", { save { snacks.show("Saved"); nav.back() } }, height = 48.dp)
            AccentButton(if (again) "Save and read again" else "Save and read", {
                save {
                    if (again) app.reading.forget(ctx.id)
                    startReading(app, ctx, snacks)
                    nav.back(); if (nav.current != Dest.Story && nav.current != Dest.Tree) nav.go(Dest.Story)
                }
            }, Modifier.weight(1f), height = 48.dp)
        }
    }
    if (adding) RelationshipEditor(app, ctx, null, null, evidence = StorySetup.MARK) { adding = false }
    editing?.let { r -> RelationshipEditor(app, ctx, r, null) { editing = null } }
}

internal fun StorySetup.Blank.title() = when {
    isName && name.startsWith("actor:") -> "“$default” is called"
    isName -> "Name of " + default.ifEmpty { name.removeSuffix("_name").replace('_', ' ') }
    question.isEmpty() -> name.replace('_', ' ')
    question.trimEnd().last().let { it in "?!.:…)" } -> question
    else -> question.trimEnd() + " …" // "Jennifer is my …"
}

/** Fills in the words from a save of the game: one lying in its folder, or a file the user picks. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SaveCard(app: StoryApp, ctx: GameCtx, ready: Boolean, onFound: suspend (Map<String, String>) -> Unit) {
    val s = Story.colors
    val scope = rememberCoroutineScope()
    var near by remember(ctx.id) { mutableStateOf<List<GameScanner.SaveFile>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var said by remember(ctx.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(ctx.id) { near = app.scanner.saveFiles(ctx.id) }
    fun read(title: String, get: suspend () -> Map<String, String>) {
        if (busy) return
        busy = true; said = "Reading $title…"
        scope.launch {
            said = try {
                val found = get()
                onFound(found)
                if (found.isEmpty()) "$title holds none of this game's names or relationships."
                else "Filled in ${found.size} word${if (found.size == 1) "" else "s"} from $title. Check them, then save."
            } catch (e: CancellationException) { throw e } catch (e: Throwable) {
                if (e is OutOfMemoryError) "$title is too large to read." else "$title couldn't be read: ${e.message ?: "unknown kind of file"}."
            } finally { busy = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) read("the save") { withContext(Dispatchers.IO) { app.contentResolver.openInputStream(uri) ?: throw java.io.IOException("the file can't be opened") }.use { app.scanner.readSave(ctx.id, it) } }
    }
    Column(Modifier.fillMaxWidth().border(1.dp, s.line, RoundedCornerShape(12.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Take them from a save", style = MaterialTheme.typography.titleSmall)
        Text(
            if (ctx.game.engine == "RENPY") "If you played this game, a save file (.save, or the file named persistent) already holds what you typed." else "If you played this game, a save file (.rpgsave, .rmmzsave, .rvdata2, .rxdata) already holds the names you gave.",
            style = MaterialTheme.typography.bodySmall, color = s.muted,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SelectChip("Choose a file", false, { if (ready && !busy) picker.launch(arrayOf("*/*")) }, icon = Icons.Outlined.FolderOpen)
            near.forEach { f -> SelectChip(f.title, false, { if (ready) read(f.title) { app.scanner.readSave(ctx.id, f) } }) }
        }
        if (near.isNotEmpty()) Text("Saves found in the game's folder are listed too, newest first.", style = MaterialTheme.typography.bodySmall, color = s.faint)
        said?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = s.accentText) }
    }
}

/** Asked once per game that lets the player choose who people are, when it is opened and wasn't read yet. */
@Composable
fun SetupPrompt(app: StoryApp, ctx: GameCtx, nav: Navigator) {
    val ai = app.prefs.ai.value
    var ask by remember(ctx.id) { mutableStateOf<List<StorySetup.Blank>>(emptyList()) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(ctx.id) {
        if (ai.enabled && !app.repository.setup(ctx.id).seen && app.repository.storyNotes(ctx.id) == null) ask = app.scanner.blanks(ctx.id).takeIf { l -> l.any { !it.isName } }.orEmpty()
    }
    if (ask.isEmpty()) return
    fun done() { ask = emptyList(); scope.launch { app.repository.saveSetup(ctx.id, emptyMap(), app.scanner) } }
    AlertDialog(
        onDismissRequest = ::done, containerColor = Story.colors.surface,
        title = { Text("This game lets you choose") },
        text = {
            Text(ask.take(4).joinToString("\n") { "• " + it.title() + if (it.default.isNotEmpty()) " (${it.default})" else "" } +
                (if (ask.size > 4) "\n• and ${ask.size - 4} more" else "") + "\n\nSet your own names and relationships now, so the AI reads the story your way?")
        },
        confirmButton = { TextButton({ done(); nav.go(Dest.Setup) }) { Text("Set them", color = Story.colors.accentText) } },
        dismissButton = { TextButton(::done) { Text("Not now") } },
    )
}
