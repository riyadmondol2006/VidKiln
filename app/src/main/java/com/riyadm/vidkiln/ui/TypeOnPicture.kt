package com.riyadm.vidkiln.ui

import android.content.Context
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.key.Key as Press
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.riyadm.vidkiln.engine.Fonts
import com.riyadm.vidkiln.engine.TextPainter
import com.riyadm.vidkiln.model.*
import kotlinx.coroutines.delay
import java.text.BreakIterator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The text being typed, shared by the picture and the panel. The engine draws the letters; this only knows the text and where the cursor is.
 * It lives outside the composition because the keyboard can change the editor layout, which builds the panel again.
 */
object Typing {
    private const val HINT = "Type here"
    var id by mutableStateOf<String?>(null); private set
    var value by mutableStateOf(TextFieldValue()); private set
    /** Goes up when a tap asks for the keyboard. */
    var wake by mutableIntStateOf(0)
    /** Where a double tap opened the text, in canvas fractions, so the cursor starts under the finger. */
    var from: Offset? = null
    private var had = false

    fun on(m: EditorModel) = m.tool == "text" && id != null && id == m.item?.id
    /** Starts with [i], or carries on when it is already open. */
    fun open(i: Item) { if (id == i.id) return; val t = i.text?.text.orEmpty(); id = i.id; value = TextFieldValue(t, TextRange(t.length)); had = t.isNotBlank() }
    fun close(m: EditorModel, was: String) {
        if (id != was) return; val i = m.project.find(was); id = null; from = null; m.done(); m.player.setProject(m.project)
        if (had && i != null && i.text?.text.isNullOrBlank() && m.tool != "textstyle") m.snack = Snack("The text was empty, so it was removed.")
    }
    /** Takes over a change made elsewhere, such as undo. */
    fun sync(i: Item) { val t = i.text?.text.orEmpty(); if (id == i.id && value.text != t) value = TextFieldValue(t, TextRange(value.selection.end.coerceAtMost(t.length))) }

    fun put(m: EditorModel, n: TextFieldValue) {
        val i = m.project.find(id) ?: return; if (n.text == value.text) { value = n; return }; if (i.locked) { m.snack = Snack("Unlock the item before changing it."); return }
        value = n; if (m.time < i.start || m.time >= i.end) m.player.seek(i.start); m.edit("Edit text", "text") { p -> p.update(i.id) { o -> Captions.retype(o, n.text) } }; if (!m.player.playing.value) show(m)
    }
    fun select(a: Int, b: Int = a) { val n = value.text.length; value = value.copy(selection = TextRange(a.coerceIn(0, n), b.coerceIn(0, n)), composition = null) }

    /** The item as it looks while it is typed: standing still, every word in sight, and with a hint while it is empty. */
    fun calm(i: Item): Item { val s = i.text ?: return i; val c = i.copy(animIn = null, animOut = null, animLoop = null, words = emptyList(), hidden = false); return if (s.text.isNotEmpty()) c else TextKeys.drop(c).copy(text = (i.styled(0) ?: s).let { q -> q.copy(text = HINT, color = dim(q.color), gradient = null) }) }
    private fun dim(c: Int) = (((c ushr 24).let { a -> if (a < 40) 255 else a } * 45 / 100) shl 24) or (c and 0xFFFFFF)
    /** [i], or its still version while it is being typed. */
    fun seen(m: EditorModel, i: Item): Item = if (on(m) && i.id == id) calm(i) else i
    fun show(m: EditorModel) { val i = id ?: return; m.player.setProject(m.project.update(i, ::calm)) }
}

/**
 * Where each character sits inside a text box, in pixels of a canvas [canvasW] wide. It repeats the sums of [TextPainter], which draws the text,
 * and is only asked for the cursor: a small difference moves the cursor a little and never the picture.
 */
