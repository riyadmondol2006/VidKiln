package com.riyadm.vidkiln.ui

import android.graphics.Matrix
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.riyadm.vidkiln.engine.Geometry
import com.riyadm.vidkiln.engine.InkPainter
import com.riyadm.vidkiln.engine.Pose
import com.riyadm.vidkiln.model.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private fun Geometry.corners(p: Project, it: Item, t: Long): FloatArray { val r = (t - it.start).coerceIn(0, it.dur); val (bw, bh) = baseSize(it, p.w, p.h, r); val q = quad(p, it, r, t, bw, bh, p.w, p.h, Pose()); return floatArrayOf(q[0], q[1], q[3], q[4], q[9], q[10], q[6], q[7]) } // TL TR BR BL
private fun inside(q: FloatArray, x: Float, y: Float): Boolean { var pos = false; var neg = false; for (i in 0..3) { val j = (i + 1) % 4; val c = (q[j * 2] - q[i * 2]) * (y - q[i * 2 + 1]) - (q[j * 2 + 1] - q[i * 2 + 1]) * (x - q[i * 2]); if (c > 0) pos = true; if (c < 0) neg = true }; return !(pos && neg) }

// ---- the picture inside its frame ----
/** Tools whose gestures move the picture inside its frame, never the frame itself. */
private val REFRAME = setOf("crop", "splitscreen")
/** Smallest part of a side a crop may keep, and the narrowest split-screen cell. */
private const val KEEPS = .05f; private const val CELL = .08f
private val Item.pic get() = kind == Kind.VIDEO || kind == Kind.IMAGE
/** Writes a value, or a keyframe where the property has them. Unchanged values leave no trace, so a tap never makes an undo step. */
private fun Item.put(k: String, r: Long, x: Float): Item = if (abs(v(k, r) - x) < 1e-6f) this else Edit.setValue(this, k, r, x)
private fun ratio(it: Item) = (it.src?.dw ?: 16).coerceAtLeast(1).toFloat() / (it.src?.dh ?: 9).coerceAtLeast(1)

/** Part of the source (x0 y0 x1 y1, 0..1) that ends up in the item's box: the crop, trimmed once more when the clip fills the frame. Same sums as the renderer. */
private fun region(p: Project, it: Item, r: Long): FloatArray {
    var x0 = it.v("cl", r); var y0 = it.v("ct", r); var x1 = max(1 - it.v("cr", r), x0 + .02f); var y1 = max(1 - it.v("cb", r), y0 + .02f)
    if (it.fit == "fill") { val src = ratio(it) * (x1 - x0) / (y1 - y0); val out = p.aspect; if (src > out) { val c = (x0 + x1) / 2; val hw = (x1 - x0) * out / src / 2; x0 = c - hw; x1 = c + hw } else { val c = (y0 + y1) / 2; val hh = (y1 - y0) * src / out / 2; y0 = c - hh; y1 = c + hh } }
    return floatArrayOf(x0, y0, x1, y1)
}
/** Maps preview pixels on the quad [q] to the box [r]. Exact for turned, tilted and corner-pinned frames too. */
private fun unmap(q: FloatArray, sw: Float, sh: Float, r: FloatArray): Matrix? { val mx = Matrix(); return if (mx.setPolyToPoly(FloatArray(8) { i -> q[i] * if (i % 2 == 0) sw else sh }, 0, floatArrayOf(r[0], r[1], r[2], r[1], r[2], r[3], r[0], r[3]), 0, 4)) mx else null }
/** Corners of the box [r] on the parallelogram [q]. */
private fun boxOn(q: FloatArray, r: FloatArray) = FloatArray(8) { i -> val k = i % 2; val c = i / 2; val u = if (c == 1 || c == 2) r[2] else r[0]; val v = if (c >= 2) r[3] else r[1]; q[k] + u * (q[2 + k] - q[k]) + v * (q[6 + k] - q[k]) }
/** Crop handle [k] in pixels, kept [pad] inside the preview: 0..3 corners from the top left, 4..7 sides from the top, both clockwise. */
private fun knob(q: FloatArray, k: Int, sw: Float, sh: Float, pad: Float): Offset { val a = k % 4; val b = if (k < 4) a else (a + 1) % 4; return Offset(((q[a * 2] + q[b * 2]) / 2 * sw).coerceIn(min(pad, sw / 2), max(sw - pad, sw / 2)), ((q[a * 2 + 1] + q[b * 2 + 1]) / 2 * sh).coerceIn(min(pad, sh / 2), max(sh - pad, sh / 2))) }
/** Angle [from] turned by [d] radians, within half a turn, and whether it was caught by a multiple of 45 degrees. */
private fun steer(from: Float, d: Float, snap: Boolean): Pair<Float, Boolean> { var an = from + d * 180 / PI.toFloat(); while (an - from > 180) an -= 360; while (an - from < -180) an += 360; val near = (an / 45).roundToInt() * 45f; val s = snap && abs(an - near) < 3.5f; return (if (s) near else an) to s }

/** One pan or pinch of the picture inside its frame. The renderer mirrors after panning, so a flipped clip needs no sign change here. */
private class Reframe(val m: EditorModel, val item: Item, val to: Matrix, val turn: Boolean, val tick: () -> Unit) {
    private val asp = ratio(item); private var z = m.value(item, "zoom").coerceAtLeast(.05f); private var a = m.value(item, "zr"); private var px = m.value(item, "zx"); private var py = m.value(item, "zy")
    private var ux = 0f; private var uy = 0f; private var z0 = 1f; private var a0 = 0f; private var d0 = 1f; private var t0 = 0f; private var snapped = true
    /** Finger to source frame: centred, in units of the source height so turning keeps its shape. */
    private fun at(p: Offset): Offset { val f = floatArrayOf(p.x, p.y); to.mapPoints(f); return Offset((f[0] - .5f) * asp, f[1] - .5f) }
    private fun back(c: Offset): Offset { val r = a * PI.toFloat() / 180; return Offset((c.x * cos(r) + c.y * sin(r)) / z / asp, (c.y * cos(r) - c.x * sin(r)) / z) }
    /** Remembers which point of the picture is under the finger, or between the two fingers. */
    fun hold(p: Offset, q: Offset?) { val f = at(p); val g = if (q != null) at(q) else f; val s = back((f + g) / 2f); ux = s.x + px; uy = s.y + py; val v = g - f; d0 = v.getDistance().coerceAtLeast(1e-4f); t0 = atan2(v.y, v.x); z0 = z; a0 = a }
    /** Puts that point back under the fingers. */
    fun move(p: Offset, q: Offset?) {
        val f = at(p); val g = if (q != null) at(q) else f; if (!(f.x + f.y + g.x + g.y).isFinite()) return
        if (q != null) { val v = g - f; z = (z0 * v.getDistance() / d0).coerceIn(.2f, 6f); if (turn) { val (an, sn) = steer(a0, atan2(v.y, v.x) - t0, m.project.set.snapScreen); if (sn && !snapped) tick(); snapped = sn; a = an } }
        // At the limit the picture has just left the source frame; further out there is nothing to see.
        val s = back((f + g) / 2f); val lim = .5f + .5f / z; px = (ux - s.x).coerceIn(-lim, lim); py = (uy - s.y).coerceIn(-lim, lim); val r = m.rel(item)
        m.edit("Pan and zoom", "reframe") { o -> o.update(item.id) { i -> val n = i.put("zx", r, px).put("zy", r, py); if (q == null) n else n.put("zoom", r, z).let { k -> if (turn) k.put("zr", r, if (i.keys["zr"].isNullOrEmpty()) (a + 180).mod(360f) - 180 else a) else k } } }
    }
}

