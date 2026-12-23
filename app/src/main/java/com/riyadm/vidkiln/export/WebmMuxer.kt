package com.riyadm.vidkiln.export

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.max
import kotlin.math.roundToLong

/** Growing byte buffer with the few Matroska building blocks. */
private class Ebml(n: Int = 256) {
    var b = ByteArray(n); var n = 0
    fun raw(d: ByteArray, off: Int = 0, len: Int = d.size): Ebml { if (n + len > b.size) b = b.copyOf(max(b.size * 2, n + len)); System.arraycopy(d, off, b, n, len); n += len; return this }
    fun num(v: Long, bytes: Int): Ebml = raw(ByteArray(bytes) { i -> (v ushr 8 * (bytes - 1 - i)).toByte() })
    fun id(v: Long): Ebml = num(v, if (v > 0xFFFFFF) 4 else if (v > 0xFFFF) 3 else if (v > 0xFF) 2 else 1)
    /** All sizes use as few bytes as they need, except where [wide] keeps room to fill one in later. */
    fun size(v: Long, wide: Boolean = false): Ebml { val k = if (wide) 8 else width(v); return num(v or (1L shl 7 * k), k) }
    fun head(id: Long, size: Long) = id(id).size(size)
    fun bytes(id: Long, d: ByteArray) = head(id, d.size.toLong()).raw(d)
    fun text(id: Long, s: String) = bytes(id, s.toByteArray())
    fun uint(id: Long, v: Long, bytes: Int = 0): Ebml { val k = if (bytes > 0) bytes else ((64 - java.lang.Long.numberOfLeadingZeros(v) + 7) / 8).coerceAtLeast(1); return head(id, k.toLong()).num(v, k) }
    fun sint(id: Long, v: Long): Ebml { var k = 1; while (k < 8 && (v shl 64 - 8 * k shr 64 - 8 * k) != v) k++; return head(id, k.toLong()).num(v, k) }
    fun real(id: Long, v: Double) = head(id, 8).num(v.toRawBits(), 8)
    fun box(id: Long, fill: Ebml.() -> Unit): Ebml { val e = Ebml(); e.fill(); return head(id, e.n.toLong()).raw(e.b, 0, e.n) }
    companion object { fun width(v: Long): Int { var k = 1; while (k < 8 && v >= (1L shl 7 * k) - 1) k++; return k } }
}

/**
 * Writes WebM with an optional alpha picture beside each colour picture, and one sound track.
 * Packets may arrive from two threads and in any order between the tracks; each track must be in order itself.
 * Android's own muxer cannot store alpha.
 */
class WebmMuxer(f: File, private val codec: String, private val w: Int, private val h: Int, private val fps: Int, private val alpha: Boolean, private var heard: Boolean) {
    /** [codec] is A_OPUS, or A_FLAC where the phone has no Opus encoder. [delayNs] of run-in are dropped by the player. */
    class Sound(val codec: String, val priv: ByteArray, val rate: Int, val ch: Int, val delayNs: Long = 0, val rollNs: Long = 0)
    private class Packet(val us: Long, val key: Boolean, val data: ByteArray, val add: ByteArray?, val trimNs: Long)

    private val r = RandomAccessFile(f, "rw").apply { setLength(0) }
    private var sound: Sound? = null; private val pics = ArrayDeque<Packet>(); private val pcm = ArrayDeque<Packet>(); private var picsEnd = false; private var pcmEnd = !heard; private var started = false; private var closed = false
    private var data = 0L; private val body = Ebml(1 shl 16); private var clusterMs = -1L; private var lastPic = -1L; private var lastAt = 0L; private val cues = ArrayList<LongArray>()
    /** Pictures written so far, and those that a player can jump to. */
    var count = 0; private set
    val stops get() = cues.size

