package com.riyadm.vidkiln.engine.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import com.riyadm.vidkiln.engine.Native
import com.riyadm.vidkiln.engine.media.int
import com.riyadm.vidkiln.engine.media.open
import com.riyadm.vidkiln.engine.media.track
import com.riyadm.vidkiln.model.Item
import com.riyadm.vidkiln.model.Kind
import com.riyadm.vidkiln.model.Project
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

const val RATE = 48000
/** To the nearest sample: file lengths come in whole microseconds, cut off, and would lose one otherwise. */
fun frames(us: Long): Long = (us * RATE + 500_000) / 1_000_000
fun micros(fr: Long): Long = fr * 1_000_000 / RATE

/** Sequential stereo 48 kHz float source. */
interface Pcm { fun seek(us: Long); fun read(out: FloatArray, off: Int, n: Int): Int; fun close() }

/** Band-limited resampling to 48 kHz: a windowed sinc in small steps, mixed between neighbouring steps. */
internal class Sinc private constructor(rate: Int) {
    /** Source frames needed on each side. */
    val half = (16 * max(1.0, rate / RATE.toDouble())).let { kotlin.math.ceil(it).toInt() }.coerceAtMost(64); private val w = half * 2; private val t = FloatArray((STEPS + 1) * w)
    init {
        val c = .97 * min(1.0, RATE / rate.toDouble()); fun bessel(z: Double): Double { var s = 1.0; var q = 1.0; var k = 1; while (q > 1e-10 * s) { q *= (z / 2 / k) * (z / 2 / k); s += q; k++ }; return s }
        for (p in 0..STEPS) { val g = DoubleArray(w) { k -> val d = k - half + 1 - p / STEPS.toDouble(); val u = d / half; val z = Math.PI * d * c; if (abs(u) >= 1) 0.0 else bessel(8 * sqrt(1 - u * u)) * if (abs(z) < 1e-9) 1.0 else kotlin.math.sin(z) / z }; val sum = g.sum(); for (k in 0 until w) t[p * w + k] = (g[k] / sum).toFloat() }
    }
    /** One stereo frame at fractional position [pos] of [b], which holds [len] frames. Frames outside count as silence. */
    fun at(b: FloatArray, len: Int, pos: Double, out: FloatArray, o: Int) {
        val a = pos.toInt(); val f = (pos - a) * STEPS; val p = f.toInt(); val m = (f - p).toFloat(); val t0 = p * w; var l = 0f; var r = 0f; var s = (a - half + 1 + max(0, half - 1 - a)) * 2
        for (k in max(0, half - 1 - a) until min(w, len - a + half - 1)) { val g = t[t0 + k] + (t[t0 + w + k] - t[t0 + k]) * m; l += b[s] * g; r += b[s + 1] * g; s += 2 }
        out[o] = l; out[o + 1] = r
    }
    companion object { private const val STEPS = 256; private val made = java.util.concurrent.ConcurrentHashMap<Int, Sinc>(); fun of(rate: Int): Sinc = made.getOrPut(rate) { Sinc(rate) } }
}

