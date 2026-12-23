package com.riyadm.vidkiln.engine.media

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.Inflater

/** Random access to a file or a stretch of one. Small reads share a window, so walking over headers stays cheap. One thread at a time. */
class Bytes(private val ch: FileChannel, private val from: Long = 0, len: Long = -1, private val owner: Closeable = ch) : Closeable {
    val size = if (len >= 0) len else ch.size() - from
    private val win = ByteArray(4096); private var at = 0L; private var have = 0
    /** Reads up to [n] bytes and says how many there were. */
    fun read(p: Long, b: ByteArray, off: Int = 0, n: Int = b.size): Int { val want = if (p < 0) 0 else minOf(n.toLong(), size - p).coerceAtLeast(0).toInt(); var k = 0; while (k < want) { val r = ch.read(ByteBuffer.wrap(b, off + k, want - k), from + p + k); if (r <= 0) break; k += r }; return k }
    /** The byte at [p], or -1 past the end. */
    fun at(p: Long): Int { if (p < at || p >= at + have) { if (p < 0 || p >= size) return -1; at = p; have = read(p, win); if (have <= 0) return -1 }; return win[(p - at).toInt()].toInt() and 255 }
    fun get(p: Long, n: Int): ByteArray { require(n in 0..MOST) { "Damaged file" }; check(p >= 0 && n <= size - p) { "The file ends too early" }; val b = ByteArray(n); check(read(p, b) == n) { "The file ends too early" }; return b }
    /** Big-endian unsigned number of [n] bytes. */
    fun uint(p: Long, n: Int): Long { var v = 0L; for (i in 0 until n) v = v shl 8 or at(p + i).coerceAtLeast(0).toLong(); return v }
    fun text(p: Long, n: Int) = String(get(p, n), Charsets.ISO_8859_1)
    override fun close() = owner.close()
    private companion object { const val MOST = 64 shl 20 }
}

/**
 * Matroska and WebM reader. Android's own extractor drops what sits in BlockAdditional, and that is where the transparency is.
 * Only headers are read when a file is opened; frames are found by walking clusters from the nearest index entry.
 */
class Webm(val f: Bytes) {
    class Track(val num: Long, val type: Int, val codec: String, val priv: ByteArray, val frameNs: Long, val alphaMode: Boolean, val w: Int, val h: Int, val rate: Double, val ch: Int, val delayNs: Long, internal val head: ByteArray, internal val zip: Boolean, val locked: Boolean) {
        val video get() = type == 1
        val audio get() = type == 2
    }
    /** One coded picture or sound packet: where its bytes are, and where the extra (alpha) bytes with id 1 are. */
    class Frame(val track: Long, val ns: Long, val key: Boolean, val pos: Long, val size: Int, val addPos: Long, val addSize: Int, val cluster: Long, val trimNs: Long) { val us get() = (ns + 500) / 1000 }
    /** [open] marks an element of unknown size, as live recorders write them. */
    private class El(val id: Long, val data: Long, val end: Long, val open: Boolean)

    var docType = ""; private set
    val tracks = ArrayList<Track>()
    var durationNs = 0L; private set
    private var scale = 1_000_000L; private var ticks = 0.0
    private var seg = 0L; private var segEnd = 0L; private var first = -1L
    private val cues = ArrayList<LongArray>()  // time, track, cluster
    val picture: Track? get() = tracks.firstOrNull { it.video && !it.locked }
    /** True when the file carries its own index. */
    val indexed get() = cues.isNotEmpty()