/** Placement, crop and see-through settings that would get in the way while cropping. */
private val PLACED = (Params.transform + Params.corners + Params.crop).map { it.id }.toSet() + setOf("alpha", "mblur", "s.a", "g.a", "o.a")
/** What the preview shows while a crop handle is held. */
private class Stage(val p: Project, val q: FloatArray)
/**
 * The renderer never draws what a crop cut away and refits the rest to the canvas, so a crop cannot be widened by sight.
 * While a handle is held the preview gets a throwaway project instead: the whole picture, uncropped and on top, exactly where its
 * visible part sits now, or pulled back until all of it fits on the canvas. The real project only changes when the finger lifts.
 */
private fun Geometry.stage(p: Project, it: Item, t: Long, r: FloatArray, pad: Float): Stage {
    val q = corners(p, it, t); val w = p.w.toFloat(); val h = p.h.toFloat(); val ax = (q[2] - q[0]) * w; val ay = (q[3] - q[1]) * h; val an = atan2(ay, ax); val c = cos(an); val s = sin(an)
    var fw = hypot(ax, ay).coerceAtLeast(1f) / (r[2] - r[0]); var fh = hypot((q[6] - q[0]) * w, (q[7] - q[1]) * h).coerceAtLeast(1f) / (r[3] - r[1]); val ox = ((r[0] + r[2]) / 2 - .5f) * fw; val oy = ((r[1] + r[3]) / 2 - .5f) * fh
    var cx = ((q[0] + q[2] + q[4] + q[6]) / 4 - .5f) * w - ox * c + oy * s; var cy = ((q[1] + q[3] + q[5] + q[7]) / 4 - .5f) * h - ox * s - oy * c; val ex = (abs(c) * fw + abs(s) * fh) / 2; val ey = (abs(s) * fw + abs(c) * fh) / 2
    if (abs(cx) + ex > w * .505f || abs(cy) + ey > h * .505f) { val k = min(1f, min((w / 2 - min(pad, w / 4)) / ex, (h / 2 - min(pad, h / 4)) / ey)); fw *= k; fh *= k; cx = 0f; cy = 0f }
    val flat = it.copy(lane = Int.MAX_VALUE, fit = "fit", parent = null, maskBy = null, mask = Mask(), blend = "normal", trans = null, graphic = null, animIn = null, animOut = null, animLoop = null, hidden = false, props = it.props - PLACED, keys = it.keys - PLACED); val (bw, bh) = baseSize(flat, p.w, p.h, 0)
    val one = flat.copy(props = flat.props + mapOf("x" to cx / w, "y" to cy / h, "rot" to an * 180 / PI.toFloat(), "sx" to fw / bw, "sy" to fh / bh))
    val n = p.copy(main = p.main.map { i -> if (i.id == it.id) i.copy(hidden = true) else i }, layers = p.layers.filter { i -> i.id != it.id } + one); return Stage(n, corners(n, one, t))
}

