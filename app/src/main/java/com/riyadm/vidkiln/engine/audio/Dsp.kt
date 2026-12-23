package com.riyadm.vidkiln.engine.audio

import com.riyadm.vidkiln.model.Item
import kotlin.math.abs

/** Parameter layout of the native effect chain. Order matches enum P in dsp.h; DspLayoutTest guards the count. */
object Dsp {
    const val NR = 0; const val HUM_HZ = 1; const val HUM = 2; const val ESS = 3; const val EQ = 4; const val LOW = 14; const val HIGH = 15; const val PITCH = 16; const val FORMANT = 17
    const val RING_HZ = 18; const val RING = 19; const val CHO = 20; const val CHO_R = 21; const val CHO_D = 22; const val FLA = 23; const val FLA_R = 24; const val FLA_D = 25; const val FLA_F = 26
    const val ECHO = 27; const val ECHO_MS = 28; const val ECHO_F = 29; const val DRIVE = 30; const val CRUSH = 31; const val TREM_R = 32; const val TREM = 33; const val COMB_HZ = 34; const val COMB = 35; const val STUT_R = 36; const val STUT = 37
    const val REV = 38; const val REV_S = 39; const val REV_D = 40; const val REV_P = 41; const val REV_W = 42; const val COMP = 43; const val SP = 44; const val SP_AZ = 45; const val SP_EL = 46; const val SP_DIST = 47; const val SP_OCC = 48; const val SP_SPR = 49; const val GL = 50; const val GR = 51
    const val COUNT = 52

    class Eq(val id: String, val label: String, val g: FloatArray)
    val eqs = listOf(
        Eq("radio", "AM radio", floatArrayOf(-12f, -12f, -9f, -2f, 4f, 6f, 5f, 1f, -9f, -12f)), Eq("bassup", "Bass booster", floatArrayOf(7f, 6.5f, 5f, 2.5f, .5f, 0f, 0f, 0f, 0f, 0f)), Eq("bassdn", "Bass reducer", floatArrayOf(-8f, -7f, -5f, -2.5f, -.5f, 0f, 0f, 0f, 0f, 0f)),
        Eq("hiphop", "Hip-hop", floatArrayOf(5f, 5f, 2f, 3f, -1f, -1f, 1f, 0f, 2f, 3f)), Eq("jazz", "Jazz", floatArrayOf(3f, 2.5f, 1f, 2f, -1.5f, -1.5f, 0f, 1.5f, 2.5f, 3.5f)), Eq("natural", "Natural", floatArrayOf(1f, .5f, 0f, 0f, 0f, 0f, .5f, 1f, 1f, 1.5f)),
        Eq("pop", "Pop", floatArrayOf(-1.5f, -1f, 0f, 2f, 4f, 4f, 2f, 0f, -1f, -1.5f)), Eq("rnb", "R&B", floatArrayOf(3f, 6.5f, 5f, 1.5f, -2f, -1.5f, 2f, 2.5f, 3f, 3.5f)), Eq("rock", "Rock", floatArrayOf(5f, 4f, 3f, 1.5f, -.5f, -1f, .5f, 2.5f, 3.5f, 4.5f)),
        Eq("trebup", "Treble booster", floatArrayOf(0f, 0f, 0f, 0f, 0f, 1.5f, 2.5f, 4f, 5.5f, 7f)), Eq("trebdn", "Treble reducer", floatArrayOf(0f, 0f, 0f, 0f, 0f, -1.5f, -2.5f, -4f, -6f, -8f)), Eq("voice", "Voice", floatArrayOf(-9f, -6f, -2f, 1f, 2.5f, 3f, 4f, 3f, 1f, -1f)), Eq("bgm", "BGM mode", floatArrayOf(1f, 1f, 0f, -2f, -5f, -6f, -6f, -4f, 0f, 1f)),
    )
    class Rev(val id: String, val label: String, val size: Float, val damp: Float, val pre: Float, val width: Float, val mix: Float, val echo: Float = 0f, val ms: Float = 0f)
    val reverbs = listOf(Rev("bath", "Bathroom", .32f, .1f, 4f, .5f, .5f), Rev("cathedral", "Cathedral", .97f, .35f, 40f, 1f, .75f), Rev("cave", "Cave", .82f, .55f, 28f, .9f, .7f, .25f, 210f), Rev("cave2", "Deep cave", .92f, .7f, 60f, 1f, .8f, .35f, 380f), Rev("church", "Church", .9f, .4f, 30f, 1f, .62f), Rev("hall", "Concert hall", .8f, .45f, 22f, 1f, .5f), Rev("echoroom", "Echo room", .5f, .3f, 12f, .8f, .4f, .45f, 260f), Rev("halldelay", "Hall delay", .75f, .5f, 90f, 1f, .5f, .4f, 420f), Rev("spring", "Spring reverb", .42f, .05f, 8f, .2f, .6f, .2f, 34f), Rev("studio", "Studio", .2f, .6f, 6f, .7f, .3f), Rev("arena", "Arena", .95f, .5f, 70f, 1f, .6f, .3f, 340f), Rev("canyon", "Canyon", .6f, .4f, 40f, 1f, .3f, .6f, 620f))