    init {
        val e = el(0, f.size); require(e != null && e.id == EBML) { "Not a Matroska file" }; each(e) { if (it.id == 0x4282L) docType = text(it) }
        var p = e.end; while (true) { val s = el(p, f.size) ?: throw IllegalArgumentException("Not a Matroska file"); if (s.id == SEGMENT) { seg = s.data; segEnd = minOf(s.end, f.size); break }; p = s.end }
        val seek = ArrayList<Pair<Long, Long>>(); val seen = HashSet<Long>(); p = seg
        while (p < segEnd) { val c = el(p, segEnd) ?: break; if (c.id == CLUSTER) { first = p; break }; seen += c.id; top(c, seek); if (c.open) break; p = c.end }
        // Whatever comes after the pictures is found through the table of contents, if that is right.
        var i = 0; while (i < seek.size) { val (id, at) = seek[i++]; if (id == CLUSTER || !seen.add(id)) continue; val c = el(seg + at, segEnd) ?: continue; if (c.id == id) top(c, seek) }
        cues.sortBy { it[0] }; durationNs = (ticks * scale).toLong()
    }
    private fun top(c: El, seek: MutableList<Pair<Long, Long>>) { when (c.id) {
        SEEKHEAD -> each(c) { s -> if (s.id == 0x4DBBL) { var id = 0L; var at = -1L; each(s) { if (it.id == 0x53ABL) id = uint(it) else if (it.id == 0x53ACL) at = uint(it) }; if (at >= 0) seek += id to at } }
        INFO -> each(c) { if (it.id == 0x2AD7B1L) scale = uint(it).coerceAtLeast(1) else if (it.id == 0x4489L) ticks = real(it) }
        TRACKS -> each(c) { if (it.id == 0xAEL) track(it)?.let { t -> tracks += t } }
        CUES -> each(c) { q -> if (q.id == 0xBBL) { var t = 0L; each(q) { if (it.id == 0xB3L) t = uint(it) else if (it.id == 0xB7L) { var n = 0L; var at = -1L; each(it) { x -> if (x.id == 0xF7L) n = uint(x) else if (x.id == 0xF1L) at = uint(x) }; if (at >= 0) cues += longArrayOf(t * scale, n, seg + at) } } } }
    } }
    private fun track(e: El): Track? {
        var num = 0L; var type = 0; var codec = ""; var priv = ByteArray(0); var dur = 0L; var alpha = false; var w = 0; var h = 0; var rate = 0.0; var ch = 1; var delay = 0L; var head = ByteArray(0); var zip = false; var locked = false
        each(e) { when (it.id) {
            0xD7L -> num = uint(it); 0x83L -> type = uint(it).toInt(); 0x86L -> codec = text(it); 0x63A2L -> priv = f.get(it.data, (it.end - it.data).toInt()); 0x23E383L -> dur = uint(it); 0x56AAL -> delay = uint(it)
            0xE0L -> each(it) { v -> when (v.id) { 0xB0L -> w = uint(v).toInt(); 0xBAL -> h = uint(v).toInt(); 0x53C0L -> alpha = uint(v) == 1L } }
            0xE1L -> each(it) { a -> when (a.id) { 0xB5L -> rate = real(a); 0x9FL -> ch = uint(a).toInt() } }
            0x6D80L -> each(it) { x -> var kind = 0L; var algo = 0L; var set = ByteArray(0); each(x) { y -> if (y.id == 0x5033L) kind = uint(y) else if (y.id == 0x5034L) each(y) { z -> if (z.id == 0x4254L) algo = uint(z) else if (z.id == 0x4255L) set = f.get(z.data, (z.end - z.data).toInt()) } }; if (kind == 0L && algo == 3L) head = set + head else if (kind == 0L && algo == 0L) zip = true else locked = true }
        } }
        return if (num > 0) Track(num, type, codec, priv, dur, alpha, w, h, rate, ch, delay, head, zip, locked) else null
    }

    private fun el(p: Long, limit: Long): El? {
        val a = f.at(p); if (a <= 0) return null; val n = Integer.numberOfLeadingZeros(a) - 23; if (n > 4) return null; var id = 0L; for (i in 0 until n) { val c = f.at(p + i); if (c < 0) return null; id = id shl 8 or c.toLong() }
        val b = f.at(p + n); if (b <= 0) return null; val m = Integer.numberOfLeadingZeros(b) - 23; var v = (b and (0xFF shr m)).toLong(); var ones = v == (0xFF shr m).toLong(); for (i in 1 until m) { val c = f.at(p + n + i); if (c < 0) return null; v = v shl 8 or c.toLong(); ones = ones && c == 255 }
        val d = p + n + m; return El(id, d, if (ones) limit else d + v, ones)
    }
    private inline fun each(e: El, use: (El) -> Unit) { var p = e.data; while (p < e.end) { val c = el(p, e.end) ?: break; if (c.end > e.end) break; use(c); p = c.end } }
    private fun uint(e: El) = f.uint(e.data, (e.end - e.data).toInt().coerceIn(0, 8))
    private fun real(e: El) = if (e.end - e.data == 4L) Float.fromBits(uint(e).toInt()).toDouble() else Double.fromBits(uint(e))
    private fun text(e: El) = f.text(e.data, (e.end - e.data).toInt().coerceIn(0, 4096)).trimEnd('\u0000')

