package com.storyanalyser.ui.story

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.storyanalyser.StoryApp
import com.storyanalyser.data.reading.GameScreens
import com.storyanalyser.data.reading.StorySetup
import com.storyanalyser.image.GameImage
import com.storyanalyser.image.GameVideoFrame
import com.storyanalyser.parser.renpy.screen.Colors
import com.storyanalyser.parser.renpy.screen.El
import com.storyanalyser.parser.renpy.screen.Placed
import com.storyanalyser.parser.renpy.screen.StageField
import com.storyanalyser.parser.renpy.screen.StageState
import com.storyanalyser.parser.renpy.screen.TextSizer
import com.storyanalyser.ui.GameCtx
import com.storyanalyser.ui.components.BarIcon
import com.storyanalyser.ui.theme.Story
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

private val TAG = Regex("""\{(/?)([a-z_#]*)(?:=([^{}]*))?\}""", RegexOption.IGNORE_CASE)
private val COLOR_TAG = Regex("""\{/?color(?:=[^{}]*)?\}""")
internal fun plainText(t: String) = t.replace(TAG, "").replace("{{", "{").trim()

/** Texts of a game's screen with the game's fonts, measured in the game's own pixels. */
private class GameText(private val fonts: Map<String, FontFamily>, private val measurer: TextMeasurer) {
    private val done = object : LinkedHashMap<Any, TextLayoutResult>() { override fun removeEldestEntry(e: MutableMap.MutableEntry<Any, TextLayoutResult>?) = size > 400 }

    private fun num(v: Any?) = (v as? Number)?.toFloat()
    private fun color(v: Any?) = Colors.of(v)?.let { Color(it.toInt()) }

    private fun rich(text: String, size: Float): AnnotatedString = AnnotatedString.Builder().apply {
        val open = ArrayList<String>(); var at = 0
        fun put(s: String) = append(s.replace("{{", "{"))
        for (m in TAG.findAll(text)) {
            put(text.substring(at, m.range.first)); at = m.range.last + 1
            val (close, name, arg) = m.destructured
            if (close.isNotEmpty()) { if (open.lastOrNull() == name) { pop(); open.removeAt(open.size - 1) }; continue }
            val style = when (name) {
                "b" -> SpanStyle(fontWeight = FontWeight.Bold); "i" -> SpanStyle(fontStyle = FontStyle.Italic)
                "u" -> SpanStyle(textDecoration = TextDecoration.Underline); "s" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                "color" -> color(arg)?.let { SpanStyle(color = it) } ?: SpanStyle()
                "size" -> { val n = arg.trimStart('*').toFloatOrNull(); if (n == null) SpanStyle() else SpanStyle(fontSize = (if (arg.startsWith("*")) size * n else if (arg[0] in "+-") size + n else n).coerceIn(1f, 2000f).sp) }
                "font" -> SpanStyle(fontFamily = fonts[arg])
                "p" -> { append("\n"); null }
                else -> null
            } ?: continue
            pushStyle(style); open += name
        }
        put(text.substring(at))
    }.toAnnotatedString()

    @Synchronized
    fun lay(text: String, p: Map<String, Any?>, maxW: Double): TextLayoutResult {
        val w = maxW.coerceIn(1.0, 100_000.0).roundToInt()
        val look = listOf(p["size"], p["color"], p["font"], p["bold"], p["italic"], p["underline"], p["line_spacing"], p["textalign"], p["~outline"])
        return done.getOrPut(Triple(text, look, w)) {
            val size = (num(p["size"]) ?: 22f).coerceIn(1f, 2000f); val gap = num(p["line_spacing"]) ?: 0f
            val style = TextStyle(
                color = color(p["color"]) ?: Color.White, fontSize = size.sp, fontFamily = fonts[p["font"]] ?: fonts[com.storyanalyser.parser.renpy.screen.ScreenBook.DEFAULT_FONT],
                fontWeight = if (p["bold"] == true) FontWeight.Bold else null, fontStyle = if (p["italic"] == true) FontStyle.Italic else null,
                textDecoration = if (p["underline"] == true) TextDecoration.Underline else null,
                lineHeight = if (gap > 0) (size * 1.25f + gap).sp else TextUnit.Unspecified,
                textAlign = when { (num(p["textalign"]) ?: 0f) > .9f -> TextAlign.End; (num(p["textalign"]) ?: 0f) > .3f -> TextAlign.Center; else -> TextAlign.Start },
            )
            val t = rich(text, size)
            fun at(width: Int) = measurer.measure(t, style, constraints = Constraints(maxWidth = width), layoutDirection = LayoutDirection.Ltr, density = Density(1f, 1f))
            // the engine never breaks a word in two: a word wider than its place sticks out
            at(w).let { l -> val word = kotlin.math.ceil(l.multiParagraph.intrinsics.minIntrinsicWidth).toInt() + 1; if (word > w) at(word) else l }
        }
    }
    val sizer = TextSizer { t, p, w -> lay(t, p, w).size.let { it.width.toDouble() to it.height.toDouble() } }
}

