package com.riyadm.vidkiln.data

import java.io.ByteArrayOutputStream

/** A protobuf message read without a schema: values by field number. Bad input ends in an [IllegalStateException], never in a wild read or without end. */
class Pb(private val b: ByteArray, from: Int = 0, to: Int = b.size, private val left: IntArray = intArrayOf(WORK)) {
    private class V(val wire: Int, val n: Long, val a: Int = 0, val z: Int = 0)
    private val f = HashMap<Int, ArrayList<V>>()

    /** [left] is shared by a message and everything inside it, so a small file cannot unfold into more than memory holds. */
    private fun spend(n: Int) { left[0] -= n; check(left[0] >= 0) { BIG } }

    init {
        var p = from; var seen = 0; spend(4)
        fun varint(): Long { var r = 0L; var s = 0; while (true) { check(p < to && s < 70) { BAD }; val x = b[p++].toInt(); r = r or ((x and 127).toLong() shl s); if (x >= 0) return r; s += 7 } }
        while (p < to) {
            spend(1); check(++seen <= MANY) { BIG }; val t = varint(); val v = when ((t and 7).toInt()) {
                0 -> V(0, varint())
                1 -> { check(p + 8 <= to) { BAD }; p += 8; V(1, le(p - 8, 8)) }
                2 -> { val l = varint(); check(l in 0..(to - p).toLong()) { BAD }; p += l.toInt(); V(2, 0, p - l.toInt(), p) }
                5 -> { check(p + 4 <= to) { BAD }; p += 4; V(5, le(p - 4, 4)) }
                else -> error(BAD)
            }
            f.getOrPut((t ushr 3).toInt()) { ArrayList() }.add(v)
        }
    }
    private fun le(p: Int, n: Int): Long { var r = 0L; for (i in 0 until n) r = r or ((b[p + i].toLong() and 255) shl (8 * i)); return r }
    private fun last(n: Int, vararg wire: Int): V? = f[n]?.lastOrNull { it.wire in wire }

    fun has(n: Int) = n in f
    fun long(n: Int, d: Long = 0) = last(n, 0, 1, 5)?.n ?: d
    fun int(n: Int, d: Int = 0) = last(n, 0, 5)?.n?.toInt() ?: d
    fun bool(n: Int, d: Boolean = false) = last(n, 0)?.let { it.n != 0L } ?: d
    /** Not-a-number and infinity count as absent. */
    fun float(n: Int, d: Float = 0f) = (last(n, 5)?.let { Float.fromBits(it.n.toInt()) } ?: last(n, 1)?.let { Double.fromBits(it.n).toFloat() })?.takeIf { it.isFinite() } ?: d
    fun str(n: Int): String? = last(n, 2)?.let { String(b, it.a, it.z - it.a, Charsets.UTF_8) }
    fun bytes(n: Int): ByteArray? = last(n, 2)?.let { b.copyOfRange(it.a, it.z) }
    fun msg(n: Int): Pb? = last(n, 2)?.let { Pb(b, it.a, it.z, left) }
    fun msgs(n: Int): List<Pb> = f[n].orEmpty().filter { it.wire == 2 }.also { check(it.size <= MANY / 20) { BIG } }.map { Pb(b, it.a, it.z, left) }
    /** Repeated numbers, whether they were written one by one or packed. */
    fun floats(n: Int): List<Float> = f[n].orEmpty().flatMap { v -> spend(if (v.wire == 2) (v.z - v.a) * 2 else 8); when (v.wire) { 5 -> listOf(Float.fromBits(v.n.toInt())); 2 -> (v.a..v.z - 4 step 4).map { Float.fromBits(le(it, 4).toInt()) }; else -> emptyList() } }.map { if (it.isFinite()) it else 0f }
    fun ints(n: Int): List<Int> = f[n].orEmpty().flatMap { v -> spend(if (v.wire == 2) (v.z - v.a) * 8 else 8); when (v.wire) {
        0, 5 -> listOf(v.n.toInt())
        2 -> { val l = ArrayList<Int>(); var p = v.a; while (p < v.z) { var r = 0L; var s = 0; while (p < v.z && s < 70) { val x = b[p++].toInt(); r = r or ((x and 127).toLong() shl s); s += 7; if (x >= 0) break }; l += r.toInt() }; l }
        else -> emptyList() } }

    companion object { const val BAD = "This project file is damaged"; const val BIG = "This project is too large to open"; private const val WORK = 20_000_000; private const val MANY = 1_000_000 }
}

/** Writes the same format; the tests build their sample files with it. */
class PbOut {
    private val o = ByteArrayOutputStream()
    private fun varint(x: Long) { var v = x; while (v and 127L.inv() != 0L) { o.write((v.toInt() and 127) or 128); v = v ushr 7 }; o.write(v.toInt()) }
    private fun tag(n: Int, w: Int) = varint((n.toLong() shl 3) or w.toLong())
    fun int(n: Int, v: Int) = apply { tag(n, 0); varint(v.toLong()) }
    fun long(n: Int, v: Long) = apply { tag(n, 0); varint(v) }
    fun bool(n: Int, v: Boolean) = int(n, if (v) 1 else 0)
    fun float(n: Int, v: Float) = apply { tag(n, 5); val x = v.toRawBits(); for (i in 0..3) o.write(x ushr (8 * i)) }
    fun bytes(n: Int, v: ByteArray) = apply { tag(n, 2); varint(v.size.toLong()); o.write(v) }
    fun str(n: Int, v: String) = bytes(n, v.toByteArray())
    fun msg(n: Int, f: PbOut.() -> Unit) = bytes(n, PbOut().apply(f).done())
    fun floats(n: Int, vararg v: Float) = apply { v.forEach { float(n, it) } }
    fun packed(n: Int, vararg v: Int) = bytes(n, PbOut().also { p -> v.forEach { p.varint(it.toLong()) } }.done())
    fun done(): ByteArray = o.toByteArray()
}