/** Streams any audio track through the platform decoder, resampled and downmixed. */
class AudioReader(ctx: Context, uri: String) : Pcm {
    private val ex = MediaExtractor(); private lateinit var codec: MediaCodec; private var rate = RATE; private var ch = 2; private var enc = AudioFormat.ENCODING_PCM_16BIT; private var sinc: Sinc? = null
    private var inEos = false; private var outEos = false; private var fed = false; private val info = MediaCodec.BufferInfo()
    /** Source time in microseconds of the next frame, true until the first one after a seek has been lined up, and 48 kHz frames of silence owed for sound that starts late or has a hole. */
    private var due = 0.0; private var sync = true; private var hush = 0L
    private var buf = FloatArray(16384); private var len = 0; private var pos = 0.0  // decoded stereo frames waiting, fractional read position
    init {
        try {
            ex.open(ctx, uri); val t = ex.track("audio/"); require(t >= 0) { "No audio track" }; ex.selectTrack(t); val f = ex.getTrackFormat(t); layout(f)
            codec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!); codec.configure(f, null, null, 0); codec.start()
        } catch (e: Exception) { close(); throw e }
    }
    private fun layout(f: MediaFormat) { rate = f.int(MediaFormat.KEY_SAMPLE_RATE, rate).coerceIn(4000, 768_000); ch = f.int(MediaFormat.KEY_CHANNEL_COUNT, ch).coerceAtLeast(1); enc = f.int(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT); sinc = if (rate == RATE) null else Sinc.of(rate) }
    /** Decoding starts a little early, because the first frames after a seek come out faded or incomplete; [fill] drops them. */
    override fun seek(us: Long) { if (fed) codec.flush(); fed = false; ex.seekTo((us - 100_000).coerceAtLeast(0), MediaExtractor.SEEK_TO_PREVIOUS_SYNC); inEos = false; outEos = false; len = 0; pos = 0.0; due = us.toDouble(); sync = true; hush = 0 }
    private fun fill(): Boolean {
        if (outEos) return false
        var idle = 0; while (idle++ < 400) {
            if (!inEos) { val i = codec.dequeueInputBuffer(0); if (i >= 0) { idle = 0; fed = true; val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0); if (n < 0) { inEos = true; codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM) } else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() } } }
            when (val o = codec.dequeueOutputBuffer(info, 5000)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> layout(codec.outputFormat)
                else -> if (o >= 0) {
                    idle = 0; val b = codec.getOutputBuffer(o)!!; b.position(info.offset); b.limit(info.offset + info.size); b.order(java.nio.ByteOrder.nativeOrder()); val c = ch; val bytes = when (enc) { AudioFormat.ENCODING_PCM_8BIT -> 1; PCM24 -> 3; AudioFormat.ENCODING_PCM_FLOAT, PCM32 -> 4; else -> 2 }; var n = info.size / bytes / c; var from = 0
                    if (n > 0) {
                        val gap = info.presentationTimeUs - due; if (sync && gap < 0) from = min((-gap * rate / 1e6).toLong(), n.toLong()).toInt() else if (gap > GAP) { hush += (gap * RATE / 1e6).toLong(); due += gap }
                        n -= from; if (n > 0) { sync = false; due += n * 1e6 / rate }
                    }
                    compact(n); val at = info.offset + from * c * bytes
                    if (n > 0) when (enc) {
                        AudioFormat.ENCODING_PCM_FLOAT -> { val s = b.asFloatBuffer(); for (k in from until from + n) mixDown(c) { val x = s.get(k * c + it); if (x > -16f && x < 16f) x else 0f } }  // a broken sample would upset every filter after it
                        PCM32 -> { val s = b.asIntBuffer(); for (k in from until from + n) mixDown(c) { s.get(k * c + it) / 2147483648f } }
                        PCM24 -> for (k in 0 until n) mixDown(c) { val q = at + (k * c + it) * 3; ((b.get(q).toInt() and 255 shl 8) or (b.get(q + 1).toInt() and 255 shl 16) or (b.get(q + 2).toInt() shl 24)) / 2147483648f }
                        AudioFormat.ENCODING_PCM_8BIT -> for (k in 0 until n) mixDown(c) { ((b.get(at + k * c + it).toInt() and 255) - 128) / 128f }
                        else -> { val s = b.asShortBuffer(); for (k in from until from + n) mixDown(c) { s.get(k * c + it) / 32768f } }
                    }
                    codec.releaseOutputBuffer(o, false); if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { outEos = true; return n > 0 }; if (n > 0) return true
                }
            }
        }
        if (inEos) outEos = true; return false
    }
    private inline fun mixDown(c: Int, s: (Int) -> Float) { val l: Float; val r: Float; if (c == 1) { l = s(0); r = l } else if (c == 2) { l = s(0); r = s(1) } else if (c >= 6) { val m = s(2) * .707f; l = (s(0) + m + s(4) * .5f) * .7f; r = (s(1) + m + s(5) * .5f) * .7f } else { l = s(0); r = s(1) }; buf[len * 2] = l; buf[len * 2 + 1] = r; len++ }
    /** Drops what has been played, except the few frames the resampler still looks back at. */
    private fun compact(add: Int) { val p = (pos.toInt() - (sinc?.half ?: 0)).coerceIn(0, len); if (p > 0) { System.arraycopy(buf, p * 2, buf, 0, (len - p) * 2); len -= p; pos -= p }; if ((len + add) * 2 > buf.size) buf = buf.copyOf(max(buf.size * 2, (len + add) * 2 + 4096)) }
    override fun read(out: FloatArray, off: Int, n: Int): Int {
        var i = 0
        while (i < n) {
            while (pos.toInt() + (sinc?.half ?: 0) >= len) if (!fill()) { if (pos.toInt() >= len) return i else break }
            if (hush > 0) { val z = min(hush, (n - i).toLong()).toInt(); out.fill(0f, (off + i) * 2, (off + i + z) * 2); hush -= z; i += z; continue }
            val o = (off + i) * 2; val q = sinc; if (q == null) { val a = pos.toInt(); out[o] = buf[a * 2]; out[o + 1] = buf[a * 2 + 1] } else q.at(buf, len, pos, out, o)
            pos += rate.toDouble() / RATE; i++
        }
        return n
    }
    override fun close() { runCatching { codec.stop() }; runCatching { codec.release() }; ex.release() }
    companion object {
        private const val PCM24 = 21; private const val PCM32 = 22  // AudioFormat names these from Android 12 on
        /** Differences below this are codec padding, not real gaps. */
        private const val GAP = 120_000.0
        /** Decodes everything in chunks. [each] gets interleaved stereo and the frame count; return false to stop. */
        fun scan(ctx: Context, uri: String, fromUs: Long = 0, toUs: Long = Long.MAX_VALUE, each: (FloatArray, Int) -> Boolean) { val r = AudioReader(ctx, uri); try { if (fromUs > 0) r.seek(fromUs); val b = FloatArray(8192); var left = if (toUs == Long.MAX_VALUE) Long.MAX_VALUE else frames(toUs - fromUs); while (left > 0) { val n = r.read(b, 0, min(4096L, left).toInt()); if (n <= 0 || !each(b, n)) break; left -= n } } finally { r.close() } }
    }
}

