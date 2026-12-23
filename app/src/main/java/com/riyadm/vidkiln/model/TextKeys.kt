package com.riyadm.vidkiln.model

import kotlin.math.roundToInt

/** Which of the newer keyframes the engine reads. The editor offers a diamond only where it has an effect. */
object Keyed {
    /** Text style values: the renderer and [com.riyadm.vidkiln.engine.Geometry] have to ask for [styled] instead of the plain style. */
    const val TEXT = true
    /** The ducking amount: the mixer has to read "dk.a" at the current time. */
    const val DUCK = true
}

/**
 * Text style values that change over time. A keyed value sits in [Item.keys] under "ts.<name>", next to position and size, so splitting,
 * trimming and dragging keyframes work on it unchanged. A color takes four keys, one per channel, which lets it fade evenly.
 */
object TextKeys {
    const val PRE = "ts."
    class Num(val param: Param, val get: (TextStyle) -> Float, val set: (TextStyle, Float) -> TextStyle) { val id get() = param.id }
    class Tone(val id: String, val label: String, val get: (TextStyle) -> Int?, val set: (TextStyle, Int) -> TextStyle) { val parts = listOf("a", "r", "g", "b").map { "$id.$it" } }

    private fun num(n: String, label: String, min: Float, max: Float, def: Float, unit: String = "", scale: Float = 100f, dec: Int = 0, get: (TextStyle) -> Float, set: (TextStyle, Float) -> TextStyle) = Num(Param(PRE + n, label, min, max, def, unit, scale, dec), get, set)
    val nums = listOf(
        num("size", "Text size", .015f, .6f, .09f, scale = 1000f, get = { it.size }) { s, v -> s.copy(size = v) }, num("space", "Letter spacing", -.1f, 1f, 0f, get = { it.spacing }) { s, v -> s.copy(spacing = v) },
        num("lead", "Line spacing", .6f, 2.5f, 1.1f, "×", 1f, 2, { it.leading }) { s, v -> s.copy(leading = v) }, num("wrap", "Text width", .1f, 1.5f, .86f, "%", get = { it.wrap }) { s, v -> s.copy(wrap = v) },
        num("gang", "Gradient angle", 0f, 360f, 90f, "°", 1f, get = { it.gradAngle }) { s, v -> s.copy(gradAngle = v) }, num("ow", "Outline width", .005f, .3f, .08f, dec = 1, get = { it.outlineW }) { s, v -> s.copy(outlineW = v) },
        num("sb", "Shadow softness", 0f, .6f, .12f, get = { it.shadowBlur }) { s, v -> s.copy(shadowBlur = v) }, num("sd", "Shadow distance", 0f, .5f, .06f, get = { it.shadowDist }) { s, v -> s.copy(shadowDist = v) },
        num("sa", "Shadow angle", 0f, 360f, 45f, "°", 1f, get = { it.shadowAngle }) { s, v -> s.copy(shadowAngle = v) }, num("gr", "Glow size", .03f, 1f, .25f, get = { it.glowR }) { s, v -> s.copy(glowR = v) },
        num("bp", "Box padding", 0f, 1f, .25f, get = { it.bgPad }) { s, v -> s.copy(bgPad = v) }, num("br", "Box roundness", 0f, 1f, .3f, get = { it.bgRound }) { s, v -> s.copy(bgRound = v) },
    )
    val tones = listOf(
        Tone("ts.col", "Text color", { it.color }) { s, c -> s.copy(color = c) }, Tone("ts.grad", "Gradient color", { it.gradient }) { s, c -> s.copy(gradient = c) }, Tone("ts.out", "Outline color", { it.outline }) { s, c -> s.copy(outline = c) },
        Tone("ts.shad", "Shadow color", { it.shadow }) { s, c -> s.copy(shadow = c) }, Tone("ts.glow", "Glow color", { it.glow }) { s, c -> s.copy(glow = c) }, Tone("ts.box", "Box color", { it.bg }) { s, c -> s.copy(bg = c) },
    )
    private val byId = nums.associateBy { it.id }; private val toneOf = tones.associateBy { it.id }
    fun num(id: String): Num = byId.getValue(id)
    fun tone(id: String): Tone = toneOf.getValue(id)

    private fun split(c: Int) = floatArrayOf((c ushr 24).toFloat(), (c shr 16 and 255).toFloat(), (c shr 8 and 255).toFloat(), (c and 255).toFloat())
    private fun join(f: (Int) -> Float): Int { fun b(k: Int) = f(k).roundToInt().coerceIn(0, 255)
        return (b(0) shl 24) or (b(1) shl 16) or (b(2) shl 8) or b(3) }

    fun any(i: Item): Boolean = i.keys.keys.any { it.startsWith(PRE) } || i.props.keys.any { it.startsWith(PRE) }
    /** The style at a moment of the item, with every keyed value filled in. Without any it is the plain style itself. */
    fun at(i: Item, rel: Long): TextStyle? {
        var s = i.text ?: return null; if (!any(i)) return s
        for (n in nums) if (i.has(n.id)) s = n.set(s, i.v(n.id, rel))
        for (t in tones) if (t.parts.any { i.has(it) }) { val was = split(t.get(s) ?: -1); s = t.set(s, join { k -> if (i.has(t.parts[k])) i.v(t.parts[k], rel) else was[k] }) }
        return s
    }