@android.annotation.SuppressLint("WrongConstant")  // style bits are combined by hand
class TypeLayout(ctx: Context, painter: TextPainter, s: TextStyle, canvasW: Int, ref: Int) {
    private val px = (s.size * ref).coerceIn(4f, 4000f)
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = px; typeface = Fonts.get(ctx, s.font); if (s.bold || s.italic) { val st = (if (s.bold) Typeface.BOLD else 0) or (if (s.italic) Typeface.ITALIC else 0); typeface = Typeface.create(typeface, st); isFakeBoldText = s.bold && !typeface.isBold; if (s.italic && !typeface.isItalic) textSkewX = -.22f }
        letterSpacing = s.spacing
    }
    /** Position in the shown text for every position in the typed one: capitals can add letters and vertical text adds line breaks. */
    private val map: IntArray; private val shown: String
    private val l: StaticLayout; private val pad: Float; private val arc = abs(s.curve) > .01f; private val up = s.curve > 0; private val r: Float; private val edge: Float
    val w: Float; val h: Float; private val count = s.text.length

    init {
        val big = if (s.caps) s.text.uppercase() else s.text; val a = if (big.length == s.text.length) IntArray(s.text.length + 1) { it } else IntArray(s.text.length + 1) { s.text.substring(0, it).uppercase().length.coerceAtMost(big.length) }
        if (s.vertical) { val v = IntArray(big.length + 1); val b = StringBuilder(); var o = 0
            big.split('\n').forEachIndexed { k, line -> if (k > 0) { v[o++] = b.length; b.append('\n') }; painter.clusters(line).forEachIndexed { q, c -> if (q > 0) b.append('\n'); for (x in c.indices) v[o + x] = b.length + x; o += c.length; b.append(c) }; v[o] = b.length }
            shown = b.toString().ifEmpty { " " }; map = IntArray(a.size) { v[a[it]] } } else { shown = big.ifEmpty { " " }; map = a }
        val maxW = (s.wrap * canvasW).toInt().coerceIn(16, 6000); val want = ceil(Layout.getDesiredWidth(shown, paint)).toInt() + 2; val lw = if (s.bgWide) maxW else min(want, maxW)
        l = StaticLayout.Builder.obtain(shown, 0, shown.length, paint, max(1, lw)).setAlignment(when (s.align) { 0 -> Layout.Alignment.ALIGN_NORMAL; 2 -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_CENTER }).setIncludePad(false).setLineSpacing(0f, s.leading).apply { if (s.align == 3) setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD) }.build()
        pad = px * max(.12f, max(if (s.outline != null) s.outlineW + .06f else 0f, max(if (s.shadow != null) s.shadowBlur + s.shadowDist + .05f else 0f, max(if (s.glow != null) s.glowR * 1.3f else 0f, if (s.bg != null) s.bgPad + .02f else 0f)))) + if (s.italic) px * .15f else 0f
        edge = pad + l.height
        if (arc) { val lw2 = l.width.toFloat().coerceAtLeast(1f); val ang = abs(s.curve) * 2 * PI.toFloat() * .97f; r = lw2 / ang; val half = min(ang / 2, PI.toFloat()); val hw = if (half >= PI / 2) r else r * sin(half); w = ceil(2 * hw + edge * 2); h = ceil(r * (1 - cos(half)) + edge * 2) }
        else { r = 0f; w = ceil(l.width + pad * 2); h = ceil(l.height + pad * 2) }
    }
    private fun line(o: Int) = l.getLineForOffset(o)

    /** The cursor before character [i], as top x y and bottom x y inside the box. */
    fun caret(i: Int): FloatArray {
        val o = map[i.coerceIn(0, count)]; val k = line(o); val up0 = -paint.ascent(); val low = paint.descent()
        if (!arc) { val x = pad + l.getPrimaryHorizontal(o).coerceIn(0f, l.width.toFloat()); val y = pad + l.getLineBaseline(k); val lean = if (paint.textSkewX != 0f || paint.typeface?.isItalic == true) .2f else 0f; return floatArrayOf(x + up0 * lean, y - up0, x - low * lean, y + low) }
        val a = l.getLineStart(k); val t = shown.substring(a, l.getLineEnd(k)).trimEnd(); val dy = l.getLineBaseline(k) - l.getLineBaseline(0).toFloat(); val rr = max(4f, if (up) r - dy + l.height / 2f else r + dy); val tw = paint.measureText(t); val run = paint.measureText(t, 0, (o - a).coerceIn(0, t.length)); val x = if (l.getParagraphDirection(k) < 0) tw - run else run
        val cy = if (up) edge + r else h - edge - r; val turn = (x - tw / 2) / rr; val th = if (up) -PI.toFloat() / 2 + turn else PI.toFloat() / 2 - turn; val base = if (up) rr else rr + px * .7f; val top = if (up) base + up0 else base - up0; val bot = if (up) base - low else base + low
        return floatArrayOf(w / 2 + top * cos(th), cy + top * sin(th), w / 2 + bot * cos(th), cy + bot * sin(th))
    }
    /** The outline of the characters from [a] to [b]. */
    fun marks(a: Int, b: Int): Path {
        val p = Path(); val u = min(a, b).coerceIn(0, count); val v = max(a, b).coerceIn(0, count); if (u == v) return p
        if (!arc) { l.getSelectionPath(map[u], map[v], p); p.offset(pad, pad); return p }
        for (i in u until v) { val c = caret(i); val d = caret(i + 1); if (line(map[i]) != line(map[i + 1])) continue; p.moveTo(c[0], c[1]); p.lineTo(d[0], d[1]); p.lineTo(d[2], d[3]); p.lineTo(c[2], c[3]); p.close() }; return p
    }
    /** The place between characters nearest to a point in the box. */
    fun at(x: Float, y: Float): Int {
        if (arc) return whole((0..count).minBy { i -> val c = caret(i); hypot((c[0] + c[2]) / 2 - x, (c[1] + c[3]) / 2 - y) })
        val o = l.getOffsetForHorizontal(l.getLineForVertical((y - pad).toInt()), x - pad); return whole(map.indexOfFirst { it >= o }.let { if (it < 0) count else it })
    }
    private val source = s.text
    /** Never inside an emoji or a letter with marks. */
    private fun whole(i: Int): Int { if (i <= 0 || i >= count) return i.coerceIn(0, count); val b = BreakIterator.getCharacterInstance(); b.setText(source); return if (b.isBoundary(i)) i else b.preceding(i).coerceAtLeast(0) }
    fun word(i: Int): Pair<Int, Int> { if (count == 0) return 0 to 0; val b = BreakIterator.getWordInstance(); b.setText(source); val k = i.coerceIn(0, count - 1); val e = b.following(k).let { if (it == BreakIterator.DONE) count else it }; val a = b.previous().let { if (it == BreakIterator.DONE) 0 else it }; return if (source.substring(a, e).isBlank() && i > 0 && k == i) word(i - 1).let { q -> if (q.second == a) q else a to e } else a to e }
    /** One line up or down from [i], staying as close as possible to the same column. */
    fun step(i: Int, by: Int): Int { val k = line(map[i.coerceIn(0, count)]) + by; if (k < 0) return 0; if (k >= l.lineCount) return count; val c = caret(i); val d = l.getLineBaseline(k) + paint.ascent() / 2; return if (arc) at((c[0] + c[2]) / 2, (c[1] + c[3]) / 2 + (d - l.getLineBaseline(k - by))) else at((c[0] + c[2]) / 2, pad + d) }
    fun ends(i: Int, last: Boolean): Int { val k = line(map[i.coerceIn(0, count)]); val o = if (last) l.getLineEnd(k).let { e -> if (e > 0 && k < l.lineCount - 1 || e > 0 && shown.getOrNull(e - 1) == '\n') e - 1 else e } else l.getLineStart(k); return whole(map.indexOfFirst { it >= o }.let { if (it < 0) count else it }) }
}

