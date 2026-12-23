package com.riyadm.vidkiln.engine.media

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.riyadm.vidkiln.engine.gl.Gl
import com.riyadm.vidkiln.engine.gl.HdrMath
import java.nio.ByteBuffer

/** Opens content, file and asset URIs with one extractor call. */
fun MediaExtractor.open(c: Context, uri: String) {
    when {
        uri.startsWith("asset:") -> c.assets.openFd(uri.drop(6)).use { setDataSource(it.fileDescriptor, it.startOffset, it.length) }
        uri.startsWith("/") -> setDataSource(uri)
        uri.startsWith("file:") -> setDataSource(Uri.parse(uri).path!!)
        else -> c.contentResolver.openFileDescriptor(Uri.parse(uri), "r")!!.use { setDataSource(it.fileDescriptor) }
    }
}
fun MediaExtractor.track(prefix: String): Int = (0 until trackCount).firstOrNull { getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true } ?: -1
fun MediaFormat.int(k: String, d: Int = 0): Int = if (containsKey(k)) runCatching { getInteger(k) }.getOrElse { runCatching { getFloat(k).toInt() }.getOrDefault(d) } else d
fun MediaFormat.long(k: String, d: Long = 0): Long = if (containsKey(k)) runCatching { getLong(k) }.getOrDefault(d) else d
/** Dolby Vision profile and the format its base layer stays compatible with (1 HDR10, 2 SDR, 4 HLG), read from the stream's configuration record. */
fun MediaFormat.dolby(): Pair<Int, Int>? { if (getString(MediaFormat.KEY_MIME) != MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION) return null; val b = runCatching { getByteBuffer("csd-2") }.getOrNull(); return if (b != null && b.limit() >= 5) (b.get(2).toInt() and 255 shr 1) to (b.get(4).toInt() and 255 shr 4) else 0 to 0 }
/** How the picture is coded: 0 ordinary SDR, 1 HLG, 2 PQ, 3 SDR in BT.2020, 4 SDR in Display P3 (10 is what Android reports for it, though it has no public name). */
fun MediaFormat.tone(): Int = when (int(MediaFormat.KEY_COLOR_TRANSFER)) {
    MediaFormat.COLOR_TRANSFER_HLG -> 1; MediaFormat.COLOR_TRANSFER_ST2084 -> 2
    else -> { val d = dolby(); if (d != null && (d.first == 5 || d.second == 1)) 2 else if (d != null && d.second == 4) 1 else when (int(MediaFormat.KEY_COLOR_STANDARD)) { MediaFormat.COLOR_STANDARD_BT2020 -> 3; 10 -> 4; else -> 0 } }
}

/**
 * Hardware decoder feeding an external texture. Must be used from the thread owning the GL context.
 * The codec runs ahead on its own thread; [frame] picks the newest decoded frame at or before a time.
 * Reading begins at [start], so a trimmed clip never decodes the part before it.
 */
class VideoSource(private val ctx: Context, val uri: String, private val fast: Boolean, start: Long = 0) {
    private class Out(val i: Int, val pts: Long, val end: Boolean)
    private val lock = Object()
    private val io = HandlerThread("vk-dec").apply { start() }
    private val ioH = Handler(io.looper)
    val tex = Gl.oes()
    private val st = SurfaceTexture(tex)
    private val surface = Surface(st)
    private val ex = MediaExtractor()
    private var track = -1
    private lateinit var codec: MediaCodec
    private val outs = ArrayDeque<Out>()
    private var inEos = false; private var ended = false; private var fresh = false; private var failed: Exception? = null
    /** The codec whose callbacks count; late ones from a replaced codec are ignored. */
    private var live: MediaCodec? = null
    /** False until the codec has answered once. A flush before that can lose its setup data, which [setup] then sends again. */
    private var warm = false; private val setup = ArrayDeque<ByteBuffer>()
    /** Where reading last began, the earliest time the current frame stands for, and when the codec was last reopened. */
    private var from = start; private var since = NONE; private var revived = 0L
    /** Cleared if this decoder cannot hold two finished frames at once. */
    private var peek = true
    /** The track also holds pictures of other layers, such as HEVC alpha, which this decoder should not see. */
    private var layered = false
    /** False between a flush and the marker posted after it, while callbacks from before the flush may still arrive. */
    @Volatile private var accept = true
    val matrix = FloatArray(16)
    var pts = NONE; private set
    val rotation: Int; val width: Int; val height: Int; val frameUs: Long
    /** Coding of the picture as in [tone]. It always arrives as it was recorded; the shader converts it, so every phone and every export shows the same colours. */
    @Volatile var hdr = 0; private set
    /** Brightest light of a PQ video in nits, for the roll-off to a darker format. */
    @Volatile var peak = 1000f; private set
    /** What a raw sample has to be multiplied with to get its 10-bit number, found by the renderer on the first frame. 0 = not known yet. */
    var top = 0f
    /** Full instead of limited range, and more than 8 bits. */
    @Volatile var full = false; private set
    val deep: Boolean
    var used = 0L
    /** Adds transparency to the pictures of this source, see [AlphaVideo.fit]. */
    var cut: AlphaVideo? = null
    private var closed = false

