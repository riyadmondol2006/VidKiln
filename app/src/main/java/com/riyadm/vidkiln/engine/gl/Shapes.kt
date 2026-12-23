package com.riyadm.vidkiln.engine.gl

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Mask shapes in a unit box, and the signed distance fields that give them soft edges at any size. */
object Shapes {
    val all: List<Pair<String, String>> = listOf("none" to "None", "rect" to "Rectangle", "ellipse" to "Circle", "triangle" to "Triangle", "tridown" to "Triangle down", "diamond" to "Diamond", "penta" to "Pentagon", "hexa" to "Hexagon", "octa" to "Octagon", "star" to "Star", "star8" to "Burst", "heart" to "Heart", "cloud" to "Cloud", "drop" to "Drop", "leaf" to "Leaf", "flower" to "Flower", "cross" to "Cross", "arrow" to "Arrow", "ring" to "Ring", "moon" to "Moon", "bubble" to "Speech bubble", "para" to "Parallelogram", "trap" to "Trapezoid", "arch" to "Kiln arch", "ticket" to "Ticket", "pill" to "Pill", "linear" to "Split line", "mirror" to "Band", "film" to "Film strip", "path" to "Freehand")

    private fun poly(n: Int, r2: Float = 0f, start: Float = -90f) = Path().apply {
        val c = if (r2 > 0) n * 2 else n
        for (i in 0 until c) { val a = (start + i * 360f / c) * PI.toFloat() / 180; val r = if (r2 > 0 && i % 2 == 1) r2 else .5f; val x = .5f + cos(a) * r; val y = .5f + sin(a) * r; if (i == 0) moveTo(x, y) else lineTo(x, y) }; close()
    }
    fun path(id: String, custom: List<Float> = emptyList()): Path = when (id) {
        "ellipse" -> Path().apply { addOval(RectF(0f, 0f, 1f, 1f), Path.Direction.CW) }
        "triangle" -> Path().apply { moveTo(.5f, 0f); lineTo(1f, 1f); lineTo(0f, 1f); close() }
        "tridown" -> Path().apply { moveTo(0f, 0f); lineTo(1f, 0f); lineTo(.5f, 1f); close() }
        "diamond" -> poly(4); "penta" -> poly(5); "hexa" -> poly(6); "octa" -> poly(8, start = -67.5f); "star" -> poly(5, .22f); "star8" -> poly(12, .36f)
        "heart" -> Path().apply { moveTo(.5f, .96f); cubicTo(.1f, .66f, 0f, .48f, 0f, .3f); cubicTo(0f, .1f, .15f, .02f, .27f, .02f); cubicTo(.38f, .02f, .46f, .09f, .5f, .2f); cubicTo(.54f, .09f, .62f, .02f, .73f, .02f); cubicTo(.85f, .02f, 1f, .1f, 1f, .3f); cubicTo(1f, .48f, .9f, .66f, .5f, .96f); close() }
        "cloud" -> Path().apply { addCircle(.25f, .6f, .22f, Path.Direction.CW); addCircle(.48f, .42f, .27f, Path.Direction.CW); addCircle(.75f, .57f, .23f, Path.Direction.CW); addRoundRect(RectF(.08f, .52f, .94f, .82f), .15f, .15f, Path.Direction.CW) }
        "drop" -> Path().apply { moveTo(.5f, 0f); cubicTo(.62f, .25f, .88f, .42f, .88f, .64f); cubicTo(.88f, .86f, .7f, 1f, .5f, 1f); cubicTo(.3f, 1f, .12f, .86f, .12f, .64f); cubicTo(.12f, .42f, .38f, .25f, .5f, 0f); close() }
        "leaf" -> Path().apply { moveTo(0f, 0f); lineTo(.5f, 0f); cubicTo(.8f, 0f, 1f, .2f, 1f, .5f); lineTo(1f, 1f); lineTo(.5f, 1f); cubicTo(.2f, 1f, 0f, .8f, 0f, .5f); close() }
        "flower" -> Path().apply { for (i in 0 until 6) { val a = i * PI.toFloat() / 3; addCircle(.5f + cos(a) * .28f, .5f + sin(a) * .28f, .21f, Path.Direction.CW) }; addCircle(.5f, .5f, .25f, Path.Direction.CW) }
        "cross" -> Path().apply { addRect(.33f, 0f, .67f, 1f, Path.Direction.CW); addRect(0f, .33f, 1f, .67f, Path.Direction.CW) }
        "arrow" -> Path().apply { moveTo(0f, .3f); lineTo(.55f, .3f); lineTo(.55f, .05f); lineTo(1f, .5f); lineTo(.55f, .95f); lineTo(.55f, .7f); lineTo(0f, .7f); close() }
        "ring" -> Path().apply { fillType = Path.FillType.EVEN_ODD; addCircle(.5f, .5f, .5f, Path.Direction.CW); addCircle(.5f, .5f, .3f, Path.Direction.CW) }
        "moon" -> Path().apply { addCircle(.5f, .5f, .5f, Path.Direction.CW); op(Path().apply { addCircle(.72f, .36f, .42f, Path.Direction.CW) }, Path.Op.DIFFERENCE) }
        "bubble" -> Path().apply { addRoundRect(RectF(0f, .04f, 1f, .76f), .18f, .18f, Path.Direction.CW); moveTo(.2f, .7f); lineTo(.2f, 1f); lineTo(.46f, .72f); close() }
        "para" -> Path().apply { moveTo(.25f, 0f); lineTo(1f, 0f); lineTo(.75f, 1f); lineTo(0f, 1f); close() }
        "trap" -> Path().apply { moveTo(.2f, 0f); lineTo(.8f, 0f); lineTo(1f, 1f); lineTo(0f, 1f); close() }
        "arch" -> Path().apply { moveTo(0f, 1f); lineTo(0f, .5f); arcTo(RectF(0f, 0f, 1f, 1f), 180f, 180f); lineTo(1f, 1f); close() }
        "ticket" -> Path().apply { addRoundRect(RectF(0f, .15f, 1f, .85f), .06f, .06f, Path.Direction.CW); op(Path().apply { addCircle(0f, .5f, .12f, Path.Direction.CW); addCircle(1f, .5f, .12f, Path.Direction.CW) }, Path.Op.DIFFERENCE) }
        "pill" -> Path().apply { addRoundRect(RectF(0f, .25f, 1f, .75f), .25f, .25f, Path.Direction.CW) }
        "linear" -> Path().apply { addRect(-1f, .5f, 2f, 2f, Path.Direction.CW) }
        "mirror" -> Path().apply { addRect(-1f, .3f, 2f, .7f, Path.Direction.CW) }
        "film" -> Path().apply { for (i in 0 until 3) addRoundRect(RectF(.02f + i * .33f, .1f, .32f + i * .33f, .9f), .04f, .04f, Path.Direction.CW) }
        "path" -> Path().apply { for (i in 0 until custom.size / 2) if (i == 0) moveTo(custom[0], custom[1]) else lineTo(custom[i * 2], custom[i * 2 + 1]); close() }
        else -> Path().apply { addRect(0f, 0f, 1f, 1f, Path.Direction.CW) }
    }

