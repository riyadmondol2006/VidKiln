package com.riyadm.vidkiln.engine.ai

import android.content.Context
import android.content.res.AssetManager
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** The models are packed in the app file, which saves a tenth of them. They are unpacked into memory while a tool uses them, which takes a fraction of a second for the largest. */
internal fun model(c: Context, name: String, threads: Int = 4): Interpreter = c.assets.open("models/$name", AssetManager.ACCESS_STREAMING).use { i ->
    val b = ByteBuffer.allocateDirect(i.available()).order(ByteOrder.nativeOrder()); val t = ByteArray(1 shl 16); while (true) { val n = i.read(t); if (n < 0) break; b.put(t, 0, n) }; check(!b.hasRemaining()) { "model $name is not complete" }; b.rewind()
    Interpreter(b, Interpreter.Options().setNumThreads(threads))
}
internal fun floats(n: Int): ByteBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())

/** Person segmentation for the background remover. */
class Segmenter(c: Context) {
    private val net = model(c, "selfie_segmenter.lite")
    private val inp = floats(N * N * 3); private val out = floats(N * N)
    private val last = HashMap<String, Pair<Long, FloatArray>>()

    /** [rgba] is an N x N frame. Successive frames of one [id] are smoothed to stop edge flicker. */
    fun person(rgba: ByteBuffer, id: String, pts: Long): ByteArray {
        inp.rewind(); rgba.rewind(); for (i in 0 until N * N) { inp.putFloat((rgba.get().toInt() and 255) / 255f); inp.putFloat((rgba.get().toInt() and 255) / 255f); inp.putFloat((rgba.get().toInt() and 255) / 255f); rgba.get() }
        inp.rewind(); out.rewind(); net.run(inp, out); out.rewind(); val p = last[id]; val near = p != null && kotlin.math.abs(pts - p.first) in 1..120_000; val cur = FloatArray(N * N); val r = ByteArray(N * N)
        for (i in cur.indices) { var v = out.getFloat().coerceIn(0f, 1f); if (near) { val q = p!!.second[i]; val k = min(1f, .55f + kotlin.math.abs(v - q) * 1.4f); v = q + (v - q) * k }; cur[i] = v; r[i] = (v * 255).toInt().toByte() }
        if (last.size > 6) last.clear(); last[id] = pts to cur; return r
    }
    fun close() = net.close()
    companion object { const val N = 256 }
}

/** Selects any object from brush strokes or taps. */
class MagicTouch(c: Context) {
    private val net = model(c, "magic_touch.lite"); private val inp = floats(N * N * 4); private val out = floats(N * N)
    /** [heat] marks the wanted object (1) on an N x N frame. */
    fun run(rgba: ByteBuffer, heat: FloatArray): FloatArray {
        inp.rewind(); rgba.rewind(); for (i in 0 until N * N) { repeat(3) { inp.putFloat((rgba.get().toInt() and 255) / 255f) }; rgba.get(); inp.putFloat(heat[i]) }
        inp.rewind(); out.rewind(); net.run(inp, out); out.rewind(); return FloatArray(N * N) { out.getFloat().coerceIn(0f, 1f) }
    }
    fun close() = net.close()
    companion object {
        const val N = 512
        fun heat(strokes: List<com.riyadm.vidkiln.model.MaskStroke>, add: Boolean): FloatArray { val h = FloatArray(N * N); for (s in strokes.filter { it.add == add }) { val r = max(4f, s.size * N * .5f); path(s.pts) { x, y -> dot(h, x * N, y * N, min(r, 10f)) } }; return h }
        fun path(p: List<Float>, f: (Float, Float) -> Unit) { for (i in 0 until p.size / 2) { f(p[i * 2], p[i * 2 + 1]); if (i > 0) { val dx = p[i * 2] - p[i * 2 - 2]; val dy = p[i * 2 + 1] - p[i * 2 - 1]; val n = (hypot(dx, dy) * 120).toInt(); for (k in 1 until n) f(p[i * 2 - 2] + dx * k / n, p[i * 2 - 1] + dy * k / n) } } }
        fun dot(h: FloatArray, cx: Float, cy: Float, r: Float) { for (y in max(0, (cy - r).toInt())..min(N - 1, (cy + r).toInt())) for (x in max(0, (cx - r).toInt())..min(N - 1, (cx + r).toInt())) if (hypot(x - cx, y - cy) <= r) h[y * N + x] = 1f }
        /** Points well inside the mask, used to prompt the next frame. */
        fun interior(m: FloatArray, count: Int = 5): List<Pair<Int, Int>> {
            val out = ArrayList<Pair<Int, Int>>(); val depth = IntArray(64 * 64) { i -> val x = i % 64 * 8 + 4; val y = i / 64 * 8 + 4; if (m[y * N + x] > .6f) 1 else 0 }; var cur = depth
            for (k in 2..24) { val n = cur.copyOf(); var any = false; for (y in 0 until 64) for (x in 0 until 64) if (cur[y * 64 + x] == k - 1 && (x == 0 || cur[y * 64 + x - 1] >= k - 1) && (x == 63 || cur[y * 64 + x + 1] >= k - 1) && (y == 0 || cur[y * 64 - 64 + x] >= k - 1) && (y == 63 || cur[y * 64 + 64 + x] >= k - 1)) { n[y * 64 + x] = k; any = true }; cur = n; if (!any) break }
            for (i in cur.indices.sortedByDescending { cur[it] }) { if (cur[i] == 0 || out.size >= count) break; val x = i % 64; val y = i / 64; if (out.none { hypot((it.first - x).toFloat(), (it.second - y).toFloat()) < 7 }) out += x to y }
            return out.map { it.first * 8 + 4 to it.second * 8 + 4 }
        }
    }
}

