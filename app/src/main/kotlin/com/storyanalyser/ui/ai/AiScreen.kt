package com.storyanalyser.ui.ai

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storyanalyser.StoryApp
import com.storyanalyser.ai.AiMessage
import com.storyanalyser.data.StoryContents
import com.storyanalyser.data.ai.ContextPin
import com.storyanalyser.data.ai.RelationSuggestion
import com.storyanalyser.ui.Dest
import com.storyanalyser.ui.GameCtx
import com.storyanalyser.ui.LocalSnacks
import com.storyanalyser.ui.Navigator
import com.storyanalyser.ui.components.AccentButton
import com.storyanalyser.ui.components.Avatar
import com.storyanalyser.ui.components.BarIcon
import com.storyanalyser.ui.components.EmptyState
import com.storyanalyser.ui.components.SheetTitle
import com.storyanalyser.ui.components.StorySheet
import com.storyanalyser.ui.components.StoryTopBar
import com.storyanalyser.ui.theme.Story
import com.storyanalyser.ui.timeline.SearchField
import kotlinx.coroutines.launch

/**
 * Ask AI: a chat about the loaded game. Each question is sent with the relevant game material
 * (cast and relationships, attached / mentioned characters and scenes, matching lines), so the model
 * answers from the scripts. "Suggest relationships" proposes tree edits to accept or skip.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiScreen(app: StoryApp, ctx: GameCtx, nav: Navigator, openDrawer: () -> Unit, dest: Dest.Ai) {
    val s = Story.colors
    val cfg by app.prefs.ai.collectAsState()
    val chat = remember(ctx.id) { app.ai.chat(ctx.id) }
    var input by remember(ctx.id) { mutableStateOf("") }
    var picker by remember { mutableStateOf<String?>(null) }
    var contents by remember(ctx.id) { mutableStateOf<StoryContents?>(null) }
    val list = rememberLazyListState()
    LaunchedEffect(ctx.id) { contents = app.repository.contents(ctx.id) }
    // replies keep coming while the app is in the background; they're announced by notification
    val notifyPermission = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            runCatching { notifyPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
    }
    LaunchedEffect(ctx.id) { com.storyanalyser.ai.AiService.clearFinished(context, ctx.id) }
    // opened with something to talk about
    LaunchedEffect(dest.nonce) {
        dest.pin?.let { p -> if (chat.pins.none { it.title == p.title }) chat.pins += p; if (input.isBlank()) input = promptFor(p) }
        if (dest.action == "relations" && cfg.ready) app.ai.suggestRelationships(ctx.game)
        if (dest.action == "build" && cfg.ready) app.ai.suggestRelationships(ctx.game, build = true)
    }
    var history by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // follow the answer while it streams, unless the reader scrolled up
    val atBottom by remember { androidx.compose.runtime.derivedStateOf {
        val info = list.layoutInfo
        val lastVisible = info.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf true
        lastVisible.index >= info.totalItemsCount - 1 && lastVisible.offset + lastVisible.size <= info.viewportEndOffset + 48
    } }
    val last = chat.messages.lastOrNull()
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(atBottom) { if (atBottom) follow = true }
    LaunchedEffect(list.isScrollInProgress) { if (list.isScrollInProgress && !atBottom) follow = false }
    LaunchedEffect(chat.messages.size) { follow = true }
    LaunchedEffect(chat.messages.size, last?.text?.length, last?.thinking?.length, last?.suggestions, last?.error, follow) {
        if (follow && chat.messages.isNotEmpty()) list.scrollToItem(list.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1, Int.MAX_VALUE / 4)
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        StoryTopBar(
            title = {
                Column {
                    Text("Ask AI", style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp))
                    ModelSwitcher(app)
                }
            },
            leading = { BarIcon(Icons.Outlined.Menu, "Open navigation", openDrawer) },
            actions = {
                BarIcon(Icons.Outlined.History, "Chat history", { history = true })
                if (chat.messages.isNotEmpty()) BarIcon(Icons.Outlined.AddComment, "New chat", { app.ai.newChat(ctx.id); input = "" })
                BarIcon(Icons.Outlined.Settings, "AI settings", { nav.go(Dest.Settings) })
            },
        )
        if (!cfg.ready) {
            Box(Modifier.weight(1f)) {
                EmptyState(
                    Icons.Outlined.AutoAwesome, "Connect a model",
                    "Add LM Studio or Ollama running on your computer, or a Groq / OpenAI / OpenRouter / Gemini key, in Settings › AI.",
                    "Open settings",
                ) { nav.go(Dest.Settings) }
            }
            return@Column
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (chat.messages.isEmpty()) item(key = "intro") {
                    Intro(ctx, chat.pins, onAsk = { q -> app.ai.ask(ctx.game, q) }, onRelations = { app.ai.suggestRelationships(ctx.game) }, onBuild = { app.ai.suggestRelationships(ctx.game, build = true) })
                }
                items(chat.messages, key = { it.id }) { m ->
                    if (m.user) UserBubble(m) else AnswerBubble(app, ctx, nav, m, onRetry = {
                        val i = chat.messages.indexOf(m)
                        val q = chat.messages.take(i).lastOrNull { it.user }
                        when {
                            m.kind == "build" -> { chat.messages.remove(m); q?.let { chat.messages.remove(it) }; app.ai.suggestRelationships(ctx.game, build = true) }
                            m.kind == "suggest" -> { chat.messages.remove(m); q?.let { chat.messages.remove(it) }; app.ai.suggestRelationships(ctx.game) }
                            q != null -> app.ai.ask(ctx.game, q.text, retryOf = m)
                        }
                    })
                }
            }
            if (!atBottom && chat.messages.isNotEmpty()) Box(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp).size(40.dp).clip(RoundedCornerShape(20.dp)).background(s.surface).border(1.dp, s.line, RoundedCornerShape(20.dp))
                    .clickable { follow = true; scope.launch { list.animateScrollToItem(list.layoutInfo.totalItemsCount - 1, Int.MAX_VALUE / 4) } },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Outlined.KeyboardArrowDown, "Scroll to the latest", tint = s.accentText) }
        }
        // attached context
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            for (p in chat.pins.toList()) PinChip(ctx, p) { chat.pins.remove(p) }
            AddChip("Character", Icons.Outlined.Person) { picker = "char" }
            AddChip("Scene", Icons.Outlined.Movie) { picker = "scene" }
            AddChip("Tree suggestions", Icons.Outlined.AccountTree) { app.ai.suggestRelationships(ctx.game) }
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                input, { input = it }, Modifier.weight(1f).heightIn(min = 52.dp, max = 160.dp),
                placeholder = { Text("Ask about the story, a character, a scene…", color = s.faint) },
                shape = RoundedCornerShape(24.dp), textStyle = MaterialTheme.typography.bodyMedium,
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = s.accent, unfocusedBorderColor = s.line, focusedContainerColor = s.surface, unfocusedContainerColor = s.surface, cursorColor = s.accent),
            )
            val busy = chat.busy || chat.messages.lastOrNull()?.streaming == true
            Box(
                Modifier.size(52.dp).clip(RoundedCornerShape(26.dp)).background(if (busy || input.isNotBlank()) s.accentFill else s.surface)
                    .clickable { if (busy) app.ai.stop(ctx.id) else if (input.isNotBlank() && app.ai.ask(ctx.game, input)) input = "" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(if (busy) Icons.Outlined.Stop else Icons.AutoMirrored.Outlined.Send, if (busy) "Stop" else "Send", tint = if (busy || input.isNotBlank()) s.onAccentFill else s.faint)
            }
        }
    }

    if (history) HistorySheet(app, ctx.id, chat.id, onDismiss = { history = false }) { id -> scope.launch { app.ai.open(ctx.id, id) }; history = false }
    when (picker) {
        "char" -> PickSheet(
            "Add a character", ctx.characters.filter { !it.hidden && it.lineCount > 0 }.sortedByDescending { it.lineCount }.map { Triple(it.charKey, it.displayName, "${it.lineCount} lines") },
            avatar = { k -> ctx.avatar(k) }, onDismiss = { picker = null },
        ) { k, name -> chat.pins += ContextPin.Character(k, name); picker = null }
        "scene" -> PickSheet(
            "Add a scene", contents?.events.orEmpty().filter { it.lines >= 3 }.map { Triple(it.seq.toString(), it.title, "${contents?.groups?.getOrNull(it.group)?.title ?: ""} · ${it.lines} lines") },
            avatar = null, onDismiss = { picker = null },
        ) { k, _ -> contents?.at(k.toLong())?.let { chat.pins += ContextPin.Scene(it) }; picker = null }
    }
}

private fun promptFor(p: ContextPin) = when (p) {
    is ContextPin.Character -> "Who is ${p.title}? Describe their personality, their relationships and their role in the story."
    is ContextPin.Scene -> "Summarise the scene \"${p.title}\": what happens, who is involved, and how the choices change it."
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Intro(ctx: GameCtx, pins: List<ContextPin>, onAsk: (String) -> Unit, onRelations: () -> Unit, onBuild: () -> Unit) {
    val s = Story.colors
    val top = ctx.characters.filter { !it.hidden && it.charKey != ctx.protagonist }.sortedByDescending { it.lineCount }.take(2)
    val ideas = buildList {
        pins.forEach { add(promptFor(it)) }
        add("Summarise the story so far, chapter by chapter.")
        add("Who are the main characters and how are they connected?")
        top.forEach { add("What is ${it.displayName}'s relationship with the protagonist, and how does it develop?") }
        add("Which choices matter most, and what do they change?")
    }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(32.dp), tint = s.accentText)
        Text("Ask about ${ctx.game.displayName}", style = MaterialTheme.typography.titleLarge)
        Text(
            "Answers come from the game's scripts: the cast, relationships, any characters or scenes you attach below, and lines that match your question.",
            style = MaterialTheme.typography.bodyMedium, color = s.muted,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (q in ideas) Text(
                q, Modifier.clip(RoundedCornerShape(14.dp)).border(1.dp, s.line, RoundedCornerShape(14.dp)).clickable { onAsk(q) }.padding(horizontal = 12.dp, vertical = 9.dp),
                style = MaterialTheme.typography.bodyMedium, color = s.text,
            )
            Row(
                Modifier.clip(RoundedCornerShape(14.dp)).background(s.accentTint).border(1.dp, s.accentEdge, RoundedCornerShape(14.dp)).clickable(onClick = onRelations).padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Outlined.AccountTree, null, Modifier.size(16.dp), tint = s.accentText)
                Text("Suggest relationships for the tree", style = MaterialTheme.typography.bodyMedium, color = s.accentText)
            }
            Row(
                Modifier.clip(RoundedCornerShape(14.dp)).background(s.accentTint).border(1.dp, s.accentEdge, RoundedCornerShape(14.dp)).clickable(onClick = onBuild).padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(16.dp), tint = s.accentText)
                Text("Build the whole tree with AI", style = MaterialTheme.typography.bodyMedium, color = s.accentText)
            }
        }
    }
}

@Composable
private fun UserBubble(m: AiMessage) {
    val s = Story.colors
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (m.pins.isNotEmpty()) Text("with " + m.pins.joinToString(", "), style = MaterialTheme.typography.labelSmall, color = s.faint)
        Text(
            m.text, Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)).background(s.accentFill).padding(horizontal = 14.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium, color = s.onAccentFill,
        )
    }
}

@Composable
private fun AnswerBubble(app: StoryApp, ctx: GameCtx, nav: Navigator, m: AiMessage, onRetry: () -> Unit) {
    val s = Story.colors
    val clipboard = LocalClipboardManager.current
    var showThinking by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(16.dp), tint = s.accentText)
            var now by remember { mutableStateOf(System.currentTimeMillis()) }
            LaunchedEffect(m.streaming) { while (m.streaming) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
            val waited = if (m.startedAt > 0) ((now - m.startedAt) / 1000).coerceAtLeast(0) else 0
            val secs = if (waited >= 3) " · ${waited}s" else ""
            m.status?.let { Text("$it…$secs", style = MaterialTheme.typography.labelMedium, color = s.faint) }
            if (m.streaming && m.status == null && m.text.isEmpty()) Text((if (m.thinking.isNotEmpty()) "Thinking…" else "Writing…") + secs, style = MaterialTheme.typography.labelMedium, color = s.faint)
            if (m.streaming) CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = s.accent)
        }
        if (m.thinking.isNotBlank()) {
            Text(
                if (showThinking) "Hide reasoning" else "Show reasoning", Modifier.clip(RoundedCornerShape(8.dp)).clickable { showThinking = !showThinking }.padding(vertical = 2.dp),
                style = MaterialTheme.typography.labelMedium, color = s.accentText,
            )
            AnimatedVisibility(showThinking) {
                Text(m.thinking.trim(), Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(s.surface).padding(10.dp), style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic), color = s.faint)
            }
        }
        if (m.text.isNotBlank()) {
            // citations whose line doesn't share a word with the sentence they're attached to are dropped
            val checked = remember(m.text, m.lines, m.streaming) { normalizeCitations(m.text).let { if (m.streaming) it else verifyCitations(it, m.lines) } }
            val cited = remember(checked, m.sources) { citedOrder(checked, m.sources) }
            val open: (Long) -> Unit = { seq -> nav.go(Dest.Timeline(jumpSeq = seq)) }
            SelectionContainer {
                Text(markdown(checked, s.accentText, cited, s.accentTint, open), style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp), color = s.text)
            }
            if (cited.isNotEmpty() && !m.streaming) SourceList(cited, m.sources, open)
        }
        if (!m.streaming && m.archiveState.isNotEmpty() && m.archiveState != "complete") {
            val jobs = rememberCoroutineScope()
            var note by remember(m.id) { mutableStateOf("") }
            Text(com.storyanalyser.data.ai.DeepSeek.description(m.archiveState,m.text.isNotEmpty()),
                color = s.accentText, style = MaterialTheme.typography.bodySmall)
            Text("Refresh saved reply", Modifier.clickable {
                jobs.launch {
                    note = "Checking…"
                    try {
                        val endpoint = app.prefs.ai.value.endpoints.firstOrNull { it.id == m.bridgeId && it.deepSeekWeb }
                            ?: error("Open Saved replies in DeepSeek settings.")
                        val saved = com.storyanalyser.data.ai.DeepSeek.read(endpoint,m.archiveId)
                        val current = app.ai.chat(ctx.id)
                        if (m in current.messages) { m.mergeSaved(saved); app.ai.save(current) }
                        note = "Loaded saved reply"
                    } catch (e: Exception) { note = e.message ?: "Could not refresh." }
                }
            }.padding(vertical = 6.dp), color = s.accentText, style = MaterialTheme.typography.labelLarge)
            if (note.isNotEmpty()) Text(note, color = s.faint, style = MaterialTheme.typography.bodySmall)
        }
        m.error?.let { e ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(s.danger.copy(alpha = 0.1f)).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(18.dp), tint = s.danger)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(e, style = MaterialTheme.typography.bodySmall, color = s.text)
                    if (m.archiveId.isEmpty()) Text("Try again", Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onRetry).padding(vertical = 4.dp), style = MaterialTheme.typography.labelLarge, color = s.accentText)
                }
            }
        }
        m.suggestions?.let { list -> Suggestions(app, ctx, m, list) }
        if (!m.streaming && m.text.isNotBlank() && m.suggestions == null) Row(
            Modifier.clip(RoundedCornerShape(8.dp)).clickable { clipboard.setText(AnnotatedString(m.text)) }.padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(Icons.Outlined.ContentCopy, null, Modifier.size(14.dp), tint = s.faint)
            Text("Copy", style = MaterialTheme.typography.labelSmall, color = s.faint)
        }
    }
}

@Composable
private fun Suggestions(app: StoryApp, ctx: GameCtx, m: AiMessage, list: List<RelationSuggestion>) {
    val s = Story.colors
    val scope = rememberCoroutineScope()
    val snacks = LocalSnacks.current
    fun key(x: RelationSuggestion) = "${x.fromKey}>${x.toKey}"
    val open = list.filter { key(it) !in m.decided }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (x in list) {
            val done = key(x) in m.decided
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(s.surface).border(1.dp, s.line, RoundedCornerShape(14.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Avatar(ctx.avatar(x.fromKey), 28.dp)
                    Text(
                        buildAnnotatedString {
                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(x.fromName) }
                            append(" is the ")
                            withStyle(SpanStyle(color = s.accentText, fontWeight = FontWeight.SemiBold)) { append(x.label) }
                            append(" of ")
                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(x.toName) }
                        },
                        Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                    )
                    Avatar(ctx.avatar(x.toKey), 28.dp)
                }
                if (x.evidence.isNotBlank()) Text("“${x.evidence}”", style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic), color = s.faint)
                x.replaces?.takeIf { m.kind != "build" }?.let { Text("Changes ${it.label} (${if (it.isAuto) "guessed" else "yours"}) → ${x.label}", style = MaterialTheme.typography.labelSmall, color = s.danger) }
                if (done) Text("Done", style = MaterialTheme.typography.labelMedium, color = s.faint)
                else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallAction("Add to tree", Icons.Outlined.Check, primary = true) { scope.launch { app.ai.accept(ctx.id, x); m.decided += key(x); app.ai.decided(ctx.id) } }
                    SmallAction("Skip", Icons.Outlined.Close) { m.decided += key(x); app.ai.decided(ctx.id) }
                }
            }
        }
        if (m.kind == "build" && open.isNotEmpty()) {
            AccentButton("Apply this tree (${open.size})", {
                scope.launch {
                    app.ai.applyTree(ctx.id, open)
                    open.forEach { m.decided += key(it) }
                    app.ai.decided(ctx.id)
                    snacks.show("Tree rebuilt · your own edits were kept")
                }
            }, height = 44.dp)
            Text("Replaces the app's guessed relationships; ones you added or edited stay.", style = MaterialTheme.typography.labelSmall, color = s.faint)
        } else if (open.size > 1) AccentButton("Add all ${open.size} to the tree", {
            scope.launch {
                open.forEach { app.ai.accept(ctx.id, it); m.decided += key(it) }
                app.ai.decided(ctx.id)
                snacks.show("${open.size} relationships added")
            }
        }, height = 44.dp)
    }
}

@Composable
private fun SmallAction(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, primary: Boolean = false, onClick: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.height(36.dp).clip(RoundedCornerShape(18.dp)).background(if (primary) s.accentFill else s.bg).border(1.dp, if (primary) s.accentFill else s.line, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, Modifier.size(16.dp), tint = if (primary) s.onAccentFill else s.muted)
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (primary) s.onAccentFill else s.text)
    }
}

@Composable
private fun PinChip(ctx: GameCtx, p: ContextPin, onRemove: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.height(34.dp).clip(RoundedCornerShape(17.dp)).background(s.accentTint).border(1.dp, s.accentEdge, RoundedCornerShape(17.dp)).padding(start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when (p) {
            is ContextPin.Character -> Avatar(ctx.avatar(p.key), 26.dp, ring = 1.dp)
            is ContextPin.Scene -> Icon(Icons.Outlined.Movie, null, Modifier.padding(start = 6.dp).size(16.dp), tint = s.accentText)
        }
        Text(p.title, style = MaterialTheme.typography.labelLarge, color = s.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp))
        Box(Modifier.size(26.dp).clip(RoundedCornerShape(13.dp)).clickable(onClick = onRemove), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Close, "Remove ${p.title}", Modifier.size(14.dp), tint = s.muted)
        }
    }
}

@Composable
private fun AddChip(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.height(34.dp).clip(RoundedCornerShape(17.dp)).border(1.dp, s.line, RoundedCornerShape(17.dp)).clickable(onClick = onClick).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(Icons.Outlined.Add, null, Modifier.size(14.dp), tint = s.accentText)
        Icon(icon, null, Modifier.size(15.dp), tint = s.muted)
        Text(text, style = MaterialTheme.typography.labelLarge, color = s.muted)
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun PickSheet(
    title: String, rows: List<Triple<String, String, String>>, avatar: ((String) -> com.storyanalyser.ui.components.AvatarSpec)?,
    onDismiss: () -> Unit, onPick: (String, String) -> Unit,
) {
    val s = Story.colors
    var q by remember { mutableStateOf("") }
    StorySheet(onDismiss, androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SheetTitle(title)
        SearchField(q, { q = it }, "Search", Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        val shown = rows.filter { q.isBlank() || it.second.contains(q, true) || it.third.contains(q, true) }.take(300)
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp).padding(top = 8.dp)) {
            items(shown, key = { it.first }) { (k, name, sub) ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { onPick(k, name) }.padding(horizontal = 20.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    avatar?.let { Avatar(it(k), 36.dp) }
                    Column(Modifier.weight(1f)) {
                        Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(sub, style = MaterialTheme.typography.labelMedium, color = s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

/** Citation tags the model wrote (`[#1234]`, `[#12, #34]`): every number in them. */
internal const val UNSUPPORTED = "*(no cited line says this)*"
private val GROUP = Regex("""\[\s*#\s*\d+[^\]]*\](?:[\s,;]*\[\s*#\s*\d+[^\]]*\])+""")
private val CITATION = Regex("""\[\s*#\s*\d+(?:\s*[,;]\s*#?\s*\d+)*\s*\]""")

