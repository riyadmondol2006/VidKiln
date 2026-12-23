package com.riyadm.vidkiln.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Lining things up while they are dragged on the picture. Everything is a fraction of the canvas.
 * An item takes part with the upright box around it, so a turned item snaps by its outline.
 */
object Snap {
    data class Box(val l: Float, val t: Float, val r: Float, val b: Float) {
        val cx get() = (l + r) / 2; val cy get() = (t + b) / 2; val w get() = r - l; val h get() = b - t
        fun moved(dx: Float, dy: Float) = Box(l + dx, t + dy, r + dx, b + dy)
        fun with(o: Box) = Box(min(l, o.l), min(t, o.t), max(r, o.r), max(b, o.b))
        internal fun turned() = Box(t, l, b, r)
        companion object {
            /** The box around a quad given as x0 y0 x1 y1 and so on. */
            fun of(q: FloatArray) = Box(min(min(q[0], q[2]), min(q[4], q[6])), min(min(q[1], q[3]), min(q[5], q[7])), max(max(q[0], q[2]), max(q[4], q[6])), max(max(q[1], q[3]), max(q[5], q[7])))
        }
    }
    /** What a line belongs to, the most useful first. When two lines are equally close the first kind wins. */
    enum class Why { CENTER, EDGE, LAYER, GAP, THIRD, SAFE }
    /** A line to draw at x = [at] when [upright], else at y = [at], running [from]..[to]. */
    data class Guide(val upright: Boolean, val at: Float, val from: Float = 0f, val to: Float = 1f, val kind: Why = Why.CENTER)
    /** An empty stretch [from]..[to] that is as long as its neighbour. It runs sideways when [across], at height [at]. */
    data class Gap(val across: Boolean, val from: Float, val to: Float, val at: Float)
    /** How far to push the box, and what to show for it. */
    class Hit(val dx: Float, val dy: Float, val guides: List<Guide>, val gaps: List<Gap>) { val any get() = guides.isNotEmpty() || gaps.isNotEmpty() }

    /** The part of the picture that social apps and screen edges leave free. Upright videos have one area, others two. */
    fun safe(portrait: Boolean): List<Box> = if (portrait) listOf(Box(.06f, .12f, .84f, .76f)) else listOf(Box(.05f, .05f, .95f, .95f), Box(.1f, .1f, .9f, .9f))

    private const val SAME = .0004f
    private val thirds = floatArrayOf(1 / 3f, 2 / 3f)
    /** A line of the dragged box at [line] that could go to [to]. */
    private class Pull(val line: Float, val to: Float, val kind: Why, val other: Box? = null)

    /** Every pair of lines that may meet along x. Edges go with edges and centres with centres. */
    private fun pulls(b: Box, others: List<Box>, safe: List<Box>, middle: Boolean): List<Pull> = buildList {
        if (middle) { add(Pull(b.cx, .5f, Why.CENTER)); add(Pull(b.cx, 0f, Why.EDGE)); add(Pull(b.cx, 1f, Why.EDGE)) }
        for (x in floatArrayOf(b.l, b.r)) { add(Pull(x, 0f, Why.EDGE)); add(Pull(x, 1f, Why.EDGE)) }
        for (o in others) { if (middle) add(Pull(b.cx, o.cx, Why.LAYER, o)); for (x in floatArrayOf(b.l, b.r)) { add(Pull(x, o.l, Why.LAYER, o)); add(Pull(x, o.r, Why.LAYER, o)) } }
        for (f in thirds) { if (middle) add(Pull(b.cx, f, Why.THIRD)); add(Pull(b.l, f, Why.THIRD)); add(Pull(b.r, f, Why.THIRD)) }
        for (s in safe) { if (middle) add(Pull(b.cx, s.cx, Why.SAFE)); add(Pull(b.l, s.l, Why.SAFE)); add(Pull(b.r, s.r, Why.SAFE)) }
    }

