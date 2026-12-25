package com.storyanalyser.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.storyanalyser.R
import com.storyanalyser.domain.RelationType
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Nocturne design tokens (from the prototype's styles.css). */
object Nocturne {
    val bg = Color(0xFF161826)
    val surface = Color(0xFF232532)
    val text = Color(0xFFE9E9ED)
    val accent = Color(0xFF9184D9)
    val n100 = Color(0xFFF3F5FE); val n200 = Color(0xFFE4E7F5); val n300 = Color(0xFFCFD3E5); val n400 = Color(0xFFB2B6CA)
    val n500 = Color(0xFF9397AB); val n600 = Color(0xFF75798C); val n700 = Color(0xFF595D6C); val n800 = Color(0xFF3F424D)
    val n900 = Color(0xFF292B31)
    val a100 = Color(0xFFF5F4FF); val a200 = Color(0xFFE7E5FE); val a300 = Color(0xFFD2CEFD); val a400 = Color(0xFFB5ABFC)
    val a500 = Color(0xFF968AE0); val a600 = Color(0xFF796CBF); val a700 = Color(0xFF5D5294); val a800 = Color(0xFF423A6A)
    val a900 = Color(0xFF2B2741)
    val section = Color(0xFF262A60); val sectionGlow = Color(0xFF353B80); val sectionGhost = Color(0xFF4C5397)
}

/**
 * The roles the screens use. Built from the Nocturne ramps, or derived from the Material You
 * scheme when dynamic colour is on, so every screen restyles consistently.
 */
@Immutable
data class StoryColors(
    val bg: Color,
    val surface: Color,
    val text: Color,
    /** secondary text */
    val muted: Color,
    /** tertiary text, captions */
    val faint: Color,
    /** hairlines and card edges */
    val line: Color,
    val lineSoft: Color,
    val accent: Color,
    /** accent used for text on dark grounds (passes body-text contrast) */
    val accentText: Color,
    /** tinted fills: chips, tags */
    val accentTint: Color,
    val accentEdge: Color,
    val accentFill: Color,
    val onAccentFill: Color,
    val section: Color,
    val sectionGlow: Color,
    val danger: Color,
    val isDark: Boolean,
)

val NocturneColors = StoryColors(
    bg = Nocturne.bg, surface = Nocturne.surface, text = Nocturne.text, muted = Nocturne.n400, faint = Nocturne.n500,
    line = Nocturne.n800, lineSoft = Nocturne.n900, accent = Nocturne.accent, accentText = Nocturne.a300,
    accentTint = Nocturne.a900, accentEdge = Nocturne.a700, accentFill = Nocturne.a800, onAccentFill = Nocturne.a100,
    section = Nocturne.section, sectionGlow = Nocturne.sectionGlow, danger = Color(0xFFF47C6E), isDark = true,
)

private fun fromScheme(s: ColorScheme, dark: Boolean) = StoryColors(
    bg = s.background, surface = s.surfaceContainerHigh, text = s.onSurface, muted = s.onSurfaceVariant,
    faint = s.onSurfaceVariant.copy(alpha = 0.75f), line = s.outlineVariant, lineSoft = s.surfaceContainer,
    accent = s.primary, accentText = if (dark) s.primary else s.primary, accentTint = s.secondaryContainer.copy(alpha = 0.6f).compositeOver(s.background),
    accentEdge = s.outline, accentFill = s.primaryContainer, onAccentFill = s.onPrimaryContainer, section = s.tertiaryContainer,
    sectionGlow = s.tertiary.copy(alpha = 0.5f).compositeOver(s.background), danger = s.error, isDark = dark,
)

val LocalStoryColors = staticCompositionLocalOf { NocturneColors }

object Story {
    val colors: StoryColors @Composable get() = LocalStoryColors.current
}

val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_italic, FontWeight.Normal, FontStyle.Italic),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
)

private val typography = Typography().let { t ->
    fun TextStyle.inter(w: FontWeight = FontWeight.Normal) = copy(fontFamily = Inter, fontWeight = w)
    t.copy(
        displaySmall = t.displaySmall.inter(FontWeight.Medium),
        headlineMedium = t.headlineMedium.inter(FontWeight.Medium),
        headlineSmall = t.headlineSmall.inter(FontWeight.Medium).copy(fontSize = 26.sp),
        titleLarge = t.titleLarge.inter(FontWeight.Medium).copy(fontSize = 20.sp),
        titleMedium = t.titleMedium.inter(FontWeight.Medium).copy(fontSize = 15.sp),
        titleSmall = t.titleSmall.inter(FontWeight.Medium),
        bodyLarge = t.bodyLarge.inter().copy(fontSize = 14.5.sp, lineHeight = 22.sp),
        bodyMedium = t.bodyMedium.inter().copy(fontSize = 14.sp),
        bodySmall = t.bodySmall.inter().copy(fontSize = 12.sp),
        labelLarge = t.labelLarge.inter(FontWeight.Medium).copy(fontSize = 13.sp),
        labelMedium = t.labelMedium.inter(FontWeight.Medium).copy(fontSize = 12.sp),
        labelSmall = t.labelSmall.inter().copy(fontSize = 11.sp),
    )
}

enum class ThemeChoice { NOCTURNE, MATERIAL_YOU }