    class Voice(val id: String, val label: String, vararg val p: Pair<Int, Float>)
    val voices = listOf(
        Voice("kid", "Kid", PITCH to 5f, FORMANT to 3f), Voice("woman", "Woman", PITCH to 4f, FORMANT to 2f), Voice("man", "Man", PITCH to -4f, FORMANT to -2f), Voice("deep", "Deep", PITCH to -6f, FORMANT to -3f), Voice("chipmunk", "Chipmunk", PITCH to 9f, FORMANT to 6f), Voice("helium", "Helium", PITCH to 7f, FORMANT to 7f), Voice("duck", "Duck", PITCH to 4f, FORMANT to 6f, DRIVE to .12f, COMB_HZ to 420f, COMB to .3f), Voice("poppy", "Poppy", PITCH to 3f, FORMANT to 1f, CHO to .4f, CHO_R to 1.2f, CHO_D to .4f),
        Voice("robot", "Robot", COMB_HZ to 110f, COMB to .85f, RING_HZ to 50f, RING to .35f), Voice("robothi", "Robot high", PITCH to 4f, COMB_HZ to 220f, COMB to .85f), Voice("robotlo", "Robot low", PITCH to -5f, COMB_HZ to 70f, COMB to .85f), Voice("robotic", "Robotic voice", COMB_HZ to 146f, COMB to .8f, CRUSH to .25f), Voice("droid", "Droid", RING_HZ to 90f, RING to .7f, FLA to .4f, FLA_R to .6f, FLA_D to .5f, FLA_F to .5f), Voice("vocoder", "Synth voice", COMB_HZ to 98f, COMB to .9f, CHO to .6f, CHO_R to .5f, CHO_D to .5f),
        Voice("alien", "Alien", PITCH to 3f, RING_HZ to 160f, RING to .55f, FLA to .4f, FLA_R to .8f, FLA_D to .6f, FLA_F to .4f), Voice("space", "Space", FLA to .7f, FLA_R to .15f, FLA_D to .9f, FLA_F to .6f, ECHO to .3f, ECHO_MS to 300f, ECHO_F to .4f), Voice("spaceman", "Astronaut", LOW to 500f, HIGH to 3200f, DRIVE to .2f, CRUSH to .12f), Voice("radio", "Radio", LOW to 420f, HIGH to 3400f, DRIVE to .16f), Voice("mega", "Megaphone", LOW to 600f, HIGH to 4200f, DRIVE to .5f, ECHO to .12f, ECHO_MS to 90f, ECHO_F to .2f), Voice("phone", "Telephone", LOW to 380f, HIGH to 3000f, CRUSH to .18f),
        Voice("monster", "Monster", PITCH to -9f, FORMANT to -6f, DRIVE to .22f), Voice("evil", "Evil", PITCH to -7f, FORMANT to -2f, CHO to .5f, CHO_R to .3f, CHO_D to .7f), Voice("badguy", "Bad guy", PITCH to -5f, DRIVE to .1f), Voice("criminal", "Criminal", PITCH to -5f, FORMANT to -5f, HIGH to 5000f), Voice("growl", "Growl", PITCH to -4f, TREM_R to 34f, TREM to .6f, DRIVE to .4f), Voice("metal", "Death metal", PITCH to -8f, DRIVE to .7f),
        Voice("funny", "Funny", PITCH to 6f, TREM_R to 7f, TREM to .35f), Voice("confusion", "Confusion", FLA to .8f, FLA_R to 1.6f, FLA_D to 1f, FLA_F to .3f, CHO to .5f, CHO_R to 3f, CHO_D to .9f), Voice("illusion", "Illusion", CHO to .9f, CHO_R to .25f, CHO_D to 1f, ECHO to .25f, ECHO_MS to 180f, ECHO_F to .35f), Voice("twofaced", "Two-faced", PITCH to -3f, CHO to .9f, CHO_R to .1f, CHO_D to 1f), Voice("twovoices", "Two voices", CHO to 1f, CHO_R to .4f, CHO_D to .8f, ECHO to .5f, ECHO_MS to 38f),
        Voice("chorus", "Chorus", CHO to .8f, CHO_R to .8f, CHO_D to .5f), Voice("flanger", "Flanger", FLA to .8f, FLA_R to .3f, FLA_D to .7f, FLA_F to .6f), Voice("modulation", "Modulation", RING_HZ to 24f, RING to .6f), Voice("trill", "Trill", TREM_R to 11f, TREM to .7f), Voice("stutter", "Stutter", STUT_R to 5f, STUT to 1f), Voice("slicer", "Slicer", TREM_R to 8f, TREM to 1f, STUT_R to 4f, STUT to .5f), Voice("shortecho", "Short echo", ECHO to .5f, ECHO_MS to 130f, ECHO_F to .35f), Voice("extremeecho", "Extreme echo", ECHO to .8f, ECHO_MS to 420f, ECHO_F to .68f), Voice("lofi", "Lo-fi tape", CRUSH to .3f, HIGH to 6000f, CHO to .3f, CHO_R to .6f, CHO_D to .25f),
    )
    val motions = listOf("" to "Off", "manual" to "Manual", "lr" to "Left to right", "rl" to "Right to left", "fb" to "Front to back", "bf" to "Back to front", "orbit" to "Orbit")

