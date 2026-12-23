package com.riyadm.vidkiln.engine

import android.content.Context
import com.riyadm.vidkiln.model.Item
import com.riyadm.vidkiln.model.Kind
import com.riyadm.vidkiln.model.Project
import com.riyadm.vidkiln.model.styled
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Where items land on the canvas. Shared by the renderer and the touch handles. */
class Geometry(ctx: Context) {
    private val text = TextPainter(ctx)

    /** Unscaled item size on a canvas of w x h. */
    fun baseSize(it: Item, w: Int, h: Int, rel: Long): Pair<Float, Float> {
        val ref = min(w, h).toFloat()
        return when (it.kind) {
            Kind.VIDEO, Kind.IMAGE -> {
                val sw = (it.src?.dw ?: 16).coerceAtLeast(1) * (1 - it.v("cl", rel) - it.v("cr", rel)).coerceAtLeast(.02f); val sh = (it.src?.dh ?: 9).coerceAtLeast(1) * (1 - it.v("ct", rel) - it.v("cb", rel)).coerceAtLeast(.02f)
                when (it.fit) { "fill" -> w.toFloat() to h.toFloat(); "stretch" -> w.toFloat() to h.toFloat(); else -> { val s = min(w / sw, h / sh); sw * s to sh * s } }
            }
            Kind.TEXT -> text.measure(it.styled(rel) ?: com.riyadm.vidkiln.model.TextStyle(), w, ref.toInt()).let { q -> q.first.toFloat() to q.second.toFloat() }
            Kind.STICKER -> { val a = Stickers.aspect(it.sticker ?: ""); val s = ref * .32f; s * a to s }
            Kind.GROUP -> { val g = it.group; val a = g?.aspect ?: (w.toFloat() / h); val s = min(w / a, h.toFloat()); s * a to s }
            else -> w.toFloat() to h.toFloat()
        }
    }

    /** 2x3 matrix [a,b,c,d,e,f] of a parent chain, relative to the canvas centre in pixels. */
    fun world(p: Project, id: String?, t: Long, w: Int, h: Int, guard: Int = 0): FloatArray? {
        val it = p.find(id) ?: return null; if (guard > 8) return null; val r = (t - it.start).coerceIn(0, it.dur); val o = Anims.pose(it, r, Anims.perLetter(it), false)
        val s = it.v("scale", r); val an = (it.v("rot", r) + o.rot) * PI.toFloat() / 180; val a = cos(an) * s * it.v("sx", r) * o.sx; val b = sin(an) * s * it.v("sx", r) * o.sx; val c = -sin(an) * s * it.v("sy", r) * o.sy; val d = cos(an) * s * it.v("sy", r) * o.sy
        val m = floatArrayOf(a, b, c, d, (it.v("x", r) + o.dx) * w, (it.v("y", r) + o.dy) * h); val q = world(p, it.parent, t, w, h, guard + 1) ?: return m
        return floatArrayOf(q[0] * m[0] + q[2] * m[1], q[1] * m[0] + q[3] * m[1], q[0] * m[2] + q[2] * m[3], q[1] * m[2] + q[3] * m[3], q[0] * m[4] + q[2] * m[5] + q[4], q[1] * m[4] + q[3] * m[5] + q[5])
    }

    /** Corner positions (0..1, TL TR BL BR) with projective weights. [gx], [gy] widen the box around its centre without moving the pivot. */
    fun quad(p: Project, it: Item, rel: Long, t: Long, bw: Float, bh: Float, w: Int, h: Int, o: Pose, gx: Float = 1f, gy: Float = 1f): FloatArray {
        val s = it.v("scale", rel); val hw = bw / 2 * s * it.v("sx", rel) * o.sx; val hh = bh / 2 * s * it.v("sy", rel) * o.sy; val pvx = it.v("px", rel) * hw * 2; val pvy = it.v("py", rel) * hh * 2
        val rz = (it.v("rot", rel) + o.rot) * PI.toFloat() / 180; val rx = (it.v("rx", rel) + o.rx) * PI.toFloat() / 180; val ry = (it.v("ry", rel) + o.ry) * PI.toFloat() / 180; val cz = cos(rz); val sz = sin(rz); val cx = cos(rx); val sx = sin(rx); val cy = cos(ry); val sy = sin(ry)
        val dist = 1.8f * max(w, h); val zz = it.v("z", rel) * max(w, h) * .6f; val par = world(p, it.parent, t, w, h); val pts = FloatArray(8)
        for (i in 0..3) {
            var x = (if (i % 2 == 0) -hw else hw) * gx + it.v("c${CORNER[i]}x", rel) * hw * 2; var y = (if (i < 2) -hh else hh) * gy + it.v("c${CORNER[i]}y", rel) * hh * 2; x -= pvx; y -= pvy; var z = 0f
            val y1 = y * cx; z = y * sx; y = y1; val x1 = x * cy + z * sy; z = -x * sy + z * cy; x = x1; val x2 = x * cz - y * sz; y = x * sz + y * cz; x = x2; val k = dist / (dist - z - zz).coerceAtLeast(dist * .05f); x = (x + 0f) * k; y *= k
            var fx = x + pvx + (it.v("x", rel) + o.dx) * w; var fy = y + pvy + (it.v("y", rel) + o.dy) * h
            if (par != null) { val nx = par[0] * fx + par[2] * fy + par[4]; fy = par[1] * fx + par[3] * fy + par[5]; fx = nx }
            pts[i * 2] = fx / w + .5f; pts[i * 2 + 1] = fy / h + .5f
        }
        val x0 = pts[0]; val y0 = pts[1]; val xa = pts[2]; val ya = pts[3]; val xb = pts[4]; val yb = pts[5]; val xc = pts[6]; val yc = pts[7]
        val dx1 = xa - xc; val dy1 = ya - yc; val dx2 = xb - xc; val dy2 = yb - yc; val ex = x0 - xa + xc - xb; val ey = y0 - ya + yc - yb; val den = dx1 * dy2 - dx2 * dy1
        var g = 0f; var hq = 0f; if (abs(den) > 1e-7f) { g = (ex * dy2 - dx2 * ey) / den; hq = (dx1 * ey - ex * dy1) / den }; val ws = floatArrayOf(1f, g + 1, hq + 1, g + hq + 1); if (ws.any { v -> v <= .01f || !v.isFinite() }) ws.fill(1f)
        return FloatArray(12) { i -> if (i % 3 == 2) ws[i / 3] else pts[i / 3 * 2 + i % 3] }
    }


    companion object { private val CORNER = intArrayOf(0, 1, 3, 2) }
}
