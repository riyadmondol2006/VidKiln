package com.riyadm.vidkiln.model

import kotlin.math.abs

/** Pure edit operations. Each returns a new project; nothing here touches Android. */
object Edit {
    const val MIN = 33_333L

    // ---- helpers ----
    /** Shifts keyframes when the item's start edge moves by [d], adding a key at the new edge so values do not jump. */
    private fun Item.shiftKeys(d: Long): Map<String, List<Key>> = if (keys.isEmpty() || d == 0L) keys else keys.mapValues { (id, k) ->
        val s = k.map { it.copy(t = it.t - d) }
        val before = s.filter { it.t < 0 }
        if (before.isEmpty() || s.any { it.t == 0L }) s.filter { it.t >= 0 } else listOf(Key(0, v(id, d), before.last().e)) + s.filter { it.t > 0 }
    }

    /** Words of the part between [a] and [b]. A word goes with the side that holds its middle, so a split never repeats or drops one. */
    private fun Item.shiftWords(a: Long, b: Long) = words.map { Word(it.a - a, it.b - a, it.s) }.filter { val m = (it.a + it.b) / 2; (a <= 0 || m >= 0) && (b >= dur || m < b - a) }
    /** Trims only hide words; the caption keeps its text so pulling the edge back restores it. */
    private fun Item.allWords(o: Item, d: Long) = copy(text = o.text, words = if (d == 0L) o.words else o.words.map { Word(it.a - d, it.b - d, it.s) })
    private fun TextStyle.part(n: String): TextStyle { val o = text.length - n.length; return copy(text = n, spans = if (text.startsWith(n)) spans.filter { it.b <= n.length } else if (text.endsWith(n)) spans.filter { it.a >= o }.map { it.copy(a = it.a - o, b = it.b - o) } else emptyList()) }

    /**
     * Speed points for the source part [f0]..[f1]. A cut inside a ramp samples the ramp, then speeds are scaled so the part lasts exactly [d].
     * Points stay at least .021 apart because the speed pad needs room to drag them.
     */
    private fun Item.cutCurve(f0: Float, f1: Float, part: Long, d: Long): List<CurvePt> {
        val m = SpeedMap(curve, span); val g = .021f * (f1 - f0); val mid = curve.filter { it.x >= f0 + g && it.x <= f1 - g }
        fun at(f: Float) = m.speedAt(m.toTimeline((f * span.toDouble()).toLong()))
        fun ramp(a: Float, b: Float): List<CurvePt> { val n = ((b - a) / g).toInt().coerceAtMost(12); if (n < 2) return emptyList(); val l = (0..n).map { val x = a + (b - a) * it / n; CurvePt(x, at(x)) }; return if (l.maxOf { it.s } - l.minOf { it.s } < .02f) emptyList() else l.subList(1, n) }
        val left = if (f0 > 0) ramp(f0, mid.firstOrNull()?.x ?: f1) else emptyList(); val right = if (f1 < .9999f && (mid.isNotEmpty() || left.isEmpty())) ramp(mid.lastOrNull()?.x ?: f0, f1) else emptyList()
        val c = (listOf(CurvePt(f0, at(f0))) + left + mid + right + CurvePt(f1, at(f1))).map { CurvePt((it.x - f0) / (f1 - f0), it.s) }
        val k = SpeedMap(c, part).total.toFloat() / d; return if (k > 0) c.map { it.copy(s = it.s * k) } else c
    }

    /** Ties a whole-clip title to its present time, so the parts of a clip carry it on instead of each starting it again. */
    fun Item.held(): Item = if (graphic == null || graphicB != null) this else copy(graphicA = 0, graphicB = dur)