private val STOP_WORDS = setOf(
    "that", "this", "with", "from", "have", "been", "were", "they", "them", "their", "there", "what", "when", "where", "which", "while", "about",
    "would", "could", "should", "also", "into", "your", "just", "like", "some", "more", "most", "very", "much", "here", "only", "then", "than",
    "line", "lines", "scene", "scenes", "game", "material", "character", "story", "shown", "mentioned", "states", "explicitly", "dialogue",
)
/** Capitalised words (5-char prefixes): names, mostly. */
private fun names(t: String): Set<String> =
    Regex("""\b\p{Lu}[\p{L}']{3,}""").findAll(t).map { it.value.lowercase().trim('\'').take(5) }.toSet()
private fun words(t: String): Set<String> = Regex("""[\p{L}']{4,}""").findAll(t.lowercase()).map { it.value.trim('\'').take(5) }.filter { it.length >= 4 && it !in STOP_WORDS }.toSet()

/**
 * Keeps a citation only when the cited line shares a word (name, place, topic) with the sentence it
 * ends: models sometimes cite lines that don't say what they claim. Without the lines' text (older
 * chats) everything is kept.
 */
/** Models write tags their own way: 【#12】, ［#12］, [ #12 ], (#12). Make them all [#12]. */
internal fun normalizeCitations(text: String): String =
    ODD_CITATION.replace(text) { m -> "[" + m.groupValues[1].trim().replace(Regex("[，、]"), ",") + "]" }

