package com.riyadm.vidkiln.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import com.riyadm.vidkiln.model.Item
import com.riyadm.vidkiln.model.TextStyle
import java.io.File
import java.text.BreakIterator
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

object Fonts {
    private val cache = ConcurrentHashMap<String, Typeface>()
    fun userDir(c: Context) = File(c.filesDir, "fonts").apply { mkdirs() }
    fun bundled(c: Context): List<String> = c.assets.list("fonts")!!.filter { it.endsWith(".ttf") }.map { it.removeSuffix(".ttf") }.sorted()
    fun user(c: Context): List<String> = userDir(c).list()?.filter { it.endsWith(".ttf", true) || it.endsWith(".otf", true) }?.sorted() ?: emptyList()
    /** "" = system, "sys:serif" etc = system family, "user:file" = imported, otherwise a bundled name. */
    fun get(c: Context, name: String): Typeface = cache.getOrPut(name) {
        runCatching { when { name.isEmpty() -> Typeface.DEFAULT; name.startsWith("sys:") -> Typeface.create(name.drop(4), Typeface.NORMAL); name.startsWith("user:") -> Typeface.createFromFile(File(userDir(c), name.drop(5))); else -> Typeface.createFromAsset(c.assets, "fonts/$name.ttf") } }.getOrDefault(Typeface.DEFAULT)
    }
    fun forget(name: String) { cache.remove(name) }
}

/** Rasterises styled text. Style lengths are multiples of the font size, so text scales cleanly. */
@android.annotation.SuppressLint("WrongConstant")  // style bits are combined by hand
class TextPainter(private val ctx: Context) {
    class Out(val bitmap: Bitmap, val w: Int, val h: Int)
    private class Prep(val layout: StaticLayout, val pad: Float, val w: Int, val h: Int, val px: Float)