    /** Has to come before any sound can be written. Pictures wait until then. */
    @Synchronized fun track(s: Sound) { sound = s; pump() }
    /** [key]: both the colour and the alpha picture can be decoded without earlier ones. */
    @Synchronized fun picture(us: Long, key: Boolean, colour: ByteArray, alpha: ByteArray?) { pics += Packet(us, key, colour, alpha, 0); pump() }
    @Synchronized fun sound(us: Long, data: ByteArray, trimNs: Long = 0) { pcm += Packet(us, true, data, null, trimNs); pump() }
    @Synchronized fun endPictures() { picsEnd = true; pump() }
    @Synchronized fun endSound() { pcmEnd = true; if (sound == null) heard = false; pump() }

    /** Writes everything whose place in the file is certain: players want packets of all tracks in time order. */
    private fun pump() {
        if (closed || heard && sound == null) return
        if (!started) { if (pics.isEmpty() && pcm.isEmpty()) return; started = true; val x = head(0.0, 0); r.write(x.b, 0, x.n) }
        while (true) {
            val v = pics.firstOrNull(); val a = pcm.firstOrNull(); if (v == null && !picsEnd || a == null && !pcmEnd) return
            if (v != null && (a == null || v.us <= a.us)) { pics.removeFirst(); put(v, true) } else if (a != null) { pcm.removeFirst(); put(a, false) } else return
        }
    }
    private fun put(p: Packet, pic: Boolean) {
        val ms = (p.us + 500) / 1000
        // A cluster begins at each picture that can be jumped to. Times inside one are 16 bit, so it cannot run on for ever.
        if (clusterMs < 0 || pic && p.key && body.n > 0 || ms - clusterMs > 5000 && (pic || picsEnd) || ms - clusterMs > 30_000 || body.n > 8 shl 20) { flush(); clusterMs = ms; if (pic && p.key) cues += longArrayOf(ms, r.filePointer - data) }
        val block = Ebml(4 + p.data.size).size(if (pic) 1 else 2).num(ms - clusterMs, 2)
        if (pic && p.add == null || !pic && p.trimNs == 0L) block.num(if (p.key) 0x80 else 0, 1).raw(p.data).let { body.head(0xA3, it.n.toLong()).raw(it.b, 0, it.n) }
        else { block.num(0, 1).raw(p.data); body.box(0xA0) { head(0xA1, block.n.toLong()).raw(block.b, 0, block.n); p.add?.let { d -> box(0x75A1) { box(0xA6) { uint(0xEE, 1); bytes(0xA5, d) } } }; if (!p.key) sint(0xFB, lastPic - ms); if (p.trimNs != 0L) sint(0x75A2, p.trimNs) } }
        if (pic) { lastPic = ms; count++ }; lastAt = max(lastAt, p.us)
    }
    private fun flush() { if (body.n == 0) return; val t = Ebml().uint(0xE7, clusterMs); val x = Ebml().head(0x1F43B675, (t.n + body.n).toLong()).raw(t.b, 0, t.n); r.write(x.b, 0, x.n); r.write(body.b, 0, body.n); body.n = 0 }

