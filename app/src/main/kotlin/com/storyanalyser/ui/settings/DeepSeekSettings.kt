package com.storyanalyser.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.storyanalyser.data.ai.AiEndpoint
import com.storyanalyser.data.ai.DeepSeek
import com.storyanalyser.ui.components.AccentButton
import com.storyanalyser.ui.theme.Story
import java.text.DateFormat
import java.util.Date

@Composable
internal fun DeepSeekSetup(ep: AiEndpoint, loading: Boolean, change: (AiEndpoint) -> Unit, pair: (String) -> Unit) {
    val s = Story.colors
    var manual by remember { mutableStateOf(false) }
    var code by remember(ep.apiKey) { mutableStateOf("") }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("1. Run sign-in.cmd for Google, close that window, then run start.cmd on your PC.", color = s.text)
        Text("2. For USB run connect-android.cmd. For Wi-Fi tap the Termux bridge shortcut.", color = s.text)
        Text("3. Enter the one-time code from the launcher. It expires after two minutes.", color = s.text)
        if (manual) {
            Field("Bridge key from show-key.cmd", ep.apiKey, secret = true, pad = false) { change(ep.copy(apiKey = it.trim())) }
        } else if (ep.configured) {
            Text("Bridge key saved · " + ep.baseUrl, color = s.accentText)
            TextButton(onClick = { change(ep.copy(apiKey = "")) }) { Text("Pair again") }
        } else {
            Field("8-digit pairing code", code, keyboard = KeyboardType.Number, pad = false) { v ->
                if (!loading) code = v.filter { it in '0'..'9' }.take(8)
            }
            AccentButton("Pair with PC", { pair(code) }, Modifier.fillMaxWidth(), enabled = !loading && code.length == 8, height = 44.dp)
        }
        TextButton(onClick = { manual = !manual }, enabled = !loading) {
            Text(if (manual) "Close manual setup" else "Use a bridge key instead", color = s.accentText)
        }
        Text("One request runs at a time. Other readers pause while this connection is selected. Test chat sends a short sample without your story.",
            style = MaterialTheme.typography.bodySmall, color = s.faint)
    }
}

@Composable
internal fun DeepSeekArchive(ep: AiEndpoint, close: () -> Unit) {
    val s = Story.colors
    val clipboard = LocalClipboardManager.current
    var id by remember { mutableStateOf<String?>(null) }
    var entries by remember { mutableStateOf<List<DeepSeek.Record>>(emptyList()) }
    var item by remember { mutableStateOf<DeepSeek.Record?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var copied by remember(id,revision) { mutableStateOf(false) }
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT) }
    val back: () -> Unit = { if (id == null) close() else id = null }
    LaunchedEffect(ep,id,revision) {
        val pick = id
        loading = true
        error = null
        if (pick != item?.id) item = null
        try {
            if (pick == null) entries = DeepSeek.list(ep) else item = DeepSeek.read(ep,pick)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Could not open replies." }
        finally { loading = false }
    }
    Dialog(back, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BackHandler(id != null) { id = null }
        Column(Modifier.fillMaxSize().background(s.bg).systemBarsPadding().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = back) { Text(if (id == null) "Close" else "Back",color = s.accentText) }
                Text(if (id == null) "Saved replies" else "Saved reply", Modifier.weight(1f), color = s.text, style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { revision++ }, enabled = !loading) { Text("Refresh",color = s.accentText) }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = s.accent)
            error?.let { Text(it,color = s.danger) }
            if (id == null) LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Text("Latest 50 replies across projects and tests · " + "PC bridge",
                        Modifier.padding(vertical = 14.dp), color = s.faint, style = MaterialTheme.typography.bodySmall)
                    if (entries.isEmpty() && !loading && error == null) Text("No replies saved yet.",color = s.text)
                }
                items(entries, key = { it.id }) { r ->
                    Column(Modifier.fillMaxWidth().clickable { id = r.id }.padding(vertical = 14.dp)) {
                        Text(format.format(Date(r.time)),color = s.text)
                        Text(r.state.replaceFirstChar { it.uppercase() } + " · ${r.bytes} bytes · " + r.id.takeLast(8),
                            style = MaterialTheme.typography.labelMedium, color = s.accentText)
                    }
                    HorizontalDivider(color = s.line)
                }
            } else item?.takeIf { it.id == id }?.let { r ->
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
                    Text(DeepSeek.description(r.state,r.text.isNotEmpty()), color = s.accentText)
                    if (r.text.isNotEmpty()) {
                        TextButton(onClick = { clipboard.setText(AnnotatedString(r.text)); copied = true }) {
                            Text(if (copied) "Copied" else "Copy original",color = s.accentText)
                        }
                        SelectionContainer { Text(r.text,color = s.text) }
                    }
                }
            }
        }
    }
}