/** What the game's screen shows for the words so far. */
private class Shot(val items: List<Placed>, val fields: List<StageField>, val state: StageState)

private class StageUi(val app: StoryApp, val gameId: Long, val set: GameScreens.Set, val text: GameText, private val scope: CoroutineScope) {
    val pictures = mutableStateMapOf<String, ImageBitmap>()
    private val asked = HashSet<String>()

    /** Loads a picture once; turning the page meanwhile doesn't stop it. */
    fun load(key: String, model: Any, width: Int) {
        if (!asked.add(key)) return
        scope.launch { fetch(key, model, width) }
    }

    /** Only the pictures of the page being looked at stay in memory: one can take 10 MB. */
    fun keep(keys: Set<String>) { asked.retainAll(keys); pictures.keys.filter { it !in keys }.forEach { pictures.remove(it) } }

    private suspend fun fetch(key: String, model: Any, width: Int) {
        val r = SingletonImageLoader.get(app).execute(ImageRequest.Builder(app).data(model).size(coil3.size.Size(width.coerceIn(64, 1600), coil3.size.Dimension.Undefined)).allowHardware(false).build())
        if (key in asked) (r as? SuccessResult)?.let { pictures[key] = it.image.toBitmap().asImageBitmap() }
    }
}

/**
 * The screen on which the game itself asks for names and relationships, drawn as in the game: its
 * buttons change pages, and the words on it are the ones being set.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GameScreenPanel(app: StoryApp, ctx: GameCtx, set: GameScreens.Set, blanks: List<StorySetup.Blank>, words: Map<String, String>, onWord: (String, String) -> Unit) {
    val s = Story.colors
    val fontResolver = LocalFontFamilyResolver.current
    val scope = rememberCoroutineScope()
    val ui = remember(set) {
        val fonts = set.book.fonts.mapNotNull { (n, f) -> runCatching { android.graphics.Typeface.createFromFile(f)!!; n to FontFamily(Font(f), Font(f, FontWeight.Bold)) }.getOrNull() }.toMap()
        StageUi(app, ctx.id, set, GameText(fonts, TextMeasurer(fontResolver, Density(1f, 1f), LayoutDirection.Ltr, 0)), scope)
    }
    var at by remember(set) { mutableIntStateOf(0) }
    val page = set.pages[at]
    var state by remember(set) { mutableStateOf(page.state) }
    var screen by remember(set) { mutableStateOf(page.screen) }
    var shot by remember(set) { mutableStateOf<Shot?>(null) }
    var editing by remember { mutableStateOf<StageField?>(null) }
    var full by remember { mutableStateOf(false) }
    val focus = remember(set) { HashMap<String, FocusRequester>() }
    val names = remember(blanks) { blanks.associateBy { it.name } }
    val own = words.toMap()

    LaunchedEffect(set, at, screen, state, own) {
        shot = withContext(Dispatchers.Default) {
            runCatching {
                val stage = set.stage(if (page.asks == null) own else own + ("" to (own[page.asks] ?: names[page.asks]?.default.orEmpty())))
                val (el, st) = stage.show(screen, state, page.args) ?: return@runCatching null
                val fields = stage.fields(screen, el, st).mapNotNull { f -> val n = page.asks ?: f.name; if (n in names) StageField(n, plainText(f.label.ifEmpty { if (page.asks != null) page.fields[0].label else "" })) else null }
                Shot(stage.place(el, ui.text.sizer), fields, st)
            }.onFailure { com.storyanalyser.core.io.Problems.report("Name screen", screen, com.storyanalyser.core.io.Problems.Kind.UNREAD, "This page can't be drawn", it, game = ctx.id) }.getOrNull()
        }
    }

    fun go(i: Int) { at = i; screen = set.pages[i].screen; state = set.pages[i].state }
    fun edit(f: StageField) { if (full) editing = f else runCatching { focus[f.name]?.requestFocus() } }
    fun tap(p: Placed) {
        val f = p.field
        if (f != null) { val n = page.asks ?: f.name; if (n in names) { edit(StageField(n, plainText(f.label))); return } }
        val here = shot?.fields.orEmpty()
        p.el.says.firstNotNullOfOrNull { w -> here.firstOrNull { it.name == w.name } }?.let { edit(it); return }
        val stage = set.stage(own); val now = shot?.state ?: state
        // "Edit": the word it is for is changed right here
        stage.opens(screen, p.acts, now).firstNotNullOfOrNull { n -> here.firstOrNull { it.name == n } }?.let { edit(it); return }
        stage.next(screen, p.acts, now)?.let { (to, st) -> screen = to; state = st; return }
        val next = stage.press(p.acts, now) ?: return
        // a button that gives one of the words its text
        val chosen = next.store.filter { (k, v) -> v is String && k.substringAfterLast('.') in names }
        chosen.forEach { (k, v) -> onWord(k.substringAfterLast('.'), v as String) }
        state = next.copy(store = next.store - chosen.keys)
        set.pages.indexOfFirst { it.screen == screen && it.state == state }.takeIf { it >= 0 }?.let { at = it }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GameStage(ui, page, shot, Modifier.fillMaxWidth().aspectRatio(set.book.width.toFloat() / set.book.height).clip(RoundedCornerShape(10.dp)), ::tap)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (set.pages.size > 1) {
                BarIcon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Previous page", { go((at + set.pages.size - 1) % set.pages.size) })
                Text("${at + 1} of ${set.pages.size}", style = MaterialTheme.typography.labelLarge)
                BarIcon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Next page", { go((at + 1) % set.pages.size) })
            }
            Text("Tap a word to change it", Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall, color = s.muted)
            BarIcon(Icons.Outlined.Fullscreen, "Full screen", { full = true })
        }
        // the same words at a size that can be read and typed
        shot?.fields.orEmpty().forEach { f -> names[f.name]?.let { b -> WordField(f, b, own[f.name] ?: b.default, Modifier.focusRequester(focus.getOrPut(f.name) { FocusRequester() })) { onWord(f.name, it) } } }
    }

    if (full) Dialog({ full = false }, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            val turned = maxHeight > maxWidth
            val w = if (turned) maxHeight else maxWidth; val h = if (turned) maxWidth else maxHeight
            Box(Modifier.requiredSize(w, h).rotate(if (turned) 90f else 0f), contentAlignment = Alignment.Center) {
                var zoom by remember { mutableFloatStateOf(1f) }; var pan by remember { mutableStateOf(Offset.Zero) }
                Box(Modifier.fillMaxSize().clipToBounds().pointerInput(Unit) {
                    detectTransformGestures { c, move, z, _ ->
                        val mid = Offset(size.width / 2f, size.height / 2f); val before = zoom
                        zoom = (zoom * z).coerceIn(1f, 6f)
                        val p = (pan - (c - mid)) * (zoom / before) + (c - mid) + move
                        val lx = size.width * (zoom - 1) / 2; val ly = size.height * (zoom - 1) / 2
                        pan = Offset(p.x.coerceIn(-lx, lx), p.y.coerceIn(-ly, ly))
                    }
                }, contentAlignment = Alignment.Center) {
                    val r = set.book.width.toFloat() / set.book.height
                    GameStage(ui, page, shot, Modifier.graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y }.aspectRatio(r, matchHeightConstraintsFirst = w / h > r), ::tap)
                }
                Box(Modifier.align(Alignment.TopEnd).padding(12.dp).background(Color.Black.copy(alpha = .5f), RoundedCornerShape(50))) { BarIcon(Icons.Outlined.Close, "Close", { full = false }) }
            }
        }
    }
    editing?.let { f ->
        val b = names[f.name] ?: return@let
        AlertDialog(
            onDismissRequest = { editing = null }, containerColor = s.surface,
            title = { Text(b.title(), style = MaterialTheme.typography.titleMedium) },
            text = { WordField(f, b, own[f.name] ?: b.default) { onWord(f.name, it) } },
            confirmButton = { TextButton({ editing = null }) { Text("Done", color = s.accentText) } },
        )
    }
}

@Composable
private fun WordField(f: StageField, b: StorySetup.Blank, value: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) = OutlinedTextField(
    value, onChange, singleLine = true, modifier = modifier.fillMaxWidth(),
    label = { Text(if (f.label.length > 2) f.label.trimEnd() + if (f.label.trimEnd().last().isLetterOrDigit()) " …" else "" else b.name.replace('_', ' ')) },
)

/** The picture itself: everything the screen holds, scaled to fit. */
@Composable
private fun GameStage(ui: StageUi, page: GameScreens.Page, shot: Shot?, modifier: Modifier, onTap: (Placed) -> Unit) {
    val book = ui.set.book
    val tap by rememberUpdatedState(onTap); val now by rememberUpdatedState(shot)
    val screen = LocalContext.current.resources.displayMetrics.let { max(it.widthPixels, it.heightPixels) }
    val behind = page.behind?.let { p -> "behind:" + p.path }
    LaunchedEffect(shot, behind) {
        if (shot != null) ui.keep((shot.items.mapNotNull { it.picture?.path } + listOfNotNull(behind)).toSet())
        page.behind?.let { p -> ui.load(behind!!, if (!p.video) GameImage(ui.gameId, p.path) else p.poster?.let { GameImage(ui.gameId, it) } ?: GameVideoFrame(ui.gameId, p.path), screen) }
        for (i in shot?.items.orEmpty()) i.picture?.let { ui.load(it.path, GameImage(ui.gameId, it.path), minOf(it.w, (i.w / book.width * screen).roundToInt().coerceAtLeast(64))) }
    }
    BoxWithConstraints(modifier.background(Color.Black)) {
        Canvas(Modifier.fillMaxSize().semantics { contentDescription = "The game's screen" }.pointerInput(Unit) {
            detectTapGestures { at ->
                val k = size.width / book.width.toFloat(); val x = at.x / k; val y = at.y / k; val near = 24.dp.toPx() / k
                // what lies under the finger, else the nearest thing: words are small on a phone
                now?.items.orEmpty().filter { (it.field != null || it.acts.isNotEmpty() || it.el.says.any { w -> now?.fields.orEmpty().any { f -> f.name == w.name } }) && it.picture == null && it.solid == null }.map { p ->
                    val dx = maxOf(p.x - x, 0.0, x - p.x - p.w); val dy = maxOf(p.y - y, 0.0, y - p.y - p.h)
                    p to Math.hypot(dx, dy)
                }.filter { it.second <= near }.minWithOrNull(compareBy({ it.second }, { it.first.w * it.first.h }))?.let { tap(it.first) }
            }
        }) {
            val k = size.width / book.width
            behind?.let { ui.pictures[it] }?.let { b -> cover(b) }
            scale(k, k, Offset.Zero) { for (p in shot?.items.orEmpty()) item(ui, p) }
        }
        if (shot == null) Text("Drawing the game's screen…", Modifier.align(Alignment.Center), color = Color.White.copy(alpha = .7f), style = MaterialTheme.typography.bodySmall)
    }
}