    /** Steps through the frames of one track, or of all when [track] is 0, from the cluster at [from] on. */
    inner class Walk(from: Long, private val track: Long = 0) {
        private var p = from; private var end = -1L; private var open = false; private var cluster = 0L; private var time = 0L; private val ready = ArrayDeque<Frame>()
        fun peek(): Frame? { while (ready.isEmpty()) if (!step()) return null; return ready.first() }
        fun next(): Frame? = peek()?.also { ready.removeFirst() }
        /** Skips everything stored before file position [pos]. */
        fun until(pos: Long): Walk { while ((peek() ?: return this).pos < pos) ready.removeFirst(); return this }
        private fun step(): Boolean {
            if (end >= 0 && p >= end) end = -1; if (p >= segEnd) return false
            val e = el(p, segEnd) ?: return resync()
            if (end < 0 || open && e.id in TOP) {  // a cluster of unknown size lasts until something that cannot be inside it
                end = -1; if (e.id == CLUSTER) { cluster = p; end = e.end; open = e.open; time = 0; p = e.data; return true }
                if (e.open || e.id !in TOP && e.id != VOID && e.id != CRC) return resync(); p = e.end; return true
            }
            if (e.end > f.size) return false  // cut off in the middle of a frame
            when (e.id) { 0xE7L -> time = uint(e); 0xA3L -> block(e, true, null); 0xA0L -> group(e) }; p = e.end; return true
        }
        /** Damaged stretch: look for the next cluster. */
        private fun resync(): Boolean { end = -1; var q = p + 1; while (q < segEnd - 4) { if (f.at(q) == 0x1F && f.uint(q, 4) == CLUSTER) { p = q; return true }; q++ }; p = segEnd; return false }
        private fun group(g: El) {
            var b: El? = null; var key = true; var add: El? = null; var trim = 0L
            each(g) { when (it.id) { 0xA1L -> b = it; 0xFBL -> key = false; 0x75A2L -> { val n = (it.end - it.data).toInt(); trim = if (n in 1..8) uint(it) shl 64 - 8 * n shr 64 - 8 * n else 0 }; 0x75A1L -> each(it) { m -> if (m.id == 0xA6L) { var id = 1L; var x: El? = null; each(m) { y -> if (y.id == 0xEEL) id = uint(y) else if (y.id == 0xA5L) x = y }; if (id == 1L) add = x } } } }
            b?.let { block(it, key, add, trim) }
        }
        private fun block(e: El, group: Boolean, add: El?, trim: Long = 0) {
            var q = e.data; val a = f.at(q); if (a <= 0) return; val n = Integer.numberOfLeadingZeros(a) - 23; val num = f.uint(q, n) and (1L shl 7 * n) - 1; q += n; if (track != 0L && num != track) return
            val rel = f.uint(q, 2).toInt().toShort(); val flags = f.at(q + 2); q += 3; val key = if (e.id == 0xA3L) flags and 0x80 != 0 else group; val t = (time + rel) * scale
            val lace = flags shr 1 and 3; if (lace == 0) { ready += Frame(num, t, key, q, (e.end - q).toInt(), add?.data ?: 0, add?.let { (it.end - it.data).toInt() } ?: 0, cluster, trim); return }
            // Several small frames share one block. All sizes but the last are written down, in one of three ways.
            val count = f.at(q++) + 1; if (count < 1) return; val z = LongArray(count); var sum = 0L
            when (lace) {
                1 -> for (i in 0 until count - 1) { var c: Int; do { c = f.at(q++); if (c < 0) return; z[i] += c.toLong() } while (c == 255); sum += z[i] }
                3 -> for (i in 0 until count - 1) { val c = f.at(q); if (c <= 0) return; val m = Integer.numberOfLeadingZeros(c) - 23; val v = f.uint(q, m) and (1L shl 7 * m) - 1; q += m; z[i] = if (i == 0) v else z[i - 1] + v - ((1L shl 7 * m - 1) - 1); sum += z[i] }
                else -> { z.fill((e.end - q) / count); sum = z[0] * (count - 1) }
            }
            z[count - 1] = e.end - q - sum; if (z.any { it < 0 }) return; val gap = tracks.find { it.num == num }?.frameNs ?: 0
            for (i in 0 until count) { ready += Frame(num, t + i * gap, key, q, z[i].toInt(), 0, 0, cluster, 0); q += z[i] }
        }
    }
    fun walk(track: Long = 0) = Walk(if (first >= 0) first else segEnd, track)

