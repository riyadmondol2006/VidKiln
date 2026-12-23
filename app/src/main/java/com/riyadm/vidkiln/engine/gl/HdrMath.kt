package com.riyadm.vidkiln.engine.gl

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * The colour maths of the HDR pipeline in plain Kotlin. The shaders in [Shaders.COLOR] do the same steps on the GPU; the tests hold both to published values.
 * Light is in cd/m2 (nits). The working signal is what every shader sees: gamma 2.2 with BT.709 primaries, 1.0 = SDR white = [WHITE] nits, more for highlights, below zero for colours outside BT.709.
 */
object HdrMath {
    /** SDR white in an HDR picture, from ITU-R BT.2408. It sits at 75% HLG and 58% PQ. */
    const val WHITE = 203f
    /** Brightest light HLG can carry on its reference display. */
    const val PEAK = 1000f
    /** Largest working signal: 10,000 nits, the end of the PQ scale. */
    const val TOP = 5.88f

    // ---- transfer curves ----
    private const val M1 = 2610.0 / 16384; private const val M2 = 2523.0 / 4096 * 128; private const val C1 = 3424.0 / 4096; private const val C2 = 2413.0 / 4096 * 32; private const val C3 = 2392.0 / 4096 * 32
    /** SMPTE ST 2084: nits to signal and back. */
    fun pq(nits: Float): Float { val y = (nits.coerceIn(0f, 10000f) / 10000.0).pow(M1); return ((C1 + C2 * y) / (1 + C3 * y)).pow(M2).toFloat() }
    fun unpq(e: Float): Float { val p = max(e, 0f).toDouble().pow(1 / M2); return (10000 * (max(p - C1, 0.0) / (C2 - C3 * p)).pow(1 / M1)).toFloat() }
    private const val A = 0.17883277f; private const val B = 0.28466892f; private const val C = 0.55991073f
    /** ARIB STD-B67 / BT.2100 HLG: scene light 0..1 to signal and back. */
    fun hlg(e: Float): Float = if (e <= 1f / 12) sqrt(3 * max(e, 0f)) else A * ln(12 * e - B) + C
    fun unhlg(s: Float): Float = if (s <= .5f) max(s, 0f).let { it * it / 3 } else (exp((s - C) / A) + B) / 12
    fun dec(c: Float): Float = sign(c) * abs(c).pow(2.2f)
    fun enc(l: Float): Float = sign(l) * abs(l).pow(1 / 2.2f)

    // ---- primaries, rows ----
    private val TO709 = floatArrayOf(1.660491f, -.587641f, -.072850f, -.124550f, 1.132900f, -.008349f, -.018151f, -.100579f, 1.118730f)
    private val TO2020 = floatArrayOf(.627404f, .329283f, .043313f, .069097f, .919540f, .011362f, .016391f, .088013f, .895595f)
    private fun mul(m: FloatArray, c: FloatArray) = FloatArray(3) { i -> m[i * 3] * c[0] + m[i * 3 + 1] * c[1] + m[i * 3 + 2] * c[2] }
    private fun luma2020(c: FloatArray) = .2627f * c[0] + .6780f * c[1] + .0593f * c[2]
    private fun luma709(c: FloatArray) = .2126f * c[0] + .7152f * c[1] + .0722f * c[2]

    // ---- into and out of the working signal ----
    /** Displayed light in nits, BT.2020 primaries, of an HLG ([tone] 1) or PQ (2) pixel. HLG gets its display curve for a 1000 nit screen. */
    fun nits(rgb: FloatArray, tone: Int): FloatArray {
        if (tone == 2) return FloatArray(3) { unpq(rgb[it]) }
        val e = FloatArray(3) { unhlg(rgb[it]) }; val k = max(luma2020(e), 1e-7f).pow(.2f) * PEAK; return FloatArray(3) { e[it] * k }
    }
    fun work(rgb: FloatArray, tone: Int): FloatArray = mul(TO709, nits(rgb, tone)).let { l -> FloatArray(3) { enc(l[it] / WHITE) } }
    /** Working signal to HLG or PQ. [from] is the brightest light in the project: more than HLG can carry is rolled off, never cut. */
    fun code(w: FloatArray, tone: Int, from: Float = PEAK): FloatArray {
        val l = mul(TO2020, FloatArray(3) { dec(w[it]) }).let { l -> FloatArray(3) { max(l[it], 0f) * WHITE } }; if (tone == 2) return FloatArray(3) { pq(l[it]) }
        val m = l.max(); val k = roll(m, max(from, PEAK), PEAK) / max(m, 1e-4f) / PEAK; val e = FloatArray(3) { l[it] * k }; val g = max(luma2020(e), 1e-7f).pow(-1 / 6f); return FloatArray(3) { hlg(e[it] * g) }
    }