private fun DrawScope.cover(b: ImageBitmap) {
    val k = max(size.width / b.width, size.height / b.height)
    drawImage(b, dstOffset = IntOffset(((size.width - b.width * k) / 2).roundToInt(), ((size.height - b.height * k) / 2).roundToInt()), dstSize = IntSize((b.width * k).roundToInt(), (b.height * k).roundToInt()))
}

private fun DrawScope.item(ui: StageUi, p: Placed) {
    fun draw() = turned(p) {
        val at = Offset(p.x.toFloat(), p.y.toFloat()); val alpha = p.alpha.toFloat().coerceIn(0f, 1f)
        when {
            p.text != null -> {
                val t = ui.text.lay(p.text!!, p.el.p, p.w + 1)
                val bare = p.text!!.replace(COLOR_TAG, "") // an outline has one colour, whatever the words have
                (p.el.p["outlines"] as? List<*>)?.forEach { o ->
                    val l = o as? List<*> ?: return@forEach; val w = (l.getOrNull(0) as? Number)?.toFloat() ?: return@forEach
                    val c = Colors.of(l.getOrNull(1)) ?: return@forEach
                    val under = ui.text.lay(bare, p.el.p + ("color" to l[1]) + ("~outline" to true), p.w + 1)
                    val shift = Offset((l.getOrNull(2) as? Number)?.toFloat() ?: 0f, (l.getOrNull(3) as? Number)?.toFloat() ?: 0f)
                    drawText(under, topLeft = at + shift, alpha = alpha, drawStyle = if (w > 0) Stroke(w * 2, join = StrokeJoin.Round) else Fill)
                }
                drawText(t, topLeft = at, alpha = alpha, drawStyle = Fill)
                if (p.field != null) drawRect(Color.White.copy(alpha = .35f), Offset(at.x, at.y + p.h.toFloat() - 3), Size(max(p.w.toFloat(), 60f), 3f))
            }
            p.solid != null -> drawRect(Color(p.solid!!.toInt()), at, Size(p.w.toFloat(), p.h.toFloat()), alpha)
            p.picture != null -> ui.pictures[p.picture!!.path]?.let { b ->
                val f = p.frame
                if (f == null) drawImage(b, dstOffset = IntOffset(at.x.roundToInt(), at.y.roundToInt()), dstSize = IntSize(p.w.roundToInt(), p.h.roundToInt()), alpha = alpha)
                else nine(b, b.width / p.picture!!.w.toFloat(), f.left, f.top, f.right, f.bottom, at, p, alpha)
            }
        }
    }
    val c = p.clip
    if (c == null) draw() else if (c[2] > c[0] && c[3] > c[1]) clipRect(c[0].toFloat(), c[1].toFloat(), c[2].toFloat(), c[3].toFloat()) { draw() }
}

