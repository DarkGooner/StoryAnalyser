package com.storyanalyser.ui.settings

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import com.storyanalyser.StoryApp
import com.storyanalyser.ui.LocalSnacks
import com.storyanalyser.ui.components.BarIcon
import com.storyanalyser.ui.components.QuietButton
import com.storyanalyser.ui.components.StoryTopBar
import com.storyanalyser.ui.components.SwitchRow
import com.storyanalyser.ui.components.TitleText
import com.storyanalyser.ui.theme.Story
import com.storyanalyser.ui.theme.ThemeChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun SettingsScreen(app: StoryApp, openDrawer: () -> Unit, nav: com.storyanalyser.ui.Navigator? = null) {
    val s = Story.colors
    val snacks = LocalSnacks.current
    val scope = rememberCoroutineScope()
    val narration by app.prefs.narration.collectAsState()
    val allBranches by app.prefs.allBranchesDefault.collectAsState()
    val theme by app.prefs.theme.collectAsState()
    var cache by remember { mutableLongStateOf(-1L) }
    val games by remember { app.repository.games() }.collectAsState(initial = emptyList())
    LaunchedEffect(games.size) { cache = withContext(Dispatchers.IO) { app.cacheBytes() } }

    Column(Modifier.fillMaxSize()) {
        StoryTopBar(title = { TitleText("Settings") }, leading = { BarIcon(Icons.Outlined.Menu, "Open navigation", openDrawer) })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Header("Appearance")
            SwitchRow(
                "Material You colours",
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) "Use your wallpaper colours and follow the system light/dark setting" else "Needs Android 12 or newer",
                theme == ThemeChoice.MATERIAL_YOU,
                { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) app.prefs.setTheme(if (theme == ThemeChoice.MATERIAL_YOU) ThemeChoice.NOCTURNE else ThemeChoice.MATERIAL_YOU) },
            )
            Header("Timeline")
            SwitchRow("Show narration", "Italic lines with no speaker", narration, { app.prefs.setNarration(!narration) })
            SwitchRow("Show all branches by default", "Branches as tabs instead of a play-through", allBranches, { app.prefs.setAllBranchesDefault(!allBranches) })
            Header("Ren'Py games")
            val renpyLang by app.prefs.renpyLanguage.collectAsState()
            SwitchRow(
                "Read the game's translation",
                "When a game ships a translation in its game/tl folder, its lines, choices and names are read in that language instead of the original. After changing this, use Rescan changed files on the game.",
                renpyLang.isNotEmpty(), { app.prefs.setRenpyLanguage(if (renpyLang.isNotEmpty()) "" else "english") },
            )
            if (renpyLang.isNotEmpty()) {
                var langText by remember(renpyLang) { mutableStateOf(renpyLang) }
                androidx.compose.material3.OutlinedTextField(
                    value = langText,
                    onValueChange = { langText = it; if (it.isNotBlank()) app.prefs.setRenpyLanguage(it) },
                    label = { Text("Language") },
                    supportingText = { Text("The folder name under game/tl. \"english\" also finds en, en_US and similar.") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            Header("Book support")
            val books by app.prefs.books.collectAsState()
            val bookAi by app.prefs.bookAi.collectAsState()
            SwitchRow(
                "Open books",
                "EPUB, PDF and text files become stories: chapters as scenes, quotes as dialogue, with their pictures. Pick a book file with Open file.",
                books, { app.prefs.setBooks(!books) },
            )
            if (books) SwitchRow(
                "Check unsure speakers with AI",
                "Adds a button on the book's home to let your AI model decide the lines marked as guesses. Sends those passages to the model. Works well with NVIDIA NIM's nvidia/nemotron-3.5-super-vl-120b-a12b (fast and free).",
                bookAi, { app.prefs.setBookAi(!bookAi) },
            )
            Header("AI")
            val aiReadAuto by app.prefs.aiReadAuto.collectAsState()
            SwitchRow(
                "Read stories after analysing",
                "The AI reads the whole story in order and writes the summary and character tree. You can also start it from the Story screen. The full text of the story is sent to the models below.",
                aiReadAuto, { app.prefs.setAiReadAuto(!aiReadAuto) },
            )
            com.storyanalyser.ui.story.ReadMode(app, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            ReaderModels(app)
            AiSettingsSection(app)
            Header("Adult content")
            val adult by app.prefs.adult.collectAsState()
            var confirm by remember { mutableStateOf(false) }
            SwitchRow(
                "Adult scenes section",
                "The AI finds the sex scenes of a game or book and lists them by kind in the side menu, to read on their own. While this is on, it looks for them after reading a story; the text is sent to the models above.",
                adult, { if (adult) app.prefs.setAdult(false) else confirm = true },
            )
            if (confirm) androidx.compose.material3.AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text("Are you 18 or older?") },
                text = { Text("This section lists and shows sexually explicit scenes from your games and books. Turn it on only if you are an adult and want to see that content.") },
                confirmButton = { androidx.compose.material3.TextButton({ app.prefs.setAdult(true); confirm = false }) { Text("I'm 18+, turn on") } },
                dismissButton = { androidx.compose.material3.TextButton({ confirm = false }) { Text("Cancel") } },
                containerColor = s.surface,
            )
            Header("Storage")
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Parsed project cache", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (cache < 0) "Calculating…" else "%.1f MB across %d project%s".format(cache / 1_048_576.0, games.size, if (games.size == 1) "" else "s"),
                        style = MaterialTheme.typography.bodySmall, color = s.faint,
                    )
                }
                QuietButton("Clear", {
                    scope.launch {
                        val freed = cache
                        games.forEach { app.repository.delete(it.id); app.prefs.forgetGame(it.id); app.assets.forget(it.id) }
                        cache = withContext(Dispatchers.IO) { File(app.filesDir, "books").deleteRecursively(); File(app.filesDir, "points").deleteRecursively(); app.cacheBytes() }
                        snacks.show("Cache cleared · %.1f MB freed".format((freed - cache).coerceAtLeast(0) / 1_048_576.0))
                    }
                }, height = 40.dp)
            }
            var temp by remember { mutableStateOf(-1L) }
            LaunchedEffect(Unit) { temp = withContext(Dispatchers.IO) { app.tempBytes() } }
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Temporary files", style = MaterialTheme.typography.bodyLarge)
                    Text(if (temp < 0) "Calculating…" else "%.1f MB of videos, stills and exports. Your projects stay.".format(temp / 1_048_576.0), style = MaterialTheme.typography.bodySmall, color = s.faint)
                }
                QuietButton("Clear", { scope.launch { temp = withContext(Dispatchers.IO) { app.clearTemp(); app.tempBytes() } } }, height = 40.dp)
            }
            if (nav != null) Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Log", style = MaterialTheme.typography.bodyLarge)
                    Text("What couldn't be read or shown, and why. Send it when something is wrong.", style = MaterialTheme.typography.bodySmall, color = s.faint)
                }
                QuietButton("Open", { nav.go(com.storyanalyser.ui.Dest.Log(app.prefs.currentGame.value)) }, height = 40.dp)
            }
            Column(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("About", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Story Analyser · Parsers: Ren'Py 6–8 (.rpy, .rpyc, .rpa), RPG Maker XP, VX, VX Ace, MV, MZ; books: EPUB, PDF (PdfBox, Apache-2.0), text. " +
                        "Nothing leaves this device unless you turn on AI features and connect a model. Inter typeface: SIL Open Font License.",
                    style = MaterialTheme.typography.bodySmall, color = s.faint,
                )
            }
        }
    }
}

