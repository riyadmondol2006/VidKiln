package com.riyadm.vidkiln.engine.ai

import android.content.Context
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sqrt

/** Two U-Nets that estimate how loud the voice and everything else are in a spectrogram. The model answers with the voice's share, 0 to 1. */
class VocalNet(c: Context) {
    private val net = model(c, "vocals.tflite"); private val inp = floats(SIZE); private val out = floats(SIZE)
    fun run(spec: FloatArray, mask: FloatArray) { inp.rewind(); inp.asFloatBuffer().put(spec); inp.rewind(); out.rewind(); net.run(inp, out); out.rewind(); out.asFloatBuffer().get(mask) }
    fun close() = net.close()
    companion object { const val T = 256; const val BINS = 1024; const val SIZE = T * BINS * 2 }
}

/**
 * Streams 48 kHz stereo through [net] and hands out voice and remainder, which always add up to the input.
 * The model was trained on 44.1 kHz sound in frames of 4096 samples; 4480 at 48 kHz last as long and land on the same frequencies within half a percent, so nothing is resampled.
 */
class VocalSplitter(private val net: (FloatArray, FloatArray) -> Unit, private val out: (voice: FloatArray, music: FloatArray, n: Int) -> Unit) {
    private val fft = Fft(N); private val win = FloatArray(N) { (.5 - .5 * cos(2 * PI * it / N)).toFloat() }
    private val inp = FloatArray(N * 2); private var fill = N - H; private var got = 0L; private var given = 0L; private var skip = N - H
    /** Spectra of the block being collected (left in the real, right in the imaginary part of the signal) and the input each frame started with. */
    private val re = Array(T) { FloatArray(N) }; private val im = Array(T) { FloatArray(N) }; private val dry = Array(T) { FloatArray(H * 2) }; private var frames = 0; private var first = true
    private val spec = FloatArray(VocalNet.SIZE); private val mask = FloatArray(VocalNet.SIZE); private val tail = FloatArray(LAP * B * 2); private val sum = FloatArray(N * 2); private val v = FloatArray(H * 2); private val m = FloatArray(H * 2)

    fun push(b: FloatArray, n: Int) { got += n; feed(b, n) }
    /** Adds silence until the last real sample has come out. */
    fun end() { val z = FloatArray(H * 2); var left = ((got + H - 1) / H + N / H - 1) * H - got; while (left > 0) { val k = min(left, H.toLong()).toInt(); feed(z, k); left -= k }; if (frames > 0) block(true) }
    private fun feed(b: FloatArray, n: Int) { var i = 0; while (i < n) { val k = min(n - i, N - fill); System.arraycopy(b, i * 2, inp, fill * 2, k * 2); fill += k; i += k; if (fill == N) { frame(); System.arraycopy(inp, H * 2, inp, 0, (N - H) * 2); fill = N - H } } }
    private fun frame() {
        if (frames == T) block(false); val r = re[frames]; val q = im[frames]; for (i in 0 until N) { r[i] = inp[i * 2] * win[i]; q[i] = inp[i * 2 + 1] * win[i] }; System.arraycopy(inp, 0, dry[frames], 0, H * 2); fft.run(r, q)
        val o = frames * B * 2; for (k in 0 until B) { val j = if (k == 0) 0 else N - k; val a = r[k] + r[j]; val b = q[k] - q[j]; val c = q[k] + q[j]; val d = r[j] - r[k]; spec[o + k * 2] = sqrt(a * a + b * b) * GAIN; spec[o + k * 2 + 1] = sqrt(c * c + d * d) * GAIN }; frames++
    }
    /** Runs the model over the collected frames. Neighbouring blocks share [LAP] frames and fade into each other there. */
    private fun block(last: Boolean) {
        val w = B * 2; if (frames < T) spec.fill(0f, frames * w, spec.size); net(spec, mask)
        if (!first) for (t in 0 until min(LAP, frames)) { val g = (t + .5f) / LAP; for (i in t * w until (t + 1) * w) mask[i] = mask[i] * g + tail[i] * (1 - g) }
        val n = if (last) frames else T - LAP; for (t in 0 until n) emit(t)
        if (!last) { System.arraycopy(mask, n * w, tail, 0, LAP * w); System.arraycopy(spec, n * w, spec, 0, LAP * w); for (t in 0 until LAP) { swap(re, t, n + t); swap(im, t, n + t); swap(dry, t, n + t) }; frames = LAP } else frames = 0
        first = false
    }
    private fun swap(a: Array<FloatArray>, i: Int, j: Int) { val x = a[i]; a[i] = a[j]; a[j] = x }
    private fun emit(t: Int) {
        val r = re[t]; val q = im[t]; val o = t * B * 2; var hl = 0f; var hr = 0f; for (k in EDGE until EDGE + SPAN) { hl += mask[o + k * 2]; hr += mask[o + k * 2 + 1] }; hl /= SPAN; hr /= SPAN  // above 11 kHz the model is blind, so the top of its range decides
        for (k in 0..N / 2) {
            val j = if (k == 0) 0 else N - k; val gl = if (k < B) mask[o + k * 2] else hl; val gr = if (k < B) mask[o + k * 2 + 1] else hr
            val lr = (r[k] + r[j]) * .5f * gl; val li = (q[k] - q[j]) * .5f * gl; val rr = (q[k] + q[j]) * .5f * gr; val ri = (r[j] - r[k]) * .5f * gr; r[k] = lr - ri; q[k] = li + rr; r[j] = lr + ri; q[j] = rr - li
        }
        fft.run(r, q, true); for (i in 0 until N) { val g = win[i] * (2 / 3f); sum[i * 2] += r[i] * g; sum[i * 2 + 1] += q[i] * g }
        val from = min(skip, H); skip -= from; val n = min((H - from).toLong(), got - given).toInt(); if (n > 0) { val d = dry[t]; for (i in 0 until n * 2) { v[i] = sum[from * 2 + i]; m[i] = d[from * 2 + i] - v[i] }; given += n; out(v, m, n) }
        System.arraycopy(sum, H * 2, sum, 0, (N - H) * 2); sum.fill(0f, (N - H) * 2, N * 2)
    }
    companion object { const val N = 4480; const val H = N / 4; private const val T = VocalNet.T; private const val B = VocalNet.BINS; const val LAP = 32; private const val EDGE = 880; private const val SPAN = 130; private const val GAIN = .5f * 4096 / N }
}
