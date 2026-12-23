package com.riyadm.vidkiln.engine

import com.riyadm.vidkiln.model.Ease
import com.riyadm.vidkiln.model.Item
import com.riyadm.vidkiln.model.Kind
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/** Transform offsets produced by an animation. Distances are canvas fractions. */
class Pose {
    var dx = 0f; var dy = 0f; var sx = 1f; var sy = 1f; var rot = 0f; var rx = 0f; var ry = 0f; var alpha = 1f
    var w0 = 0f; var w1 = 0f; var w2 = 1f; var w3 = 1f; var blur = 0f; var split = 0f
    /** Fraction of strokes drawn, for drawings. */
    var draw = 1f
    fun scale(s: Float) { sx *= s; sy *= s }
}

/** Per-letter (or word) state for text animations. */
class Unit2 { var dx = 0f; var dy = 0f; var s = 1f; var rot = 0f; var a = 1f; var tint = 0f }

class AnimDef(val id: String, val label: String, val text: Boolean = false, val draw: Boolean = false, val word: Boolean = false)

object Anims {
    val ins = listOf(
        AnimDef("fade", "Fade"), AnimDef("pop", "Pop"), AnimDef("slider", "Slide right"), AnimDef("slidel", "Slide left"), AnimDef("slideu", "Slide up"), AnimDef("slided", "Slide down"),
        AnimDef("spincw", "Clockwise"), AnimDef("spinccw", "Counter-clockwise"), AnimDef("drop", "Drop"), AnimDef("scaleup", "Scale up"), AnimDef("scaledown", "Scale down"),
        AnimDef("wiper", "Wipe right"), AnimDef("wipel", "Wipe left"), AnimDef("wipeu", "Wipe up"), AnimDef("wiped", "Wipe down"),
        AnimDef("popout", "Pop outward"), AnimDef("popdown", "Pop down"), AnimDef("popup", "Pop up"), AnimDef("popopen", "Pop open"),
        AnimDef("enteru", "Enter slide up"), AnimDef("enterd", "Enter slide down"), AnimDef("enterl", "Enter slide left"), AnimDef("enterr", "Enter slide right"),
        AnimDef("stamp", "Rubber stamp"), AnimDef("bounce", "Bounce in"), AnimDef("elastic", "Elastic"), AnimDef("flipx", "Flip up"), AnimDef("flipy", "Flip side"), AnimDef("swing", "Swing"), AnimDef("roll", "Roll in"), AnimDef("blur", "Blur in"), AnimDef("glitch", "Glitch in"), AnimDef("center", "Reveal from center"),
        AnimDef("letters", "Letter by letter", true), AnimDef("type", "Typewriter", true), AnimDef("converge", "Converge", true), AnimDef("burst", "Burst", true), AnimDef("lrise", "Letters rise", true), AnimDef("ldrop", "Letters drop", true), AnimDef("lpop", "Letters pop", true), AnimDef("lspin", "Letters spin", true), AnimDef("lrandom", "Random letters", true), AnimDef("lwave", "Letter wave", true), AnimDef("wfade", "Word by word", true, word = true), AnimDef("wpop", "Words pop", true, word = true),
        AnimDef("stroke", "Draw by stroke", draw = true), AnimDef("order", "Draw in order", draw = true),
    )
    val outs = listOf(
        AnimDef("fade", "Fade"), AnimDef("slider", "Slide right"), AnimDef("slidel", "Slide left"), AnimDef("slideu", "Slide up"), AnimDef("slided", "Slide down"),
        AnimDef("spincw", "Clockwise"), AnimDef("spinccw", "Counter-clockwise"), AnimDef("scaleup", "Scale up"), AnimDef("scaledown", "Scale down"),
        AnimDef("wiper", "Wipe right"), AnimDef("wipel", "Wipe left"), AnimDef("wipeu", "Wipe up"), AnimDef("wiped", "Wipe down"),
        AnimDef("popopen", "Snap closed"), AnimDef("popout", "Snap inward"), AnimDef("popup", "Snap up"), AnimDef("popdown", "Snap down"),
        AnimDef("enteru", "Exit slide up"), AnimDef("enterd", "Exit slide down"), AnimDef("enterl", "Exit slide left"), AnimDef("enterr", "Exit slide right"),
        AnimDef("bounce", "Bounce out"), AnimDef("flipx", "Flip away"), AnimDef("flipy", "Flip side"), AnimDef("roll", "Roll out"), AnimDef("blur", "Blur out"), AnimDef("glitch", "Glitch out"), AnimDef("center", "Close to center"),
        AnimDef("converge", "Diverge", true), AnimDef("burst", "Explode", true), AnimDef("letters", "Letter by letter", true), AnimDef("type", "Backspace", true), AnimDef("ldrop", "Letters fall", true), AnimDef("lrandom", "Random letters", true), AnimDef("wfade", "Word by word", true, word = true),
        AnimDef("stroke", "Erase by stroke", draw = true), AnimDef("order", "Erase in order", draw = true),
    )
    val loops = listOf(
        AnimDef("blinks", "Blink slow"), AnimDef("blinkf", "Blink fast"), AnimDef("flicker", "Flicker"), AnimDef("pulse", "Pulse"), AnimDef("jitter", "Jitter"), AnimDef("floating", "Floating"), AnimDef("drifting", "Drifting"), AnimDef("squish", "Squishing"),
        AnimDef("cw", "Spin clockwise"), AnimDef("ccw", "Spin counter-clockwise"), AnimDef("ring", "Ring"), AnimDef("bounce", "Bounce"), AnimDef("heart", "Heartbeat"), AnimDef("sway", "Sway"), AnimDef("breathe", "Breathe"), AnimDef("wiggle", "Wiggle"), AnimDef("flip", "Card flip"), AnimDef("orbit", "Orbit"), AnimDef("sparkle", "Sparkle"),
        AnimDef("fountain", "Fountain", true), AnimDef("rain", "Rain", true), AnimDef("wave", "Wave", true), AnimDef("dance", "Dance", true), AnimDef("colorwave", "Color wave", true), AnimDef("swap", "Word swap", true, word = true),
    )
    fun loop(id: String?) = loops.find { it.id == id }