private val ODD_CITATION = Regex("""[【［(〔]\s*(#\s*\d+(?:\s*[,;，、]\s*#?\s*\d+)*)\s*[】］)〕]""")

internal fun verifyCitations(answer: String, lines: Map<Long, String>): String {
    if (lines.isEmpty()) return answer
    // "[#1], [#2] [#3]" is one group of citations: judge it as one
    val text = GROUP.replace(answer) { g -> "[" + CITATION.findAll(g.value).flatMap { Regex("""\d+""").findAll(it.value).map { d -> "#" + d.value } }.joinToString(",") + "]" }
    val sb = StringBuilder()
    var at = 0
    for (m in CITATION.findAll(text)) {
        sb.append(text, at, m.range.first)
        val before = text.substring(0, m.range.first).trimEnd()
        val sentenceStart = maxOf(before.lastIndexOfAny(charArrayOf('.', '!', '?', '\n')).let { if (it == before.length - 1) before.dropLast(1).lastIndexOfAny(charArrayOf('.', '!', '?', '\n')) else it }, 0)
        val sentence = CITATION.replace(before.substring(sentenceStart), " ")
        val claim = words(sentence)
        val claimNames = names(sentence)
        val tags = Regex("""\d+""").findAll(m.value).mapNotNull { it.value.toLongOrNull() }.distinct().toList()
        // A citation dump (a dozen tags after one sentence) usually means "lines where these names
        // appear": there a shared name alone proves nothing, the line must share a content word.
        val namesCount = tags.size <= 3
        val keep = tags.filter { seq ->
            val line = lines[seq] ?: return@filter tags.size <= 3 // unknown text: leave it to the sources check
            if (claim.isEmpty()) return@filter true
            val shared = words(line).filter { it in claim }
            if (namesCount) shared.isNotEmpty() else { val n = names(line); shared.any { it !in n && it !in claimNames } }
        }.take(3)
        if (keep.isNotEmpty()) sb.append(keep.joinToString("") { "[#$it]" }) else sb.append(UNSUPPORTED)
        at = m.range.last + 1
    }
    sb.append(text.substring(at))
    return sb.toString()
}

