package com.riyadm.vidkiln.engine.ai

import android.content.Context
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** A preset voice. Each is an even blend of twelve trained voices, so it is nobody's own. [hz] is the middle of its pitch range. */
class AiVoice(val id: String, val label: String, val hz: Float)

/** The networks behind the AI voice: one hears what is said, one hears the melody, one speaks it again. Frames are 10 ms. */
class VoiceNet(c: Context, voice: String) {
    private val content = model(c, "voice_content.tflite"); private val pitch = model(c, "voice_pitch.tflite"); private val synth = model(c, "voice_synth.tflite")
    private val wav = floats(T * 160); private val a = floats(T * 192); private val b = floats(T * 256); private val phone = floats(T * PHONE); private val prob = floats(T * BINS); private val note = ByteBuffer.allocateDirect(T * 4).order(ByteOrder.nativeOrder()); private val extra = floats(T * 4); private val ir = floats(T * 512); private val ap = floats(T * 240); private val pf = floats(T * 512); private val who = floats(256); private val keys = floats(384 * 128)
    /** Shape of one vocal pulse, trained with the network. */
    val window = FloatArray(512)
    init {
        val at = voices.indexOfFirst { it.id == voice }.coerceAtLeast(0); val size = 256 + 384 * 128
        DataInputStream(c.assets.open("models/voice_presets.bin").buffered()).use { s ->
            fun next(n: Int): (Int) -> Float { val raw = ByteArray(n * 2); s.readFully(raw); val q = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer(); return { half(q.get(it).toInt()) } }
            val w = next(512); for (i in 0 until 512) window[i] = w(i); repeat(at) { next(size) }; val v = next(size); for (i in 0 until size) (if (i < 256) who else keys).putFloat(v(i))
        }
    }
    private fun ByteBuffer.set(v: FloatArray) { rewind(); asFloatBuffer().put(v, 0, capacity() / 4); rewind() }
    private fun ByteBuffer.read(v: FloatArray) { rewind(); asFloatBuffer().get(v, 0, capacity() / 4) }
    fun content(x: FloatArray, out: FloatArray) { wav.set(x); phone.rewind(); content.run(wav, phone); phone.read(out) }
    fun pitch(spec: FloatArray, diff: FloatArray, out: FloatArray) { a.set(spec); b.set(diff); prob.rewind(); pitch.runForMultipleInputsOutputs(arrayOf(a, b), mapOf(0 to prob)); prob.read(out) }
    fun synth(ph: FloatArray, notes: IntArray, ex: FloatArray, i: FloatArray, n: FloatArray, f: FloatArray) {
        phone.set(ph); note.rewind(); note.asIntBuffer().put(notes); note.rewind(); extra.set(ex); who.rewind(); keys.rewind(); ir.rewind(); ap.rewind(); pf.rewind()
        synth.runForMultipleInputsOutputs(arrayOf(phone, note, extra, who, keys), mapOf(0 to ir, 1 to ap, 2 to pf)); ir.read(i); ap.read(n); pf.read(f)
    }
    fun close() { content.close(); pitch.close(); synth.close() }
    companion object {
        /** Frames per run, frames of memory repeated at the start of each and frames at the end that wait for their future. */
        const val T = 600; const val BACK = 200; const val AHEAD = 4; const val PHONE = 128; const val BINS = 448
        /** Order as in voice_presets.bin. */
        val voices = listOf(AiVoice("deep", "Deep", 88f), AiVoice("calm", "Calm", 112f), AiVoice("bright", "Bright", 134f), AiVoice("even", "Neutral", 150f), AiVoice("warm", "Warm", 176f), AiVoice("clear", "Clear", 204f), AiVoice("light", "Light", 232f), AiVoice("young", "Young", 285f))
        internal fun half(h: Int): Float { val e = h shr 10 and 31; val m = h and 1023; val v = if (e == 0) m / 16777216f else (1 + m / 1024f) * 2f.pow(e - 15); return if (h and 0x8000 != 0) -v else v }
    }
}

