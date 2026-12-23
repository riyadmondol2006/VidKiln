package com.riyadm.vidkiln.model

import kotlin.math.max
import kotlin.math.min

/**
 * Editing by transcript: the words of the captions, and cutting the time they take out of the whole project.
 * A range runs from `first` up to, but not including, `last`, in project microseconds, like in [Edit.cutRanges].
 */
object Transcript {
    /** A caption word in project time. A cut takes the word when it covers its middle [m]. [key] stays the same when the caption moves and changes when the word is retyped. */
    data class Say(val a: Long, val b: Long, val m: Long, val s: String, val key: String)
    data class Line(val id: String, val a: Long, val words: List<Say>)
    /** Silence between the words [prev] and [next]. */
    data class Gap(val a: Long, val b: Long, val prev: String, val next: String) { val key get() = "$next~"; val dur get() = b - a }

    /** Silence left beside a word when a pause is cut, so sentences do not run into each other. */
    const val BREATH = 100_000L
    /** Words struck out next to each other take a silence up to this long with them. */
    private const val JOIN = 500_000L

    private val token = Regex("\\S+")
    private val sound = Regex("u+m+|u+h+m*|e+r+m+|h+m+|e+h+m+|ä+h+m*|e+u+h+")

    /** The timed words of a caption. Captions without timing share their length out evenly. */
    private fun said(c: Item): List<Word> = c.words.ifEmpty { val t = token.findAll(c.text?.text ?: "").toList(); t.mapIndexed { i, w -> Word(c.dur * i / t.size, c.dur * (i + 1) / t.size, w.value) } }
    private fun mid(w: Word) = (w.a + w.b) / 2

    /** Captions in order with the words they show. Words hidden by trimming a caption are left out. */
    fun lines(p: Project): List<Line> = p.layers.filter { it.caption && it.kind == Kind.TEXT }.sortedBy { it.start }.mapNotNull { c ->
        val w = said(c).filter { mid(it) in 0 until c.dur }.map { Say(c.start + max(0, it.a), c.start + min(c.dur, it.b), c.start + mid(it), it.s, "${c.id}|${it.a}|${it.s}") }
        if (w.isEmpty()) null else Line(c.id, c.start, w)
    }

    /** Hesitation sounds only. Words that can carry meaning, such as "like", "so" or "er" in German, are never matched. */
    fun filler(s: String): Boolean = sound.matches(s.filter { it.isLetter() }.lowercase())
    fun fillers(l: List<Line>): Set<String> = l.flatMap { it.words }.filter { filler(it.s) }.map { it.key }.toSet()

    /** Silences of at least [min] between one word and the next, over all captions together. */
    fun gaps(l: List<Line>, min: Long): List<Gap> {
        val w = l.flatMap { it.words }.sortedBy { it.a }; val out = ArrayList<Gap>(); var last = w.firstOrNull() ?: return out
        for (x in w) { if (x.a - last.b >= min) out += Gap(last.b, x.a, last.key, x.key); if (x.b > last.b) last = x }
        return out
    }

    /** The time taken by the struck out words and pauses in [marks]. Neighbours that stay keep their sound. */
    fun ranges(l: List<Line>, gaps: List<Gap>, marks: Set<String>): List<LongRange> {
        val w = l.flatMap { it.words }.sortedBy { it.a }; val shown = gaps.associateBy { it.next }; val out = ArrayList<LongRange>()
        w.forEachIndexed { i, x -> if (x.key in marks) {
            val p = w.getOrNull(i - 1); val n = w.getOrNull(i + 1)
            val a = if (p == null) x.a else if (p.key !in marks) max(x.a, p.b) else if (x.a - p.b <= JOIN && shown[x.key].let { it == null || it.key in marks }) min(x.a, p.b) else x.a
            val b = if (n != null && n.key !in marks) min(x.b, n.a) else x.b
            out += min(a, x.m)..max(b, x.m + 1)
        } }
        for (g in gaps) if (g.key in marks) { val a = if (g.prev in marks) g.a else g.a + BREATH; val b = if (g.next in marks) g.b else g.b - BREATH; if (b > a) out += a..b }
        return merge(out, 1)
    }
    private fun merge(l: List<LongRange>, near: Long): List<LongRange> { val out = ArrayList<LongRange>(); for (r in l.sortedBy { it.first }) { val o = out.lastOrNull(); if (o != null && r.first - o.last < near) out[out.lastIndex] = o.first..max(o.last, r.last) else out += r }; return out }

    fun length(cuts: List<LongRange>): Long = cuts.sumOf { it.last - it.first }
    /** Where the moment [t] ends up once [cuts] are gone. */
    fun after(cuts: List<LongRange>, t: Long): Long = t - cuts.sumOf { (min(t, it.last) - it.first).coerceAtLeast(0) }