/** The layout of the typed text and how its box lies on the picture. [q] holds the corners in canvas fractions, clockwise from the top left. */
class Typed(val lay: TypeLayout, val q: FloatArray) {
    fun matrix(sw: Float, sh: Float): Matrix? { val m = Matrix(); return if (m.setPolyToPoly(floatArrayOf(0f, 0f, lay.w, 0f, lay.w, lay.h, 0f, lay.h), 0, FloatArray(8) { i -> q[i] * if (i % 2 == 0) sw else sh }, 0, 4)) m else null }
    /** The cursor on a picture of [sw] x [sh] pixels: top x y, bottom x y. */
    fun caret(i: Int, sw: Float, sh: Float): FloatArray? { val m = matrix(sw, sh) ?: return null; val c = lay.caret(i); m.mapPoints(c); return c.takeIf { v -> v.all { it.isFinite() } } }
    fun bounds(sw: Float, sh: Float): Rect { val x = listOf(q[0], q[2], q[4], q[6]); val y = listOf(q[1], q[3], q[5], q[7]); return Rect(x.min() * sw, y.min() * sh, x.max() * sw, y.max() * sh) }

    /** A tap at [o]. Returns false when it missed the text by more than [reach]. */
    fun tap(o: Offset, sw: Float, sh: Float, reach: Float, twice: Boolean): Boolean {
        val m = matrix(sw, sh) ?: return false; val inv = Matrix(); if (!m.invert(inv)) return false; val f = floatArrayOf(o.x, o.y); inv.mapPoints(f); val near = floatArrayOf(f[0].coerceIn(0f, lay.w), f[1].coerceIn(0f, lay.h)); val on = near.copyOf(); m.mapPoints(on)
        if (hypot(on[0] - o.x, on[1] - o.y) > reach) return false; if (Typing.value.text.isEmpty()) Typing.select(0) else { val i = lay.at(near[0], near[1]); if (twice) lay.word(i).let { (a, b) -> Typing.select(a, b) } else Typing.select(i) }; Typing.wake++; return true
    }
}