    /** Fills [p] for an item at a moment. Returns true when values change over time and need refreshing every block. */
    fun fill(it: Item, rel: Long, p: FloatArray): Boolean {
        p.fill(0f); p[GL] = it.v("gl", rel); p[GR] = it.v("gr", rel); val pan = it.v("pan", rel); if (pan > 0) p[GL] *= 1 - pan else p[GR] *= 1 + pan
        p[NR] = it.v("nr", rel); p[HUM] = it.v("hum", rel); if (p[HUM] > 0) p[HUM_HZ] = if (it.p("humhz") > 55) 60f else 50f; p[ESS] = it.v("ess", rel); p[COMP] = it.v("comp", rel); p[PITCH] = it.v("pitch", rel)
        eqs.find { e -> e.id == it.eq }?.g?.forEachIndexed { i, g -> p[EQ + i] = g }; for (i in 0..9) p[EQ + i] = (p[EQ + i] + it.v("eq$i", rel)).coerceIn(-15f, 15f)
        voices.find { v -> v.id == it.voice }?.let { v -> val k = it.v("vc", rel); for ((i, x) in v.p) p[i] = when (i) { PITCH -> p[PITCH] + x * k; FORMANT -> x * k; RING, CHO, FLA, ECHO, DRIVE, CRUSH, TREM, COMB, STUT -> x * k; else -> x } }
        reverbs.find { r -> r.id == it.reverb }?.let { r -> val k = it.v("rev", rel) * 2; p[REV] = (r.mix * k).coerceAtMost(1f); p[REV_S] = r.size; p[REV_D] = r.damp; p[REV_P] = r.pre; p[REV_W] = r.width; if (r.echo > 0) { p[ECHO] = maxOf(p[ECHO], (r.echo * k).coerceAtMost(.9f)); p[ECHO_MS] = r.ms; p[ECHO_F] = maxOf(p[ECHO_F], .3f) } }
        if (it.spatial.isNotEmpty()) {
            val f = rel.toFloat() / it.dur.coerceAtLeast(1); p[SP] = 1f; p[SP_EL] = it.v("sp.el", rel); p[SP_DIST] = it.v("sp.d", rel); p[SP_OCC] = it.v("sp.o", rel); p[SP_SPR] = it.v("sp.s", rel)
            when (it.spatial) { "lr" -> p[SP_AZ] = -90 + 180 * f; "rl" -> p[SP_AZ] = 90 - 180 * f; "fb" -> { p[SP_AZ] = if (f < .5f) 0f else 180f; p[SP_DIST] += abs(f - .5f) * 8 }; "bf" -> { p[SP_AZ] = if (f < .5f) 180f else 0f; p[SP_DIST] += abs(f - .5f) * 8 }; "orbit" -> p[SP_AZ] = ((rel / 1e6f / 6f) % 1f) * 360 - 180; else -> p[SP_AZ] = it.v("sp.az", rel) }
            val room = it.v("sp.room", rel); if (room > 0 && it.reverb.isEmpty()) { p[REV] = room * .6f; p[REV_S] = .4f + room * .5f; p[REV_D] = .4f; p[REV_P] = 10 + room * 30; p[REV_W] = 1f }
            return true
        }
        return it.keys.keys.any { k -> k in LIVE }
    }
    private val LIVE = setOf("gl", "gr", "pan", "nr", "hum", "ess", "comp", "pitch", "rev", "vc") + (0..9).map { "eq$it" }
}