    /** Places to start reading, as time and cluster. Files without an index get one by hopping from cluster to cluster. */
    private val marks: List<LongArray> by lazy(LazyThreadSafetyMode.NONE) {
        val v = picture?.num ?: 0; val own = cues.filter { it[1] == v }.ifEmpty { cues }.map { longArrayOf(it[0], it[2]) }.distinctBy { it[1] }
        val good = own.isNotEmpty() && listOf(own.first(), own.last()).all { f.uint(it[1], 4) == CLUSTER }; if (first < 0) return@lazy emptyList()
        listOf(longArrayOf(0, first)) + (if (good) own else hop()).filter { it[1] != first }
    }
    private fun hop(): List<LongArray> {
        val l = ArrayList<LongArray>(); var p = first
        while (p < segEnd) {
            val c = el(p, segEnd) ?: break; if (c.id != CLUSTER) { if (c.open) break; p = c.end; continue }
            if (c.open) { val w = Walk(p); var last = -1L; while (true) { val x = w.next() ?: break; if (x.cluster != last) { last = x.cluster; l += longArrayOf(x.ns, last) } }; break }  // no sizes to hop by, so read through
            var t = 0L; var q = c.data; repeat(4) { val e = el(q, c.end); if (e != null && e.id == 0xE7L) t = uint(e); if (e != null) q = e.end }; l += longArrayOf(t * scale, p); p = c.end
        }
        return l
    }
    /** A reader standing on the last frame at or before [ns] that passes [key], or at the start of the file. */
    fun seek(track: Long, ns: Long, key: (Frame) -> Boolean = { it.key }): Walk {
        var i = marks.indexOfLast { it[0] <= ns }.coerceAtLeast(0); var stop = Long.MAX_VALUE
        while (i < marks.size) {
            val w = Walk(marks[i][1], track); var hit: Frame? = null; while (true) { val x = w.next() ?: break; if (x.ns > ns || x.cluster >= stop) break; if (key(x)) hit = x }
            if (hit != null) return Walk(hit.cluster, track).until(hit.pos); if (i == 0) break; stop = marks[i][1]; i--
        }
        return walk(track)
    }

    /** The frame's own bytes, with whatever the container squeezed out put back. */
    fun data(x: Frame): ByteArray {
        val t = tracks.find { it.num == x.track }; val b = f.get(x.pos, x.size); if (t == null) return b
        if (t.zip) { val z = Inflater(); z.setInput(b); val o = ByteArrayOutputStream(b.size * 3); val q = ByteArray(8192); while (!z.finished()) { val n = z.inflate(q); if (n == 0) break; o.write(q, 0, n) }; z.end(); return t.head + o.toByteArray() }
        return if (t.head.isEmpty()) b else t.head + b
    }
    /** The coded alpha picture that belongs to a frame. */
    fun alpha(x: Frame): ByteArray? = if (x.addSize > 0) f.get(x.addPos, x.addSize) else null
    fun alphaKey(kind: String, x: Frame) = x.addSize > 0 && Vpx.key(kind, x.addSize) { f.at(x.addPos + it) }
    /** "vp8", "vp9" or "av1" when the picture has a usable alpha channel, else empty. AlphaMode alone proves nothing: some tools set it and then drop the alpha. */
    fun alphaKind(): String { val t = picture ?: return ""; val k = KINDS[t.codec] ?: return ""; val w = walk(t.num); repeat(8) { if (alphaKey(k, w.next() ?: return "")) return k }; return "" }

