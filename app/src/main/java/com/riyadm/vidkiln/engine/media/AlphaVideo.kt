package com.riyadm.vidkiln.engine.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.opengl.GLES30
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.util.Log
import com.riyadm.vidkiln.engine.gl.Fbo
import com.riyadm.vidkiln.engine.gl.Gl
import com.riyadm.vidkiln.engine.gl.Renderer
import com.riyadm.vidkiln.engine.gl.Shaders
import com.riyadm.vidkiln.model.Src
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * What a clip's transparency is made of, kept as text in [Src.alpha]:
 * "" none; "vp8", "vp9", "av1" a second picture stream in WebM or MKV; "hevc" a second layer in MP4 or MOV;
 * "right", "left", "below", "above" the side on which a visible matte lies. "-pre" behind a side means its colour is already multiplied.
 */
object Alpha {
    val layouts = listOf("" to "Off", "right" to "Matte on the right", "left" to "Matte on the left", "below" to "Matte below", "above" to "Matte above")
    fun packed(kind: String) = side(kind) in SIDES
    fun side(kind: String) = kind.substringBefore('-')
    private val SIDES = setOf("right", "left", "below", "above")

    fun open(c: Context, uri: String): Bytes = when {
        uri.startsWith("asset:") -> c.assets.openFd(uri.drop(6)).let { a -> val s = FileInputStream(a.fileDescriptor); Bytes(s.channel, a.startOffset, a.length) { s.close(); a.close() } }
        uri.startsWith("content:") -> ParcelFileDescriptor.AutoCloseInputStream(c.contentResolver.openFileDescriptor(Uri.parse(uri), "r")!!).let { Bytes(it.channel, owner = it) }
        else -> FileInputStream(if (uri.startsWith("file:")) Uri.parse(uri).path!! else uri).let { Bytes(it.channel, owner = it) }
    }
    /** The kind of alpha channel stored in a file, or empty. Reads headers only, no picture is decoded. */
    fun kind(c: Context, uri: String): String = runCatching { open(c, uri).use { kind(it) } }.getOrDefault("")
    fun kind(f: Bytes): String = if (Webm.looksLike(f)) Webm(f).alphaKind() else if (Mp4.video(f)?.let { Hevc.alpha(it) } != null) "hevc" else ""

    /** Says in plain words why a file cannot be opened, if it is one of the editing formats Android has no decoder for. */
    fun refusal(c: Context, uri: String): String? = runCatching { open(c, uri).use { refusal(it) } }.getOrNull()
    fun refusal(f: Bytes): String? {
        val (id, clear) = if (Webm.looksLike(f)) Webm(f).tracks.firstOrNull { it.video }?.codec.orEmpty().let { it to false } else Mp4.video(f)?.let { it.codec to (it.depth == 32) } ?: return null
        val name = when (id) { "ap4h", "ap4x" -> "ProRes 4444"; "apch", "apcn", "apcs", "apco", "V_PRORES" -> "ProRes 422"; "rle " -> "QuickTime Animation"; "png " -> "PNG video"; "CFHD" -> "CineForm"; "AVdn", "AVdh" -> "DNxHD"; "Hap1", "Hap5", "HapY", "HapM", "HapA" -> "HAP"; "V_FFV1", "FFV1" -> "FFV1"; "v210", "2vuy", "yuv2", "V_UNCOMPRESSED" -> "uncompressed"; else -> return null }
        return "This clip is stored as $name. Android has no decoder for that, so VidKiln cannot open it. " + if (clear || id == "ap4h" || id == "ap4x" || id == "Hap5" || id == "HapM") "Convert it on a computer to WebM (VP9 with alpha) or to HEVC with alpha and the transparency is kept." else "Convert it on a computer to H.264 or HEVC in an MP4 file."
    }