/** Cited lines that exist in the answer's sources, in order of first citation (footnote numbers). */
private fun citedOrder(text: String, sources: Map<Long, String>): List<Long> =
    CITATION.findAll(text).flatMap { m -> Regex("""\d+""").findAll(m.value).mapNotNull { it.value.toLongOrNull() } }.filter { it in sources }.distinct().toList()

/** The scenes an answer cites, numbered like its footnotes; each opens the line in the timeline. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceList(cited: List<Long>, sources: Map<Long, String>, onOpen: (Long) -> Unit) {
    val s = Story.colors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Sources in the timeline", style = MaterialTheme.typography.labelMedium, color = s.faint)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            cited.take(12).forEachIndexed { i, seq ->
                Row(
                    Modifier.height(32.dp).clip(RoundedCornerShape(16.dp)).background(s.surface).border(1.dp, s.line, RoundedCornerShape(16.dp))
                        .clickable { onOpen(seq) }.padding(start = 4.dp, end = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(Modifier.size(22.dp).clip(RoundedCornerShape(11.dp)).background(s.accentFill), contentAlignment = Alignment.Center) {
                        Text("${i + 1}", style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp), color = s.onAccentFill)
                    }
                    Text(sources[seq].orEmpty(), style = MaterialTheme.typography.labelMedium, color = s.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, "Open in timeline", Modifier.size(13.dp), tint = s.accentText)
                }
            }
            if (cited.size > 12) Text("+${cited.size - 12} more", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium, color = s.faint)
        }
    }
}

/** Light Markdown for answers: headings, **bold**, *italic*, `code`, bullets; citations become numbered links. */
private fun markdown(
    src: String, accent: androidx.compose.ui.graphics.Color, cited: List<Long> = emptyList(),
    tint: androidx.compose.ui.graphics.Color = accent, onSource: (Long) -> Unit = {},
): AnnotatedString = buildAnnotatedString {
    val lines = src.trimEnd().lines()
    lines.forEachIndexed { i, raw ->
        var line = raw
        val heading = Regex("""^#{1,4}\s+""").find(line)
        when {
            heading != null -> { withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = accent)) { inline(line.substring(heading.value.length), cited, accent, tint, onSource) } }
            Regex("""^\s*[-*•]\s+""").containsMatchIn(line) -> {
                val indent = line.takeWhile { it == ' ' }.length / 2
                append("  ".repeat(indent) + "•  "); inline(line.replaceFirst(Regex("""^\s*[-*•]\s+"""), ""), cited, accent, tint, onSource)
            }
            else -> inline(line, cited, accent, tint, onSource)
        }
        if (i < lines.lastIndex) append('\n')
    }
}