    companion object {
        private const val EBML = 0x1A45DFA3L; private const val SEGMENT = 0x18538067L; private const val SEEKHEAD = 0x114D9B74L; private const val INFO = 0x1549A966L; private const val TRACKS = 0x1654AE6BL; private const val CUES = 0x1C53BB6BL; private const val CLUSTER = 0x1F43B675L; private const val VOID = 0xECL; private const val CRC = 0xBFL
        private val TOP = setOf(CLUSTER, CUES, SEEKHEAD, INFO, TRACKS, 0x1254C367L, 0x1941A469L, 0x1043A770L)  // the last three are tags, attachments, chapters
        val KINDS = mapOf("V_VP8" to "vp8", "V_VP9" to "vp9", "V_AV1" to "av1")
        fun looksLike(f: Bytes) = f.uint(0, 4) == EBML
    }
}

/** The few header bits of a coded VP8, VP9 or AV1 picture that matter here. */
object Vpx {
    /** True if decoding can start at this picture. [b] returns its bytes. */
    fun key(kind: String, n: Int, b: (Int) -> Int): Boolean = when (kind) {
        "vp8" -> n >= 10 && b(0) and 1 == 0 && b(3) == 0x9D && b(4) == 1 && b(5) == 0x2A
        "vp9" -> { var i = 0; fun bits(k: Int): Int { var v = 0; repeat(k) { v = v shl 1 or (b(i shr 3) shr 7 - (i and 7) and 1); i++ }; return v }
            if (n < 5 || bits(2) != 2) false else { val p = bits(1) or (bits(1) shl 1); if (p == 3) bits(1); if (bits(1) == 1 || bits(1) == 1) false else { bits(2); bits(24) == 0x498342 } } }
        "av1" -> { var p = 0; var hit = false; for (k in 0..3) { if (p >= n) break; val h = b(p++); val type = h shr 3 and 15; if (type == 1) { hit = true; break }; if (h and 4 != 0) p++; if (h and 2 == 0) break; var z = 0; var s = 0; while (p < n) { val c = b(p++); z = z or (c and 127 shl s); s += 7; if (c < 128 || s > 28) break }; p += z }; hit }
        else -> false
    }

    /** A one-byte VP9 picture that shows [last] once more, for the rare frame an encoder left out. Null if the last picture was not kept by the decoder. */
    fun repeat(last: ByteArray): ByteArray? {
        var at = 0; val c = last.lastOrNull()?.toInt()?.and(255) ?: return null
        if (c and 0xE0 == 0xC0) { val n = (c and 7) + 1; val m = (c shr 3 and 3) + 1; val x = last.size - 2 - n * m; if (x >= 0 && last[x].toInt() and 255 == c) for (k in 0 until n - 1) for (j in 0 until m) at += last[x + 1 + k * m + j].toInt() and 255 shl 8 * j }  // several pictures in one packet: the last one was shown
        var i = at * 8; fun bits(k: Int): Int { var v = 0; repeat(k) { v = v shl 1 or (last.getOrElse(i shr 3) { 0 }.toInt() shr 7 - (i and 7) and 1); i++ }; return v }
        if (bits(2) != 2) return null; val p = bits(1) or (bits(1) shl 1); if (p != 0) return null; if (bits(1) == 1) return byteArrayOf(last[at])
        val key = bits(1) == 0; val shown = bits(1) == 1; val tough = bits(1) == 1; if (key) return byteArrayOf(0x88.toByte()); if (!shown) return null; if (!tough) bits(2); val kept = bits(8)
        return if (kept == 0) null else byteArrayOf((0x88 or Integer.numberOfTrailingZeros(kept)).toByte())
    }
}