/** Compressed per-frame mattes with a time index. */
class MatteFile(f: File) {
    private val r = RandomAccessFile(f, "r"); val w: Int; val h: Int; private val pts: LongArray; private val at: LongArray; private val inf = Inflater()
    init { r.seek(r.length() - 8); val idx = r.readLong(); r.seek(idx); w = r.readInt(); h = r.readInt(); val n = r.readInt(); pts = LongArray(n); at = LongArray(n + 1); for (i in 0 until n) { pts[i] = r.readLong(); at[i] = r.readLong() }; at[n] = idx }
    fun index(t: Long): Int { if (pts.isEmpty()) return -1; val i = pts.binarySearch(t); val k = if (i >= 0) i else -i - 2; return k.coerceIn(0, pts.lastIndex) }
    fun read(i: Int): ByteArray { val b = ByteArray((at[i + 1] - at[i]).toInt()); r.seek(at[i]); r.readFully(b); val o = ByteArray(w * h); inf.reset(); inf.setInput(b); var n = 0; while (n < o.size) { val k = inf.inflate(o, n, o.size - n); if (k <= 0) break; n += k }; return o }
    fun close() { runCatching { r.close() }; inf.end() }

    companion object {
        /** Copies [f] for a clip whose source has lost its first [by] microseconds. Only the times change. */
        fun later(f: File, to: File, by: Long) { f.copyTo(to, true); RandomAccessFile(to, "rw").use { r -> r.seek(r.length() - 8); val p = r.readLong() + 12; r.seek(p - 4); for (i in 0 until r.readInt()) { r.seek(p + i * 16L); val t = r.readLong(); r.seek(p + i * 16L); r.writeLong(t - by) } } }
    }

    class Writer(private val f: File, private val w: Int, private val h: Int) {
        private val tmp = File(f.path + ".tmp"); private val r = RandomAccessFile(tmp, "rw").apply { setLength(0) }; private val idx = ArrayList<Pair<Long, Long>>(); private val d = Deflater(Deflater.BEST_SPEED); private val buf = ByteArray(w * h + 1024)
        fun add(pts: Long, m: ByteArray) { idx += pts to r.filePointer; d.reset(); d.setInput(m); d.finish(); while (!d.finished()) { val n = d.deflate(buf); r.write(buf, 0, n) } }
        fun finish(): File { val p = r.filePointer; r.writeInt(w); r.writeInt(h); r.writeInt(idx.size); idx.forEach { r.writeLong(it.first); r.writeLong(it.second) }; r.writeLong(p); r.close(); d.end(); tmp.renameTo(f); return f }
        fun abort() { r.close(); d.end(); tmp.delete() }
    }
}

