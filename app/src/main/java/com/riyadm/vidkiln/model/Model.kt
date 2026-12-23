package com.riyadm.vidkiln.model

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import java.util.UUID

/** All times are microseconds. Positions are fractions of the canvas, so a project survives an aspect change. */
const val SEC = 1_000_000L

fun uid(): String = UUID.randomUUID().toString().take(8)

@Serializable enum class Kind {
    VIDEO, IMAGE, COLOR, TEXT, STICKER, DRAW, EFFECT, AUDIO, GROUP, NULL;
    val timed get() = this == VIDEO || this == AUDIO || this == GROUP
    val visual get() = this != AUDIO && this != EFFECT && this != NULL
}

@Serializable data class Src(
    val uri: String, val name: String = "", val w: Int = 0, val h: Int = 0, val rot: Int = 0, val dur: Long = 0,
    val video: Boolean = false, val audio: Boolean = false, val fps: Float = 0f, val size: Long = 0, val mime: String = "",
    val hdr: Boolean = false, val proxy: String? = null, val animated: Boolean = false,
    /** How the clip is see-through: "" not at all, "vp8", "vp9", "av1", "hevc" by its own alpha channel, "right", "left", "below", "above" by a matte on that side. */
    val alpha: String = "",
    /** Set when [uri] is a generated reversed copy, so reverse can be toggled off again. */
    val original: String? = null,
) {
    /** Display size after rotation. */
    val dw get() = if (rot % 180 == 0) w else h
    val dh get() = if (rot % 180 == 0) h else w
}

@Serializable data class Key(val t: Long, val v: Float, val e: String = "linear")
@Serializable data class CurvePt(val x: Float, val s: Float)
@Serializable data class Fx(val id: String, val uid: String = uid(), val on: Boolean = true)
@Serializable data class Anim(val id: String, val dur: Long = 700_000, val ease: String = "cubicout")
@Serializable data class Trans(val id: String, val dur: Long = 700_000, val color: Int = 0xFF000000.toInt(), val p: Float = .5f, val ease: String = "inout", val text: String = "")
@Serializable data class Marker(val t: Long, val name: String = "", val color: Int = 0)
@Serializable data class Word(val a: Long, val b: Long, val s: String)
/** Freehand or shape stroke in canvas fractions. */
@Serializable data class Stroke(val tool: String, val pts: List<Float>, val color: Int, val size: Float)

@Serializable data class Span(val a: Int, val b: Int, val color: Int)
@Serializable data class TextStyle(
    val text: String = "Text", val font: String = "", val size: Float = .09f, val color: Int = -1,
    val gradient: Int? = null, val gradAngle: Float = 90f, val align: Int = 1, val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false, val strike: Boolean = false,
    val caps: Boolean = false, val spacing: Float = 0f, val leading: Float = 1.1f, val curve: Float = 0f, val vertical: Boolean = false,
    val outline: Int? = null, val outlineW: Float = .08f, val shadow: Int? = null, val shadowBlur: Float = .12f, val shadowDist: Float = .06f, val shadowAngle: Float = 45f,
    val glow: Int? = null, val glowR: Float = .25f, val bg: Int? = null, val bgPad: Float = .25f, val bgRound: Float = .3f, val bgWide: Boolean = false,
    val wrap: Float = .86f, val spans: List<Span> = emptyList(),
    /** Word highlight for captions: none, color, box, scale, karaoke, single. */
    val hl: String = "none", val hlColor: Int = 0xFFFFC23D.toInt(), val wordsPerLine: Int = 0,
)

@Serializable data class MaskStroke(val pts: List<Float>, val size: Float, val add: Boolean = true)
@Serializable data class Mask(
    val shape: String = "none", val invert: Boolean = false, val path: List<Float> = emptyList(),
    /** Subject matte: "", "person" (live) or "matte" (pre-tracked file at [file]). */
    val ai: String = "", val file: String? = null, val strokes: List<MaskStroke> = emptyList(),
)

