package com.storyanalyser.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Close
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.storyanalyser.StoryApp
import com.storyanalyser.data.ai.AiClient
import com.storyanalyser.data.ai.AiConfig
import com.storyanalyser.data.ai.AiEndpoint
import com.storyanalyser.data.ai.AiProvider
import com.storyanalyser.data.ai.ChatMessage
import com.storyanalyser.ui.components.AccentButton
import com.storyanalyser.ui.components.QuietButton
import com.storyanalyser.ui.components.RadioDot
import com.storyanalyser.ui.components.SelectChip
import com.storyanalyser.ui.components.SheetTitle
import com.storyanalyser.ui.components.StorySheet
import com.storyanalyser.ui.components.SwitchRow
import com.storyanalyser.ui.components.TextLinkButton
import com.storyanalyser.ui.theme.Story
import kotlinx.coroutines.launch

/** Settings › AI: the master switch, model connections, and how much of the game to send. */
@Composable
fun AiSettingsSection(app: StoryApp) {
    val s = Story.colors
    val cfg by app.prefs.ai.collectAsState()
    var editing by remember { mutableStateOf<AiEndpoint?>(null) }
    SwitchRow(
        "AI features",
        "Chat about the story, characters and scenes, and get relationship suggestions for the tree, using a model you connect. Off hides every AI feature.",
        cfg.enabled, { app.prefs.setAi(cfg.copy(enabled = !cfg.enabled)) },
    )
    if (!cfg.enabled) return
    if (cfg.endpoints.isEmpty()) {
        Text(
            "No model connected yet. LM Studio or Ollama on your computer keeps everything on your network; Groq, OpenAI, OpenRouter and Gemini need an API key.",
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = s.faint,
        )
    }
    for (ep in cfg.endpoints) {
        val active = cfg.active?.id == ep.id
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { app.prefs.setAi(cfg.copy(activeId = ep.id)) }.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            RadioDot(active)
            Column(Modifier.weight(1f)) {
                Text(ep.name.ifBlank { ep.provider.label }, style = MaterialTheme.typography.bodyLarge)
                Text(
                    listOfNotNull(ep.provider.label, ep.model.ifBlank { "no model chosen" }, "${ep.keys.size} keys".takeIf { ep.keys.size > 1 }, ep.baseUrl).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = if (ep.model.isBlank()) s.danger else s.faint, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(20.dp)).clickable { editing = ep }, contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Edit, "Edit ${ep.name}", tint = s.muted)
            }
        }
    }
    cfg.active?.takeIf { it.deepSeekWeb }?.let { ep ->
        var show by remember(ep) { mutableStateOf(false) }
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text("Replies are saved by the desktop bridge.",
                style = MaterialTheme.typography.bodySmall, color = s.faint)
            TextLinkButton("Saved replies", { show = true })
        }
        if (show) DeepSeekArchive(ep) { show = false }
    }
    Row(Modifier.padding(horizontal = 8.dp)) {
        TextLinkButton("Add a model connection", {
            editing = AiEndpoint("ep" + System.currentTimeMillis(), AiProvider.LM_STUDIO, "LM Studio", AiProvider.LM_STUDIO.defaultUrl)
        }, icon = Icons.Outlined.Add)
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Game context sent with each question", style = MaterialTheme.typography.bodyLarge)
        Text("More context gives better answers but needs a model with a bigger context window (and costs more on paid services).", style = MaterialTheme.typography.bodySmall, color = s.faint)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, n) in listOf("Small · 4k tokens" to 12_000, "Medium · 8k" to 24_000, "Large · 16k" to 60_000, "Huge · 32k" to 120_000, "Max · 128k" to 480_000)) {
                SelectChip(label, cfg.contextChars == n, { app.prefs.setAi(cfg.copy(contextChars = n)) })
            }
        }
    }
    // answer length
    if (cfg.active?.deepSeekWeb != true) Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Longest answer (max output tokens)", style = MaterialTheme.typography.bodyLarge)
        Text(
            "Thinking models spend part of this on thinking. If answers stop half-way, raise it; services cap it at their own limit.",
            style = MaterialTheme.typography.bodySmall, color = s.faint,
        )
        val presets = listOf(1024, 2048, 4096, 8192, 16_384, 32_768)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (n in presets) SelectChip(if (n >= 1024) "${n / 1024}k" else "$n", cfg.maxTokens == n, { app.prefs.setAi(cfg.copy(maxTokens = n)) })
        }
        var typed by remember(cfg.maxTokens) { mutableStateOf(cfg.maxTokens.toString()) }
        OutlinedTextField(
            typed,
            { v ->
                typed = v.filter { it.isDigit() }.take(6)
                typed.toIntOrNull()?.takeIf { it in AiConfig.MIN_TOKENS..AiConfig.MAX_TOKENS }?.let { app.prefs.setAi(cfg.copy(maxTokens = it)) }
            },
            Modifier.fillMaxWidth(), label = { Text("Tokens") }, singleLine = true,
            isError = typed.toIntOrNull()?.let { it !in AiConfig.MIN_TOKENS..AiConfig.MAX_TOKENS } ?: true,
            supportingText = { Text("${AiConfig.MIN_TOKENS}–${AiConfig.MAX_TOKENS}") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
    }
    // system prompt
    var editingPrompt by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { editingPrompt = true }.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text("System prompt", style = MaterialTheme.typography.bodyLarge)
            Text(
                (if (cfg.systemPrompt == null) "Built-in · " else "Your own · ") + (cfg.systemPrompt ?: com.storyanalyser.data.ai.StoryContext.DEFAULT_PROMPT),
                style = MaterialTheme.typography.bodySmall, color = s.faint, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Icons.Outlined.Edit, "Edit the system prompt", tint = s.muted)
    }
    editing?.let { ep -> EndpointSheet(app, cfg, ep) { editing = null } }
    if (editingPrompt) PromptSheet(app, cfg) { editingPrompt = false }
}