    /** Sets a number: at the playhead when it has keyframes, for the whole item otherwise. */
    fun set(i: Item, n: Num, rel: Long, v: Float): Item = if (i.keys[n.id].isNullOrEmpty()) i.copy(text = i.text?.let { n.set(it, v) }, props = i.props - n.id) else Edit.setValue(i, n.id, rel, v)
    fun set(i: Item, t: Tone, rel: Long, c: Int): Item { if (t.parts.all { i.keys[it].isNullOrEmpty() }) return i.copy(text = i.text?.let { t.set(it, c) }, props = i.props - t.parts.toSet()); val v = split(c); return t.parts.foldIndexed(i) { k, x, id -> Edit.setValue(if (x.keys[id] == null) Edit.addKey(x, id, rel, v[k]) else x, id, rel, v[k]) } }

    fun keyed(i: Item, ids: List<String>) = ids.any { !i.keys[it].isNullOrEmpty() }
    fun here(i: Item, ids: List<String>, rel: Long) = ids.any { id -> i.keys[id]?.any { kotlin.math.abs(it.t - rel) <= Edit.KEY_SNAP } == true }
    /** Adds a keyframe with the present value, or takes the one at [rel] away. The last value stays when none are left. */
    fun toggle(i: Item, ids: List<String>, rel: Long): Item {
        if (here(i, ids, rel)) return fold(ids.fold(i) { x, id -> Edit.removeKey(x, id, rel) }); val s = at(i, rel) ?: return i
        return ids.fold(i) { x, id -> val n = byId[id]; val t = tones.find { id in it.parts }; val v = n?.get?.invoke(s) ?: t?.let { split(it.get(s) ?: -1)[it.parts.indexOf(id)] } ?: return@fold x; Edit.addKey(x, id, rel, v) }
    }
    /** Moves values left behind by removed keyframes back into the style. */
    fun fold(i: Item): Item { val loose = i.props.keys.filter { it.startsWith(PRE) }; if (loose.isEmpty()) return i; val s = at(i.copy(keys = i.keys.filterKeys { !it.startsWith(PRE) }), 0); return i.copy(text = s, props = i.props - loose.toSet()) }
    /** Drops the keyframes of [ids], for when their value is switched off or replaced. */
    fun drop(i: Item, ids: Collection<String> = (i.keys.keys + i.props.keys).filter { it.startsWith(PRE) }): Item = i.copy(keys = i.keys - ids.toSet(), props = i.props - ids.toSet())
    /** What the keyframe list calls a property. The four channels of a color share one name. */
    fun label(id: String): String? = byId[id]?.param?.label ?: tones.find { id in it.parts }?.label
}

/** The text style as it looks at [rel]. This is what the renderer has to draw and measure. */
fun Item.styled(rel: Long): TextStyle? = TextKeys.at(this, rel)

/** Turning a clip's fades into points on its volume line, where each point can be moved and eased like any other keyframe. */
object Fades {
    fun has(i: Item) = i.p("fi") > 0 || i.p("fo") > 0
    /** Gain of the fades alone at [r], as the mixer applies it. */
    private fun gain(i: Item, r: Long, fi: Long, fo: Long): Float { var g = 1f; if (fi > 0 && r < fi) g *= r.toFloat() / fi; if (fo > 0 && r > i.dur - fo) g *= ((i.dur - r).toFloat() / fo).coerceAtLeast(0f); return g }
    fun toKeys(i: Item): Item {
        if (!has(i)) return i; val fi = (i.p("fi") * 1e6f).toLong(); val fo = (i.p("fo") * 1e6f).toLong(); val old = i.keys["vol"].orEmpty(); val inEnd = fi.coerceAtMost(i.dur); val outStart = (i.dur - fo).coerceAtLeast(0)
        val t = sortedSetOf(0L, i.dur); if (fi > 0) t += inEnd; if (fo > 0) t += outStart; old.forEach { k -> if (k.t in 0..i.dur) t += k.t }
        // Where a fade runs over a moving volume, or two fades overlap, the product is curved, so it gets a few points of its own.
        val curvedIn = fi > 0 && (old.any { it.t in 1 until inEnd } || old.isNotEmpty() && i.v("vol", 0) != i.v("vol", inEnd) || fo > 0 && outStart < inEnd); val curvedOut = fo > 0 && (old.any { it.t in outStart + 1 until i.dur } || old.isNotEmpty() && i.v("vol", outStart) != i.v("vol", i.dur) || fi > 0 && outStart < inEnd)
        for (k in 1..5) { if (curvedIn) t += inEnd * k / 6; if (curvedOut) t += outStart + (i.dur - outStart) * k / 6 }
        val times = ArrayList<Long>(); for (x in t) if (times.isEmpty() || x - times.last() > Edit.KEY_SNAP) times += x else if (x == i.dur && times.size > 1) times[times.lastIndex] = x
        val keys = times.map { x -> val inFade = x < inEnd && fi > 0 || x >= outStart && fo > 0; Key(x, i.v("vol", x) * gain(i, x, fi, fo), if (inFade) "linear" else old.lastOrNull { it.t <= x }?.e ?: "linear") }
        return i.copy(keys = i.keys + ("vol" to keys), props = i.props - setOf("fi", "fo", "vol"))
    }
}