/** Mixes a project. Pull-based and sequential; a jump in position restarts the affected clips. */
class Mixer(private val ctx: Context) {
    private inner class Voice(val key: String, val pcm: Pcm) {
        val chain = Native.chainNew(); var stretch = 0L; val cfg = FloatArray(Dsp.COUNT); var cfgFor: Item? = null; var next = FRESH; var srcPos = 0.0; var seen = 0L; var gain = -1f
        var lastPitch = Float.NaN; var lastFormant = Float.NaN
        fun free() { pcm.close(); Native.chainFree(chain); if (stretch != 0L) Native.stretchFree(stretch) }
    }
    private inner class GroupPcm(private var p: Project) : Pcm { private val m = Mixer(ctx); private var at = 0L; private var tmp = FloatArray(0); override fun seek(us: Long) { at = frames(us) }; override fun read(out: FloatArray, off: Int, n: Int): Int { if (at >= frames(p.dur)) return 0; if (tmp.size < n * 2) tmp = FloatArray(n * 2); m.render(p, at, tmp, n, master = false); System.arraycopy(tmp, 0, out, off * 2, n * 2); at += n; return n }; override fun close() = m.release() }

    /** Far from every position, so that a new voice always looks for its place first. */
    private val FRESH = Long.MIN_VALUE / 2
    private val voices = HashMap<String, Voice>(); private val dead = HashMap<String, Long>(); private var tick = 0L
    private var inBuf = FloatArray(0); private var work = FloatArray(0); private var bus = FloatArray(0); private var duckBus = FloatArray(0); private var duckEnv = 0f; private var limit = 1f; private var auto = 1f
    @Volatile var level = 0f