    /** Keeps the part of an item between two item-relative times. */
    fun Item.sub(a: Long, b: Long): Item {
        val d = b - a
        val part = srcTime(b) - srcTime(a); val curveCut = if (curve.isEmpty() || span <= 0 || part <= 0) emptyList() else cutCurve((srcTime(a) - trimIn).toFloat() / span, (srcTime(b) - trimIn).toFloat() / span, part, d); val w = shiftWords(a, b)
        return copy(
            start = start + a, dur = d, trimIn = if (kind.timed) srcTime(a) else trimIn, curve = curveCut,
            span = if (curveCut.isEmpty()) 0 else part, keys = shiftKeys(a), words = w, graphicA = if (graphicB == null) 0 else graphicA - a, graphicB = graphicB?.minus(a),
            text = if (caption && w.isNotEmpty() && w.size < words.size) text?.part(w.joinToString(" ") { it.s }) else text,
        )
    }

    /**
     * After a main-track change, moves unpinned layers and audio along with the clip they sit on. Items over a removed clip keep their spacing.
     * [heir] maps a replaced clip to the clip that now holds it and the offset inside that clip.
     */
    fun ripple(old: Project, new: Project, heir: Map<String, Pair<String, Long>> = emptyMap()): Project {
        val laid = new.laidOut()
        if (old.main.isEmpty() || laid.main.isEmpty()) return laid
        val now = laid.main.associateBy { it.id }; val wide = minOf(old.mainEnd, old.main.getOrNull(2)?.start ?: Long.MAX_VALUE)
        fun move(it: Item): Item {
            if (it.pinned || it.start == 0L && it.end >= wide) return it // Music and titles that run through the project stay at its start.
            if (it.start >= old.mainEnd) return it.copy(start = (it.start + laid.mainEnd - old.mainEnd).coerceAtLeast(0))
            val host = old.main.lastOrNull { m -> m.start <= it.start } ?: return it; val (id, off) = heir[host.id] ?: (host.id to 0L)
            val at = now[id]?.let { h -> h.start + off } ?: old.main.dropWhile { m -> m.id != host.id }.drop(1).firstNotNullOfOrNull { m -> now[m.id] }?.start ?: laid.mainEnd
            return it.copy(start = (at + it.start - host.start).coerceAtLeast(0))
        }
        return laid.copy(layers = settle(laid.layers.map(::move)), audio = settle(laid.audio.map(::move)))
    }

    /** Resolves overlaps inside a lane by pushing later items to a free lane. */
    fun settle(items: List<Item>): List<Item> {
        val out = ArrayList<Item>(items.size); var hit = false
        for (it in items.sortedWith(compareBy({ it.lane }, { it.start }))) {
            var l = it.lane
            while (out.any { o -> o.lane == l && o.start < it.end && it.start < o.end }) l++
            out += if (l == it.lane) it else it.copy(lane = l).also { hit = true }
        }
        return if (hit) out else items
    }

    /** Stores a changed item. The main track ripples; elsewhere later items in the lane make room. */
    fun place(p: Project, id: String, n: Item): Project { val q = p.update(id) { n }; return if (p.isMain(id)) ripple(p, q) else q.copy(layers = settle(q.layers), audio = settle(q.audio)) }

    /** Lane for an item so it does not collide: the lowest free lane at or above [from]. */
    fun freeLane(items: List<Item>, start: Long, end: Long, from: Int = 0, ignore: String? = null): Int {
        var l = from
        while (items.any { it.id != ignore && it.lane == l && it.start < end && start < it.end }) l++
        return l
    }
    private fun List<Item>.compactLanes(): List<Item> { val used = map { it.lane }.distinct().sorted().withIndex().associate { it.value to it.index }; return map { it.copy(lane = used.getValue(it.lane)) } }

    // ---- insert ----
    fun addMain(p: Project, items: List<Item>, at: Int = p.main.size): Project = ripple(p, p.copy(main = p.main.toMutableList().apply { addAll(at.coerceIn(0, size), items) }))

    /** Index at which a clip inserted at time [t] should land: nearest cut. */
    fun insertIndex(p: Project, t: Long): Int { val i = p.main.indexOfFirst { t < it.end }; return if (i < 0) p.main.size else if (t - p.main[i].start < p.main[i].dur / 2) i else i + 1 }

