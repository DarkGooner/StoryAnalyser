package com.storyanalyser.ui.share

import android.content.Intent
import android.graphics.Bitmap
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.storyanalyser.StoryApp
import com.storyanalyser.data.json
import com.storyanalyser.data.csvCell
import com.storyanalyser.ui.GameCtx
import com.storyanalyser.ui.LocalSnacks
import com.storyanalyser.ui.components.AccentButton
import com.storyanalyser.ui.components.QuietButton
import com.storyanalyser.ui.components.StorySheet
import com.storyanalyser.ui.theme.Story
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class ShareKind { PROJECT, DIALOGUE, CHARACTERS, CHARACTER_LINES, TREE }

/** Renders the character tree to a bitmap; supplied by the tree screen (it owns the layout). */
var treeRenderer: (suspend () -> Bitmap)? = null

@Composable
fun ShareSheet(app: StoryApp, ctx: GameCtx, kind: ShareKind, speaker: String?, onDismiss: () -> Unit) {
    val s = Story.colors
    val context = LocalContext.current
    val snacks = LocalSnacks.current
    val scope = rememberCoroutineScope()
    val formats = when (kind) { ShareKind.TREE -> listOf("PNG", "JSON"); ShareKind.PROJECT -> listOf("JSON"); else -> listOf("JSON", "CSV") }
    var fmt by remember { mutableStateOf(formats.first()) }
    var busy by remember { mutableStateOf(false) }
    val slug = ctx.game.displayName.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "game" }
    val ext = fmt.lowercase()
    val fileName = when (kind) {
        ShareKind.TREE -> "$slug-character-tree.$ext"
        ShareKind.PROJECT -> "$slug-project.json"
        ShareKind.DIALOGUE -> "$slug-dialogue.$ext"
        ShareKind.CHARACTERS -> "$slug-characters.$ext"
        ShareKind.CHARACTER_LINES -> "$slug-${ctx.name(speaker).lowercase().replace(Regex("[^a-z0-9]+"), "-")}-lines.$ext"
    }
    val mime = when (fmt) { "PNG" -> "image/png"; "CSV" -> "text/csv"; else -> "application/json" }
    val meta = when (kind) {
        ShareKind.TREE -> if (fmt == "PNG") "PNG · 2160 × 2160 · current layout" else "Characters, relationships and positions"
        ShareKind.CHARACTER_LINES -> "${ctx.byKey[speaker]?.lineCount ?: 0} lines · ${ctx.name(speaker)}"
        ShareKind.CHARACTERS -> "${ctx.characters.count { it.lineCount > 0 }} characters"
        else -> "%,d lines".format(ctx.game.lineCount)
    }

    suspend fun build(): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val f = File(dir, fileName)
        when {
            kind == ShareKind.TREE && fmt == "PNG" -> {
                val bmp = withContext(Dispatchers.Main) { treeRenderer?.invoke() } ?: error("Open the tree to export it")
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            kind == ShareKind.TREE || kind == ShareKind.PROJECT -> f.bufferedWriter().use { w -> writeProject(app, ctx, w) }
            kind == ShareKind.CHARACTERS -> f.bufferedWriter().use { w -> writeCharacters(ctx, fmt == "CSV", w) }
            else -> f.bufferedWriter().use { w ->
                val names = ctx.characters.associate { it.charKey to it.displayName }
                app.repository.exportDialogue(ctx.id, if (kind == ShareKind.CHARACTER_LINES) speaker else null, fmt == "CSV", w, names)
            }
        }
        f
    }

    var pendingSave by remember { mutableStateOf<File?>(null) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
        val f = pendingSave
        if (uri != null && f != null) scope.launch {
            withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } } }
            snacks.show("Saved $fileName")
            onDismiss()
        }
    }

    StorySheet(onDismiss) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(s.accentTint).border(1.dp, s.accentFill, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                    Icon(when (fmt) { "PNG" -> Icons.Outlined.Image; "CSV" -> Icons.Outlined.TableChart; else -> Icons.Outlined.DataObject }, null, tint = s.accentText)
                }
                Column(Modifier.padding(start = 12.dp)) {
                    Text(fileName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = s.faint)
                }
            }
            if (formats.size > 1) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).border(1.dp, s.line, RoundedCornerShape(10.dp))) {
                formats.forEach { f ->
                    val on = f == fmt
                    Box(
                        Modifier.weight(1f).height(44.dp).background(if (on) s.accentTint else Color.Transparent)
                            .then(if (on) Modifier.border(1.dp, s.accent, RoundedCornerShape(10.dp)) else Modifier)
                            .clickable { fmt = f },
                        contentAlignment = Alignment.Center,
                    ) { Text(f, style = MaterialTheme.typography.labelLarge, color = if (on) s.onAccentFill else s.muted) }
                }
            }
            if (busy) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { CircularProgressIndicator(Modifier.size(24.dp), color = s.accent, strokeWidth = 2.dp) }
            AccentButton("Share…", {
                busy = true
                scope.launch {
                    runCatching { build() }.onSuccess { f ->
                        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
                        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        context.startActivity(Intent.createChooser(send, fileName))
                        onDismiss()
                    }.onFailure { com.storyanalyser.core.io.Problems.report("Export", fileName, com.storyanalyser.core.io.Problems.Kind.UNREAD, "Export failed", it, game = ctx.id); snacks.show(it.message ?: "Export failed") }
                    busy = false
                }
            }, Modifier.fillMaxWidth(), icon = Icons.Outlined.Share, enabled = !busy)
            QuietButton("Save to device", {
                busy = true
                scope.launch {
                    runCatching { build() }.onSuccess { pendingSave = it; saver.launch(fileName) }.onFailure { com.storyanalyser.core.io.Problems.report("Export", fileName, com.storyanalyser.core.io.Problems.Kind.UNREAD, "Export failed", it, game = ctx.id); snacks.show(it.message ?: "Export failed") }
                    busy = false
                }
            }, Modifier.fillMaxWidth(), icon = Icons.Outlined.Download)
        }
    }
}