    /** Applies a choice from [layouts], or a kind found by [kind]. A matte takes up half of the picture, so the size of the clip changes with it. */
    fun set(s: Src, to: String): Src {
        fun part(k: String) = when (side(k)) { "right", "left" -> 2 to 1; "below", "above" -> 1 to 2; else -> 1 to 1 }
        val (a, b) = part(s.alpha); val (c, d) = part(to); val flat = s.rot % 180 == 0; val x = s.dw * a / c; val y = s.dh * b / d; return s.copy(alpha = to, w = if (flat) x else y, h = if (flat) y else x)
    }
    /** Looks at three frames for a black and white matte on one side. Only a suggestion: a clip can look like this by chance. */
    fun suggest(c: Context, s: Src): String {
        if (!s.video || s.alpha.isNotEmpty() || s.dur <= 0) return ""; val r = MediaMetadataRetriever()
        return try {
            if (s.uri.startsWith("content:")) r.setDataSource(c, Uri.parse(s.uri)) else r.setDataSource(s.uri.removePrefix("file://"))
            val votes = listOf(.15, .45, .75).mapNotNull { k -> val b = r.getFrameAtTime((s.dur * k).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return@mapNotNull null; val q = android.graphics.Bitmap.createScaledBitmap(b, 160, 160, true); val px = IntArray(25600); q.getPixels(px, 0, 160, 0, 0, 160, 160); guess(px, 160, 160).ifEmpty { null } }
            votes.groupBy { it }.maxByOrNull { it.value.size }?.takeIf { it.value.size >= 2 }?.key.orEmpty()
        } catch (_: Exception) { "" } finally { runCatching { r.release() } }
    }
    /** The side of an ARGB picture that looks like a matte, or empty. */
    fun guess(px: IntArray, w: Int, h: Int): String {
        // Share of near black, near white and the rest, and how colourful it is. The seam is left out: compression smears it.
        fun look(x0: Int, y0: Int, x1: Int, y1: Int): FloatArray { var lo = 0; var hi = 0; var n = 0; var c = 0L; for (y in y0 + 2 until y1 - 2) for (x in x0 + 2 until x1 - 2) { val p = px[y * w + x]; val r = p shr 16 and 255; val g = p shr 8 and 255; val b = p and 255; val t = max(r, max(g, b)); val z = min(r, min(g, b)); c += t - z; if (t < 28) lo++ else if (z > 226) hi++; n++ }; return floatArrayOf(lo / n.toFloat(), hi / n.toFloat(), c / n.toFloat()) }
        fun matte(m: FloatArray, o: FloatArray) = m[0] > .02f && m[1] > .02f && m[0] + m[1] > .72f && m[2] < 5f && (o[2] > m[2] * 3 + 5 || o[0] + o[1] < (m[0] + m[1]) * .75f && o[1] < m[1] * .5f)
        val l = look(0, 0, w / 2, h); val r = look(w / 2, 0, w, h); val t = look(0, 0, w, h / 2); val b = look(0, h / 2, w, h)
        return if (matte(r, l)) "right" else if (matte(l, r)) "left" else if (matte(b, t)) "below" else if (matte(t, b)) "above" else ""
    }
}

/** Just enough of the MP4 and MOV structure to see how the picture is coded. */
object Mp4 {
    /** [codec] is the four letter code, [box] the bytes of a named box inside the sample description. */
    class Entry(val codec: String, val depth: Int, private val boxes: Map<String, ByteArray>) { fun box(n: String) = boxes[n] }
    private inline fun each(f: Bytes, from: Long, end: Long, use: (String, Long, Long) -> Unit) { var p = from; while (p + 8 <= end) { var n = f.uint(p, 4); val id = f.text(p + 4, 4); var d = p + 8; if (n == 1L) { n = f.uint(d, 8); d += 8 } else if (n == 0L) n = end - p; if (n < d - p || p + n > end) return; use(id, d, p + n); p += n } }
    fun video(f: Bytes): Entry? {
        if (f.size < 16 || f.text(4, 4).any { it.code !in 32..126 }) return null
        fun find(a: Long, z: Long, path: List<String>): Entry? {
            each(f, a, z) { id, d, e -> if (id == path[0]) { if (path.size > 1) find(d, e, path.drop(1))?.let { return it } else return entry(f, d + 8, e) } }; return null
        }
        each(f, 0, f.size) { id, d, e -> if (id == "moov") each(f, d, e) { t, a, z -> if (t == "trak") { var pic = false; each(f, a, z) { m, x, y -> if (m == "mdia") each(f, x, y) { q, u, _ -> if (q == "hdlr" && f.text(u + 8, 4) == "vide") pic = true } }; if (pic) find(a, z, listOf("mdia", "minf", "stbl", "stsd"))?.let { return it } } } }
        return null
    }
    private fun entry(f: Bytes, p: Long, end: Long): Entry? { if (p + 86 > end) return null; val m = HashMap<String, ByteArray>(); val z = p + f.uint(p, 4); each(f, p + 86, min(z, end)) { id, d, e -> if (e - d < 1 shl 20) m[id] = f.get(d, (e - d).toInt()) }; return Entry(f.text(p + 4, 4), f.uint(p + 82, 2).toInt(), m) }
}

/**
 * HEVC with alpha as Apple devices and x265 write it: the alpha is an ordinary, independent HEVC picture that only carries another layer number.
 * With that number set back to zero, any plain HEVC decoder plays it.
 */
object Hevc {
    /** [setup] is put before every key picture. [low] and [high] are the coded values for clear and solid, [pre] tells that the colour is already multiplied. */
    class Info(val layer: Int, val setup: ByteArray, val pre: Boolean, val low: Float, val high: Float)
    private class Bits(b: ByteArray, from: Int, to: Int) {
        val d: ByteArray = ByteArrayOutputStream(to - from).also { o -> var z = 0; for (k in from until to) { val c = b[k].toInt(); if (z >= 2 && c == 3) { z = 0; continue }; z = if (c == 0) z + 1 else 0; o.write(c) } }.toByteArray(); var i = 0
        fun u(n: Int): Int { var v = 0; repeat(n) { check(i < d.size * 8) { "short" }; v = v shl 1 or (d[i shr 3].toInt() shr 7 - (i and 7) and 1); i++ }; return v }
        fun ue(): Int { var z = 0; while (u(1) == 0) { z++; check(z < 32) { "damaged" } }; return (1 shl z) - 1 + u(z) }
        fun skip(n: Int) { i += n }
    }
    /** Offsets and ends of the units in a buffer with start codes. */
    fun units(b: ByteArray, n: Int = b.size): List<IntArray> { val l = ArrayList<IntArray>(); var i = 0; while (i + 2 < n) { if (b[i + 2].toInt() and 254 != 0) i += 3 else if (b[i].toInt() == 0 && b[i + 1].toInt() == 0 && b[i + 2].toInt() == 1) { l.lastOrNull()?.let { var e = i; while (e > it[0] && b[e - 1].toInt() == 0) e--; it[1] = e }; l += intArrayOf(i + 3, n); i += 3 } else i++ }; return l.filter { it[1] - it[0] > 2 } }
    private fun type(b: ByteArray, p: Int) = b[p].toInt() shr 1 and 63
    private fun layer(b: ByteArray, p: Int) = (b[p].toInt() and 1 shl 5) or (b[p + 1].toInt() and 255 shr 3)
    private fun plain(b: ByteArray, p: Int, e: Int, o: ByteArrayOutputStream) { o.write(START); o.write(b[p].toInt() and 0xFE); o.write(b[p + 1].toInt() and 7); o.write(b, p + 2, e - p - 2) }
    private val START = byteArrayOf(0, 0, 0, 1)