    fun addLayer(p: Project, it: Item): Project {
        val lane = p.layers.maxOfOrNull { o -> if (o.start < it.end && it.start < o.end) o.lane + 1 else 0 } ?: 0
        return p.copy(layers = p.layers + it.copy(lane = lane, pinned = it.pinned || p.set.autoPin))
    }
    fun addAudio(p: Project, it: Item): Project = p.copy(audio = p.audio + it.copy(lane = freeLane(p.audio, it.start, it.end)))

    // ---- remove and duplicate ----
    fun delete(p: Project, ids: Set<String>): Project {
        val n = p.copy(main = p.main.filter { it.id !in ids }, layers = p.layers.filter { it.id !in ids }.compactLanes(), audio = p.audio.filter { it.id !in ids }.compactLanes())
        return unlink(if (n.main.size != p.main.size) ripple(p, n) else n, ids)
    }
    /** Clears parent and mask links to items that are gone. */
    private fun unlink(p: Project, ids: Set<String>): Project { val s = p.all.filter { it.parent in ids || it.maskBy in ids }.map { it.id }.toSet(); return if (s.isEmpty()) p else p.update(s) { it.copy(parent = it.parent?.takeIf { q -> q !in ids }, maskBy = it.maskBy?.takeIf { q -> q !in ids }) } }

    fun Item.cloned(): Item {
        val map = fx.associate { it.uid to uid() }
        fun String.re(): String { if (!startsWith("fx.")) return this; val s = split("."); return "fx.${map[s[1]] ?: s[1]}.${s.drop(2).joinToString(".")}" }
        return copy(id = uid(), fx = fx.map { it.copy(uid = map.getValue(it.uid)) }, props = props.mapKeys { it.key.re() }, keys = keys.mapKeys { it.key.re() })
    }

    /** The same project with new ids everywhere, links between its items included. */
    private fun fresh(p: Project): Project { val ids = p.all.associate { it.id to uid() }; fun List<Item>.re() = map { it.cloned().copy(id = ids.getValue(it.id), parent = ids[it.parent], maskBy = ids[it.maskBy], speech = ids[it.speech]) }
        return p.copy(main = p.main.re(), layers = p.layers.re(), audio = p.audio.re()) }

    fun duplicate(p: Project, ids: Set<String>, at: Long? = null): Pair<Project, Set<String>> {
        var out = p; val made = LinkedHashSet<String>(); val link = HashMap<String, String>()
        val base = p.all.filter { it.id in ids && !p.isMain(it.id) }.minOfOrNull { it.start } ?: 0
        for (id in ids) {
            val it = p.find(id) ?: continue; val c = it.cloned(); made += c.id; link[id] = c.id
            out = when {
                p.isMain(id) -> addMain(out, listOf(c), out.main.indexOfFirst { m -> m.id == id } + 1)
                p.isAudio(id) -> addAudio(out, c.copy(start = if (at != null) at + it.start - base else it.end))
                else -> addLayer(out, c.copy(start = if (at != null) at + it.start - base else it.start))
            }
        }
        return out.update(made) { c -> c.copy(parent = link[c.parent] ?: c.parent, maskBy = link[c.maskBy] ?: c.maskBy) } to made
    }

    /** Copies (or moves) a main clip into a layer at the same time. */
    fun toLayer(p: Project, id: String, move: Boolean): Pair<Project, String> {
        val it = p.main.find { m -> m.id == id } ?: return p to id
        val c = (if (move) it else it.cloned()).copy(trans = null, props = it.props + ("scale" to (it.props["scale"] ?: 1f) * if (move) 1f else .6f))
        val base = if (move) delete(p, setOf(id)) else p
        return addLayer(base, c.copy(start = it.start)) to c.id
    }
    fun toMain(p: Project, id: String): Project { val it = p.layers.find { l -> l.id == id } ?: return p; return addMain(p.copy(layers = p.layers.filter { l -> l.id != id }.compactLanes()), listOf(it.copy(lane = 0)), insertIndex(p, it.start)) }