    /** The boxes beside [b] that share some of its height, and where [b] would sit with equal gaps: between two of them, or carrying on a row. */
    private fun even(b: Box, others: List<Box>): List<Pair<Float, List<Pair<Float, Float>>>> {
        val row = others.filter { o -> min(o.b, b.b) - max(o.t, b.t) > .01f }; val near = .02f
        val left = row.filter { o -> o.r <= b.l + near }.maxByOrNull { o -> o.r }; val right = row.filter { o -> o.l >= b.r - near }.minByOrNull { o -> o.l }; val out = ArrayList<Pair<Float, List<Pair<Float, Float>>>>()
        if (left != null && right != null) { val g = (right.l - left.r - b.w) / 2; if (g > .005f) out += left.r + g to listOf(left.r to left.r + g, right.l - g to right.l) }
        if (left != null) row.filter { o -> o !== left && o.r < left.l - .005f }.maxByOrNull { o -> o.r }?.let { o -> val g = left.l - o.r; out += left.r + g to listOf(o.r to left.l, left.r to left.r + g) }
        if (right != null) row.filter { o -> o !== right && o.l > right.r + .005f }.minByOrNull { o -> o.l }?.let { o -> val g = o.l - right.r; out += right.l - g - b.w to listOf(right.l - g to right.l, right.r to o.l) }
        return out
    }

    /** The shortest push along x that makes two lines meet, or null when nothing is near enough. */
    private fun push(b: Box, others: List<Box>, safe: List<Box>, tol: Float): Float? {
        val l = pulls(b, others, safe, true).map { it.to - it.line to it.kind } + even(b, others).map { it.first - b.l to Why.GAP }
        return l.filter { abs(it.first) <= tol }.minByOrNull { abs(it.first) + tol * .02f * it.second.ordinal }?.first
    }
    /** The lines that meet once the box is in place. */
    private fun lines(b: Box, others: List<Box>, safe: List<Box>, middle: Boolean): List<Guide> = pulls(b, others, safe, middle).filter { abs(it.to - it.line) < SAME }.map { p -> val o = p.other; if (o == null) Guide(true, p.to, kind = p.kind) else Guide(true, p.to, min(b.t, o.t), max(b.b, o.b), Why.LAYER) }
        .groupBy { it.at }.map { (at, g) -> val full = g.filter { it.kind != Why.LAYER }.minByOrNull { it.kind.ordinal }; full ?: Guide(true, at, g.minOf { it.from }, g.maxOf { it.to }, Why.LAYER) }

    /** Snaps a box that is being moved. [tolX] and [tolY] are how near a line has to be. */
    fun move(b: Box, others: List<Box>, portrait: Boolean, tolX: Float, tolY: Float): Hit {
        val safe = safe(portrait); val ot = others.map { it.turned() }; val st = safe.map { it.turned() }
        val dx = push(b, others, safe, tolX) ?: 0f; val dy = push(b.turned(), ot, st, tolY) ?: 0f; val n = b.moved(dx, dy); val nt = n.turned()
        fun gaps(q: Box, l: List<Box>, across: Boolean) = even(q, l).filter { abs(it.first - q.l) < SAME }.flatMap { (_, s) -> s.map { (u, v) -> Gap(across, u, v, q.cy) } }.distinct()
        return Hit(dx, dy, lines(n, others, safe, true) + lines(nt, ot, st, true).map { it.copy(upright = false) }, gaps(n, others, true) + gaps(nt, ot, false))
    }

    /** Snaps the size of a box that grows evenly around its centre. [k] is the wanted factor; returns the factor to use and the lines its edges meet. */
    fun size(b: Box, k: Float, others: List<Box>, portrait: Boolean, tolX: Float, tolY: Float): Pair<Float, List<Guide>> {
        val safe = safe(portrait); var best = k; var d = Float.MAX_VALUE
        fun axis(q: Box, l: List<Box>, s: List<Box>, tol: Float) { val half = q.w / 2; if (half < 1e-4f) return
            for (p in pulls(Box(q.cx - half * k, q.t, q.cx + half * k, q.b), l, s, false)) { val far = abs(p.to - p.line); val f = abs(p.to - q.cx) / half; if (far <= tol && far / tol < d && f > .01f && (p.to > q.cx) == (p.line > q.cx)) { d = far / tol; best = f } } }
        axis(b, others, safe, tolX); axis(b.turned(), others.map { it.turned() }, safe.map { it.turned() }, tolY)
        if (best == k && d == Float.MAX_VALUE) return k to emptyList()
        val n = Box(b.cx - b.w / 2 * best, b.cy - b.h / 2 * best, b.cx + b.w / 2 * best, b.cy + b.h / 2 * best)
        return best to lines(n, others, safe, false) + lines(n.turned(), others.map { it.turned() }, safe.map { it.turned() }, false).map { it.copy(upright = false) }
    }
}