    // Declared before init: opening the codec below hands this callback over.
    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(c: MediaCodec, i: Int) { synchronized(lock) {
            if (closed || inEos || c !== live || !accept) return
            try {
                val b = c.getInputBuffer(i) ?: return; val s = setup.removeFirstOrNull(); if (s != null) { val z = s.remaining(); b.put(s); c.queueInputBuffer(i, 0, z, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG); return }
                val n = ex.readSampleData(b, 0).let { k -> if (k > 0 && layered) Hevc.base(b, k) else k }
                if (n < 0) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inEos = true } else { c.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
            } catch (_: IllegalStateException) { /* buffer from before a flush */ } catch (_: IllegalArgumentException) { }
        } }
        override fun onOutputBufferAvailable(c: MediaCodec, i: Int, info: MediaCodec.BufferInfo) { synchronized(lock) {
            if (closed || c !== live || !accept) return
            warm = true; val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            if (info.size > 0 || !eos) outs.addLast(Out(i, info.presentationTimeUs, false)) else runCatching { c.releaseOutputBuffer(i, false) }
            if (eos) outs.addLast(Out(-1, Long.MAX_VALUE, true)); lock.notifyAll()
        } }
        override fun onError(c: MediaCodec, e: MediaCodec.CodecException) { synchronized(lock) { if (c === live) { failed = e; lock.notifyAll() } } }
        override fun onOutputFormatChanged(c: MediaCodec, f: MediaFormat) { synchronized(lock) { if (c === live && accept) warm = true; if (c === live) learn(f) } }
    }

    init {
        try {
            st.setOnFrameAvailableListener({ synchronized(lock) { fresh = true; lock.notifyAll() } }, ioH)
            ex.open(ctx, uri); track = ex.track("video/"); require(track >= 0) { "No video track" }; ex.selectTrack(track); if (start > 0) ex.seekTo(start, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val f = ex.getTrackFormat(track); layered = Hevc.layered(f); rotation = f.int(MediaFormat.KEY_ROTATION); width = f.int(MediaFormat.KEY_WIDTH); height = f.int(MediaFormat.KEY_HEIGHT)
            frameUs = 1_000_000L / f.int(MediaFormat.KEY_FRAME_RATE, 30).coerceIn(5, 480)
            val mime = f.getString(MediaFormat.KEY_MIME); val pr = f.int(MediaFormat.KEY_PROFILE); hdr = f.tone(); full = f.int(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL
            deep = hdr in 1..2 || mime == MediaFormat.MIMETYPE_VIDEO_HEVC && pr == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 || mime == MediaFormat.MIMETYPE_VIDEO_AVC && pr == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10 || mime == MediaFormat.MIMETYPE_VIDEO_VP9 && pr == MediaCodecInfo.CodecProfileLevel.VP9Profile2 || mime == "video/av01" && pr == 2
            if (hdr == 2) { learn(f); if (peak == 1000f) HdrMath.peak(Mp4Hdr.read(ctx, uri))?.let { peak = it.coerceAtLeast(HdrMath.WHITE) } }
            codec = openCodec()
        } catch (e: Exception) { release(); throw e }
    }
    /** The stream itself can say more than the file around it: HDR without a colour box, its range, and light levels. */
    private fun learn(f: MediaFormat) {
        val t = f.tone(); if (hdr !in 1..2 && t in 1..2) { hdr = t; Log.i(TAG, "HDR found in the stream of $uri") }; if (f.containsKey(MediaFormat.KEY_COLOR_RANGE)) full = f.int(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL
        if (hdr == 2) runCatching { f.getByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO) }.getOrNull()?.let { b -> val a = ByteArray(b.limit()); b.duplicate().apply { rewind() }.get(a); HdrMath.peak(a)?.let { peak = it.coerceAtLeast(HdrMath.WHITE) } }
    }

    /** A new decoder format each time, because formats can only be copied from Android 10 on. */
    private fun format(): MediaFormat {
        val f = ex.getTrackFormat(track); f.setInteger(MediaFormat.KEY_ROTATION, 0)  // rotation is applied in the shader
        if (layered) f.getByteBuffer("csd-0")!!.let { val n = Hevc.base(it); it.clear(); it.limit(n); f.setByteBuffer("csd-0", it) }
        if (Build.VERSION.SDK_INT >= 31) f.setInteger(MediaFormat.KEY_ALLOW_FRAME_DROP, 0)
        return f
    }

    private fun openCodec(): MediaCodec {
        val f = format(); val own = f.getString(MediaFormat.KEY_MIME)!!; var last: Exception? = null
        // Dolby Vision from phones is ordinary HLG or HDR10 video plus extra data. The ordinary decoder gives exactly that base layer; only profile 5 has none, so there the Dolby one comes first.
        val dv = f.dolby(); val mimes = if (dv != null) { val pr = f.int(MediaFormat.KEY_PROFILE); val avc = dv.first == 9 || pr == MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvavSe; val av1 = dv.first == 10 || pr == MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvav110
            val base = if (avc) MediaFormat.MIMETYPE_VIDEO_AVC else if (av1) "video/av01" else MediaFormat.MIMETYPE_VIDEO_HEVC; if (avc || av1 || dv.first == 8 || pr == MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheSt) listOf(base, own) else listOf(own, base) } else listOf(own)
        for (mime in mimes) {
            val names = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder && it.supportedTypes.any { m -> m.equals(mime, true) } }
                .sortedBy { i -> (if (soft(i)) 2 else 0) + if (runCatching { i.getCapabilitiesForType(mime).isFormatSupported(f) }.getOrDefault(false)) 0 else 1 }.map { it.name }.distinct()
            for (name in names) for (tuned in if (fast) listOf(true, false) else listOf(false)) {
                var c: MediaCodec? = null
                try {
                    c = MediaCodec.createByCodecName(name); c.setCallback(callback, ioH)
                    val g = format(); if (mime != own) { g.setString(MediaFormat.KEY_MIME, mime); if (Build.VERSION.SDK_INT >= 29) { g.removeKey(MediaFormat.KEY_PROFILE); g.removeKey(MediaFormat.KEY_LEVEL) } }
                    if (tuned) { g.setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt()); g.setInteger(MediaFormat.KEY_PRIORITY, 1) }
                    c.configure(g, surface, null, 0); synchronized(lock) { live = c; warm = false; setup.clear() }; c.start(); return c
                } catch (e: Exception) { last = e; Log.w(TAG, "decoder $name tuned=$tuned failed: ${e.message}"); synchronized(lock) { live = null; outs.clear(); inEos = false; failed = null }; runCatching { c?.release() }; ex.seekTo(from.coerceAtLeast(0), MediaExtractor.SEEK_TO_PREVIOUS_SYNC) }
            }
        }
        throw IllegalStateException("No decoder could open this $own video", last)
    }
    private fun soft(i: MediaCodecInfo) = if (Build.VERSION.SDK_INT >= 29) i.isSoftwareOnly else i.name.startsWith("OMX.google") || i.name.startsWith("c2.android")

    private fun seek(t: Long) { synchronized(lock) {
        accept = false; codec.flush(); ioH.post { accept = true }; outs.clear(); inEos = false; ended = false; pts = NONE; from = t; ex.seekTo(t.coerceAtLeast(0), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        setup.clear(); if (!warm) { val f = format(); for (k in 0..2) f.getByteBuffer("csd-$k")?.let { setup += it.duplicate().apply { rewind() } } }; codec.start()
    } }

    /** Replaces a codec that failed, hung or was taken by another app, and continues from [t]. */
    private fun reopen(t: Long) {
        synchronized(lock) { live = null }; runCatching { codec.release() }
        synchronized(lock) { outs.clear(); inEos = false; ended = false; failed = null; accept = true; pts = NONE; from = t; ex.seekTo(t.coerceAtLeast(0), MediaExtractor.SEEK_TO_PREVIOUS_SYNC) }
        try { codec = openCodec() } catch (e: Exception) { synchronized(lock) { failed = e }; throw e }
    }

    private fun show(o: Out): Boolean {
        synchronized(lock) { fresh = false }
        try { codec.releaseOutputBuffer(o.i, true) } catch (e: IllegalStateException) { synchronized(lock) { if (failed == null) failed = e }; return false }
        val end = System.nanoTime() + 2_500_000_000L
        synchronized(lock) { while (!fresh) { val ms = (end - System.nanoTime()) / 1_000_000; if (ms <= 0) { Log.w(TAG, "frame timeout at ${o.pts}"); return false }; lock.wait(ms) } }
        android.opengl.GLES30.glActiveTexture(android.opengl.GLES30.GL_TEXTURE8)  // updateTexImage binds to the active unit
        st.updateTexImage(); st.getTransformMatrix(matrix); pts = o.pts; since = pts; return true
    }

    /**
     * Makes the frame for source time [at] current. With [wait] the result is exact; without it the newest ready frame is used.
     * Returns false only when nothing can be shown yet.
     */
    fun frame(at: Long, wait: Boolean, cancel: () -> Boolean = { false }): Boolean {
        // Some files round frame times up a little. Without this slack every third frame of a 30 fps WebM would repeat.
        val t = at + frameUs / 8
        return try { pick(t, wait, cancel) } catch (e: Exception) {
            val now = System.nanoTime(); if (revived != 0L && now - revived < 3_000_000_000L) throw IllegalStateException("A clip could not be decoded: ${e.message}", e)
            Log.w(TAG, "reopening the decoder for $uri", e); revived = now; reopen(t); pick(t, wait, cancel)
        }
    }
    private fun pick(t: Long, wait: Boolean, cancel: () -> Boolean): Boolean {
        // No seek while the wanted frame is already on its way, across a hole between frames, or past the last one.
        if (synchronized(lock) { failed?.let { throw it }; (if (pts == NONE) t < from else t < since) || !ended && t - JUMP > maxOf(from, outs.lastOrNull()?.pts ?: pts) }) seek(t)
        var deadline = System.nanoTime() + PATIENCE; var look = 0L  // the first is renewed by every sign of progress
        while (true) {
            val o: Out; val first: Boolean
            synchronized(lock) {
                while (true) {
                    failed?.let { throw it }
                    val h = outs.firstOrNull()
                    if (h == null) { if (ended || !wait || cancel()) return pts != NONE; val left = (deadline - System.nanoTime()) / 1_000_000; check(left > 0) { "the decoder stopped responding" }; lock.wait(minOf(left, 20)); continue }
                    if (h.end) { ended = true; return pts != NONE }
                    if (h.pts > t && pts != NONE) return true
                    if (h.pts <= t) {
                        val n = outs.getOrNull(1)
                        if (n != null && !n.end && n.pts <= t) { outs.removeFirst(); runCatching { codec.releaseOutputBuffer(h.i, false) }; deadline = System.nanoTime() + PATIENCE; look = 0L; continue }
                        // Frame gaps vary in many recordings, so see what comes next before settling for this one.
                        if (n == null && wait && t - h.pts > frameUs / 4 && !cancel()) {
                            val due = t - h.pts > frameUs * 95 / 100; val now = System.nanoTime(); if (look == 0L) look = now; val left = (if (due) deadline - now else if (peek) look + 250_000_000L - now else 0L) / 1_000_000
                            if (left > 0) { lock.wait(minOf(left, 20)); continue }; if (!due) peek = false
                        }
                    }
                    o = outs.removeFirst(); first = pts == NONE; break
                }
            }
            if (!show(o)) { if (!wait) return pts != NONE; check(System.nanoTime() < deadline) { "the decoder stopped responding" }; continue }
            if (first && o.pts > t) since = t  // nothing earlier exists, so this frame also stands for the time before it
            if (o.pts >= t || !wait || t - o.pts <= frameUs) return true
            deadline = System.nanoTime() + PATIENCE; look = 0L
        }
    }

    /** Advances to the next decoded frame, whatever its time. False at the end of the file. */
    fun next(): Boolean {
        repeat(2) {
            if (pts != NONE && synchronized(lock) { failed != null }) frame(pts - frameUs / 8, true)  // brings a lost decoder back to where it was
            val deadline = System.nanoTime() + 3_000_000_000L; val o: Out
            synchronized(lock) { while (outs.isEmpty()) { if (ended) return false; val left = (deadline - System.nanoTime()) / 1_000_000; if (left <= 0) return false; lock.wait(left); failed?.let { throw it } }; if (outs.first().end) { ended = true; return false }; o = outs.removeFirst() }
            if (show(o)) return true; if (synchronized(lock) { failed == null }) return false
        }
        return false
    }

    fun release() {
        cut?.release(); cut = null; synchronized(lock) { closed = true; live = null; outs.clear() }
        runCatching { codec.stop() }; runCatching { codec.release() }; ex.release(); surface.release(); st.release(); Gl.delTex(tex); io.quitSafely()
    }
    companion object { const val NONE = Long.MIN_VALUE; private const val JUMP = 2_500_000L; private const val PATIENCE = 5_000_000_000L; private const val TAG = "VidKiln" }
}