/** What the melody network heard, for the whole clip: a few numbers for each 10 ms. */
class VoiceTrack {
    var n = 0; private set
    var note = IntArray(4096); private set
    private var extra = FloatArray(4096 * 3); private var loud = FloatArray(4096)
    internal fun add(q: Int, a: Float, b: Float, c: Float) { if (n == note.size) { note = note.copyOf(n * 2); extra = extra.copyOf(n * 6) }; note[n] = q; extra[n * 3] = a; extra[n * 3 + 1] = b; extra[n * 3 + 2] = c; n++ }
    internal fun level(t: Int, v: Float) { if (t >= loud.size) loud = loud.copyOf(loud.size * 2); loud[t] = v }
    /** Moves the melody so that its middle, taken over the loud parts, sits at [hz]. The tune itself stays. */
    fun centre(hz: Float) {
        if (n == 0) return; val s = loud.copyOf(n).also { it.sort() }; val floor = s[(.95 * (n - 1)).toInt()] - .8f; val v = (0 until n).filter { loud[it] > floor && note[it] > 8 }.map { note[it] }.sorted(); if (v.isEmpty()) return
        val d = (96 * kotlin.math.log2(hz / 55)).roundToInt() - v[v.size / 2]; for (i in 0 until n) if (note[i] != 0) note[i] = (note[i] + d).coerceIn(1, VoiceNet.BINS - 1)
    }
    fun hz(t: Int) = 55f * 2f.pow(note[t.coerceIn(0, n - 1)] / 96f)
    /** Notes and loudness reach the voice network a little late, as they did when it was trained. */
    internal fun late(t: Int, by: Int) = (if (t >= by) t - by else by - t).coerceIn(0, n - 1)
    internal fun fill(t: Int, o: FloatArray, at: Int) { o[at] = loud[late(t, 1)]; val k = late(t, 2) * 3; for (i in 0..2) o[at + 1 + i] = extra[k + i] }
}

/** First pass: turns 16 kHz sound into a [VoiceTrack]. */
class VoiceListener(private val net: (FloatArray, FloatArray, FloatArray) -> Unit) {
    val track = VoiceTrack(); private val buf = FloatArray(LEN + 160); private var have = 200; private var t = 0; private val fft = Fft(LEN); private val re = FloatArray(LEN); private val im = FloatArray(LEN); private val lr = FloatArray(64); private val li = FloatArray(64); private val hann = FloatArray(LEN) { sin(PI * (it + .5) / LEN).toFloat() }
    private val spec = FloatArray(T * 192); private val diff = FloatArray(T * 256); private val prob = FloatArray(T * B); private var total = 0L
    private val win = Windows(T, VoiceNet.BACK, VoiceNet.AHEAD, { f, c -> System.arraycopy(spec, f * 192, spec, 0, c * 192); System.arraycopy(diff, f * 256, diff, 0, c * 256) }) { n, a, b -> spec.fill(0f, n * 192, spec.size); diff.fill(0f, n * 256, diff.size); net(spec, diff, prob); for (i in a until b) pick(i) }
    fun push(b: FloatArray, n: Int) { total += n; feed(b, n) }
    fun end() { val f = total / 160; feed(FloatArray(LEN), 200, f); win.end() }
    private fun feed(b: FloatArray, n: Int, stop: Long = Long.MAX_VALUE) { var i = 0; while (i < n) { val k = min(n - i, LEN - have); System.arraycopy(b, i, buf, have, k); have += k; i += k; if (have == LEN) { if (t < stop) frame(); System.arraycopy(buf, 160, buf, 0, LEN - 160); have = LEN - 160 } } }
    private fun frame() {
        win.room(); val o = win.fill * 192; val d = win.fill * 256; var e = 0.0; for (i in 0 until LEN) { re[i] = buf[i]; im[i] = 0f; val v = buf[i] * hann[i]; e += v * v }; fft.run(re, im)
        for (k in 0 until 64) { spec[o + k] = log10(hypot(re[k], im[k]) + 1e-5f); var x = re[k] * lr[k] + im[k] * li[k]; var y = im[k] * lr[k] - re[k] * li[k]; val g = 1 / (hypot(x, y) + 1e-5f); x *= g; y *= g; spec[o + 64 + k] = x; spec[o + 128 + k] = y; lr[k] = re[k]; li[k] = im[k] }
        // How different the newest 19 ms are from the same stretch one to 256 samples earlier.
        var e0 = 0.0; for (i in 256 until LEN) e0 += buf[i] * buf[i]; var em = 0.0; for (i in 255 until 559) em += buf[i] * buf[i]
        for (k in 0 until 256) { var c = 0f; val s = 255 - k; for (j in 0 until 304) c += buf[256 + j] * buf[s + j]; diff[d + k] = sqrt(max(0.0, e0 + em - 2 * c) * 2 / 304).toFloat(); if (k < 255) { val p = buf[s - 1]; val q = buf[s + 303]; em += p * p - q * q } }
        track.level(t, (.5 * log10(max(1e-3, e))).toFloat()); t++; win.next()
    }
    /** The likeliest note, and how likely silence and the octaves below and above are. */
    private fun pick(f: Int) {
        val o = f * B; val none = prob[o]; prob[o] = -100f; var best = -1e9f; var k = 0; for (i in 0..B - 4) { val s = band(o + i); if (s > best) { best = s; k = i } }
        val lo = if (k <= 96) 0f else band(o + max(k - 96, 1)) / (best + 1e-6f); val hi = if (k > B - 100) 0f else band(o + min(k + 96, B - 4)) / (best + 1e-6f); var q = 0; var top = 0f; for (i in k until k + 4) if (prob[o + i] > top) { top = prob[o + i]; q = i }; track.add(q, none, lo, hi)
    }
    private fun band(i: Int) = prob[i] + prob[i + 1] + prob[i + 2] + prob[i + 3]
    private companion object { const val LEN = 560; const val T = VoiceNet.T; const val B = VoiceNet.BINS }
}