    // ---- split and trim ----
    fun split(p: Project, id: String, t: Long): Pair<Project, String?> {
        val it = p.find(id) ?: return p to null
        val r = t - it.start
        if (r < MIN || it.dur - r < MIN) return p to null
        val a = it.sub(0, r).copy(trans = null, animOut = null); val b = it.sub(r, it.dur).cloned().copy(animIn = null)
        fun List<Item>.cut() = flatMap { x -> if (x.id == id) listOf(a, b) else listOf(x) }
        val n = p.copy(main = p.main.cut(), layers = p.layers.cut(), audio = p.audio.cut()); return (if (p.isMain(id)) ripple(p, n) else n) to b.id
    }

    fun trimLeft(p: Project, id: String, t: Long): Project {
        val it = p.find(id) ?: return p; val r = t - it.start
        if (r < MIN || it.dur - r < MIN) return p
        return place(p, id, it.sub(r, it.dur).allWords(it, r))
    }
    fun trimRight(p: Project, id: String, t: Long): Project {
        val it = p.find(id) ?: return p; val r = t - it.start
        if (r < MIN || it.dur - r < MIN) return p
        return place(p, id, it.sub(0, r).allWords(it, 0))
    }

    /** Longest duration a timed item can have from its current in-point. */
    fun maxDur(it: Item): Long = when {
        it.loop || !it.kind.timed || it.src?.animated == true -> Long.MAX_VALUE / 4
        it.curve.isNotEmpty() -> it.dur
        else -> (((it.src?.dur?.takeIf { d -> d > 0 } ?: it.group?.dur ?: (Long.MAX_VALUE / 64)) - it.trimIn) / it.speed.toDouble()).toLong()
    }

    /** Drags the left edge by [d] timeline microseconds (positive = shorter). */
    fun dragLeft(p: Project, id: String, d: Long): Project {
        val it = p.find(id) ?: return p; val main = p.isMain(id)
        val lo = if (it.kind.timed && it.curve.isEmpty() && !it.loop) -(it.trimIn / it.speed.toDouble()).toLong() else if (it.curve.isNotEmpty()) 0 else Long.MIN_VALUE / 4
        val low = maxOf(lo, if (main) Long.MIN_VALUE / 4 else -it.start); val c = d.coerceIn(low, maxOf(low, it.dur - MIN))
        if (c == 0L) return p
        val n = if (c > 0) it.sub(c, it.dur).allWords(it, c) else it.copy(start = it.start + c, dur = it.dur - c, trimIn = if (it.kind.timed) (it.trimIn + (c * it.speed.toDouble()).toLong()).coerceAtLeast(0) else it.trimIn, keys = it.keys.mapValues { (_, k) -> k.map { q -> q.copy(t = q.t - c) } }, words = it.words.map { w -> Word(w.a - c, w.b - c, w.s) }, graphicA = if (it.graphicB == null) 0 else it.graphicA - c, graphicB = it.graphicB?.minus(c))
        return place(p, id, n)
    }
    fun dragRight(p: Project, id: String, d: Long): Project {
        val it = p.find(id) ?: return p; val nd = (it.dur + d).coerceIn(MIN, maxDur(it).coerceAtLeast(MIN))
        return place(p, id, if (nd < it.dur) it.sub(0, nd).allWords(it, 0) else it.copy(dur = nd))
    }
    fun setDuration(p: Project, id: String, dur: Long): Project { val it = p.find(id) ?: return p; return dragRight(p, id, dur - it.dur) }

    /** Moves the source window without changing the clip's place or length. */
    fun slip(p: Project, id: String, srcDelta: Long): Project = p.update(id) { it.copy(trimIn = (it.trimIn + srcDelta).coerceIn(0, maxOf(0, (it.src?.dur ?: it.group?.dur ?: 0) - it.srcSpan))) }