    /** 0.5 on the edge, larger inside. Covers the unit box plus a quarter on every side. */
    fun sdf(id: String, custom: List<Float>, n: Int = 192): FloatArray {
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ALPHA_8); val p = path(id, custom); p.transform(Matrix().apply { setTranslate(.25f, .25f); postScale(n / 1.5f, n / 1.5f) })
        Canvas(b).drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG)); val buf = java.nio.ByteBuffer.allocate(b.rowBytes * n); b.copyPixelsToBuffer(buf); val row = b.rowBytes; val a = buf.array()
        val inside = FloatArray(n * n); val outside = FloatArray(n * n); val big = 1e6f
        for (y in 0 until n) for (x in 0 until n) { val v = (a[y * row + x].toInt() and 255) / 255f; val i = y * n + x
            when { v >= 1f -> { outside[i] = 0f; inside[i] = big }; v <= 0f -> { outside[i] = big; inside[i] = 0f }; else -> { val d = .5f - v; outside[i] = if (d > 0) d * d else 0f; inside[i] = if (d < 0) d * d else 0f } } }
        edt(outside, n); edt(inside, n); b.recycle()
        val k = 1.5f / n / .75f
        return FloatArray(n * n) { .5f + (sqrt(inside[it]) - sqrt(outside[it])) * k }
    }
    /** Exact squared Euclidean distance transform (Felzenszwalb). */
    private fun edt(g: FloatArray, n: Int) {
        val f = FloatArray(n); val d = FloatArray(n); val v = IntArray(n); val z = FloatArray(n + 1)
        fun line(off: Int, st: Int) {
            for (q in 0 until n) f[q] = g[off + q * st]; var k = 0; v[0] = 0; z[0] = -1e20f; z[1] = 1e20f
            for (q in 1 until n) { var s: Float; do { val r = v[k]; s = (f[q] - f[r] + q * q - r * r) / (2f * (q - r)) } while (s <= z[k] && --k > -1); k++; v[k] = q; z[k] = if (k == 0) -1e20f else s; z[k + 1] = 1e20f }
            k = 0; for (q in 0 until n) { while (z[k + 1] < q) k++; val r = v[k]; d[q] = f[r] + (q - r) * (q - r) }
            for (q in 0 until n) g[off + q * st] = d[q]
        }
        for (x in 0 until n) line(x, n); for (y in 0 until n) line(y * n, 1)
    }
}