private fun AnnotatedString.Builder.inline(
    text: String, cited: List<Long>, accent: androidx.compose.ui.graphics.Color, tint: androidx.compose.ui.graphics.Color, onSource: (Long) -> Unit,
) {
    val rx = Regex("""(\[\s*#\s*\d+(?:\s*[,;]\s*#?\s*\d+)*\s*\])|\*\*(.+?)\*\*|__(.+?)__|\*(.+?)\*|`([^`]+)`""")
    var at = 0
    for (m in rx.findAll(text)) {
        append(text.substring(at, m.range.first).let { if (m.groupValues[1].isNotEmpty()) it.trimEnd() else it })
        when {
            m.groupValues[1].isNotEmpty() -> {
                // a citation: one small numbered link per cited line; unknown tags are dropped
                // at most three links per citation (some models dump every tag they were given)
                for (seq in Regex("""\d+""").findAll(m.value).mapNotNull { it.value.toLongOrNull() }.distinct().filter { it in cited }.take(3)) {
                    val n = cited.indexOf(seq)
                    if (n < 0) continue
                    append("\u2009")
                    withLink(androidx.compose.ui.text.LinkAnnotation.Clickable(
                        "src$seq",
                        androidx.compose.ui.text.TextLinkStyles(SpanStyle(color = accent, background = tint, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)),
                    ) { onSource(seq) }) { append("\u00A0${n + 1}\u00A0") }
                }
            }
            m.groupValues[2].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { inline(m.groupValues[2], cited, accent, tint, onSource) }
            m.groupValues[3].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(m.groupValues[3]) }
            m.groupValues[4].isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(m.groupValues[4]) }
            else -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(m.groupValues[5]) }
        }
        at = m.range.last + 1
    }
    append(text.substring(at))
}

