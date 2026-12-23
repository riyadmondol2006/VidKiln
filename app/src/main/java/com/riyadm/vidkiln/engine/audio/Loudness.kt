package com.riyadm.vidkiln.engine.audio

import kotlin.math.log10

/** Programme loudness in LUFS as defined by ITU-R BS.1770: weighted like hearing, in overlapping 0.4 s blocks, with quiet parts left out. 48 kHz stereo. */
class Loudness {
    private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) { var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        fun run(x: Double): Double { val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2; x2 = x1; x1 = x; y2 = y1; y1 = y; return y } }
    private val shelf = Array(2) { Biquad(1.53512485958697, -2.69169618940638, 1.19839281085285, -1.69065929318241, .73248077421585) }
    private val high = Array(2) { Biquad(1.0, -2.0, 1.0, -1.99004745483398, .99007225036621) }
    private val steps = ArrayList<Double>(); private var sum = 0.0; private var n = 0

    /** Interleaved stereo samples. */
    fun push(b: FloatArray, frames: Int) { for (i in 0 until frames) { for (c in 0..1) { val y = high[c].run(shelf[c].run(b[i * 2 + c].toDouble())); sum += y * y }; if (++n == STEP) { steps += sum / STEP; sum = 0.0; n = 0 } } }
    /** Null when there was nothing but silence. */
    fun lufs(): Float? {
        val blocks = if (steps.size < 4) (if (steps.isEmpty()) emptyList() else listOf(steps.average())) else (0..steps.size - 4).map { (steps[it] + steps[it + 1] + steps[it + 2] + steps[it + 3]) / 4 }
        fun db(p: Double) = -.691 + 10 * log10(p)
        val loud = blocks.filter { it > 0 && db(it) > -70 }; if (loud.isEmpty()) return null; val gate = db(loud.average()) - 10; return db(loud.filter { db(it) > gate }.average()).toFloat()
    }
    private companion object { const val STEP = 4800 }
}