private suspend fun writeProject(app: StoryApp, ctx: GameCtx, w: java.io.Writer) {
    val chars = app.repository.allCharacters(ctx.id)
    val rels = app.repository.allRelationships(ctx.id)
    w.write("{\n  \"game\": ${json(ctx.game.displayName)},\n  \"engine\": ${json(ctx.engineName)},\n  \"protagonist\": ${json(ctx.protagonist)},\n")
    w.write("  \"characters\": [\n")
    chars.forEachIndexed { i, c ->
        w.write("    {\"key\":${json(c.charKey)},\"name\":${json(c.displayName)},\"lines\":${c.lineCount},\"profile\":${json(c.profile)},\"avatar\":${json(c.avatarAsset)},\"userCreated\":${c.userCreated},\"hidden\":${c.hidden}}")
        w.write(if (i < chars.lastIndex) ",\n" else "\n")
    }
    w.write("  ],\n  \"relationships\": [\n")
    rels.forEachIndexed { i, r ->
        w.write("    {\"from\":${json(r.fromKey)},\"to\":${json(r.toKey)},\"label\":${json(r.label)},\"type\":${json(r.type)},\"auto\":${r.isAuto},\"confidence\":${r.confidence}}")
        w.write(if (i < rels.lastIndex) ",\n" else "\n")
    }
    w.write("  ]\n}\n")
}

private fun writeCharacters(ctx: GameCtx, csv: Boolean, w: java.io.Writer) {
    val list = ctx.characters.filter { it.lineCount > 0 || it.userCreated }.sortedByDescending { it.lineCount }
    if (csv) {
        w.write("key,name,lines,relationship\n")
        list.forEach { c -> w.write(listOf(c.charKey, c.displayName, c.lineCount.toString(), ctx.relationToProtagonist(c.charKey) ?: "").joinToString(",") { csvCell(it) } + "\n") }
    } else {
        w.write("[\n")
        list.forEachIndexed { i, c ->
            w.write("  {\"key\":${json(c.charKey)},\"name\":${json(c.displayName)},\"lines\":${c.lineCount},\"relationship\":${json(ctx.relationToProtagonist(c.charKey))}}")
            w.write(if (i < list.lastIndex) ",\n" else "\n")
        }
        w.write("]\n")
    }
}
