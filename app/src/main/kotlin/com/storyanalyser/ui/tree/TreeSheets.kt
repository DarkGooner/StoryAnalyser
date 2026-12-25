package com.storyanalyser.ui.tree

import android.content.Context
import android.graphics.Bitmap
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.HideImage
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.transformations
import coil3.toBitmap
import com.storyanalyser.StoryApp
import com.storyanalyser.data.db.KeyCount
import com.storyanalyser.data.db.RelationshipEntity
import com.storyanalyser.domain.RelationType
import com.storyanalyser.image.FaceCrop
import com.storyanalyser.image.GameImage
import com.storyanalyser.ui.Dest
import com.storyanalyser.ui.GameCtx
import com.storyanalyser.ui.LocalSnacks
import com.storyanalyser.ui.Navigator
import com.storyanalyser.ui.chars.PickRow
import com.storyanalyser.ui.chars.SheetAction
import com.storyanalyser.ui.chars.roleOf
import com.storyanalyser.ui.components.AccentButton
import com.storyanalyser.ui.components.Avatar
import com.storyanalyser.ui.components.QuietButton
import com.storyanalyser.ui.components.RadioDot
import com.storyanalyser.ui.components.SelectChip
import com.storyanalyser.ui.components.SheetTitle
import com.storyanalyser.ui.components.StorySheet
import com.storyanalyser.ui.components.SwitchRow
import com.storyanalyser.ui.components.Tag
import com.storyanalyser.ui.theme.Nocturne
import com.storyanalyser.ui.theme.Story
import com.storyanalyser.ui.theme.avatarColors
import com.storyanalyser.ui.theme.color
import com.storyanalyser.ui.theme.initials
import com.storyanalyser.ui.timeline.SearchField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// ---- character sheet ------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NodeSheet(app: StoryApp, ctx: GameCtx, nav: Navigator, key: String, onDismiss: () -> Unit) {
    val s = Story.colors
    val c = ctx.byKey[key] ?: return
    val snacks = LocalSnacks.current
    val scope = rememberCoroutineScope()
    var scenes by remember(key) { mutableStateOf<List<KeyCount>>(emptyList()) }
    var editName by remember { mutableStateOf(false) }
    var picture by remember { mutableStateOf(false) }
    var editRel by remember { mutableStateOf<RelationshipEntity?>(null) }
    var newRel by remember { mutableStateOf(false) }
    LaunchedEffect(key) { scenes = app.repository.speakerBreakdown(ctx.id, key, "label") }
    val rels = ctx.relationships.filter { it.fromKey == key || it.toKey == key }
    val av = ctx.avatar(key)
    val colors = avatarColors(av.key, av.color)

    StorySheet(onDismiss, rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Box(Modifier.clickable { picture = true }) {
                    Avatar(av, 72.dp, ring = 2.dp, glow = true)
                    Box(Modifier.align(Alignment.BottomEnd).size(24.dp).clip(CircleShape).background(s.surface).border(1.dp, s.line, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Edit, "Change picture", Modifier.size(13.dp), tint = s.accentText)
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(c.displayName, style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp))
                    Spacer(Modifier.height(8.dp))
                    Tag(if (key == ctx.protagonist) "Protagonist · primary" else ctx.roleOf(key) ?: if (c.userCreated) "Added by you" else "Character")
                }
            }
            c.profile?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = s.text.copy(alpha = 0.8f)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatBox("%,d".format(c.lineCount), "Lines", Modifier.weight(1f))
                StatBox("${scenes.size}", "Scenes", Modifier.weight(1f))
                StatBox(scenes.firstOrNull()?.k ?: "—", "First appearance", Modifier.weight(1.6f), small = true)
            }
            AccentButton("View dialogue", { onDismiss(); nav.go(Dest.Detail(key, c.displayName)) }, Modifier.fillMaxWidth(), icon = Icons.AutoMirrored.Outlined.Chat, height = 48.dp)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Relationships", style = MaterialTheme.typography.titleSmall, color = s.muted, modifier = Modifier.weight(1f))
                    TextButton(onClick = { newRel = true }) { Icon(Icons.Outlined.Add, null, Modifier.size(16.dp), tint = s.accentText); Text(" Add", color = s.accentText) }
                }
                if (rels.isEmpty()) Text("None yet.", style = MaterialTheme.typography.bodySmall, color = s.faint)
                rels.forEach { r ->
                    val t = RelationType.of(r.type)
                    val other = if (r.fromKey == key) r.toKey else r.fromKey
                    val text = if (r.fromKey == key) "${r.label} of ${ctx.name(other)}" else "${ctx.name(other)} is their ${r.label.lowercase()}"
                    val ev = remember(r.evidence) { com.storyanalyser.data.reading.StoryNotes.evidence(r.evidence) }
                    val cites = ev.lines
                    var why by remember(r.id) { mutableStateOf(false) }
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).clickable { editRel = r }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(Modifier.size(10.dp).drawBehind { drawCircle(t.color().copy(alpha = 0.4f), size.minDimension) }.clip(CircleShape).background(t.color()))
                        Column(Modifier.weight(1f)) {
                            Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                when {
                                    r.isAuto -> listOfNotNull(ev.state.ifEmpty { null }?.replaceFirstChar { it.uppercase() }, "From the story", ev.checked.ifEmpty { null }, "tap to edit").joinToString(" · ")
                                    else -> "Edited"
                                },
                                style = MaterialTheme.typography.bodySmall, color = s.faint,
                            )
                        }
                        if (r.isAuto && cites.isNotEmpty()) TextButton(onClick = { why = !why }) {
                            Text(if (why) "Hide" else "Why?", color = s.accentText, style = MaterialTheme.typography.labelMedium)
                        } else Text(t.label, style = MaterialTheme.typography.labelSmall, color = t.color())
                    }
                    if (why && ev.why.isNotEmpty()) Text(ev.why, Modifier.padding(start = 22.dp, bottom = 6.dp), style = MaterialTheme.typography.bodySmall, color = s.text.copy(alpha = 0.85f))
                    if (why) RelationCites(cites) { seq -> onDismiss(); nav.go(Dest.Timeline(jumpSeq = seq)) }
                }
            }
            Column {
                Text("Edit", style = MaterialTheme.typography.titleSmall, color = s.muted, modifier = Modifier.padding(bottom = 4.dp))
                SheetAction(Icons.Outlined.Edit, "Rename or describe") { editName = true }
                SheetAction(Icons.Outlined.Image, "Change picture") { picture = true }
                if (key != ctx.protagonist) SheetAction(Icons.Outlined.Star, "Set as protagonist") {
                    scope.launch { app.repository.setProtagonist(ctx.id, key); snacks.show("Tree rebuilt around ${c.displayName}"); onDismiss() }
                }
                if (c.userCreated) SheetAction(Icons.Outlined.Delete, "Delete character") {
                    scope.launch { app.repository.deleteUserCharacter(ctx.id, key); onDismiss() }
                } else SheetAction(Icons.Outlined.VisibilityOff, "Hide from tree and lists") {
                    scope.launch {
                        app.repository.setHidden(ctx.id, key, true); onDismiss()
                        snacks.show("${c.displayName} hidden", "Undo", onAction = { scope.launch { app.repository.setHidden(ctx.id, key, false) } })
                    }
                }
            }
        }
    }
    if (editName) RenameDialog(app, ctx, key, onDismiss = { editName = false })
    if (picture) PictureSheet(app, ctx, key, onDismiss = { picture = false })
    editRel?.let { RelationshipEditor(app, ctx, it, null, onDismiss = { editRel = null }) }
    if (newRel) RelationshipEditor(app, ctx, null, key, onDismiss = { newRel = false })
}

