package com.riyadm.vidkiln.engine.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import java.io.ByteArrayOutputStream

/** Animated WebP with access to any moment. The platform can only play these from start to end, so frames are cut out of the file and decoded one by one. */
class WebpAnim private constructor(private val b: ByteArray, val w: Int, val h: Int, private val frames: List<Frame>) {
    private class Frame(val at: Int, val end: Int, val x: Int, val y: Int, val w: Int, val h: Int, val ms: Int, val blend: Boolean, val clear: Boolean)
    /** Length in milliseconds. */
    val length = frames.sumOf { it.ms }; val count get() = frames.size
    private val page: Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); private val cv = Canvas(page); private var last = -1; private val over = Paint(); private val put = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }

    fun index(ms: Long): Int { var t = if (length > 0) ms.coerceAtLeast(0) % length else 0; for ((i, f) in frames.withIndex()) { if (t < f.ms) return i; t -= f.ms }; return frames.lastIndex }
    /** The whole picture at frame [i]. The bitmap is reused by the next call. */
    @Synchronized fun frame(i: Int): Bitmap { if (i < last) { last = -1 }; if (last < 0) page.eraseColor(0)
        for (k in last + 1..i) { frames.getOrNull(k - 1)?.takeIf { it.clear }?.let { p -> cv.save(); cv.clipRect(p.x, p.y, p.x + p.w, p.y + p.h); cv.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR); cv.restore() }; val f = frames[k]; val s = still(f); BitmapFactory.decodeByteArray(s, 0, s.size)?.let { d -> cv.drawBitmap(d, f.x.toFloat(), f.y.toFloat(), if (f.blend) over else put); d.recycle() } }
        last = i; return page }
    /** Wraps one frame's data as a normal still WebP file. */
    private fun still(f: Frame): ByteArray { val o = ByteArrayOutputStream(f.end - f.at + 40); val alpha = tag(f.at) == "ALPH"; val size = 4 + (f.end - f.at) + if (alpha) 18 else 0; fun le(v: Int, n: Int) { for (k in 0 until n) o.write(v shr (8 * k)) }
        o.write("RIFF".toByteArray()); le(size, 4); o.write("WEBP".toByteArray()); if (alpha) { o.write("VP8X".toByteArray()); le(10, 4); le(0x10, 4); le(f.w - 1, 3); le(f.h - 1, 3) }; o.write(b, f.at, f.end - f.at); return o.toByteArray() }
    private fun tag(i: Int) = String(b, i, 4, Charsets.US_ASCII)

    companion object {
        private val open = object : android.util.LruCache<String, WebpAnim>(48 shl 20) { override fun sizeOf(k: String, v: WebpAnim) = v.b.size + v.w * v.h * 4 }
        fun of(c: android.content.Context, uri: String): WebpAnim? = open.get(uri) ?: runCatching { openStream(c, uri).use { open(it.readBytes()) } }.getOrNull()?.also { open.put(uri, it) }
        /** True for a file whose first bytes announce an animation. */
        fun animated(head: ByteArray) = head.size > 20 && String(head, 0, 4, Charsets.US_ASCII) == "RIFF" && String(head, 8, 8, Charsets.US_ASCII) == "WEBPVP8X" && head[20].toInt() and 2 != 0
        fun open(b: ByteArray): WebpAnim? {
            if (!animated(b)) return null; fun le(i: Int, n: Int): Int { var v = 0; for (k in 0 until n) v = v or ((b[i + k].toInt() and 255) shl (8 * k)); return v }
            val w = le(24, 3) + 1; val h = le(27, 3) + 1; if (w.toLong() * h > 40_000_000L) return null; val out = ArrayList<Frame>(); var i = 12
            while (i + 8 <= b.size) { val n = le(i + 4, 4); val d = i + 8; if (n < 0 || n > b.size - d) break
                if (String(b, i, 4, Charsets.US_ASCII) == "ANMF" && n > 16) { val fl = b[d + 15].toInt(); val f = Frame(d + 16, d + n, le(d, 3) * 2, le(d + 3, 3) * 2, le(d + 6, 3) + 1, le(d + 9, 3) + 1, le(d + 12, 3).let { if (it < 11) 100 else it }, fl and 2 == 0, fl and 1 != 0); if (f.x + f.w <= w && f.y + f.h <= h) out += f }
                i = d + n + (n and 1) }
            return if (out.isEmpty()) null else WebpAnim(b, w, h, out)
        }
    }
}
