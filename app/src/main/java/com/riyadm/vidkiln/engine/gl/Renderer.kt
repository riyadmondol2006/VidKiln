package com.riyadm.vidkiln.engine.gl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.opengl.GLES30.*
import android.util.Log
import com.riyadm.vidkiln.engine.Anims
import com.riyadm.vidkiln.engine.Fonts
import com.riyadm.vidkiln.engine.Geometry
import com.riyadm.vidkiln.engine.InkPainter
import com.riyadm.vidkiln.engine.Pose
import com.riyadm.vidkiln.engine.Stickers
import com.riyadm.vidkiln.engine.TextPainter
import com.riyadm.vidkiln.engine.Titles
import com.riyadm.vidkiln.engine.ai.MatteFile
import com.riyadm.vidkiln.engine.ai.Segmenter
import com.riyadm.vidkiln.engine.ai.StabPath
import com.riyadm.vidkiln.engine.media.AlphaVideo
import com.riyadm.vidkiln.engine.media.Images
import com.riyadm.vidkiln.engine.media.WebpAnim
import com.riyadm.vidkiln.engine.media.SourcePool
import com.riyadm.vidkiln.engine.media.VideoSource
import com.riyadm.vidkiln.model.Cube
import com.riyadm.vidkiln.model.Item
import com.riyadm.vidkiln.model.Kind
import com.riyadm.vidkiln.model.Params
import com.riyadm.vidkiln.model.Project
import com.riyadm.vidkiln.model.styled
import com.riyadm.vidkiln.model.SEC
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Draws one project frame. Preview and export use this same class; [live] only relaxes waiting
 * and allows proxies. Every call must come from the thread that owns the GL context.
 */
class Renderer(private val ctx: Context, private val live: Boolean, maxDecoders: Int, private val invalidate: () -> Unit = {}) {
    val pool = FboPool()
    val sources = SourcePool(ctx, fast = !live, max = maxDecoders)
    private val progs = HashMap<String, Program>()
    private val text = TextPainter(ctx)
    private val geo = Geometry(ctx)
    private var segmenter: Segmenter? = null
    var useProxy = true
    /** Lets the preview abandon an exact seek when a newer one is waiting. */
    var cancel: () -> Boolean = { false }
    val broken = HashSet<String>()
    private val exts = glGetString(GL_EXTENSIONS).orEmpty()
    val floatOk: Boolean = "GL_EXT_color_buffer_half_float" in exts || "GL_EXT_color_buffer_float" in exts
    /** Draws in the HDR working signal, see [Hdr]. Frames are then half-float and go out through [presentHdr] or [p010], never [present]. May change between frames. */
    var hdr = false; set(v) { field = v && floatOk }
    /** Brightest light among the sources in nits. An export sets it up front, so that every frame gets the same roll-off. */
    var peak = HdrMath.PEAK
    /** Raw access to decoder pictures. Drivers differ in how they turn 10-bit BT.2020 video into RGB, so that step is done in the shader where possible. */
    private val raw: Set<String> by lazy { if (android.os.Build.VERSION.SDK_INT < 29 || "GL_EXT_YUV_target" !in exts) DEEP else listOf(RAW, RAW - "WIDE").firstOrNull { d -> runCatching { Program(Shaders.FULL, Shaders.content(d)).delete() }.onFailure { x -> Log.w("VidKiln", "raw YUV ${x.message}") }.isSuccess } ?: DEEP }
    /** How far an item's colours may go, by item id: 0 SDR, 1 SDR beyond BT.709, 2 HDR. Learnt when its file opens. */
    private val reach = HashMap<String, Int>()
    private fun reach(it: Item): Int = if (!hdr) 0 else when (it.kind) { Kind.VIDEO, Kind.IMAGE -> reach[it.id] ?: 0; Kind.EFFECT -> 2; Kind.GROUP -> it.group?.let { g -> (g.main + g.layers).maxOfOrNull { i -> reach(i) } } ?: 0; else -> 0 }
    private fun Program.lim(r: Int) = f("lim", LOW[r], HIGH[r])