    fun move(p: Project, id: String, start: Long, lane: Int): Project {
        val s = start.coerceAtLeast(0)
        fun List<Item>.mv(): List<Item> { val it = first { x -> x.id == id }; val rest = filter { x -> x.id != id }; return (rest + it.copy(start = s, lane = freeLane(rest, s, s + it.dur, lane.coerceAtLeast(0)))).compactLanes() }
        return when { p.layers.any { it.id == id } -> p.copy(layers = p.layers.mv()); p.isAudio(id) -> p.copy(audio = p.audio.mv()); else -> p }
    }
    fun moveBy(p: Project, ids: Set<String>, d: Long): Project {
        fun Item.go() = id in ids && !locked
        val lo = (p.layers + p.audio).filter { it.go() }.minOfOrNull { it.start } ?: return p; val c = d.coerceAtLeast(-lo); if (c == 0L) return p
        fun List<Item>.mv() = settle(map { if (it.go()) it.copy(start = it.start + c) else it })
        return p.copy(layers = p.layers.mv(), audio = p.audio.mv())
    }
    fun reorder(p: Project, id: String, to: Int): Project { val it = p.main.find { m -> m.id == id } ?: return p; val r = p.main.filter { m -> m.id != id }.toMutableList(); r.add(to.coerceIn(0, r.size), it); return ripple(p, p.copy(main = r)) }

    enum class Order { FRONT, FORWARD, BACKWARD, BACK }
    fun order(p: Project, id: String, o: Order): Project {
        val it = p.layers.find { l -> l.id == id } ?: return p; val top = p.layers.maxOf { l -> l.lane }
        fun swap(a: Int, b: Int) = p.layers.map { l -> when (l.lane) { a -> l.copy(lane = b); b -> l.copy(lane = a); else -> l } }
        val n = when (o) {
            Order.FRONT -> p.layers.map { l -> if (l.id == id) l.copy(lane = top + 1) else l }
            Order.BACK -> p.layers.map { l -> if (l.id == id) l.copy(lane = 0) else l.copy(lane = l.lane + 1) }
            Order.FORWARD -> if (it.lane < top) swap(it.lane, it.lane + 1) else p.layers
            Order.BACKWARD -> if (it.lane > 0) swap(it.lane, it.lane - 1) else p.layers
        }
        return p.copy(layers = n.compactLanes())
    }

    // ---- time tools ----
    fun setSpeed(p: Project, id: String, s: Float): Project {
        val it = p.find(id) ?: return p; val v = s.coerceIn(.0625f, 16f); val n = it.copy(speed = v, curve = emptyList(), span = 0)
        val nd = (it.srcSpan / v.toDouble()).toLong().coerceAtMost(maxDur(n)).coerceAtLeast(MIN)
        return place(p, id, n.copy(dur = nd).scaleTimes(nd.toDouble() / it.dur))
    }
    private fun Item.scaleTimes(k: Double) = copy(keys = keys.mapValues { (_, l) -> l.map { it.copy(t = (it.t * k).toLong()) } }, words = words.map { Word((it.a * k).toLong(), (it.b * k).toLong(), it.s) }, graphicA = (graphicA * k).toLong(), graphicB = graphicB?.let { (it * k).toLong() })
    fun setCurve(p: Project, id: String, c: List<CurvePt>): Project {
        val it = p.find(id) ?: return p; val span = it.srcSpan; if (c.isEmpty()) return setSpeed(p, id, 1f)
        val nd = SpeedMap(c, span).total.coerceAtLeast(MIN)
        return place(p, id, it.copy(speed = 1f, curve = c.sortedBy { q -> q.x }, span = span, dur = nd).scaleTimes(nd.toDouble() / it.dur))
    }