    private fun h(n: Int, s: Int = 0): Float { val v = sin((n * 127.1 + s * 311.7)) * 43758.5453; return (v - kotlin.math.floor(v)).toFloat() }

    /** Whole-item pose from in, out and overall animations plus free-running motion. */
    fun pose(it: Item, rel: Long, isText: Boolean, isDraw: Boolean): Pose {
        val p = Pose()
        it.animIn?.let { a -> val d = minOf(a.dur, it.dur); if (rel < d) edge(p, a.id, Ease.eval(a.ease, rel.toFloat() / d), rel.toFloat() / d, isText, isDraw, false) }
        it.animOut?.let { a -> val d = minOf(a.dur, it.dur); val r = it.dur - rel; if (r < d) edge(p, a.id, Ease.eval(a.ease, r.toFloat() / d), r.toFloat() / d, isText, isDraw, true) }
        it.animLoop?.let { a -> cycle(p, a.id, rel / 1e6f, a.dur / 1e6f, it.v("lv", rel) * 2, isText) }
        return p
    }

    /** e runs 0 (hidden) to 1 (in place). */
    private fun edge(p: Pose, id: String, e: Float, raw: Float, text: Boolean, draw: Boolean, out: Boolean) {
        val q = 1 - e; val quick = (raw * 3).coerceAtMost(1f)
        val def = ins.find { it.id == id } ?: outs.find { it.id == id }
        if (def != null && def.text && text) return
        if (def != null && def.draw && draw) { p.draw = raw; return }
        when (id) {
            "fade", "wfade" -> p.alpha *= raw
            "pop", "lpop", "wpop" -> { p.scale(Ease.eval("backout", raw).coerceAtLeast(0f)); p.alpha *= quick }
            "slider", "enterr" -> { p.dx += (if (out) 1f else -1f) * q * (if (id == "slider") 1.2f else .25f); if (id == "enterr") p.alpha *= raw }
            "slidel", "enterl" -> { p.dx += (if (out) -1f else 1f) * q * (if (id == "slidel") 1.2f else .25f); if (id == "enterl") p.alpha *= raw }
            "slideu", "enteru", "lrise" -> { p.dy += (if (out) -1f else 1f) * q * (if (id == "slideu") 1.2f else .18f); if (id != "slideu") p.alpha *= raw }
            "slided", "enterd" -> { p.dy += (if (out) 1f else -1f) * q * (if (id == "slided") 1.2f else .18f); if (id == "enterd") p.alpha *= raw }
            "spincw" -> { p.rot -= q * 360; p.scale(max(.02f, e)); p.alpha *= quick }
            "spinccw", "lspin" -> { p.rot += q * 360; p.scale(max(.02f, e)); p.alpha *= quick }
            "drop", "ldrop" -> p.dy -= (1 - Ease.eval("bounce", raw)) * 1.1f
            "bounce" -> { p.scale(Ease.eval("bounce", raw).coerceAtLeast(.02f)) }
            "elastic" -> p.scale(Ease.eval("elastic", raw).coerceAtLeast(.02f))
            "scaleup" -> { p.scale(max(.01f, e)) }
            "scaledown" -> { p.scale(1 + q * 2.4f); p.alpha *= raw }
            "wiper" -> if (out) p.w0 = q else p.w2 = e
            "wipel" -> if (out) p.w2 = e else p.w0 = q
            "wipeu" -> if (out) p.w3 = e else p.w1 = q
            "wiped" -> if (out) p.w1 = q else p.w3 = e
            "center" -> { p.w0 = q * .5f; p.w2 = 1 - q * .5f }
            "popout" -> { p.scale(max(.01f, Ease.eval("backout", raw))) }
            "popdown" -> { p.sy *= max(.01f, Ease.eval("backout", raw)); p.dy -= q * .06f }
            "popup" -> { p.sy *= max(.01f, Ease.eval("backout", raw)); p.dy += q * .06f }
            "popopen" -> p.sx *= max(.01f, Ease.eval("backout", raw))
            "stamp" -> { p.scale(1 + (1 - (raw * 2.2f).coerceAtMost(1f)).pow(2) * 2.6f); p.alpha *= quick; if (raw > .45f) { val k = exp(-9 * (raw - .45f)); p.rot += sin(raw * 60) * 2.5f * k } }
            "flipx" -> { p.rx += q * 90; p.alpha *= quick }
            "flipy" -> { p.ry += q * 90; p.alpha *= quick }
            "swing" -> { p.rot += cos(raw * PI.toFloat() * 3.5f) * 38 * (1 - raw); p.alpha *= quick }
            "roll" -> { p.dx -= q * 1.1f; p.rot -= q * 300 }
            "blur" -> { p.blur = q; p.alpha *= raw }
            "glitch" -> { val k = (raw * 14).toInt(); if (raw < 1) { p.dx += (h(k) - .5f) * .16f * (1 - raw); p.sx *= 1 + (h(k, 2) - .5f) * .5f * (1 - raw); p.split = (1 - raw); if (h(k, 5) > raw + .35f) p.alpha = 0f } }
            "converge", "burst", "lwave", "letters", "type", "lrandom", "stroke", "order" -> p.alpha *= raw
        }
    }