/** The order of models that read stories; empty goes back to the free ones the app suggests. */
@Composable
private fun ReaderModels(app: StoryApp) {
    val s = Story.colors
    val ai by app.prefs.ai.collectAsState()
    if (ai.active?.deepSeekWeb == true) {
        Text("DeepSeek Web handles story reading one request at a time. Other readers are paused.",
            Modifier.padding(16.dp), color = s.faint, style = MaterialTheme.typography.bodySmall)
        return
    }
    val custom by app.prefs.readerModels.collectAsState()
    var text by remember(custom) { mutableStateOf(custom.ifEmpty { com.storyanalyser.data.reading.ModelPool.format(com.storyanalyser.data.reading.ModelPool.DEFAULTS) }) }
    val using = remember(ai, custom) { com.storyanalyser.data.reading.ModelPool.of(ai, custom).readers }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        androidx.compose.material3.OutlinedTextField(
            value = text,
            onValueChange = { text = it; app.prefs.setReaderModels(if (com.storyanalyser.data.reading.ModelPool.parse(it) == com.storyanalyser.data.reading.ModelPool.DEFAULTS) "" else it) },
            label = { Text("Models that read stories, best first") },
            supportingText = { Text("One per line: service, a space, the model. A busy model hands over to the next. Names ending in :free cost nothing.") },
            textStyle = MaterialTheme.typography.bodySmall, minLines = 4, modifier = Modifier.fillMaxWidth(),
        )
        Text(
            if (using.isEmpty()) "Add a Freepi, OpenRouter or NVIDIA NIM connection below to use these."
            else "In use now: " + using.joinToString(" → ") { it.model.substringAfterLast('/') + if (it.keys.size > 1) " (${it.keys.size} keys)" else "" },
            style = MaterialTheme.typography.bodySmall, color = s.faint, modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun Header(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = Story.colors.accentText, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp))
}
