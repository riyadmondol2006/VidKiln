package com.riyadm.vidkiln.model

import kotlin.math.max
import kotlin.math.min

/** Edits for captions as a whole and for retyped text. Offsets count characters of the caption text. */
object Captions {
    private val gap = Regex("\\s+")
    private fun String.tokens() = split(gap).filter { it.isNotEmpty() }
    private fun Item.isCaption() = kind == Kind.TEXT && caption

    /** Captions in the order they are read. */
    fun all(p: Project): List<Item> = p.layers.filter { it.isCaption() }.sortedWith(compareBy({ it.start }, { it.lane }))

    /**
     * Word timing for a caption whose text is now [t]. Words that stayed the same at both ends keep their times and the ones in between
     * share what is left. With the same number of words every word keeps its time.
     */
    fun words(i: Item, t: String): List<Word> {
        val w = t.tokens(); val o = i.words; if (w.isEmpty()) return emptyList(); if (w.size == o.size) return o.zip(w) { a, s -> a.copy(s = s) }
        var head = 0; var tail = 0; val m = min(o.size, w.size); while (head < m && o[head].s == w[head]) head++; while (tail < m - head && o[o.size - 1 - tail].s == w[w.size - 1 - tail]) tail++
        while (true) {
            val n = w.size - head - tail; val keep = o.take(head) to o.takeLast(tail); if (n == 0) return keep.first + keep.second
            val a = keep.first.lastOrNull()?.b ?: o.firstOrNull()?.a ?: 0L; val b = keep.second.firstOrNull()?.a ?: o.lastOrNull()?.b ?: i.dur
            // New words that found no room share the time of a word beside them.
            if (b - a < n * 80_000L && head + tail > 0) { if (head > 0) head-- else tail--; continue }
            val st = max(1L, (b - a) / n); return keep.first + (0 until n).map { k -> Word(a + k * st, a + (k + 1) * st, w[head + k]) } + keep.second
        }
    }

    /** Words in reading order: each one ends before the next begins. A trim or two captions at the same time can leave them across each other. */
    private fun order(l: List<Word>): List<Word> { var next = Long.MAX_VALUE; return l.asReversed().map { w -> val b = min(w.b, next); val a = min(w.a, b - 1); next = a; if (a == w.a && b == w.b) w else w.copy(a = a, b = b) }.asReversed() }

    /** Word colors after the text changed from [old] to [new]. Typing inside a colored word stays colored, typing beside it does not. */
    fun spans(s: List<Span>, old: String, new: String): List<Span> {
        if (s.isEmpty() || old == new) return s
        val m = min(old.length, new.length); var a = 0; while (a < m && old[a] == new[a]) a++; var e = 0; while (e < m - a && old[old.length - 1 - e] == new[new.length - 1 - e]) e++
        val end = old.length - e; val d = new.length - old.length
        return s.mapNotNull { x -> val from = if (x.a < a || x.a == a && end > a) x.a else if (x.a >= end) x.a + d else end + d; val to = if (x.b <= a) x.b else if (x.b >= end) x.b + d else a; if (to > from) x.copy(a = from, b = to) else null }
    }

    /** The item with other text. Word colors and, for a caption, word timing follow. */
    fun retype(i: Item, t: String): Item { val s = i.text ?: return i; return if (s.text == t) i else i.copy(text = s.copy(text = t, spans = spans(s.spans, s.text, t)), words = if (i.caption) words(i, t) else i.words) }

    /**
     * Cuts a caption in two at the character [at]. The time comes from the words, so each half shows while it is spoken.
     * Returns the id of the second half, or null when one side would be empty or too short.
     */
    fun split(p: Project, id: String, at: Int): Pair<Project, String?> {
        val i = p.layers.find { it.id == id && it.isCaption() && !it.locked } ?: return p to null; val s = i.text ?: return p to null; val t = s.text; val c = at.coerceIn(0, t.length)
        val l = t.take(c).trimEnd(); val r = t.drop(c).trimStart(); if (l.isBlank() || r.isBlank() || i.dur < 2 * Edit.MIN) return p to null
        val w = i.words.takeIf { it.size == t.tokens().size } ?: words(i.copy(words = emptyList()), t); val n = l.tokens().size; val inside = !t[c - 1].isWhitespace() && !t[c].isWhitespace()
        val x = w[n - 1]; val part = l.tokens().last(); val cut = (if (inside) x.a + (x.b - x.a) * part.length / x.s.length.coerceAtLeast(1) else (x.b + w[n].a) / 2).coerceIn(Edit.MIN, i.dur - Edit.MIN)
        val wl = if (inside) w.take(n - 1) + Word(x.a, max(x.a + 1, cut), part) else w.take(n); val wr = if (inside) listOf(Word(cut, max(cut + 1, x.b), r.tokens().first())) + w.drop(n) else w.drop(n); val off = t.length - r.length
        val a = with(Edit) { i.sub(0, cut) }.copy(text = s.copy(text = l, spans = s.spans.filter { it.a < l.length }.map { it.copy(b = min(it.b, l.length)) }), words = order(wl))
        val b = with(Edit) { i.sub(cut, i.dur).cloned() }.copy(text = s.copy(text = r, spans = s.spans.filter { it.b > off }.map { it.copy(a = max(0, it.a - off), b = it.b - off) }), words = order(wr.map { Word(it.a - cut, it.b - cut, it.s) }))
        return p.copy(layers = p.layers.flatMap { if (it.id == id) listOf(a, b) else listOf(it) }) to b.id
    }