    private fun paint(s: TextStyle, px: Float) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = px; typeface = Fonts.get(ctx, s.font); if (s.bold || s.italic) { val st = (if (s.bold) 1 else 0) or (if (s.italic) 2 else 0); typeface = Typeface.create(typeface, st); isFakeBoldText = s.bold && !typeface.isBold; if (s.italic && !typeface.isItalic) textSkewX = -.22f }
        letterSpacing = s.spacing; isUnderlineText = s.underline; isStrikeThruText = s.strike
    }
    private fun shown(s: TextStyle): String { var t = if (s.caps) s.text.uppercase() else s.text; if (s.vertical) t = t.lines().joinToString("\n") { l -> clusters(l).joinToString("\n") }; return t.ifEmpty { " " } }

    private fun prep(s: TextStyle, canvasW: Int, ref: Int, scale: Float): Prep {
        val px = (s.size * ref * scale).coerceIn(4f, 4000f); val p = paint(s, px); val t = shown(s); val maxW = (s.wrap * canvasW * scale).toInt().coerceIn(16, 6000)
        val sp = SpannableString(t); for (x in s.spans) if (x.a < t.length && x.b > x.a) sp.setSpan(ForegroundColorSpan(x.color), x.a, min(x.b, t.length), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val want = ceil(Layout.getDesiredWidth(sp, p)).toInt() + 2; val lw = if (s.bgWide) maxW else min(want, maxW)
        val al = when (s.align) { 0 -> Layout.Alignment.ALIGN_NORMAL; 2 -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_CENTER }
        val l = StaticLayout.Builder.obtain(sp, 0, sp.length, p, max(1, lw)).setAlignment(al).setIncludePad(false).setLineSpacing(0f, s.leading).apply { if (s.align == 3) setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD) }.build()
        val pad = px * max(.12f, max(if (s.outline != null) s.outlineW + .06f else 0f, max(if (s.shadow != null) s.shadowBlur + s.shadowDist + .05f else 0f, max(if (s.glow != null) s.glowR * 1.3f else 0f, if (s.bg != null) s.bgPad + .02f else 0f)))) + if (s.italic) px * .15f else 0f
        return Prep(l, pad, ceil(l.width + pad * 2).toInt(), ceil(l.height + pad * 2).toInt(), px)
    }

    /** Size in pixels of the text box at [scale] 1. */
    fun measure(s: TextStyle, canvasW: Int, ref: Int): Pair<Int, Int> {
        val f = Fonts.get(ctx, s.font); sizes.firstOrNull { it.w == canvasW && it.ref == ref && it.face === f && it.s == s }?.let { return it.box }
        val b = box(s, prep(s, canvasW, ref, 1f)); sizes.addFirst(Size(s, canvasW, ref, f, b)); if (sizes.size > 24) sizes.removeAt(sizes.lastIndex); return b
    }
    /** Recent results of [measure], which is asked for the same text on every frame. */
    private class Size(val s: TextStyle, val w: Int, val ref: Int, val face: Typeface, val box: Pair<Int, Int>)
    private val sizes = ArrayDeque<Size>()
    private fun box(s: TextStyle, p: Prep): Pair<Int, Int> = if (abs(s.curve) > .01f) curved(s, p).let { it.first to it.second } else p.w to p.h

    private fun fill(p: TextPaint, s: TextStyle, w: Float, h: Float) {
        p.style = Paint.Style.FILL; p.color = s.color; val g = s.gradient
        if (g != null) { val a = s.gradAngle * PI.toFloat() / 180; val dx = cos(a) * w / 2; val dy = sin(a) * h / 2; p.shader = LinearGradient(w / 2 - dx, h / 2 - dy, w / 2 + dx, h / 2 + dy, s.color, g, Shader.TileMode.CLAMP) }
    }

    /** The bitmap is larger than [Out.w] x [Out.h], evenly on all sides, while letters move outside the text box. */
    fun draw(it: Item, s0: TextStyle, canvasW: Int, ref: Int, scale: Float, rel: Long): Out {
        val s = highlight(it, s0, rel); val p = prep(s, canvasW, ref, scale); val o = if (abs(s.curve) > .01f) drawCurved(s, p) else drawFlat(it, s, p, canvasW, ref, scale, rel)
        if (s0.hl != "single" || it.words.isEmpty()) return o
        // The item keeps the box of its whole text, so a single word is placed inside that box instead of being stretched over it.
        val (w, h) = box(s0, prep(s0, canvasW, ref, scale)); val b = Bitmap.createBitmap((w + o.bitmap.width - o.w).coerceIn(1, 8192), (h + o.bitmap.height - o.h).coerceIn(1, 8192), Bitmap.Config.ARGB_8888)
        Canvas(b).drawBitmap(o.bitmap, when (s0.align) { 0 -> 0f; 2 -> (w - o.w).toFloat(); else -> (w - o.w) / 2f }, (h - o.h) / 2f, null); o.bitmap.recycle(); return Out(b, w, h)
    }

    private fun drawFlat(it: Item, s: TextStyle, p: Prep, canvasW: Int, ref: Int, scale: Float, rel: Long): Out {
        // Room for letters on the move, but no further than the canvas could show them.
        val (rx, ry) = Anims.reach(it, rel); val z = .6f * scale / (it.v("scale", rel) * max(it.v("sx", rel), it.v("sy", rel))).coerceAtLeast(.1f)
        val mx = min(min(rx * p.px, canvasW * z), (4096 - p.w) / 2f).toInt().coerceAtLeast(0); val my = min(min(ry * p.px, ref * z), (4096 - p.h) / 2f).toInt().coerceAtLeast(0)
        val b = Bitmap.createBitmap((p.w + mx * 2).coerceIn(1, 8192), (p.h + my * 2).coerceIn(1, 8192), Bitmap.Config.ARGB_8888); val c = Canvas(b); val l = p.layout; val tp = l.paint; c.translate(mx.toFloat(), my.toFloat())
        s.bg?.let { col -> drawBg(c, s, p, col) }
        val units = Anims.needsUnits(it, rel) || (s.hl == "scale" || s.hl == "box") && it.words.isNotEmpty()
        c.translate(p.pad, p.pad)
        fun pass(block: (Canvas) -> Unit) { tp.shader = null; tp.maskFilter = null; tp.strokeWidth = 0f; tp.style = Paint.Style.FILL; block(c) }
        val text = l.text; val sp = text as? SpannableString; val spans = sp?.getSpans(0, sp.length, ForegroundColorSpan::class.java)?.map { x -> Triple(x, sp.getSpanStart(x), sp.getSpanEnd(x)) } ?: emptyList()
        fun plain(on: Boolean) { if (sp != null) spans.forEach { (x, a, e) -> if (on) sp.removeSpan(x) else sp.setSpan(x, a, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) } }
        val body: (Canvas) -> Unit = if (units) { cv -> drawUnits(cv, it, s, p, rel) } else { cv -> l.draw(cv) }
        plain(true)
        s.shadow?.let { col -> pass { cv -> val a = s.shadowAngle * PI.toFloat() / 180; cv.save(); cv.translate(cos(a) * s.shadowDist * p.px, sin(a) * s.shadowDist * p.px); tp.color = col; if (s.shadowBlur > .005f) tp.maskFilter = BlurMaskFilter(s.shadowBlur * p.px, BlurMaskFilter.Blur.NORMAL); if (s.outline != null) { tp.style = Paint.Style.FILL_AND_STROKE; tp.strokeWidth = s.outlineW * p.px * 2; tp.strokeJoin = Paint.Join.ROUND }; body(cv); cv.restore() } }
        s.glow?.let { col -> repeat(2) { i -> pass { cv -> tp.color = col; tp.maskFilter = BlurMaskFilter((s.glowR * p.px * (if (i == 0) 1f else .45f)).coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL); body(cv) } } }
        s.outline?.let { col -> pass { cv -> tp.color = col; tp.style = Paint.Style.STROKE; tp.strokeWidth = s.outlineW * p.px * 2; tp.strokeJoin = Paint.Join.ROUND; body(cv) } }
        plain(false)
        pass { cv -> fill(tp, s, l.width.toFloat(), l.height.toFloat()); body(cv) }
        return Out(b, p.w, p.h)
    }

    private fun drawBg(c: Canvas, s: TextStyle, p: Prep, col: Int) {
        val q = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col }; val l = p.layout; val e = s.bgPad * p.px; val r = s.bgRound * p.px
        if (s.bgWide) { c.drawRect(0f, p.pad - e, p.w.toFloat(), p.h - p.pad + e, q); return }
        // One box per line, merged so neighbouring lines share a surface.
        val path = Path(); for (i in 0 until l.lineCount) if (l.getLineWidth(i) > 1) path.op(Path().apply { addRoundRect(RectF(p.pad + l.getLineLeft(i) - e, p.pad + l.getLineTop(i) - e * .55f, p.pad + l.getLineRight(i) + e, p.pad + l.getLineBottom(i) + e * .55f), r, r, Path.Direction.CW) }, Path.Op.UNION)
        c.drawPath(path, q)
    }

    /** Applies word highlighting from the caption's word timings. */
    private fun highlight(it: Item, s: TextStyle, rel: Long): TextStyle {
        if (s.hl == "none" || it.words.isEmpty()) return s
        var t = shown(s); var at = 0; val spans = ArrayList(s.spans); var cur: IntRange? = null
        it.words.forEachIndexed { i, w -> val k = t.indexOf(if (s.caps) w.s.uppercase() else w.s, at); if (k >= 0) { at = k + w.s.length; val next = it.words.getOrNull(i + 1)?.a ?: Long.MAX_VALUE; if (rel >= w.a && rel < max(w.b, min(next, w.b + 400_000))) cur = k until at; if (s.hl == "karaoke" && rel >= w.a) spans += com.riyadm.vidkiln.model.Span(k, at, s.hlColor) } }
        val r = cur
        return when { s.hl == "single" -> if (r != null) s.copy(text = t.substring(r), spans = s.spans.filter { x -> x.a <= r.last && x.b > r.first }.map { x -> x.copy(a = max(x.a, r.first) - r.first, b = min(x.b, r.last + 1) - r.first) }) else s.copy(text = " "); r != null && s.hl in setOf("color", "scale") -> s.copy(spans = spans + com.riyadm.vidkiln.model.Span(r.first, r.last + 1, s.hlColor)); else -> s.copy(spans = spans) }
    }

    /** Changes whenever the highlighted word does, so an unchanged caption need not be drawn again. */
    fun spoken(it: Item, s: TextStyle, rel: Long): Int = if (s.hl == "none") 0 else it.words.foldIndexed(1) { i, a, w -> a * 31 + if (rel < w.a) 0 else if (rel < max(w.b, min(it.words.getOrNull(i + 1)?.a ?: Long.MAX_VALUE, w.b + 400_000))) 1 else 2 }

    fun clusters(t: String): List<String> { val b = BreakIterator.getCharacterInstance(); b.setText(t); val o = ArrayList<String>(); var a = b.first(); var e = b.next(); while (e != BreakIterator.DONE) { o += t.substring(a, e); a = e; e = b.next() }; return o }
    private fun joined(t: String) = t.any { it.code in 0x0600..0x08FF || it.code in 0x0900..0x0DFF }

    private fun drawUnits(c: Canvas, it: Item, s: TextStyle, p: Prep, rel: Long) {
        val l = p.layout; val t = l.text.toString(); val tp = l.paint; val words = Anims.wordUnits(it, rel) || joined(t) || s.hl == "scale" || s.hl == "box"
        val parts = ArrayList<IntRange>(); val b = if (words) BreakIterator.getWordInstance() else BreakIterator.getCharacterInstance(); b.setText(t); var a = b.first(); var e = b.next()
        while (e != BreakIterator.DONE) { if (t.substring(a, e).isNotBlank()) { if (words && parts.isNotEmpty() && parts.last().last + 1 == a && !t[a].isWhitespace()) parts[parts.lastIndex] = parts.last().first until e else parts += a until e }; a = e; e = b.next() }
        val swap = it.animLoop?.id == "swap"; val baseCol = tp.color; val baseA = tp.alpha; val shader = tp.shader; val fillPass = tp.style == Paint.Style.FILL && tp.maskFilter == null
        val at = it.words.indexOfLast { w -> rel >= w.a }; tp.textAlign = Paint.Align.LEFT
        parts.forEachIndexed { i, r ->
            val ln = l.getLineForOffset(r.first); val x = l.getPrimaryHorizontal(r.first); val seg = t.substring(r); val w = tp.measureText(seg); val rtl = l.isRtlCharAt(r.first); val x0 = if (rtl) x - w else x; val y = l.getLineBaseline(ln).toFloat(); val m = -tp.textSize * .32f
            val u = Anims.unit(it, rel, i, parts.size); if (u.a <= .003f || u.s <= .003f) return@forEachIndexed
            val hot = words && s.hl != "none" && i == at
            c.save(); if (swap) c.translate(l.width / 2f - (x0 + w / 2), l.height / 2f - (y + m)); c.translate(x0 + w / 2 + u.dx * p.px, y + m + u.dy * p.px); c.rotate(u.rot); shader?.setLocalMatrix(Matrix().apply { setTranslate(-(x0 + w / 2), -(y + m)) }); val sc = u.s * if (hot && s.hl == "scale") 1.18f else 1f; c.scale(sc, sc)
            if (hot && s.hl == "box" && fillPass) { val q = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = s.hlColor }; c.drawRoundRect(RectF(-w / 2 - p.px * .12f, -p.px * .6f, w / 2 + p.px * .12f, p.px * .6f), p.px * .18f, p.px * .18f, q) }
            if (fillPass) { val sp = (l.text as? Spanned)?.getSpans(r.first, r.last + 1, ForegroundColorSpan::class.java)?.lastOrNull(); if (sp != null) { tp.shader = null; tp.color = sp.foregroundColor } else if (u.tint > 0) { tp.shader = null; tp.color = Color.HSVToColor(floatArrayOf(u.tint * 360, .65f, 1f)) } }
            tp.alpha = (tp.alpha * u.a).toInt(); c.drawText(seg, -w / 2, -m, tp); c.restore(); tp.color = baseCol; tp.alpha = baseA; tp.shader = shader
        }
    }

    // ---- text on an arc ----
    private fun curved(s: TextStyle, p: Prep): Triple<Int, Int, Float> { val w = p.layout.width.toFloat().coerceAtLeast(1f); val ang = abs(s.curve) * 2 * PI.toFloat() * .97f; val r = w / ang; val half = min(ang / 2, PI.toFloat()); val hw = if (half >= PI / 2) r else r * sin(half); val dep = r * (1 - cos(half)); val pad = p.pad + p.layout.height; return Triple(ceil(2 * hw + pad * 2).toInt(), ceil(dep + pad * 2).toInt(), r) }
    private fun drawCurved(s: TextStyle, p: Prep): Out {
        val (w, h, r) = curved(s, p); val b = Bitmap.createBitmap(w.coerceIn(1, 8192), h.coerceIn(1, 8192), Bitmap.Config.ARGB_8888); val c = Canvas(b); val tp = p.layout.paint; val pad = p.pad + p.layout.height; val up = s.curve > 0
        tp.textAlign = Paint.Align.LEFT
        fun lines(cv: Canvas) { for (i in 0 until p.layout.lineCount) { val t = p.layout.text.substring(p.layout.getLineStart(i), p.layout.getLineEnd(i)).trimEnd(); val dy = p.layout.getLineBaseline(i) - p.layout.getLineBaseline(0).toFloat(); val rr = if (up) r - dy + p.layout.height / 2f else r + dy; if (rr < 4) continue
            val cy = if (up) pad + r else pad + (h - 2 * pad) - r; val tw = tp.measureText(t); val a = tw / rr * 180 / PI.toFloat(); val path = Path().apply { val o = RectF(w / 2f - rr, cy - rr, w / 2f + rr, cy + rr); if (up) addArc(o, -90 - a / 2, a.coerceAtMost(359.9f)) else addArc(o, 90 + a / 2, -a.coerceAtMost(359.9f)) }; cv.drawTextOnPath(t, path, 0f, if (up) 0f else p.px * .7f, tp) } }
        fun pass(f: () -> Unit) { tp.shader = null; tp.maskFilter = null; tp.style = Paint.Style.FILL; f(); lines(c) }
        s.shadow?.let { col -> c.save(); val a = s.shadowAngle * PI.toFloat() / 180; c.translate(cos(a) * s.shadowDist * p.px, sin(a) * s.shadowDist * p.px); pass { tp.color = col; if (s.shadowBlur > .005f) tp.maskFilter = BlurMaskFilter(s.shadowBlur * p.px, BlurMaskFilter.Blur.NORMAL) }; c.restore() }
        s.glow?.let { col -> pass { tp.color = col; tp.maskFilter = BlurMaskFilter(s.glowR * p.px, BlurMaskFilter.Blur.NORMAL) } }
        s.outline?.let { col -> pass { tp.color = col; tp.style = Paint.Style.STROKE; tp.strokeWidth = s.outlineW * p.px * 2; tp.strokeJoin = Paint.Join.ROUND } }
        pass { fill(tp, s, w.toFloat(), h.toFloat()) }
        return Out(b, w, h)
    }
}