/** Second pass: says the same words on the same melody in the new voice. Takes 16 kHz and gives 24 kHz. */
class VoiceSpeaker(private val track: VoiceTrack, window: FloatArray, private val content: (FloatArray, FloatArray) -> Unit, private val synth: (FloatArray, IntArray, FloatArray, FloatArray, FloatArray, FloatArray) -> Unit, private val out: (FloatArray, Int) -> Unit, seed: Long = 1) {
    private val x = FloatArray(T * 160); private var at = 0; private val code = FloatArray(T * P); private val ph = FloatArray(T * P); private val notes = IntArray(T); private val extra = FloatArray(T * 4); private val ir = FloatArray(T * 512); private val ap = FloatArray(T * HOP); private val pf = FloatArray(T * 512); private var t = 0; private val voice = Vocoder(track, window, seed, out)
    private val say = Windows(T, VoiceNet.BACK, VoiceNet.AHEAD, { f, c -> System.arraycopy(ph, f * P, ph, 0, c * P); System.arraycopy(notes, f, notes, 0, c); System.arraycopy(extra, f * 4, extra, 0, c * 4) }) { n, a, b -> ph.fill(0f, n * P, ph.size); notes.fill(0, n, T); extra.fill(0f, n * 4, extra.size); synth(ph, notes, extra, ir, ap, pf); for (i in a until b) voice.frame(ir, ap, pf, i) }
    private val hear = Windows(T, VoiceNet.BACK, VoiceNet.AHEAD, { f, c -> System.arraycopy(x, f * 160, x, 0, c * 160) }) { n, a, b -> x.fill(0f, n * 160, x.size); content(x, code); for (i in a until b) { say.room(); val f = say.fill; System.arraycopy(code, i * P, ph, f * P, P); notes[f] = track.note[track.late(t, 2)]; track.fill(t, extra, f * 4); t++; say.next() } }
    fun push(b: FloatArray, n: Int) { var i = 0; while (i < n) { if (at == 0) hear.room(); val k = min(n - i, 160 - at); System.arraycopy(b, i, x, hear.fill * 160 + at, k); at += k; i += k; if (at == 160) { at = 0; hear.next() } } }
    fun end() { at = 0; hear.end(); say.end(); voice.end() }
    private companion object { const val T = VoiceNet.T; const val P = VoiceNet.PHONE; const val HOP = Vocoder.HOP }
}

