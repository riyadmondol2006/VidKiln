package com.riyadm.vidkiln.engine.ai

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Complex FFT for lengths made of 2, 3, 5 and 7 (Stockham, so nothing needs reordering). Works in place; the inverse is scaled. Not thread safe. */
class Fft(val n: Int) {
    private class Step(val r: Int, val m: Int, val s: Int, val c: FloatArray, val d: FloatArray)
    private val steps = ArrayList<Step>(); private val roots = HashMap<Int, Pair<FloatArray, FloatArray>>(); private var xr = FloatArray(n); private var xi = FloatArray(n); private val ar = FloatArray(7); private val ai = FloatArray(7)
    init {
        var left = n; var s = 1
        while (left > 1) {
            val r = when { left % 4 == 0 -> 4; left % 2 == 0 -> 2; left % 3 == 0 -> 3; left % 5 == 0 -> 5; left % 7 == 0 -> 7; else -> throw IllegalArgumentException("FFT length $n") }; val m = left / r; val len = left
            steps += Step(r, m, s, FloatArray(m * r) { cos(2 * PI * (it / r) * (it % r) / len).toFloat() }, FloatArray(m * r) { -sin(2 * PI * (it / r) * (it % r) / len).toFloat() })
            roots.getOrPut(r) { FloatArray(r * r) { cos(2 * PI * (it / r) * (it % r) / r).toFloat() } to FloatArray(r * r) { -sin(2 * PI * (it / r) * (it % r) / r).toFloat() } }; left = m; s *= r
        }
    }
    fun run(re: FloatArray, im: FloatArray, inverse: Boolean = false) {
        // Swapping the two parts before and after turns the forward transform into the inverse.
        var a = if (inverse) im else re; var b = if (inverse) re else im; var c = xr; var d = xi; val a0 = a; val b0 = b
        for (t in steps) { pass(t, a, b, c, d); val p = a; val q = b; a = c; b = d; c = p; d = q }
        if (a !== a0) { System.arraycopy(a, 0, a0, 0, n); System.arraycopy(b, 0, b0, 0, n) }
        if (inverse) { val k = 1f / n; for (i in 0 until n) { re[i] *= k; im[i] *= k } }
    }
    private fun pass(t: Step, a: FloatArray, b: FloatArray, c: FloatArray, d: FloatArray) {
        val r = t.r; val m = t.m; val s = t.s; val sm = s * m
        for (p in 0 until m) {
            val w = p * r; val x = s * p; val y = s * r * p
            if (r == 4) {
                val c1 = t.c[w + 1]; val d1 = t.d[w + 1]; val c2 = t.c[w + 2]; val d2 = t.d[w + 2]; val c3 = t.c[w + 3]; val d3 = t.d[w + 3]
                for (q in 0 until s) {
                    val i = x + q; val o = y + q; val r0 = a[i]; val i0 = b[i]; val r1 = a[i + sm]; val i1 = b[i + sm]; val r2 = a[i + 2 * sm]; val i2 = b[i + 2 * sm]; val r3 = a[i + 3 * sm]; val i3 = b[i + 3 * sm]
                    val ur = r0 + r2; val ui = i0 + i2; val vr = r0 - r2; val vi = i0 - i2; val pr = r1 + r3; val pi = i1 + i3; val qr = i1 - i3; val qi = r3 - r1
                    c[o] = ur + pr; d[o] = ui + pi; val e1 = vr + qr; val f1 = vi + qi; c[o + s] = e1 * c1 - f1 * d1; d[o + s] = e1 * d1 + f1 * c1
                    val e2 = ur - pr; val f2 = ui - pi; c[o + 2 * s] = e2 * c2 - f2 * d2; d[o + 2 * s] = e2 * d2 + f2 * c2; val e3 = vr - qr; val f3 = vi - qi; c[o + 3 * s] = e3 * c3 - f3 * d3; d[o + 3 * s] = e3 * d3 + f3 * c3
                }
            } else if (r == 2) {
                val c1 = t.c[w + 1]; val d1 = t.d[w + 1]
                for (q in 0 until s) { val i = x + q; val o = y + q; val e = a[i] - a[i + sm]; val f = b[i] - b[i + sm]; c[o] = a[i] + a[i + sm]; d[o] = b[i] + b[i + sm]; c[o + s] = e * c1 - f * d1; d[o + s] = e * d1 + f * c1 }
            } else {
                val (kr, ki) = roots.getValue(r)
                for (q in 0 until s) {
                    for (k in 0 until r) { ar[k] = a[x + q + k * sm]; ai[k] = b[x + q + k * sm] }
                    for (j in 0 until r) { var u = 0f; var v = 0f; for (k in 0 until r) { val g = kr[j * r + k]; val h = ki[j * r + k]; u += ar[k] * g - ai[k] * h; v += ar[k] * h + ai[k] * g }; val g = t.c[w + j]; val h = t.d[w + j]; c[y + q + j * s] = u * g - v * h; d[y + q + j * s] = u * h + v * g }
                }
            }
        }
    }
}

