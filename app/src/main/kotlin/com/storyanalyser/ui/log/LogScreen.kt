package com.storyanalyser.ui.log

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.storyanalyser.StoryApp
import com.storyanalyser.core.io.Problems
import com.storyanalyser.data.Problem
import com.storyanalyser.data.ProblemLog
import com.storyanalyser.data.db.GameEntity
import com.storyanalyser.ui.Dest
import com.storyanalyser.ui.LocalSnacks
import com.storyanalyser.ui.Navigator
import com.storyanalyser.ui.components.AccentButton
import com.storyanalyser.ui.components.BarIcon
import com.storyanalyser.ui.components.EmptyState
import com.storyanalyser.ui.components.QuietButton
import com.storyanalyser.ui.components.SelectChip
import com.storyanalyser.ui.components.StoryTopBar
import com.storyanalyser.ui.components.TitleText
import com.storyanalyser.ui.theme.Story
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val COPY_MAX = 100_000

/** Whether the log has failures the user hasn't looked at yet. */
@Composable
fun unseenProblems(app: StoryApp, gameId: Long?): Boolean {
    val v by app.problems.version.collectAsState()
    return produceState(false, v, gameId) {
        value = withContext(Dispatchers.IO) { listOfNotNull(gameId, ProblemLog.APP).any { app.problems.faults(it) > seen(app).getInt("seen$it", 0) } }
    }.value
}
private fun seen(app: StoryApp) = app.getSharedPreferences("log", Context.MODE_PRIVATE)

/** What the app could not read, parse or show, with the reason of each, to look at or to send. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LogScreen(app: StoryApp, gameId: Long?, nav: Navigator) {
    val s = Story.colors
    val context = LocalContext.current
    val snacks = LocalSnacks.current
    val scope = rememberCoroutineScope()
    val version by app.problems.version.collectAsState()
    var game by remember(gameId) { mutableStateOf<GameEntity?>(null) }
    var kind by remember { mutableStateOf<Problems.Kind?>(null) }
    val open = remember { mutableStateMapOf<String, Boolean>() }
    val all by produceState<List<Pair<Long, Problem>>?>(null, version, gameId) {
        value = withContext(Dispatchers.IO) {
            game = gameId?.let { app.db.scanDao().game(it) }
            listOfNotNull(gameId, ProblemLog.APP).flatMap { id -> app.problems.list(id).map { id to it } }
        }
    }
    LaunchedEffect(all) {
        if (all != null) withContext(Dispatchers.IO) { seen(app).edit().apply { listOfNotNull(gameId, ProblemLog.APP).forEach { putInt("seen$it", app.problems.faults(it)) } }.apply() }
    }
    suspend fun text() = withContext(Dispatchers.IO) { app.problems.text(app.watch.facts(gameId), gameId) }

    Column(Modifier.fillMaxSize()) {
        StoryTopBar(
            title = { TitleText("Log") },
            leading = { BarIcon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", { nav.back() }) },
            actions = {
                if (!all.isNullOrEmpty()) BarIcon(Icons.Outlined.Delete, "Clear the log", { scope.launch(Dispatchers.IO) { listOfNotNull(gameId, ProblemLog.APP).forEach { app.problems.clear(it) } } })
            },
        )
        val list = all.orEmpty()
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item(key = "head") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        (game?.displayName?.let { "$it: what" } ?: "What") + " couldn't be read, parsed or shown, and why. If something looks wrong, send this log. It holds file names and short pieces of the game's scripts, never your API keys.",
                        style = MaterialTheme.typography.bodyMedium, color = s.muted,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SelectChip("All ${list.size}", kind == null, { kind = null })
                        Problems.Kind.entries.forEach { k -> val n = list.count { it.second.kind == k }; if (n > 0) SelectChip("${ProblemLog.title(k)} $n", kind == k, { kind = if (kind == k) null else k }) }
                    }
                }
            }
            if (all != null && list.none { it.second.kind != Problems.Kind.NOTE }) item(key = "fine") {
                EmptyState(Icons.Outlined.CheckCircle, "No failures recorded", if (game != null) "This log starts with this version of the app. To check a game you added before, read all its files again." else "Failures will be listed here.")
            }
            val shown = list.filter { kind == null || it.second.kind == kind }.sortedWith(compareBy({ it.second.kind }, { it.first == ProblemLog.APP }, { it.second.area }, { it.second.file ?: "" }))
            items(shown, key = { (id, p) -> "$id|${p.area}|${p.file}|${p.reason}" }) { (id, p) ->
                val key = "$id|${p.area}|${p.file}|${p.reason}"
                Entry(p, open[key] == true) { open[key] = open[key] != true }
            }
            if (game != null) item(key = "again") {
                QuietButton("Read all files again", {
                    val g = game!!
                    if (app.scans.state.value?.running == true) snacks.show("Another scan is running")
                    else scope.launch { app.scanner.forgetFiles(g.id); app.scans.start(StoryApp.sourceOf(g)); nav.top(Dest.Home) }
                }, Modifier.fillMaxWidth(), icon = Icons.Outlined.Refresh, height = 48.dp)
            }
        }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuietButton("Copy", {
                scope.launch {
                    val t = text()
                    val cut = if (t.length > COPY_MAX) t.take(COPY_MAX) + "\n…cut here; use Send for the whole log" else t
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Story Analyser log", cut))
                    snacks.show("Copied")
                }
            }, icon = Icons.Outlined.ContentCopy, height = 48.dp)
            AccentButton("Send as a file", {
                scope.launch {
                    try {
                        val f = withContext(Dispatchers.IO) { File(File(context.cacheDir, "exports").apply { mkdirs() }, "story-analyser-log.txt") }
                        val t = text(); withContext(Dispatchers.IO) { f.writeText(t) }
                        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), f.name))
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { snacks.show("Couldn't send: ${e.message}. Try Copy.") }
                }
            }, Modifier.weight(1f), icon = Icons.Outlined.Share, height = 48.dp)
        }
    }
}

@Composable
private fun Entry(p: Problem, open: Boolean, onClick: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(s.surface).border(1.dp, s.line, RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.padding(top = 6.dp).size(8.dp).clip(CircleShape).background(when (p.kind) { Problems.Kind.UNREAD -> Color(0xFFE0605A); Problems.Kind.PARTLY -> Color(0xFFE0A84A); Problems.Kind.NOTE -> s.faint }))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(p.area + if (p.count > 1) " · ${p.count} times" else "", style = MaterialTheme.typography.labelMedium, color = s.faint)
            p.file?.let { Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = if (open) 6 else 2, overflow = TextOverflow.MiddleEllipsis.takeIf { !open } ?: TextOverflow.Ellipsis) }
            Text(p.reason, style = MaterialTheme.typography.bodySmall, color = s.muted, maxLines = if (open) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
            if (open) p.detail?.let { Text(it, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = s.faint) }
            else if (p.detail != null) Text("Details", style = MaterialTheme.typography.labelMedium, color = s.accentText)
        }
    }
}