/** Builds sound from what the voice network describes: one short pulse per vibration of the vocal cords, shaped noise for breath, and a closing filter for each frame. */
class Vocoder(private val track: VoiceTrack, private val window: FloatArray, seed: Long, private val out: (FloatArray, Int) -> Unit) {
    private val rnd = java.util.Random(seed); private val f512 = Fft(512); private val f480 = Fft(480); private val f768 = Fft(768); private val r5 = FloatArray(512); private val i5 = FloatArray(512); private val r4 = FloatArray(480); private val i4 = FloatArray(480); private val r7 = FloatArray(768); private val i7 = FloatArray(768)
    private val pulse = FloatArray(HOP + 512); private val hiss = FloatArray(480); private val noise = FloatArray(480) { rnd.nextFloat() - .5f }; private val sum = FloatArray(HOP + 768); private val hann = FloatArray(480) { (.5 - .5 * cos(2 * PI * it / 480)).toFloat() }; private val y = FloatArray(HOP); private val z = FloatArray(HOP); private var phase = rnd.nextDouble(); private var t = 0; private var skip = 120; private var given = 0L
    fun frame(ir: FloatArray, ap: FloatArray, pf: FloatArray, f: Int) {
        for (i in 0 until HOP) { val step = track.hz(if (i == HOP - 1) t + 1 else t) / 24000.0; var next = phase + step; if (next >= 1) { next -= 1; pulse(ir, f * 512, i, ((1 - phase) / step)) }; phase = next }
        val a = f * HOP; System.arraycopy(noise, 0, r4, 0, 480); i4.fill(0f); f480.run(r4, i4); r4[0] = 0f; i4[0] = 0f; for (k in 1..HOP) { val g = ap[a + k - 1]; r4[k] *= g; i4[k] *= g; if (k < HOP) { r4[480 - k] = r4[k]; i4[480 - k] = -i4[k] } }; i4[HOP] = 0f; f480.run(r4, i4, true); for (i in 0 until 480) hiss[i] += r4[i] * hann[i]
        // Pulses and breath go through the frame's filter together: two real signals, one transform.
        r7.fill(0f); i7.fill(0f); for (i in 0 until HOP) r7[i] = pulse[i] + hiss[i]; System.arraycopy(pf, f * 512, i7, 0, 512); i7[0] += 1f; f768.run(r7, i7)
        for (k in 0..384) { val j = if (k == 0) 0 else 768 - k; val a1 = r7[k] * r7[k] - i7[k] * i7[k]; val b1 = 2 * r7[k] * i7[k]; val a2 = r7[j] * r7[j] - i7[j] * i7[j]; val b2 = 2 * r7[j] * i7[j]; val re = (b1 + b2) * .25f; val im = (a2 - a1) * .25f; r7[k] = re; i7[k] = im; r7[j] = re; i7[j] = -im }
        f768.run(r7, i7, true); for (i in 0 until 768) sum[i] += r7[i]; send(HOP)
        System.arraycopy(pulse, HOP, pulse, 0, 512); pulse.fill(0f, 512, pulse.size); System.arraycopy(hiss, HOP, hiss, 0, HOP); hiss.fill(0f, HOP, 480); System.arraycopy(noise, HOP, noise, 0, HOP); for (i in HOP until 480) noise[i] = rnd.nextFloat() - .5f; t++
    }
    private fun send(n: Int) { val from = min(skip, n); skip -= from; val k = min((n - from).toLong(), t.toLong() * HOP + HOP - given).toInt(); if (k > 0) { System.arraycopy(sum, from, y, 0, k); given += k; out(y, k) }; System.arraycopy(sum, HOP, sum, 0, 768); sum.fill(0f, 768, sum.size) }
    fun end() { if (t > 0) { t--; send(HOP) } }
    /** Adds the frame's pulse at sample [at], [part] of a sample late. */
    private fun pulse(ir: FloatArray, o: Int, at: Int, part: Double) {
        for (k in 0..256) { val a = exp(ir[o + k]); val p = (if (k in 1..255) ir[o + 256 + k] else 0f) + (if (k and 1 == 1) PI.toFloat() else 0f) - (2 * PI / 512 * k * part).toFloat(); r5[k] = a * cos(p); i5[k] = if (k == 0 || k == 256) 0f else a * sin(p); if (k in 1..255) { r5[512 - k] = r5[k]; i5[512 - k] = -i5[k] } }
        f512.run(r5, i5, true); for (i in 0 until 512) pulse[at + i] += r5[i] * window[i]
    }
    companion object { const val HOP = 240 }
}