@Serializable data class Item(
    val id: String = uid(), val kind: Kind, val name: String = "", val start: Long = 0, val dur: Long = 3 * SEC, val lane: Int = 0,
    val src: Src? = null, val trimIn: Long = 0, val speed: Float = 1f, val curve: List<CurvePt> = emptyList(), val span: Long = 0,
    val keepPitch: Boolean = true, val smooth: String = "off",
    val props: Map<String, Float> = emptyMap(), val keys: Map<String, List<Key>> = emptyMap(),
    val text: TextStyle? = null, val sticker: String? = null, val strokes: List<Stroke> = emptyList(), val fill: String = "", val tint: Int? = null,
    val fx: List<Fx> = emptyList(), val lut: String? = null, val style: String? = null, val graphic: String? = null, val graphicText: String = "",
    /** When the title shows, counted from the start of the clip. Without an end it runs through the whole clip. After a cut both may lie outside the clip, so the title carries on. */
    val graphicA: Long = 0, val graphicB: Long? = null,
    val animIn: Anim? = null, val animOut: Anim? = null, val animLoop: Anim? = null, val trans: Trans? = null,
    val fit: String = "fit", val backdrop: String = "none", val backdropColor: Int = 0xFF000000.toInt(),
    val blend: String = "normal", val mask: Mask = Mask(), val keyColor: Int? = null,
    val shadowColor: Int = 0xFF000000.toInt(), val glowColor: Int = 0xFFFFC23D.toInt(), val outlineColor: Int = -1,
    val hidden: Boolean = false, val muted: Boolean = false, val locked: Boolean = false, val pinned: Boolean = false,
    val eq: String = "", val reverb: String = "", val voice: String = "", val spatial: String = "", val duck: Boolean = false, val loop: Boolean = false,
    val parent: String? = null, val maskBy: String? = null, val maskLuma: Boolean = false, val group: Project? = null, val caption: Boolean = false, val words: List<Word> = emptyList(),
    val stab: String? = null, val speech: String? = null, val mustReplace: Boolean = false,
) {
    val end get() = start + dur

    /** Source microseconds covered by this item. */
    val srcSpan: Long get() = if (curve.isNotEmpty()) span else (dur * speed.toDouble()).toLong()

    @Transient private var mapCache: SpeedMap? = null
    private fun speedMap(): SpeedMap = mapCache ?: SpeedMap(curve, span).also { mapCache = it }

    /** Source time for an item-relative time. */
    fun srcTime(rel: Long): Long = when {
        curve.isEmpty() -> trimIn + (rel * speed.toDouble()).toLong()
        else -> trimIn + speedMap().toSource(rel)
    }
    fun relTime(srcT: Long): Long = if (curve.isEmpty()) ((srcT - trimIn) / speed.toDouble()).toLong() else speedMap().toTimeline(srcT - trimIn)
    fun speedAt(rel: Long): Float = if (curve.isEmpty()) speed else speedMap().speedAt(rel)

    /** Value of a numeric property at an item-relative time. */
    fun v(id: String, rel: Long): Float {
        val k = keys[id]
        if (k.isNullOrEmpty()) return props[id] ?: Params.def(id)
        if (rel <= k.first().t) return k.first().v
        if (rel >= k.last().t) return k.last().v
        var i = 0
        while (i < k.size - 1 && k[i + 1].t <= rel) i++
        val a = k[i]; val b = k[i + 1]
        return a.v + (b.v - a.v) * Ease.eval(a.e, (rel - a.t).toFloat() / (b.t - a.t))
    }
    fun p(id: String): Float = props[id] ?: Params.def(id)
    fun has(id: String): Boolean = id in props || id in keys
    val label: String get() = name.ifEmpty { text?.text?.lineSequence()?.firstOrNull()?.take(24) ?: src?.name?.ifEmpty { null } ?: when (kind) {
        Kind.COLOR -> "Background"; Kind.STICKER -> "Sticker"; Kind.DRAW -> "Drawing"; Kind.EFFECT -> "Effect"; Kind.GROUP -> "Group"; Kind.NULL -> "Null object"; else -> kind.name.lowercase().replaceFirstChar { it.uppercase() } } }
}

