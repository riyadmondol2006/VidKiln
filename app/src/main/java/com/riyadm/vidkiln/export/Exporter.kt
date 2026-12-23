package com.riyadm.vidkiln.export

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.GLES30
import android.os.Build
import android.util.Log
import com.riyadm.vidkiln.engine.Native
import com.riyadm.vidkiln.engine.audio.Mixer
import com.riyadm.vidkiln.engine.audio.RATE
import com.riyadm.vidkiln.engine.audio.frames
import com.riyadm.vidkiln.engine.audio.micros
import com.riyadm.vidkiln.engine.gl.Egl
import com.riyadm.vidkiln.engine.gl.Fbo
import com.riyadm.vidkiln.engine.gl.Gl
import com.riyadm.vidkiln.engine.gl.Hdr
import com.riyadm.vidkiln.engine.gl.HdrMath
import com.riyadm.vidkiln.engine.gl.Readback
import com.riyadm.vidkiln.engine.gl.Renderer
import com.riyadm.vidkiln.engine.gl.Shaders
import com.riyadm.vidkiln.engine.media.Mp4Hdr
import com.riyadm.vidkiln.engine.media.dolby
import com.riyadm.vidkiln.engine.media.int
import com.riyadm.vidkiln.engine.media.open
import com.riyadm.vidkiln.engine.media.tone
import com.riyadm.vidkiln.engine.media.track
import com.riyadm.vidkiln.model.Kind
import com.riyadm.vidkiln.model.Project
import com.riyadm.vidkiln.model.SEC
import kotlinx.serialization.Serializable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Serializable data class ExportSpec(
    /** mp4, copy (no re-encode), webm (transparent), gif, webp, png (sequence), m4a, wav */
    val format: String = "mp4", val codec: String = "avc", val short: Int = 1080, val fps: Int = 30, val mbps: Float = 12f, val from: Long = 0, val to: Long = -1,
    val audioKbps: Int = 256, val fine: Boolean = true, val keySec: Float = 1f, val mute: Boolean = false,
    /** "hlg" or "pq" keeps HDR in 10 bits, for mp4 only; empty converts to SDR. With [fine] off an HDR export hands the encoder pictures in memory instead of drawing on a 10-bit surface. */
    val hdr: String = "",
) {
    val ext get() = when (format) { "copy" -> "mp4"; "png" -> "zip"; else -> format }
    val mime get() = when (format) { "mp4", "copy" -> "video/mp4"; "webm" -> "video/webm"; "gif" -> "image/gif"; "webp" -> "image/webp"; "png" -> "application/zip"; "m4a" -> "audio/mp4"; else -> "audio/x-wav" }
    fun size(p: Project): Pair<Int, Int> { val k = short.toFloat() / min(p.w, p.h); return ((p.w * k / 2).roundToInt() * 2).coerceAtLeast(16) to ((p.h * k / 2).roundToInt() * 2).coerceAtLeast(16) }
    fun span(p: Project) = (if (to > from) min(to, p.dur) else p.dur) - from
    fun bytes(p: Project): Long { val s = span(p) / 1e6; val (w, h) = size(p); return when (format) { "webm" -> ((mbps * 1.6e6 + if (mute) 0.0 else audioKbps * 1e3) * s / 8).toLong(); "mp4" -> ((mbps * 1e6 + if (mute) 0.0 else audioKbps * 1e3) * s / 8).toLong(); "copy" -> p.main.sumOf { i -> val q = i.src ?: return@sumOf 0L; if (q.dur > 0) q.size * i.dur / q.dur else 0 }; "gif" -> (w.toLong() * h * fps * s * .55).toLong(); "webp" -> (w.toLong() * h * fps * s * .12).toLong(); "png" -> (w.toLong() * h * fps * s * 1.6).toLong(); "m4a" -> (audioKbps * 1e3 * s / 8).toLong(); else -> (RATE * 4 * s).toLong() } }

    companion object {
        /** Mbps that keep phone encoders visually clean, by codec. */
        fun suggest(w: Int, h: Int, fps: Int, codec: String, hdr: Boolean = false): Float { val px = w.toFloat() * h * fps; val base = 12f * Math.pow(px / (1920.0 * 1080 * 30), .82).toFloat(); return (base * when (codec) { "hevc" -> .68f; "av1" -> .52f; else -> 1f } * if (hdr) 1.25f else 1f).coerceIn(.6f, 160f) }
        val sizes = listOf(360, 480, 540, 720, 1080, 1440, 2160); val rates = listOf(6, 12, 15, 24, 25, 30, 48, 50, 60)
    }
}

class Cancelled : Exception("Export cancelled")

