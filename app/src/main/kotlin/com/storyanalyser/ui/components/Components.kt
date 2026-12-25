package com.storyanalyser.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.SubcomposeAsyncImage
import coil3.request.ImageRequest
import coil3.request.transformations
import com.storyanalyser.data.db.CharacterEntity
import com.storyanalyser.image.FaceCrop
import com.storyanalyser.image.GameImage
import com.storyanalyser.ui.theme.Story
import com.storyanalyser.ui.theme.avatarColors
import com.storyanalyser.ui.theme.initials
import java.io.File

/** What an avatar shows: a user-picked file, a game image (optionally a face-set cell), or initials. */
data class AvatarSpec(
    val key: String,
    val name: String,
    val color: String? = null,
    val gameId: Long = 0,
    val asset: String? = null,
    val faceIndex: Int? = null,
    val customFile: String? = null,
)

fun CharacterEntity.avatar() = if (noPicture) AvatarSpec(charKey, displayName, color)
    else AvatarSpec(charKey, displayName, color, gameId, avatarAsset, avatarFaceIndex, customAvatarUri)

@Composable
fun Avatar(spec: AvatarSpec, size: Dp, ring: Dp = 1.5.dp, glow: Boolean = false, modifier: Modifier = Modifier) {
    val c = avatarColors(spec.key, spec.color)
    val context = LocalContext.current
    val model: Any? = when {
        spec.customFile != null -> File(spec.customFile)
        spec.asset != null && spec.gameId > 0 -> GameImage(spec.gameId, spec.asset)
        else -> null
    }
    Box(
        modifier
            .size(size)
            .then(
                if (glow) Modifier.drawBehind {
                    drawCircle(
                        androidx.compose.ui.graphics.Brush.radialGradient(
                            0.62f to c.ring.copy(alpha = 0.35f), 1f to Color.Transparent,
                            center = center, radius = this.size.minDimension * 0.8f,
                        ),
                        radius = this.size.minDimension * 0.8f,
                    )
                } else Modifier,
            )
            .clip(CircleShape)
            .background(c.bg)
            .border(ring, c.ring, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        val fallback: @Composable () -> Unit = {
            Text(
                initials(spec.name), color = c.fg, fontWeight = FontWeight.SemiBold,
                fontSize = (size.value * 0.32f).sp, maxLines = 1,
            )
        }
        if (model == null) fallback() else {
            SubcomposeAsyncImage(
                model = ImageRequest.Builder(context).data(model)
                    .apply { spec.faceIndex?.let { transformations(FaceCrop(it)) } }
                    .build(),
                contentDescription = spec.name,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                loading = { fallback() },
                error = { fallback() },
                modifier = Modifier.size(size),
            )
        }
    }
}

/** Small tinted label (`.tag.tag-accent`). */
@Composable
fun Tag(text: String, icon: ImageVector? = null, color: Color = Story.colors.accentText, modifier: Modifier = Modifier) {
    val s = Story.colors
    Row(
        modifier.clip(RoundedCornerShape(6.dp)).background(s.accentTint).border(1.dp, s.accentEdge, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(13.dp), tint = color)
        Text(text, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Outlined accent button (Nocturne's primary action style). */
@Composable
fun AccentButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, height: Dp = 52.dp) {
    val s = Story.colors
    OutlinedButton(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = height),
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (enabled) s.accent else s.line),
        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = s.accentText),
        contentPadding = PaddingValues(horizontal = 18.dp),
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(10.dp)) }
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, height: Dp = 52.dp) {
    val s = Story.colors
    OutlinedButton(
        onClick = onClick, modifier = modifier.heightIn(min = height), shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, s.line),
        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = s.text),
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(10.dp)) }
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

/** Selectable chip with the accent-tint look of the prototype. */
@Composable
fun SelectChip(text: String, selected: Boolean, onClick: () -> Unit, icon: ImageVector? = null, iconTint: Color? = null, trailing: ImageVector? = null) {
    val s = Story.colors
    Row(
        Modifier.height(36.dp).clip(RoundedCornerShape(8.dp))
            .background(if (selected) s.accentTint else Color.Transparent)
            .border(1.dp, if (selected) s.accentEdge else s.line, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick).padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(16.dp), tint = iconTint ?: if (selected) s.accentText else s.muted)
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (selected) s.onAccentFill else s.muted, maxLines = 1)
        if (trailing != null) Icon(trailing, null, Modifier.size(14.dp), tint = if (selected) s.accentText else s.muted)
    }
}

/** Compact switch matching the prototype's outlined track. */
@Composable
fun StorySwitch(on: Boolean, large: Boolean = false) {
    val s = Story.colors
    val w = if (large) 52.dp else 36.dp; val h = if (large) 32.dp else 20.dp; val t = if (large) 20.dp else 14.dp
    val inset = if (large) 6.dp else 3.dp
    Box(
        Modifier.size(w, h).clip(RoundedCornerShape(h / 2)).background(if (on) s.accentEdge else Color.Transparent)
            .border(if (large) 2.dp else 1.5.dp, if (on) s.accent else s.faint, RoundedCornerShape(h / 2)),
    ) {
        Box(
            Modifier.offset(x = if (on) w - t - inset else inset, y = (h - t) / 2).size(t).clip(CircleShape)
                .background(if (on) s.onAccentFill else s.faint),
        )
    }
}