    /** Null when there is no alpha layer, or one that a plain decoder could not read by itself. */
    fun alpha(m: Mp4.Entry): Info? = runCatching {
        if (m.codec != "hvc1" && m.codec != "hev1" || m.box("vexu") != null) return null; val l = ArrayList<ByteArray>()  // vexu: two views for a headset, not alpha
        for ((n, at) in listOf("hvcC" to 22, "lhvC" to 5)) { val b = m.box(n) ?: continue; var p = at + 1; repeat(b[at].toInt() and 255) { val k = u16(b, p + 1); p += 3; repeat(k) { val z = u16(b, p); p += 2; if (z > 2) l += b.copyOfRange(p, p + z); p += z } } }
        info(l)
    }.getOrNull()
    private fun u16(b: ByteArray, p: Int) = (b[p].toInt() and 255 shl 8) or (b[p + 1].toInt() and 255)
    /** Works out the alpha layer from the parameter sets of a stream. */
    fun info(sets: List<ByteArray>): Info? {
        val vps = sets.firstOrNull { type(it, 0) == 32 } ?: return null; val note = sets.firstNotNullOfOrNull { if (type(it, 0) == 39) note(it) else null }; val o = ByteArrayOutputStream(); val v = Bits(vps, 0, vps.size)
        val id = runCatching { aux(v) }.getOrDefault(0).let { if (it == 0 && note != null) sets.firstOrNull { s -> type(s, 0) == 33 && layer(s, 0) > 0 }?.let { s -> layer(s, 0) } ?: 0 else it }; if (id <= 0) return null
        val own = sets.filter { layer(it, 0) == id && type(it, 0) in 33..34 }.distinctBy { it.toList() }; if (own.none { type(it, 0) == 33 } || own.none { type(it, 0) == 34 }) return null
        if (own.any { type(it, 0) == 33 && it[2].toInt() shr 1 and 7 == 7 }) return null  // written in the short form that leans on the colour layer
        o.write(START); o.write(single(vps)); own.forEach { plain(it, 0, it.size, o) }
        return Info(id, o.toByteArray(), note?.get(0) == 1f, note?.get(1) ?: 0f, note?.get(2) ?: 1f)
    }
    private fun levels(v: Bits, profile: Boolean, sub: Int) { if (profile) v.skip(88); v.skip(8); if (sub == 0) return; val a = Array(sub) { v.u(1) to v.u(1) }; v.skip(2 * (8 - sub)); for ((p, l) in a) { if (p == 1) v.skip(88); if (l == 1) v.skip(8) } }
    /** Reads up to the point where the layers begin to matter, and returns the number of temporal layers. */
    private fun front(v: Bits): Int { v.skip(16 + 4 + 2 + 6); val sub = v.u(3); v.skip(17); levels(v, true, sub); val all = v.u(1) == 1; repeat(if (all) sub + 1 else 1) { v.ue(); v.ue(); v.ue() }; return sub }
    /** Number of the layer marked as alpha that depends on no other, or 0. */
    private fun aux(v: Bits): Int {
        val sub = front(v); val more = (v.d[2].toInt() and 3 shl 4) or (v.d[3].toInt() and 255 shr 4); val top = v.u(6); val sets = v.ue(); v.skip(sets * (top + 1)); if (v.u(1) == 1) { v.skip(64); if (v.u(1) == 1) v.ue(); if (v.ue() > 0) return 0 }; if (v.u(1) == 0 || more == 0) return 0
        while (v.i and 7 != 0) v.skip(1); levels(v, false, sub); val split = v.u(1); val mask = BooleanArray(16) { v.u(1) == 1 }; if (!mask[3] || mask[1]) return 0; val kinds = mask.count { it }; val len = IntArray(kinds - split) { v.u(3) + 1 }; val named = v.u(1) == 1; var hit = 0; var row = 0; val at = (0 until 3).count { mask[it] }; if (split == 1) return 0
        for (i in 1..more) { val n = if (named) v.u(6) else i; for (j in 0 until kinds) { val x = v.u(len[j]); if (j == at && x == 1 && hit == 0) { hit = n; row = i } } }; if (v.u(4) != 0) return 0
        for (i in 1..more) for (j in 0 until i) if (v.u(1) == 1 && i == row) return 0; return hit
    }
    /** The video parameter set cut down to one layer. */
    private fun single(vps: ByteArray): ByteArray {
        val v = Bits(vps, 0, vps.size); front(v); val s = StringBuilder(); for (k in 0 until v.i) s.append(if (k in 22..27) 0 else v.d[k shr 3].toInt() shr 7 - (k and 7) and 1); s.append("0000001001"); while (s.length % 8 != 0) s.append('0')
        val o = ByteArrayOutputStream(); var z = 0; for (k in 0 until s.length step 8) { val c = s.substring(k, k + 8).toInt(2); if (z >= 2 && c <= 3) { o.write(3); z = 0 }; o.write(c); z = if (c == 0) z + 1 else 0 }; return o.toByteArray()
    }
    /** The message that explains the alpha values: multiplied or not, clear value, solid value. */
    fun note(b: ByteArray, from: Int = 0, to: Int = b.size): FloatArray? = runCatching {
        val v = Bits(b, from + 2, to); while (v.i / 8 + 2 < v.d.size) { var t = 0; var n = 0; do { val c = v.u(8); t += c } while (c == 255); do { val c = v.u(8); n += c } while (c == 255); val next = v.i + n * 8
            if (t == 165) { if (v.u(1) == 1) return null; val use = v.u(3); val d = v.u(3) + 8; val a = v.u(d + 1); val z = v.u(d + 1); val top = ((1 shl d) - 1).toFloat(); return if (a == z) floatArrayOf(use.toFloat(), 0f, 1f) else floatArrayOf(use.toFloat(), a / top, z / top) }; v.i = next }; null
    }.getOrNull()
    /** Finds that message inside the coded pictures, for encoders that do not repeat it in the header. */
    fun noteIn(b: ByteArray, n: Int): FloatArray? = units(b, n).firstNotNullOfOrNull { if (type(b, it[0]) == 39) note(b, it[0], it[1]) else null }
    /** True if a track carries more layers than the plain picture. Decoders should skip those by themselves, but not all can be trusted to. */
    fun layered(f: MediaFormat): Boolean = f.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_HEVC && f.getByteBuffer("csd-0")?.let { b -> val a = ByteArray(b.capacity()); b.duplicate().apply { clear() }.get(a); units(a).any { layer(a, it[0]) > 0 } } == true
    /** Removes all other layers from the first [n] bytes of [b] and returns what is left of them. */
    fun base(b: ByteBuffer, n: Int = b.capacity()): Int { val d = b.duplicate(); d.clear(); val a = ByteArray(n); d.get(a); val u = units(a); if (u.none { layer(a, it[0]) > 0 }) return n; d.clear(); for (x in u) if (layer(a, x[0]) == 0) { d.put(START); d.put(a, x[0], x[1] - x[0]) }; return d.position() }
    /** Keeps the alpha picture of an access unit as a stream of its own. Empty if it has none. */
    fun pick(b: ByteArray, n: Int, i: Info, key: Boolean): ByteArray { val o = ByteArrayOutputStream(n / 2); var hit = false; for (u in units(b, n)) { val t = type(b, u[0]); if (layer(b, u[0]) == i.layer && t <= 34) { if (!hit && key) { o.write(i.setup); hit = true }; if (t < 32) hit = true; plain(b, u[0], u[1], o) } }; return if (hit) o.toByteArray() else ByteArray(0) }
}

/** Coded alpha pictures in file order. */
private interface Feed {
    val mime: String; val w: Int; val h: Int
    /** Goes to the last picture at or before [us] that decoding can start from, and returns its time. */
    fun seek(us: Long): Long
    /** Whether jumping to [us] saves work over reading on from [have]. */
    fun jump(us: Long, have: Long): Boolean
    /** Time and bytes of the next picture, or null at the end. */
    fun next(): Pair<Long, ByteArray>?
    fun close()
}
private class WebmFeed(private val f: Bytes, private val kind: String) : Feed {
    private val m = Webm(f); private val t = checkNotNull(m.picture) { "No picture track" }; private var at = m.walk(t.num); private var on = false
    /** What a decoder is asked to take, more than any real picture needs. A damaged size beyond it is passed over instead of read. */
    private val most = max(t.w * t.h * 3 / 2, 1 shl 18)
    override val mime = when (kind) { "vp8" -> MediaFormat.MIMETYPE_VIDEO_VP8; "vp9" -> MediaFormat.MIMETYPE_VIDEO_VP9; else -> MediaFormat.MIMETYPE_VIDEO_AV1 }; override val w = t.w; override val h = t.h
    private fun find(us: Long) = m.seek(t.num, us * 1000 + 499) { m.alphaKey(kind, it) }
    override fun seek(us: Long): Long { at = find(us); on = false; return at.peek()?.us ?: us }
    override fun jump(us: Long, have: Long) = (find(us).peek()?.us ?: 0) > have
    override fun next(): Pair<Long, ByteArray>? { while (true) { val x = at.next() ?: return null; if (x.addSize !in 1..most || !on && !m.alphaKey(kind, x)) continue; on = true; return x.us to m.alpha(x)!! } }
    override fun close() = f.close()
}
private class HevcFeed(c: Context, uri: String, private val i: Hevc.Info) : Feed {
    private val ex = MediaExtractor().apply { try { open(c, uri); selectTrack(track("video/")) } catch (e: Exception) { release(); throw e } }; private val f = ex.getTrackFormat(ex.track("video/")); override val mime = MediaFormat.MIMETYPE_VIDEO_HEVC; override val w = f.int(MediaFormat.KEY_WIDTH); override val h = f.int(MediaFormat.KEY_HEIGHT)
    private val b = ByteBuffer.allocateDirect(max(f.int(MediaFormat.KEY_MAX_INPUT_SIZE), max(w * h * 3 / 2, 1 shl 20))); private var a = ByteArray(0)
    override fun seek(us: Long): Long { ex.seekTo(us.coerceAtLeast(0), MediaExtractor.SEEK_TO_PREVIOUS_SYNC); return ex.sampleTime.let { if (it < 0) us else it } }
    override fun jump(us: Long, have: Long) = true
    override fun next(): Pair<Long, ByteArray>? { while (true) { val n = ex.readSampleData(b, 0); if (n < 0) return null; if (a.size < n) a = ByteArray(n * 3 / 2); b.position(0); b.get(a, 0, n); b.clear(); val us = ex.sampleTime; val d = Hevc.pick(a, n, i, ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0); ex.advance(); if (d.isNotEmpty()) return us to d } }
    override fun close() = ex.release()
}

/**
 * Decodes the alpha pictures next to the colour ones and loads the one for an exact time into a texture.
 * They are read as plain bytes, not through a surface: Android would treat them as video levels and lose the darkest and lightest steps.
 */
private class Lane(private val feed: Feed, private var from: Long) {
    private class Out(val i: Int, val pts: Long)
    private val lock = Object(); private val io = HandlerThread("vk-alpha").apply { start() }; private val ioH = Handler(io.looper); private val outs = ArrayDeque<Out>()
    private var inEos = false; private var ended = false; private var failed: Exception? = null; private var live: MediaCodec? = null; private var closed = false; private var revived = 0L; @Volatile private var accept = true
    private lateinit var codec: MediaCodec; private var id = 0; private var tw = 0; private var th = 0; private var deep = false
    /** Time of the loaded picture. */
    var pts = NONE; private set
    /** 0 while there is nothing to show, which counts as solid. */
    val tex get() = if (pts == NONE) 0 else id

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(c: MediaCodec, i: Int) { synchronized(lock) {
            if (closed || inEos || c !== live || !accept) return
            try { val b = c.getInputBuffer(i) ?: return; val s = feed.next(); if (s == null) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inEos = true } else { check(s.second.size <= b.capacity()) { "An alpha picture is too big" }; b.clear(); b.put(s.second); c.queueInputBuffer(i, 0, s.second.size, s.first, 0) } }
            catch (e: MediaCodec.CodecException) { failed = e; lock.notifyAll() } catch (e: IllegalStateException) { if (c === live && accept && e.message == "An alpha picture is too big") { failed = e; lock.notifyAll() } } catch (e: Exception) { failed = e; lock.notifyAll() }
        } }
        override fun onOutputBufferAvailable(c: MediaCodec, i: Int, info: MediaCodec.BufferInfo) { synchronized(lock) {
            if (closed || c !== live || !accept) return; val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            if (info.size > 0) outs.addLast(Out(i, info.presentationTimeUs)) else runCatching { c.releaseOutputBuffer(i, false) }; if (eos) ended = true; lock.notifyAll()
        } }
        override fun onError(c: MediaCodec, e: MediaCodec.CodecException) { synchronized(lock) { if (c === live) { failed = e; lock.notifyAll() } } }
        override fun onOutputFormatChanged(c: MediaCodec, f: MediaFormat) {}
    }
    init { try { synchronized(lock) { from = feed.seek(from) }; codec = openCodec() } catch (e: Exception) { release(); throw e } }

    private fun soft(i: MediaCodecInfo) = if (Build.VERSION.SDK_INT >= 29) i.isSoftwareOnly else i.name.startsWith("OMX.google") || i.name.startsWith("c2.android")
    /** Alpha is easy to decode, so up to full HD it runs in software and leaves the few hardware decoders to the colour pictures. */
    private fun openCodec(): MediaCodec {
        val big = feed.w.toLong() * feed.h > 1920L * 1200; var last: Exception? = null
        for (n in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder && it.supportedTypes.any { m -> m.equals(feed.mime, true) } }.sortedBy { if (soft(it) != big) 0 else 1 }.map { it.name }.distinct()) {
            var c: MediaCodec? = null
            try {
                c = MediaCodec.createByCodecName(n); c.setCallback(callback, ioH); val f = MediaFormat.createVideoFormat(feed.mime, feed.w, feed.h); f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible); f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, max(feed.w * feed.h * 3 / 2, 1 shl 18))
                c.configure(f, null, null, 0); synchronized(lock) { live = c }; c.start(); return c
            } catch (e: Exception) { last = e; Log.w(TAG, "alpha decoder $n failed: ${e.message}"); synchronized(lock) { live = null; outs.clear(); inEos = false; ended = false; failed = null; feed.seek(from) }; runCatching { c?.release() } }
        }
        throw IllegalStateException("No decoder could open the transparency of this video", last)
    }
    private fun seek(t: Long) { synchronized(lock) { accept = false; codec.flush(); ioH.post { accept = true }; outs.clear(); inEos = false; ended = false; pts = NONE; from = feed.seek(t); codec.start() } }
    private fun reopen(t: Long) { synchronized(lock) { live = null }; runCatching { codec.release() }; synchronized(lock) { outs.clear(); inEos = false; ended = false; failed = null; accept = true; pts = NONE; from = feed.seek(t) }; codec = openCodec() }

    /** Loads the picture for time [t], which has to be the time of a colour picture. False if it is not decoded yet and may not be waited for. */
    fun at(t: Long, wait: Boolean, cancel: () -> Boolean): Boolean = try { pick(t, wait, cancel) } catch (e: Exception) {
        val now = System.nanoTime(); if (revived != 0L && now - revived < 3_000_000_000L) throw IllegalStateException("The transparency of a clip could not be decoded: ${e.message}", e); Log.w(TAG, "reopening the alpha decoder", e); revived = now; reopen(t); pick(t, wait, cancel)
    }
    private fun pick(t: Long, wait: Boolean, cancel: () -> Boolean): Boolean {
        if (pts != NONE && abs(t - pts) <= SLACK) return true
        if (synchronized(lock) { failed?.let { throw it }; val have = outs.lastOrNull()?.pts ?: max(pts, from); (if (pts == NONE) t < from - SLACK else t < pts) || !ended && t - have > JUMP && feed.jump(t, have) }) seek(t)
        var until = System.nanoTime() + if (wait) PATIENCE else BLINK
        while (true) {
            var o: Out? = null
            synchronized(lock) {
                while (o == null) {
                    failed?.let { throw it }; val h = outs.firstOrNull()
                    if (h == null) { if (ended) return true; if (cancel()) return false; val left = (until - System.nanoTime()) / 1_000_000; if (left <= 0) { check(!wait) { "the alpha decoder stopped responding" }; return false }; lock.wait(min(left, 20)); continue }
                    if (h.pts > t + SLACK) return true  // this colour picture came without alpha, so the last one stays
                    outs.removeFirst(); val n = outs.firstOrNull(); if (n != null && n.pts <= t + SLACK) codec.releaseOutputBuffer(h.i, false) else o = h
                }
            }
            load(o!!); if (abs(t - pts) <= SLACK) return true; if (wait) until = System.nanoTime() + PATIENCE
        }
    }
    private fun load(o: Out) { try {
        val m = codec.getOutputImage(o.i); if (m != null) { val p = m.planes[0]; val c = m.cropRect; put(p.buffer, c.top * p.rowStride + c.left * p.pixelStride, p.rowStride, p.pixelStride, c.width(), c.height()) }
        else { val f = codec.getOutputFormat(o.i); val s = f.int(MediaFormat.KEY_STRIDE, f.int(MediaFormat.KEY_WIDTH, feed.w)); val l = f.int("crop-left"); val u = f.int("crop-top"); put(codec.getOutputBuffer(o.i)!!, u * s + l, s, 1, if (f.containsKey("crop-right")) f.int("crop-right") + 1 - l else feed.w, if (f.containsKey("crop-bottom")) f.int("crop-bottom") + 1 - u else feed.h) }
        pts = o.pts
    } finally { codec.releaseOutputBuffer(o.i, false) } }
    private var tight: ByteBuffer? = null
    private fun put(b: ByteBuffer, at: Int, stride: Int, step: Int, w: Int, h: Int) {
        val wide = step == 2; if (id == 0) id = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]; GLES30.glActiveTexture(Gl.SPARE); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id); GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1); val kind = if (wide) GLES30.GL_RG else GLES30.GL_RED
        if (tw != w || th != h || deep != wide) { tw = w; th = h; deep = wide; GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, if (wide) GLES30.GL_RG8 else GLES30.GL_R8, w, h, 0, kind, GLES30.GL_UNSIGNED_BYTE, null); Gl.clampLinear(GLES30.GL_TEXTURE_2D); GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_SWIZZLE_R, if (wide) GLES30.GL_GREEN else GLES30.GL_RED) }  // 10 bit samples keep their upper byte second
        // Rows are packed here: GL_UNPACK_ROW_LENGTH would save the copy, but some drivers stall on it.
        val row = w * step; val f = tight?.takeIf { it.capacity() == row * h } ?: ByteBuffer.allocateDirect(row * h).also { tight = it }; f.clear(); val d = b.duplicate(); for (y in 0 until h) { val o = at + y * stride; d.clear(); d.position(o); d.limit(min(o + row, d.capacity())); f.position(y * row); f.put(d) }; f.position(0)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, w, h, kind, GLES30.GL_UNSIGNED_BYTE, f); GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
    }
    fun release() { synchronized(lock) { closed = true; live = null; outs.clear() }; if (::codec.isInitialized) { runCatching { codec.stop() }; runCatching { codec.release() } }; ioH.post { runCatching { feed.close() } }; io.quitSafely(); Gl.delTex(id); id = 0 }
    companion object { const val NONE = Long.MIN_VALUE; private const val SLACK = 1500L; private const val JUMP = 2_500_000L; private const val PATIENCE = 5_000_000_000L; private const val BLINK = 10_000_000L; private const val TAG = "VidKiln" }
}