    private fun cycle(p: Pose, id: String, t: Float, period: Float, k: Float, text: Boolean) {
        val w = 2 * PI.toFloat() * t / period.coerceAtLeast(.1f); val s = sin(w)
        if (loop(id)?.text == true && text) return
        when (id) {
            "blinks" -> p.alpha *= if (sin(w * .5f) >= 0) 1f else 1 - k.coerceAtMost(1f)
            "blinkf" -> p.alpha *= if (sin(w * 2) >= 0) 1f else 1 - k.coerceAtMost(1f)
            "flicker" -> p.alpha *= 1 - k.coerceAtMost(1f) * .8f * h((t * 18 / period.coerceAtLeast(.2f)).toInt()).let { if (it > .6f) it else 0f }
            "pulse" -> p.scale(1 + s * .1f * k)
            "jitter" -> { val i = (t * 20).toInt(); p.dx += (h(i) - .5f) * .02f * k; p.dy += (h(i, 1) - .5f) * .02f * k; p.rot += (h(i, 2) - .5f) * 5 * k }
            "floating" -> p.dy += s * .022f * k
            "drifting" -> { p.dx += sin(w * .6f) * .035f * k; p.dy += cos(w * .43f) * .025f * k }
            "squish" -> { p.sx *= 1 + s * .13f * k; p.sy *= 1 - s * .13f * k }
            "cw", "rain" -> if (id == "cw") p.rot += t / period * 360 else p.dy += ((t / period) % 1f) * .1f
            "ccw" -> p.rot -= t / period * 360
            "ring" -> p.rot += sin(w * 5) * 14 * k * max(0f, 1 - ((t / period) % 1f) * 2)
            "bounce", "fountain" -> p.dy -= abs(sin(w * .5f)) * .06f * k
            "heart" -> { val f = (t / period) % 1f; p.scale(1 + k * .16f * (exp(-60 * (f - .1f).pow(2)) + .7f * exp(-60 * (f - .32f).pow(2)))) }
            "sway", "wave", "dance" -> p.rot += s * 9 * k
            "breathe" -> { p.scale(1 + s * .05f * k); p.alpha *= 1 - (.5f - .5f * s) * .3f * k.coerceAtMost(1f) }
            "wiggle" -> p.rot += sin(w * 3) * 4 * k
            "flip" -> p.ry += t / period * 360
            "orbit" -> { p.dx += cos(w) * .045f * k; p.dy += s * .045f * k }
            "sparkle", "colorwave", "swap" -> p.alpha *= 1 - .35f * k.coerceAtMost(1f) * (.5f + .5f * sin(w * 2.3f))
        }
    }