/** What this phone can encode, checked once. */
object Encoders {
    val mimes = mapOf("avc" to "video/avc", "hevc" to "video/hevc", "av1" to "video/av01")
    private val infos by lazy { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder } }
    fun hw(i: MediaCodecInfo) = if (Build.VERSION.SDK_INT >= 29) i.isHardwareAccelerated else !(i.name.startsWith("OMX.google") || i.name.startsWith("c2.android"))
    fun list(codec: String) = infos.filter { i -> i.supportedTypes.any { it.equals(mimes[codec], true) } }.sortedBy { if (hw(it)) 0 else 1 }
    fun available(): List<String> = listOf("avc", "hevc", "av1").filter { c -> val l = list(c); if (c == "avc") l.isNotEmpty() else l.any { hw(it) } && (c != "av1" || Build.VERSION.SDK_INT >= 34) }
    fun fits(codec: String, w: Int, h: Int, fps: Int): Boolean = list(codec).any { i -> runCatching { val v = i.getCapabilitiesForType(mimes[codec]).videoCapabilities!!; v.isSizeSupported(w, h) || v.isSizeSupported(h, w) && w < h }.getOrDefault(false) }
    /** Largest short side usable for an aspect ratio. */
    fun best(p: Project, codec: String): Int = ExportSpec.sizes.lastOrNull { val (w, h) = ExportSpec(short = it).size(p); fits(codec, w, h, 30) } ?: 720
}

/** Thread-safe MP4 writer that starts when every expected track is known. */
private class Mux(path: String, private val need: Int, rotation: Int = 0) {
    private val m = MediaMuxer(path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply { if (rotation != 0) setOrientationHint(rotation) }; private var n = 0; private val ready = CountDownLatch(1); private var closed = false
    fun add(f: MediaFormat): Int = synchronized(this) { val i = m.addTrack(f); if (++n == need) { m.start(); ready.countDown() }; i }
    fun write(t: Int, b: ByteBuffer, i: MediaCodec.BufferInfo, stop: () -> Boolean) { while (!ready.await(100, TimeUnit.MILLISECONDS)) if (stop()) return; synchronized(this) { if (!closed) m.writeSampleData(t, b, i) } }
    fun close(ok: Boolean) = synchronized(this) { closed = true; try { if (ok) m.stop() else runCatching { m.stop() } } finally { m.release() } }
}

/**
 * Renders a project to a file. Three stages run at once: decode and draw on this thread,
 * encoder drain on a second, audio mix and encode on a third.
 */
class Exporter(private val ctx: Context, private val p: Project, private val s: ExportSpec, private val out: File, private val progress: (Float) -> Unit, private val cancelled: () -> Boolean = { false }) {
    /** Optional last step on each finished frame, used by the neural style baker. */
    var post: ((Renderer, Fbo) -> Fbo)? = null
    @Volatile var frames = 0; private set
    var renderNs = 0L; private set
    /** Pictures the encoder decided to skip. */
    var lost = 0; private set
    private val from = s.from.coerceIn(0, p.dur); private val span = s.span(p).coerceAtLeast(1)
    private val count = max(1, (span * s.fps / 1e6).roundToLong().toInt())
    @Volatile private var fault: Throwable? = null
    private fun stop() = cancelled() || fault != null
    private fun at(i: Int) = from + (i * 1e6 / s.fps).toLong()

    fun run() {
        require(p.dur > 0) { "This project is empty" }
        try {
            when (s.format) { "copy" -> copy(); "m4a" -> audioOnly(); "wav" -> wav(); "mp4" -> video(); "webm" -> AlphaExport(ctx, p, s, out, progress) { stop() }.also { it.post = post }.run(); else -> stills() }
            if (cancelled()) throw Cancelled(); check(!full()) { "No space left" }; progress(1f)
        } catch (t: Throwable) { val quit = t is Cancelled || cancelled(); val none = full(); out.delete(); throw if (quit) Cancelled() else if (none) IllegalStateException("No space left on this phone. Free some storage and try again.", t) else t }
    }
    /** Older Android versions finish a file without an error when storage runs out, so this is checked as well. */
    private fun full() = (out.absoluteFile.parentFile ?: out).usableSpace < 4_000_000

    // ---- MP4 ----
    private fun audible() = !s.mute && p.all.any { !it.muted && (it.src?.audio == true || it.kind == Kind.GROUP) }