    /** Everything before the first cluster. The length never changes, so the real values are written over it at the end. */
    private fun head(ms: Double, cueAt: Long, end: Long = 0): Ebml {
        val o = Ebml(512); val s = sound
        o.box(0x1A45DFA3) { uint(0x4286, 1); uint(0x42F7, 1); uint(0x42F2, 4); uint(0x42F3, 8); text(0x4282, if (s?.codec == "A_FLAC") "matroska" else "webm"); uint(0x4287, 4); uint(0x4285, 2) }
        val info = Ebml().box(0x1549A966) { uint(0x2AD7B1, 1_000_000); text(0x4D80, "VidKiln"); text(0x5741, "VidKiln"); real(0x4489, ms) }
        val tracks = Ebml().box(0x1654AE6B) {
            box(0xAE) { uint(0xD7, 1); uint(0x73C5, 1); uint(0x83, 1); uint(0x9C, 0); text(0x22B59C, "und"); text(0x86, codec); uint(0x23E383, (1e9 / fps).roundToLong()); if (alpha) uint(0x55EE, 1)
                box(0xE0) { uint(0xB0, w.toLong()); uint(0xBA, h.toLong()); uint(0x9A, 2); if (alpha) uint(0x53C0, 1); box(0x55B0) { uint(0x55B1, 1); uint(0x55B7, 1); uint(0x55B8, 2); uint(0x55B9, 1); uint(0x55BA, 1); uint(0x55BB, 1) } } }  // BT.709, video range
            if (s != null) box(0xAE) { uint(0xD7, 2); uint(0x73C5, 2); uint(0x83, 2); uint(0x9C, 0); text(0x22B59C, "und"); text(0x86, s.codec); if (s.delayNs > 0) uint(0x56AA, s.delayNs); if (s.rollNs > 0) uint(0x56BB, s.rollNs); bytes(0x63A2, s.priv); box(0xE1) { real(0xB5, s.rate.toDouble()); uint(0x9F, s.ch.toLong()); if (s.codec == "A_FLAC") uint(0x6264, 16) } }
        }
        fun toc(a: Long, b: Long) = Ebml().box(0x114D9B74) { for ((id, at) in listOf(0x1549A966L to a, 0x1654AE6BL to b, 0x1C53BB6BL to cueAt)) box(0x4DBB) { head(0x53AB, 4).num(id, 4); uint(0x53AC, at, 8) } }
        val n = toc(0, 0).n.toLong(); o.id(0x18538067); if (end > 0) o.size(end - o.n - 8, true) else o.num(0x01FFFFFFFFFFFFFF, 8); data = o.n.toLong()
        val t = toc(n, n + info.n); return o.raw(t.b, 0, t.n).raw(info.b, 0, info.n).raw(tracks.b, 0, tracks.n)
    }

    /** Writes what is left, the index and the real length. [us] is the exact running time. */
    @Synchronized fun finish(us: Long) {
        picsEnd = true; pcmEnd = true; if (sound == null) heard = false; pump(); check(started) { "Nothing was written" }; flush(); val at = r.filePointer
        if (cues.isNotEmpty()) { val c = Ebml().box(0x1C53BB6B) { for ((t, p) in cues.map { it[0] to it[1] }) box(0xBB) { uint(0xB3, t); box(0xB7) { uint(0xF7, 1); uint(0xF1, p) } } }; r.write(c.b, 0, c.n) }
        val end = r.filePointer; r.seek(0); val x = head(max(us, lastAt) / 1000.0, if (cues.isEmpty()) 0 else at - data, end); r.write(x.b, 0, x.n); close()
    }
    @Synchronized fun close() { if (!closed) { closed = true; r.close() } }
}

/** Reads the parts of Opus and FLAC streams a container has to know about. */
object SoundPackets {
    /** Samples at 48 kHz in an Opus packet. */
    fun opus(p: ByteArray): Int {
        if (p.isEmpty()) return 0; val t = p[0].toInt() and 255; val c = t shr 3
        val one = if (c < 12) listOf(480, 960, 1920, 2880)[c and 3] else if (c < 16) listOf(480, 960)[c and 1] else 120 shl (c and 3)
        return one * when (t and 3) { 0 -> 1; 1, 2 -> 2; else -> (p.getOrElse(1) { 0 }.toInt() and 63) }
    }
    /** What Android's Opus encoder hands over first: a bare OpusHead, or three marked sections with the run-in and pre-roll added. */
    fun opusSetup(csd: ByteArray?, delay: ByteArray?, roll: ByteArray?, ch: Int): WebmMuxer.Sound {
        fun le(b: ByteArray, at: Int, n: Int): Long { var v = 0L; for (i in n - 1 downTo 0) v = v shl 8 or (b[at + i].toLong() and 255); return v }
        var head = csd; var d = delay?.takeIf { it.size >= 8 }?.let { le(it, 0, 8) } ?: -1L; var ro = roll?.takeIf { it.size >= 8 }?.let { le(it, 0, 8) } ?: 80_000_000L
        if (csd != null && csd.size > 16 && String(csd, 0, 5, Charsets.US_ASCII) == "AOPUS") { var p = 0; while (p + 16 <= csd.size) { val id = String(csd, p, 8, Charsets.US_ASCII); val n = le(csd, p + 8, 8).toInt(); p += 16; if (n < 0 || p + n > csd.size) break; when (id) { "AOPUSHDR" -> head = csd.copyOfRange(p, p + n); "AOPUSDLY" -> if (n >= 8) d = le(csd, p, 8); "AOPUSPRL" -> if (n >= 8) ro = le(csd, p, 8) }; p += n } }
        val h = head?.takeIf { it.size >= 19 && String(it, 0, 8, Charsets.US_ASCII) == "OpusHead" } ?: ("OpusHead".toByteArray() + byteArrayOf(1, ch.toByte(), 0x38, 1, 0x80.toByte(), 0xBB.toByte(), 0, 0, 0, 0, 0))
        val skip = if (d >= 0) (d * 48_000 + 500_000_000) / 1_000_000_000 else le(h, 10, 2); h[10] = skip.toByte(); h[11] = (skip shr 8).toByte()  // both places must agree
        return WebmMuxer.Sound("A_OPUS", h, 48_000, ch, skip * 1_000_000_000 / 48_000, ro)
    }

