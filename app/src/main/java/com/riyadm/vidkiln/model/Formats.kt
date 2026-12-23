package com.riyadm.vidkiln.model

import java.util.Locale

/** Subtitle and colour-table text formats. */
object Subs {
    data class Cue(val a: Long, val b: Long, val text: String)

    private val time = Regex("""(?:(\d{1,3}):)?(\d{1,2}):(\d{2})[,.](\d{1,3})\s*-->\s*(?:(\d{1,3}):)?(\d{1,2}):(\d{2})[,.](\d{1,3})""")
    fun parse(raw: String): List<Cue> {
        val lines = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split("\n"); val out = ArrayList<Cue>(); var i = 0
        while (i < lines.size) {
            val m = time.find(lines[i++]) ?: continue; val g = m.groupValues
            fun us(h: Int) = ((g[h].toLongOrNull() ?: 0) * 3600 + g[h + 1].toLong() * 60 + g[h + 2].toLong()) * SEC + g[h + 3].padEnd(3, '0').toLong() * 1000
            val t = StringBuilder(); while (i < lines.size && lines[i].isNotBlank()) { if (t.isNotEmpty()) t.append('\n'); t.append(lines[i++].replace(Regex("<[^>]+>|\\{\\\\[^}]+\\}"), "").trim()) }
            if (t.isNotBlank() && us(5) > us(1)) out += Cue(us(1), us(5), t.toString())
        }
        return out
    }
    private fun stamp(us: Long, sep: Char): String { val ms = us / 1000; return "%02d:%02d:%02d%c%03d".format(Locale.US, ms / 3600000, ms / 60000 % 60, ms / 1000 % 60, sep, ms % 1000) }
    /** A blank line ends a cue, so blank lines inside a caption are dropped. */
    private fun Cue.body() = text.lines().filter { it.isNotBlank() }.joinToString("\n")
    fun srt(c: List<Cue>) = c.sortedBy { it.a }.mapIndexed { i, q -> "${i + 1}\n${stamp(q.a, ',')} --> ${stamp(q.b, ',')}\n${q.body()}\n" }.joinToString("\n")
    fun vtt(c: List<Cue>) = "WEBVTT\n\n" + c.sortedBy { it.a }.joinToString("\n") { "${stamp(it.a, '.')} --> ${stamp(it.b, '.')}\n${it.body()}\n" }
    fun of(p: Project) = p.layers.filter { it.kind == Kind.TEXT && it.caption }.map { Cue(it.start, it.end, it.text?.text ?: "") }
}

/** 3D colour table, RGB bytes, red fastest. */
class Cube(val n: Int, val data: ByteArray) {
    companion object {
        /** Parses .cube (1D or 3D) and .3dl text. Tables are resampled to at most 33 points per axis. */
        fun parse(text: String): Cube {
            var n3 = 0; var n1 = 0; val v = ArrayList<Float>(); val lo = floatArrayOf(0f, 0f, 0f); val hi = floatArrayOf(1f, 1f, 1f); var mesh = false
            for (l0 in text.lineSequence()) {
                val l = l0.substringBefore('#').trim(); if (l.isEmpty()) continue; val f = l.split(Regex("\\s+"))
                when {
                    f[0] == "LUT_3D_SIZE" -> n3 = f[1].toInt(); f[0] == "LUT_1D_SIZE" -> n1 = f[1].toInt()
                    f[0] == "DOMAIN_MIN" -> for (i in 0..2) lo[i] = f[i + 1].toFloat(); f[0] == "DOMAIN_MAX" -> for (i in 0..2) hi[i] = f[i + 1].toFloat()
                    f.size > 3 && f.all { it.toFloatOrNull() != null } && v.isEmpty() -> mesh = true
                    f.size == 3 && f.all { it.toFloatOrNull() != null } -> f.forEach { v += it.toFloat() }
                }
            }
            require(v.size >= 6) { "No colour table found in this file" }
            if (n1 > 0) { require(v.size >= n1 * 3); return build(33) { r, g, b, o -> val c = floatArrayOf(r, g, b); for (k in 0..2) { val x = ((c[k] - lo[k]) / (hi[k] - lo[k])).coerceIn(0f, 1f) * (n1 - 1); val i = x.toInt().coerceAtMost(n1 - 2).coerceAtLeast(0); o[k] = v[i * 3 + k] + (v[minOf(i + 1, n1 - 1) * 3 + k] - v[i * 3 + k]) * (x - i) } } }
            val dl = mesh || n3 == 0
            val n = if (n3 > 0) n3 else Math.cbrt(v.size / 3.0).let { Math.round(it).toInt() }
            require(n in 2..129 && v.size >= n * n * n * 3) { "Colour table is incomplete" }
            val top = if (dl) v.max().let { m -> if (m <= 1f) 1f else (Integer.highestOneBit(m.toInt()) * 2 - 1).toFloat() } else 1f
            fun at(r: Int, g: Int, b: Int, k: Int) = v[(if (dl) (r * n + g) * n + b else (b * n + g) * n + r) * 3 + k] / top
            return build(minOf(n, 33)) { r, g, b, o ->
                val x = ((r - lo[0]) / (hi[0] - lo[0])).coerceIn(0f, 1f) * (n - 1); val y = ((g - lo[1]) / (hi[1] - lo[1])).coerceIn(0f, 1f) * (n - 1); val z = ((b - lo[2]) / (hi[2] - lo[2])).coerceIn(0f, 1f) * (n - 1)
                val i = x.toInt().coerceAtMost(n - 2); val j = y.toInt().coerceAtMost(n - 2); val m = z.toInt().coerceAtMost(n - 2); val fx = x - i; val fy = y - j; val fz = z - m
                for (k in 0..2) { fun l(jj: Int, mm: Int) = at(i, jj, mm, k) * (1 - fx) + at(i + 1, jj, mm, k) * fx
o[k] = (l(j, m) * (1 - fy) + l(j + 1, m) * fy) * (1 - fz) + (l(j, m + 1) * (1 - fy) + l(j + 1, m + 1) * fy) * fz }
            }
        }
        inline fun build(n: Int, f: (Float, Float, Float, FloatArray) -> Unit): Cube {
            val d = ByteArray(n * n * n * 3); val o = FloatArray(3); var i = 0; val s = 1f / (n - 1)
            for (b in 0 until n) for (g in 0 until n) for (r in 0 until n) { f(r * s, g * s, b * s, o); for (k in 0..2) d[i++] = (o[k].coerceIn(0f, 1f) * 255 + .5f).toInt().toByte() }
            return Cube(n, d)
        }
    }
}