    /** [level] 2 asks for everything, 1 leaves out the speed hints, 0 keeps only what every encoder has to accept. */
    private fun format(codec: String, w: Int, h: Int, info: MediaCodecInfo, level: Int): MediaFormat {
        val mime = Encoders.mimes.getValue(codec); val cap = info.getCapabilitiesForType(mime); val f = MediaFormat.createVideoFormat(mime, w, h)
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface); f.setInteger(MediaFormat.KEY_FRAME_RATE, s.fps)
        f.setInteger(MediaFormat.KEY_BIT_RATE, (s.mbps * 1e6f * if (codec == s.codec) 1f else 1.4f).toInt().let { b -> cap.videoCapabilities!!.bitrateRange.clamp(b) }); f.setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, s.keySec)
        if (level == 0) return f
        if (cap.encoderCapabilities!!.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)) f.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
        f.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709); f.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED); f.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        if (codec == "avc") { val lv = cap.profileLevels.filter { it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh }.maxOfOrNull { it.level }; if (lv != null) { f.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh); f.setInteger(MediaFormat.KEY_LEVEL, lv); if (Build.VERSION.SDK_INT < 29) f.setInteger(MediaFormat.KEY_LATENCY, 1) } }  // before Android 10 High profile may add B-frames unless latency is limited
        if (level == 2) { f.setInteger(MediaFormat.KEY_PRIORITY, 1); f.setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt()) }
        return f
    }
    private class Enc(val codec: MediaCodec, val surface: android.view.Surface?, val w: Int, val h: Int, val egl: Egl? = null, val win: android.opengl.EGLSurface? = null)
    private fun fit(v: Int, a: Int) = if (a <= 2 || v % a == 0) v else ((v + a / 2) / a * a).coerceAtLeast(a)
    private fun sizes(codec: String, info: MediaCodecInfo, w: Int, h: Int) = listOf(w to h, runCatching { info.getCapabilitiesForType(Encoders.mimes.getValue(codec)).videoCapabilities!!.let { v -> fit(w, v.widthAlignment) to fit(h, v.heightAlignment) } }.getOrDefault(w to h)).distinct()
    /** A running encoder. Hardware comes first, even for H.264 instead of the chosen codec; some encoders only refuse at start, so that is part of the attempt. */
    private fun encoder(w: Int, h: Int): Enc {
        var last: Exception? = null
        for ((codec, info) in listOf(s.codec, "avc").distinct().flatMap { c -> Encoders.list(c).map { c to it } }.sortedBy { if (Encoders.hw(it.second)) 0 else 1 }) {
            for ((ew, eh) in sizes(codec, info, w, h)) for (level in 2 downTo 0) {
                var c: MediaCodec? = null; var sf: android.view.Surface? = null
                try { c = MediaCodec.createByCodecName(info.name); c.configure(format(codec, ew, eh, info, level), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); sf = c.createInputSurface(); c.start(); return Enc(c, sf, ew, eh) } catch (e: Exception) { last = e; Log.w(TAG, "encoder ${info.name} $ew x $eh level=$level: ${e.message}"); runCatching { c?.release() }; sf?.release() }
            }
        }
        throw IllegalStateException("No encoder on this phone accepts $w x $h", last)
    }

    // ---- HDR ----
    /** 1 for HLG, 2 for HDR10, 0 for SDR. */
    private val tone = if (s.format == "mp4") Hdr.tone(s.hdr) else 0
    private val master by lazy { Hdr.master(ctx, p) }
    /** Brightest pixel and brightest frame average so far, in nits. */
    private var cll = 0f; private var fall = 0f

    private fun format10(y: Hdr.Way, w: Int, h: Int, level: Int): MediaFormat {
        val mime = Encoders.mimes.getValue(y.codec); val cap = y.info.getCapabilitiesForType(mime); val f = MediaFormat.createVideoFormat(mime, w, h); f.setInteger(MediaFormat.KEY_COLOR_FORMAT, if (y.surface) MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface else MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010)
        f.setInteger(MediaFormat.KEY_FRAME_RATE, s.fps); f.setInteger(MediaFormat.KEY_BIT_RATE, cap.videoCapabilities!!.bitrateRange.clamp((s.mbps * 1e6f).toInt())); f.setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, s.keySec); f.setInteger(MediaFormat.KEY_PROFILE, y.profile); label(f); if (level == 0) return f
        if (y.codec == "hevc") (cap.profileLevels.filter { it.profile == y.profile }.maxOfOrNull { it.level } ?: 0).let { top -> Hdr.level(w, h, s.fps, s.mbps, top) ?: Hdr.top(top) }?.let { f.setInteger(MediaFormat.KEY_LEVEL, it) }
        if (cap.encoderCapabilities!!.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)) f.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR); if (level == 2) { f.setInteger(MediaFormat.KEY_PRIORITY, 1); f.setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt()) }
        return f
    }
    /** The colour description, for the encoder and again for the file: some encoders leave it out of what they hand to the MP4 writer. */
    private fun label(f: MediaFormat): MediaFormat { if (tone > 0) { f.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020); f.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED); f.setInteger(MediaFormat.KEY_COLOR_TRANSFER, if (tone == 1) MediaFormat.COLOR_TRANSFER_HLG else MediaFormat.COLOR_TRANSFER_ST2084); if (tone == 2) f.setByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO, ByteBuffer.wrap(master)) }; return f }
    /** A running 10-bit encoder. A surface counts only once GL can draw on it, so its window is opened here too. */
    private var skew = 1f
    private fun encoder10(w: Int, h: Int): Enc {
        var last: Exception? = null
        for (y in Hdr.ways(s.hdr, s.codec)) { if (y.surface && !s.fine) continue; for ((ew, eh) in sizes(y.codec, y.info, w, h)) for (level in 2 downTo 0) {
            var c: MediaCodec? = null; var sf: android.view.Surface? = null; var egl: Egl? = null
            try { skew = if (y.surface) Hdr.skew(ctx, y) else 1f; c = MediaCodec.createByCodecName(y.info.name); c.configure(format10(y, ew, eh, level), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); if (y.surface) sf = c.createInputSurface(); c.start(); Log.i(TAG, "HDR encoder ${y.info.name} ${s.hdr} $ew x $eh surface=${y.surface} level=$level")
                if (sf == null) return Enc(c, null, ew, eh); egl = Egl(deep = true); val win = egl.window(sf); if (!egl.current(win)) { egl.destroy(win); error("The 10-bit surface cannot be drawn on") }; return Enc(c, sf, ew, eh, egl, win) }
            catch (e: Exception) { last = e; Log.w(TAG, "HDR encoder ${y.info.name} $ew x $eh surface=${y.surface} level=$level: ${e.message}"); runCatching { egl?.release() }; runCatching { c?.release() }; sf?.release() }
        } }
        throw IllegalStateException("No encoder on this phone saves HDR at $w x $h", last)
    }
    /** Waits for an input buffer. Below 0 when the export was stopped. */
    private fun slot(enc: MediaCodec): Int { val end = System.nanoTime() + 30_000_000_000L; while (!stop()) { val k = enc.dequeueInputBuffer(10_000); if (k >= 0) return k; check(System.nanoTime() < end) { "The encoder stopped accepting frames" } }; return -1 }
    /** Queues one packed P010 picture. A busy encoder simply takes longer to offer room, which also paces the drawing. */
    private fun feed(enc: MediaCodec, b: ByteBuffer, w: Int, h: Int, i: Int) {
        val k = slot(enc); if (k < 0) return
        val row = w * 2; val all = b.capacity(); var size = enc.getInputBuffer(k)!!.capacity()
        fun rows(d: ByteBuffer, stride: Int, at: Int, from: Int, n: Int) { d.clear(); for (y in 0 until n) { val to = at + y * stride; val z = min(row, d.capacity() - to); if (z <= 0) break; b.limit(all); b.position((from + y) * row); b.limit(b.position() + z); d.position(to); d.put(b) }; b.limit(all) }
        val pl = runCatching { enc.getInputImage(k)?.planes }.getOrNull()?.takeIf { it.size == 3 && it[0].pixelStride == 2 && it[1].pixelStride == 4 }
        if (pl != null) { rows(pl[0].buffer, pl[0].rowStride, 0, 0, h); rows(pl[1].buffer, pl[1].rowStride, 0, h, h / 2); val v = pl[2].buffer; v.put(v.capacity() - 2, b.get(all - 2)); v.put(v.capacity() - 1, b.get(all - 1)) }  // the Cb plane ends before the last Cr
        else { val f = enc.inputFormat; val st = f.int(MediaFormat.KEY_STRIDE).coerceAtLeast(row); val sl = f.int(MediaFormat.KEY_SLICE_HEIGHT).coerceAtLeast(h); val d = enc.getInputBuffer(k)!!; rows(d, st, 0, 0, h); rows(d, st, st * sl, h, h / 2); size = min(size, st * sl * 3 / 2) }
        enc.queueInputBuffer(k, 0, size, (i * 1e6 / s.fps).toLong(), 0)
    }
    private fun note(b: ByteBuffer) { val f = b.asFloatBuffer(); var sum = 0f; var n = 0f; for (i in 0 until f.capacity() / 4) { cll = max(cll, f.get(i * 4)); sum += f.get(i * 4 + 1) * f.get(i * 4 + 2); n += f.get(i * 4 + 2) }; if (n > 0) fall = max(fall, sum / n) }

    private fun video() {
        val e = s.size(p).let { (a, b) -> if (tone > 0) encoder10(a, b) else encoder(a, b) }; val enc = e.codec; val w = e.w; val h = e.h; val sound = audible(); val mux = try { Mux(out.path, if (sound) 2 else 1) } catch (t: Throwable) { e.egl?.release(); enc.release(); e.surface?.release(); throw t }
        val soft = !Encoders.hw(enc.codecInfo)  // Android's own encoder fails when a picture is still being drawn a second after it arrives, which slow graphics chips can need
        val videoAt = AtomicLong(0); val newest = AtomicInteger(-1); val done = AtomicInteger(0); var good = false; val ending = AtomicBoolean(); val handing = AtomicBoolean(); var egl: Egl? = e.egl; var win: android.opengl.EGLSurface? = e.win; var rd: Renderer? = null; var pack: Readback? = null; var meter: Readback? = null; val threads = ArrayList<Thread>()
        val drain = Thread({ guard {
            val i = MediaCodec.BufferInfo(); var track = -1; var quiet = 0
            while (!stop()) {
                val o = enc.dequeueOutputBuffer(i, 20_000); if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) track = mux.add(label(enc.outputFormat)); else if (o >= 0) {
                    quiet = 0; if (i.size > 0 && i.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) { mux.write(track, enc.getOutputBuffer(o)!!, i) { stop() }; videoAt.set(i.presentationTimeUs); val n = done.incrementAndGet(); newest.set(max(newest.get(), max(n - 1, ((i.presentationTimeUs * s.fps + 500_000) / 1_000_000).toInt().coerceAtMost(frames)))) }
                    enc.releaseOutputBuffer(o, false); if (i.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (!ending.get() && !handing.get()) quiet = 0  // nothing is owed while the next frame is still being drawn
                else if (++quiet > 100 && ending.get() && done.get() >= frames) break  // some never send the end marker
                else if (quiet > 750) error("The encoder stopped responding")
            }
            if (!stop() && done.get() == 0) error("The encoder produced no video")
        }; if (stop()) runCatching { enc.stop() } /* frees the drawing thread if it is waiting for this encoder */ }, "vk-drain").also { it.start(); threads += it }
        if (sound) Thread({ guard { val m = aac(s.audioKbps) { f -> mux.add(f) }; m.run({ t, b, i -> mux.write(t, b, i) { stop() } }, { us -> while (us > videoAt.get() + 2 * SEC && drain.isAlive && !stop()) Thread.sleep(4) }) } }, "vk-aenc").also { it.start(); threads += it }
        try {
            if (egl == null) { egl = Egl(); if (e.surface != null) { win = egl.window(e.surface); egl.current(win) } else egl.current() }; rd = Renderer(ctx, false, 8); if (tone > 0) { rd.hdr = true; check(rd.hdr) { "This phone cannot draw in HDR" }; rd.peak = Hdr.peak(ctx, p) } else rd.pool.half = s.fine && rd.floatOk && w.toLong() * h <= 2600L * 1500; var room = IN_FLIGHT
            for (i in 0 until count) {
                if (stop()) break; val t0 = System.nanoTime(); var held = 0; var seen = newest.get()
                // Encoders may silently skip pictures when their input queue overflows, so keep only a few in flight. Skipped ones no longer count, and an encoder that wants more at once gets it.
                while (win != null && i - 1 - newest.get() > room && !stop()) { Thread.sleep(1); val k = newest.get(); if (k != seen) { seen = k; held = 0 } else if (++held > 1500) { room++; break } }
                var f = rd.render(p, min(at(i), p.dur - 1), w, h, true); post?.let { q -> f = q(rd, f) }
                if (tone == 2) { val m = rd.meter(f); val q = meter ?: Readback(m.w * m.h * 16, GLES30.GL_FLOAT).also { meter = it }; q.push(m, i); rd.pool.put(m); if (q.full) q.take { _, b -> note(b) } }
                if (win == null) { val o = rd.p010(f, tone, true, (i % 61).toFloat()); val q = pack ?: Readback(o.w * o.h * 4, GLES30.GL_UNSIGNED_BYTE).also { pack = it }; q.push(o, i); rd.pool.put(o); rd.pool.put(f); if (q.full) q.take { n, b -> feed(enc, b, w, h, n) } } else {
                if (tone > 0) rd.presentHdr(f, w, h, tone, true, (i % 61).toFloat(), skew) else rd.present(f, w, h, rd.pool.half, seed = (i % 61).toFloat()); rd.pool.put(f); egl.stamp(win, (i * 1e9 / s.fps).toLong()); handing.set(true); if (soft) GLES30.glFinish(); val sent = egl.swap(win); handing.set(false); if (!sent && !stop()) error("The encoder stopped accepting frames") }
                renderNs += System.nanoTime() - t0; frames = i + 1; if (i % 4 == 0) progress(i.toFloat() / count * .99f)
            }
            if (!stop()) { meter?.let { q -> while (q.take { _, b -> note(b) }) { } }; pack?.let { q -> while (q.take { n, b -> feed(enc, b, w, h, n) }) { }; val k = slot(enc); if (k >= 0) enc.queueInputBuffer(k, 0, 0, (count * 1e6 / s.fps).toLong(), MediaCodec.BUFFER_FLAG_END_OF_STREAM) } ?: enc.signalEndOfInputStream(); ending.set(true); threads.forEach { it.join() } }; good = !stop(); lost = frames - done.get(); if (good && lost > 0) Log.w(TAG, "encoder skipped $lost of $frames frames")
        } catch (t: Throwable) { if (fault == null) fault = t } finally {
            if (!good && fault == null && !cancelled()) fault = IllegalStateException("Export stopped early")
            threads.forEach { it.join(3000) }; runCatching { pack?.release(); meter?.release() }; runCatching { rd?.release() }; runCatching { win?.let { egl!!.current(); egl.destroy(it) } }; runCatching { egl?.release() }; runCatching { enc.stop() }; enc.release(); e.surface?.release()
            try { mux.close(good); if (good && tone == 2) { Log.i(TAG, "light: brightest $cll nits, brightest frame $fall nits"); if (!Mp4Hdr.write(out, HdrMath.measured(master, min(cll, HdrMath.peak(master) ?: HdrMath.PEAK) /* overshoot at hard edges is no brighter than the screen it was made for */, fall))) Log.w(TAG, "the light levels could not be stored in the file") } } catch (e: Exception) { if (good) fault = e }
        }
        fault?.let { throw it }
    }
    private fun guard(f: () -> Unit) { try { f() } catch (t: Throwable) { if (fault == null && !cancelled()) { Log.e(TAG, "export thread", t); fault = t } } }

    // ---- audio ----
    /** AAC encoders put this many samples of run-in before the first real one, and Android's MP4 writer does not mark them to be skipped, so everything would play 43 ms late.
     *  Starting the mix that much further in cancels it out; the price is the first 43 ms of sound, which nobody can hear missing. */
    private val LEAD = 2048L
    private inner class Aac(kbps: Int, private val onFormat: (MediaFormat) -> Int) {
        private val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply { configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2).apply { setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC); setInteger(MediaFormat.KEY_BIT_RATE, kbps.coerceIn(64, 320) * 1000); setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384) }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) }
        fun run(write: (Int, ByteBuffer, MediaCodec.BufferInfo) -> Unit, pace: (Long) -> Unit) {
            val mix = Mixer(ctx); val lead = min(LEAD, frames(span) / 2); val total = frames(span) - lead; val start = frames(from) + lead; val whole = (total + lead + 1023) / 1024 * 1024; var fed = 0L; var shift = 0L; val i = MediaCodec.BufferInfo(); var track = -1; val b = FloatArray(2048); var end = false; c.start(); var lastPts = -1L
            try {
                while (!stop()) {
                    if (!end) { val k = c.dequeueInputBuffer(2000); if (k >= 0) { val n = min(1024L, total - fed).coerceAtLeast(0).toInt(); if (fed >= whole) { c.queueInputBuffer(k, 0, 0, micros(fed), MediaCodec.BUFFER_FLAG_END_OF_STREAM); end = true } else if (n <= 0) { val z = min(1024L, whole - fed).toInt(); val q = c.getInputBuffer(k)!!; q.clear(); for (x in 0 until z * 4) q.put(0); c.queueInputBuffer(k, 0, z * 4, micros(fed), 0); fed += z } else { pace(micros(fed)); mix.render(p, start + fed, b, n); val q = c.getInputBuffer(k)!!; q.clear(); q.order(ByteOrder.nativeOrder()); val sb = q.asShortBuffer(); for (x in 0 until n * 2) sb.put((b[x].coerceIn(-1f, 1f) * 32767).toInt().toShort()); c.queueInputBuffer(k, 0, n * 4, micros(fed), 0); fed += n } } }
                    var o = c.dequeueOutputBuffer(i, if (end) 5000 else 0)
                    while (o >= 0 || o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { if (o >= 0) { if (i.size > 0 && i.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) { i.presentationTimeUs += shift; if (i.presentationTimeUs <= lastPts) i.presentationTimeUs = lastPts + 1; lastPts = i.presentationTimeUs; write(track, c.getOutputBuffer(o)!!, i) }; c.releaseOutputBuffer(o, false); if (i.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return } else { val f = c.outputFormat; track = onFormat(f); if (f.containsKey("encoder-delay")) f.getInteger("encoder-delay").let { d -> if (d in 1 until lead) shift = micros(lead - d) }; Log.i(TAG, "sound encoder ${c.name} delay ${if (f.containsKey("encoder-delay")) f.getInteger("encoder-delay") else -1}") }; o = c.dequeueOutputBuffer(i, 0) }
                    done = (fed.toFloat() / total).coerceAtMost(1f)
                }
            } finally { mix.release(); runCatching { c.stop() }; c.release() }
        }
        @Volatile var done = 0f
    }
    private fun aac(k: Int, f: (MediaFormat) -> Int) = Aac(k, f)
    private fun audioOnly() { val mux = Mux(out.path, 1); var ok = false; try { val a = aac(s.audioKbps) { mux.add(it) }; a.run({ t, b, i -> mux.write(t, b, i) { stop() } }, { progress(a.done) }); ok = !stop() } finally { if (!ok) runCatching { mux.close(false) } }; if (ok) mux.close(true) }
    private fun wav() {
        RandomAccessFile(out, "rw").use { f -> f.setLength(0); f.write(ByteArray(44)); val mix = Mixer(ctx); val total = frames(span); val b = FloatArray(8192); val q = ByteBuffer.allocate(16384).order(ByteOrder.LITTLE_ENDIAN); var n = 0L
            try { while (n < total && !stop()) { val k = min(4096L, total - n).toInt(); mix.render(p, frames(from) + n, b, k); q.clear(); for (i in 0 until k * 2) q.putShort((b[i].coerceIn(-1f, 1f) * 32767).toInt().toShort()); f.write(q.array(), 0, k * 4); n += k; progress(n.toFloat() / total) } } finally { mix.release() }
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN); h.put("RIFF".toByteArray()).putInt((36 + n * 4).toInt()).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(RATE).putInt(RATE * 4).putShort(4).putShort(16).put("data".toByteArray()).putInt((n * 4).toInt()); f.seek(0); f.write(h.array()) }
    }

    // ---- GIF, animated WebP, PNG sequence ----
    private fun stills() {
        val (w, h) = s.size(p); val egl = Egl(); egl.current(); var rd: Renderer? = null; val clear = p.set.transparent
        val gif = if (s.format == "gif") Native.gifNew(out.path, w, h, clear).also { check(it != 0L) { "Cannot write the GIF" } } else 0L
        val webp = if (s.format == "webp") WebpWriter(out, w, h) else null; val zip = if (s.format == "png") java.util.zip.ZipOutputStream(out.outputStream().buffered()).apply { setLevel(0) } else null; var closed = false
        try {
            rd = Renderer(ctx, false, 6); val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder()); val px = IntArray(w * h); val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); var cs = 0
            for (i in 0 until count) {
                if (stop()) break; val f = rd.render(p, min(at(i), p.dur - 1), w, h, true)
                if (gif != 0L) { val o = rd.pool.get(w, h); o.bind(); GLES30.glDisable(GLES30.GL_BLEND); rd.prog("swz") { Shaders.HEAD + "uniform sampler2D tex; void main(){ vec4 c=texture(tex,uv); if(c.a>0.0) c.rgb/=c.a; o=c.bgra; }" }.use().tex("tex", 0, f.tex); Gl.draw(); Gl.read(o, buf); rd.pool.put(o); buf.asIntBuffer().get(px); val next = ((i + 1) * 100.0 / s.fps).roundToInt(); Native.gifAdd(gif, px, max(2, next - cs)); cs = next }
                else { Gl.read(f, buf); bmp.copyPixelsFromBuffer(buf); if (webp != null) webp.add(bmp, (1000.0 * (i + 1) / s.fps).roundToInt() - (1000.0 * i / s.fps).roundToInt()) else { zip!!.putNextEntry(java.util.zip.ZipEntry("frame_%05d.png".format(i + 1))); bmp.compress(Bitmap.CompressFormat.PNG, 100, zip); zip.closeEntry() } }
                rd.pool.put(f); frames = i + 1; progress(i.toFloat() / count)
            }
            if (gif != 0L) { closed = true; check(Native.gifEnd(gif)) { "The GIF could not be saved" } }; webp?.finish(); if (!stop()) zip?.close()
        } finally { if (gif != 0L && !closed) Native.gifEnd(gif); runCatching { webp?.close() }; runCatching { zip?.close() }; runCatching { rd?.release() }; egl.release() }
    }

    // ---- stream copy ----
    private fun copy() {
        check(canCopy(p)) { "This project has edits that need encoding" }
        val src = p.main[0].src!!; val ex = MediaExtractor(); var made: MediaMuxer? = null; var light: ByteArray? = null; val i = MediaCodec.BufferInfo(); var base = 0L; val one = (1e6 / src.fps.coerceAtLeast(1f)).toLong(); var heard = -1L
        try {
            ex.open(ctx, src.uri); val v = ex.track("video/"); val a = if (s.mute || p.main.all { it.muted }) -1 else ex.track("audio/"); val mux = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4); made = mux; mux.setOrientationHint(src.rot); val vf = ex.getTrackFormat(v)
            // Android's reader does not pass on the mastering data of HDR10 files, so it is carried over by hand.
            if (vf.tone() == 2) { light = Mp4Hdr.read(ctx, src.uri); if (!vf.containsKey(MediaFormat.KEY_HDR_STATIC_INFO)) light?.let { vf.setByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO, ByteBuffer.wrap(it)) } }; val tv = addVideo(mux, vf); val ta = if (a >= 0) mux.addTrack(ex.getTrackFormat(a)) else -1; mux.start()
            val b = ByteBuffer.allocateDirect(max(8 * 1024 * 1024, ex.getTrackFormat(v).int(MediaFormat.KEY_MAX_INPUT_SIZE)))
            p.main.forEachIndexed { n, it ->
                val stopAt = if (it.trimIn + it.dur >= src.dur - one) Long.MAX_VALUE else it.trimIn + it.dur /* old Android versions count a few frames late, so the end of the file is no time to stop at */; ex.selectTrack(v); ex.seekTo(it.trimIn, MediaExtractor.SEEK_TO_CLOSEST_SYNC); if (ex.sampleTime < 0 || ex.sampleTime > it.trimIn + it.dur / 2) ex.seekTo(it.trimIn, MediaExtractor.SEEK_TO_PREVIOUS_SYNC); val s0 = ex.sampleTime.coerceAtLeast(0); var top = 0L
                // Frames come in decoding order. Ones from before the key frame cannot be decoded after a cut, and past the end every later one may depend on a frame that is left out.
                while (!stop()) { val k = ex.readSampleData(b, 0); if (k < 0) break; val t = ex.sampleTime; if (t >= stopAt) break; if (t >= s0) { i.set(0, k, base + t - s0, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0); mux.writeSampleData(tv, b, i); top = max(top, t - s0) }; ex.advance(); progress(.8f * (base + top) / p.dur.coerceAtLeast(1)) }
                ex.unselectTrack(v)
                if (a >= 0 && !it.muted) { ex.selectTrack(a); ex.seekTo(s0, MediaExtractor.SEEK_TO_CLOSEST_SYNC); while (!stop()) { val k = ex.readSampleData(b, 0); if (k < 0) break; val t = ex.sampleTime - s0; if (t >= top + one) break; if (t >= 0 && base + t > heard) { heard = base + t; i.set(0, k, heard, MediaCodec.BUFFER_FLAG_KEY_FRAME); mux.writeSampleData(ta, b, i) }; ex.advance() }; ex.unselectTrack(a) }
                base += top + one; progress((n + 1f) / p.main.size)
            }
            mux.stop(); mux.release(); made = null; light?.let { if (!Mp4Hdr.write(out, it)) Log.w(TAG, "the mastering data could not be stored in the file") }
        } finally { runCatching { made?.release() }; ex.release() }
    }
    /** Before Android 13 the MP4 writer has no Dolby Vision. Its base layer is ordinary HEVC or H.264 and the extra data stays inside the stream, so the copy then plays as the HLG or HDR10 video it also is. */
    private fun addVideo(m: MediaMuxer, f: MediaFormat): Int = try { m.addTrack(f) } catch (e: Exception) {
        val d = f.dolby(); if (d == null || d.first !in 8..9 || Build.VERSION.SDK_INT < 29) throw e; Log.w(TAG, "saving the base layer of a Dolby Vision file", e)
        f.setString(MediaFormat.KEY_MIME, if (d.first == 9) MediaFormat.MIMETYPE_VIDEO_AVC else MediaFormat.MIMETYPE_VIDEO_HEVC); for (k in listOf(MediaFormat.KEY_PROFILE, MediaFormat.KEY_LEVEL, "csd-2")) f.removeKey(k); m.addTrack(f)
    }

    companion object {
        private const val TAG = "VidKiln"; private const val IN_FLIGHT = 10
        /** True when the output would be an untouched cut of one file, so frames can be copied bit for bit. */
        fun canCopy(p: Project): Boolean {
            val s = p.main.firstOrNull()?.src ?: return false; if (s.alpha.isNotEmpty() || p.layers.any { !it.hidden } || p.audio.any { !it.muted }) return false; val st = p.set; if (st.vIn + st.vOut + st.aIn + st.aOut > 0 || st.transparent || !st.autoVolume && st.master != 1f) return false
            if (s.dw <= 0 || kotlin.math.abs(s.dw.toFloat() / s.dh - p.aspect) > .01f) return false
            return p.main.all { i -> i.kind == Kind.VIDEO && i.src?.uri == s.uri && i.speed == 1f && i.curve.isEmpty() && i.trans == null && !i.hidden && i.fx.isEmpty() && i.lut == null && i.graphic == null && i.keys.isEmpty() && i.animIn == null && i.animOut == null && i.animLoop == null && i.keyColor == null && i.mask.shape == "none" && i.mask.ai.isEmpty() && i.stab == null && i.eq.isEmpty() && i.reverb.isEmpty() && i.voice.isEmpty() && i.spatial.isEmpty() && i.props.all { (k, v) -> v == com.riyadm.vidkiln.model.Params.def(k) } }
        }
    }
}