    /** A minimal FLAC stream header, for an encoder that does not hand one over: any block size, unknown length, 16 bit. */
    fun flacSetup(rate: Int, ch: Int): ByteArray { val v = rate.toLong() shl 44 or ((ch - 1).toLong() shl 41) or (15L shl 36); return "fLaC".toByteArray() + byteArrayOf(-128, 0, 0, 34, 0, 16, -1, -1, 0, 0, 0, 0, 0, 0) + ByteArray(8) { (v ushr 56 - 8 * it).toByte() } + ByteArray(16) }
    /** Length of the FLAC stream header at the start of [b], or 0 if there is none. */
    fun flacHead(b: ByteArray): Int { if (b.size < 42 || String(b, 0, 4, Charsets.US_ASCII) != "fLaC") return 0; var p = 4; while (p + 4 <= b.size) { val last = b[p] < 0; p += 4 + ((b[p + 1].toInt() and 255 shl 16) or (b[p + 2].toInt() and 255 shl 8) or (b[p + 3].toInt() and 255)); if (last) return p }; return 0 }
    /** Splits a buffer into FLAC frames: offset, length, samples. An encoder may hand over several at once, and a block must hold one. */
    fun flac(b: ByteArray, from: Int = 0): List<IntArray> {
        val at = ArrayList<IntArray>(); var i = from; while (i + 6 < b.size) { val n = if (b[i].toInt() == -1 && b[i + 1].toInt() and 0xFE == 0xF8) flacFrame(b, i) else 0; if (n > 0) { at += intArrayOf(i, n); i += 6 } else i++ }
        return at.mapIndexed { k, a -> intArrayOf(a[0], (at.getOrNull(k + 1)?.get(0) ?: b.size) - a[0], a[1]) }
    }
    /** Samples in the frame whose header starts at [p], or 0 if this is no header. The checksum makes chance hits unlikely. */
    private fun flacFrame(b: ByteArray, p: Int): Int {
        fun u(i: Int) = b.getOrElse(p + i) { 0 }.toInt() and 255
        val bs = u(2) shr 4; val sr = u(2) and 15; if (bs == 0 || sr == 15 || u(3) and 1 != 0) return 0; val lead = Integer.numberOfLeadingZeros((u(4) xor 255) shl 24 or 0xFFFFFF).coerceAtMost(7); var q = 4 + (if (lead == 0) 1 else lead)
        val n = when (bs) { 1 -> 192; in 2..5 -> 576 shl bs - 2; 6 -> u(q++) + 1; 7 -> { q += 2; (u(q - 2) shl 8 or u(q - 1)) + 1 }; else -> 256 shl bs - 8 }; q += when (sr) { 12 -> 1; 13, 14 -> 2; else -> 0 }
        var c = 0; for (i in 0 until q) { c = c xor u(i); repeat(8) { c = if (c and 128 != 0) c shl 1 xor 0x107 else c shl 1 } }; return if (c and 255 == u(q)) n else 0
    }
}