/** Freehand strokes and shapes. Points are canvas fractions. */
object InkPainter {
    val tools = listOf("pen" to "Pen", "brush" to "Brush", "marker" to "Marker", "pencil" to "Pencil", "neon" to "Neon", "dash" to "Dashed", "line" to "Line", "arrow" to "Arrow", "arrow2" to "Double arrow", "rect" to "Square", "rectf" to "Filled square", "oval" to "Circle", "ovalf" to "Filled circle", "cross" to "Cross", "eraser" to "Eraser")

    fun draw(c: Canvas, strokes: List<com.riyadm.vidkiln.model.Stroke>, w: Float, h: Float, progress: Float = 1f, inOrder: Boolean = true) {
        val total = strokes.sumOf { (it.pts.size / 2).coerceAtLeast(1) }.toFloat(); var seen = 0f; val ref = min(w, h)
        for (s in strokes) {
            val n = (s.pts.size / 2).coerceAtLeast(1); val f = if (progress >= 1f) 1f else if (inOrder) ((progress * total - seen) / n).coerceIn(0f, 1f) else progress; seen += n
            if (f <= 0f || s.pts.size < 2) continue
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = s.color; strokeWidth = s.size * ref }
            fun x(i: Int) = s.pts[i * 2] * w
fun y(i: Int) = s.pts[i * 2 + 1] * h
val last = s.pts.size / 2 - 1
            when (s.tool) {
                "marker" -> { p.strokeCap = Paint.Cap.SQUARE; p.alpha = p.alpha * 45 / 100; p.strokeWidth *= 2.2f }
                "pencil" -> { p.pathEffect = android.graphics.DiscretePathEffect(max(1f, ref / 360f), p.strokeWidth * .22f); p.alpha = p.alpha * 85 / 100 }
                "dash" -> p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(p.strokeWidth * 2.2f, p.strokeWidth * 2.4f), 0f)
                "eraser" -> { p.blendMode(true); p.strokeWidth *= 2.4f }
                "rectf", "ovalf" -> p.style = Paint.Style.FILL
            }
            when (s.tool) {
                "line", "arrow", "arrow2", "cross", "rect", "rectf", "oval", "ovalf" -> {
                    val x0 = x(0); val y0 = y(0); val x1 = x0 + (x(last) - x0) * f; val y1 = y0 + (y(last) - y0) * f; val r = RectF(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1))
                    when (s.tool) {
                        "rect", "rectf" -> c.drawRect(r, p); "oval", "ovalf" -> c.drawOval(r, p)
                        "cross" -> { c.drawLine(r.left, r.top, r.right, r.bottom, p); c.drawLine(r.right, r.top, r.left, r.bottom, p) }
                        else -> { c.drawLine(x0, y0, x1, y1, p); if (s.tool != "line") { head(c, p, x0, y0, x1, y1); if (s.tool == "arrow2") head(c, p, x1, y1, x0, y0) } }
                    }
                }
                else -> {
                    val m = (last * f).toInt().coerceAtLeast(0); val path = Path().apply { moveTo(x(0), y(0)); if (m == 0) lineTo(x(0) + .1f, y(0)); for (i in 1..m) quadTo(x(i - 1), y(i - 1), (x(i - 1) + x(i)) / 2, (y(i - 1) + y(i)) / 2); lineTo(x(m), y(m)) }
                    if (s.tool == "neon") { val g = Paint(p).apply { maskFilter = BlurMaskFilter(p.strokeWidth * 1.3f + 1, BlurMaskFilter.Blur.NORMAL); strokeWidth = p.strokeWidth * 2f }; c.drawPath(path, g); c.drawPath(path, p); p.color = -1; p.strokeWidth *= .45f }
                    if (s.tool == "brush") for (i in 1..m) { val k = .45f + .55f * sin(PI.toFloat() * (i / last.coerceAtLeast(1).toFloat())); p.strokeWidth = s.size * ref * 1.5f * k; c.drawLine(x(i - 1), y(i - 1), x(i), y(i), p) } else c.drawPath(path, p)
                }
            }
        }
    }
    private fun Paint.blendMode(clear: Boolean) { xfermode = if (clear) android.graphics.PorterDuffXfermode(PorterDuff.Mode.CLEAR) else null }
    private fun head(c: Canvas, p: Paint, x0: Float, y0: Float, x1: Float, y1: Float) { val a = kotlin.math.atan2(y1 - y0, x1 - x0); val l = p.strokeWidth * 3.6f; for (d in floatArrayOf(2.55f, -2.55f)) c.drawLine(x1, y1, x1 + cos(a + d) * l, y1 + sin(a + d) * l, p) }
}