    private class Tex(var id: Int, var key: String, var w: Int, var h: Int, var used: Long, val reach: Int = 0)
    private val bitmaps = HashMap<String, Tex>()
    private val sdfs = HashMap<String, Int>(); private val luts = HashMap<String, Pair<Int, Int>>(); private val curves = HashMap<String, Tex>()
    private val history = HashMap<String, Pair<Fbo, Long>>()
    private class Pair2(var a: Fbo, var b: Fbo, var pa: Long, var pb: Long, val uri: String, val cut: String?, var f: Fbo? = null, var g: Fbo? = null)
    private val pairs = HashMap<String, Pair2>()
    private val mattes = HashMap<String, MatteFile>(); private var matteTex = HashMap<String, Tex>(); private val stabs = HashMap<String, StabPath>()
    private var scratch: Bitmap? = null; private var tick = 0L; private var wait = false
    private val identity = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }

    /** [sdr] asks for the ordinary version of a shader while an HDR frame is being drawn. */
    fun prog(key: String, vs: String = Shaders.FULL, sdr: Boolean = false, fs: () -> String): Program { val h = hdr && !sdr; return progs.getOrPut(if (h) "hdr:$key" else key) { Program(vs, if (h) Shaders.hdr(fs()) else fs()).also { it.name = if (h) "hdr:$key" else key } } }
    private fun fxProg(d: FxDef) = prog("fx:${d.id}") { Effects.source(d) }

    // ---- entry points ----
    fun render(p: Project, t: Long, w: Int, h: Int, exact: Boolean): Fbo {
        tick++; wait = exact; sources.begin(); glDisable(GL_DEPTH_TEST); glDisable(GL_CULL_FACE); glDisable(GL_BLEND)
        val was = pool.half; if (hdr) pool.half = true; val f = try { project(p, t, w, h, 0).also { pool.half = was } } catch (e: Throwable) { pool.half = was; pool.reclaim(pairs.values.flatMap { q -> listOfNotNull(q.a, q.b, q.f, q.g) }); throw e }
        prewarm(p, t); if (tick % 60 == 0L) trim(); return f
    }

    /** Copies a frame to the bound window surface. */
    fun present(f: Fbo, w: Int, h: Int, dither: Boolean, x: Int = 0, y: Int = 0, seed: Float = 0f) {
        glBindFramebuffer(GL_FRAMEBUFFER, 0); glViewport(x, y, w, h); glDisable(GL_BLEND)
        prog("out") { Shaders.OUT }.use().f("flip", 1f).f("seed", seed).f("dith", if (dither) 1f else 0f).f("bg", 0f, 0f, 0f, 1f).tex("tex", 0, f.tex); Gl.draw()
    }

    /** Copies an HDR frame to the bound 10-bit window as HLG ([to] 1) or PQ (2). */
    fun presentHdr(f: Fbo, w: Int, h: Int, to: Int, dither: Boolean, seed: Float = 0f, skew: Float = 1f) { glBindFramebuffer(GL_FRAMEBUFFER, 0); glViewport(0, 0, w, h); code(f, to, dither, seed, 1f, skew) }
    private fun code(f: Fbo, to: Int, dither: Boolean, seed: Float, flip: Float, skew: Float = 1f) { glDisable(GL_BLEND); prog("code") { Shaders.CODE }.use().f("flip", flip).f("seed", seed).f("dith", if (dither) 1f else 0f).f("pk", peak).f("skew", skew).i("to", to).tex("tex", 0, f.tex); Gl.draw() }
    /** An HDR frame as the bytes of a P010 picture, for encoders that take no 10-bit surface. The caller returns it to the pool. */
    fun p010(f: Fbo, to: Int, dither: Boolean, seed: Float = 0f): Fbo {
        val was = pool.half; pool.half = true; val c = pool.get(f.w, f.h); pool.half = false; val o = pool.get(f.w / 2, f.h * 3 / 2); pool.half = was; c.bind(); code(f, to, false, 0f, 0f)
        o.bind(); prog("pack") { Shaders.PACK }.use().f("seed", seed).f("dith", if (dither) 1f else 0f).tex("tex", 0, c.tex); Gl.draw(); pool.put(c); return o
    }
    /** Brightest and mean light of an HDR frame in nits, shrunk to a few pixels: r, g and the share b each stands for. The caller returns it to the pool. */
    fun meter(f: Fbo): Fbo { val was = pool.half; pool.half = true; var a = f; glDisable(GL_BLEND); do { val o = pool.get((a.w + 7) / 8, (a.h + 7) / 8); o.bind(); prog("meter") { Shaders.METER }.use().i("first", if (a === f) 1 else 0).tex("tex", 0, a.tex); Gl.draw(); if (a !== f) pool.put(a); a = o } while (max(a.w, a.h) > 8); pool.half = was; return a }

    private fun project(p: Project, t: Long, w: Int, h: Int, depth: Int): Fbo {
        var cv = pool.get(w, h); val s = p.set; ground(p, depth, cv)
        val i = p.main.indexOfLast { it.start <= t }; val cur = p.main.getOrNull(i)?.takeIf { t < it.end }
        if (cur != null) {
            val prev = p.main.getOrNull(i - 1); val tr = prev?.trans
            if (prev != null && tr != null && tr.dur > 0 && t < prev.end) cv = transition(p, prev, cur, tr, t, cv, w, h, depth) else cv = drawItem(p, cur, t - cur.start, t, cv, w, h, true, depth)
        }
        for (l in p.layers.filter { it.start <= t && t < it.end && !it.hidden }.sortedBy { it.lane }) cv = if (l.kind == Kind.EFFECT) effectLayer(p, l, t - l.start, t, cv, w, h) else if (l.kind == Kind.NULL) cv else drawItem(p, l, t - l.start, t, cv, w, h, false, depth)
        if (depth == 0) {
            val end = p.dur; var k = 1f; if (s.vIn > 0 && t < s.vIn) k = min(k, t.toFloat() / s.vIn); if (s.vOut > 0 && t > end - s.vOut) k = min(k, (end - t).toFloat() / s.vOut)
            if (k < 1f) { cv.bind(); glEnable(GL_BLEND); glBlendFunc(GL_ZERO, GL_SRC_ALPHA); if (!s.transparent) glBlendFuncSeparate(GL_ZERO, GL_SRC_ALPHA, GL_ZERO, GL_ONE); solid(0f, 0f, 0f, k.coerceIn(0f, 1f)); glDisable(GL_BLEND) }
        }
        return cv
    }
    /** The empty canvas everything is drawn on. */
    private fun ground(p: Project, depth: Int, f: Fbo) { val s = p.set; if (s.transparent || depth > 0 && p.main.isEmpty()) f.clear() else f.clear((s.bg shr 16 and 255) / 255f, (s.bg shr 8 and 255) / 255f, (s.bg and 255) / 255f, 1f) }
    private fun solid(r: Float, g: Float, b: Float, a: Float) { prog("solid") { Shaders.HEAD + "uniform vec4 c; void main(){ o=c; }" }.use().f("c", r, g, b, a); Gl.draw() }

    private fun transition(p: Project, a: Item, b: Item, tr: com.riyadm.vidkiln.model.Trans, t: Long, cv: Fbo, w: Int, h: Int, depth: Int): Fbo {
        fun side(it: Item): Fbo { val f = pool.get(w, h); ground(p, depth, f); return drawItem(p, it, t - it.start, t, f, w, h, true, depth) }
        val fa = side(a); val fb = side(b); val d = Transitions.get(tr.id) ?: Transitions.get("fade")!!; val raw = ((t - b.start).toFloat() / tr.dur).coerceIn(0f, 1f); val k = com.riyadm.vidkiln.model.Ease.eval(tr.ease, raw).coerceIn(0f, 1f)
        cv.bind(); glDisable(GL_BLEND); val c = tr.color
        prog("tr:${d.id}") { Transitions.source(d) }.use().tex("ta", 0, fa.tex).tex("tb", 1, fb.tex).f("p", k).f("k", tr.p).f("ar", w.toFloat() / h).f("col", (c shr 16 and 255) / 255f, (c shr 8 and 255) / 255f, (c and 255) / 255f).lim(max(reach(a), reach(b))); Gl.draw()
        pool.put(fa); pool.put(fb)
        if (d.text) { val tx = canvasTex("trtext", w, h) { cx, cw, ch -> Titles.overlay(cx, d.id, cw, ch, raw, tr.text) { n -> Fonts.get(ctx, n) } }; cv.bind(); over(tx.id, 1f) }
        return cv
    }

    // ---- small passes ----
    private fun copy(a: Fbo, b: Fbo, alpha: Float = 1f) { b.bind(); glDisable(GL_BLEND); prog("copy") { Shaders.COPY }.use().f("alpha", alpha).tex("tex", 0, a.tex); Gl.draw() }
    private fun over(tex: Int, alpha: Float) { glEnable(GL_BLEND); glBlendFuncSeparate(GL_ONE, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA); prog("copy") { Shaders.COPY }.use().f("alpha", alpha).tex("tex", 0, tex); Gl.draw(); glDisable(GL_BLEND) }

    /** Gaussian blur of [r] pixels at a reduced size. Caller returns the result to the pool. */
    private fun blur(tex: Int, w: Int, h: Int, r: Float): Fbo {
        var d = 1; while (r / d > 5f && min(w, h) / (d * 2) > 8) d *= 2
        var cw = w; var ch = h; var src = tex; var own: Fbo? = null; glDisable(GL_BLEND)
        while (w / cw < d && cw > 8 && ch > 8) { val nw = max(1, cw / 2); val nh = max(1, ch / 2); val n = pool.get(nw, nh); n.bind(); prog("copy") { Shaders.COPY }.use().f("alpha", 1f).tex("tex", 0, src); Gl.draw(); pool.put(own); own = n; src = n.tex; cw = nw; ch = nh }
        val step = (r / (w.toFloat() / cw) / 3.2f).coerceIn(.05f, 2.4f); val b = prog("blur") { Shaders.BLUR }; val out = own ?: pool.get(cw, ch)
        repeat(2) { i -> val x = pool.get(cw, ch); x.bind(); b.use().tex("tex", 0, if (i == 0) src else out.tex).f("d", step * .72f / cw, 0f); Gl.draw(); out.bind(); b.use().tex("tex", 0, x.tex).f("d", 0f, step * .72f / ch); Gl.draw(); pool.put(x) }
        return out
    }

    // ---- bitmaps drawn on the CPU ----
    private fun canvasTex(slot: String, w: Int, h: Int, key: String? = null, draw: (Canvas, Float, Float) -> Unit): Tex {
        val e = bitmaps[slot]; if (e != null && key != null && e.key == key && e.w == w && e.h == h) { e.used = tick; return e }
        val bw = w.coerceAtLeast(1); val bh = h.coerceAtLeast(1); val old = scratch
        val b = if (old != null && old.allocationByteCount >= bw * bh * 4) old.also { if (it.width != bw || it.height != bh) it.reconfigure(bw, bh, Bitmap.Config.ARGB_8888) } else { old?.recycle(); Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { scratch = it } }
        b.eraseColor(0); draw(Canvas(b), w.toFloat(), h.toFloat()); val id = Gl.upload(b, e?.id ?: 0)
        return Tex(id, key ?: "", w, h, tick).also { bitmaps[slot] = it }
    }
    private fun bitmapTex(slot: String, key: String, make: () -> Bitmap?): Tex? {
        val e = bitmaps[slot]; if (e != null && e.key == key) { e.used = tick; return e }
        val b = make() ?: return e?.also { it.used = tick }; val id = Gl.upload(b, e?.id ?: 0, mip = true); return Tex(id, key, b.width, b.height, tick).also { bitmaps[slot] = it }
    }

    /** A photo in its own colours: HLG and PQ pictures, wide gamut, and the brightening map of Ultra HDR. */
    private fun photo(it: Item, s: com.riyadm.vidkiln.model.Src, lim: Int): Tex? {
        val slot = if (hdr) "${it.id}~hdr" else it.id; val key = "${s.uri}|$lim|own"; val e = bitmaps[slot]; if (e != null && e.key == key) { e.used = tick; reach[it.id] = e.reach; return e }  // the item may have held something else since
        val d = Images.deep(ctx, s.uri, lim, wait || !live) { invalidate() } ?: return e?.also { x -> x.used = tick }; reach[it.id] = d.reach; val b = d.bmp; val id: Int
        if (d.tone == 0 && d.map == null && b.config == Bitmap.Config.ARGB_8888) id = Gl.upload(b, mip = true) else {
            val raw = Gl.upload(b); val gm = if (!hdr || d.map == null) 0 else if (d.map.config == Bitmap.Config.ALPHA_8) Gl.r8(d.map.rowBytes, d.map.height, ByteArray(d.map.byteCount).also { x -> d.map.copyPixelsToBuffer(ByteBuffer.wrap(x)) }) else Gl.upload(d.map); val f = Fbo(b.width, b.height, floatOk && (hdr || pool.half)); f.bind(); glDisable(GL_BLEND); val g = d.gain
            val q = prog("still") { Shaders.STILL }.use().tex("tex", 0, raw).tex("gm", 1, gm).i("hdr", d.tone).f("pk", HdrMath.PEAK).i("gmode", if (gm == 0) 0 else if (d.map!!.config == Bitmap.Config.ALPHA_8) 2 else 1)
            if (gm != 0 && g != null) for ((i, n) in listOf("gmin", "gmax", "ggam", "eps", "epsH").withIndex()) q.f(n, g[i * 3], g[i * 3 + 1], g[i * 3 + 2]).f("gw", g[15]); Gl.draw(); id = f.detach(); Gl.delTex(raw); if (gm != 0) Gl.delTex(gm); Gl.mip(id)
        }
        if (e != null) Gl.delTex(e.id); return Tex(id, key, b.width, b.height, tick, d.reach).also { x -> bitmaps[slot] = x }
    }

    // ---- item content ----
    /** [gx], [gy]: how much larger the picture is than the item's box, so moving letters are not cut off at its edge. */
    private class Content(val tex: Int, val own: Fbo?, val w: Int, val h: Int, var gx: Float = 1f, var gy: Float = 1f)

    private fun content(p: Project, it: Item, rel: Long, w: Int, h: Int, bw: Float, bh: Float, px: Float, depth: Int): Content? {
        val t = rel / 1e6f
        return when (it.kind) {
            Kind.TEXT -> {
                val st = it.styled(rel) ?: return null; val sc = (listOf(1f, 1.5f, 2f, 3f, 4f, 6f).first { s -> s >= px || s == 6f }).coerceAtMost(4000f / max(bw, bh)).coerceAtLeast(.25f)
                val moving = Anims.perLetter(it) && Anims.needsUnits(it, rel); val key = if (moving) null else "${st.hashCode()}|${text.spoken(it, st, rel)}|$w|$h|$sc"
                val e = bitmaps[it.id]; if (key != null && e?.key == key) { e.used = tick; return graded(it, rel, e.id, 0, e.w, e.h, e.w, e.h) }
                val o = text.draw(it, st, w, min(w, h), sc, rel); val id = Gl.upload(o.bitmap, e?.id ?: 0); val x = Tex(id, key ?: "", o.bitmap.width, o.bitmap.height, tick); bitmaps[it.id] = x; o.bitmap.recycle(); graded(it, rel, x.id, 0, x.w, x.h, x.w, x.h).also { c -> c.gx = (x.w.toFloat() / o.w).coerceAtLeast(1f); c.gy = (x.h.toFloat() / o.h).coerceAtLeast(1f) }
            }
            Kind.STICKER -> {
                val id = it.sticker ?: return null; val a = Stickers.aspect(id); val hh = (bh * px).roundToInt().coerceIn(16, 1400).let { v -> (v + 15) / 16 * 16 }; val ww = (hh * a).roundToInt().coerceIn(16, 3000)
                val x = canvasTex(it.id, ww, hh, if (Stickers.moves(id)) "$id@${(t * 60).toInt()}|${it.tint}" else "$id|${it.tint}") { c, cw, ch -> Stickers.draw(c, id, cw, ch, t, it.tint) }; graded(it, rel, x.id, 0, x.w, x.h, x.w, x.h)
            }
            Kind.DRAW -> { val pr = Anims.pose(it, rel, false, true).draw; val order = (it.animIn?.takeIf { a -> rel < a.dur } ?: it.animOut)?.id != "stroke"; val x = canvasTex(it.id, w, h, "${it.strokes.hashCode()}|$pr") { c, cw, ch -> InkPainter.draw(c, it.strokes, cw, ch, pr, order) }; graded(it, rel, x.id, 0, w, h, w, h) }
            Kind.COLOR -> { val f = pool.get(w, h); fill(it, rel, f); if (plain(it, rel)) effects(it, rel, Content(f.tex, f, w, h)) else graded(it, rel, f.tex, 0, w, h, w, h).also { pool.put(f) } }
            Kind.GROUP -> { val g = it.group ?: return null; if (depth > 4) return null; val gw = bw.roundToInt().coerceAtLeast(2); val gh = bh.roundToInt().coerceAtLeast(2); val f = project(g, it.srcTime(rel), gw, gh, depth + 1); if (plain(it, rel)) effects(it, rel, Content(f.tex, f, gw, gh)) else graded(it, rel, f.tex, 0, gw, gh, gw, gh).also { pool.put(f) } }
            Kind.IMAGE -> {
                val s = it.src ?: return null
                if (s.animated && s.mime == "image/webp") { val a = WebpAnim.of(ctx, s.uri); if (a != null) { val i = a.index(it.srcTime(rel) / 1000); val x = canvasTex(it.id, a.w, a.h, "webp$i") { c, _, _ -> c.drawBitmap(a.frame(i), 0f, 0f, null) }; return graded(it, rel, x.id, 0, x.w, x.h, (bw * px).roundToInt(), (bh * px).roundToInt()) } }
                if (s.animated) { val m = Images.gif(ctx, s.uri); if (m != null && m.width() > 0) { @Suppress("DEPRECATION") val ms = (it.srcTime(rel) / 1000).toInt(); val x = canvasTex(it.id, m.width(), m.height(), "gif$ms") { c, _, _ -> m.setTime(if (m.duration() > 0) ms % m.duration() else 0); m.draw(c, 0f, 0f) }; return graded(it, rel, x.id, 0, x.w, x.h, (bw * px).roundToInt(), (bh * px).roundToInt()) } }
                // Half-float pictures take twice the memory, so those stop a little earlier. An Ultra HDR photo is an ordinary one as long as the project is SDR.
                val lim = if (live) 2048 else 4096; val x = if (hdr || s.hdr && s.mime != "image/jpeg") photo(it, s, min(lim, 3072)) ?: run { broken += it.id; return null } else bitmapTex(it.id, "${s.uri}|$lim") { Images.get(ctx, s.uri, lim, wait || !live) { invalidate() } } ?: run { broken += it.id; return null }; broken -= it.id
                graded(it, rel, x.id, 0, x.w, x.h, (bw * px).roundToInt(), (bh * px).roundToInt())
            }
            Kind.VIDEO -> video(it, rel, bw, bh, px)
            else -> null
        }
    }

    private fun video(it: Item, rel: Long, bw: Float, bh: Float, px: Float): Content? {
        val s = it.src ?: return null; val uri = if (live && useProxy && s.proxy != null && s.alpha.isEmpty()) s.proxy else s.uri; val st = it.srcTime(rel); val v = sources.get(it.id, uri, st) ?: run { broken += it.id; if (!live) error("${s.name.ifEmpty { "A clip" }} could not be opened: ${sources.errors[uri]}"); return null }
        val cw = (bw * px).roundToInt(); val ch = (bh * px).roundToInt()
        try {
            AlphaVideo.fit(ctx, s, v, st)
            if (it.smooth != "off" && it.speedAt(rel) < .95f) { smooth(it, v, st)?.let { (f, frac) -> broken -= it.id; learn(it, v); val r = graded(it, rel, f.tex, 0, f.w, f.h, cw, ch, frac = frac, second = pairs[pair(it)]?.b?.tex ?: 0); if (it.smooth == "flow" && floatOk) pool.put(f); return r } }
            if (!v.frame(st, wait, cancel)) { if (!live) error("A frame of ${s.name.ifEmpty { "a clip" }} could not be decoded"); return null }
            v.cut?.let { c -> learn(it, v); val f = c.sheet(this, v, wait, cancel) { upright(v) } ?: return null; broken -= it.id; return graded(it, rel, f.tex, 0, f.w, f.h, cw, ch) }
        } catch (e: Exception) { Log.e("VidKiln", "decode ${s.uri}", e); broken += it.id; if (!live) throw e; return null }
        broken -= it.id; learn(it, v); val turned = v.rotation % 180 != 0
        return graded(it, rel, v.tex, Gl.OES, if (turned) v.height else v.width, if (turned) v.width else v.height, cw, ch, v)
    }

    private fun learn(it: Item, v: VideoSource) { reach[it.id] = when (v.hdr) { 0 -> 0; 1, 2 -> 2; else -> 1 }; if (v.hdr == 2) peak = max(peak, v.peak) }
    /** Shader features for reading a decoder: raw YUV for BT.2020 where the driver offers it, high precision for all 10-bit video. */
    /** Drivers scale raw 10-bit samples in different ways, and a few thousandths too much already tint white. With the right scale every sample is a whole number, so a frame tells it. */
    private fun scale(v: VideoSource): Float {
        val was = IntArray(5); glGetIntegerv(GL_FRAMEBUFFER_BINDING, was, 0); glGetIntegerv(GL_VIEWPORT, was, 1); val w = 48; val h = 27; val f = Fbo(w, h, false); val b = ByteBuffer.allocateDirect(w * h * 4)
        try { f.bind(); glDisable(GL_BLEND); prog("yuvscale", sdr = true) { Shaders.SCALE }.use().tex("camPic", OES_UNIT, v.tex, Gl.OES).f("size", v.width.toFloat(), v.height.toFloat()); Gl.draw(); Gl.read(f, b); val sum = LongArray(3); for (i in 0 until w * h) for (k in 0..2) sum[k] += (b.get(i * 4 + k).toInt() and 255).toLong()
            val best = sum.indices.minByOrNull { sum[it] }!!; Log.i("VidKiln", "raw YUV scale ${SCALES[best]} for ${v.uri.substringAfterLast('/')}, off by ${sum.joinToString { "%.3f".format(it / 255f / w / h / 2) }}"); return SCALES[best]
        } catch (e: ShaderError) { Log.w("VidKiln", "raw YUV scale", e); return SCALES[1] } finally { f.delete(); glBindFramebuffer(GL_FRAMEBUFFER, was[0]); glViewport(was[1], was[2], was[3], was[4]) }
    }
    private fun camera(v: VideoSource): Set<String> = if (v.hdr in 1..3) raw.also { if ("Y2Y" in it && v.top == 0f) v.top = scale(v) } else if (v.hdr != 0 || v.deep) DEEP else CAM
    /** The two frames around the current time are kept per kind of render, because an HDR preview and SDR stills share this class. */
    private fun pair(it: Item) = if (hdr) "${it.id}~hdr" else it.id

    /** Copies an external frame upright into a normal texture. */
    private fun upright(v: VideoSource): Fbo {
        val turned = v.rotation % 180 != 0; val f = pool.get(if (turned) v.height else v.width, if (turned) v.width else v.height); f.bind(); glDisable(GL_BLEND)
        val d = camera(v); base(prog("content:" + d.joinToString(",")) { Shaders.content(d) }.use(), v.tex, Gl.OES, v, f.w, f.h).lim(reach(v)); Gl.draw()
        glFinish()  // the decoder may refill this buffer as soon as the next frame is latched
        return v.cut?.cut(this, f, v) ?: f
    }
    private fun reach(v: VideoSource) = if (v.hdr == 0) 0 else if (v.hdr < 3) 2 else 1
    private fun base(q: Program, tex: Int, target: Int, v: VideoSource?, sw: Int, sh: Int): Program = q.let { if (target == 0) it.tex("flatPic", 0, tex) else it.tex("camPic", OES_UNIT, tex, target) }.m4("texM", v?.matrix ?: identity).f("rect", 0f, 0f, 1f, 1f).f("pz", 0f, 0f, 1f).f("pza", 0f).f("flipXY", 0f, 0f).f("srcRot", (v?.rotation ?: 0) / 90f).f("aspect", sw.toFloat() / sh).f("alpha", 1f).i("hdr", v?.hdr ?: 0).f("pk", v?.peak ?: 0f).i("full", if (v?.full == true) 1 else 0).f("top", v?.top?.takeIf { it > 0 } ?: 1023f)

    private fun smooth(it: Item, v: VideoSource, t: Long): Pair<Fbo, Float>? {
        val at = pair(it); var q = pairs[at]
        if (q == null || q.uri != v.uri || q.cut != v.cut?.kind || t < q.pa || t > q.pb + 1_000_000 || t >= q.pb && v.pts != q.pb && v.pts != q.pa) {  // the last test: another clip has used this decoder since
            if (!v.frame(t, true, cancel)) return null; val a = upright(v); val pa = min(v.pts, t); val b: Fbo; val pb: Long  // a frame may start a little after t; it stands for t all the same
            if (v.next()) { b = upright(v); pb = v.pts } else { b = pool.get(a.w, a.h); copy(a, b); pb = pa + v.frameUs }
            q?.let { o -> pool.put(o.a); pool.put(o.b); pool.put(o.f); pool.put(o.g) }; q = Pair2(a, b, pa, pb, v.uri, v.cut?.kind); pairs[at] = q
        }
        while (t >= q.pb) { if (!v.next()) break; val n = upright(v); pool.put(q.a); q.a = q.b; q.pa = q.pb; q.b = n; q.pb = v.pts; pool.put(q.f); pool.put(q.g); q.f = null; q.g = null }
        val k = ((t - q.pa).toFloat() / (q.pb - q.pa).coerceAtLeast(1)).coerceIn(0f, 1f)
        if (it.smooth != "flow" || !floatOk) return q.a to k
        if (q.f == null) { q.f = flow(q.a, q.b); q.g = flow(q.b, q.a) }
        val o = pool.get(q.a.w, q.a.h); o.bind(); prog("warp") { Shaders.WARP }.use().tex("a", 0, q.a.tex).tex("b", 1, q.b.tex).tex("fl", 2, q.f!!.tex).tex("fb2", 3, q.g!!.tex).f("k", k); Gl.draw(); return o to 0f
    }
    private fun flow(a: Fbo, b: Fbo): Fbo {
        var prev: Fbo? = null; val was = pool.half; val sizes = generateSequence(24) { s -> s * 2 }.takeWhile { s -> s <= 200 }.toList(); val ar = a.w.toFloat() / a.h
        for (s in sizes) { val w = (s * max(1f, ar)).roundToInt(); val h = (s / min(1f, ar)).roundToInt(); val sa = pool.get(w, h).also { copyScaled(a, it) }; val sb = pool.get(w, h).also { copyScaled(b, it) }; pool.half = true; val o = pool.get(w, h); pool.half = was; o.bind(); prog("flow") { Shaders.FLOW }.use().tex("a", 0, sa.tex).tex("b", 1, sb.tex).tex("prev", 2, prev?.tex ?: 0).f("px", 1f / w, 1f / h).i("first", if (prev == null) 1 else 0); Gl.draw(); pool.put(sa); pool.put(sb); pool.put(prev); prev = o }
        return prev!!
    }
    private fun copyScaled(a: Fbo, b: Fbo) { var c = a; while (c.w > b.w * 2.2f) { val n = pool.get(c.w / 2, c.h / 2); copy(c, n); if (c !== a) pool.put(c); c = n }; copy(c, b); if (c !== a) pool.put(c) }

    private fun fill(it: Item, rel: Long, f: Fbo) {
        val s = it.fill; f.bind(); glDisable(GL_BLEND)
        if (s.startsWith("bg.")) { val d = Effects.get(s) ?: return f.clear(0f, 0f, 0f, 1f); fxRun(d, FloatArray(8) { i -> d.params.getOrNull(i)?.let { q -> it.v("bg.${q.id}", rel).let { v -> if (it.has("bg.${q.id}")) v else q.def } } ?: 0f }, 0, 0, 0, f, rel, it.dur, 1f); return }
        val c = s.substringAfter(':').split(",").mapNotNull { x -> x.trim().removePrefix("#").toLongOrNull(16)?.toInt() }; val a = c.getOrElse(0) { 0 }; val b = c.getOrElse(1) { a }; val ang = s.substringAfter('@', "90").toFloatOrNull() ?: 90f
        prog("grad") { Shaders.HEAD + "uniform vec3 a,b; uniform float g,ar; uniform int m; void main(){ float k; if(m==2){ k=length((uv-0.5)*vec2(ar,1.0))/length(vec2(ar,1.0)*0.5); } else { vec2 d=vec2(cos(g),sin(g)); k=dot(uv-0.5,d)/(abs(d.x)+abs(d.y))+0.5; } o=vec4(mix(a,b,m==0?0.0:clamp(k,0.0,1.0)),1.0); }" }.use()
            .f("a", (a shr 16 and 255) / 255f, (a shr 8 and 255) / 255f, (a and 255) / 255f).f("b", (b shr 16 and 255) / 255f, (b shr 8 and 255) / 255f, (b and 255) / 255f).f("g", ang * PI.toFloat() / 180).f("ar", f.w.toFloat() / f.h).i("m", if (s.startsWith("radial")) 2 else if (s.startsWith("grad")) 1 else 0); Gl.draw()
    }

    private fun any(it: Item, prefix: String) = it.props.any { (k, v) -> v != Params.def(k) && k.startsWith(prefix) } || it.keys.any { (k, v) -> v.isNotEmpty() && k.startsWith(prefix) }
    private fun plain(it: Item, rel: Long) = it.lut == null && it.keyColor == null && it.mask.ai.isEmpty() && !any(it, "a.") && !any(it, "h.") && !any(it, "cv.") && !any(it, "w.") && !any(it, "z") && !it.has("cl") && !it.has("cr") && !it.has("ct") && !it.has("cb") && it.p("fh") == 0f && it.p("fv") == 0f && it.v("sr", rel) == 0f

    /** Crop, pan and zoom, key, matte and colour in one pass, then the item's own effects. */
    private fun graded(it: Item, rel: Long, tex: Int, target: Int, sw: Int, sh: Int, wantW: Int, wantH: Int, v: VideoSource? = null, frac: Float = 0f, second: Int = 0): Content {
        val zoomed = it.kind == Kind.VIDEO || it.kind == Kind.IMAGE; val crops = zoomed && it.fit == "fill" && abs(sw.toFloat() * wantH / (sh.toFloat() * wantW).coerceAtLeast(1f) - 1) > .002f
        if (target == 0 && second == 0 && !crops && plain(it, rel)) return effects(it, rel, Content(tex, null, sw, sh))
        val limit = if (it.v("sr", rel) > 0) 4096 else (max(sw, sh) * 1.25f).toInt().coerceAtLeast(64)
        var cw = wantW.coerceAtLeast(2); var ch = wantH.coerceAtLeast(2); val m = max(cw, ch); val cap = min(limit, 4096); if (m > cap) { cw = (cw.toLong() * cap / m).toInt().coerceAtLeast(2); ch = (ch.toLong() * cap / m).toInt().coerceAtLeast(2) }
        val f = pool.get(cw, ch); f.bind(); glDisable(GL_BLEND); shade(it, rel, tex, target, sw, sh, v, frac, second, zoomed, cw, ch); return effects(it, rel, Content(f.tex, f, cw, ch))
    }

    private fun shade(it: Item, rel: Long, tex: Int, target: Int, sw: Int, sh: Int, v: VideoSource?, frac: Float, second: Int, media: Boolean, ow: Int, oh: Int) {
        val l = it.v("cl", rel); val t = it.v("ct", rel); val r = 1 - it.v("cr", rel); val b = 1 - it.v("cb", rel); var x0 = l; var y0 = t; var x1 = max(r, l + .02f); var y1 = max(b, t + .02f)
        if (media && it.fit == "fill") { val src = sw * (x1 - x0) / (sh * (y1 - y0)); val out = ow.toFloat() / oh; if (src > out) { val c = (x0 + x1) / 2; val hw = (x1 - x0) * out / src / 2; x0 = c - hw; x1 = c + hw } else { val c = (y0 + y1) / 2; val hh = (y1 - y0) * src / out / 2; y0 = c - hh; y1 = c + hh } }
        // Size of one output pixel in the picture, and how many samples it takes to cover it.
        val zoom = it.v("zoom", rel).coerceAtLeast(.05f); val dx = (x1 - x0) / zoom / ow; val dy = (y1 - y0) / zoom / oh; val taps = if (target == Gl.OES) ceil(max(dx * sw, dy * sh) / 2.2f).toInt().coerceIn(1, 4) else 1
        val d = sortedSetOf<String>(); if (target == Gl.OES) d += if (v == null) CAM else camera(v); if (second != 0) d += "BLEND2"; if (taps > 1) d += "DOWN"
        val shp = it.v("a.shp", rel); val cla = it.v("a.cla", rel); val sr = it.v("sr", rel); if (shp != 0f || cla != 0f || sr > 0f) d += "SHARP"
        if (it.keyColor != null) d += "CHROMA"; if (any(it, "a.")) d += "ADJ"; if (any(it, "h.")) d += "HSL"; if (any(it, "cv.") || any(it, "w.")) d += "CURVE"
        val lut = it.lut?.let { l -> lutTex(l) }; if (lut != null) d += "LUT"
        val stab = it.stab?.let { s -> stabs.getOrPut(s) { StabPath.load(File(s)) } }; if (stab != null) d += "STAB"
        val matte = matteFor(it, rel, tex, target, sw, sh, v); if (matte != 0) d += "MATTE"
        val key = "content:" + d.joinToString(","); if (matte != 0) { /* the matte pass changed the target */ glBindFramebuffer(GL_FRAMEBUFFER, curFb); glViewport(0, 0, ow, oh) }
        val q = prog(key) { Shaders.content(d) }.use(); base(q, tex, target, v, sw, sh)
        q.f("rect", x0, y0, x1, y1).f("pz", it.v("zx", rel), it.v("zy", rel), zoom).f("pza", it.v("zr", rel) * PI.toFloat() / 180).f("flipXY", it.p("fh"), it.p("fv"))
        q.lim(reach(it)); if (taps > 1) q.i("dn", taps)
        // Sharpening works on the coarser of source and output pixels and clarity on a share of the picture, so proxy, original and every export size agree.
        if ("SHARP" in d) { val px = max(1f / sw, dx); val py = max(1f / sh, dy); val u = min(sw, sh) / 1080f; val turned = v != null && v.rotation % 180 != 0; q.f("shp", shp).f("cla", cla).f("sr", sr); if (turned) q.f("px", py, px).f("cr", u / sh, u / sw) else q.f("px", px, py).f("cr", u / sw, u / sh) }
        if ("BLEND2" in d) q.tex("nextPic", 5, second).f("nextMix", frac)
        it.keyColor?.let { c -> q.f("keyC", (c shr 16 and 255) / 255f, (c shr 8 and 255) / 255f, (c and 255) / 255f).f("klo", it.v("k.lo", rel)).f("khi", it.v("k.hi", rel)).f("kspill", it.v("k.spill", rel)).f("kcurve", it.v("k.curve", rel)).f("kchoke", it.v("k.choke", rel)).f("kluma", it.v("k.luma", rel)).f("kview", if (live && it.p("k.view") > 0) 1f else 0f) }
        if ("ADJ" in d) q.fv("adj", FloatArray(18) { i -> val id = ADJ[i]; it.v(id, rel) }).f("seed", (rel / 41_000 % 97).toFloat()).f("gs", max(1f, min(ow, oh) / 1080f)).f("oasp", ow.toFloat() / oh)
        if ("HSL" in d) q.v3("hsl", FloatArray(24) { i -> it.v("h.${i / 3}.${"hsl"[i % 3]}", rel) })
        if ("CURVE" in d) q.tex("curve", 4, curveTex(it, rel))
        if (lut != null) q.tex("lut", 3, lut.first, GL_TEXTURE_3D).f("lutN", lut.second.toFloat()).f("lutMix", it.v("lut", rel))
        stab?.let { s -> val c = s.at(it.srcTime(rel), it.v("stab", rel)); q.v4("stab", c) }
        if (matte != 0) q.tex("mat0", 6, matte).f("mtF", it.v("mt.f", rel)).f("mtE", it.v("mt.e", rel)).i("minv", if (it.mask.invert && it.mask.shape == "none") 1 else 0)
        Gl.draw()
    }
    private val curFb: Int get() = boundFb
    private var boundFb = 0

    private fun lutTex(id: String): Pair<Int, Int>? = luts[id] ?: runCatching {
        val c: Cube = if (id.startsWith("/")) Cube.parse(File(id).readText()) else Looks.get(id)?.let { Looks.bake(it) } ?: return null
        (Gl.cube(c.n, c.data) to c.n).also { luts[id] = it }
    }.getOrNull()

    private fun curveTex(it: Item, rel: Long): Int {
        val v = FloatArray(29); var i = 0; for (c in "mrgb") for (k in 0..4) v[i++] = it.v("cv.$c.$k", rel); for (z in "smh") for (c in "rgb") v[i++] = it.v("w.$z.$c", rel)
        val key = v.contentToString(); val slot = pair(it); val e = curves[slot]; if (e?.key == key) return e.id
        val px = ByteArray(1024); val fine = if (hdr) FloatArray(1024) { 1f } else null  // 256 steps are not enough for a 10-bit picture
        fun spline(o: Int, x: Float): Float { val s = x * 4; val a = s.toInt().coerceAtMost(3); val f = s - a; fun p(n: Int) = v[o + n.coerceIn(0, 4)]
val m0 = (p(a + 1) - p(a - 1)) / 2; val m1 = (p(a + 2) - p(a)) / 2; val f2 = f * f; val f3 = f2 * f; return (2 * f3 - 3 * f2 + 1) * p(a) + (f3 - 2 * f2 + f) * m0 + (-2 * f3 + 3 * f2) * p(a + 1) + (f3 - f2) * m1 }
        for (n in 0..255) { val x = n / 255f; for (c in 0..2) { var y = x + spline(5 + c * 5, x) * .5f; y = y.coerceIn(0f, 1f); y += spline(0, y) * .5f; val sh = (1 - y) * (1 - y); val hi = y * y; val md = 1 - sh - hi; y += v[20 + c] * .3f * sh + v[23 + c] * .3f * md * 1.4f + v[26 + c] * .3f * hi; fine?.set(n * 4 + c, y.coerceIn(0f, 1f)); px[n * 4 + c] = (y.coerceIn(0f, 1f) * 255 + .5f).toInt().toByte() }; px[n * 4 + 3] = -1 }
        val id = if (fine != null) Gl.rgba16f(256, 1, fine, e?.id ?: 0) else Gl.rgba(256, 1, px, e?.id ?: 0); curves[slot] = Tex(id, key, 256, 1, tick); return id
    }

    private val readBuf = ByteBuffer.allocateDirect(Segmenter.N * Segmenter.N * 4).order(ByteOrder.nativeOrder())
    private fun matteFor(it: Item, rel: Long, tex: Int, target: Int, sw: Int, sh: Int, v: VideoSource?): Int {
        val m = it.mask; if (m.ai.isEmpty()) return 0
        val fb = IntArray(1); glGetIntegerv(GL_FRAMEBUFFER_BINDING, fb, 0); boundFb = fb[0]
        if (m.ai == "matte") { val f = m.file ?: return 0; val mf = mattes[f] ?: runCatching { MatteFile(File(f)) }.onFailure { x -> Log.e("VidKiln", "matte $f", x); if (!live) error("The cutout of ${it.label} is missing. Select the object again.") }.getOrNull()?.also { x -> mattes[f] = x } ?: return 0; val n = mf.index(it.srcTime(rel)); if (n < 0) return 0; val e = matteTex[it.id]; if (e?.key == "$f#$n") return e.id; val id = Gl.r8(mf.w, mf.h, mf.read(n), e?.id ?: 0); matteTex[it.id] = Tex(id, "$f#$n", mf.w, mf.h, tick); return id }
        // Slow motion and groups arrive as plain textures, so their time has to come from elsewhere or the first cutout would stay for the whole clip.
        val at = v?.pts ?: (if (it.kind == Kind.VIDEO && it.smooth != "off" && it.speedAt(rel) < .95f) pairs[pair(it)]?.pa else null) ?: if (it.kind == Kind.IMAGE && it.src?.animated != true) 0L else rel
        val key = "$at|$sw|${it.src?.uri}"; val e = matteTex[it.id]; if (e != null && e.key == key) return e.id
        // A painted style hides people from the detector, so it looks at the untouched original instead.
        val raw = if (it.style != null) it.src?.original else null; var pt = tex; var tg = target; var vs = v; var pw = sw; var ph = sh
        if (raw != null && it.kind == Kind.IMAGE) { val x = bitmapTex("${it.id}~raw", "$raw|1024") { Images.get(ctx, raw, 1024, wait || !live) { invalidate() } } ?: return e?.id ?: 0; pt = x.id; tg = 0; vs = null; pw = x.w; ph = x.h }
        else if (raw != null) { val o = sources.get("${it.id}~raw", raw, at); if (o != null && o.frame(at, wait, cancel)) { val turned = o.rotation % 180 != 0; pt = o.tex; tg = Gl.OES; vs = o; pw = if (turned) o.height else o.width; ph = if (turned) o.width else o.height } }
        val s = segmenter ?: runCatching { Segmenter(ctx) }.onFailure { x -> Log.e("VidKiln", "segmenter", x) }.getOrNull()?.also { x -> segmenter = x } ?: return 0
        val was = pool.half; pool.half = false; val f = pool.get(Segmenter.N, Segmenter.N); pool.half = was; f.bind(); val fs = if (tg != Gl.OES) emptySet() else if (vs == null) CAM else camera(vs); base(prog("content:" + fs.joinToString(","), sdr = true) { Shaders.content(fs) }.use(), pt, tg, vs, pw, ph); Gl.draw(); Gl.read(f, readBuf); pool.put(f)
        val out = s.person(readBuf, it.id, at); val id = Gl.r8(Segmenter.N, Segmenter.N, out, e?.id ?: 0); matteTex[it.id] = Tex(id, key, Segmenter.N, Segmenter.N, tick); return id
    }

    // ---- effects ----
    private fun fxRun(d: FxDef, p: FloatArray, tex: Int, sw: Int, sh: Int, out: Fbo, rel: Long, dur: Long, mix: Float, hist0: String? = null, far: Int = 0) { val hist = if (hdr && hist0 != null) "$hist0~hdr" else hist0
        val r = d.blur?.invoke(p)?.times(min(out.w, out.h)) ?: 0f; val b = if (d.blur != null && tex != 0) blur(tex, sw, sh, r.coerceAtLeast(.1f)) else null
        out.bind(); glDisable(GL_BLEND)
        val h = hist?.let { history[it] }; val fresh = h == null || h.first.w != out.w || h.first.h != out.h || rel < h.second || rel - h.second > 400_000
        val age = if (fresh || rel == h!!.second) 1f else (rel - h!!.second) / 33_333f  // trails must fade per second, not per frame drawn
        fxProg(d).use().f("fr", age).tex("tex", 0, tex).tex("tblur", 1, b?.tex ?: 0).tex("tprev", 2, if (fresh) tex else h!!.first.tex).f("res", out.w.toFloat(), out.h.toFloat()).f("t", rel / 1e6f).f("prog", (rel.toFloat() / dur.coerceAtLeast(1)).coerceIn(0f, 1f)).f("mixv", mix).fv("p", p).lim(far); Gl.draw(); pool.put(b)
        if (hist != null && (fresh || rel != h!!.second)) { val k = if (h != null && h.first.w == out.w && h.first.h == out.h) h.first else { h?.first?.delete(); Fbo(out.w, out.h, pool.half) }; copy(out, k); history[hist] = k to rel }
    }
    private fun params(it: Item, f: com.riyadm.vidkiln.model.Fx, d: FxDef, rel: Long) = FloatArray(8) { i -> d.params.getOrNull(i)?.let { q -> val k = Effects.key(f.uid, q.id); if (it.has(k)) it.v(k, rel) else q.def } ?: 0f }
    private fun effects(it: Item, rel: Long, c0: Content): Content {
        var c = c0; if (it.fx.isEmpty()) return c; val mix = it.v("fxmix", rel)
        for (f in it.fx) { val d = if (f.on) Effects.get(f.id) ?: continue else continue; val o = pool.get(c.w, c.h); fxRun(d, params(it, f, d, rel), c.tex, c.w, c.h, o, rel, it.dur, mix, if (d.feedback) f.uid else null, reach(it)); pool.put(c.own); c = Content(o.tex, o, c.w, c.h) }
        return c
    }

    /** Effect and adjustment layers: process everything below, optionally inside a mask or a smaller box. */
    private fun effectLayer(p: Project, it: Item, rel: Long, t: Long, cv: Fbo, w: Int, h: Int): Fbo {
        val a = it.v("alpha", rel) * Anims.pose(it, rel, false, false).alpha; if (a <= .002f) return cv
        val g = if (!plain(it, rel)) { val f = pool.get(w, h); f.bind(); shade(it.copy(mask = it.mask.copy(ai = "")), rel, cv.tex, 0, w, h, null, 0f, 0, false, w, h); Content(f.tex, f, w, h) } else Content(cv.tex, null, w, h)
        val e = effects(it, rel, g); if (e.own == null) return cv
        val whole = it.mask.shape == "none" && it.maskBy == null && Params.transform.none { q -> it.has(q.id) && it.v(q.id, rel) != q.def } && it.parent == null && it.blend == "normal"
        if (whole && a >= .999f) { pool.put(cv); return e.own }
        val m = pool.get(w, h); m.clear(); val q = geo.quad(p, it, rel, t, w.toFloat(), h.toFloat(), w, h, Pose()); composite(p, it, rel, t, white(), q, m, 1f, w, h, Pose(), w.toFloat() / h)
        val o = pool.get(w, h); o.bind(); glDisable(GL_BLEND)
        if (it.blend != "normal") { val tmp = pool.get(w, h); blend(cv.tex, e.tex, mode(it.blend), tmp); prog("mixm") { MIXM }.use().tex("a", 0, cv.tex).tex("b", 1, tmp.tex).tex("m", 2, m.tex).f("k", a); o.bind(); Gl.draw(); pool.put(tmp) } else { prog("mixm") { MIXM }.use().tex("a", 0, cv.tex).tex("b", 1, e.tex).tex("m", 2, m.tex).f("k", a); Gl.draw() }
        pool.put(m); pool.put(e.own); pool.put(cv); return o
    }
    private var whiteTex = 0
    private fun white(): Int { if (whiteTex == 0) whiteTex = Gl.rgba(1, 1, byteArrayOf(-1, -1, -1, -1)); return whiteTex }

    // ---- placement ----
    private fun sdf(it: Item): Int { val k = if (it.mask.shape == "path") "path${it.mask.path.hashCode()}" else it.mask.shape; if (k !in sdfs && sdfs.size > 48) sdfs.keys.filter { x -> x.startsWith("path") }.forEach { x -> Gl.delTex(sdfs.remove(x)!!) }; return sdfs.getOrPut(k) { Gl.r16f(192, 192, Shapes.sdf(it.mask.shape, it.mask.path)) } }

    private fun composite(p: Project, it: Item, rel: Long, t: Long, tex: Int, q: FloatArray, to: Fbo, alpha: Float, w: Int, h: Int, o: Pose, asp: Float, gx: Float = 1f, gy: Float = 1f, add: Boolean = false) {
        val mk = it.maskBy?.let { id -> p.layers.find { l -> l.id == id && l.id != it.id && t >= l.start && t < l.end } }; val mt = if (mk != null) { val f = pool.get(w, h); f.clear(); drawItem(p, mk.copy(hidden = false, maskBy = null, blend = "normal"), t - mk.start, t, f, w, h, false, 1) } else null
        to.bind(); glEnable(GL_BLEND); if (add) glBlendFunc(GL_ONE, GL_ONE) else glBlendFuncSeparate(GL_ONE, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA); val shape = it.mask.shape != "none"
        val c = prog("composite", Shaders.QUAD) { Shaders.COMPOSITE }.use().v3("q", q).tex("tex", 0, tex).f("alpha", alpha).i("useSdf", if (shape) 1 else 0).i("useMatte", if (mt != null) 1 else 0).i("lumaM", if (it.maskLuma) 1 else 0).i("inv", if (it.mask.invert && shape) 1 else 0).f("wipe", o.w0, o.w1, o.w2, o.w3).f("cres", w.toFloat(), h.toFloat()).f("grow", gx, gy).f("edge", if (straight(q, w, h)) 0f else 1f).i("band", if (it.mask.shape == "linear" || it.mask.shape == "mirror") 1 else 0)
        c.tex("sdf", 1, if (shape) sdf(it) else 0).tex("matte", 2, mt?.tex ?: 0)
        if (shape) { val round = if (it.mask.shape == "rect") it.v("m.round", rel) else 0f; c.f("mc", it.v("m.x", rel), it.v("m.y", rel)).f("ms", it.v("m.w", rel).coerceAtLeast(.01f), it.v("m.h", rel).coerceAtLeast(.01f)).f("mr", it.v("m.r", rel) * PI.toFloat() / 180).f("mf", it.v("m.f", rel)).f("mround", round).f("asp", asp) }
        Gl.draw(); glDisable(GL_BLEND); pool.put(mt)
    }
    /** Upright quads end on pixel borders; turned ones need their edges softened. */
    private fun straight(q: FloatArray, w: Int, h: Int): Boolean {
        fun x(a: Int, b: Int) = abs(q[a * 3] - q[b * 3]) * w < .02f
        fun y(a: Int, b: Int) = abs(q[a * 3 + 1] - q[b * 3 + 1]) * h < .02f
        return y(0, 1) && y(2, 3) && x(0, 2) && x(1, 3) || x(0, 1) && x(2, 3) && y(0, 2) && y(1, 3)
    }
    /** An opaque picture that lands exactly on the canvas can replace it, which saves the backdrop and a full-size pass. */
    private fun covers(it: Item, rel: Long, c: Content, q: FloatArray, o: Pose, alpha: Float, w: Int, h: Int) = (it.kind == Kind.VIDEO && it.src?.alpha.isNullOrEmpty() || it.kind == Kind.COLOR) && c.own != null && c.w == w && c.h == h && alpha >= .999f && it.blend == "normal" && it.fx.isEmpty() && it.keyColor == null && it.stab == null &&
        it.mask.shape == "none" && it.mask.ai.isEmpty() && it.maskBy == null && !any(it, "z") && it.v("mblur", rel) <= .01f && o.blur <= .01f && o.split <= .01f && o.w0 <= 0f && o.w1 <= 0f && o.w2 >= 1f && o.w3 >= 1f && FULL.indices.all { i -> abs(q[i] - FULL[i]) < 1e-4f }
    private fun mode(id: String) = Shaders.blendModes.indexOfFirst { it.first == id }.coerceAtLeast(0)
    private fun blend(dst: Int, top: Int, m: Int, out: Fbo) { out.bind(); glDisable(GL_BLEND); prog("blend") { Shaders.BLEND }.use().tex("dst", 0, dst).tex("top", 1, top).i("mode", m).lim(2); Gl.draw() }

    private fun drawItem(p: Project, it: Item, rel: Long, t: Long, cv0: Fbo, w: Int, h: Int, main: Boolean, depth: Int): Fbo {
        var cv = cv0; if (it.hidden && main) return cv
        val o = Anims.pose(it, rel, Anims.perLetter(it), it.kind == Kind.DRAW); val alpha = (it.v("alpha", rel) * o.alpha).coerceIn(0f, 1f); val (bw, bh) = geo.baseSize(it, w, h, rel)
        var px = (it.v("scale", rel) * max(it.v("sx", rel), it.v("sy", rel)) * max(1f, max(o.sx, o.sy).coerceAtMost(1.5f))).coerceIn(.02f, 8f)
        // While the size is animated it moves in steps, or every frame would allocate textures of a new size.
        if (o.sx != 1f || o.sy != 1f || it.keys.keys.any { k -> k in SIZES }) px = (ceil(px * 8) / 8).coerceAtMost(8f)
        // A blurred backdrop is made from the clip, so it needs the content even while the clip itself is invisible.
        val back = main && it.kind.visual && it.backdrop != "none"; val seen = alpha > .002f; var c = if (seen || back && it.backdrop != "color") content(p, it, rel, w, h, bw, bh, px, depth) else null
        val q = if (c != null) geo.quad(p, it, rel, t, bw, bh, w, h, o, c.gx, c.gy) else FULL; val cover = c != null && covers(it, rel, c, q, o, alpha, w, h)
        if (back && !cover) backdrop(it, rel, c, cv, w, h)
        if (c != null && cover) { pool.put(cv); cv = c.own!! } else if (c != null && !seen) pool.put(c.own) else if (c != null) {
            if (o.blur > .01f) { val b = blur(c.tex, c.w, c.h, o.blur * .12f * min(c.w, c.h)); pool.put(c.own); c = Content(b.tex, b, b.w, b.h, c.gx, c.gy) }
            if (o.split > .01f) { val d = Effects.get("rgb")!!; val f = pool.get(c.w, c.h); fxRun(d, FloatArray(8).also { a -> a[0] = o.split }, c.tex, c.w, c.h, f, rel, it.dur, 1f, far = reach(it)); pool.put(c.own); c = Content(f.tex, f, c.w, c.h, c.gx, c.gy) }
            val sha = it.v("s.a", rel); val glo = it.v("g.a", rel); val out = it.v("o.a", rel); val mb = it.v("mblur", rel); val m = mode(it.blend); val styled = sha > 0 || glo > 0 || out > 0; val asp = bw * it.v("sx", rel) / (bh * it.v("sy", rel)).coerceAtLeast(1f)
            val moving = mb > .01f && (it.animIn != null || it.animOut != null || it.animLoop != null || it.keys.keys.any { k -> k in MOVES })
            if (!styled && m == 0 && !moving) composite(p, it, rel, t, c.tex, q, cv, alpha, w, h, o, asp, c.gx, c.gy)
            else {
                val was = pool.half; if (moving && floatOk) pool.half = true; val top = pool.get(w, h); pool.half = was; top.clear()
                if (moving) motion(p, it, rel, t, c, bw, bh, mb, top, w, h, asp) else composite(p, it, rel, t, c.tex, q, top, 1f, w, h, o, asp, c.gx, c.gy)
                val ref = min(w, h); cv.bind()
                fun style(r: Float, md: Int, col: Int, k: Float, dx: Float, dy: Float) { val b = blur(top.tex, w, h, (r * ref).coerceAtLeast(.6f)); cv.bind(); glEnable(GL_BLEND); glBlendFuncSeparate(GL_ONE, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA); prog("style") { Shaders.STYLE }.use().tex("tex", 0, b.tex).f("off", dx, dy).color("col", col or 0xFF000000.toInt()).i("mode", md).f("k", k * alpha); Gl.draw(); glDisable(GL_BLEND); pool.put(b) }
                if (sha > 0) { val an = it.v("s.an", rel) * PI.toFloat() / 180; val di = it.v("s.d", rel) * ref; style(it.v("s.b", rel), 0, it.shadowColor, sha, cos(an) * di / w, sin(an) * di / h) }
                if (glo > 0) { style(it.v("g.r", rel), 1, it.glowColor, glo, 0f, 0f); style(it.v("g.r", rel) * .35f, 1, it.glowColor, glo * .7f, 0f, 0f) }
                if (out > 0) style(it.v("o.w", rel) * .55f, 2, it.outlineColor, out, 0f, 0f)
                if (m == 0) { cv.bind(); over(top.tex, alpha) } else { if (alpha < .999f) { val f = pool.get(w, h); copy(top, f, alpha); val r = pool.get(w, h); blend(cv.tex, f.tex, m, r); pool.put(f); pool.put(cv); cv = r } else { val r = pool.get(w, h); blend(cv.tex, top.tex, m, r); pool.put(cv); cv = r } }
                pool.put(top)
            }
            pool.put(c.own)
        }
        it.graphic?.let { g -> val a = if (it.graphicB == null) 0 else it.graphicA; val b = it.graphicB ?: it.dur; if (rel < a || rel >= b) return@let; val scale = if (live) min(1f, 900f / min(w, h)) else 1f; val x = canvasTex("${it.id}#g", (w * scale).toInt(), (h * scale).toInt()) { cx, cw, ch -> Titles.draw(cx, g, cw, ch, (rel - a) / 1e6f, (b - a) / 1e6f, it.graphicText, it.tint) { n -> Fonts.get(ctx, n) } }; cv.bind(); over(x.id, 1f) }
        return cv
    }

    /** Averages the item over the time the shutter is open. */
    private fun motion(p: Project, it: Item, rel: Long, t: Long, c: Content, bw: Float, bh: Float, k: Float, to: Fbo, w: Int, h: Int, asp: Float) {
        val n = if (live) 8 else 20; val span = (k * 40_000).toLong(); val at = LongArray(n) { i -> (rel + span * i / n - span / 2).coerceIn(0, it.dur - 1) }
        val os = at.map { r -> Anims.pose(it, r, Anims.perLetter(it), false) }; val qs = at.mapIndexed { i, r -> geo.quad(p, it, r, t + r - rel, bw, bh, w, h, os[i], c.gx, c.gy) }
        val still = (1 until n).all { i -> qs[i].contentEquals(qs[0]) && os[i].w0 == os[0].w0 && os[i].w1 == os[0].w1 && os[i].w2 == os[0].w2 && os[i].w3 == os[0].w3 }
        if (still) { composite(p, it, rel, t, c.tex, qs[0], to, 1f, w, h, os[0], asp, c.gx, c.gy); return }
        if (to.half) { for (i in 0 until n) composite(p, it, at[i], t, c.tex, qs[i], to, 1f / n, w, h, os[i], asp, c.gx, c.gy, true); return }
        // In 8 bits a sum of small parts turns into visible steps, so keep a running average instead.
        val tmp = pool.get(w, h)
        for (i in 0 until n) { tmp.clear(); composite(p, it, at[i], t, c.tex, qs[i], tmp, 1f, w, h, os[i], asp, c.gx, c.gy); to.bind(); glEnable(GL_BLEND); glBlendColor(0f, 0f, 0f, 1f / (i + 1)); glBlendFunc(GL_CONSTANT_ALPHA, GL_ONE_MINUS_CONSTANT_ALPHA); prog("copy") { Shaders.COPY }.use().f("alpha", 1f).tex("tex", 0, tmp.tex); Gl.draw(); glDisable(GL_BLEND) }
        pool.put(tmp)
    }

    private fun backdrop(it: Item, rel: Long, c: Content?, cv: Fbo, w: Int, h: Int) {
        if (it.backdrop == "color") { cv.bind(); val k = it.backdropColor; solid((k shr 16 and 255) / 255f, (k shr 8 and 255) / 255f, (k and 255) / 255f, 1f); return }
        c ?: return; val amt = if (it.has("bdb")) it.p("bdb") else .5f; val sw = 256; val sh = max(2, 256 * h / w); val f = pool.get(sw, sh); f.bind(); glDisable(GL_BLEND); val ca = c.w.toFloat() / c.h; val oa = w.toFloat() / h; val kx = if (ca > oa) oa / ca else 1f; val ky = if (ca > oa) 1f else ca / oa
        prog("cover") { Shaders.HEAD + "uniform sampler2D tex; uniform vec2 k; void main(){ vec4 c=texture(tex,(uv-0.5)*k*0.94+0.5); o=vec4(c.rgb*0.72+0.0,1.0); }" }.use().tex("tex", 0, c.tex).f("k", kx, ky); Gl.draw()
        val b = blur(f.tex, sw, sh, 2f + amt * 22f); cv.bind(); prog("copy") { Shaders.COPY }.use().f("alpha", 1f).tex("tex", 0, b.tex); Gl.draw(); pool.put(f); pool.put(b)
    }

    // ---- housekeeping ----
    private fun prewarm(p: Project, t: Long) {
        val soon = (p.main + p.layers).filter { it.kind == Kind.VIDEO && it.start > t && it.start - t < SEC * 6 / 10 && !it.hidden }.take(2)
        for (n in soon) { val s = n.src ?: continue; val uri = if (live && useProxy && s.proxy != null && s.alpha.isEmpty()) s.proxy else s.uri; val v = sources.get(n.id, uri, n.trimIn) ?: continue; runCatching { AlphaVideo.fit(ctx, s, v, n.trimIn) }; if (v.pts == VideoSource.NONE || abs(v.pts - n.trimIn) > SEC && v.pts > n.trimIn) runCatching { v.frame(n.trimIn, false) } }
    }
    private fun trim() {
        bitmaps.entries.filter { tick - it.value.used > 240 }.forEach { Gl.delTex(it.value.id); bitmaps.remove(it.key) }
        matteTex.entries.filter { tick - it.value.used > 600 }.forEach { Gl.delTex(it.value.id); matteTex.remove(it.key) }
        if (pairs.size > 3) pairs.keys.first().let { k -> pairs.remove(k)!!.let { q -> pool.put(q.a); pool.put(q.b); pool.put(q.f); pool.put(q.g) } }
        if (history.size > 8) history.keys.first().let { history.remove(it)!!.first.delete() }; sources.trim(if (live) 900 else 90)
    }
    /** Forgets generated files that were rewritten (mattes, stabilisation paths). */
    fun forget(path: String) { mattes.remove(path)?.close(); stabs.remove(path); matteTex.values.forEach { it.key = "" } }
    fun release() {
        sources.release(); pool.clear(); segmenter?.close(); progs.values.forEach { it.delete() }; bitmaps.values.forEach { Gl.delTex(it.id) }; mattes.values.forEach { it.close() }; history.values.forEach { it.first.delete() }; pairs.values.forEach { it.a.delete(); it.b.delete(); it.f?.delete(); it.g?.delete() }
        luts.values.forEach { Gl.delTex(it.first) }; sdfs.values.forEach { Gl.delTex(it) }; curves.values.forEach { Gl.delTex(it.id) }; matteTex.values.forEach { Gl.delTex(it.id) }; Gl.delTex(whiteTex)
    }
    companion object {
        private val SCALES = floatArrayOf(1020f, 1023f, 1023.984375f); private val CAM = setOf("OES"); private val DEEP = setOf("OES", "WIDE"); private val RAW = setOf("OES", "WIDE", "Y2Y")
        /** Limits of the signal per [reach]. Pure BT.2020 red in SDR is 1.26; a pure BT.2020 colour can go a third as far below zero as above. */
        private val LOW = floatArrayOf(0f, -1f, -HdrMath.TOP); private val HIGH = floatArrayOf(1f, 1.27f, HdrMath.TOP)
        private val ADJ = listOf("exp", "bri", "con", "sat", "vib", "tem", "tin", "hil", "sha", "whi", "bla", "gai", "gam", "lif", "hue", "fad", "gra", "vig").map { "a.$it" }
        private val SIZES = setOf("scale", "sx", "sy")
        /** The whole canvas as a quad: x, y, weight for TL TR BL BR. */
        private val FULL = floatArrayOf(0f, 0f, 1f, 1f, 0f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)
        private val MOVES = setOf("x", "y", "z", "scale", "sx", "sy", "rot", "rx", "ry")
        /** Decoder textures get a unit of their own: some drivers mix up external and 2D textures bound to the same one. */
        private const val OES_UNIT = 8
        private const val MIXM = Shaders.HEAD + "uniform sampler2D a,b,m; uniform float k; void main(){ o=mix(texture(a,uv),texture(b,uv),texture(m,uv).a*k); }"
    }
}