/** The system prompt sent before the game material, in full; editable, with a way back to the built-in one. */
@Composable
private fun PromptSheet(app: StoryApp, cfg: AiConfig, onDone: () -> Unit) {
    val s = Story.colors
    val default = com.storyanalyser.data.ai.StoryContext.DEFAULT_PROMPT
    var text by remember { mutableStateOf(cfg.systemPrompt ?: default) }
    androidx.compose.ui.window.Dialog(onDone, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(s.bg).systemBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(24.dp)).clickable(onClick = onDone), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Close, "Close", tint = s.text)
                }
                Text("System prompt", Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleLarge)
                AccentButton("Save", {
                    val t = text.trim()
                    app.prefs.setAi(cfg.copy(systemPrompt = t.takeIf { it.isNotEmpty() && it != default.trim() }))
                    onDone()
                }, height = 40.dp)
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Sent first with every question. {game} and {engine} are filled in. After it come \"# GAME MATERIAL\" (overview, characters, relationships, the lines that match the question, each tagged [#number]) and your chat. " +
                        "Keep the SOURCES part if you want clickable sources in answers.",
                    style = MaterialTheme.typography.bodySmall, color = s.faint,
                )
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 320.dp), textStyle = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuietButton("Reset to built-in", { text = default }, icon = Icons.Outlined.Refresh, height = 40.dp)
                }
                Text("${text.length} characters · about ${text.length / 4} tokens", style = MaterialTheme.typography.bodySmall, color = s.faint)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EndpointSheet(app: StoryApp, cfg: AiConfig, original: AiEndpoint, onDone: () -> Unit) {
    val s = Story.colors
    val scope = rememberCoroutineScope()
    val isNew = cfg.endpoints.none { it.id == original.id }
    var ep by remember { mutableStateOf(original) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var query by remember { mutableStateOf("") }
    var fastest by remember { mutableStateOf(original.speeds.isNotEmpty()) }
    var showAll by remember { mutableStateOf(false) }
    var measuring by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var measured by remember { mutableStateOf(0) }
    var toMeasure by remember { mutableStateOf(0) }
    var tested by remember { mutableStateOf<Map<String, Pair<Boolean, String>>>(emptyMap()) }

    fun loadModels(then: (() -> Unit)? = null) {
        loading = true; result = null
        scope.launch {
            runCatching { AiClient.models(ep) }
                .onSuccess { m ->
                    models = m
                    val chat = AiClient.chatModels(m)
                    if (ep.model.isBlank() && chat.isNotEmpty()) ep = ep.copy(model = chat.first())
                    result = true to "${chat.size} chat model${if (chat.size == 1) "" else "s"}" + if (m.size > chat.size) " (${m.size - chat.size} other models hidden)" else ""
                    then?.invoke()
                }
                .onFailure { result = false to (it.message ?: "Couldn't list models") }
            loading = false
        }
    }
    fun measure() {
        val list = AiClient.chatModels(models).take(40)
        if (list.isEmpty()) { loadModels { measure() }; return }
        measured = 0; toMeasure = list.size; fastest = true; result = null
        measuring = scope.launch {
            AiClient.measure(ep, list) { m, ms ->
                ep = ep.copy(speeds = ep.speeds + (m to ms)); measured++
            }
            val best = ep.speeds.filterValues { it >= 0 }.minByOrNull { it.value }
            result = true to (best?.let { "Fastest: ${it.key} (${fmt(it.value)})" } ?: "No model answered")
            measuring = null
        }
    }
    fun test() {
        loading = true; result = null
        scope.launch {
            val t0 = System.currentTimeMillis()
            val each = ep.perKey()
            if (each.size > 1) {
                // every key on its own, a few at a time
                tested = emptyMap()
                val gate = kotlinx.coroutines.sync.Semaphore(4)
                kotlinx.coroutines.coroutineScope {
                    for (e in each) launch {
                        gate.acquire()
                        val t = System.currentTimeMillis()
                        val r = try { runCatching { AiClient.complete(e, listOf(ChatMessage("user", "Reply with the single word: ready")), 0f, 2048) } } finally { gate.release() }
                        if (r.isSuccess) com.storyanalyser.data.ai.KeyRing.shared.worked(e)
                        tested = tested + (e.apiKey to r.fold({ true to "Works · ${fmt(System.currentTimeMillis() - t)}" }, { false to (it.message ?: "Failed") }))
                    }
                }
                val good = tested.values.count { it.first }
                result = (good > 0) to "$good of ${each.size} keys work"
                loading = false
                return@launch
            }
            runCatching { AiClient.complete(ep, listOf(ChatMessage("user", "Reply with the single word: ready")), 0f, 2048) }
                .onSuccess { a -> result = true to "Connected · ${ep.model} answered \"${a.take(40).trim()}\" in ${fmt(System.currentTimeMillis() - t0)}" }
                .onFailure { result = false to (it.message ?: "Failed") }
            loading = false
        }
    }
    LaunchedEffect(Unit) { if (!isNew && !ep.deepSeekWeb && ep.baseUrl.startsWith("http")) loadModels() }

    androidx.compose.ui.window.Dialog(onDone, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(s.bg).systemBarsPadding().imePadding()) {
            // fixed header: the list below scrolls on its own, nothing slides the screen away
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(24.dp)).clickable { measuring?.cancel(); onDone() }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Close, "Close", tint = s.text)
                }
                Text(if (isNew) "Connect a model" else "Edit connection", Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleLarge)
                AccentButton("Save", {
                    measuring?.cancel()
                    val done = ep.withKeys(ep.keys)
                    val list = if (isNew) cfg.endpoints + done else cfg.endpoints.map { if (it.id == ep.id) done else it }
                    app.prefs.setAi(cfg.copy(endpoints = list, activeId = if (isNew || cfg.activeId == null) ep.id else cfg.activeId))
                    onDone()
                }, enabled = ep.baseUrl.startsWith("http") && ep.configured && !loading, height = 40.dp)
            }
            val chatOnly = AiClient.chatModels(models)
            val base = if (showAll) models else chatOnly
            val shown = base.filter { query.isBlank() || it.contains(query.trim(), true) }.let { l ->
                if (fastest) l.sortedWith(compareBy({ ep.speeds[it]?.let { v -> if (v < 0) Long.MAX_VALUE - 1 else v } ?: Long.MAX_VALUE }, { it.lowercase() })) else l.sortedBy { it.lowercase() }
            }
            androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp)) {
                item(key = "service") {
                    Column {
                        Text("Service", Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge, color = s.muted)
                        FlowRow(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (p in AiProvider.entries) SelectChip(p.label, ep.provider == p, {
                                if (ep.provider != p && !loading && measuring == null) {
                                    ep = ep.copy(provider = p, name = if (ep.name.isBlank() || AiProvider.entries.any { it.label == ep.name }) p.label else ep.name,
                                        baseUrl = p.defaultUrl, apiKey = "", moreKeys = emptyList(), model = if (p == AiProvider.DEEPSEEK_WEB) "deepseek-web" else "", speeds = emptyMap(),
                                        // hosted catalogues are full of thinking models: answer directly by default
                                        reasoning = if (p == AiProvider.NVIDIA_NIM || p == AiProvider.OPENROUTER) "off" else ep.reasoning)
                                    models = emptyList(); result = null
                                }
                            })
                        }
                        Text(ep.provider.hint, Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = s.faint)
                        Field("Name", ep.name) { ep = ep.copy(name = it) }
                        if (ep.deepSeekWeb) DeepSeekSetup(ep, loading, { if (!loading) { ep = it; result = null } }) { code ->
                            val target = ep
                            loading = true
                            result = null
                            scope.launch {
                                try {
                                    val key = com.storyanalyser.data.ai.DeepSeek.pair(code)
                                    if (ep == target) { ep = target.copy(apiKey = key); result = true to "Paired. Test chat or tap Save." }
                                } catch (e: Exception) { result = false to (e.message ?: "Could not pair.") }
                                finally { loading = false }
                            }
                        } else {
                            Field("Server address", ep.baseUrl, keyboard = KeyboardType.Uri) { ep = ep.copy(baseUrl = it.trim()) }
                            KeyFields(ep, tested) { ep = it }
                            Text("Reasoning", Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp), style = MaterialTheme.typography.labelLarge, color = s.muted)
                            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for ((k, label) in listOf("auto" to "Auto", "off" to "Off · fastest", "low" to "Low", "full" to "Full")) SelectChip(label, ep.reasoning == k, { ep = ep.copy(reasoning = k) })
                            }
                            Text(
                                when (ep.reasoning) {
                                    "off" -> "Asks thinking models to answer directly. Much faster; best for chat."
                                    "low" -> "Short reasoning before answering."
                                    "full" -> "Let the model think as long as it wants (slow; can run out of room)."
                                    else -> "Model default; if it runs out of room while thinking, the app asks again with reasoning off."
                                },
                                Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall, color = s.faint,
                            )
                            Field("Model", ep.model) { ep = ep.copy(model = it.trim()) }
                            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                QuietButton("Load models", { loadModels() }, Modifier.weight(1f), icon = Icons.Outlined.Refresh, height = 44.dp)
                                if (measuring == null) QuietButton("Measure speed", { measure() }, Modifier.weight(1f), icon = Icons.Outlined.Speed, height = 44.dp)
                                else QuietButton("Stop ($measured/$toMeasure)", { measuring?.cancel(); measuring = null }, Modifier.weight(1f), icon = Icons.Outlined.Stop, height = 44.dp)
                            }
                        }
                        Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (loading || measuring != null) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = s.accent)
                            result?.let { (ok, msg) ->
                                Icon(if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline, null, Modifier.size(18.dp), tint = if (ok) s.accentText else s.danger)
                                Text(msg, style = MaterialTheme.typography.bodySmall, color = if (ok) s.text else s.danger)
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (ep.deepSeekWeb) AccentButton("Test chat", { test() }, Modifier.fillMaxWidth(), enabled = !loading && ep.configured, height = 44.dp)
                            else QuietButton(if (ep.keys.size > 1) "Test all ${ep.keys.size} keys" else "Test ${ep.model.substringAfterLast('/').take(24).ifBlank { "connection" }}", { test() }, Modifier.weight(1f), height = 44.dp)
                        }
                        if (!isNew) Row(Modifier.padding(horizontal = 8.dp)) {
                            TextLinkButton("Remove this connection", {
                                val list = cfg.endpoints.filter { it.id != ep.id }
                                app.prefs.setAi(cfg.copy(endpoints = list, activeId = if (cfg.activeId == ep.id) list.firstOrNull()?.id else cfg.activeId))
                                onDone()
                            })
                        }
                    }
                }
                if (models.isNotEmpty()) {
                    // sticky: search and sort stay on top while the model list scrolls
                    stickyHeader(key = "modelsHeader") {
                        Column(Modifier.fillMaxWidth().background(s.bg).padding(top = 10.dp, bottom = 6.dp)) {
                            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Models", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                SelectChip("A–Z", !fastest, { fastest = false })
                                Spacer(Modifier.width(6.dp))
                                SelectChip("Fastest first", fastest, { fastest = true; if (ep.speeds.isEmpty() && measuring == null) measure() })
                            }
                            com.storyanalyser.ui.timeline.SearchField(query, { query = it }, "Search ${base.size} models", Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp))
                            if (models.size > chatOnly.size) Text(
                                if (showAll) "Showing all models · hide embeddings, guards and other non-chat models" else "Show all ${models.size} models (embeddings, guards…)",
                                Modifier.padding(horizontal = 20.dp).clip(RoundedCornerShape(6.dp)).clickable { showAll = !showAll }.padding(vertical = 4.dp),
                                style = MaterialTheme.typography.labelMedium, color = s.accentText,
                            )
                        }
                    }
                    items(shown, key = { "m:$it" }) { m ->
                        val sel = ep.model == m
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp).then(if (sel) Modifier.background(s.accentTint) else Modifier)
                                .clickable { ep = ep.copy(model = m) }.padding(horizontal = 20.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioDot(sel)
                            Column(Modifier.weight(1f)) {
                                Text(m.substringAfterLast('/'), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if ('/' in m) Text(m.substringBeforeLast('/'), style = MaterialTheme.typography.labelSmall, color = s.faint, maxLines = 1)
                            }
                            SpeedBadge(ep.speeds[m])
                        }
                    }
                }
            }
        }
    }
}

