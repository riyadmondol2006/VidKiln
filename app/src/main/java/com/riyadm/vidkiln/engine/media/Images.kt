package com.riyadm.vidkiln.engine.media

import android.annotation.TargetApi
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Gainmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Movie
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.LruCache
import com.riyadm.vidkiln.engine.gl.HdrMath
import java.io.File
import java.io.InputStream
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.ln

fun openStream(c: Context, uri: String): InputStream = when {
    uri.startsWith("asset:") -> c.assets.open(uri.drop(6)); uri.startsWith("/") -> File(uri).inputStream(); uri.startsWith("file:") -> File(Uri.parse(uri).path!!).inputStream()
    else -> c.contentResolver.openInputStream(Uri.parse(uri)) ?: error("Cannot open $uri")
}

/** Still image and GIF loading. */
object Images {
    private val exec = Executors.newFixedThreadPool(2)
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 5).toInt()) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount / 1024 }
    private val jobs = ConcurrentHashMap<String, Future<Bitmap?>>()
    private val movies = ConcurrentHashMap<String, Movie>()

    /** Returns a cached bitmap, or null while it loads ([ready] fires afterwards). With [wait] it blocks. */
    fun get(c: Context, uri: String, max: Int, wait: Boolean, ready: () -> Unit = {}): Bitmap? {
        val k = "$max|$uri"; cache.get(k)?.let { jobs.remove(k); return it }  // a finished job would keep its picture alive after the cache lets go
        val job = jobs.getOrPut(k) { exec.submit(Callable { runCatching { load(c.applicationContext, uri, max) }.getOrNull().also { b -> if (b != null) cache.put(k, b); ready() } }) }
        if (wait) { val b = runCatching { job.get() }.getOrNull(); jobs.remove(k); return b }
        if (job.isDone) { jobs.remove(k); return runCatching { job.get() }.getOrNull() }
        return null
    }

    /**
     * A photo as the file holds it. [tone] says how [bmp] is coded, as in MediaFormat.tone(); [reach] how far its colours go (0 SDR, 1 beyond BT.709, 2 HDR).
     * [map] and [gain] belong to Ultra HDR: the map, then log2 of its smallest and largest boost, gamma, the two offsets (three numbers each) and the share of the boost a 1000 nit picture gets.
     */
    class Deep(val bmp: Bitmap, val tone: Int, val reach: Int, val map: Bitmap? = null, val gain: FloatArray? = null)
    private val deeps = object : LruCache<String, Deep>((Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()) { override fun sizeOf(k: String, v: Deep) = v.bmp.byteCount / 1024 }
    private val deepJobs = ConcurrentHashMap<String, Future<Deep?>>()
    /** Like [get], but without squeezing the picture into 8-bit sRGB. */
    fun deep(c: Context, uri: String, max: Int, wait: Boolean, ready: () -> Unit = {}): Deep? {
        val k = "$max|$uri"; deeps.get(k)?.let { deepJobs.remove(k); return it }
        val job = deepJobs.getOrPut(k) { exec.submit(Callable { runCatching { loadDeep(c.applicationContext, uri, max) }.getOrNull().also { b -> if (b != null) deeps.put(k, b); ready() } }) }
        if (wait) { val b = runCatching { job.get() }.getOrNull(); deepJobs.remove(k); return b }
        if (job.isDone) { deepJobs.remove(k); return runCatching { job.get() }.getOrNull() }
        return null
    }
    private fun loadDeep(c: Context, uri: String, max: Int): Deep? {
        if (Build.VERSION.SDK_INT < 28 || uri.startsWith("asset:")) return load(c, uri, max)?.let { Deep(it, 0, 0) }
        val b = runCatching { ImageDecoder.decodeBitmap(source(c, uri)) { d, i, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE; val m = maxOf(i.size.width, i.size.height); if (m > max) d.setTargetSize((i.size.width.toLong() * max / m).toInt().coerceAtLeast(1), (i.size.height.toLong() * max / m).toInt().coerceAtLeast(1)) } }.getOrNull() ?: return null
        val cs = b.colorSpace; val t = tone(cs); if (t in 1..2) return Deep(b, t, 2); val g = if (Build.VERSION.SDK_INT >= 34) gain(b) else null
        val srgb = cs == null || cs == ColorSpace.get(ColorSpace.Named.SRGB); val flat = b.config == Bitmap.Config.ARGB_8888; if (flat && srgb || b.config == Bitmap.Config.RGBA_F16 && (srgb || cs == ColorSpace.get(ColorSpace.Named.EXTENDED_SRGB))) return Deep(b, 0, if (g != null) 2 else if (srgb) 0 else 1, g?.first, g?.second)
        if (flat && cs == ColorSpace.get(ColorSpace.Named.DISPLAY_P3)) return Deep(b, 4, if (g != null) 2 else 1, g?.first, g?.second)
        // Everything else, such as Adobe RGB, goes through the system's own colour conversion. Half floats keep what lies outside sRGB.
        val o = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.RGBA_F16, true, ColorSpace.get(ColorSpace.Named.EXTENDED_SRGB)); Canvas(o).drawBitmap(b, 0f, 0f, null); return Deep(o, 0, if (g != null) 2 else 1, g?.first, g?.second)
    }
    /** 1 for HLG, 2 for PQ. Android can name these two from version 14 on. */
    fun tone(cs: ColorSpace?): Int = if (cs == null || Build.VERSION.SDK_INT < 34) 0 else if (cs == ColorSpace.get(ColorSpace.Named.BT2020_HLG)) 1 else if (cs == ColorSpace.get(ColorSpace.Named.BT2020_PQ)) 2 else 0
    @TargetApi(34) private fun gain(b: Bitmap): Pair<Bitmap, FloatArray>? {
        val g = b.gainmap ?: return null; if (Build.VERSION.SDK_INT >= 36 && g.gainmapDirection != Gainmap.GAINMAP_DIRECTION_SDR_TO_HDR) return null; fun log(v: Float) = ln(v.coerceAtLeast(1e-6f)) / ln(2f)
        val lo = log(g.minDisplayRatioForHdrTransition.coerceAtLeast(1f)); val hi = log(g.displayRatioForFullHdr); val room = log(HdrMath.PEAK / HdrMath.WHITE); val w = if (hi <= lo) 1f else ((room - lo) / (hi - lo)).coerceIn(0f, 1f)
        return g.gainmapContents to FloatArray(16).also { a -> val min = g.ratioMin; val max = g.ratioMax; val ga = g.gamma; val s = g.epsilonSdr; val h = g.epsilonHdr; for (i in 0..2) { a[i] = log(min[i]); a[3 + i] = log(max[i]); a[6 + i] = ga[i].coerceAtLeast(.01f); a[9 + i] = s[i]; a[12 + i] = h[i] }; a[15] = w }
    }
    /** Whether a photo has more than SDR in it: an HLG or PQ picture, or an Ultra HDR map this Android version can read. */
    fun isHdr(c: Context, uri: String, cs: ColorSpace?): Boolean {
        if (tone(cs) != 0) return true; if (Build.VERSION.SDK_INT < 34 || uri.startsWith("asset:")) return false
        // Looking for the marks first spares ordinary photos the extra decoding.
        val head = openStream(c, uri).use { s -> val b = ByteArray(262_144); var n = 0; while (n < b.size) { val k = s.read(b, n, b.size - n); if (k < 0) break; n += k }; String(b, 0, n, Charsets.ISO_8859_1) }; if (MARKS.none { it in head }) return false
        return runCatching { ImageDecoder.decodeBitmap(source(c, uri)) { d, i, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE; val m = maxOf(i.size.width, i.size.height); if (m > 256) d.setTargetSize((i.size.width.toLong() * 256 / m).toInt().coerceAtLeast(1), (i.size.height.toLong() * 256 / m).toInt().coerceAtLeast(1)) }.hasGainmap() }.getOrDefault(false)
    }
    private val MARKS = listOf("hdr-gain-map", "hdrgm:", "iso:ts:21496", "tmap")
    @TargetApi(28) private fun source(c: Context, uri: String) = if (uri.startsWith("/")) ImageDecoder.createSource(File(uri)) else if (uri.startsWith("file:")) ImageDecoder.createSource(File(Uri.parse(uri).path!!)) else ImageDecoder.createSource(c.contentResolver, Uri.parse(uri))

    fun load(c: Context, uri: String, max: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= 28 && !uri.startsWith("asset:")) return runCatching {
            val s = source(c, uri)
            ImageDecoder.decodeBitmap(s) { d, i, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE; val m = maxOf(i.size.width, i.size.height); if (m > max) d.setTargetSize((i.size.width.toLong() * max / m).toInt().coerceAtLeast(1), (i.size.height.toLong() * max / m).toInt().coerceAtLeast(1)); d.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)) }
        }.getOrNull()?.let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false) }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; openStream(c, uri).use { BitmapFactory.decodeStream(it, null, o) }; if (o.outWidth <= 0) return null
        val m = maxOf(o.outWidth, o.outHeight); val q = BitmapFactory.Options().apply { inSampleSize = 1; while (m / (inSampleSize * 2) >= max || m / inSampleSize > 4096) inSampleSize *= 2 }  // 4096 is the largest texture many older phones accept
        val b = openStream(c, uri).use { BitmapFactory.decodeStream(it, null, q) } ?: return null
        val e = runCatching { openStream(c, uri).use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } }.getOrDefault(1)
        val x = Matrix().apply { when (e) { 2 -> setScale(-1f, 1f); 3 -> setRotate(180f); 4 -> setScale(1f, -1f); 5 -> { setRotate(90f); postScale(-1f, 1f) }; 6 -> setRotate(90f); 7 -> { setRotate(-90f); postScale(-1f, 1f) }; 8 -> setRotate(-90f) } }
        return if (e <= 1) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, x, true)
    }

    /** Animated GIF frame at a time. */
    @Suppress("DEPRECATION") fun gif(c: Context, uri: String): Movie? = movies[uri] ?: runCatching { openStream(c, uri).use { val b = it.readBytes(); Movie.decodeByteArray(b, 0, b.size) } }.getOrNull()?.also { movies[uri] = it }
    @Suppress("DEPRECATION") fun gifFrame(m: Movie, ms: Int, into: Bitmap) { into.eraseColor(0); m.setTime(if (m.duration() > 0) ms % m.duration() else 0); val c = Canvas(into); c.scale(into.width / m.width().toFloat(), into.height / m.height().toFloat()); m.draw(c, 0f, 0f) }
    fun clear() { cache.evictAll(); deeps.evictAll(); movies.clear() }
}
