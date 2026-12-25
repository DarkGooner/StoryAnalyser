package com.storyanalyser.ui.story

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.storyanalyser.StoryApp
import com.storyanalyser.ai.StoryReading
import com.storyanalyser.data.reading.ModelPool
import com.storyanalyser.data.reading.StoryNotes
import com.storyanalyser.ui.Dest
import com.storyanalyser.ui.GameCtx
import com.storyanalyser.ui.KeptState
import com.storyanalyser.ui.LocalSnacks
import com.storyanalyser.ui.Navigator
import com.storyanalyser.ui.components.AccentButton
import com.storyanalyser.ui.components.Avatar
import com.storyanalyser.ui.components.BarIcon
import com.storyanalyser.ui.components.SelectChip
import com.storyanalyser.ui.components.StoryTopBar
import com.storyanalyser.ui.components.TitleText
import com.storyanalyser.ui.theme.Story
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The story as the AI read it: the whole in short, every part, and what is known about each person. */
@Composable
fun StoryScreen(app: StoryApp, ctx: GameCtx, nav: Navigator, openDrawer: () -> Unit) {
    val s = Story.colors
    val snacks = LocalSnacks.current
    val scope = rememberCoroutineScope()
    val notes = rememberNotes(app, ctx.id)
    val task = rememberReadingTask(app, ctx.id)
    var menu by remember { mutableStateOf(false) }
    var tab by KeptState.remember("story:tab:${ctx.id}") { 0 }
    val list = KeptState.remember("story:list:${ctx.id}:$tab") { LazyListState() }.value
    val open = KeptState.remember("story:open:${ctx.id}") { androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }.value

    Column(Modifier.fillMaxSize()) {
        StoryTopBar(
            title = { TitleText("Story") },
            leading = { BarIcon(Icons.Outlined.Menu, "Open navigation", openDrawer) },
            actions = {
                if (notes != null) Box {
                    BarIcon(Icons.Outlined.MoreVert, "More", { menu = true })
                    DropdownMenu(menu, { menu = false }, containerColor = s.surface) {
                        for ((slow, label) in listOf(false to "Read again · fast", true to "Read again · one by one"))
                            DropdownMenuItem({ Text(label) }, leadingIcon = { Icon(Icons.Outlined.Refresh, null) }, onClick = {
                                menu = false; app.prefs.setReadOneByOne(slow)
                                scope.launch { app.reading.forget(ctx.id); startReading(app, ctx, snacks) }
                            })
                        DropdownMenuItem({ Text("Your relationships and words") }, leadingIcon = { Icon(Icons.Outlined.Tune, null) }, onClick = { menu = false; nav.go(com.storyanalyser.ui.Dest.Setup) })
                        DropdownMenuItem({ Text("Delete the AI's notes") }, leadingIcon = { Icon(Icons.Outlined.Delete, null) }, onClick = {
                            menu = false; scope.launch { app.reading.forget(ctx.id); snacks.show("Notes deleted · your own edits are kept") }
                        })
                    }
                }
            },
        )
        ReadingCard(app, ctx, notes, task, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), nav = nav)
        val n = notes ?: return@Column
        if (n.partsDone == 0) return@Column
        Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectChip("Summary", tab == 0, { tab = 0 })
            SelectChip("Parts · ${n.parts.count { it.status == "read" }}", tab == 1, { tab = 1 })
            SelectChip("People · ${n.people.size}", tab == 2, { tab = 2 })
        }
        fun name(k: String) = if (k.startsWith("~")) k.drop(1) else ctx.name(k)
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (tab) {
                0 -> {
                    if (n.overview.isNotEmpty()) item("overview") { Panel { SelectionContainer { Text(n.overview, style = MaterialTheme.typography.bodyMedium, color = s.text.copy(alpha = 0.92f)) } } }
                    else item("soon") { Text("The summary of the whole story is written when every part has been read. So far:", style = MaterialTheme.typography.bodySmall, color = s.faint) }
                    if (n.overview.isEmpty()) items(n.parts.filter { it.summary.isNotEmpty() }, key = { "s${it.index}" }) { p -> Panel { PartHead(p); Text(p.summary, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium, color = s.text.copy(alpha = 0.9f)) } }
                    if (n.who.isNotEmpty()) item("whoHead") { Text("Who's who", style = MaterialTheme.typography.titleSmall, color = s.accentText, modifier = Modifier.padding(top = 8.dp)) }
                    items(n.who.entries.toList(), key = { "w" + it.key }) { (k, v) -> PersonRow(ctx, k, name(k), v) { if (!k.startsWith("~")) nav.go(Dest.Detail(k, name(k))) } }
                }
                1 -> items(n.parts, key = { "p${it.index}" }) { p ->
                    val key = "p${p.index}"; val on = open[key] == true
                    Panel(onClick = { open[key] = !on }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { PartHead(p) }
                            if (p.summary.isNotEmpty()) Icon(if (on) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (on) "Close" else "Open", tint = s.faint)
                        }
                        when {
                            p.status == "unread" -> Text("No model would read this part. It is tried again when you continue the reading. ${p.error}", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = s.muted)
                            p.summary.isEmpty() -> Text("Not read yet", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = s.faint)
                            else -> Text(p.summary, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium, color = s.text.copy(alpha = 0.9f), maxLines = if (on) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
                        }
                        AnimatedVisibility(on && p.summary.isNotEmpty()) {
                            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                n.events.filter { it.part == p.index }.forEach { e -> LineLink(e.text) { nav.go(Dest.Timeline(jumpSeq = e.seq)) } }
                                TextButton({ nav.go(Dest.Timeline(jumpSeq = p.from)) }) { Text("Read this part in the timeline", color = s.accentText) }
                            }
                        }
                    }
                }
                else -> items(n.people.entries.sortedByDescending { it.value.size }.toList(), key = { "k" + it.key }) { (k, facts) ->
                    val key = "k$k"; val on = open[key] == true
                    Panel(onClick = { open[key] = !on }) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Avatar(ctx.avatar(k.takeIf { !it.startsWith("~") } ?: "name:${name(k)}"), 40.dp)
                            Column(Modifier.weight(1f)) {
                                Text(name(k), style = MaterialTheme.typography.titleSmall)
                                Text(n.who[k]?.ifEmpty { null } ?: facts.firstOrNull()?.text ?: "", style = MaterialTheme.typography.bodySmall, color = s.muted, maxLines = if (on) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                            }
                            Text("${facts.size}", style = MaterialTheme.typography.labelMedium, color = s.faint)
                        }
                        AnimatedVisibility(on) {
                            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                facts.forEach { f -> if (f.seq != null) LineLink(f.text) { nav.go(Dest.Timeline(jumpSeq = f.seq)) } else Text("• ${f.text}", Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Loads the notes and reloads them whenever the reading saved something new. */
@Composable
fun rememberNotes(app: StoryApp, gameId: Long): StoryNotes? {
    val v by app.reading.version.collectAsState()
    var n by remember(gameId) { mutableStateOf<StoryNotes?>(null) }
    LaunchedEffect(gameId, v) { n = app.repository.storyNotes(gameId) }
    return n
}

@Composable
fun rememberReadingTask(app: StoryApp, gameId: Long): com.storyanalyser.ai.AiTask? {
    var t by remember(gameId) { mutableStateOf(app.reading.running(gameId)) }
    LaunchedEffect(gameId) { while (true) { t = app.reading.running(gameId); delay(500) } }
    return t
}

fun startReading(app: StoryApp, ctx: GameCtx, snacks: com.storyanalyser.ui.Snacks) {
    if (!app.reading.ready) snacks.show("Connect Freepi, OpenRouter or NVIDIA NIM in Settings › AI first")
    else if (!app.reading.start(ctx.game)) snacks.show("Already reading")
}

/** Fast or one by one: how a story is read the next time a reading starts. */
@Composable
fun ReadMode(app: StoryApp, modifier: Modifier = Modifier) {
    val slow by app.prefs.readOneByOne.collectAsState()
    Column(modifier) {
        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            SelectChip("Fast", !slow, { app.prefs.setReadOneByOne(false) })
            SelectChip("One by one", slow, { app.prefs.setReadOneByOne(true) })
        }
        Text(
            if (slow) "Each part is read knowing everything before it, then every relationship is checked again. Takes two to three times longer."
            else "Many parts are read at the same time and joined at the end. Recommended.",
            Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = Story.colors.faint,
        )
    }
}

/** Start / progress / continue, with a bar and the time spent. Shown on the Story and Character Tree screens. */
@Composable
fun ReadingCard(app: StoryApp, ctx: GameCtx, n: StoryNotes?, task: com.storyanalyser.ai.AiTask?, modifier: Modifier = Modifier, compact: Boolean = false, nav: Navigator? = null) {
    val s = Story.colors
    val snacks = LocalSnacks.current
    val v by app.reading.version.collectAsState()
    val problem = remember(v, task == null) { app.reading.problems[ctx.id] }
    // the clock runs on from the last save
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var savedAt by remember(n?.elapsedMs) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(task != null) { if (task != null) { savedAt = System.currentTimeMillis(); while (true) { now = System.currentTimeMillis(); delay(1000) } } }
    val elapsed = (n?.elapsedMs ?: 0) + if (task != null) (now - savedAt).coerceAtLeast(0) else 0
    when {
        task != null -> Panel(modifier) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(task.answer.status ?: "Starting", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                TextButton({ app.reading.stop(ctx.id) }) { Text("Stop", color = s.accentText) }
            }
            val total = n?.parts?.size ?: 0
            // reading is most of the work; the checks and the summary are the last tenth
            val f = when {
                n == null || total == 0 -> 0f
                else -> StoryReading.fraction(n)
            }
            LinearProgressIndicator({ f }, Modifier.fillMaxWidth().padding(vertical = 8.dp), color = s.accent, trackColor = s.line)
            Text("With " + app.reading.pool().readers.joinToString(", ") { ModelPool.short(it.model).removeSuffix(":free") }, Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.bodySmall, color = s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            problem?.let { Text(it, Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.bodySmall, color = s.accentText, maxLines = 4, overflow = TextOverflow.Ellipsis) }
            Row {
                Text("${StoryReading.clock(elapsed)} elapsed", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = s.muted)
                val left = n?.let { StoryReading.remaining(it, elapsed) }
                Text(if (left != null) "about ${StoryReading.duration(left)} left" else "${(f * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = s.muted)
            }
        }
        n == null || (n.partsDone == 0 && !n.complete) -> if (!compact) Panel(modifier) {
            Icon(Icons.Outlined.AutoStories, null, tint = s.accentText)
            Text("Read the whole story with AI", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
            Text(
                "The AI reads every line, keeps notes, and writes the summary and the character tree from what it understood. It runs in the background, and picks up where it stopped. The full text of the story is sent to: " +
                    app.reading.pool().readers.joinToString(", ") { ModelPool.short(it.model) }.ifEmpty { "no model yet (connect one in Settings › AI)" } + ".",
                Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = s.muted,
            )
            ReadMode(app, Modifier.padding(bottom = 10.dp))
            problem?.let { Text("Stopped: $it", Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodySmall, color = s.accentText) }
            AccentButton("Read the story", { if (nav != null) nav.go(com.storyanalyser.ui.Dest.Setup) else startReading(app, ctx, snacks) }, Modifier.fillMaxWidth(), height = 48.dp)
        }
        !n.complete || n.unread.isNotEmpty() -> Panel(modifier) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (n.complete) "${n.unread.size} part${if (n.unread.size == 1) "" else "s"} could not be read" else if (n.partsDone == n.parts.size) "Stopped while working out relationships" else "Stopped at part ${n.partsDone} of ${n.parts.size}", style = MaterialTheme.typography.labelLarge)
                    Text(problem ?: "${StoryReading.duration(n.elapsedMs)} so far · everything read is saved", style = MaterialTheme.typography.bodySmall, color = s.muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                TextButton({ startReading(app, ctx, snacks) }) { Text(if (n.complete) "Try again" else "Continue", color = s.accentText) }
            }
        }
        !compact -> Text("${n.parts.size} parts read ${if (n.sideBySide) "side by side" else "one by one"} in ${StoryReading.duration(n.elapsedMs)}", modifier, style = MaterialTheme.typography.bodySmall, color = s.faint)
    }
}

@Composable
private fun PartHead(p: StoryNotes.Part) {
    Column {
        Text("Part ${p.index + 1}", style = MaterialTheme.typography.labelSmall, color = Story.colors.accentText)
        if (p.title.isNotEmpty()) Text(p.title, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun PersonRow(ctx: GameCtx, key: String, name: String, who: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Avatar(ctx.avatar(key.takeIf { !it.startsWith("~") } ?: "name:$name"), 40.dp)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall)
            Text(who, style = MaterialTheme.typography.bodySmall, color = Story.colors.muted)
        }
    }
}

/** A statement that opens the line it rests on. */
@Composable
private fun LineLink(text: String, onClick: () -> Unit) {
    val s = Story.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(vertical = 6.dp, horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("›", color = s.accentText, style = MaterialTheme.typography.bodyMedium)
        Text(text, style = MaterialTheme.typography.bodySmall, color = s.text.copy(alpha = 0.9f))
    }
}

@Composable
private fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val s = Story.colors
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(s.surface).border(1.dp, s.line, RoundedCornerShape(14.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(14.dp),
        content = content,
    )
}