    /** Mixes [n] frames starting at timeline frame [at] into [out]. */
    fun render(p: Project, at: Long, out: FloatArray, n: Int, master: Boolean = true) {
        tick++; if (bus.size < n * 2) { bus = FloatArray(n * 2); duckBus = FloatArray(n * 2) }; bus.fill(0f, 0, n * 2); duckBus.fill(0f, 0, n * 2)
        val t0 = micros(at); val t1 = micros(at + n); var active = 0; var anyDuck: Item? = null; val end = p.dur
        for (it in p.all) {
            if (it.muted || it.hidden && it.kind != Kind.AUDIO || !it.kind.timed || it.kind != Kind.GROUP && it.src?.audio != true && it.speech == null) continue
            val stop = it.end; if (it.start >= t1 || stop <= t0) continue
            active++; if (it.duck) anyDuck = it; voice(p, it, at, n, if (it.duck) duckBus else bus, stop)
        }
        if (anyDuck != null) {
            val d = anyDuck; val lo0 = 10f.pow(d.v("dk.a", t0 - d.start) / 20); val lo1 = 10f.pow(d.v("dk.a", t1 - d.start) / 20); val ka = 1 - kotlin.math.exp(-1f / (d.p("dk.at") * RATE)); val kr = 1 - kotlin.math.exp(-1f / (d.p("dk.re") * RATE))
            for (i in 0 until n) { val e = max(abs(bus[2 * i]), abs(bus[2 * i + 1])); val want = if (e > .012f) 1f else 0f; duckEnv += (want - duckEnv) * if (want > duckEnv) ka * 1.6f else kr; val g = 1 + (lo0 + (lo1 - lo0) * i / n - 1) * duckEnv.coerceIn(0f, 1f); bus[2 * i] += duckBus[2 * i] * g; bus[2 * i + 1] += duckBus[2 * i + 1] * g }
        }
        val s = p.set; val want = if (master && s.autoVolume && active > 1) 1f / sqrt(active.toFloat()).coerceAtMost(2.2f) else 1f; val vol = if (master && !s.autoVolume) s.master else 1f; var peak = 0f
        for (i in 0 until n) {
            auto += (want - auto) * .0004f; var g = auto * vol
            if (master) { val t = micros(at + i); if (s.aIn > 0 && t < s.aIn) g *= t.toFloat() / s.aIn; if (s.aOut > 0 && t > end - s.aOut) g *= ((end - t).toFloat() / s.aOut).coerceIn(0f, 1f) }
            var l = bus[2 * i] * g; var r = bus[2 * i + 1] * g
            if (master) { val e = max(abs(l), abs(r)); if (e * limit > .97f) limit = .97f / e else limit += (1 - limit) * .00005f; l *= limit; r *= limit; peak = max(peak, max(abs(l), abs(r))) }
            out[2 * i] = l; out[2 * i + 1] = r
        }
        level = max(peak, level * .8f)
        if (tick % 50 == 0L) voices.entries.filter { tick - it.value.seen > 100 }.map { it.key }.forEach { voices.remove(it)!!.free() }
    }

    private fun voice(p: Project, it: Item, at: Long, n: Int, to: FloatArray, stop: Long) {
        val uri = it.src?.uri ?: ""; val key = if (it.group != null) "group" else uri; var v = voices[it.id]
        if (v != null && v.key != key) { v.free(); voices.remove(it.id); v = null }
        if (v == null) { dead[it.id]?.let { d -> if (tick - d < 200) return }; v = try { Voice(key, if (it.group != null) GroupPcm(it.group) else AudioReader(ctx, uri)) } catch (e: Exception) { Log.w("VidKiln", "audio $uri: ${e.message}"); dead[it.id] = tick; return }; voices[it.id] = v }
        v.seen = tick; val s = frames(it.start); val from = max(at, s); val to1 = min(at + n, frames(stop)); val cnt = (to1 - from).toInt(); if (cnt <= 0) return
        if (work.size < cnt * 2) work = FloatArray(cnt * 2 + 256)
        val rel = from - s; val pu = Dsp.fill(it, micros(rel), v.cfg); if (pu || v.cfgFor !== it) { v.cfgFor = it; Native.chainConfigure(v.chain, v.cfg) }
        if (abs(v.next - rel) > 2) start(it, v, rel)
        run(it, v, rel, work, cnt); v.next = rel + cnt
        // Gain envelope: volume keys, item fades and the cross-fade under a main-track transition.
        val off = (from - at).toInt(); val tr = p.main.indexOfFirst { m -> m.id == it.id }; val xIn = if (tr > 0) p.main[tr - 1].trans?.dur ?: 0 else 0; val xOut = if (tr >= 0) it.trans?.dur ?: 0 else 0; val fi = (it.p("fi") * 1e6f).toLong(); val fo = (it.p("fo") * 1e6f).toLong(); val len = stop - it.start; val step = 64
        var i = 0; while (i < cnt) {
            val e = min(cnt, i + step); val r = micros(rel + e); var g = it.v("vol", r); if (fi > 0 && r < fi) g *= r.toFloat() / fi; if (fo > 0 && r > len - fo) g *= ((len - r).toFloat() / fo).coerceAtLeast(0f); if (xIn > 0 && r < xIn) g *= sqrt(r.toFloat() / xIn); if (xOut > 0 && r > len - xOut) g *= sqrt(((len - r).toFloat() / xOut).coerceAtLeast(0f))
            val g0 = if (v.gain < 0) g else v.gain; val k = 1f / (e - i); for (j in i until e) { val q = g0 + (g - g0) * (j - i) * k; to[(off + j) * 2] += work[j * 2] * q; to[(off + j) * 2 + 1] += work[j * 2 + 1] * q }; v.gain = g; i = e
        }
    }