    /** Letters can only move on straight lines of text; text on an arc uses the whole-item version of the same animation. */
    fun perLetter(it: Item): Boolean = it.kind == Kind.TEXT && abs(it.text?.curve ?: 0f) <= .01f
    /** How far, in font sizes, letters reach outside the text box right now, sideways and up or down. */
    fun reach(it: Item, rel: Long): Pair<Float, Float> {
        var x = 0f; var y = 0f; val n = it.text?.text?.length ?: 0
        fun add(id: String, f: Float) { val g = 1 - Ease.eval("cubicout", f)
            when (id) { "burst" -> { x = max(x, 4.5f * g + .5f); y = max(y, 4.5f * g + .5f) }; "converge" -> x = max(x, minOf(8f, n * .45f * g)); "lrise" -> y = max(y, 1.1f); "ldrop" -> y = max(y, 2.2f); "lwave", "lspin" -> y = max(y, .5f) }
        }
        it.animIn?.let { a -> val d = minOf(a.dur, it.dur); if (rel < d) add(a.id, rel.toFloat() / d) }
        it.animOut?.let { a -> val d = minOf(a.dur, it.dur); val r = it.dur - rel; if (r < d) add(a.id, r.toFloat() / d) }
        val k = it.v("lv", rel) * 2
        when (it.animLoop?.id) { "wave" -> y = max(y, .22f * k); "dance" -> y = max(y, .3f * k + .1f); "fountain" -> { x = max(x, .5f * k); y = max(y, .9f * k) }; "rain" -> y = max(y, .8f * k) }
        return x to y
    }

