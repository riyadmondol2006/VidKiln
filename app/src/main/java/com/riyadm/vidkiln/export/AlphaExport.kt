package com.riyadm.vidkiln.export

import android.content.Context
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.opengl.GLES30
import android.util.Log
import com.riyadm.vidkiln.engine.audio.Mixer
import com.riyadm.vidkiln.engine.audio.RATE
import com.riyadm.vidkiln.engine.audio.frames
import com.riyadm.vidkiln.engine.audio.micros
import com.riyadm.vidkiln.engine.gl.Egl
import com.riyadm.vidkiln.engine.gl.Fbo
import com.riyadm.vidkiln.engine.gl.Gl
import com.riyadm.vidkiln.engine.gl.Renderer
import com.riyadm.vidkiln.engine.gl.Shaders
import com.riyadm.vidkiln.engine.media.Vpx
import com.riyadm.vidkiln.model.Kind
import com.riyadm.vidkiln.model.Project
import com.riyadm.vidkiln.model.SEC
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Exports a see-through WebM: VP9 (or VP8) colour, a second stream of the same kind for the alpha, and Opus sound.
 * Both encoders get plain bytes instead of a surface. A surface would squeeze alpha into video levels, so clear would no longer be clear,
 * and it may drop pictures, which would push colour and alpha apart.
 */
class AlphaExport(private val ctx: Context, private val p: Project, private val s: ExportSpec, private val out: File, private val progress: (Float) -> Unit, private val stopped: () -> Boolean) {
    /** Optional last step on each finished frame. */
    var post: ((Renderer, Fbo) -> Fbo)? = null
    @Volatile var frames = 0; private set
    /** Pictures an encoder left out and that were repeated instead. */
    var lost = 0; private set
    private val from = s.from.coerceIn(0, p.dur); private val span = s.span(p).coerceAtLeast(1); private val count = max(1, (span * s.fps / 1e6).roundToLong().toInt())
    @Volatile private var fault: Throwable? = null; private val videoAt = AtomicLong(0); @Volatile private var fed = 0; @Volatile private var ending = false
    private fun stop() = stopped() || fault != null
    private fun at(i: Int) = from + (i * 1e6 / s.fps).toLong()
    private fun us(i: Int) = (i * 1e6 / s.fps).roundToLong()
    private fun guard(f: () -> Unit) { try { f() } catch (t: Throwable) { if (fault == null && !stopped()) { Log.e(TAG, "alpha export", t); fault = t } } }