/** One field per API key. Several keys pasted at once (one per line, or with commas) get a field each. */
@Composable
internal fun KeyFields(ep: AiEndpoint, tested: Map<String, Pair<Boolean, String>>, onChange: (AiEndpoint) -> Unit) {
    val s = Story.colors
    val keys = listOf(ep.apiKey) + ep.moreKeys
    val several = keys.size > 1
    keys.forEachIndexed { i, k ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                Field(if (several) "API key ${i + 1}" else if (ep.provider.needsKey) "API key" else "API key (optional)", k, secret = true) { v ->
                    val new = v.split(Regex("[\\s,;]+")).filter { it.isNotEmpty() }.ifEmpty { listOf("") }
                    onChange(ep.withKeys(keys.take(i) + new + keys.drop(i + 1)))
                }
            }
            if (several) Box(Modifier.padding(end = 8.dp).size(48.dp).clip(RoundedCornerShape(24.dp)).clickable { onChange(ep.withKeys(keys.filterIndexed { n, _ -> n != i })) }, contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Close, "Remove key ${i + 1}", tint = s.muted)
            }
        }
        if (several && k.isNotBlank()) {
            val test = tested[k.trim()]
            val (ok, text) = if (keys.indexOf(k) < i) false to "Same as key ${keys.indexOf(k) + 1}" else test ?: keyStatus(com.storyanalyser.data.ai.KeyRing.shared.status(ep.copy(apiKey = k), System.currentTimeMillis()), System.currentTimeMillis())
            Text("…${k.trim().takeLast(4)} · $text", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodySmall, color = if (ok) s.faint else s.danger, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
    if (ep.keys.isNotEmpty()) {
        if (keys.none { it.isBlank() }) Row(Modifier.padding(horizontal = 8.dp)) { TextLinkButton("Add another key", { onChange(ep.withKeys(keys + "")) }, icon = Icons.Outlined.Add) }
        if (several) Text("Requests are spread over the keys; one that reaches its limit rests while the others go on. " + ep.provider.keysHint, Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = s.faint)
    }
}

/** How a key is doing, as far as the app has seen since it was opened. */
internal fun keyStatus(st: com.storyanalyser.data.ai.KeyRing.Status, now: Long): Pair<Boolean, String> {
    val sent = if (st.sent == 0) "not used yet" else if (st.sent == 1) "1 request" else "${st.sent} requests"
    val rest = st.rest ?: return true to sent
    val left = (rest.until - now + 999) / 1000
    val wait = if (left < 90) "$left s" else if (left < 5400) "${left / 60} min" else "${(left + 1800) / 3600} h"
    return when (rest.why) {
        com.storyanalyser.data.ai.KeyRing.Why.BUSY -> true to "$sent · resting $wait"
        com.storyanalyser.data.ai.KeyRing.Why.DAY -> false to "$sent · used up · back in $wait"
        com.storyanalyser.data.ai.KeyRing.Why.REFUSED -> false to "$sent · not accepted: ${rest.message}"
    }
}

private fun fmt(ms: Long) = if (ms < 10_000) "%.1f s".format(ms / 1000.0) else "${ms / 1000} s"

@Composable
private fun SpeedBadge(ms: Long?) {
    val s = Story.colors
    if (ms == null) return
    val (text, color) = when {
        ms < 0 -> "unavailable" to s.danger
        ms < 2_000 -> fmt(ms) to androidx.compose.ui.graphics.Color(0xFF6FCF97)
        ms < 8_000 -> fmt(ms) to androidx.compose.ui.graphics.Color(0xFFF2C94C)
        else -> fmt(ms) to s.danger
    }
    Text(
        text, Modifier.clip(RoundedCornerShape(8.dp)).background(color.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 3.dp),
        style = MaterialTheme.typography.labelMedium, color = color,
    )
}

@Composable
internal fun Field(label: String, value: String, keyboard: KeyboardType = KeyboardType.Text, secret: Boolean = false, pad: Boolean = true, onChange: (String) -> Unit) {
    val s = Story.colors
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth().then(if (pad) Modifier.padding(horizontal = 20.dp, vertical = 4.dp) else Modifier),
        label = { Text(label) }, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboard, autoCorrectEnabled = false),
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = s.accent, unfocusedBorderColor = s.line, focusedContainerColor = s.surface, unfocusedContainerColor = s.surface, cursorColor = s.accent),
    )
}