/**
 * Makes the pictures of one [VideoSource] see-through. The colour decoder stays as it is; this adds the alpha for exactly the picture it shows.
 * Lives and dies with its source, on the same GL thread.
 */
class AlphaVideo private constructor(val kind: String, private val lane: Lane?, private val pre: Boolean, private val low: Float, private val high: Float) {
    private var own: Fbo? = null; private var wide = false; private var shown = Lane.NONE
    /** The colour picture [sheet] has already found the alpha for. */
    private var set = Lane.NONE

    /** Takes an upright picture and returns it with its transparency, multiplied like every texture in the engine. [raw] goes back to the pool. */
    fun cut(r: Renderer, raw: Fbo, v: VideoSource): Fbo {
        if (lane != null && set != v.pts) try { lane.at(v.pts, true) { false } } catch (e: Exception) { r.pool.put(raw); throw e }
        val s = Alpha.side(kind); val o = r.pool.get(if (s == "right" || s == "left") raw.w / 2 else raw.w, if (s == "below" || s == "above") raw.h / 2 else raw.h); o.bind(); GLES30.glDisable(GLES30.GL_BLEND)
        r.prog("alpha:cut") { CUT }.use().tex("tex", 0, raw.tex).tex("mat", 1, lane?.tex ?: 0).i("side", if (lane != null) (if (lane.tex == 0) 5 else 0) else listOf("", "right", "left", "below", "above").indexOf(s)).i("pre", if (pre) 1 else 0).f("rot", if (lane != null) v.rotation / 90f else 0f).f("px", 1f / raw.w, 1f / raw.h).f("lev", low, high); Gl.draw(); r.pool.put(raw); return o
    }
    /** The current picture with smaller copies for clean scaling. [raw] draws it upright and has to end in [cut]. Null while nothing can be shown yet. */
    fun sheet(r: Renderer, v: VideoSource, wait: Boolean, cancel: () -> Boolean, raw: () -> Fbo): Fbo? {
        own?.let { if (shown == v.pts && it.half == r.pool.half && wide == r.hdr) return it }
        // Colour and alpha always change together. Only a preview that cannot keep up may be a few pictures apart, which is better than standing still.
        val exact = lane == null || lane.at(v.pts, wait, cancel); if (!exact && (lane!!.pts == Lane.NONE || abs(lane.pts - v.pts) > 150_000)) return own
        set = v.pts; val f = try { raw() } finally { set = Lane.NONE }; val o = own?.takeIf { it.w == f.w && it.h == f.h && it.half == f.half } ?: run { own?.delete(); own = null; Fbo(f.w, f.h, f.half).also { own = it } }
        o.bind(); GLES30.glDisable(GLES30.GL_BLEND); r.prog("copy") { Shaders.COPY }.use().f("alpha", 1f).tex("tex", 0, f.tex); Gl.draw(); r.pool.put(f)
        GLES30.glActiveTexture(Gl.SPARE); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, o.tex); GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D); GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        wide = r.hdr; shown = if (exact) v.pts else Lane.NONE; return o
    }
    fun release() { lane?.release(); own?.delete(); own = null }

    companion object {
        private val bad = HashMap<String, Long>()
        /** Gives [v] what the clip's alpha setting asks for, or takes it away. Cheap when nothing changed. [at] is where playing will begin. */
        fun fit(c: Context, s: Src, v: VideoSource, at: Long) {
            val k = if (v.uri == s.uri) s.alpha else ""; if ((v.cut?.kind ?: "") == k) return; v.cut?.release(); v.cut = null; if (k.isEmpty()) return
            synchronized(bad) { bad[s.uri]?.let { check(System.currentTimeMillis() - it > 4000) { "The transparency of this clip could not be opened" } } }
            v.cut = try {
                if (Alpha.packed(k)) AlphaVideo(k, null, k.endsWith("-pre"), 0f, 1f)
                else if (k != "hevc") { val f = Alpha.open(c, s.uri); val e = try { WebmFeed(f, k) } catch (e: Exception) { f.close(); throw e }; AlphaVideo(k, Lane(e, at), false, 0f, 1f) }
                else { val i = checkNotNull(Alpha.open(c, s.uri).use { f -> Mp4.video(f)?.let { Hevc.alpha(it) } }) { "The alpha layer is missing" }; val n = first(c, s.uri); AlphaVideo(k, Lane(HevcFeed(c, s.uri, i), at), if (n != null) n[0] == 1f else i.pre, n?.get(1) ?: i.low, n?.get(2) ?: i.high) }
            } catch (e: Exception) { synchronized(bad) { bad[s.uri] = System.currentTimeMillis() }; throw IllegalStateException("The transparency of this clip could not be opened: ${e.message}", e) }  // an export gives up at these words instead of trying other encoders
        }
        private fun first(c: Context, uri: String): FloatArray? { val ex = MediaExtractor(); return try { ex.open(c, uri); val t = ex.track("video/"); ex.selectTrack(t); val b = ByteBuffer.allocateDirect(max(ex.getTrackFormat(t).int(MediaFormat.KEY_MAX_INPUT_SIZE), 4 shl 20)); val n = ex.readSampleData(b, 0); if (n <= 0) null else { val a = ByteArray(n); b.position(0); b.get(a); Hevc.noteIn(a, n) } } catch (_: Exception) { null } finally { ex.release() } }

        /** side: 0 separate alpha picture, 1 to 4 matte in the same picture, 5 solid. Samples stay clear of the seam, where compression mixes both halves. */
        const val CUT = Shaders.HEAD + """uniform sampler2D tex, mat; uniform int side, pre; uniform float rot; uniform vec2 px, lev;
void main(){ vec2 u=uv,m=uv; float a=1.0;
  if(side==1){ u.x=min(uv.x*0.5,0.5-1.5*px.x); m.x=max(uv.x*0.5+0.5,0.5+1.5*px.x); } if(side==2){ u.x=max(uv.x*0.5+0.5,0.5+1.5*px.x); m.x=min(uv.x*0.5,0.5-1.5*px.x); }
  if(side==3){ u.y=min(uv.y*0.5,0.5-1.5*px.y); m.y=max(uv.y*0.5+0.5,0.5+1.5*px.y); } if(side==4){ u.y=max(uv.y*0.5+0.5,0.5+1.5*px.y); m.y=min(uv.y*0.5,0.5-1.5*px.y); }
  if(side==0){ if(rot>2.5) m=vec2(1.0-uv.y,uv.x); else if(rot>1.5) m=1.0-uv; else if(rot>0.5) m=vec2(uv.y,1.0-uv.x); a=clamp((texture(mat,m).r-lev.x)/(lev.y-lev.x),0.0,1.0); }
  else if(side<5) a=clamp(dot(texture(tex,m).rgb,vec3(0.2126,0.7152,0.0722)),0.0,1.0);
  vec3 c=texture(tex,u).rgb; o=vec4(pre==1?min(c,vec3(a)):c*a,a); }"""
    }
}