    /** Cuts in order without overlaps. Leftovers too short to see beside a clip edge or between two cuts go as well. */
    private fun tidy(p: Project, cuts: List<LongRange>): List<LongRange> {
        val edges = p.main.flatMap { listOf(it.start, it.end) }
        return merge(cuts.mapNotNull { r ->
            val a = r.first.coerceIn(0, p.dur); val b = r.last.coerceIn(0, p.dur); if (b <= a) return@mapNotNull null
            (edges.filter { it <= a && a - it < Edit.MIN }.maxOrNull() ?: a)..(edges.filter { it >= b && it - b < Edit.MIN }.minOrNull() ?: b)
        }, Edit.MIN)
    }
    private fun left(a: Long, b: Long, cuts: List<LongRange>): List<LongRange> { val out = ArrayList<LongRange>(); var t = a; for (c in cuts) { if (c.last <= t) continue; if (c.first >= b) break; if (c.first > t) out += t..c.first; t = c.last }; if (t < b) out += t..b; return out }

    /**
     * Removes time from every track at once, so everything that is left stays in sync. Footage and sound are cut into parts; stills, text and
     * effects stay one item and get shorter. Pinned items keep their place, and background music plays on and ends earlier instead of skipping.
     */
    fun cut(p0: Project, ranges: List<LongRange>): Project {
        val p = p0.laidOut(); val cuts = tidy(p, ranges); if (cuts.isEmpty()) return p0
        val m = p.main; val end = after(cuts, p.mainEnd); val lo = LongArray(m.size) { m[it].start }; val hi = LongArray(m.size) { m[it].end }; val tr = LongArray(m.size)
        // A cut that touches a transition replaces it with a straight cut from one clip to the other.
        for (i in 0 until m.lastIndex) { val d = m[i].trans?.dur ?: 0; if (d <= 0) continue; val c = cuts.firstOrNull { it.first < m[i].end && it.last > m[i + 1].start }; if (c == null) tr[i] = d else { hi[i] = min(hi[i], c.first); lo[i + 1] = max(lo[i + 1], c.last) } }
        // Beside a part that became short a transition shrinks around its middle, or the layout would stretch and pull the tracks apart.
        fun centre(i: Int) = (m[i + 1].start + m[i].end) / 2
        do { var again = false
            for (i in 0 until m.lastIndex) if (tr[i] > 0) {
                val a = left(lo[i], hi[i], cuts).last(); val b = left(lo[i + 1], hi[i + 1], cuts).first(); if (tr[i] <= min(a.last - a.first, b.last - b.first) * 45 / 100) continue
                val from = if (i > 0 && tr[i - 1] > 0) max(a.first, centre(i - 1)) else a.first; val to = if (tr[i + 1] > 0) min(b.last, centre(i + 1)) else b.last
                val d = min(tr[i], min(centre(i) - from, to - centre(i)) * 58 / 100).let { if (it < Edit.MIN) 0 else it }; tr[i] = d; hi[i] = centre(i) + d / 2; lo[i + 1] = hi[i] - d; again = true
            }
        } while (again)
        val parts = HashMap<String, List<Item>>()
        m.forEachIndexed { i, it -> val l = slices(it, lo[i], hi[i], cuts, 1); parts[it.id] = l.mapIndexed { k, x -> x.copy(trans = if (k == l.lastIndex && tr[i] > 0) it.trans?.copy(dur = tr[i]) else null) } }
        for (it in p.layers + p.audio) parts[it.id] = if (it.pinned && !it.caption) listOf(if (end - it.start >= Edit.MIN && it.end > end && it.end <= p.mainEnd) with(Edit) { it.sub(0, end - it.start) } else it) else slices(it, it.start, it.end, cuts, Edit.MIN)
        /** Links follow the part that plays at the same moment. */
        fun link(id: String?, t: Long): String? = if (id == null || id !in parts) id else parts.getValue(id).let { l -> (l.lastOrNull { it.start <= t } ?: l.firstOrNull())?.id }
        fun List<Item>.go() = flatMap { parts.getValue(it.id) }.map { if (it.parent == null && it.maskBy == null) it else it.copy(parent = link(it.parent, it.start), maskBy = link(it.maskBy, it.start)) }
        val still = p.audio.any { it.pinned } // Beat markers belong to the music.
        val n = p.copy(main = m.go(), layers = Edit.settle(p.layers.go()), audio = Edit.settle(p.audio.go()), markers = p.markers.mapNotNull { q -> if (still && q.name == "beat") q else if (cuts.any { q.t >= it.first && q.t < it.last }) null else q.copy(t = after(cuts, q.t)) }.sortedBy { it.t })
        return if (n.main.isEmpty() && n.layers.isEmpty() && n.audio.isEmpty()) p0 else n.laidOut()
    }

