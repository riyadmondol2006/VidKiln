package com.riyadm.vidkiln.engine.media

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Reads and writes the HDR10 boxes of an MP4 file: `mdcv` (mastering display) and `clli` (light levels). Android's own reader skips both, its writer only knows them
 * from Android 13 on and stores the darkest mastering level 10,000 times too bright, and the real light levels are only known once the last frame is drawn.
 * All of it passes through the 25-byte form that MediaFormat calls hdr-static-info.
 */
object Mp4Hdr {
    private class Box(val type: String, val at: Long, val size: Long, val head: Int) { val body get() = at + head; val end get() = at + size }
    private fun FileChannel.bytes(at: Long, n: Int): ByteBuffer { val b = ByteBuffer.allocate(n); while (b.hasRemaining()) if (read(b, at + b.position()) <= 0) break; b.flip(); return b }
    private fun FileChannel.box(at: Long, end: Long): Box? {
        if (at + 8 > end) return null; val b = bytes(at, 16); if (b.limit() < 8) return null; var n = b.getInt(0).toLong() and 0xFFFFFFFFL; var head = 8; val type = String(b.array(), 4, 4, Charsets.ISO_8859_1)
        if (n == 1L && b.limit() == 16) { n = b.getLong(8); head = 16 } else if (n == 0L) n = end - at; return if (n < head || at + n > end) null else Box(type, at, n, head)
    }
    private fun FileChannel.inside(from: Long, end: Long): List<Box> { val l = ArrayList<Box>(); var at = from; while (l.size < 10_000) { val b = box(at, end) ?: break; l += b; at = b.end }; return l }
    /** The boxes from `moov` down to the first video sample entry. */
    private fun FileChannel.path(): List<Box>? {
        val moov = inside(0, size()).find { it.type == "moov" } ?: return null
        for (trak in inside(moov.body, moov.end).filter { it.type == "trak" }) {
            val l = arrayListOf(moov, trak); for (n in listOf("mdia", "minf", "stbl", "stsd")) l += inside(l.last().body, l.last().end).find { it.type == n } ?: break
            if (l.size == 6) { val e = box(l[5].body + 8, l[5].end); if (e != null && e.type in VIDEO) return l + e }
        }
        return null
    }
    private val VIDEO = setOf("hvc1", "hev1", "av01", "vp09", "avc1", "avc3", "dvh1", "dvhe", "dva1", "dvav", "dav1")
    /** Fixed fields of a video sample entry before its own boxes begin. */
    private const val FIXED = 78

    fun read(ch: FileChannel): ByteArray? = runCatching {
        val e = ch.path()?.last() ?: return null; val l = ch.inside(e.body + FIXED, e.end); val m = l.find { it.type == "mdcv" && it.size >= it.head + 24 }; val c = l.find { it.type == "clli" && it.size >= it.head + 4 }; if (m == null && c == null) return null
        val o = ByteBuffer.wrap(com.riyadm.vidkiln.engine.gl.HdrMath.info()).order(ByteOrder.LITTLE_ENDIAN)
        if (m != null) { val b = ch.bytes(m.body, 24); for ((i, k) in intArrayOf(4, 5, 0, 1, 2, 3, 6, 7).withIndex()) o.putShort(1 + i * 2, b.getShort(k * 2)); val top = b.getInt(16).toLong() and 0xFFFFFFFFL; val low = b.getInt(20).toLong() and 0xFFFFFFFFL; o.putShort(17, ((top + 5000) / 10000).coerceIn(1, 10000).toShort()); o.putShort(19, low.coerceAtMost(65535).toShort()) }
        if (c != null) { val b = ch.bytes(c.body, 4); o.putShort(21, b.getShort(0)); o.putShort(23, b.getShort(2)) }
        o.array()
    }.getOrNull()
    fun read(c: Context, uri: String): ByteArray? = runCatching {
        when {
            uri.startsWith("asset:") -> null
            uri.startsWith("content:") -> c.contentResolver.openFileDescriptor(Uri.parse(uri), "r")!!.use { p -> FileInputStream(p.fileDescriptor).channel.use(::read) }
            else -> FileInputStream(if (uri.startsWith("/")) uri else Uri.parse(uri).path!!).channel.use(::read)
        }
    }.getOrNull()

    private fun boxes(info: ByteArray): ByteArray {
        val i = ByteBuffer.wrap(info).order(ByteOrder.LITTLE_ENDIAN); val o = ByteBuffer.allocate(44); o.putInt(32).put("mdcv".toByteArray()); for (k in intArrayOf(2, 3, 4, 5, 0, 1, 6, 7)) o.putShort(i.getShort(1 + k * 2))
        o.putInt((i.getShort(17).toInt() and 0xFFFF) * 10000); o.putInt(i.getShort(19).toInt() and 0xFFFF); o.putInt(12).put("clli".toByteArray()).putShort(i.getShort(21)).putShort(i.getShort(23)); return o.array()
    }
    /** Puts [info] into a finished file: over the boxes that are there, or as new ones where the index can grow. False leaves the file as it was. */
    fun write(f: File, info: ByteArray): Boolean = runCatching { RandomAccessFile(f, "rw").use { r ->
        val ch = r.channel; val p = ch.path() ?: return false; val e = p.last(); val l = ch.inside(e.body + FIXED, e.end); val new = boxes(info); val m = l.find { it.type == "mdcv" && it.size == 32L }; val c = l.find { it.type == "clli" && it.size == 12L }
        if (m != null && c != null) { r.seek(m.at); r.write(new, 0, 32); r.seek(c.at); r.write(new, 32, 12); return true }
        // New boxes make the index longer. Sample positions must not move, so it has to be the last thing in the file or be followed by spare room.
        if (m != null || c != null) return false; val moov = p[0]; val next = ch.box(moov.end, ch.size()); val spare = next?.takeIf { it.type == "free" && it.head == 8 && it.size >= 52 }; if (next != null && spare == null || moov.size > 64_000_000 || p.any { it.head != 8 }) return false
        val tail = ch.bytes(e.end, (moov.end - e.end).toInt()).array(); r.seek(e.end); r.write(new); r.write(tail); if (spare != null) { r.writeInt((spare.size - 44).toInt()); r.writeBytes("free") }
        for (b in p) { r.seek(b.at); r.writeInt((b.size + 44).toInt()) }; true
    } }.getOrDefault(false)
}