/** Animated WebP container around frames compressed by the platform, with full alpha. */
class WebpWriter(f: File, private val w: Int, private val h: Int, private val quality: Int = 82) {
    private val r = RandomAccessFile(f, "rw").apply { setLength(0) }; private val bo = java.io.ByteArrayOutputStream()
    private fun u32(v: Int) = r.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte()))
private fun u24(v: Int) = r.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte()))
    init { r.writeBytes("RIFF"); u32(0); r.writeBytes("WEBPVP8X"); u32(10); r.write(0x12); u24(0); u24(w - 1); u24(h - 1); r.writeBytes("ANIM"); u32(6); u32(0); r.write(0); r.write(0) }
    @Suppress("DEPRECATION") fun add(b: Bitmap, ms: Int) {
        bo.reset(); b.compress(if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP, quality, bo); val d = bo.toByteArray(); val parts = ArrayList<IntArray>(); var i = 12
        while (i + 8 <= d.size) { val id = String(d, i, 4, Charsets.US_ASCII); val n = (d[i + 4].toInt() and 255) or (d[i + 5].toInt() and 255 shl 8) or (d[i + 6].toInt() and 255 shl 16) or (d[i + 7].toInt() and 255 shl 24); val full = 8 + n + (n and 1); if (id == "ALPH" || id == "VP8 " || id == "VP8L") parts += intArrayOf(i, min(full, d.size - i)); i += full }
        r.writeBytes("ANMF"); u32(16 + parts.sumOf { it[1] }); u24(0); u24(0); u24(w - 1); u24(h - 1); u24(ms); r.write(2); parts.forEach { r.write(d, it[0], it[1]) }
    }
    fun finish() { val n = r.length(); r.seek(4); u32((n - 8).toInt()) }
    fun close() = r.close()
}