/** Takes the keyboard for the text on the picture. Nothing of it can be seen: letters come from the engine and the cursor from [drawTyping]. */
@Composable fun BoxScope.TypeField(m: EditorModel, it: Item, t: Typed?, playing: Boolean, w: Float, h: Float) {
    val focus = remember { FocusRequester() }; val board = LocalSoftwareKeyboardController.current; val den = LocalDensity.current; val id = it.id; val now by rememberUpdatedState(t)
    DisposableEffect(id) { onDispose { Typing.close(m, id) } }
    LaunchedEffect(id) { m.player.pause(); if (m.time < it.start || m.time >= it.end) m.player.seek(it.start); delay(120); runCatching { focus.requestFocus() }; board?.show() }
    LaunchedEffect(Typing.wake) { if (Typing.wake > 0) { runCatching { focus.requestFocus() }; board?.show() } }
    LaunchedEffect(it.text?.text) { m.project.find(it.id)?.let(Typing::sync) }  // the item of this drawing can be a letter behind fast typing, and going back to it would leave the cursor there
    LaunchedEffect(m.project, playing) { if (playing) m.player.setProject(m.project) else Typing.show(m) }
    LaunchedEffect(t != null) { val o = Typing.from; if (o != null && t != null) { Typing.from = null; if (Typing.value.text.isNotEmpty()) t.matrix(1f, 1f)?.let { x -> val inv = Matrix(); if (x.invert(inv)) { val f = floatArrayOf(o.x, o.y); inv.mapPoints(f); Typing.select(t.lay.at(f[0], f[1])) } } } }
    val b = t?.bounds(w, h) ?: Rect(0f, 0f, w, h); val left = b.left.coerceIn(0f, w); val top = b.top.coerceIn(0f, h); val dp = with(den) { max(1f, b.right.coerceIn(0f, w) - left).toDp() to max(1f, b.bottom.coerceIn(0f, h) - top).toDp() }
    /** Up, down, home and end follow the lines on the picture, not those of the field nobody sees. */
    fun go(e: KeyEvent): Boolean {
        if (e.type != KeyEventType.KeyDown) return false; val lay = now?.lay ?: return false; val v = Typing.value; if (v.text.isEmpty()) return false; val at = v.selection.end
        val to = when (e.key) { Press.DirectionUp -> lay.step(at, -1); Press.DirectionDown -> lay.step(at, 1); Press.MoveHome -> if (e.isCtrlPressed) 0 else lay.ends(at, false); Press.MoveEnd -> if (e.isCtrlPressed) v.text.length else lay.ends(at, true); else -> return false }
        Typing.select(if (e.isShiftPressed) v.selection.start else to, to); return true
    }
    val clear = remember { TextSelectionColors(Color.Transparent, Color.Transparent) }; val place: Modifier = Modifier.align(Alignment.TopStart).offset { IntOffset(left.roundToInt(), top.roundToInt()) }.size(dp.first, dp.second).alpha(0f).focusRequester(focus).onPreviewKeyEvent(::go).semantics { contentDescription = "Text on the picture" }
    CompositionLocalProvider(LocalTextSelectionColors provides clear) { BasicTextField(Typing.value, { n -> Typing.put(m, n) }, place, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), cursorBrush = SolidColor(Color.Transparent)) }
}

private val Caret = Color(0xFFFF6A3D)
/** Selected words, the part the keyboard is still composing, and the cursor. */
fun DrawScope.drawTyping(t: Typed, blink: Boolean) {
    val m = t.matrix(size.width, size.height) ?: return; val v = Typing.value; val s = v.selection
    if (v.text.isNotEmpty() && !s.collapsed) drawPath(t.lay.marks(s.min, s.max).apply { transform(m) }.asComposePath(), Caret.copy(alpha = .38f))
    v.composition?.takeIf { !it.collapsed && v.text.isNotEmpty() && it.max <= v.text.length }?.let { c -> for (i in c.min until c.max) { val a = t.lay.caret(i); val b = t.lay.caret(i + 1); if (abs(a[3] - b[3]) > t.lay.h * .02f && abs(a[2] - b[2]) > t.lay.w * .3f) continue; val f = floatArrayOf(a[2], a[3], b[2], b[3]); m.mapPoints(f); drawLine(Color.White.copy(.85f), Offset(f[0], f[1]), Offset(f[2], f[3]), 1.5.dp.toPx()) } }
    if (!blink && s.collapsed) return; val c = t.caret(if (v.text.isEmpty()) 0 else s.end, size.width, size.height) ?: return; val a = Offset(c[0], c[1]); val b = Offset(c[2], c[3])
    drawLine(Color.Black.copy(.5f), a, b, 4.5.dp.toPx(), StrokeCap.Round); drawLine(Caret, a, b, 2.5.dp.toPx(), StrokeCap.Round)
}