    /** The roll-off of ITU-R BT.2390: [n] nits from a picture that reaches [from], for a screen that reaches [to]. Darker parts stay as they are, the rest bends towards [to] without a corner. */
    fun roll(n: Float, from: Float, to: Float): Float {
        if (from <= to) return min(n, to); val w = pq(from); var e = min(pq(n) / w, 1f); val t = pq(to) / w; val k = 1.5f * t - .5f
        if (e > k) { val x = (e - k) / (1 - k); val x2 = x * x; val x3 = x2 * x; e = (2 * x3 - 3 * x2 + 1) * k + (x3 - 2 * x2 + x) * (1 - k) + (3 * x2 - 2 * x3) * t }
        return unpq(e * w)
    }
    /** Pulls a colour that BT.709 cannot show towards grey of the same brightness until it fits, so its hue stays. */
    fun fit(l: FloatArray): FloatArray { val y = luma709(l); val n = l.min(); return if (n < 0) FloatArray(3) { max(y + (l[it] - y) * y / (y - n), 0f) } else l }
    /** HDR pixel to an SDR signal 0..1. All three channels are scaled alike, by what the brightest of them needs, so colours keep their hue and nothing is cut off. */
    fun sdr(rgb: FloatArray, tone: Int, from: Float = PEAK): FloatArray { val l = fit(mul(TO709, nits(rgb, tone)).let { v -> FloatArray(3) { v[it] / WHITE } }); val m = l.max(); val k = roll(m * WHITE, from, WHITE) / (WHITE * max(m, 1e-6f)); return FloatArray(3) { enc(l[it] * k).coerceIn(0f, 1f) } }

    // ---- 10-bit YUV ----
    /** BT.2020 non-constant luminance, limited range: Y, Cb, Cr as 10-bit numbers before rounding. */
    fun yuv(rgb: FloatArray): FloatArray { val y = luma2020(rgb); return floatArrayOf(y * 876 + 64, (rgb[2] - y) / 1.8814f * 896 + 512, (rgb[0] - y) / 1.4746f * 896 + 512) }
    /** P010 keeps the 10 bits at the top of a little-endian 16-bit word. */
    fun p010(v: Float): Int = v.roundToInt().coerceIn(4, 1019) shl 6

    // ---- static metadata ----
    /**
     * The 25 bytes Android calls hdr-static-info (CTA-861.3 type 1). Mastering colours are Display P3 with a D65 white, which is what phone screens show.
     * [cll] and [fall] are the brightest pixel and the brightest frame average in nits; 0 means unknown.
     */
    fun info(peak: Float = PEAK, floor: Float = .005f, cll: Float = 0f, fall: Float = 0f): ByteArray = ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN).apply {
        put(0); for (v in intArrayOf(34000, 16000, 13250, 34500, 7500, 3000, 15635, 16450)) putShort(v.toShort()); putShort(peak.roundToInt().coerceIn(1, 10000).toShort()); putShort((floor * 10000).roundToInt().coerceIn(0, 65535).toShort()); putShort(cll.roundToInt().coerceIn(0, 10000).toShort()); putShort(fall.roundToInt().coerceIn(0, 10000).toShort()) }.array()
    private fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 255) or (b[i + 1].toInt() and 255 shl 8)
    fun peak(info: ByteArray?): Float? { if (info == null || info.size < 25) return null; val cll = u16(info, 21); val top = u16(info, 17); return (if (cll in 100..10000) cll else top.takeIf { it in 100..10000 })?.toFloat() }
    /** False when the mastering screen is left out: a WebM file may state its light levels alone, and Android then hands over zeros for the rest. */
    fun whole(info: ByteArray) = info.size >= 25 && u16(info, 17) > 0 && (0..7).all { u16(info, 1 + it * 2) > 0 }
    fun light(info: ByteArray): Pair<Int, Int> = u16(info, 21) to u16(info, 23)
    /** The same mastering screen with measured light levels. */
    fun measured(info: ByteArray, cll: Float, fall: Float): ByteArray = info.copyOf().also { val b = ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN); b.putShort(21, cll.roundToInt().coerceIn(0, 10000).toShort()); b.putShort(23, fall.roundToInt().coerceIn(0, 10000).toShort()) }
}