    /** Swaps media but keeps every edit. The new clip must cover the same span, or the item gets shorter. */
    fun replace(p: Project, id: String, s: Src): Project {
        val it = p.find(id) ?: return p; val kind = if (it.kind == Kind.AUDIO) Kind.AUDIO else if (s.video) Kind.VIDEO else Kind.IMAGE
        val n = it.copy(src = s, kind = kind, trimIn = 0, name = "", stab = null, mask = if (it.mask.ai == "matte") Mask() else it.mask).let { q -> if (!kind.timed) q.copy(speed = 1f, curve = emptyList(), span = 0) else if (q.curve.isNotEmpty() && s.dur in 1 until q.span) q.copy(curve = emptyList(), span = 0) else q }
        return place(p, id, if (kind.timed && n.dur > maxDur(n)) n.copy(dur = maxDur(n).coerceAtLeast(MIN)) else n)
    }

    /** Removes source ranges (item-relative) from an item, closing the gaps. */
    fun cutRanges(p: Project, id: String, cuts: List<LongRange>): Project {
        val it = p.find(id) ?: return p; if (cuts.isEmpty()) return p
        val keep = ArrayList<LongRange>(); var at = 0L
        for (c in cuts.sortedBy { c -> c.first }) { if (c.first - at >= MIN) keep += at..c.first; at = maxOf(at, c.last) }
        if (it.dur - at >= MIN) keep += at..it.dur
        if (keep.isEmpty()) return p
        var t = it.start
        val parts = keep.mapIndexed { i, r -> it.held().sub(r.first, r.last).let { q -> if (i > 0) q.cloned() else q }.copy(start = t, trans = if (i == keep.lastIndex) it.trans else null, animIn = if (i == 0) it.animIn else null, animOut = if (i == keep.lastIndex) it.animOut else null).also { q -> t = q.end } }
        fun List<Item>.sw() = flatMap { x -> if (x.id == id) parts else listOf(x) }
        return if (p.isMain(id)) ripple(p, p.copy(main = p.main.sw())) else p.copy(layers = p.layers.sw(), audio = p.audio.sw())
    }

    /** Splits main clips under every marker time in range. */
    fun cutAt(p: Project, id: String, times: List<Long>): Project { var q = p; var cur = id; for (t in times.sorted()) { val (n, nid) = split(q, cur, t); if (nid != null) { q = n; cur = nid } }; return q }