/** Changes the sample rate of one channel by [up]/[down] with a windowed sinc. Output lines up with the input; [end] hands out what the filter still holds. */
class Resample(private val up: Int, private val down: Int, private val out: (FloatArray, Int) -> Unit) {
    private val half = 24 * max(1, (down + up - 1) / up); private val w = half * 2 + 1; private val tab = FloatArray(up * w); private var buf = FloatArray(16384); private var have = half; private var pos = 0L; private var base = -half.toLong(); private var total = 0L; private val o = FloatArray(2048); private var k = 0
    init {
        val c = .94 * min(1.0, up.toDouble() / down); fun bessel(z: Double): Double { var s = 1.0; var q = 1.0; var i = 1; while (q > 1e-10 * s) { q *= (z / 2 / i) * (z / 2 / i); s += q; i++ }; return s }
        for (p in 0 until up) { val g = DoubleArray(w) { i -> val d = i - half - p.toDouble() / up; val u = d / (half + 1); val z = PI * d * c; bessel(8 * sqrt(max(0.0, 1 - u * u))) * if (kotlin.math.abs(z) < 1e-9) 1.0 else sin(z) / z }; val s = g.sum(); for (i in 0 until w) tab[p * w + i] = (g[i] / s).toFloat() }
    }
    fun push(b: FloatArray, n: Int) { total += n; add(b, n); drain(Long.MAX_VALUE) }
    fun end() { val z = FloatArray(half + 1); add(z, z.size); drain((total * up + down - 1) / down); if (k > 0) out(o, k); k = 0 }
    private fun add(b: FloatArray, n: Int) { if (have + n > buf.size) buf = buf.copyOf(max(buf.size * 2, have + n)); System.arraycopy(b, 0, buf, have, n); have += n }
    private fun drain(stop: Long) {
        while (pos < stop) {
            val x = pos * down; val a = (x / up - half - base).toInt(); if (a + w > have) break; val t = (x % up).toInt() * w; var s = 0f; for (i in 0 until w) s += buf[a + i] * tab[t + i]
            o[k++] = s; if (k == o.size) { out(o, k); k = 0 }; pos++
        }
        val used = (pos * down / up - half - base).toInt().coerceIn(0, have); if (used > 0) { System.arraycopy(buf, used, buf, 0, have - used); have -= used; base += used }
    }
}

/**
 * Feeds a network that sees [size] frames at a time from an endless stream. Every window starts with [back] frames that were done before,
 * and its last [ahead] frames wait for the next one, because they have not seen their future yet. [run] gets the frames filled in, and the range to keep.
 */
class Windows(private val size: Int, private val back: Int, private val ahead: Int, private val shift: (from: Int, count: Int) -> Unit, private val run: (filled: Int, a: Int, b: Int) -> Unit) {
    var fill = 0; private set
    private var done = 0
    /** Call before writing frame [fill]. */
    fun room() { if (fill < size) return; run(size, done, size - ahead); val keep = back + ahead; shift(size - keep, keep); fill = keep; done = back }
    fun next() { fill++ }
    fun end() { if (fill > done) run(fill, done, fill); done = fill }
}