/** Decoders kept warm between frames. Clips that continue the same file reuse one decoder across a cut. */
class SourcePool(private val ctx: Context, private val fast: Boolean, private val max: Int) {
    private val byItem = HashMap<String, VideoSource>(); private val bad = HashMap<String, Long>(); private var tick = 0L
    val errors = HashMap<String, String>()
    fun begin() { tick++ }
    fun get(item: String, uri: String, t: Long): VideoSource? {
        byItem[item]?.let { if (it.uri == uri) { it.used = tick; return it }; byItem.remove(item); it.release() }
        bad[uri]?.let { if (System.currentTimeMillis() - it < 4000) return null }
        val reuse = byItem.entries.filter { it.value.uri == uri && it.value.used < tick }.minByOrNull { kotlin.math.abs(it.value.pts - t) }
        if (reuse != null) { byItem.remove(reuse.key); val v = reuse.value; v.used = tick; byItem[item] = v; return v }
        while (byItem.size >= max) { val old = byItem.entries.filter { it.value.used < tick }.minByOrNull { it.value.used } ?: break; byItem.remove(old.key); old.value.release() }
        return try { open(uri, t).also { it.used = tick; byItem[item] = it; errors.remove(uri) } } catch (e: Exception) { Log.e("VidKiln", "open $uri", e); errors[uri] = e.message ?: "Cannot open video"; bad[uri] = System.currentTimeMillis(); null }
    }
    private fun open(uri: String, t: Long): VideoSource = try { VideoSource(ctx, uri, fast, t) } catch (e: IllegalStateException) {
        // Out of codec instances: free everything idle and try once more.
        val idle = byItem.entries.filter { it.value.used < tick }; if (idle.isEmpty()) throw e; idle.forEach { it.value.release() }; idle.map { it.key }.forEach { byItem.remove(it) }; VideoSource(ctx, uri, fast, t)
    }
    fun trim(keepTicks: Long) { byItem.entries.filter { tick - it.value.used > keepTicks }.map { it.key }.forEach { byItem.remove(it)!!.release() } }
    fun release() { byItem.values.forEach { it.release() }; byItem.clear() }
}