    /** The caption after [id], if there is one. */
    fun next(p: Project, id: String): Item? { val l = all(p); val k = l.indexOfFirst { it.id == id }; return if (k < 0) null else l.getOrNull(k + 1) }

    /** Joins a caption with the one after it. Look and movement come from the first. */
    fun merge(p: Project, id: String): Project {
        val a = p.layers.find { it.id == id && it.isCaption() } ?: return p; val b = next(p, id) ?: return p; if (a.locked || b.locked) return p
        val sa = a.text ?: return p; val ta = sa.text.trimEnd(); val tb = b.text?.text?.trimStart().orEmpty(); val mid = if (ta.isEmpty() || tb.isEmpty()) "" else " "; val off = ta.length + mid.length - (b.text?.text.orEmpty().length - tb.length); val by = b.start - a.start
        val timed = a.words.isNotEmpty() || b.words.isNotEmpty(); fun said(i: Item) = i.words.ifEmpty { words(i, i.text?.text.orEmpty()) }
        val n = a.copy(dur = max(a.end, b.end) - a.start, text = sa.copy(text = ta + mid + tb, spans = sa.spans.map { it.copy(b = min(it.b, ta.length)) }.filter { it.b > it.a } + b.text?.spans.orEmpty().map { it.copy(a = max(ta.length + mid.length, it.a + off), b = it.b + off) }.filter { it.b > it.a }), words = if (timed) order(said(a) + said(b).map { Word(it.a + by, it.b + by, it.s) }) else emptyList())
        val q = Edit.delete(p, setOf(b.id)); return Edit.place(q, id, n.copy(lane = q.find(id)?.lane ?: n.lane))
    }

    /** Gives a caption new times. Its words stay where they are spoken, unless the caption goes somewhere else altogether. */
    fun retime(p: Project, id: String, start: Long, end: Long): Project {
        val i = p.layers.find { it.id == id && it.isCaption() && !it.locked } ?: return p; val s = start.coerceAtLeast(0); if (end - s < Edit.MIN) return p
        val q = if (s < i.end - Edit.MIN && end > i.start + Edit.MIN) Edit.dragLeft(p, id, s - i.start) else Edit.move(p, id, s, i.lane); return Edit.dragRight(q, id, end - (q.find(id) ?: return p).end)
    }

    /** Moves every caption by [d]. The first one stops at the start of the project, and the rest keep their distance to it. */
    fun shift(p: Project, d: Long): Project = Edit.moveBy(p, all(p).map { it.id }.toSet(), d)

    private fun finder(q: String, case: Boolean) = Regex(Regex.escape(q), if (case) emptySet() else setOf(RegexOption.IGNORE_CASE))
    fun count(p: Project, q: String, case: Boolean = false): Int { if (q.isEmpty()) return 0; val f = finder(q, case); return all(p).filter { !it.locked }.sumOf { f.findAll(it.text?.text.orEmpty()).count() } }
    fun has(i: Item, q: String, case: Boolean = false) = q.isEmpty() || finder(q, case).containsMatchIn(i.text?.text.orEmpty())

    /** Replaces [q] in every unlocked caption. Captions with no text left are removed. */
    fun replace(p: Project, q: String, by: String, case: Boolean = false): Project {
        if (q.isEmpty()) return p; val f = finder(q, case); val hit = all(p).filter { !it.locked && f.containsMatchIn(it.text?.text.orEmpty()) }.map { it.id }.toSet(); if (hit.isEmpty()) return p
        // From the last match to the first, so each one is still where it was found.
        val n = p.update(hit) { i -> f.findAll(i.text!!.text).toList().asReversed().fold(i) { x, m -> retype(x, x.text!!.text.replaceRange(m.range, by)) }.let { x -> val t = x.text!!.text.replace(Regex(" {2,}"), " ").trim(' '); if (by.isEmpty()) retype(x, t) else x } }
        val gone = n.layers.filter { it.id in hit && it.text?.text.isNullOrBlank() }.map { it.id }.toSet(); return if (gone.isEmpty()) n else Edit.delete(n, gone)
    }
}