    // ---- groups ----
    fun group(p: Project, ids: Set<String>): Pair<Project, String?> {
        val sel = p.layers.filter { it.id in ids }; val au = p.audio.filter { it.id in ids }; val mn = p.main.filter { it.id in ids }
        if (sel.size + au.size + mn.size < 2) return p to null
        val a = (sel + au + mn).minOf { it.start }; val b = (sel + au + mn).maxOf { it.end }; val laid = Project(main = mn).laidOut().main
        /** Over a grouped clip an item keeps its place on that clip; otherwise times count from the start of the group. */
        fun List<Item>.inside() = settle(map { x -> val k = mn.indexOfLast { m -> m.start <= x.start }; x.copy(start = if (mn.isEmpty()) x.start - a else if (k < 0) 0 else laid[k].start + x.start - mn[k].start) }).compactLanes()
        val inner = Project(name = "Group", w = p.w, h = p.h, fps = p.fps, main = mn, layers = sel.inside(), audio = au.inside(), set = Settings(transparent = mn.isEmpty(), autoVolume = false)).laidOut()
        val g = Item(kind = Kind.GROUP, name = "Group", start = a, dur = b - a, group = inner)
        if (mn.isEmpty()) { val lane = sel.maxOfOrNull { it.lane } ?: 0; val base = delete(p, ids); return base.copy(layers = settle(base.layers + g.copy(lane = lane))) to g.id }
        val i = p.main.indexOfFirst { it.id == mn.first().id }; val tr = mn.last().trans.takeIf { p.main.getOrNull(i + mn.size - 1)?.id == mn.last().id }
        val n = p.copy(main = p.main.mapIndexedNotNull { k, m -> if (k == i) g.copy(dur = inner.dur, trans = tr) else m.takeIf { it.id !in ids } }, layers = p.layers.filter { it.id !in ids }.compactLanes(), audio = p.audio.filter { it.id !in ids }.compactLanes())
        return unlink(ripple(p, n, mn.indices.associate { k -> mn[k].id to (g.id to laid[k].start) }), ids) to g.id
    }
    fun ungroup(p: Project, id: String): Project {
        val g = p.find(id) ?: return p; val q = (g.group ?: return p).let { z -> if (z.all.any { p.find(it.id) != null }) fresh(z) else z }
        var out = if (p.isMain(id)) unlink(ripple(p, p.copy(main = p.main.flatMap { m -> if (m.id != id) listOf(m) else q.main.mapIndexed { k, x -> if (k == q.main.lastIndex) x.copy(trans = g.trans) else x } }), q.main.take(1).associate { id to (it.id to g.trimIn) }), setOf(id)) else delete(p, setOf(id))
        if (p.isAudio(id)) { q.all.filter { it.kind.timed }.forEach { out = addAudio(out, it.copy(kind = if (it.group == null) Kind.AUDIO else it.kind, start = g.start + it.start, trans = null)) }; return out }
        if (!p.isMain(id)) q.main.forEach { out = addLayer(out, it.copy(start = g.start + it.start, trans = null)) }
        q.layers.sortedBy { it.lane }.forEach { out = addLayer(out, it.copy(start = g.start + it.start)) }
        q.audio.forEach { out = addAudio(out, it.copy(start = g.start + it.start)) }
        return out
    }

    // ---- keyframes ----
    const val KEY_SNAP = 40_000L
    fun setValue(it: Item, id: String, rel: Long, v: Float): Item {
        if (!v.isFinite()) return it; val k = it.keys[id] ?: return it.copy(props = it.props + (id to v))
        val t = rel.coerceIn(0, it.dur); val hit = k.indices.filter { i -> abs(k[i].t - t) <= KEY_SNAP }.minByOrNull { i -> abs(k[i].t - t) } ?: -1
        val n = if (hit >= 0) k.toMutableList().also { l -> l[hit] = l[hit].copy(v = v) } else (k + Key(t, v, k.lastOrNull { q -> q.t < t }?.e ?: "linear")).sortedBy { q -> q.t }
        return it.copy(keys = it.keys + (id to n))
    }
    fun addKey(it: Item, id: String, rel: Long, def: Float? = null): Item { val v = if (it.has(id)) it.v(id, rel) else def ?: it.v(id, rel); val base = if (it.keys[id] == null) it.copy(keys = it.keys + (id to emptyList())) else it; return setValue(base, id, rel, v) }
    fun removeKey(it: Item, id: String, rel: Long): Item {
        val k = it.keys[id] ?: return it; val n = k.filter { q -> abs(q.t - rel) > KEY_SNAP }
        return if (n.isEmpty()) it.copy(keys = it.keys - id, props = it.props + (id to it.v(id, rel))) else it.copy(keys = it.keys + (id to n))
    }
    fun keyTimes(it: Item): List<Long> = it.keys.values.flatten().map { k -> k.t }.distinct().sorted()