/** Camera path of a shaky clip. The correction is derived from strength at playback, so it stays adjustable. */
class StabPath(private val t: LongArray, private val raw: Array<FloatArray>) {
    private var forK = -1f; private var fix: Array<FloatArray> = emptyArray(); private var zoom = 1f
    private fun build(k: Float) {
        forK = k; val n = t.size; val fps = if (n > 1) (n - 1) * 1e6f / (t[n - 1] - t[0]).coerceAtLeast(1) else 30f; val sg = (fps * (.12f + k * 1.6f)).coerceAtLeast(.5f); val r = (sg * 3).toInt(); val g = FloatArray(r + 1) { exp(-.5f * it * it / (sg * sg)) }
        fix = Array(n) { i -> val s = FloatArray(4); var wsum = 0f; for (d in -r..r) { val j = i + d; val m = if (j < 0) -j else if (j >= n) 2 * n - 2 - j else j; if (m !in 0 until n) continue; val w = g[kotlin.math.abs(d)]; wsum += w; for (c in 0..3) { val v = if (j in 0 until n) raw[j][c] else 2 * raw[if (j < 0) 0 else n - 1][c] - raw[m][c]; s[c] += v * w } }; FloatArray(4) { c -> raw[i][c] - s[c] / wsum } }
        // Zoom enough to hide the borders for nearly every frame; the rest are limited to that margin.
        val need = fix.map { max(kotlin.math.abs(it[0]), kotlin.math.abs(it[1])) * 2 + kotlin.math.abs(it[2]) * 1.2f + max(0f, it[3]) }.sorted(); val m = (need.getOrElse((need.size * .98f).toInt()) { 0f }).coerceAtMost(.26f); zoom = 1 - m
        for (f in fix) { val u = max(kotlin.math.abs(f[0]), kotlin.math.abs(f[1])) * 2 + kotlin.math.abs(f[2]) * 1.2f + max(0f, f[3]); if (u > m && u > 0) for (c in 0..3) f[c] *= m / u }
    }
    /** Shader vector: offset x, y, rotation, scale. */
    fun at(time: Long, k: Float): FloatArray {
        if (t.isEmpty()) return floatArrayOf(0f, 0f, 0f, 1f); if (k != forK) build(k)
        val i = t.binarySearch(time).let { if (it >= 0) it else (-it - 2) }.coerceIn(0, t.lastIndex); val j = min(i + 1, t.lastIndex); val f = if (j > i) ((time - t[i]).toFloat() / (t[j] - t[i])).coerceIn(0f, 1f) else 0f; val a = fix[i]; val b = fix[j]; fun m(c: Int) = a[c] + (b[c] - a[c]) * f
        return floatArrayOf(m(0), m(1), -m(2), zoom * exp(m(3)))
    }
    /** The same path for a clip whose source has lost its first [by] microseconds. */
    fun later(by: Long) = StabPath(LongArray(t.size) { t[it] - by }, raw)
    fun save(f: File) = java.io.DataOutputStream(f.outputStream().buffered()).use { o -> o.writeInt(t.size); t.forEachIndexed { i, v -> o.writeLong(v); raw[i].forEach { o.writeFloat(it) } } }

    class Builder(private val w: Int, private val h: Int) {
        private val t = ArrayList<Long>(); private val p = ArrayList<FloatArray>(); private var a = 1.0; private var b = 0.0; private var x = 0.0; private var y = 0.0
        /** Accumulates a frame-to-frame similarity (pixels, origin top-left). */
        fun add(pts: Long, m: FloatArray?) {
            if (m != null && t.isNotEmpty()) { val ma = m[0].toDouble(); val mb = m[1].toDouble(); val cx = w / 2.0; val cy = h / 2.0; val tx = m[2] + ma * cx - mb * cy - cx; val ty = m[3] + mb * cx + ma * cy - cy; val nx = ma * x - mb * y + tx; val ny = mb * x + ma * y + ty; x = nx; y = ny; val na = ma * a - mb * b; b = mb * a + ma * b; a = na }
            t += pts; p += floatArrayOf((x / w).toFloat(), (y / h).toFloat(), atan2(b, a).toFloat().let { r -> val l = p.lastOrNull()?.get(2) ?: 0f; var q = r; while (q - l > PI) q -= 2 * PI.toFloat(); while (q - l < -PI) q += 2 * PI.toFloat(); q }, ln(hypot(a, b)).toFloat())
        }
        fun build() = StabPath(t.toLongArray(), p.toTypedArray())
    }
    companion object { fun load(f: File): StabPath = runCatching { java.io.DataInputStream(f.inputStream().buffered()).use { i -> val n = i.readInt(); val t = LongArray(n); val r = Array(n) { FloatArray(4) }; for (k in 0 until n) { t[k] = i.readLong(); for (c in 0..3) r[k][c] = i.readFloat() }; StabPath(t, r) } }.getOrElse { StabPath(LongArray(0), emptyArray()) } }
}

/** Arbitrary neural style transfer. The style image can be any picture. */
class StyleNet(c: Context, style: android.graphics.Bitmap) {
    private val net = model(c, "style_transfer.lite"); private val vec = floats(100); private val inp = floats(N * N * 3); private val out = floats(N * N * 3)
    init {
        model(c, "style_predict.lite").use { p -> val b = android.graphics.Bitmap.createScaledBitmap(style, 256, 256, true); val px = IntArray(256 * 256); b.getPixels(px, 0, 256, 0, 0, 256, 256); val i = floats(256 * 256 * 3); for (v in px) { i.putFloat((v shr 16 and 255) / 255f); i.putFloat((v shr 8 and 255) / 255f); i.putFloat((v and 255) / 255f) }; i.rewind(); p.run(i, vec) }
    }
    fun run(rgba: ByteBuffer, to: ByteArray) {
        inp.rewind(); rgba.rewind(); for (i in 0 until N * N) { repeat(3) { inp.putFloat((rgba.get().toInt() and 255) / 255f) }; rgba.get() }; inp.rewind(); vec.rewind(); out.rewind()
        net.runForMultipleInputsOutputs(arrayOf(inp, vec), mapOf(0 to out)); out.rewind(); for (i in 0 until N * N) { for (k in 0..2) to[i * 4 + k] = (out.getFloat().coerceIn(0f, 1f) * 255).toInt().toByte(); to[i * 4 + 3] = -1 }
    }
    fun close() = net.close()
    private inline fun Interpreter.use(f: (Interpreter) -> Unit) { try { f(this) } finally { close() } }
    companion object { const val N = 384 }
}
