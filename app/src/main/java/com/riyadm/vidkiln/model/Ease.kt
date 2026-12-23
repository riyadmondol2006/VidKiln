package com.riyadm.vidkiln.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/** Easing curves. A curve is a name: a preset key, or "cb:x1,y1,x2,y2" for a custom cubic bezier. */
object Ease {
    val presets: LinkedHashMap<String, String> = linkedMapOf(
        "linear" to "Linear", "in" to "Ease in", "out" to "Ease out", "inout" to "Ease in-out",
        "cubicin" to "Cubic in", "cubicout" to "Cubic out", "cubic" to "Cubic", "quartin" to "Quart in", "quartout" to "Quart out",
        "quart" to "Quart", "expoin" to "Expo in", "expoout" to "Expo out", "circ" to "Circular",
        "backin" to "Back in", "backout" to "Back out", "back" to "Back", "bounce" to "Bounce", "elastic" to "Elastic",
        "damp" to "Damped", "stutter" to "Stutter", "hold" to "Hold",
    )
    private val bezier = mapOf(
        "in" to floatArrayOf(.42f, 0f, 1f, 1f), "out" to floatArrayOf(0f, 0f, .58f, 1f), "inout" to floatArrayOf(.42f, 0f, .58f, 1f),
        "backin" to floatArrayOf(.36f, 0f, .66f, -.56f), "backout" to floatArrayOf(.34f, 1.56f, .64f, 1f), "back" to floatArrayOf(.68f, -.6f, .32f, 1.6f),
    )

    /** Handles to start from when a preset is opened in the curve editor. */
    fun handles(name: String): FloatArray = custom(name) ?: bezier[name] ?: when (name) {
        "cubicin" -> floatArrayOf(.32f, 0f, .67f, 0f); "cubicout" -> floatArrayOf(.33f, 1f, .68f, 1f); "cubic" -> floatArrayOf(.65f, 0f, .35f, 1f)
        "quartin" -> floatArrayOf(.5f, 0f, .75f, 0f); "quartout" -> floatArrayOf(.25f, 1f, .5f, 1f); "quart" -> floatArrayOf(.76f, 0f, .24f, 1f)
        "expoin" -> floatArrayOf(.7f, 0f, .84f, 0f); "expoout" -> floatArrayOf(.16f, 1f, .3f, 1f); "circ" -> floatArrayOf(.85f, 0f, .15f, 1f)
        else -> floatArrayOf(0f, 0f, 1f, 1f)
    }

    fun custom(name: String): FloatArray? = if (!name.startsWith("cb:")) null
    else name.drop(3).split(",").mapNotNull { it.toFloatOrNull() }.takeIf { it.size == 4 }?.toFloatArray()

    fun of(h: FloatArray) = "cb:" + h.joinToString(",") { "%.3f".format(java.util.Locale.US, it) }

    fun eval(name: String, x: Float): Float {
        if (x <= 0f) return 0f
        if (x >= 1f) return 1f
        (custom(name) ?: bezier[name])?.let { return cubicBezier(it, x) }
        return when (name) {
            "cubicin" -> x * x * x
            "cubicout" -> 1 - (1 - x).pow(3)
            "cubic" -> if (x < .5f) 4 * x * x * x else 1 - (-2 * x + 2).pow(3) / 2
            "quartin" -> x.pow(4)
            "quartout" -> 1 - (1 - x).pow(4)
            "quart" -> if (x < .5f) 8 * x.pow(4) else 1 - (-2 * x + 2).pow(4) / 2
            "expoin" -> 2f.pow(10 * x - 10)
            "expoout" -> 1 - 2f.pow(-10 * x)
            "circ" -> if (x < .5f) (1 - kotlin.math.sqrt(1 - 4 * x * x)) / 2 else (kotlin.math.sqrt(1 - (-2 * x + 2).pow(2)) + 1) / 2
            "bounce" -> bounce(x)
            "elastic" -> (2f.pow(-10 * x) * sin((x * 10 - .75f) * 2 * PI.toFloat() / 3) + 1)
            "damp" -> 1 - exp(-6 * x) * cos(4.5f * PI.toFloat() * x)
            "stutter" -> (x * 6).toInt() / 5f.coerceAtLeast(1f)
            "hold" -> 0f
            else -> x
        }
    }

    private fun bounce(v: Float): Float {
        var x = v
        return when {
            x < 1 / 2.75f -> 7.5625f * x * x
            x < 2 / 2.75f -> { x -= 1.5f / 2.75f; 7.5625f * x * x + .75f }
            x < 2.5f / 2.75f -> { x -= 2.25f / 2.75f; 7.5625f * x * x + .9375f }
            else -> { x -= 2.625f / 2.75f; 7.5625f * x * x + .984375f }
        }
    }

    private fun cubicBezier(p: FloatArray, x: Float): Float {
        fun b(a: Float, c: Float, t: Float) = 3 * (1 - t) * (1 - t) * t * a + 3 * (1 - t) * t * t * c + t * t * t
        var lo = 0f; var hi = 1f; var t = x
        repeat(18) { val v = b(p[0], p[2], t); if (abs(v - x) < 1e-5f) return b(p[1], p[3], t); if (v < x) lo = t else hi = t; t = (lo + hi) / 2 }
        return b(p[1], p[3], t)
    }
}