private inline fun DrawScope.turned(p: Placed, crossinline act: DrawScope.() -> Unit) =
    if (p.rotate == 0.0) act() else rotate(p.rotate.toFloat(), Offset((p.x + p.w / 2).toFloat(), (p.y + p.h / 2).toFloat())) { act() }

/** A picture whose corners keep their size; [r]: how much smaller than the game's file it was loaded. */
private fun DrawScope.nine(b: ImageBitmap, r: Float, l: Int, t: Int, rt: Int, bt: Int, at: Offset, p: Placed, alpha: Float) {
    val w = p.w.toFloat(); val h = p.h.toFloat()
    val fit = minOf(1f, w / (l + rt).coerceAtLeast(1), h / (t + bt).coerceAtLeast(1))
    val sx = listOf(0, (l * r).roundToInt(), b.width - (rt * r).roundToInt(), b.width); val sy = listOf(0, (t * r).roundToInt(), b.height - (bt * r).roundToInt(), b.height)
    val dx = listOf(0f, l * fit, w - rt * fit, w); val dy = listOf(0f, t * fit, h - bt * fit, h)
    for (i in 0..2) for (j in 0..2) {
        val sw = sx[i + 1] - sx[i]; val sh = sy[j + 1] - sy[j]
        val x0 = (at.x + dx[i]).roundToInt(); val y0 = (at.y + dy[j]).roundToInt(); val dw = (at.x + dx[i + 1]).roundToInt() - x0; val dh = (at.y + dy[j + 1]).roundToInt() - y0
        if (sw > 0 && sh > 0 && dw > 0 && dh > 0) drawImage(b, IntOffset(sx[i], sy[j]), IntSize(sw, sh), IntOffset(x0, y0), IntSize(dw, dh), alpha)
    }
}
