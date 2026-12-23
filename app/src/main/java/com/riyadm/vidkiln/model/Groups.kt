package com.riyadm.vidkiln.model

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Takes a group apart so that nothing on screen moves: the group's place, size, turn, opacity, volume, trim and speed pass on to its members. */
object Groups {
    /** True when the group carries something its members cannot take over: effects, colour, masks, keyframes or a speed curve. */
    fun loses(g: Item) = g.fx.isNotEmpty() || g.lut != null || g.keys.values.any { it.isNotEmpty() } || g.curve.isNotEmpty() || g.mask.shape != "none" || g.mask.ai.isNotEmpty() || g.animIn != null || g.animOut != null || g.animLoop != null || g.blend != "normal"

    fun open(p: Project, id: String): Project {
        val g = p.find(id) ?: return p; val q = g.group ?: return p; val main = p.isMain(id); val at = p.main.indexOfFirst { it.id == id }; val ids = q.all.associate { it.id to uid() }
        val sp = if (g.dur > 0) g.srcSpan.toDouble() / g.dur else 1.0; val from = g.trimIn; val to = g.trimIn + g.srcSpan
        /** The part of a member that the group shows, on the project's clock. Null when it falls outside. */
        fun part(i: Item): Item? {
            val a = max(i.start, from); val b = min(i.end, to); if (b - a < Edit.MIN * sp) return null
            val c = with(Edit) { if (a > i.start || b < i.end) i.sub(a - i.start, b - i.start) else i }; val s = g.start + ((a - from) / sp).toLong()
            return with(Edit) { c.cloned() }.copy(id = ids.getValue(i.id), parent = i.parent?.let(ids::get), maskBy = i.maskBy?.let(ids::get), start = s, dur = ((b - a) / sp).toLong().coerceAtLeast(Edit.MIN), speed = if (i.kind.timed && i.curve.isEmpty()) (c.speed * sp).toFloat() else c.speed, keys = c.keys.mapValues { (_, k) -> k.map { it.copy(t = (it.t / sp).toLong()) } }, words = c.words.map { it.copy(a = (it.a / sp).toLong(), b = (it.b / sp).toLong()) }, trans = null, muted = c.muted || g.muted, hidden = c.hidden || g.hidden).let { x -> if (x.parent != null) x else place(x, g, p.w.toFloat(), p.h.toFloat()) }
        }
        var out = Edit.delete(p, setOf(id)); val m = q.main.mapNotNull(::part)
        if (main && m.isNotEmpty()) { val tr = q.main.associate { ids.getValue(it.id) to it.trans }; out = Edit.addMain(out, m.mapIndexed { k, i -> i.copy(trans = if (k == m.lastIndex) g.trans else tr[i.id]?.let { t -> t.copy(dur = (t.dur / sp).toLong()) }) }, at) } else m.forEach { out = Edit.addLayer(out, it) }
        q.layers.sortedBy { it.lane }.mapNotNull(::part).forEach { out = Edit.addLayer(out, it) }; q.audio.mapNotNull(::part).forEach { out = Edit.addAudio(out, it) }
        return out.laidOut()
    }

    /** Applies the group's pose on top of a member's own. */
    private fun place(i: Item, g: Item, w: Float, h: Float): Item {
        val gv = g.p("vol"); var o = i; if (gv != 1f) o = o.scaled("vol", gv); if (i.kind == Kind.AUDIO) return o
        val gx = g.p("x"); val gy = g.p("y"); val gs = g.p("scale"); val r = g.p("rot"); val ga = g.p("alpha"); if (gx == 0f && gy == 0f && gs == 1f && r == 0f && ga == 1f) return o
        val cs = cos(r * PI / 180).toFloat() * gs; val sn = sin(r * PI / 180).toFloat() * gs
        fun nx(x: Float, y: Float) = gx + (cs * x * w - sn * y * h) / w
        fun ny(x: Float, y: Float) = gy + (sn * x * w + cs * y * h) / h
        val times = (i.keys["x"].orEmpty() + i.keys["y"].orEmpty()).sortedBy { it.t }.distinctBy { it.t }
        o = if (times.isEmpty()) o.copy(props = o.props + ("x" to nx(i.p("x"), i.p("y"))) + ("y" to ny(i.p("x"), i.p("y")))) else o.copy(keys = o.keys + ("x" to times.map { it.copy(v = nx(i.v("x", it.t), i.v("y", it.t))) }) + ("y" to times.map { it.copy(v = ny(i.v("x", it.t), i.v("y", it.t))) }))
        o = o.scaled("scale", gs).scaled("alpha", ga); return if (r == 0f) o else o.copy(props = o.props + ("rot" to i.p("rot") + r), keys = o.keys["rot"]?.let { k -> o.keys + ("rot" to k.map { it.copy(v = it.v + r) }) } ?: o.keys)
    }
    private fun Item.scaled(id: String, f: Float) = copy(props = props + (id to p(id) * f), keys = keys[id]?.let { k -> keys + (id to k.map { it.copy(v = it.v * f) }) } ?: keys)
}