/** Time remap table for a speed curve. Curve x is the fraction of the source span, s the speed there. */
class SpeedMap(pts: List<CurvePt>, private val span: Long) {
    private val n = 256
    private val time = DoubleArray(n + 1)
    private val sp = FloatArray(n + 1)
    val total: Long get() = time[n].toLong()

    init {
        val p = pts.sortedBy { it.x }
        for (i in 0..n) sp[i] = speed(p, i / n.toFloat())
        for (i in 1..n) time[i] = time[i - 1] + span.toDouble() / n * 2 / (sp[i] + sp[i - 1])
    }
    private fun speed(p: List<CurvePt>, x: Float): Float {
        if (p.isEmpty()) return 1f
        if (x <= p.first().x) return p.first().s.coerceIn(.1f, 16f)
        for (i in 0 until p.size - 1) if (x <= p[i + 1].x) {
            val f = ((x - p[i].x) / (p[i + 1].x - p[i].x).coerceAtLeast(1e-4f)); val e = f * f * (3 - 2 * f)
            return (p[i].s + (p[i + 1].s - p[i].s) * e).coerceIn(.1f, 16f)
        }
        return p.last().s.coerceIn(.1f, 16f)
    }
    private fun find(rel: Long): Pair<Int, Double> {
        var lo = 0; var hi = n
        while (hi - lo > 1) { val m = (lo + hi) / 2; if (time[m] <= rel) lo = m else hi = m }
        return lo to ((rel - time[lo]) / (time[hi] - time[lo]).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
    }
    fun toSource(rel: Long): Long { val (i, f) = find(rel); return ((i + f) / n * span).toLong() }
    fun speedAt(rel: Long): Float { val (i, f) = find(rel); return (sp[i] + (sp[i + 1] - sp[i]) * f).toFloat() }
    fun toTimeline(s: Long): Long {
        val x = (s.toDouble() / span.coerceAtLeast(1) * n).coerceIn(0.0, n.toDouble()); val i = x.toInt().coerceAtMost(n - 1)
        return (time[i] + (time[i + 1] - time[i]) * (x - i)).toLong()
    }
}

@Serializable data class Settings(
    val bg: Int = 0xFF000000.toInt(), val transparent: Boolean = false,
    val autoVolume: Boolean = true, val master: Float = 1f,
    val aIn: Long = 0, val aOut: Long = 0, val vIn: Long = 0, val vOut: Long = 0,
    val photoDur: Long = 4 * SEC, val layerDur: Long = 4 * SEC, val transDur: Long = 700_000, val photoMode: String = "fit",
    val snapScreen: Boolean = true, val snapTime: Boolean = true, val autoPin: Boolean = false, val grid: Boolean = false, val safe: Boolean = false,
    val landscapeUi: Boolean? = null,
)

@OptIn(ExperimentalSerializationApi::class) @Serializable data class Project(
    val id: String = uid(), val name: String = "Untitled", val created: Long = 0, val modified: Long = 0,
    val w: Int = 1080, val h: Int = 1920, val fps: Int = 30,
    val main: List<Item> = emptyList(), val layers: List<Item> = emptyList(), val audio: List<Item> = emptyList(),
    val markers: List<Marker> = emptyList(), val set: Settings = Settings(), val template: Boolean = false,
    /** Always written, so a later format can tell which defaults a file was saved with. */
    @EncodeDefault val version: Int = 1,
) {
    val aspect get() = w.toFloat() / h
    val mainEnd: Long get() = main.lastOrNull()?.end ?: 0

    /** The project runs to its last item, so overlays and music are never cut off. */
    val dur: Long by lazy(LazyThreadSafetyMode.PUBLICATION) { maxOf(mainEnd, layers.maxOfOrNull { it.end } ?: 0, audio.maxOfOrNull { it.end } ?: 0) }
    fun find(id: String?): Item? = if (id == null) null else main.find { it.id == id } ?: layers.find { it.id == id } ?: audio.find { it.id == id }
    val all: Sequence<Item> get() = main.asSequence() + layers + audio
    fun update(id: String, f: (Item) -> Item): Project = copy(main = main.swap(id, f), layers = layers.swap(id, f), audio = audio.swap(id, f)).laidOut()
    fun update(ids: Set<String>, f: (Item) -> Item): Project { fun List<Item>.m() = map { if (it.id in ids) f(it) else it }
return copy(main = main.m(), layers = layers.m(), audio = audio.m()).laidOut() }
    fun isMain(id: String) = main.any { it.id == id }
    fun isAudio(id: String) = audio.any { it.id == id }

    /** Recomputes main-track start times. Transitions overlap their two clips. */
    fun laidOut(): Project {
        var t = 0L; var changed = false
        val m = main.mapIndexed { i, it ->
            val next = main.getOrNull(i + 1)
            val tr = it.trans?.let { tr -> if (next == null) null else tr.copy(dur = tr.dur.coerceIn(0, minOf(it.dur, next.dur) * 45 / 100)) }
            val r = if (it.start != t || it.trans != tr) { changed = true; it.copy(start = t, trans = tr) } else it
            t = r.end - (tr?.dur ?: 0); r
        }
        return if (changed) copy(main = m) else this
    }

    /** Repairs values the editor never writes, so a damaged or hand-made file cannot crash or hang it. */
    private fun sane(): Project {
        val far = 360_000 * SEC; fun Float.ok() = isFinite()
        fun bad(l: List<Key>) = l.any { !it.v.ok() } || (1 until l.size).any { l[it].t < l[it - 1].t }
        fun Item.fix(): Item {
            val f = if (start in 0..far && dur in 1..far && trimIn >= 0 && lane in 0..999 && speed in .01f..100f && (curve.isEmpty() || span > 0 && curve.all { it.x.ok() && it.s.ok() }) && props.values.all { it.ok() } && keys.values.none(::bad) && text?.font?.startsWith("user:.") != true && text?.font?.let { it.startsWith("user:") && '/' in it } != true) this
            else copy(start = start.coerceIn(0, far), dur = dur.coerceIn(1, far), trimIn = trimIn.coerceAtLeast(0), lane = lane.coerceIn(0, 999), speed = if (speed.ok()) speed.coerceIn(.01f, 100f) else 1f, curve = if (span > 0) curve.filter { it.x.ok() && it.s.ok() } else emptyList(), props = props.filterValues { it.ok() }, keys = keys.mapValues { (_, l) -> l.filter { it.v.ok() }.sortedBy { it.t } }, text = text?.let { if (it.font.startsWith("user:.") || it.font.startsWith("user:") && '/' in it.font) it.copy(font = "") else it })
            return if (f.group == null) f else f.copy(group = f.group.sane())
        }
        return copy(w = w.coerceIn(16, 8192), h = h.coerceIn(16, 8192), fps = fps.coerceIn(1, 240), main = main.map { it.fix() }, layers = layers.map { it.fix() }, audio = audio.map { it.fix() })
    }

    companion object {
        /** Special floats are allowed: one stray NaN from a gesture must never make a project impossible to save. */
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; coerceInputValues = true; allowSpecialFloatingPointValues = true }
        fun parse(s: String): Project = json.decodeFromString(serializer(), s).sane().laidOut()
    }
    fun encode(): String = json.encodeToString(serializer(), this)
}

private fun List<Item>.swap(id: String, f: (Item) -> Item): List<Item> { val i = indexOfFirst { it.id == id }; return if (i < 0) this else toMutableList().also { it[i] = f(it[i]) } }