    private fun pitch(it: Item, v: Voice, rel: Long): Pair<Float, Float> { val sp = it.speedAt(micros(rel)); return (v.cfg[Dsp.PITCH] + if (it.keepPitch) 0f else 12 * log2(sp)) to v.cfg[Dsp.FORMANT] }
    private fun stretched(it: Item, v: Voice) = it.curve.isNotEmpty() || it.speed != 1f || v.cfg[Dsp.PITCH] != 0f || v.cfg[Dsp.FORMANT] != 0f

    /** Seeks and pre-rolls so filter and stretch latency never shifts sound against picture. */
    private fun start(it: Item, v: Voice, rel: Long) {
        val src = it.srcTime(micros(rel)); v.pcm.seek(wrap(it, src)); v.srcPos = src * (RATE / 1e6); Native.chainReset(v.chain); Native.chainConfigure(v.chain, v.cfg); v.gain = -1f; var pre = Native.chainLatency(v.chain)
        if (stretched(it, v)) { if (v.stretch == 0L) v.stretch = Native.stretchNew(); Native.stretchReset(v.stretch); v.lastPitch = Float.NaN; pre += Native.stretchOutLatency(v.stretch) + (Native.stretchInLatency(v.stretch) / it.speedAt(micros(rel))).toInt() }
        val tmp = FloatArray(2048); var r = rel; while (pre > 0) { val k = min(pre, 1024); run(it, v, r, tmp, k); r += k; pre -= k }
    }
    private fun wrap(it: Item, src: Long): Long { val d = it.src?.dur ?: return src; if (!it.loop || d <= it.trimIn) return src; return it.trimIn + (src - it.trimIn) % (d - it.trimIn) }

    private fun pull(it: Item, v: Voice, b: FloatArray, n: Int) { var got = 0; var tries = 0; while (got < n) { val k = v.pcm.read(b, got, n - got); got += k; if (got < n) { if (it.loop && tries++ < 4) v.pcm.seek(it.trimIn) else { b.fill(0f, got * 2, n * 2); return } } } }

    private fun run(it: Item, v: Voice, rel: Long, out: FloatArray, n: Int) {
        if (!stretched(it, v)) { pull(it, v, out, n); Native.chainRun(v.chain, out, n); return }
        if (v.stretch == 0L) v.stretch = Native.stretchNew()
        var done = 0; val blk = FloatArray(512); while (done < n) {
            val k = min(256, n - done); val a = v.srcPos; val b = a + k * it.speedAt(micros(rel + done)).toDouble(); val need = (b.toLong() - a.toLong()).toInt(); v.srcPos = b
            if (inBuf.size < need * 2 + 2) inBuf = FloatArray(need * 2 + 512); if (need > 0) pull(it, v, inBuf, need)
            val (pt, fm) = pitch(it, v, rel + done); if (pt != v.lastPitch || fm != v.lastFormant) { Native.stretchPitch(v.stretch, pt, fm); v.lastPitch = pt; v.lastFormant = fm }
            Native.stretchRun(v.stretch, inBuf, need, blk, k); System.arraycopy(blk, 0, out, done * 2, k * 2); done += k
        }
        Native.chainRun(v.chain, out, n)
    }
    fun release() { voices.values.forEach { it.free() }; voices.clear() }
}