    /** Does the item need per-letter drawing at this moment? */
    fun needsUnits(it: Item, rel: Long): Boolean = (it.animIn?.let { a -> rel < minOf(a.dur, it.dur) && ins.find { d -> d.id == a.id }?.text == true } == true) || (it.animOut?.let { a -> it.dur - rel < minOf(a.dur, it.dur) && outs.find { d -> d.id == a.id }?.text == true } == true) || loop(it.animLoop?.id)?.text == true
    fun wordUnits(it: Item, rel: Long): Boolean = (it.animIn?.let { a -> rel < minOf(a.dur, it.dur) && ins.find { d -> d.id == a.id }?.word == true } == true) || (it.animOut?.let { a -> it.dur - rel < minOf(a.dur, it.dur) && outs.find { d -> d.id == a.id }?.word == true } == true) || loop(it.animLoop?.id)?.word == true

    /** State of letter [i] of [n]. Offsets are in multiples of the font size. */
    fun unit(it: Item, rel: Long, i: Int, n: Int): Unit2 {
        val u = Unit2()
        it.animIn?.let { a -> val d = minOf(a.dur, it.dur); if (rel < d) letter(u, a.id, rel.toFloat() / d, i, n) }
        it.animOut?.let { a -> val d = minOf(a.dur, it.dur); val r = it.dur - rel; if (r < d) letter(u, a.id, r.toFloat() / d, if (a.id == "type" || a.id == "letters") i else n - 1 - i, n) }
        it.animLoop?.let { a ->
            val per = (a.dur / 1e6f).coerceAtLeast(.1f); val t = rel / 1e6f / per; val k = it.v("lv", rel) * 2; val w = 2 * PI.toFloat()
            when (a.id) {
                "wave" -> u.dy += sin(w * (t - i * .08f)) * .22f * k
                "dance" -> { u.dy -= abs(sin(w * (t * .5f + i * .25f))) * .3f * k; u.rot += sin(w * (t + i * .3f)) * 12 * k }
                "colorwave" -> u.tint = ((t - i * .06f) % 1f + 1) % 1f
                "fountain" -> { val f = ((t + h(i)) % 1f + 1) % 1f; u.dy += -(f * (1 - f)) * 4 * .9f * k; u.dx += (h(i, 1) - .5f) * f * k; u.a *= if (f > .9f) (1 - f) * 10 else 1f }
                "rain" -> { val f = ((t + h(i)) % 1f + 1) % 1f; u.dy += (f - .5f) * 1.6f * k; u.a *= sin(PI.toFloat() * f) }
                "swap" -> { val c = (rel.toFloat() / it.dur * n).toInt().coerceIn(0, n - 1); u.a = if (i == c) 1f else 0f }
            }
        }
        return u
    }
    private fun letter(u: Unit2, id: String, f: Float, i: Int, n: Int) {
        val spread = .65f; val at = if (n <= 1) 0f else i / (n - 1f) * spread; val x = ((f - at) / (1 - spread)).coerceIn(0f, 1f); val e = Ease.eval("cubicout", x)
        when (id) {
            "letters", "wfade" -> u.a *= x
            "type" -> u.a *= if (f * n >= i + .5f || f >= 1f) 1f else 0f
            "converge" -> { val g = Ease.eval("cubicout", f); u.dx += (1 - g) * (i - (n - 1) / 2f) * .9f; u.a *= f }
            "burst" -> { val g = 1 - Ease.eval("cubicout", f); u.dx += (h(i) - .5f) * 9 * g; u.dy += (h(i, 1) - .5f) * 9 * g; u.rot += (h(i, 2) - .5f) * 500 * g; u.a *= f }
            "lrise" -> { u.dy += (1 - e) * 1.1f; u.a *= x }
            "ldrop" -> { u.dy -= (1 - Ease.eval("bounce", x)) * 2.2f; u.a *= (x * 4).coerceAtMost(1f) }
            "lpop", "wpop" -> { u.s *= Ease.eval("backout", x).coerceAtLeast(0f); u.a *= (x * 4).coerceAtMost(1f) }
            "lspin" -> { u.rot += (1 - e) * 220; u.s *= e; u.a *= x }
            "lrandom" -> u.a *= if (f >= .1f + h(i) * .85f || f >= 1f) 1f else 0f
            "lwave" -> { u.dy += sin(x * PI.toFloat() * 2) * -.5f * (1 - x); u.a *= x }
        }
    }
}