    // ---- apply to all ----
    /** Copies the chosen aspects of one item to every item of the same family. */
    fun applyToAll(p: Project, from: Item, what: String): Project {
        fun Item.props(prefix: (String) -> Boolean) = copy(props = this.props.filterKeys { !prefix(it) } + from.props.filterKeys(prefix), keys = keys.filterKeys { !prefix(it) })
        fun ok(i: Item) = i.id != from.id && !i.locked
        val vis = { i: Item -> i.kind == Kind.VIDEO || i.kind == Kind.IMAGE || i.kind == Kind.GROUP }
        return when (what) {
            "adjust" -> p.update(p.all.filter { ok(it) && vis(it) }.map { it.id }.toSet()) { it.props { k -> k.startsWith("a.") || k.startsWith("h.") || k.startsWith("cv.") || k.startsWith("w.") } }
            "filter" -> p.update(p.all.filter { ok(it) && vis(it) }.map { it.id }.toSet()) { it.copy(lut = from.lut).props { k -> k == "lut" } }
            "volume" -> p.update(p.all.filter { ok(it) && it.kind.timed }.map { it.id }.toSet()) { it.copy(muted = from.muted).props { k -> k in setOf("vol", "gl", "gr", "pan") } }
            "speed" -> p.main.filter { ok(it) && it.kind == Kind.VIDEO }.fold(p) { q, i -> setSpeed(q, i.id, from.speed) }
            "text" -> p.update(p.layers.filter { ok(it) && it.kind == Kind.TEXT && it.caption == from.caption }.map { it.id }.toSet()) { it.props { k -> k.startsWith(TextKeys.PRE) }.let { o -> o.copy(keys = o.keys + from.keys.filterKeys { k -> k.startsWith(TextKeys.PRE) }) }.copy(text = from.text?.copy(text = it.text?.text ?: "", spans = emptyList()), animIn = from.animIn, animOut = from.animOut, animLoop = from.animLoop) }
            "captionplace" -> p.update(p.layers.filter { ok(it) && it.caption }.map { it.id }.toSet()) { it.props { k -> k in setOf("x", "y", "scale", "rot", "alpha") } }
            "trans" -> p.copy(main = p.main.mapIndexed { i, it -> if (i < p.main.lastIndex) it.copy(trans = from.trans) else it }).let { ripple(p, it) }
            "backdrop" -> p.update(p.main.filter { ok(it) }.map { it.id }.toSet()) { it.copy(backdrop = from.backdrop, backdropColor = from.backdropColor, fit = from.fit).props { k -> k == "bdb" } }
            "anim" -> p.update((if (p.isMain(from.id)) p.main else p.layers).filter { ok(it) && (it.kind == Kind.TEXT) == (from.kind == Kind.TEXT) && it.caption == from.caption }.map { it.id }.toSet()) { it.copy(animIn = from.animIn, animOut = from.animOut, animLoop = from.animLoop) }
            "duration" -> p.main.filter { ok(it) && it.kind == Kind.IMAGE }.fold(p) { q, i -> setDuration(q, i.id, from.dur) }
            else -> p
        }
    }

    /** Appends another project after this one. */
    fun merge(a: Project, b: Project): Project {
        val off = a.dur; val base = a.layers.maxOfOrNull { it.lane + 1 } ?: 0
        val c = fresh(b)
        val lead = off - a.mainEnd
        val filler = if (lead > MIN && b.main.isNotEmpty()) listOf(Item(kind = Kind.COLOR, dur = lead, fill = "#000000")) else emptyList()
        return a.copy(main = a.main + filler + c.main, layers = a.layers + c.layers.map { it.copy(start = it.start + off, lane = it.lane + base) }, audio = settle(a.audio + c.audio.map { it.copy(start = it.start + off) }), markers = a.markers + b.markers.map { it.copy(t = it.t + off) }).laidOut()
    }

    /** Times the timeline snaps to. */
    fun snapPoints(p: Project, ignore: Set<String> = emptySet()): LongArray = (sequenceOf(0L) + p.all.filter { it.id !in ignore }.flatMap { sequenceOf(it.start, it.end) } + p.markers.map { it.t } + p.main.filter { it.trans != null }.map { it.end - it.trans!!.dur / 2 }).distinct().sorted().toList().toLongArray()
    fun snap(points: LongArray, t: Long, tol: Long): Long { var b = t; var d = tol + 1; for (q in points) { val e = abs(q - t); if (e < d) { d = e; b = q } }; return b }
}