@Composable
fun SwitchRow(title: String, subtitle: String?, on: Boolean, onToggle: () -> Unit, icon: ImageVector? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onToggle).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = Story.colors.muted)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Story.colors.faint)
        }
        StorySwitch(on, large = true)
    }
}

/** 48dp icon button used in top bars. */
@Composable
fun BarIcon(icon: ImageVector, description: String, onClick: () -> Unit, badge: Boolean = false) {
    Box {
        IconButton(onClick = onClick) { Icon(icon, description) }
        if (badge) Box(Modifier.align(Alignment.TopEnd).offset((-10).dp, 12.dp).size(7.dp).clip(CircleShape).background(Story.colors.accent))
    }
}

/** App bar row: 64dp, leading icon, title, actions. */
@Composable
fun StoryTopBar(title: @Composable RowScope.() -> Unit, leading: @Composable () -> Unit, actions: @Composable RowScope.() -> Unit = {}, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        leading()
        Row(Modifier.weight(1f).padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) { title() }
        actions()
    }
}

@Composable
fun TitleText(text: String, size: Int = 20) {
    Text(text, style = MaterialTheme.typography.titleLarge.copy(fontSize = size.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Bottom sheet with the prototype's 28dp corners and drag handle. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorySheet(onDismiss: () -> Unit, state: SheetState = rememberModalBottomSheetState(), content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = state,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = Story.colors.surface,
        dragHandle = { Box(Modifier.padding(vertical = 12.dp).size(32.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Story.colors.faint.copy(alpha = 0.6f))) },
        content = content,
    )
}

@Composable
fun SheetTitle(text: String, sub: String? = null) {
    Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp)) {
        Text(text, style = MaterialTheme.typography.titleLarge)
        if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium, color = Story.colors.muted, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
fun RadioDot(on: Boolean) {
    val s = Story.colors
    Box(Modifier.size(20.dp).clip(CircleShape).border(2.dp, if (on) s.accent else s.faint, CircleShape), contentAlignment = Alignment.Center) {
        if (on) Box(Modifier.size(9.dp).clip(CircleShape).background(s.accent))
    }
}

/** Shimmering placeholder rows shown while a list loads for the first time. */
@Composable
fun SkeletonList(rows: Int = 7, modifier: Modifier = Modifier) {
    val s = Story.colors
    val t = rememberInfiniteTransition(label = "shimmer")
    val x by t.animateFloat(-400f, 800f, infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart), label = "x")
    val brush = Brush.linearGradient(listOf(s.lineSoft, s.line, s.lineSoft), start = androidx.compose.ui.geometry.Offset(x, 0f), end = androidx.compose.ui.geometry.Offset(x + 400f, 0f))
    val widths = listOf(0.55f to 0.3f, 0.7f to 0.4f, 0.45f to 0.25f, 0.62f to 0.35f, 0.5f to 0.28f, 0.66f to 0.38f, 0.58f to 0.33f)
    Column(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Box(Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(12.dp)).background(brush))
        repeat(rows) { i ->
            val (a, b) = widths[i % widths.size]
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(44.dp).clip(CircleShape).background(brush))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.fillMaxWidth(a).height(11.dp).clip(RoundedCornerShape(6.dp)).background(brush))
                    Box(Modifier.fillMaxWidth(b).height(9.dp).clip(RoundedCornerShape(5.dp)).background(brush))
                }
            }
        }
    }
}

/** Centered empty state with icon, title, message and optional action. */
@Composable
fun EmptyState(icon: ImageVector, title: String, message: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, null, Modifier.size(40.dp), tint = Story.colors.faint.copy(alpha = 0.7f))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(message, style = MaterialTheme.typography.bodyMedium, color = Story.colors.faint, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (action != null) AccentButton(action, onAction, height = 44.dp, modifier = Modifier.padding(top = 6.dp))
    }
}

/** Soft-ended horizontal rule (Nocturne rules fade out over 48dp). */
@Composable
fun FadeRule(modifier: Modifier = Modifier) {
    val c = Story.colors.line
    Box(modifier.fillMaxWidth().height(1.dp).background(Brush.horizontalGradient(0f to Color.Transparent, 0.15f to c, 0.85f to c, 1f to Color.Transparent)))
}

@Composable
fun TextLinkButton(text: String, onClick: () -> Unit, icon: ImageVector? = null, enabled: Boolean = true) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.graphicsLayer { alpha = if (enabled) 1f else 0.4f }) {
        if (icon != null) { Icon(icon, null, Modifier.size(16.dp), tint = Story.colors.accentText); Spacer(Modifier.width(5.dp)) }
        Text(text, color = Story.colors.accentText, style = MaterialTheme.typography.labelLarge)
    }
}