/** The active model under the title; tap to switch between saved connections. */
@Composable
private fun ModelSwitcher(app: StoryApp) {
    val s = Story.colors
    val cfg by app.prefs.ai.collectAsState()
    var open by remember { mutableStateOf(false) }
    Box {
        Text(
            cfg.active?.let { "${it.name} · ${it.model}" + if (cfg.endpoints.size > 1) "  ▾" else "" } ?: "No model connected",
            Modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled = cfg.endpoints.size > 1) { open = true },
            style = MaterialTheme.typography.labelSmall, color = s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        androidx.compose.material3.DropdownMenu(open, { open = false }, containerColor = s.surface) {
            for (ep in cfg.endpoints) androidx.compose.material3.DropdownMenuItem(
                { Column { Text(ep.name); Text(ep.model, style = MaterialTheme.typography.labelSmall, color = s.faint) } },
                onClick = { app.prefs.setAi(cfg.copy(activeId = ep.id)); open = false },
                trailingIcon = { if (cfg.active?.id == ep.id) Icon(Icons.Outlined.Check, null, tint = s.accentText) },
            )
        }
    }
}

/** Saved conversations of this game, newest first. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun HistorySheet(app: StoryApp, gameId: Long, current: String, onDismiss: () -> Unit, onOpen: (String) -> Unit) {
    val s = Story.colors
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<com.storyanalyser.ai.ChatSummary>?>(null) }
    LaunchedEffect(app.ai.historyVersion) { items = app.ai.history(gameId) }
    StorySheet(onDismiss, androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SheetTitle("Chat history", "Saved on this phone")
        val list = items
        when {
            list == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = s.accent) }
            list.isEmpty() -> Text("No saved chats for this game yet.", Modifier.padding(horizontal = 20.dp, vertical = 24.dp), color = s.faint)
            else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 560.dp)) {
                items(list, key = { it.id }) { c ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).then(if (c.id == current) Modifier.background(s.accentTint.copy(alpha = 0.5f)) else Modifier)
                            .clickable { onOpen(c.id) }.padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(c.title.ifBlank { "Untitled chat" }, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                android.text.format.DateUtils.getRelativeTimeSpanString(c.updatedAt).toString() + " · ${c.messages} messages" + if (c.id == current) " · open" else "",
                                style = MaterialTheme.typography.labelMedium, color = s.faint,
                            )
                        }
                        Box(Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable { scope.launch { app.ai.delete(gameId, c.id) } }, contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.DeleteOutline, "Delete chat", tint = s.muted)
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}