    /** Background music: looped, ducked under other sound, or one of the included tracks. */
    fun music(it: Item) = it.kind == Kind.AUDIO && (it.loop || it.duck || it.src?.uri?.startsWith("asset:music/") == true)

    private fun slices(it: Item, lo: Long, hi: Long, cuts: List<LongRange>, min: Long): List<Item> {
        val a = after(cuts, lo); val d = after(cuts, hi) - a; if (hi <= lo || d < min) return emptyList()
        if (music(it)) return listOf(with(Edit) { it.sub(0, d) }.copy(start = a))
        if (!it.kind.timed) return listOfNotNull(shrink(if (lo > it.start || hi < it.end) with(Edit) { it.sub(lo - it.start, hi - it.start) } else it, a, d, cuts))
        val l = left(lo, hi, cuts).filter { r -> r.last - r.first >= min }
        return l.mapIndexed { i, r ->
            val x = with(Edit) { it.held().sub(r.first - it.start, r.last - it.start).let { q -> if (i > 0) q.cloned() else q } }; val first = i == 0; val last = i == l.lastIndex
            x.copy(start = after(cuts, r.first), animIn = if (first) it.animIn else null, animOut = if (last) it.animOut else null, props = x.props.filterKeys { k -> (first || k != "fi") && (last || k != "fo") })
        }
    }

    /** Shortens an item that has no running time of its own. Its keyframes and caption words move with the time that is left. */
    private fun shrink(it: Item, a: Long, d: Long, cuts: List<LongRange>): Item? {
        fun at(rel: Long) = after(cuts, it.start + rel) - a
        val keys = it.keys.mapValues { (id, k) ->
            val out = ArrayList<Key>(); k.forEach { q -> if (cuts.none { c -> it.start + q.t >= c.first && it.start + q.t < c.last }) out += q.copy(t = at(q.t)) }
            // Where a cut falls between two keyframes the value jumps, just like the picture under it.
            for (c in cuts) { val x = c.first - it.start; val y = c.last - it.start; if (k.isEmpty() || y <= k.first().t || x > k.last().t) continue
                var i = out.indexOfFirst { q -> q.t >= at(x) }.let { n -> if (n < 0) out.size else n }; val e = k.lastOrNull { q -> q.t <= y }?.e ?: "linear"
                if (x > 0) out.add(i++, Key(at(x) - 1, it.v(id, x))); if (y < it.dur && k.none { q -> q.t == y }) out.add(i, Key(at(x), it.v(id, y), e)) }
            out.toList()
        }
        if (!it.caption) return it.copy(start = a, dur = d, keys = keys)
        val w = said(it); val stay = w.map { x -> mid(x) !in 0 until it.dur || cuts.none { c -> it.start + mid(x) >= c.first && it.start + mid(x) < c.last } }
        if (stay.all { s -> s }) return it.copy(start = a, dur = d, keys = keys, words = it.words.map { x -> move(x, it.dur, d, ::at) })
        if (w.indices.none { i -> stay[i] && mid(w[i]) in 0 until it.dur }) return null
        return it.copy(start = a, dur = d, keys = keys, words = if (it.words.isEmpty()) emptyList() else w.filterIndexed { i, _ -> stay[i] }.map { x -> move(x, it.dur, d, ::at) }, text = it.text?.let { s -> keep(s, w, stay) })
    }
    /** Words hidden past the edges of a trimmed caption keep their distance to the edge. */
    private fun move(w: Word, old: Long, new: Long, at: (Long) -> Long): Word { val f = { t: Long -> if (t < 0) t else if (t > old) new + t - old else at(t) }; return Word(f(w.a), f(w.b), w.s) }
    /** The caption text without the words that went. Retyped text, line breaks and word colours survive when the words still match. */
    private fun keep(s: TextStyle, w: List<Word>, stay: List<Boolean>): TextStyle {
        val t = token.findAll(s.text).toList(); if (t.size != w.size) return s.copy(text = w.filterIndexed { i, _ -> stay[i] }.joinToString(" ") { it.s }, spans = emptyList())
        val out = StringBuilder(); val spans = ArrayList<Span>(); var end = 0
        t.forEachIndexed { i, x -> val a = x.range.first; val b = x.range.last + 1; if (stay[i]) { if (out.isNotEmpty()) out.append(if ('\n' in s.text.substring(end, a)) '\n' else ' '); val o = out.length - a; out.append(x.value); s.spans.forEach { q -> val c = max(q.a, a); val d = min(q.b, b); if (c < d) spans += Span(c + o, d + o, q.color) } }; end = b }
        return s.copy(text = out.toString(), spans = spans)
    }
}