    // ---- encoders ----
    private class Duo(val codecs: List<MediaCodec>, val kind: String, val id: String, val w: Int, val h: Int) { fun release() = codecs.forEach { c -> runCatching { c.stop() }; runCatching { c.release() } } }
    private fun format(mime: String, i: MediaCodecInfo, w: Int, h: Int, alpha: Boolean, plain: Boolean): MediaFormat {
        val cap = i.getCapabilitiesForType(mime); val f = MediaFormat.createVideoFormat(mime, w, h); val rate = s.mbps * 1e6f
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible); f.setInteger(MediaFormat.KEY_FRAME_RATE, s.fps); f.setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, s.keySec)
        // Alpha has no colour and is mostly flat, so this much is far more than it needs. A fringe in it shows at once on any background.
        f.setInteger(MediaFormat.KEY_BIT_RATE, cap.videoCapabilities!!.bitrateRange.clamp((if (alpha) max(rate * .6f, w * h * s.fps * .06f) else rate).toInt())); if (plain) return f
        if (cap.encoderCapabilities!!.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)) f.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR); f.setInteger(MediaFormat.KEY_PRIORITY, 1)
        if (!alpha) { f.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709); f.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED); f.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO) }
        return f
    }
    /** Two running encoders of the same make, so that their key pictures fall together. */
    private fun encoders(w: Int, h: Int): Duo {
        var last: Exception? = null
        for ((mime, kind, id) in if (oldPhone) KINDS.drop(1) else KINDS) for (i in list(mime, w.toLong() * h > 1920L * 1200)) for ((x, y) in listOf(w to h, (w + 8) / 16 * 16 to (h + 8) / 16 * 16).distinct()) for (plain in listOf(false, true)) {
            val l = ArrayList<MediaCodec>()
            try { for (alpha in listOf(false, true)) { val c = MediaCodec.createByCodecName(i.name); l += c; c.configure(format(mime, i, x, y, alpha, plain), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); c.start() }; Log.i(TAG, "alpha export with ${i.name} $x x $y"); return Duo(l, kind, id, x, y) }
            catch (e: Exception) { last = e; Log.w(TAG, "encoder ${i.name} $x x $y plain=$plain: ${e.message}"); l.forEach { c -> runCatching { c.release() } } }
        }
        throw IllegalStateException("No encoder on this phone can write a transparent video at $w x $h", last)
    }

    fun run() {
        val e = s.size(p).let { (a, b) -> encoders(a, b) }; val w = e.w; val h = e.h; val sound = !s.mute && p.all.any { !it.muted && (it.src?.audio == true || it.kind == Kind.GROUP) }
        val mux = try { WebmMuxer(out, e.id, w, h, s.fps, true, sound) } catch (t: Throwable) { e.release(); throw t }; val threads = ArrayList<Thread>(); var egl: Egl? = null; var rd: Renderer? = null; var pack: Pack? = null; var good = false
        val drain = Thread({ guard { collect(e, mux) } }, "vk-drain").also { it.start(); threads += it }
        if (sound) Thread({ guard { sound(mux) { t -> while (t > videoAt.get() + 2 * SEC && drain.isAlive && !stop()) Thread.sleep(4) } } }, "vk-aenc").also { it.start(); threads += it }
        try {
            egl = Egl(); egl.current(); rd = Renderer(ctx, false, 8); rd.pool.half = s.fine && rd.floatOk && w.toLong() * h <= 2600L * 1500; val k = Pack(rd, w, h).also { pack = it }; val chroma = arrayOfNulls<Boolean>(2)
            // One picture is read back while the next is drawn.
            fun send(i: Int) = k.take(i) { y, a, uv -> if (feed(e.codecs[0], y, uv, k.row, w, h, us(i), chroma)) { feed(e.codecs[1], a, null, k.row, w, h, us(i), chroma); fed = i + 1 } }
            for (i in 0 until count) { if (stop()) break; var f = rd.render(p, min(at(i), p.dur - 1), w, h, true); post?.let { q -> f = q(rd, f) }; k.put(i, f); rd.pool.put(f); if (i > 0) send(i - 1); frames = i + 1; if (i % 4 == 0) progress(i.toFloat() / count * .99f) }
            if (!stop()) send(count - 1)
            if (!stop()) { e.codecs.forEach { c -> end(c, us(count)) }; ending = true; threads.forEach { it.join() } }; good = !stop()
        } catch (t: Throwable) { if (fault == null) fault = t } finally {
            if (!good && fault == null && !stopped()) fault = IllegalStateException("Export stopped early")
            threads.forEach { it.join(3000) }; runCatching { pack?.release() }; runCatching { rd?.release() }; runCatching { egl?.release() }; e.release()
            try { if (good) mux.finish(us(count)) } catch (x: Exception) { fault = x } finally { mux.close() }
        }
        if (lost > 0) Log.w(TAG, "alpha encoder skipped $lost pictures"); fault?.let { throw it }
    }

    // ---- pictures into the encoders ----
    private fun slot(c: MediaCodec): Int { var n = 0; while (!stop()) { val k = c.dequeueInputBuffer(10_000); if (k >= 0) return k; check(++n < 1500) { "The encoder stopped responding" } }; return -1 }
    private fun end(c: MediaCodec, t: Long) { val k = slot(c); if (k >= 0) c.queueInputBuffer(k, 0, 0, t, MediaCodec.BUFFER_FLAG_END_OF_STREAM) }
    /** [uv] holds U and V in turn, or is null for a picture without colour. [chroma] remembers how this phone stores them. */
    private fun feed(c: MediaCodec, y: ByteBuffer, uv: ByteBuffer?, row: Int, w: Int, h: Int, t: Long, chroma: Array<Boolean?>): Boolean {
        val k = slot(c); if (k < 0) return false; val m = checkNotNull(c.getInputImage(k)) { "This encoder does not accept plain pictures" }; val pl = m.planes
        val o = pl[0].buffer; for (i in 0 until h) { y.limit(i * row + w); y.position(i * row); o.position(i * pl[0].rowStride); if (pl[0].pixelStride == 1) o.put(y) else for (x in 0 until w) o.put(i * pl[0].rowStride + x * pl[0].pixelStride, y.get()) }; y.clear()
        if (uv == null) for (q in 1..2) { val b = pl[q].buffer; if (grey.size < b.remaining()) grey = ByteArray(b.remaining()) { -128 }; b.put(grey, 0, b.remaining()) } else colours(pl, uv, row, w, h, chroma)
        c.queueInputBuffer(k, 0, w * h * 3 / 2, t, 0); return true
    }
    private var grey = ByteArray(0); private var line = ByteArray(0); private var us = ByteArray(0); private var vs = ByteArray(0)
    private fun colours(pl: Array<Image.Plane>, uv: ByteBuffer, row: Int, w: Int, h: Int, chroma: Array<Boolean?>) {
        val n = w / 2; if (line.size != row) { line = ByteArray(row); us = ByteArray(n); vs = ByteArray(n) }; val u = pl[1].buffer; val v = pl[2].buffer; val su = pl[1].rowStride; val sv = pl[2].rowStride; val step = pl[1].pixelStride
        // Interleaved planes are two views of the same memory, one byte apart. Writing to one and looking at the other tells which comes first.
        fun same(a: ByteBuffer, b: ByteBuffer): Boolean { a.put(1, 7); if (b.get(0).toInt() != 7) return false; a.put(1, 9); return b.get(0).toInt() == 9 }
        if (chroma[0] == null) { chroma[0] = step == 2 && su == sv && n > 1 && same(u, v); chroma[1] = step == 2 && su == sv && n > 1 && chroma[0] == false && same(v, u) }; val nv12 = chroma[0] == true; val nv21 = chroma[1] == true
        for (i in 0 until h / 2) {
            uv.position(i * row); uv.get(line, 0, row)
            if (nv12) { u.position(i * su); u.put(line, 0, 2 * n - 1); v.put(i * sv + 2 * n - 2, line[2 * n - 1]) }
            else { for (x in 0 until n) { us[x] = line[2 * x]; vs[x] = line[2 * x + 1] }
                if (nv21) { for (x in 0 until n) { line[2 * x] = vs[x]; line[2 * x + 1] = us[x] }; v.position(i * sv); v.put(line, 0, 2 * n - 1); u.put(i * su + 2 * n - 2, line[2 * n - 1]) }
                else if (step == 1 && pl[2].pixelStride == 1) { u.position(i * su); u.put(us, 0, n); v.position(i * sv); v.put(vs, 0, n) }
                else for (x in 0 until n) { u.put(i * su + x * step, us[x]); v.put(i * sv + x * pl[2].pixelStride, vs[x]) } }
        }; uv.clear()
    }

    // ---- packets out of the encoders ----
    private class Pic(val i: Int, val data: ByteArray)
    private fun collect(e: Duo, mux: WebmMuxer) {
        val info = MediaCodec.BufferInfo(); val q = List(2) { ArrayDeque<Pic>() }; val last = arrayOfNulls<ByteArray>(2); val ends = BooleanArray(2); val got = IntArray(2); var quiet = 0
        while (!stop() && !(ends[0] && ends[1])) {
            var any = false
            for (k in 0..1) while (!ends[k]) {
                val c = e.codecs[k]; val o = c.dequeueOutputBuffer(info, if (any) 0 else 5000); if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue; if (o < 0) break; any = true
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) { val b = c.getOutputBuffer(o)!!; b.position(info.offset); val d = ByteArray(info.size); b.get(d); q[k] += Pic((info.presentationTimeUs * s.fps / 1e6).roundToInt(), d); got[k]++ }
                c.releaseOutputBuffer(o, false); if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ends[k] = true
            }
            if (any) quiet = 0 else if (got.any { it < fed } || ending) { if (++quiet > 1500) error("The encoder stopped responding"); if (ending && quiet > 100 && got.all { it >= fed }) ends.fill(true) } else quiet = 0  // some never send the end marker
            // A block needs the colour and the alpha of the same moment. If an encoder skipped one, its last picture is shown again.
            while (true) {
                val c = q[0].firstOrNull(); val a = q[1].firstOrNull(); if (c == null && !ends[0] || a == null && !ends[1] || c == null && a == null) break; val n = min(c?.i ?: Int.MAX_VALUE, a?.i ?: Int.MAX_VALUE)
                val x = if (c?.i == n) q[0].removeFirst().data.also { last[0] = it } else again(e, last[0]); val y = if (a?.i == n) q[1].removeFirst().data.also { last[1] = it } else again(e, last[1])
                mux.picture(us(n), key(e, x) && y != null && key(e, y), checkNotNull(x) { "The encoder skipped a picture" }, y); videoAt.set(us(n))
            }
        }
        if (!stop()) { check(got[0] > 0 && got[1] > 0) { "The encoder produced no video" }; mux.endPictures(); videoAt.set(Long.MAX_VALUE / 2) }
    }
    private fun key(e: Duo, d: ByteArray?) = d != null && Vpx.key(e.kind, d.size) { d[it].toInt() and 255 }
    private fun again(e: Duo, d: ByteArray?): ByteArray? { lost++; return if (e.kind == "vp9") d?.let { Vpx.repeat(it) } else null }

    // ---- sound ----
    private fun sound(mux: WebmMuxer, pace: (Long) -> Unit) {
        val opus = hasOpus && !oldPhone; val mime = if (opus) MediaFormat.MIMETYPE_AUDIO_OPUS else MediaFormat.MIMETYPE_AUDIO_FLAC; val total = frames(span); val start = frames(from); val block = if (opus) 960 else 1152
        val c = MediaCodec.createEncoderByType(mime); val mix = Mixer(ctx); val i = MediaCodec.BufferInfo(); val b = FloatArray(block * 2); var n = 0L; var end = false; var made: WebmMuxer.Sound? = null; var at = 0L; var setup: ByteArray? = null; var quiet = 0
        fun bytes(b: ByteBuffer?): ByteArray? = b?.duplicate()?.let { q -> q.rewind(); ByteArray(q.remaining()).also { q.get(it) } }
        fun begin(f: MediaFormat?, d: ByteArray?) { if (made != null) return; val z = f?.getByteBuffer("csd-0").let { bytes(it) } ?: setup ?: d; made = (if (opus) SoundPackets.opusSetup(z, bytes(f?.getByteBuffer("csd-1")), bytes(f?.getByteBuffer("csd-2")), 2) else WebmMuxer.Sound("A_FLAC", z?.let { x -> SoundPackets.flacHead(x).let { k -> if (k > 0) x.copyOf(k) else null } } ?: SoundPackets.flacSetup(RATE, 2), RATE, 2)).also { mux.track(it) } }
        try {
            c.configure(MediaFormat.createAudioFormat(mime, RATE, 2).apply { setInteger(MediaFormat.KEY_BIT_RATE, s.audioKbps.coerceIn(64, 320) * 1000); setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384); if (!opus) setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, 5) }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); c.start()
            // Opus swallows a short run-in, so silence follows the last sample until everything real has come out.
            val whole = if (opus) (total + 2 * block - 1) / block * block + block else total
            while (!stop()) {
                if (!end) { val k = c.dequeueInputBuffer(2000); if (k >= 0) { if (n >= whole) { c.queueInputBuffer(k, 0, 0, micros(n), MediaCodec.BUFFER_FLAG_END_OF_STREAM); end = true } else {
                    val z = min(block.toLong(), whole - n).toInt(); val real = min(z.toLong(), total - n).coerceAtLeast(0).toInt(); b.fill(0f); pace(micros(n)); if (real > 0) mix.render(p, start + n, b, real); if (real < z) b.fill(0f, real * 2, z * 2)
                    val q = c.getInputBuffer(k)!!; q.clear(); q.order(ByteOrder.nativeOrder()); val sb = q.asShortBuffer(); for (x in 0 until z * 2) sb.put((b[x].coerceIn(-1f, 1f) * 32767).toInt().toShort()); c.queueInputBuffer(k, 0, z * 4, micros(n), 0); n += z } } }
                var o = c.dequeueOutputBuffer(i, if (end) 5000 else 0); if (end && o < 0 && ++quiet > 600) { mux.endSound(); return }  // some never send the end marker
                while (o >= 0 || o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (o < 0) { val f = c.outputFormat; if (f.containsKey("csd-0")) begin(f, null) } else {
                        val d = ByteArray(i.size); c.getOutputBuffer(o)!!.let { q -> q.position(i.offset); q.get(d) }; c.releaseOutputBuffer(o, false)
                        if (d.isNotEmpty() && i.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) { setup = d; begin(null, null) } else if (d.isNotEmpty()) {
                            begin(null, if (opus) null else d); val last = total + if (opus) made!!.delayNs * RATE / 1_000_000_000 else 0
                            // Times are counted, not taken from the encoder: they have to be exact to the sample.
                            fun add(x: ByteArray, k: Int) { if (at < last) mux.sound(micros(at), x, if (opus && at + k > last) (at + k - last) * 1_000_000_000 / RATE else 0); at += k }
                            if (opus) add(d, SoundPackets.opus(d)) else SoundPackets.flac(d, SoundPackets.flacHead(d)).forEach { f -> add(d.copyOfRange(f[0], f[0] + f[1]), f[2]) }
                        }
                        if (i.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { mux.endSound(); return }
                    }
                    o = c.dequeueOutputBuffer(i, 0)
                }
            }
        } finally { mix.release(); runCatching { c.stop() }; c.release() }
    }

    // ---- drawing ----
    /** Turns finished frames into the bytes the encoders want. Reading back runs in the background for one picture. */
    private class Pack(private val r: Renderer, private val w: Int, private val h: Int) {
        val row = (w + 7) / 8 * 8; private val bytes = row * h * 5 / 2; private val soft = r.pool.half; private val mip = Fbo(w, h, soft); private val flat = Fbo(w, h, soft); private val full = Fbo(row / 4, h, false); private val small = Fbo(row / 4, h / 2, false); private val pbo = IntArray(2)
        private val levels = (32 - Integer.numberOfLeadingZeros(max(w, h))).toFloat() - 1
        init {
            GLES30.glGenBuffers(2, pbo, 0); for (b in pbo) { GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, b); GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, bytes, null, GLES30.GL_STREAM_READ) }; GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        }
        fun put(i: Int, f: Fbo) {
            GLES30.glDisable(GLES30.GL_BLEND); mip.bind(); r.prog("copy") { Shaders.COPY }.use().f("alpha", 1f).tex("tex", 0, f.tex); Gl.draw()
            GLES30.glActiveTexture(Gl.SPARE); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, mip.tex); GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D); GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            flat.bind(); r.prog("alpha:bleed") { BLEED }.use().tex("tex", 0, mip.tex).f("top", levels); Gl.draw(); GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbo[i % 2]); var at = 0
            for ((n, t) in listOf(full, full, small).withIndex()) { t.bind(); r.prog("alpha:pack") { PACK }.use().tex("tex", 0, flat.tex).i("part", n).f("size", w.toFloat(), h.toFloat()).f("seed", (i % 61).toFloat()).f("dith", if (soft) 1f else 0f); Gl.draw(); GLES30.glReadPixels(0, 0, t.w, t.h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, at); at += row * t.h }
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0); GLES30.glFlush()
        }
        /** Hands out brightness, alpha and colour of frame [i], [row] bytes to a line. */
        fun take(i: Int, use: (ByteBuffer, ByteBuffer, ByteBuffer) -> Unit) {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbo[i % 2]); val m = checkNotNull(GLES30.glMapBufferRange(GLES30.GL_PIXEL_PACK_BUFFER, 0, bytes, GLES30.GL_MAP_READ_BIT) as? ByteBuffer) { "The picture could not be read back" }
            fun part(a: Int, n: Int): ByteBuffer { m.limit(a + n); m.position(a); return m.slice() }
            try { m.clear(); val y = part(0, row * h); m.clear(); val a = part(row * h, row * h); m.clear(); use(y, a, part(row * h * 2, row * h / 2)) } finally { GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER); GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0) }
        }
        fun release() { GLES30.glDeleteBuffers(2, pbo, 0); listOf(mip, flat, full, small).forEach { it.delete() } }
    }

    companion object {
        private const val TAG = "VidKiln"
        /** Tests switch this on to take the path of a phone without VP9 and Opus encoders. */
        var oldPhone = false
        private val KINDS = listOf(Triple(MediaFormat.MIMETYPE_VIDEO_VP9, "vp9", "V_VP9"), Triple(MediaFormat.MIMETYPE_VIDEO_VP8, "vp8", "V_VP8"))
        private val infos by lazy { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder } }
        /** The software encoder keeps edges cleaner and always takes plain pictures; it only becomes too slow above full HD. */
        private fun list(mime: String, big: Boolean = false) = infos.filter { i -> i.supportedTypes.any { it.equals(mime, true) } }.sortedBy { if (Encoders.hw(it) == big) 0 else 1 }
        private val hasOpus by lazy { list(MediaFormat.MIMETYPE_AUDIO_OPUS).isNotEmpty() }
        /** What to tell people whose Android cannot write Opus (before Android 10), or null. */
        val soundNote: String? get() = if (hasOpus) null else "This Android version has no Opus encoder, so the sound is stored as lossless FLAC. Chrome, VLC and most editors play it, but strict WebM players stay silent."
        fun available() = KINDS.any { list(it.first).isNotEmpty() }
        /** Largest short side this phone can write for a project. */
        fun best(p: Project): Int = ExportSpec.sizes.lastOrNull { k -> val (w, h) = ExportSpec(short = k).size(p); KINDS.any { (m, _, _) -> list(m).any { i -> runCatching { i.getCapabilitiesForType(m).videoCapabilities!!.isSizeSupported(w, h) }.getOrDefault(false) } } } ?: 720

        /** Straight colour. Where nothing is visible it takes over the colour of the nearest visible part, so no dark rim appears when a player blends or shrinks the picture. */
        const val BLEED = Shaders.HEAD + """uniform sampler2D tex; uniform float top;
void main(){ vec4 s=textureLod(tex,uv,0.0); vec3 own=s.a>0.0?s.rgb/s.a:vec3(0.0); float k=smoothstep(0.0,0.08,s.a);
  if(k<1.0){ vec4 b=vec4(0.0); for(float l=1.0;l<=top&&b.a<0.98;l+=1.0) b+=textureLod(tex,uv,l)*(1.0-b.a); own=mix(b.a>0.002?b.rgb/b.a:vec3(0.0),own,k); }
  o=vec4(clamp(own,0.0,1.0),s.a); }"""
        /** Four bytes to a pixel. part 0: brightness, 1: alpha in full range, 2: U and V in turn, placed between lines like in every video. BT.709, video levels. */
        const val PACK = Shaders.HEAD + """uniform sampler2D tex; uniform int part; uniform vec2 size; uniform float seed, dith;
float rnd(vec2 p){ p=fract(p*vec2(123.34,456.21)); p+=dot(p,p+45.32); return fract(p.x*p.y); }
vec4 px(float x, float y){ return texelFetch(tex,ivec2(min(vec2(x,y),size-1.0)),0); }
void main(){ vec2 q=floor(gl_FragCoord.xy); vec4 v=vec4(0.0);
  if(part<2) for(int i=0;i<4;i++){ vec4 c=px(q.x*4.0+float(i),q.y); v[i]=part==1?c.a:(16.0+219.0*dot(c.rgb,vec3(0.2126,0.7152,0.0722))+(rnd(vec2(q.x*4.0+float(i),q.y)+seed)-0.5)*dith)/255.0; }
  else for(int i=0;i<2;i++){ float x=q.x*4.0+float(i)*2.0; vec2 p=vec2(min(x,size.x-2.0),q.y*2.0+1.0); vec3 c=0.5*(texture(tex,p/size).rgb+texture(tex,(p+vec2(1.0,0.0))/size).rgb);
    float y=dot(c,vec3(0.2126,0.7152,0.0722)); v[i*2]=(128.0+224.0*(c.b-y)/1.8556)/255.0; v[i*2+1]=(128.0+224.0*(c.r-y)/1.5748)/255.0; }
  o=v; }"""
    }
}