@Composable
private fun StatBox(value: String, label: String, modifier: Modifier, small: Boolean = false) {
    val s = Story.colors
    Column(modifier.clip(RoundedCornerShape(10.dp)).border(1.dp, s.line, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(value, style = if (small) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(label, style = MaterialTheme.typography.labelSmall, color = s.faint)
    }
}

@Composable
private fun storyFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Story.colors.accent, unfocusedBorderColor = Story.colors.line, cursorColor = Story.colors.accent,
)

@Composable
private fun RenameDialog(app: StoryApp, ctx: GameCtx, key: String, onDismiss: () -> Unit) {
    val c = ctx.byKey[key] ?: return
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(c.displayName) }
    var profile by remember { mutableStateOf(c.profile ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Story.colors.surface,
        title = { Text("Edit character") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, colors = storyFieldColors(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(profile, { profile = it }, label = { Text("Description") }, minLines = 2, maxLines = 5, colors = storyFieldColors(), modifier = Modifier.fillMaxWidth())
                if (c.customName != null) Text("Original name: ${c.name}", style = MaterialTheme.typography.bodySmall, color = Story.colors.faint)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch {
                    app.repository.rename(ctx.id, key, if (name.trim() == c.name) null else name)
                    app.repository.setProfile(ctx.id, key, profile)
                    onDismiss()
                }
            }) { Text("Save", color = Story.colors.accentText) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Change a character's picture: from the phone's gallery, or any image found in the game. */
@Composable
private fun PictureSheet(app: StoryApp, ctx: GameCtx, key: String, onDismiss: () -> Unit) {
    val s = Story.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var browsing by remember { mutableStateOf(false) }
    var finding by remember { mutableStateOf(false) }
    var q by remember { mutableStateOf("") }
    var images by remember { mutableStateOf<List<com.storyanalyser.data.db.AssetEntity>>(emptyList()) }
    LaunchedEffect(browsing, q) { if (browsing) images = app.repository.findImages(ctx.id, q) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            // Copy the picture into app storage so it survives the gallery permission expiring.
            val f = withContext(Dispatchers.IO) {
                val dir = File(context.filesDir, "avatars").apply { mkdirs() }
                File(dir, "${ctx.id}_${key.hashCode()}_${System.currentTimeMillis()}.img").also { out ->
                    context.contentResolver.openInputStream(uri)?.use { i -> out.outputStream().use { i.copyTo(it) } }
                }
            }
            app.repository.setCustomAvatar(ctx.id, key, f.path)
            onDismiss()
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { com.storyanalyser.face.useOwnPicture(app, context, ctx.id, key, uri); onDismiss() }
    }
    if (finding) { com.storyanalyser.face.FaceConfirmSheet(app, ctx, listOf(key), onDismiss = onDismiss); return }
    StorySheet(onDismiss) {
        if (!browsing) {
            SheetTitle("Change picture")
            Column(Modifier.padding(horizontal = 12.dp)) {
                SheetAction(Icons.Outlined.Face, "Find their face in the game's pictures") { finding = true }
                SheetAction(Icons.Outlined.PhotoLibrary, "Choose from gallery") { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                SheetAction(Icons.Outlined.Image, "Choose from game images") { browsing = true }
                SheetAction(Icons.Outlined.FolderOpen, "Choose from files") { files.launch(arrayOf("image/*")) }
                SheetAction(Icons.Outlined.HideImage, "No picture (show initials)") { scope.launch { com.storyanalyser.face.useNoPicture(app, ctx.id, key); onDismiss() } }
                SheetAction(Icons.Outlined.Delete, "Use the game's default") { scope.launch { app.repository.setCustomAvatar(ctx.id, key, null); onDismiss() } }
            }
            Spacer(Modifier.height(20.dp))
        } else {
            SheetTitle("Game images")
            SearchField(q, { q = it }, "Filter by file name", Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            if (images.isEmpty()) Text("No images found in this game.", Modifier.padding(20.dp), color = s.faint)
            LazyVerticalGrid(GridCells.Fixed(4), Modifier.heightIn(max = 460.dp).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(images, key = { it.logicalPath }) { a ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        AsyncImage(
                            GameImage(ctx.id, a.logicalPath), a.logicalPath,
                            Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(s.lineSoft)
                                .clickable { scope.launch { app.repository.setAvatarAsset(ctx.id, key, a.logicalPath); onDismiss() } },
                            contentScale = ContentScale.Crop, alignment = Alignment.TopCenter,
                        )
                        Text(a.logicalPath.substringAfterLast('/'), style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp), color = s.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

// ---- relationships ----------------------------------------------------------------------------------

private val presetLabels = listOf("Sister", "Brother", "Mother", "Father", "Cousin", "Love interest", "Partner", "Friend", "Best friend", "Rival", "Mentor", "Teacher", "Classmate", "Coworker")

/** Create or edit a relationship: "[from] is the [label] of [to]". */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RelationshipEditor(app: StoryApp, ctx: GameCtx, existing: RelationshipEntity?, preset: String?, evidence: String? = existing?.evidence, onDismiss: () -> Unit) {
    val s = Story.colors
    val scope = rememberCoroutineScope()
    var from by remember { mutableStateOf(existing?.fromKey ?: preset.takeIf { it != ctx.protagonist }) }
    var to by remember { mutableStateOf(existing?.toKey ?: ctx.protagonist) }
    var label by remember { mutableStateOf(existing?.label ?: "") }
    var type by remember { mutableStateOf(existing?.let { RelationType.of(it.type) } ?: RelationType.FRIEND) }
    var typeTouched by remember { mutableStateOf(existing != null) }
    var picking by remember { mutableStateOf<String?>(null) }
    StorySheet(onDismiss, rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        if (picking != null) {
            var q by remember { mutableStateOf("") }
            SheetTitle(if (picking == "from") "Who" else "Related to")
            SearchField(q, { q = it }, "Search characters", Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                items(ctx.characters.filter { !it.hidden && (q.isBlank() || it.displayName.contains(q, true)) }.sortedByDescending { it.lineCount }, key = { it.charKey }) { c ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { if (picking == "from") from = c.charKey else to = c.charKey; picking = null }.padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Avatar(ctx.avatar(c.charKey), 36.dp)
                        Text(c.displayName, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Text("${c.lineCount}", style = MaterialTheme.typography.bodySmall, color = s.faint)
                    }
                }
            }
            return@StorySheet
        }
        SheetTitle(if (existing == null) "New relationship" else "Edit relationship")
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            PersonField("Who", from, ctx) { picking = "from" }
            OutlinedTextField(
                label, { label = it; if (!typeTouched) type = RelationType.guess(it) },
                label = { Text("is the … (e.g. Sister, Rival)") }, singleLine = true, colors = storyFieldColors(), modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                presetLabels.forEach { p -> SelectChip(p, label == p, { label = p; if (!typeTouched) type = RelationType.guess(p) }) }
            }
            PersonField("of", to, ctx) { picking = "to" }
            Text("Type", style = MaterialTheme.typography.titleSmall, color = s.muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RelationType.entries.forEach { t ->
                    SelectChip(t.label, type == t, { type = t; typeTouched = true }, icon = if (type == t) Icons.Outlined.Check else Icons.Outlined.Circle, iconTint = t.color())
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (existing != null) QuietButton("Delete", { scope.launch { app.repository.deleteRelationship(existing.id); onDismiss() } }, Modifier.weight(1f), height = 48.dp)
                AccentButton("Save", {
                    val f = from; val t = to
                    if (f != null && t != null && f != t && label.isNotBlank()) scope.launch {
                        app.repository.saveRelationship(
                            RelationshipEntity(existing?.id ?: 0, ctx.id, f, t, label.trim(), type.key, isAuto = false, confidence = 1f, evidence = evidence),
                        )
                        onDismiss()
                    }
                }, Modifier.weight(2f), enabled = from != null && to != null && from != to && label.isNotBlank(), height = 48.dp)
            }
        }
    }
}

@Composable
private fun PersonField(caption: String, key: String?, ctx: GameCtx, onClick: () -> Unit) {
    val s = Story.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, s.line, RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(caption, style = MaterialTheme.typography.bodySmall, color = s.faint, modifier = Modifier.width(36.dp))
        if (key != null) { Avatar(ctx.avatar(key), 32.dp); Text(ctx.name(key), style = MaterialTheme.typography.bodyLarge) }
        else Text("Choose a character", style = MaterialTheme.typography.bodyLarge, color = s.faint)
    }
}

@Composable
fun AddCharacterDialog(app: StoryApp, ctx: GameCtx, onDismiss: () -> Unit, onAdded: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Story.colors.surface,
        title = { Text("Add character") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("For characters the game never names on screen. Add a relationship afterwards to place them in the tree.", style = MaterialTheme.typography.bodySmall, color = Story.colors.muted)
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, colors = storyFieldColors(), modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { scope.launch { onAdded(app.repository.addCharacter(ctx.id, name)) } }) { Text("Add", color = Story.colors.accentText) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---- protagonist & filters --------------------------------------------------------------------------

@Composable
fun ProtagonistSheet(app: StoryApp, ctx: GameCtx, onDismiss: () -> Unit, onChanged: (String) -> Unit) {
    val s = Story.colors
    val scope = rememberCoroutineScope()
    var q by remember { mutableStateOf("") }
    val candidates = ctx.characters.filter { !it.hidden && (it.lineCount > 0 || it.userCreated) && (q.isBlank() || it.displayName.contains(q, true)) }
        .sortedWith(compareBy({ it.charKey != ctx.protagonist }, { !it.isDynamic }, { -it.lineCount }))
    StorySheet(onDismiss) {
        SheetTitle("Primary protagonist", "The tree is built around the character you pick. Player-named characters are listed first.")
        SearchField(q, { q = it }, "Search characters", Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        LazyColumn(Modifier.heightIn(max = 480.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(candidates.take(200), key = { it.charKey }) { c ->
                val on = c.charKey == ctx.protagonist
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(14.dp)).background(if (on) s.accentTint else Color.Transparent)
                        .border(1.dp, if (on) s.accent else s.line, RoundedCornerShape(14.dp))
                        .clickable { scope.launch { if (!on) { app.repository.setProtagonist(ctx.id, c.charKey); onChanged(c.charKey) }; onDismiss() } }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Avatar(c.let { ctx.avatar(it.charKey) }, 44.dp)
                    Column(Modifier.weight(1f)) {
                        Text(c.displayName, style = MaterialTheme.typography.titleMedium)
                        Text("%,d lines".format(c.lineCount) + if (c.isDynamic) " · player-named" else "", style = MaterialTheme.typography.bodySmall, color = s.muted)
                    }
                    RadioDot(on)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilterSheet(ctx: GameCtx, filter: TreeFilter, visible: Int, onChange: (TreeFilter) -> Unit, onDismiss: () -> Unit) {
    val s = Story.colors
    val minorNames = remember(ctx.characters) {
        val m = ctx.minorKeys()
        ctx.characters.filter { it.charKey in m && it.lineCount > 0 }.sortedByDescending { it.lineCount }.take(4).joinToString(", ") { it.displayName }
    }
    StorySheet(onDismiss) {
        SheetTitle("Filter tree")
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Text("Relationship type", style = MaterialTheme.typography.titleSmall, color = s.muted, modifier = Modifier.padding(start = 4.dp, bottom = 10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RelationType.entries.forEach { t ->
                    val on = t in filter.types
                    SelectChip(t.label, on, { onChange(filter.copy(types = if (on) filter.types - t else filter.types + t)) }, icon = if (on) Icons.Outlined.Check else Icons.Outlined.Circle, iconTint = t.color())
                }
            }
            SwitchRow("Show acquaintances", "Characters linked only because they talk with the protagonist (\"Knows\")", filter.showKnows, { onChange(filter.copy(showKnows = !filter.showKnows)) })
            SwitchRow("Hide minor characters", minorNames.ifEmpty { "Characters with very few lines" }, filter.hideMinor, { onChange(filter.copy(hideMinor = !filter.hideMinor)) })
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                QuietButton("Reset", { onChange(TreeFilter()) }, Modifier.weight(1f), height = 48.dp)
                AccentButton("Show $visible characters", onDismiss, Modifier.weight(2f), height = 48.dp)
            }
        }
    }
}

// ---- PNG export ---------------------------------------------------------------------------------------

/** Draws the tree as laid out on screen into a 2160 × 2160 image. */
suspend fun renderTreePng(context: Context, ctx: GameCtx, g: TGraph, pos: Map<String, Offset>): Bitmap {
    val avatars = HashMap<String, Bitmap>()
    val loader = SingletonImageLoader.get(context)
    for (k in g.nodes) {
        val a = ctx.avatar(k)
        val model: Any = when { a.customFile != null -> File(a.customFile); a.asset != null -> GameImage(ctx.id, a.asset); else -> continue }
        val req = ImageRequest.Builder(context).data(model).allowHardware(false).size(128, 128)
            .apply { a.faceIndex?.let { transformations(FaceCrop(it)) } }.build()
        (loader.execute(req) as? SuccessResult)?.image?.toBitmap()?.let { avatars[k] = it }
    }
    return withContext(Dispatchers.Default) {
        val size = 2160
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(bmp)
        cv.drawColor(Nocturne.bg.toArgb())
        val glow = Paint().apply { shader = android.graphics.RadialGradient(size / 2f, size / 2f, size * 0.55f, Nocturne.section.toArgb(), Nocturne.bg.toArgb(), android.graphics.Shader.TileMode.CLAMP) }
        cv.drawRect(0f, 0f, size.toFloat(), size.toFloat(), glow)
        val pts = g.nodes.mapNotNull { k -> pos[k]?.let { k to it } }.toMap()
        val rings = g.rings
        val x0 = minOf(pts.values.minOf { it.x } - 130, rings.minOfOrNull { -it.rx - 20 } ?: 0f)
        val x1 = maxOf(pts.values.maxOf { it.x } + 90, rings.maxOfOrNull { it.rx + 20 } ?: 0f)
        val y0 = minOf(pts.values.minOf { it.y } - 70, rings.minOfOrNull { -it.ry - 40 } ?: 0f)
        val y1 = maxOf(pts.values.maxOf { it.y } + 60, rings.maxOfOrNull { it.ry + 20 } ?: 0f)
        val top = 200f
        val sc = minOf((size - 160f) / (x1 - x0), (size - top - 120f) / (y1 - y0))
        fun X(x: Float) = 80f + (x - x0) * sc + ((size - 160f) - (x1 - x0) * sc) / 2
        fun Y(y: Float) = top + (y - y0) * sc + ((size - top - 120f) - (y1 - y0) * sc) / 2
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Nocturne.text.toArgb(); textSize = 64f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        cv.drawText(ctx.game.displayName, 80f, 120f, title)
        val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Nocturne.n400.toArgb(); textSize = 34f }
        cv.drawText("Character tree · ${ctx.engineName}", 80f, 170f, sub)
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 4f * sc.coerceAtLeast(1f); style = Paint.Style.STROKE }
        val pill = Paint(Paint.ANTI_ALIAS_FLAG)
        val pillText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 22f * sc.coerceIn(1f, 2.4f); textAlign = Paint.Align.CENTER }
        val geo = g.geometry(pts)
        val frame = Paint(Paint.ANTI_ALIAS_FLAG)
        val frameTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 22f * sc.coerceIn(1f, 2.4f) }
        for (f in geo.frames) {
            val c = (if (f.group.id == "knows") Nocturne.n400 else f.group.type.color())
            val r = RectF(X(f.rect.left), Y(f.rect.top), X(f.rect.right), Y(f.rect.bottom))
            frame.style = Paint.Style.FILL; frame.color = c.copy(alpha = 0.06f).toArgb(); cv.drawRoundRect(r, 18f * sc, 18f * sc, frame)
            frame.style = Paint.Style.STROKE; frame.strokeWidth = 2f; frame.color = c.copy(alpha = 0.4f).toArgb(); cv.drawRoundRect(r, 18f * sc, 18f * sc, frame)
            frameTitle.color = c.toArgb()
            cv.drawText("${f.group.title} · ${f.group.members.size}", r.left + 14f * sc, r.top + 24f * sc, frameTitle)
        }
        for (r in geo.rings) {
            frame.style = Paint.Style.STROKE; frame.strokeWidth = 3f; frame.color = Nocturne.n400.copy(alpha = 0.5f).toArgb()
            frame.pathEffect = DashPathEffect(floatArrayOf(18f, 16f), 0f)
            cv.drawOval(RectF(X(-r.rx), Y(-r.ry), X(r.rx), Y(r.ry)), frame)
            frame.pathEffect = null
            frameTitle.color = Nocturne.n400.toArgb(); frameTitle.textAlign = Paint.Align.CENTER
            cv.drawText(r.title, X(0f), Y(-r.ry) - 10f, frameTitle)
            frameTitle.textAlign = Paint.Align.LEFT
        }
        for (sh in geo.edges) {
            val c = if (sh.edge == null && sh.faint) Nocturne.n400 else sh.type.color()
            line.color = c.copy(alpha = if (sh.faint) 0.5f else 0.9f).toArgb()
            val corner = android.graphics.CornerPathEffect(14f * sc)
            line.pathEffect = if (sh.dashed) android.graphics.ComposePathEffect(DashPathEffect(floatArrayOf(18f, 14f), 0f), corner) else corner
            val p = android.graphics.Path()
            p.moveTo(X(sh.points[0].x), Y(sh.points[0].y))
            if (sh.curve) p.quadTo(X(sh.points[1].x), Y(sh.points[1].y), X(sh.points[2].x), Y(sh.points[2].y))
            else for (i in 1 until sh.points.size) p.lineTo(X(sh.points[i].x), Y(sh.points[i].y))
            cv.drawPath(p, line)
        }
        line.pathEffect = null
        for (sh in geo.edges) {
            val label = sh.label ?: continue
            val mx = X(sh.labelAt.x); val my = Y(sh.labelAt.y)
            val w = pillText.measureText(label) + 36f; val h = pillText.textSize + 18f
            pill.color = Nocturne.bg.toArgb(); pill.style = Paint.Style.FILL
            cv.drawRoundRect(RectF(mx - w / 2, my - h / 2, mx + w / 2, my + h / 2), h / 2, h / 2, pill)
            pill.color = sh.type.color().toArgb(); pill.style = Paint.Style.STROKE; pill.strokeWidth = 3f
            cv.drawRoundRect(RectF(mx - w / 2, my - h / 2, mx + w / 2, my + h / 2), h / 2, h / 2, pill)
            pillText.color = sh.type.color().toArgb()
            cv.drawText(label, mx, my + pillText.textSize / 3, pillText)
        }
        val card = Paint(Paint.ANTI_ALIAS_FLAG)
        val name = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Nocturne.text.toArgb(); textSize = 26f * sc.coerceIn(1f, 2.4f) }
        val role = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f * sc.coerceIn(1f, 2.4f) }
        val cw = CARD_W_PX * sc; val ch = CARD_H_PX * sc
        for (k in g.nodes) {
            val p = pts[k] ?: continue
            val cx = X(p.x); val cy = Y(p.y)
            val r = RectF(cx - cw / 2, cy - ch / 2, cx + cw / 2, cy + ch / 2)
            card.style = Paint.Style.FILL; card.color = Nocturne.surface.toArgb()
            cv.drawRoundRect(r, 14f * sc, 14f * sc, card)
            card.style = Paint.Style.STROKE; card.strokeWidth = if (k == g.root) 4f else 2f
            card.color = (if (k == g.root) Nocturne.accent else Nocturne.n800).toArgb()
            cv.drawRoundRect(r, 14f * sc, 14f * sc, card)
            val ar = 18f * sc; val ax = r.left + 8f * sc + ar; val ay = cy
            val ac = avatarColors(k, ctx.byKey[k]?.color)
            val bmpA = avatars[k]
            if (bmpA != null) {
                val save = cv.save()
                val path = android.graphics.Path().apply { addCircle(ax, ay, ar, android.graphics.Path.Direction.CW) }
                cv.clipPath(path)
                cv.drawBitmap(bmpA, null, RectF(ax - ar, ay - ar, ax + ar, ay + ar), Paint(Paint.FILTER_BITMAP_FLAG))
                cv.restoreToCount(save)
            } else {
                card.style = Paint.Style.FILL; card.color = ac.bg.toArgb(); cv.drawCircle(ax, ay, ar, card)
                val ini = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ac.fg.toArgb(); textSize = ar * 0.8f; textAlign = Paint.Align.CENTER }
                cv.drawText(initials(ctx.name(k)), ax, ay + ini.textSize / 3, ini)
            }
            card.style = Paint.Style.STROKE; card.strokeWidth = 3f; card.color = ac.ring.toArgb(); cv.drawCircle(ax, ay, ar, card)
            val tx = ax + ar + 9f * sc
            val maxW = r.right - tx - 8f * sc
            cv.drawText(ellipsize(shortName(ctx.name(k)), name, maxW), tx, cy - 2f * sc, name)
            val rr = g.roles[k]
            role.color = (if (k == g.root) Nocturne.a300 else rr?.type?.color() ?: Nocturne.n400).toArgb()
            cv.drawText(ellipsize(rr?.text ?: "", role, maxW), tx, cy + role.textSize + 2f * sc, role)
        }
        bmp
    }
}

private const val CARD_W_PX = 132f
private const val CARD_H_PX = 52f

private fun ellipsize(s: String, p: Paint, max: Float): String {
    if (p.measureText(s) <= max) return s
    var t = s
    while (t.length > 1 && p.measureText("$t…") > max) t = t.dropLast(1)
    return "$t…"
}


/** The lines a relationship rests on; a tap opens one in the Timeline. */
@Composable
private fun RelationCites(cites: List<Pair<Long?, String>>, onOpen: (Long) -> Unit) {
    val s = Story.colors
    Column(Modifier.fillMaxWidth().padding(start = 22.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(if (cites.any { it.first != null }) "Based on ${cites.size} line${if (cites.size == 1) "" else "s"} · tap one to read it in the story" else "How it was worked out",
            style = MaterialTheme.typography.labelSmall, color = s.faint)
        cites.forEachIndexed { i, (seq, line) ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(s.surface)
                    .then(if (seq != null) Modifier.clickable { onOpen(seq) } else Modifier).padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("【${i + 1}】", style = MaterialTheme.typography.labelSmall, color = s.accentText)
                Text(line, style = MaterialTheme.typography.bodySmall, color = s.text.copy(alpha = 0.85f), maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
        }
    }
}