@Composable
fun StoryTheme(choice: ThemeChoice, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val dynamic = choice == ThemeChoice.MATERIAL_YOU && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val scheme = if (dynamic) {
        if (systemDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        darkColorScheme(
            primary = Nocturne.accent, onPrimary = Nocturne.bg, primaryContainer = Nocturne.a800, onPrimaryContainer = Nocturne.a100,
            secondary = Nocturne.a300, onSecondary = Nocturne.bg, secondaryContainer = Nocturne.a900, onSecondaryContainer = Nocturne.a200,
            tertiary = Nocturne.sectionGhost, tertiaryContainer = Nocturne.section,
            background = Nocturne.bg, onBackground = Nocturne.text, surface = Nocturne.bg, onSurface = Nocturne.text,
            surfaceVariant = Nocturne.n900, onSurfaceVariant = Nocturne.n400, surfaceContainerLowest = Color(0xFF12131E),
            surfaceContainerLow = Color(0xFF1B1D2B), surfaceContainer = Color(0xFF1F212E), surfaceContainerHigh = Nocturne.surface,
            surfaceContainerHighest = Color(0xFF2A2C3A), outline = Nocturne.n700, outlineVariant = Nocturne.n800,
            inverseSurface = Nocturne.n200, inverseOnSurface = Nocturne.n900, inversePrimary = Nocturne.a700,
            error = Color(0xFFF47C6E), scrim = Color.Black,
        )
    }
    val colors = if (dynamic) fromScheme(scheme, systemDark) else NocturneColors
    CompositionLocalProvider(LocalStoryColors provides colors) {
        MaterialTheme(colorScheme = scheme, typography = typography) {
            // Text without an explicit colour uses the theme's text colour (not the platform default).
            CompositionLocalProvider(
                androidx.compose.material3.LocalContentColor provides colors.text,
                androidx.compose.material3.LocalTextStyle provides typography.bodyMedium,
                content = content,
            )
        }
    }
}

// ---- relationship and character colours -----------------------------------------------------------

/** Edge colours per relationship category (prototype's OKLCH values, converted to sRGB). */
fun RelationType.color(): Color = when (this) {
    RelationType.FAMILY -> Color(0xFFE5B568)
    RelationType.ROMANCE -> Color(0xFFEB8AB9)
    RelationType.FRIEND -> Color(0xFF73D0B1)
    RelationType.ACQUAINTANCE -> Color(0xFF82A8E6)
    RelationType.RIVAL -> Color(0xFFF07968)
    RelationType.NEUTRAL -> Color(0xFF9B9DAE)
}

/** OKLCH → sRGB, used to give every character a stable hue like the prototype's avatars. */
fun oklch(l: Double, c: Double, hDeg: Double): Color {
    val h = Math.toRadians(hDeg)
    val a = c * cos(h); val b = c * sin(h)
    val l1 = (l + 0.3963377774 * a + 0.2158037573 * b).pow(3)
    val m1 = (l - 0.1055613458 * a - 0.0638541728 * b).pow(3)
    val s1 = (l - 0.0894841775 * a - 1.2914855480 * b).pow(3)
    fun gamma(x: Double): Float {
        val v = x.coerceIn(0.0, 1.0)
        return (if (v <= 0.0031308) 12.92 * v else 1.055 * v.pow(1 / 2.4) - 0.055).toFloat().coerceIn(0f, 1f)
    }
    return Color(
        gamma(4.0767416621 * l1 - 3.3077115913 * m1 + 0.2309699292 * s1),
        gamma(-1.2684380046 * l1 + 2.6097574011 * m1 - 0.3413193965 * s1),
        gamma(-0.0041960863 * l1 - 0.7034186147 * m1 + 1.7076147010 * s1),
    )
}

@Immutable
data class AvatarColors(val bg: Color, val fg: Color, val ring: Color, val tag: Color, val glow: Color)

private val avatarCache = HashMap<Int, AvatarColors>()

/** Stable colours per character: hue from the key (or the game's colour if it declares one). */
fun avatarColors(key: String, declared: String? = null): AvatarColors {
    val hue = declared?.let { hueOf(it) } ?: ((key.hashCode() and 0x7fffffff) % 360)
    return synchronized(avatarCache) {
        avatarCache.getOrPut(hue) {
            val h = hue.toDouble()
            AvatarColors(oklch(0.34, 0.06, h), oklch(0.92, 0.05, h), oklch(0.62, 0.10, h), oklch(0.86, 0.09, h), oklch(0.55, 0.12, h).copy(alpha = 0.3f))
        }
    }
}

private fun hueOf(hex: String): Int? = runCatching {
    var h = hex.removePrefix("#")
    if (h.length == 3 || h.length == 4) h = h.take(3).map { "$it$it" }.joinToString("")
    val v = h.take(6).toLong(16)
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(android.graphics.Color.rgb(((v shr 16) and 0xFF).toInt(), ((v shr 8) and 0xFF).toInt(), (v and 0xFF).toInt()), hsv)
    hsv[0].roundToInt()
}.getOrNull()

fun initials(name: String): String {
    val parts = name.replace(Regex("[^\\p{L}\\p{N} ]"), " ").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        parts.isEmpty() -> "?"
        parts.size == 1 -> parts[0].take(if (parts[0].length <= 2) 2 else 1).uppercase()
        else -> (parts[0].take(1) + parts.last().take(1)).uppercase()
    }
}