private fun mix(a: Offset, b: Offset, f: Float) = a + (b - a) * f
private fun unit(o: Offset) = o / o.getDistance().coerceAtLeast(1f)
/** Crop frame on the quad [q]: dimmed outside, eight handles, and thirds while something moves. */
private fun DrawScope.cropBox(q: FloatArray, thirds: Boolean) {
    val sw = size.width; val sh = size.height; val pt = List(4) { i -> Offset(q[i * 2] * sw, q[i * 2 + 1] * sh) }; val box = Path().apply { moveTo(pt[0].x, pt[0].y); for (i in 1..3) lineTo(pt[i].x, pt[i].y); close() }
    clipRect { drawPath(Path().apply { fillType = PathFillType.EvenOdd; addRect(Rect(0f, 0f, sw, sh)); addPath(box) }, Color.Black.copy(.5f)) }
    if (thirds) for (i in 1..2) { val f = i / 3f; drawLine(Color.White.copy(.6f), mix(pt[0], pt[1], f), mix(pt[3], pt[2], f), 1.dp.toPx()); drawLine(Color.White.copy(.6f), mix(pt[0], pt[3], f), mix(pt[1], pt[2], f), 1.dp.toPx()) }
    drawPath(box, Color.Black.copy(.45f), style = Stroke(3.5.dp.toPx())); drawPath(box, Color.White, style = Stroke(1.6.dp.toPx()))
    val marks = Path(); for (i in 0..3) { val nx = pt[(i + 1) % 4] - pt[i]; val pv = pt[(i + 3) % 4] - pt[i]; val c = knob(q, i, sw, sh, 3.dp.toPx()); val a = c + unit(nx) * min(18.dp.toPx(), nx.getDistance() / 3); val b = c + unit(pv) * min(18.dp.toPx(), pv.getDistance() / 3); marks.moveTo(a.x, a.y); marks.lineTo(c.x, c.y); marks.lineTo(b.x, b.y); val e = knob(q, i + 4, sw, sh, 3.dp.toPx()); val l = unit(nx) * min(11.dp.toPx(), nx.getDistance() / 8); marks.moveTo(e.x - l.x, e.y - l.y); marks.lineTo(e.x + l.x, e.y + l.y) }
    drawPath(marks, Color.Black.copy(.45f), style = Stroke(6.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)); drawPath(marks, Color.White, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

// ---- split-screen cells ----
/** Puts a layer in the cell [b] (x0 y0 x1 y1) and crops it to that shape with the sums of the split-screen presets. A colour has nothing to crop, so its box is resized instead. */
private fun Item.cell(p: Project, b: FloatArray, r: Long): Item {
    val w = b[2] - b[0]; val h = b[3] - b[1]; val o = put("x", r, (b[0] + b[2]) / 2 - .5f).put("y", r, (b[1] + b[3]) / 2 - .5f); if (!pic) return o.put("scale", r, 1f).put("sx", r, w).put("sy", r, h)
    val sa = ratio(this); val ta = p.aspect * w / h; var cl = 0f; var ct = 0f; if (sa > ta) cl = (1 - ta / sa) / 2 else ct = (1 - sa / ta) / 2
    val n = o.put("cl", r, cl).put("cr", r, cl).put("ct", r, ct).put("cb", r, ct).put("scale", r, if (ta > p.aspect) w else h).put("sx", r, 1f).put("sy", r, 1f); return if (n.fit == "fit") n else n.copy(fit = "fit")
}
private class Cell(val item: Item, val b: FloatArray)
/** A straight edge at [e] with layers [a] on its left or top and [b] on its right or bottom. [at] is where its handle sits along it. */
private class Cut(val vert: Boolean, val e: Float, val at: Float, val a: List<Cell>, val b: List<Cell>) {
    private val i0 = if (vert) 0 else 1
    fun grip(sw: Float, sh: Float) = if (vert) Offset(e * sw, at * sh) else Offset(at * sw, e * sh)
    fun within(x: Float) = x.coerceIn(min(e, a.maxOf { it.b[i0] } + CELL), max(e, b.minOf { it.b[i0 + 2] } - CELL))
    /** Every layer keeps its own small gap to the edge. */
    fun move(m: EditorModel, x: Float) = m.edit("Split screen", "cell") { o -> (a.map { it to i0 + 2 } + b.map { it to i0 }).fold(o) { z, (c, side) -> val n = c.b.copyOf(); n[side] += x - e; z.update(c.item.id) { i -> i.cell(z, n, m.rel(i)) } } }
}
/** Upright, unparented layers on screen at [t]. */
private fun Geometry.cells(p: Project, t: Long): List<Cell> = p.layers.filter { i -> !i.hidden && t >= i.start && t < i.end && i.parent == null && (i.pic || i.kind == Kind.COLOR) && FLAT.all { k -> abs(i.v(k, t - i.start)) < 1e-4f } }.mapNotNull { i -> val q = corners(p, i, t); if (abs(q[0] - q[6]) < .004f && abs(q[1] - q[3]) < .004f && q[2] > q[0] && q[7] > q[1]) Cell(i, floatArrayOf(q[0], q[1], q[4], q[5])) else null }
private val FLAT = Params.corners.map { it.id } + listOf("z", "rx", "ry")
/** Edges shared by two or more cells, within 1.5% of the canvas. The handle sits on the longest stretch where two cells really touch, which keeps the two handles of a 2 x 2 grid apart. */
private fun cuts(c: List<Cell>): List<Cut> { val tol = .015f; val out = ArrayList<Cut>()
    for (vert in listOf(true, false)) { val lo = if (vert) 0 else 1; val hi = lo + 2; val pl = 1 - lo; val ph = pl + 2
        for (s in c.sortedBy { it.b[hi] }) { val e = s.b[hi]; if (out.any { k -> k.vert == vert && abs(k.e - e) <= tol }) continue; val a = c.filter { abs(it.b[hi] - e) <= tol }; val b = c.filter { abs(it.b[lo] - e) <= tol }; if (b.isEmpty() || (a + b).any { it.item.locked }) continue
            var best = .03f; var at = -1f; for (x in a) for (y in b) { val u = max(0f, max(x.b[pl], y.b[pl])); val v = min(1f, min(x.b[ph], y.b[ph])); if (v - u > best + .001f) { best = v - u; at = (u + v) / 2 } }
            if (at >= 0) out += Cut(vert, (a.map { it.b[hi] } + b.map { it.b[lo] }).average().toFloat(), at, a, b) } }
    return out
}

// ---- several layers at once ----
/** One layer under a group pinch: [x], [y] is its pivot on the canvas, [px], [py] the pivot's offset in its own space, [par] its parent's matrix. All pixels, from the canvas centre. */
private class Held(val id: String, val s: Float, val rot: Float, val x: Float, val y: Float, val px: Float, val py: Float, val par: FloatArray?)
private class Crew(val all: List<Held>, val cx: Float, val cy: Float, val w: Float, val h: Float) {
    fun turn(m: EditorModel, by: Float, deg: Float) {
        if (all.isEmpty()) return; val k = by.coerceIn(min(1f, all.maxOf { .02f / it.s }), max(1f, all.minOf { 12f / it.s })); val an = deg * PI.toFloat() / 180; val c = cos(an) * k; val s = sin(an) * k
        m.edit("Resize", "pos") { z -> all.fold(z) { o, g -> o.update(g.id) { i -> val r = m.rel(i); val dx = g.x - cx; val dy = g.y - cy; var nx = cx + dx * c - dy * s; var ny = cy + dx * s + dy * c
            g.par?.let { q -> val det = q[0] * q[3] - q[1] * q[2]; val ex = nx - q[4]; val ey = ny - q[5]; nx = (q[3] * ex - q[2] * ey) / det; ny = (q[0] * ey - q[1] * ex) / det }
            i.put("scale", r, g.s * k).put("rot", r, g.rot + deg).put("x", r, (nx - g.px * k) / w).put("y", r, (ny - g.py * k) / h) } } }
    }
}
/** The unlocked visual layers of a selection around the middle of what is on screen. A layer whose parent is also held just follows it. */
private fun Geometry.crew(p: Project, ids: Set<String>, t: Long): Crew {
    val l = ids.mapNotNull { id -> p.find(id) }.filter { i -> (i.kind.visual || i.kind == Kind.NULL) && !i.locked }; val own = l.map { i -> i.id }.toSet(); val top = l.filter { i -> generateSequence(p.find(i.parent)) { o -> p.find(o.parent) }.take(9).none { o -> o.id in own } }
    val pts = top.filter { i -> t >= i.start && t < i.end }.ifEmpty { top }.flatMap { i -> val q = corners(p, i, t); if (i.kind == Kind.NULL) listOf(Offset((q[0] + q[4]) / 2, (q[1] + q[5]) / 2)) else List(4) { k -> Offset(q[k * 2], q[k * 2 + 1]) } }; if (pts.isEmpty()) return Crew(emptyList(), 0f, 0f, 1f, 1f)
    return Crew(top.map { i -> val r = (t - i.start).coerceIn(0L, max(0L, i.dur - 1)); val (bw, bh) = baseSize(i, p.w, p.h, r); val s = i.v("scale", r).coerceAtLeast(.02f); val a = i.v("px", r) * bw * s * i.v("sx", r); val b = i.v("py", r) * bh * s * i.v("sy", r); val x = i.v("x", r) * p.w + a; val y = i.v("y", r) * p.h + b; val q = world(p, i.parent, t, p.w, p.h)
        Held(i.id, s, i.v("rot", r), if (q == null) x else q[0] * x + q[2] * y + q[4], if (q == null) y else q[1] * x + q[3] * y + q[5], a, b, q) }, ((pts.minOf { o -> o.x } + pts.maxOf { o -> o.x }) / 2 - .5f) * p.w, ((pts.minOf { o -> o.y } + pts.maxOf { o -> o.y }) / 2 - .5f) * p.h, p.w.toFloat(), p.h.toFloat())
}

// ---- lining up ----
/** What a dragged selection can line up with: the other things on screen at [t]. Whatever follows a dragged layer moves with it and does not count. */
private fun Geometry.around(p: Project, moving: Set<String>, t: Long): List<Snap.Box> {
    fun follows(i: Item) = generateSequence(i) { o -> p.find(o.parent) }.take(10).any { o -> o.id in moving }
    val l = p.layers.filter { i -> !i.hidden && i.kind.visual && i.kind != Kind.DRAW && t >= i.start && t < i.end && !follows(i) } + listOfNotNull(p.main.lastOrNull { i -> t >= i.start && t < i.end && i.id !in moving })
    return l.map { i -> Snap.Box.of(corners(p, i, t)) }.filter { b -> (b.w < .995f || b.h < .995f) && b.r > 0 && b.l < 1 && b.b > 0 && b.t < 1 }.take(24)
}
/** Items being moved as one block. Places are counted from where the drag began, so catching a line never adds up to a drift. */
private class Haul(val m: EditorModel, geo: Geometry, ids: Set<String>, t: Long) {
    private class One(val id: String, val x: Float, val y: Float, val par: FloatArray?)
    private val p = m.project; private val held = ids.mapNotNull { id -> p.find(id) }.filter { i -> i.kind != Kind.AUDIO && !i.locked }; private val own = held.map { i -> i.id }.toSet()
    /** A layer whose parent moves too just follows it. */
    private val all = held.filter { i -> generateSequence(p.find(i.parent)) { o -> p.find(o.parent) }.take(9).none { o -> o.id in own } }
    private val each = all.map { i -> val r = m.rel(i); One(i.id, i.v("x", r), i.v("y", r), geo.world(p, i.parent, t, p.w, p.h)) }
    private val box = all.filter { i -> t >= i.start && t < i.end }.ifEmpty { all }.map { i -> val b = Snap.Box.of(geo.corners(p, Typing.seen(m, i), t)); if (i.kind == Kind.NULL) Snap.Box(b.cx, b.cy, b.cx, b.cy) else b }.reduceOrNull { a, b -> a.with(b) }
    private val others = if (box == null) emptyList() else geo.around(p, ids, t)
    val empty get() = each.isEmpty()
    /** Goes [dx], [dy] canvas widths and heights away from the start, or to the nearest line. */
    fun to(dx: Float, dy: Float, tolX: Float, tolY: Float): Snap.Hit? {
        val h = if (box != null && m.project.set.snapScreen) Snap.move(box.moved(dx, dy), others, p.h > p.w, tolX, tolY) else null; val ex = dx + (h?.dx ?: 0f); val ey = dy + (h?.dy ?: 0f)
        m.edit("Move", "pos") { z -> each.fold(z) { o, g -> o.update(g.id) { i -> val r = m.rel(i); var lx = ex; var ly = ey
            g.par?.let { q -> val det = q[0] * q[3] - q[1] * q[2]; if (abs(det) > 1e-6f) { val wx = ex * p.w; val wy = ey * p.h; lx = (q[3] * wx - q[2] * wy) / det / p.w; ly = (q[0] * wy - q[1] * wx) / det / p.h } }
            i.put("x", r, g.x + lx).put("y", r, g.y + ly) } } }
        return h
    }
}
/** What the guides over the picture show. */
private class Lines(val guides: List<Snap.Guide> = emptyList(), val gaps: List<Snap.Gap> = emptyList()) {
    private val names = guides.map { g -> Triple(g.upright, (g.at * 500).roundToInt(), 0) }.toSet() + gaps.map { g -> Triple(g.across, (g.at * 50).roundToInt(), 1) }
    /** Whether something lines up now that did not in [o]. */
    fun news(o: Lines) = (names - o.names).isNotEmpty()
}
private fun DrawScope.lines(l: Lines) { val w = 1.5.dp.toPx(); val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
    fun one(a: Offset, b: Offset, e: PathEffect?) { drawLine(Color.Black.copy(.35f), a, b, w * 2); drawLine(OnPicture, a, b, w, pathEffect = e) }
    for (g in l.guides) { val e = if (g.kind == Snap.Why.THIRD || g.kind == Snap.Why.SAFE) dash else null; if (g.upright) { val x = (g.at * size.width).coerceIn(w, size.width - w); one(Offset(x, g.from * size.height), Offset(x, g.to * size.height), e) } else { val y = (g.at * size.height).coerceIn(w, size.height - w); one(Offset(g.from * size.width, y), Offset(g.to * size.width, y), e) } }
    val k = 4.dp.toPx(); for (g in l.gaps) { val c = if (g.across) Offset(g.from * size.width, g.at * size.height) to Offset(g.to * size.width, g.at * size.height) else Offset(g.at * size.width, g.from * size.height) to Offset(g.at * size.width, g.to * size.height); val t = if (g.across) Offset(0f, k) else Offset(k, 0f); one(c.first, c.second, null); one(c.first - t, c.first + t, null); one(c.second - t, c.second + t, null) }
}

// ---- zoom while painting and typing ----
/** Modes where one finger marks the picture and two zoom and move it. */
private val PAINT = setOf("draw", "path", "brush", "track", "eyedrop")
/** How the picture is magnified. [x], [y] push its middle away from the middle of the view, in pixels. */
@Stable class Lens {
    var z by mutableFloatStateOf(1f); private set
    var x by mutableFloatStateOf(0f); private set
    var y by mutableFloatStateOf(0f); private set
    /** How many times finer than on screen the engine draws. It only follows once the fingers are up, because each change opens a new surface. */
    var sharp by mutableIntStateOf(1); private set
    /** Size of the picture without zoom, for the gesture around it. */
    var base = Size(1f, 1f)
    private fun edge(base: Float, view: Float, k: Float, slack: Float) = max(0f, (base * k - view) / 2 + slack)
    private fun put(nz: Float, nx: Float, ny: Float, view: Size, base: Size, slack: Float) { z = nz; val ex = if (nz <= 1.001f) 0f else edge(base.width, view.width, nz, slack); val ey = if (nz <= 1.001f) 0f else edge(base.height, view.height, nz, slack); x = nx.coerceIn(-ex, ex); y = ny.coerceIn(-ey, ey) }
    /** Two fingers went from [a] to [b], measured from the middle of the view, and spread by [k]. The spot between them stays between them. */
    fun pinch(a: Offset, b: Offset, k: Float, view: Size, base: Size, slack: Float) { val n = (z * k).coerceIn(1f, 8f); if (!n.isFinite()) return; val f = n / z; put(n, b.x - (a.x - x) * f, b.y - (a.y - y) * f, view, base, slack) }
    /** Keeps the picture in the view after either changed size. */
    fun fit(view: Size, base: Size) { put(z, x, y, view, base, 24f); settle(base) }
    fun settle(base: Size) { sharp = if (z <= 1.05f) 1 else ceil(z).toInt() }
    /** [sharp] as far as a picture of the size [base] may go. The size can jump, as when the keyboard opens or the phone turns, so the limit belongs to the size of this moment: six times a full-width picture would be too much for any phone. */
    fun fine(base: Size) = min(sharp, (2160 / max(1f, max(base.width, base.height))).toInt()).coerceAtLeast(1)
    suspend fun glide(nz: Float, nx: Float, ny: Float, view: Size, base: Size) { val z0 = z; val x0 = x; val y0 = y; if (abs(nz - z0) > .001f || abs(nx - x0) + abs(ny - y0) > .5f) animate(0f, 1f, animationSpec = tween(180)) { f, _ -> put(z0 + (nz - z0) * f, x0 + (nx - x0) * f, y0 + (ny - y0) * f, view, base, view.width) }; put(nz, nx, ny, view, base, view.width); settle(base) }
    /** Makes writing readable: enlarges it until the cursor [c] (top x y, bottom x y on the plain picture) is [tall] pixels high, and keeps the cursor in view. */
    suspend fun follow(c: FloatArray, tall: Float, view: Size, base: Size) {
        val nz = ((tall / hypot(c[0] - c[2], c[1] - c[3]).coerceAtLeast(1f)).coerceIn(1f, 6f) * 4).roundToInt() / 4f; val ux = (c[0] + c[2]) / 2 - base.width / 2; val uy = (c[1] + c[3]) / 2 - base.height / 2
        fun aim(u: Float, now: Float, b: Float, v: Float): Float { val e = max(0f, (b * nz - v) / 2); val keep = now.coerceIn(-e, e); return if (nz == z && abs(u * nz + keep) < v * .36f) keep else (-u * nz).coerceIn(-e, e) }
        glide(nz, aim(ux, x, base.width, view.width), aim(uy, y, base.height, view.height), view, base)
    }
}
/** Two fingers zoom and move the picture. They are taken before anything below sees them, so whatever one finger started has to stop. */
private fun Modifier.lens(l: Lens): Modifier = pointerInput(l) { awaitEachGesture {
    awaitFirstDown(false, PointerEventPass.Initial); var was: Triple<Offset, Float, Long>? = null; var two = false
    while (true) {
        val e = awaitPointerEvent(PointerEventPass.Initial); val f = e.changes.filter { it.pressed }; if (f.isEmpty()) { if (two) e.changes.forEach { it.consume() }; break }
        if (f.size > 1) { two = true; val c = (f[0].position + f[1].position) / 2f - Offset(size.width / 2f, size.height / 2f); val d = (f[0].position - f[1].position).getDistance().coerceAtLeast(1f); val pair = f[0].id.value * 31 + f[1].id.value; was?.takeIf { it.third == pair }?.let { o -> l.pinch(o.first, c, d / o.second, Size(size.width.toFloat(), size.height.toFloat()), l.base, 24.dp.toPx()) }; was = Triple(c, d, pair) } else was = null
        if (two) e.changes.forEach { it.consume() }
    }
    if (two) l.settle(l.base)
} }
/** Whether a second finger ended what one finger was doing. */
private fun PointerEvent.taken() = changes.any { it.isConsumed } || changes.count { it.pressed } > 1

/** The picture plus everything you can grab on it. */
@Composable fun Preview(m: EditorModel, modifier: Modifier = Modifier, full: Boolean = false) {
    val p = m.project; val pos by m.player.position.collectAsStateWithLifecycle(); val playing by m.player.playing.collectAsStateWithLifecycle(); val geo = remember { Geometry(m.ctx) }; val haptic = LocalHapticFeedback.current; val den = LocalDensity.current; val lens = remember { Lens() }; val scope = rememberCoroutineScope()
    val paints = !full && m.overlay in PAINT; val text = m.item?.takeIf { i -> !full && m.tool == "text" && i.kind == Kind.TEXT && m.overlay == "normal" }; LaunchedEffect(text?.id, Typing.id) { text?.let { i -> Typing.open(i) } }
    BoxWithConstraints(modifier.clipToBounds().then(if (paints) Modifier.lens(lens) else Modifier), Alignment.Center) {
        val a = p.aspect; val w = minOf(maxWidth, maxHeight * a); val base = with(den) { Size(w.toPx(), (w / a).toPx()) }; val view = with(den) { Size(maxWidth.toPx(), maxHeight.toPx()) }; SideEffect { lens.base = base }
        val typed = if (text != null && Typing.id == text.id && !playing && pos >= text.start && pos < text.end) { val i = Typing.calm(text); val s = i.styled(pos - text.start)!!; val lay = remember(s, p.w, p.h) { TypeLayout(m.ctx, m.painter, s, p.w, min(p.w, p.h)) }; Typed(lay, geo.corners(p, i, pos)) } else null; val ty by rememberUpdatedState(typed)
        LaunchedEffect(typed != null, Typing.value.text, Typing.value.selection, typed?.lay, paints, view, base) { val c = typed?.caret(if (Typing.value.text.isEmpty()) 0 else Typing.value.selection.end, base.width, base.height); if (paints) lens.fit(view, base) else if (c != null) lens.follow(c, with(den) { 18.dp.toPx() }, view, base) else lens.glide(1f, 0f, 0f, view, base) }
        var blink by remember { mutableStateOf(true) }; LaunchedEffect(typed != null, Typing.value) { blink = true; while (typed != null) { delay(530); blink = !blink } }
        val z = if (full) 1f else lens.z; val fine = if (full || z <= 1.001f && lens.sharp == 1) 0 else lens.fine(base)
        Box(Modifier.offset { if (full) IntOffset.Zero else IntOffset(lens.x.roundToInt(), lens.y.roundToInt()) }.requiredSize(w * z, w / a * z)) {
            AndroidView({ x -> SurfaceView(x).apply { holder.addCallback(object : SurfaceHolder.Callback { override fun surfaceCreated(h: SurfaceHolder) {}; override fun surfaceChanged(h: SurfaceHolder, f: Int, sw: Int, sh: Int) = m.player.setSurface(h.surface, sw, sh)
override fun surfaceDestroyed(h: SurfaceHolder) = m.player.dropSurface(h.surface) }) } }, (if (full) Modifier.fillMaxSize().semantics { contentDescription = "Video preview" } else Modifier.fillMaxSize()).clipToBounds() /* before Android 10 a video view clears everything it may draw on, not just its own area */) { v -> /* The surface keeps its size while the view grows, so zooming never waits for a new one. */ if (fine == 0) v.holder.setSizeFromLayout() else v.holder.setFixedSize((base.width * fine).roundToInt(), (base.height * fine).roundToInt()) }
            if (full) return@Box
            if (m.overlay == "brush") { BrushOverlay(m); return@Box }
            if (text != null && Typing.id == text.id) TypeField(m, text, typed, playing, base.width * z, base.height * z)
            var marks by remember { mutableStateOf(Lines()) }; var stroke by remember { mutableStateOf<List<Float>>(emptyList()) }; val cur by rememberUpdatedState(p)
            // The whole picture and the crop on it while a crop handle is held.
            var live by remember { mutableStateOf<Pair<FloatArray, FloatArray>?>(null) }; var busy by remember { mutableStateOf(false) }
            Canvas(Modifier.fillMaxSize().then(if (m.tool == "crop" || m.tool == "corner" || m.tool == "splitscreen") Modifier.systemGestureExclusion() else Modifier /* keeps the Back swipe away from handles at the screen edge */).semantics { contentDescription = "Video preview" }.pointerInput(m.overlay, m.tool == "corner") {
                val mode = m.overlay; val hs = 26.dp.toPx(); var lastTap = 0L; var tapId: String? = null
                awaitEachGesture {
                    val d = awaitFirstDown(); val sw = size.width.toFloat(); val sh = size.height.toFloat(); val x = d.position.x / sw; val y = d.position.y / sh; val t = m.time
                    when (mode) {
                        "eyedrop" -> { d.consume(); var at = d.position; while (true) { val ev = awaitPointerEvent(); if (ev.taken()) return@awaitEachGesture; val ch = ev.changes.first(); if (!ch.pressed) break; ch.consume(); at = ch.position }; val it = m.item; if (it != null) { val id = it.id; m.pickColor((at.x / sw).coerceIn(0f, 1f), (at.y / sh).coerceIn(0f, 1f)) { col -> m.edit("Key color") { q -> q.update(id) { i -> i.copy(keyColor = col) } }; m.overlay = "normal" } }; return@awaitEachGesture }
                        "draw", "path" -> { m.player.pause(); val pts = arrayListOf(x, y); stroke = pts.toList(); var far = 0f; var off = false; while (true) { val ev = awaitPointerEvent(); if (ev.taken()) { off = true; break }; val ch = ev.changes.first(); if (!ch.pressed) break; ch.consume(); val nx = ch.position.x / sw; val ny = ch.position.y / sh; val step = hypot((nx - pts[pts.size - 2]) * sw, (ny - pts.last()) * sh); if (step > 3) { far += step; pts += nx; pts += ny; stroke = pts.toList() } }; stroke = emptyList()
                            if (off && (mode == "path" || far < 24.dp.toPx())) return@awaitEachGesture /* the start of a pinch, not a stroke */; if (mode == "draw") m.addStroke(pts) else m.item?.let { it -> val q = geo.corners(cur, it, t); val mx = Matrix(); mx.setPolyToPoly(q, 0, floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f), 0, 4); val o = pts.toFloatArray(); mx.mapPoints(o); if (o.size >= 12) { m.update("Mask shape") { i -> i.copy(mask = i.mask.copy(shape = "path", path = o.toList())) }; m.overlay = "normal" } }; return@awaitEachGesture }
                        "track" -> { val dx = x - Trk.x; val dy = y - Trk.y; val ref = min(sw, sh); val dist = hypot(dx * sw, dy * sh); val edge = abs(dist - Trk.r * ref) < hs && dist > Trk.r * ref * .6f; val was = Triple(Trk.x, Trk.y, Trk.r); while (true) { val ev = awaitPointerEvent(); if (ev.taken()) { Trk.x = was.first; Trk.y = was.second; Trk.r = was.third; break }; val ch = ev.changes.first(); if (!ch.pressed) break; ch.consume(); val px = ch.position.x / sw; val py = ch.position.y / sh; if (edge) Trk.r = (hypot((px - Trk.x) * sw, (py - Trk.y) * sh) / ref).coerceIn(.03f, .5f) else { Trk.x = (px - dx).coerceIn(0f, 1f); Trk.y = (py - dy).coerceIn(0f, 1f) } }; return@awaitEachGesture }
                    }
                    val ran = m.player.playing.value; m.player.pause(); val tool = m.tool; val sel = m.item?.takeIf { it.kind.visual || it.kind == Kind.EFFECT || it.kind == Kind.NULL }?.takeIf { t >= it.start && t < it.end }; val q = sel?.let { geo.corners(cur, Typing.seen(m, it), t) }; val slop = viewConfiguration.touchSlop
                    if (sel != null && q != null && m.tool == "corner") { val k = (0..3).minBy { i -> hypot((q[i * 2] - x) * sw, (q[i * 2 + 1] - y) * sh) }; if (hypot((q[k * 2] - x) * sw, (q[k * 2 + 1] - y) * sh) < hs * 1.6f) { val r = m.rel(sel); val (bw, bh) = geo.baseSize(sel, cur.w, cur.h, r); val sc = sel.v("scale", r); while (true) { val ch = awaitPointerEvent().changes.first(); if (!ch.pressed) break; val dd = ch.positionChangeIgnoreConsumed(); ch.consume(); val i = m.item ?: break; val rot = -i.v("rot", r) * PI.toFloat() / 180; val ux = dd.x / sw * cur.w; val uy = dd.y / sh * cur.h; val lx = (ux * kotlin.math.cos(rot) - uy * kotlin.math.sin(rot)) / (bw * sc); val ly = (ux * kotlin.math.sin(rot) + uy * kotlin.math.cos(rot)) / (bh * sc); m.edit("Corner pin", "corner") { z -> z.update(i.id) { o -> Edit.setValue(Edit.setValue(o, "c${k}x", r, o.v("c${k}x", r) + lx), "c${k}y", r, o.v("c${k}y", r) + ly) } } }; m.done() }; return@awaitEachGesture }
                    val buzz = { if (m.prefs.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }; val pad = 20.dp.toPx(); val reach = 24.dp.toPx(); val tol = 7.dp.toPx(); fun show(l: Lines) { if (l.news(marks)) buzz(); marks = l }
                    var moved = false
                    // The edge between split-screen cells moves every layer on both sides. A second finger before it moves means a pinch.
                    val seam = if (tool == "splitscreen" && !ran) cuts(geo.cells(m.project, m.time)).minByOrNull { c -> (c.grip(sw, sh) - d.position).getDistance() }?.takeIf { c -> (c.grip(sw, sh) - d.position).getDistance() < reach } else null
                    if (seam != null) {
                        var on = false; var pinch = false; var caught = false; val n = if (seam.vert) sw else sh
                        while (true) { val pr = awaitPointerEvent().changes.filter { it.pressed }; if (!on && pr.size > 1) { pinch = true; break }; val ch = pr.find { it.id == d.id } ?: break; val dd = ch.position - d.position; if (!on && dd.getDistance() <= slop) continue; on = true; ch.consume(); var e = seam.e + (if (seam.vert) dd.x else dd.y) / n; val near = listOf(1 / 3f, .5f, 2 / 3f).minBy { f -> abs(f - e) }; val sn = m.project.set.snapScreen && abs(near - e) * n < 7.dp.toPx(); if (sn) e = near; if (sn && !caught) buzz(); caught = sn; seam.move(m, seam.within(e)) }
                        if (!pinch) { m.done(); return@awaitEachGesture }
                    }
                    // Crop and split screen: the frame stays, the picture inside it moves.
                    if (sel != null && q != null && tool in REFRAME) {
                        val pic = sel.pic && !sel.locked; val free = tool == "crop" || inside(q, x, y); val v = region(m.project, sel, m.rel(sel)); val g = if (pic) unmap(q, sw, sh, v)?.let { mx -> Reframe(m, sel, mx, tool == "crop") { buzz() } } else null; g?.hold(d.position, null)
                        val mid = (Offset((q[0] + q[4]) / 2 * sw, (q[1] + q[5]) / 2 * sh) - d.position).getDistance(); var k = if (pic && tool == "crop" && !ran) (0..7).minBy { i -> (knob(q, i, sw, sh, pad) - d.position).getDistance() } else -1; if (k >= 0 && (knob(q, k, sw, sh, pad) - d.position).getDistance().let { e -> e >= reach || e > mid }) k = -1
                        val left = k in setOf(0, 3, 7); val top = k in setOf(0, 1, 4); val right = k in setOf(1, 2, 5); val low = k in setOf(2, 3, 6); var ids = listOf(d.id); var a0 = d.position; var b0 = d.position; var go = false; var st: Stage? = null; var inv: Matrix? = null; var h0 = Offset.Zero
                        try {
                            while (true) {
                                val pr = awaitPointerEvent().changes.filter { it.pressed }; if (pr.isEmpty()) break; if (k >= 0 && st == null && pr.size > 1) k = -1
                                if (k >= 0) {
                                    val ch = pr.find { it.id == d.id } ?: break; val dd = ch.position - d.position; if (st == null && dd.getDistance() <= slop) continue; ch.consume()
                                    val now = st ?: geo.stage(m.project, sel, m.time, v, 24.dp.toPx() * m.project.w / sw).also { n -> st = n; inv = unmap(n.q, sw, sh, floatArrayOf(0f, 0f, 1f, 1f)); h0 = knob(boxOn(n.q, v), k, sw, sh, -1e6f); busy = true }
                                    val u = floatArrayOf(h0.x + dd.x, h0.y + dd.y); inv?.mapPoints(u) ?: break
                                    if (left) v[0] = u[0].coerceIn(0f, max(0f, v[2] - KEEPS)); if (right) v[2] = u[0].coerceIn(min(1f, v[0] + KEEPS), 1f); if (top) v[1] = u[1].coerceIn(0f, max(0f, v[3] - KEEPS)); if (low) v[3] = u[1].coerceIn(min(1f, v[1] + KEEPS), 1f)
                                    live = now.q to v.copyOf(); m.player.setProject(now.p); continue
                                }
                                val a = pr[0].position; val b = pr.getOrNull(1)?.position; val n = pr.take(2).map { it.id }
                                if (n != ids) { ids = n; a0 = a; b0 = b ?: a; g?.hold(a, b); if (b == null) go = false }
                                if (!go && ((a - a0).getDistance() > slop || b != null && (b - b0).getDistance() > slop)) { go = true; if (moved) g?.hold(a, b); moved = true }
                                if (go) { pr.forEach { it.consume() }; if (g != null && (free || b != null)) { busy = true; g.move(a, b) } }
                            }
                            // A clip that fills the frame shows less than its crop, so all four sides are written as they were shown.
                            if (st != null) m.edit("Crop", "crop") { o -> o.update(sel.id) { i -> val r = m.rel(i); val all = i.fit == "fill"; var n = i; if (all || left) n = n.put("cl", r, v[0].coerceIn(0f, .95f)); if (all || top) n = n.put("ct", r, v[1].coerceIn(0f, .95f)); if (all || right) n = n.put("cr", r, (1 - v[2]).coerceIn(0f, .95f)); if (all || low) n = n.put("cb", r, (1 - v[3]).coerceIn(0f, .95f)); n } }
                        } finally { busy = false; if (live != null) { live = null; m.player.setProject(m.project) } }
                        if (k >= 0) { m.done(); return@awaitEachGesture }
                    }
                    // Bottom-right handle scales and turns around the centre.
                    if (sel != null && q != null && !sel.locked && tool !in REFRAME && hypot((q[4] - x) * sw, (q[5] - y) * sh) < hs) {
                        val cx = (q[0] + q[4]) / 2 * sw; val cy = (q[1] + q[5]) / 2 * sh; val d0 = hypot(d.position.x - cx, d.position.y - cy).coerceAtLeast(1f); val a0 = atan2(d.position.y - cy, d.position.x - cx); val s0 = m.value(sel, "scale"); val r0 = m.value(sel, "rot"); var snapped = false
                        // The edges catch lines too, as long as the item grows evenly around its middle and is not being turned.
                        val even = cur.set.snapScreen && sel.parent == null && (FLAT + listOf("px", "py")).all { k -> abs(m.value(sel, k)) < 1e-4f }; val b0 = Snap.Box.of(q); val near0 = if (even) geo.around(cur, setOf(sel.id), t) else emptyList()
                        while (true) { val ch = awaitPointerEvent().changes.first(); if (!ch.pressed) break; ch.consume(); val e = hypot(ch.position.x - cx, ch.position.y - cy); var an = r0 + (atan2(ch.position.y - cy, ch.position.x - cx) - a0) * 180 / PI.toFloat(); while (an - r0 > 180) an -= 360; while (an - r0 < -180) an += 360; val near = (an / 45).roundToInt() * 45f; val sn = cur.set.snapScreen && abs(an - near) < 3.5f; if (sn && !snapped) buzz(); snapped = sn; val turn = if (sn) near else an; var k = e / d0; if (even && abs(turn - r0) < .01f) { val (f, g) = Snap.size(b0, k, near0, cur.h > cur.w, tol / sw, tol / sh); k = f; show(Lines(g)) } else marks = Lines(); val rr = m.rel(sel); m.edit("Resize", "size") { z -> z.update(sel.id) { i -> Edit.setValue(Edit.setValue(i, "scale", rr, (s0 * k).coerceIn(.02f, 12f)), "rot", rr, turn) } } }
                        marks = Lines(); m.done(); return@awaitEachGesture
                    }
                    val grabbed = sel != null && q != null && (inside(q, x, y) || m.tool == "transform"); var crew: Crew? = null; var haul: Haul? = null; var snapped = true; var sum = Offset.Zero; var two = false; var ds = 0f; var da = 0f; var s0 = 1f; var r0 = 0f
                    if (sel == null || q == null || tool !in REFRAME) while (true) {
                        val ev = awaitPointerEvent(); val pr = ev.changes.filter { it.pressed }; if (pr.isEmpty()) break
                        if (m.selection.size > 1 && pr.size >= 2) { val v = pr[1].position - pr[0].position; val c = crew ?: geo.crew(m.project, m.selection, m.time).also { n -> crew = n; two = true; ds = v.getDistance().coerceAtLeast(1f); da = atan2(v.y, v.x) }; val (an, sn) = steer(0f, atan2(v.y, v.x) - da, cur.set.snapScreen); if (sn && !snapped) buzz(); snapped = sn; c.turn(m, v.getDistance() / ds, an); moved = true; pr.forEach { it.consume() }; continue }
                        if (sel != null && !sel.locked && pr.size >= 2) { val v = pr[1].position - pr[0].position; if (!two) { two = true; ds = v.getDistance().coerceAtLeast(1f); da = atan2(v.y, v.x); s0 = m.value(sel, "scale"); r0 = m.value(sel, "rot") }; var an = r0 + (atan2(v.y, v.x) - da) * 180 / PI.toFloat(); while (an - r0 > 180) an -= 360; while (an - r0 < -180) an += 360; val near = (an / 45).roundToInt() * 45f; if (cur.set.snapScreen && abs(an - near) < 4) an = near; val rr = m.rel(sel); m.edit("Resize", "pos") { z -> z.update(sel.id) { i -> Edit.setValue(Edit.setValue(i, "scale", rr, (s0 * v.getDistance() / ds).coerceIn(.02f, 12f)), "rot", rr, an) } }; moved = true; pr.forEach { it.consume() }; continue }
                        if (two) { pr.forEach { it.consume() }; continue }
                        val ch = pr[0]; sum += ch.positionChangeIgnoreConsumed(); if (!moved && sum.getDistance() > slop) { moved = true; if (m.selection.size > 1) haul = Haul(m, geo, m.selection, t) else if (sel != null && grabbed) haul = Haul(m, geo, setOf(sel.id), t) }
                        haul?.let { h -> ch.consume(); val hit = h.to(sum.x / sw, sum.y / sh, tol / sw, tol / sh); show(if (hit == null) Lines() else Lines(hit.guides, hit.gaps)) }
                    }
                    marks = Lines(); m.done()
                    // While typing, a tap on the text moves the cursor and a tap beside it ends the typing.
                    if (!moved && Typing.on(m)) { val now = d.uptimeMillis; val twice = now - lastTap < 350; lastTap = now; if (!ran && ty?.tap(d.position, sw, sh, reach, twice) != true) m.tool = null; return@awaitEachGesture }
                    if (!moved) { val hit = cur.layers.filter { t >= it.start && t < it.end && !it.hidden && (it.kind.visual || it.kind == Kind.NULL) && it.kind != Kind.DRAW }.sortedByDescending { it.lane }.firstOrNull { i -> inside(geo.corners(cur, i, t), x, y) } ?: cur.layers.filter { it.kind == Kind.DRAW && t >= it.start && t < it.end && it.strokes.any { s -> (0 until s.pts.size / 2).any { k -> hypot((s.pts[k * 2] - x) * sw, (s.pts[k * 2 + 1] - y) * sh) < hs } } }.maxByOrNull { it.lane } ?: cur.main.find { t >= it.start && t < it.end }; val now = d.uptimeMillis; if (m.multi) hit?.let { i -> if (!cur.isMain(i.id)) m.selection = if (i.id in m.selection) m.selection - i.id else m.selection + i.id } else if (tool in REFRAME && hit != null && hit.id in m.selection) { /* a tap on the picture being framed keeps its tool open */ } else if (hit != null && hit.id == tapId && now - lastTap < 350) { m.selection = setOf(hit.id); if (hit.kind == Kind.TEXT) { Typing.from = Offset(x, y); m.tool = "text" } else if (hit.kind == Kind.GROUP) m.openGroup(hit.id) } else { m.selection = if (hit != null && hit.id in m.selection && hit.id != tapId) emptySet() else setOfNotNull(hit?.id); if (m.tool !in KEEP) m.tool = null }; tapId = hit?.id; lastTap = now }
                }
            }) {
                val sw = size.width; val sh = size.height
                if (p.set.grid) for (i in 1..2) { drawLine(Color.White.copy(.35f), Offset(sw * i / 3, 0f), Offset(sw * i / 3, sh), 1.dp.toPx()); drawLine(Color.White.copy(.35f), Offset(0f, sh * i / 3), Offset(sw, sh * i / 3), 1.dp.toPx()) }
                if (p.set.safe) { val e = PathEffect.dashPathEffect(floatArrayOf(12f, 10f)); Snap.safe(p.h > p.w).forEachIndexed { i, b -> drawRect(if (i == 0) OnPicture else OnPicture.copy(.6f), Offset(sw * b.l, sh * b.t), Size(sw * b.w, sh * b.h), style = Stroke((if (i == 0) 1.5f else 1f).dp.toPx(), pathEffect = e)) } }
                lines(marks)
                if (!playing && m.overlay == "normal") for (id in m.selection) { val it = p.find(id) ?: continue; if (it.kind == Kind.AUDIO || pos < it.start || pos >= it.end) continue; val q = geo.corners(p, Typing.seen(m, it), pos); if (m.tool == "crop" && it.pic && !it.locked && m.selection.size == 1) { cropBox(live?.let { l -> boxOn(l.first, l.second) } ?: q, busy); continue }; val path = Path().apply { moveTo(q[0] * sw, q[1] * sh); for (i in 1..3) lineTo(q[i * 2] * sw, q[i * 2 + 1] * sh); close() }; drawPath(path, Color.Black.copy(.45f), style = Stroke(3.5.dp.toPx())); drawPath(path, Color.White, style = Stroke(1.6.dp.toPx())); if (m.selection.size == 1 && !it.locked) { val o = Offset(q[4] * sw, q[5] * sh); if (m.tool == "corner") for (i in 0..3) { drawCircle(Color.Black.copy(.4f), 11.dp.toPx(), Offset(q[i * 2] * sw, q[i * 2 + 1] * sh)); drawCircle(OnPicture, 9.dp.toPx(), Offset(q[i * 2] * sw, q[i * 2 + 1] * sh)) } else if (m.tool !in REFRAME) { drawCircle(Color.Black.copy(.4f), 12.dp.toPx(), o); drawCircle(Color.White, 10.dp.toPx(), o); drawArc(Color(0xFF1D1A20), -60f, 250f, false, o - Offset(4.5.dp.toPx(), 4.5.dp.toPx()), Size(9.dp.toPx(), 9.dp.toPx()), style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round)) } } }
                typed?.let { t -> drawTyping(t, blink) }
                if (!playing && m.overlay == "normal" && m.tool == "splitscreen") for (c in cuts(geo.cells(p, pos))) { val o = c.grip(sw, sh); val l = if (c.vert) Offset(0f, 15.dp.toPx()) else Offset(15.dp.toPx(), 0f); drawLine(Color.Black.copy(.45f), o - l, o + l, 10.dp.toPx(), StrokeCap.Round); drawLine(OnPicture, o - l, o + l, 6.dp.toPx(), StrokeCap.Round) }
                if (m.overlay == "track") { val o = Offset(Trk.x * sw, Trk.y * sh); val r = Trk.r * min(sw, sh); drawCircle(Color.Black.copy(.45f), r, o, style = Stroke(5.dp.toPx())); drawCircle(OnPicture, r, o, style = Stroke(2.5.dp.toPx())); drawLine(OnPicture, o - Offset(9.dp.toPx(), 0f), o + Offset(9.dp.toPx(), 0f), 2.dp.toPx()); drawLine(OnPicture, o - Offset(0f, 9.dp.toPx()), o + Offset(0f, 9.dp.toPx()), 2.dp.toPx()); drawCircle(Color.White, 8.dp.toPx(), o + Offset(r, 0f)) }
                if (stroke.size >= 2) { if (m.overlay == "path") drawPath(Path().apply { moveTo(stroke[0] * sw, stroke[1] * sh); for (i in 1 until stroke.size / 2) lineTo(stroke[i * 2] * sw, stroke[i * 2 + 1] * sh) }, OnPicture, style = Stroke(2.5.dp.toPx())) else InkPainter.draw(drawContext.canvas.nativeCanvas, listOf(com.riyadm.vidkiln.model.Stroke(m.brush.tool, stroke, m.brush.color, m.brush.size)), sw, sh) }
            }
        }
        if (paints && lens.z > 1.01f) Row(Modifier.align(Alignment.TopEnd).padding(8.dp).heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(Color.Black.copy(.62f)).clickable(role = Role.Button) { scope.launch { lens.glide(1f, 0f, 0f, view, base) } }.semantics { contentDescription = "Reset zoom" }.padding(horizontal = 14.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { Icon(Icons.Rounded.ZoomOutMap, null, Modifier.size(20.dp), tint = Color.White); Text("%.1f×".format(lens.z), style = Digits, color = Color.White) }
    }
}
/** Guides sit on footage, so they keep one bright colour in both themes. */
private val OnPicture = Color(0xFFFFC23D)
private val KEEP = setOf("transform", "keys", "adjust", "filter", "fx", "blend", "anim", "splitscreen")

/** Shows the untouched source frame so painted strokes line up with the footage, not the canvas. */
@Composable private fun BoxScope.BrushOverlay(m: EditorModel) { val it = m.item ?: return; val s = it.src ?: return; val img by produceState<ImageBitmap?>(null, it.id) { val t = m.time; val p = Project(w = s.dw, h = s.dh, main = listOf(Item(id = it.id, kind = it.kind, src = s, trimIn = if (s.video) it.srcTime(m.rel(it)) else 0, dur = SEC))); t.let { }; value = m.player.still(p, 0, 1080)?.asImageBitmap() }
    BoxWithConstraints(Modifier.fillMaxSize(), Alignment.Center) { val mw = maxWidth; val mh = maxHeight; val a = s.dw.toFloat() / s.dh.coerceAtLeast(1); val w = minOf(mw, mh * a); Box(Modifier.size(w, w / a)) { Canvas(Modifier.requiredSize(mw, mh)) { drawRect(Color.Black) }; img?.let { b -> Image(b, "Frame to paint on", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }; var live by remember { mutableStateOf<List<Float>>(emptyList()) }
        Canvas(Modifier.fillMaxSize().pointerInput(Unit) { awaitEachGesture { val d = awaitFirstDown(); d.consume(); val pts = arrayListOf(d.position.x / size.width, d.position.y / size.height); live = pts.toList(); var far = 0f; var off = false; while (true) { val ev = awaitPointerEvent(); if (ev.taken()) { off = true; break }; val ch = ev.changes.first(); if (!ch.pressed) break; ch.consume(); far += ch.positionChangeIgnoreConsumed().getDistance(); pts += ch.position.x / size.width; pts += ch.position.y / size.height; live = pts.toList() }; if (!off || far >= 24.dp.toPx()) MaskPaint.strokes += MaskStroke(pts, MaskPaint.size, m.brush.add); live = emptyList() } }) { (MaskPaint.strokes + if (live.isNotEmpty()) listOf(MaskStroke(live, MaskPaint.size, m.brush.add)) else emptyList()).forEach { k -> val c = (if (k.add) Color(0xFF34C98E) else Color(0xFFE5484D)).copy(.6f); val p = Path().apply { moveTo(k.pts[0] * size.width, k.pts[1] * size.height); if (k.pts.size == 2) lineTo(k.pts[0] * size.width + .5f, k.pts[1] * size.height); for (i in 1 until k.pts.size / 2) lineTo(k.pts[i * 2] * size.width, k.pts[i * 2 + 1] * size.height) }; drawPath(p, c, style = Stroke(k.size * min(size.width, size.height), cap = StrokeCap.Round, join = StrokeJoin.Round)) } } } } }
