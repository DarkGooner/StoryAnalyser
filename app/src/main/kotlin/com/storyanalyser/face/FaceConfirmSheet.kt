package com.storyanalyser.face

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.HideImage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.storyanalyser.StoryApp
import com.storyanalyser.ui.GameCtx
import com.storyanalyser.ui.components.AccentButton
import com.storyanalyser.ui.components.QuietButton
import com.storyanalyser.ui.components.SheetTitle
import com.storyanalyser.ui.components.StorySheet
import com.storyanalyser.ui.theme.Story
import kotlinx.coroutines.launch

/**
 * Walks through [keys] one character at a time, showing faces found in the game's images:
 * "Is this Lisa?" — Yes saves the crop as the character's picture, No shows the next face.
 */
@Composable
fun FaceConfirmSheet(app: StoryApp, ctx: GameCtx, keys: List<String>, onDismiss: () -> Unit, onDone: (accepted: Int) -> Unit = {}) {
    val s = Story.colors
    val scope = rememberCoroutineScope()
    var charIndex by remember { mutableIntStateOf(0) }
    var accepted by remember { mutableIntStateOf(0) }
    val key = keys.getOrNull(charIndex)
    val found = remember(key) { mutableStateListOf<FaceSuggestion>() }
    var searching by remember(key) { mutableStateOf(true) }
    var shown by remember(key) { mutableIntStateOf(0) }

    val context = androidx.compose.ui.platform.LocalContext.current
    val files = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        val k = key
        if (uri != null && k != null) scope.launch { useOwnPicture(app, context, ctx.id, k, uri); accepted++; if (charIndex + 1 < keys.size) charIndex++ else { onDone(accepted); onDismiss() } }
    }

    fun nextCharacter() {
        if (charIndex + 1 < keys.size) charIndex++ else { onDone(accepted); onDismiss() }
    }

    LaunchedEffect(key) {
        if (key == null) { onDismiss(); return@LaunchedEffect }
        app.faces.suggestions(ctx.id, key).collect { found += it }
        searching = false
    }

    StorySheet({ onDone(accepted); onDismiss() }) {
        val name = key?.let { ctx.name(it) } ?: ""
        SheetTitle(
            if (keys.size > 1) "Find faces · ${charIndex + 1} of ${keys.size}" else "Find a face",
            "Pictures from the game that may show $name",
        )
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val current = found.getOrNull(shown)
            when {
                current != null -> {
                    Box(Modifier.size(200.dp).clip(CircleShape).background(s.lineSoft).border(2.dp, s.accentEdge, CircleShape)) {
                        Image(current.crop.asImageBitmap(), null, Modifier.size(200.dp), contentScale = ContentScale.Crop)
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("Is this $name?", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                    Text(
                        (if (current.detected) "Face found in " else "No face detected — best guess from ") + current.asset.substringAfterLast('/'),
                        style = MaterialTheme.typography.bodySmall, color = s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        QuietButton("No", { shown++ }, Modifier.weight(1f), icon = Icons.Outlined.Close)
                        AccentButton("Yes, use it", {
                            val k = key ?: return@AccentButton
                            scope.launch { app.faces.accept(ctx.id, k, current); accepted++; nextCharacter() }
                        }, Modifier.weight(1.4f), icon = Icons.Outlined.Check)
                    }
                }
                searching -> {
                    CircularProgressIndicator(Modifier.padding(32.dp))
                    Text("Looking for $name in the game's pictures…", color = s.muted, textAlign = TextAlign.Center)
                }
                else -> {
                    Text(
                        if (found.isEmpty()) "No pictures of $name were found in the game files." else "No more pictures of $name.",
                        style = MaterialTheme.typography.bodyLarge, color = s.muted, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuietButton("From files", { files.launch(arrayOf("image/*")) }, Modifier.weight(1f), icon = Icons.Outlined.FolderOpen, height = 44.dp)
                QuietButton("No picture", {
                    val k = key ?: return@QuietButton
                    scope.launch { useNoPicture(app, ctx.id, k); nextCharacter() }
                }, Modifier.weight(1f), icon = Icons.Outlined.HideImage, height = 44.dp)
            }
            Spacer(Modifier.height(8.dp))
            QuietButton(if (charIndex + 1 < keys.size) "Skip $name for now" else "Done", { nextCharacter() }, Modifier.fillMaxWidth(), icon = Icons.Outlined.SkipNext, height = 44.dp)
        }
    }
}
