package com.riyadm.vidkiln

import com.riyadm.vidkiln.engine.media.*
import com.riyadm.vidkiln.export.*
import com.riyadm.vidkiln.model.Src
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32

/** The container code without a phone: against files made by other tools, hand-built odd ones, and FFmpeg where it is installed. */
class WebmTest {
    private val assets = File("src/androidTest/assets"); private fun open(f: File) = Bytes(RandomAccessFile(f, "r").channel)
    private fun temp(n: String, b: ByteArray? = null) = File.createTempFile("vkln", n).apply { deleteOnExit(); if (b != null) writeBytes(b) }
    private fun crc(b: ByteArray) = "%08x".format(CRC32().also { it.update(b) }.value)
    private fun all(w: Webm, track: Long = 0): List<Webm.Frame> { val k = w.walk(track); return generateSequence { k.next() }.toList() }

    /** The numbers come from ffprobe -show_packets -show_data_hash crc32. */
    @Test fun readsWhatOthersWrite() {
        val w = Webm(open(File(assets, "alpha.webm"))); val v = w.picture!!; val a = w.tracks.first { it.audio }; assertEquals("vp9", w.alphaKind()); assertEquals("webm", w.docType); assertEquals(3_008_000_000, w.durationNs); assertTrue(w.indexed)
        assertEquals("V_VP9 160 96 true", "${v.codec} ${v.w} ${v.h} ${v.alphaMode}"); assertEquals("A_OPUS 48000.0 2 6500000 19", "${a.codec} ${a.rate} ${a.ch} ${a.delayNs} ${a.priv.size}")
        val p = all(w, v.num); val s = all(w, a.num); assertEquals(90, p.size); assertEquals(151, s.size); assertEquals(241, all(w).size); p.forEachIndexed { i, x -> assertEquals(Math.round(i * 1000 / 30.0) * 1000, x.us); assertTrue(x.addSize > 0); assertEquals(i % 15 == 0, x.key) }
        assertEquals(listOf("cc15f64e", "fb1fa21f", "37c34037", "a71185a4"), listOf(0, 1, 15, 89).map { crc(w.data(p[it])) }); assertEquals(listOf("d3fdb8f1", "a17647c2", "391a9c31"), listOf(0, 1, 89).map { crc(w.data(s[it])) }); assertEquals(listOf(74, 27, 75, 36), listOf(0, 1, 15, 89).map { p[it].size })
        val e = Webm(open(File(assets, "alpha8.webm"))); assertEquals("vp8", e.alphaKind()); assertEquals(30, all(e).size); assertEquals("vp9", Alpha.kind(open(File(assets, "alpha.webm")))); assertEquals("", Alpha.kind(open(File(assets, "c.mp4")))); assertEquals("", Alpha.kind(open(File(assets, "pic.png"))))
    }

    @Test fun everySeekLandsOnTheKeyBefore() {
        val whole = File(assets, "alpha.webm").readBytes(); val cut = temp(".webm", whole.copyOf(whole.size - 400))  // without its end the file has no index any more
        for (f in listOf(File(assets, "alpha.webm"), File(assets, "alpha8.webm"), cut)) { val w = Webm(open(f)); val t = w.picture!!.num; val k = w.alphaKind(); val l = all(w, t); if (f == cut) { assertFalse(w.indexed); assertTrue(l.size in 80..90) }
            for (i in l.indices.shuffled(java.util.Random(4))) { val want = l.subList(0, i + 1).last { w.alphaKey(k, it) }; val q = w.seek(t, l[i].ns + 9) { w.alphaKey(k, it) }; assertEquals("${f.name} $i", want.pos, q.next()!!.pos); if (want !== l.last()) assertEquals(l[l.indexOf(want) + 1].pos, q.next()!!.pos) } }
    }

    // ---- files put together by hand ----
    private fun id(v: Long) = ByteArray(if (v > 0xFFFFFF) 4 else if (v > 0xFFFF) 3 else if (v > 0xFF) 2 else 1).also { b -> for (i in b.indices) b[i] = (v shr 8 * (b.size - 1 - i)).toByte() }
    private fun el(i: Long, vararg p: ByteArray): ByteArray { val d = p.fold(ByteArray(0)) { a, b -> a + b }; return id(i) + byteArrayOf((0x40 or (d.size shr 8)).toByte(), d.size.toByte()) + d }
    private fun endless(i: Long, vararg p: ByteArray) = id(i) + byteArrayOf(0x01, -1, -1, -1, -1, -1, -1, -1) + p.fold(ByteArray(0)) { a, b -> a + b }
    private fun n(i: Long, v: Int) = el(i, byteArrayOf((v shr 8).toByte(), v.toByte()))
    private val key9 = byteArrayOf(0x82.toByte(), 0x49, 0x83.toByte(), 0x42, 0, 7); private val inter9 = byteArrayOf(0x86.toByte(), 1, 2, 3, 4)
    private fun file(vararg clusters: ByteArray) = temp(".mkv", el(0x1A45DFA3, el(0x4282, "matroska".toByteArray())) + endless(0x18538067, el(0xEC, ByteArray(5)), el(0x1549A966, el(0x2AD7B1, byteArrayOf(0x0F, 0x42, 0x40))),
        el(0x1654AE6B, el(0xAE, n(0xD7, 1), n(0x83, 1), el(0x86, "V_VP9".toByteArray()), el(0xE0, n(0xB0, 64), n(0xBA, 32))), el(0xAE, n(0xD7, 2), n(0x83, 2), el(0x86, "A_OPUS".toByteArray()), el(0x23E383, byteArrayOf(0x01, 0x31, 0x2D, 0)), el(0x6D80, el(0x6240, el(0x5034, n(0x4254, 3), el(0x4255, byteArrayOf(9, 8))))))), *clusters))

    @Test fun endlessClustersLacesAndStrippedHeaders() {
        fun group(t: Int, d: ByteArray, add: ByteArray, key: Boolean) = el(0xA0, el(0xEC, ByteArray(3)), el(0x75A1, el(0xA6, n(0xEE, 4), el(0xA5, byteArrayOf(1))), el(0xA6, el(0xA5, add), n(0xEE, 1))), el(0xA1, byteArrayOf(0x81.toByte(), 0, t.toByte(), 0) + d), *(if (key) emptyArray() else arrayOf(el(0xFB, byteArrayOf(-1)))))
        fun laced(kind: Int, head: ByteArray, d: Int) = el(0xA3, byteArrayOf(0x82.toByte(), 0, 5, (0x80 or (kind shl 1)).toByte()) + head + ByteArray(d) { it.toByte() })
        val f = file(endless(0x1F43B675, n(0xE7, 100), group(0, byteArrayOf(5), key9, true), laced(1, byteArrayOf(2, -1, 1, 3), 256 + 3 + 40)), endless(0x1F43B675, n(0xE7, 1000), group(0, byteArrayOf(6), inter9, false), laced(3, byteArrayOf(2, 0x40, 10, 0xC1.toByte()), 10 + 12 + 7), laced(2, byteArrayOf(2), 30)), endless(0x1F43B675, n(0xE7, 2000), group(0, byteArrayOf(7), key9, true)))
        val w = Webm(open(f)); assertEquals("vp9", w.alphaKind()); val v = all(w, 1); assertEquals(listOf(100_000L, 1_000_000L, 2_000_000L), v.map { it.us }); assertEquals(listOf(true, false, true), v.map { it.key }); assertArrayEquals(inter9, w.alpha(v[1])); assertEquals(3, v.map { it.cluster }.distinct().size)
        val s = all(w, 2); assertEquals(listOf(256, 3, 40, 10, 12, 7, 10, 10, 10), s.map { it.size }); assertEquals(listOf(105_000L, 125_000L, 145_000L), s.take(3).map { it.us }); assertArrayEquals(byteArrayOf(9, 8, 0, 1, 2), w.data(s[1]).let { it.copyOf(2) + byteArrayOf(0, 1, 2) }); assertEquals(12, w.data(s[3]).size)
        assertEquals(100_000L, w.seek(1, 1_500_000_000) { w.alphaKey("vp9", it) }.next()!!.us); assertEquals(2_000_000L, w.seek(1, 2_000_000_000) { w.alphaKey("vp9", it) }.next()!!.us)
    }

    @Test fun damageDoesNotCrash() {
        val b = File(assets, "alpha.webm").readBytes(); val r = java.util.Random(7)
        repeat(60) { k -> val d = b.copyOf(); if (k % 3 == 0) d.fill(0, 9000, 9000 + r.nextInt(6000)) else repeat(1 + k) { d[600 + r.nextInt(d.size - 600)] = r.nextInt().toByte() }; val w = Webm(open(temp(".webm", if (k % 5 == 0) d.copyOf(1000 + r.nextInt(d.size - 1000)) else d))); val l = all(w); assertTrue(l.size <= 2000); if (k % 3 == 0 && k % 5 != 0) assertTrue("nothing after the gap: ${l.size}", l.last().us > 2_000_000); w.seek(1, 2_000_000_000).next() }
        for (n in listOf(0, 3, 20, 100)) assertEquals("", runCatching { Alpha.kind(open(temp(".x", b.copyOf(n)))) }.getOrDefault(""))
    }

    /** A sound block that promises several frames and then ends, at the very end of the file. */
    @Test fun laceWithoutACount() { for (kind in 1..3) { val w = Webm(open(file(endless(0x1F43B675, n(0xE7, 100), el(0xA3, byteArrayOf(0x81.toByte(), 0, 0, 0x80.toByte(), 1, 2)), el(0xA3, byteArrayOf(0x82.toByte(), 0, 5, (0x80 or (kind shl 1)).toByte())))))); assertEquals(1, all(w).size) } }
    /** A small file whose boxes claim 60 MB may not cost 60 MB: phones give an app little more than that. */
    @Test fun liesAboutSizesCostNoMemory() {
        fun big(i: Long, z: Int, vararg p: ByteArray) = id(i) + byteArrayOf((0x10 or (z shr 24)).toByte(), (z shr 16).toByte(), (z shr 8).toByte(), z.toByte()) + p.fold(ByteArray(0)) { a, b -> a + b }
        val f = temp(".webm", el(0x1A45DFA3, el(0x4282, "webm".toByteArray())) + endless(0x18538067, big(0x1654AE6B, 62_000_000, big(0xAE, 61_000_000, n(0xD7, 1), big(0x63A2, 60_000_000, ByteArray(200))))))
        val m = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null); val count = Class.forName("com.sun.management.ThreadMXBean").getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType); @Suppress("DEPRECATION") fun used() = count.invoke(m, Thread.currentThread().id) as Long
        val b = open(f); val was = used(); assertEquals("", runCatching { Alpha.kind(b) }.getOrDefault("")); val took = used() - was; assertTrue("$took bytes", took < 4_000_000)
    }

    // ---- writing ----
    /** Copies a file through the muxer, sound from its own thread and late, as in a real export. */
    private fun copy(from: File, sound: Boolean = true): File {
        val w = Webm(open(from)); val k = w.alphaKind(); val out = temp(".webm"); val v = w.picture!!; val a = if (sound) w.tracks.firstOrNull { it.audio } else null; val m = WebmMuxer(out, v.codec, v.w, v.h, 30, true, a != null); val p = all(w, v.num); val s = if (a != null) all(w, a.num) else emptyList(); val sd = s.map { w.data(it) }
        val t = Thread { Thread.sleep(20); if (a != null) { m.track(WebmMuxer.Sound(a.codec, a.priv, 48000, a.ch, a.delayNs, 80_000_000)); var at = 0L; s.forEachIndexed { i, x -> m.sound(at * 1_000_000 / 48000, sd[i], x.trimNs); at += SoundPackets.opus(sd[i]) } }; m.endSound() }.apply { start() }
        val r = Webm(open(from)); p.forEachIndexed { i, x -> m.picture(Math.round(i * 1e6 / 30), x.key && r.alphaKey(k, x), r.data(x), r.alpha(x)) }; m.endPictures(); t.join(); m.finish(p.size * 1_000_000L / 30); assertEquals(p.size, m.count); return out
    }
    @Test fun whatIsWrittenReadsBackTheSame() { for (n in listOf("alpha.webm", "alpha8.webm")) {
        val a = Webm(open(File(assets, n))); val b = Webm(open(copy(File(assets, n)))); assertEquals(a.alphaKind(), b.alphaKind()); assertTrue(b.indexed); assertTrue(b.picture!!.alphaMode); assertEquals("webm", b.docType); val v = all(a, 1); val w = all(b, 1); assertEquals(v.size, w.size); assertEquals(v.size * 1_000_000_000L / 30, b.durationNs, 1_000_000L)
        for (i in v.indices) { assertArrayEquals(a.data(v[i]), b.data(w[i])); assertArrayEquals(a.alpha(v[i]), b.alpha(w[i])); assertEquals(v[i].us, w[i].us); assertEquals(v[i].key, w[i].key) }
        if (a.tracks.size > 1) { val s = all(a, 2); val t = all(b, 2); assertEquals(s.map { crc(a.data(it)) }, t.map { crc(b.data(it)) }); assertEquals(s.last().trimNs, t.last().trimNs); assertEquals(6_500_000L, b.tracks[1].delayNs) }
        val o = all(b); assertTrue("out of order", (1 until o.size).all { o[it].ns >= o[it - 1].ns }); for (i in w.indices) assertEquals(w.subList(0, i + 1).last { it.key }.pos, b.seek(1, w[i].ns).next()!!.pos) } }
    private fun assertEquals(a: Long, b: Long, slack: Long) = assertTrue("$a and $b", Math.abs(a - b) <= slack)

    @Test fun longPausesKeepTimesInRange() { val f = temp(".webm"); val m = WebmMuxer(f, "V_VP9", 16, 16, 1, true, false); val t = listOf(0L, 4_000_000L, 40_000_000L, 41_000_000L, 3_600_000_000L); t.forEachIndexed { i, x -> m.picture(x, i == 0, if (i == 0) key9 else inter9, if (i == 0) key9 else inter9) }; m.endPictures(); m.finish(3_601_000_000); val w = Webm(open(f)); assertEquals(t, all(w).map { it.us }); assertEquals(3_601_000_000_000, w.durationNs) }

    /** Decodes with FFmpeg's own readers and compares every sample. Skipped where FFmpeg is not installed. */
    @Test fun ffmpegSeesTheSamePictures() {
        fun run(vararg a: String): String? = runCatching { val p = ProcessBuilder(*a).redirectError(ProcessBuilder.Redirect.to(File("/dev/null"))).start(); val s = p.inputStream.bufferedReader().readText(); if (p.waitFor() == 0) s else null }.getOrNull()
        assumeTrue(run("ffmpeg", "-hide_banner", "-decoders")?.contains("libvpx-vp9") == true)
        for ((n, d) in listOf("alpha.webm" to "libvpx-vp9", "alpha8.webm" to "libvpx")) { val o = copy(File(assets, n)); fun look(f: File) = run("ffmpeg", "-v", "error", "-c:v", d, "-i", f.path, "-map", "0:v", "-pix_fmt", "yuva420p", "-f", "framemd5", "-")!!.lines().filter { it.isNotEmpty() && it[0] != '#' }.map { it.substringAfterLast(',') }
            val a = look(File(assets, n)); assertTrue(a.size >= 30); assertEquals(a, look(o)); if (n == "alpha.webm") { fun hear(f: File) = run("ffmpeg", "-v", "error", "-i", f.path, "-map", "0:a", "-f", "md5", "-")
                assertEquals(hear(File(assets, n)), hear(o)) } }
    }

    // ---- small parts ----
    @Test fun repeatPictures() { assertArrayEquals(byteArrayOf(0x88.toByte()), Vpx.repeat(key9)); val w = Webm(open(File(assets, "alpha.webm"))); for (x in all(w, 1)) { val r = Vpx.repeat(w.data(x))!!; assertEquals(1, r.size); assertEquals(0x88, r[0].toInt() and 0xF8); assertNotNull(Vpx.repeat(w.alpha(x)!!)) }; assertNull(Vpx.repeat(ByteArray(0))); assertNull(Vpx.repeat(byteArrayOf(1, 2, 3))) }
    @Test fun soundSetups() {
        assertEquals(listOf(960, 960, 1920, 2880, 120, 480), listOf(byteArrayOf(0xFC.toByte()), byteArrayOf(0x08), byteArrayOf(0xFD.toByte()), byteArrayOf(0xFF.toByte(), 3), byteArrayOf(0x80.toByte()), byteArrayOf(0x00)).map { SoundPackets.opus(it) })
        fun le(v: Long) = ByteArray(8) { (v shr 8 * it).toByte() }
        val head = "OpusHead".toByteArray() + byteArrayOf(1, 2, 0, 0, 0x80.toByte(), 0xBB.toByte(), 0, 0, 0, 0, 0); val joined = "AOPUSHDR".toByteArray() + le(19) + head + "AOPUSDLY".toByteArray() + le(8) + le(6_500_000) + "AOPUSPRL".toByteArray() + le(8) + le(80_000_000)
        for (s in listOf(SoundPackets.opusSetup(joined, null, null, 2), SoundPackets.opusSetup(head, le(6_500_000), le(80_000_000), 2))) { assertEquals(6_500_000L, s.delayNs); assertEquals(80_000_000L, s.rollNs); assertEquals(19, s.priv.size); assertEquals(312, s.priv[10] + 256 * s.priv[11] and 0xFFFF) }; assertEquals(312 * 1_000_000_000L / 48000, SoundPackets.opusSetup(null, null, null, 2).delayNs)
        fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }  // five frames of silence from FFmpeg
        val h = SoundPackets.flacSetup(48000, 2); assertEquals(42, h.size); val b = h + hex("fff82a1800b100000000000061bafff82a1801b6000000000000f6cffff82a1802bf000000000000cf55fff82a1803b80000000000005820fff86a18045f4b0000000000005f28"); assertEquals(42, SoundPackets.flacHead(b)); val l = SoundPackets.flac(b, 42); assertEquals(listOf(576, 576, 576, 576, 96), l.map { it[2] }); assertEquals(listOf(14, 14, 14, 14, 15), l.map { it[1] }); assertEquals(b.size, l.last()[0] + l.last()[1])
    }

    @Test fun hevcAlphaBecomesAnOrdinaryStream() {
        val f = open(File(assets, "alphah.mp4")); assertEquals("hevc", Alpha.kind(f)); val i = Hevc.alpha(Mp4.video(f)!!)!!; assertEquals(1, i.layer); val setup = Hevc.units(i.setup); assertEquals(listOf(32, 33, 34), setup.map { i.setup[it[0]].toInt() shr 1 and 63 })
        val raw = File(assets, "alphah.mp4").readBytes(); var p = String(raw, Charsets.ISO_8859_1).indexOf("mdat"); val end = p - 4 + f.uint(p - 4L, 4).toInt(); p += 4; val o = ByteArrayOutputStream(); while (p < end) { val n = f.uint(p.toLong(), 4).toInt(); o.write(byteArrayOf(0, 0, 0, 1)); o.write(raw, p + 4, n); p += 4 + n }; val s = o.toByteArray()
        val note = Hevc.noteIn(s, s.size)!!; assertEquals(listOf(1f, 0f, 1f), note.toList()); val a = Hevc.pick(s, s.size, i, true); val u = Hevc.units(a); assertEquals(30, u.count { a[it[0]].toInt() shr 1 and 63 < 32 }); for (x in u) { assertEquals(0, a[x[0]].toInt() and 1); assertEquals(0, a[x[0] + 1].toInt() and 0xF8) }; assertTrue(u.size > 30); val left = java.nio.ByteBuffer.wrap(s.copyOf()); val n = Hevc.base(left, s.size); val c = left.array().copyOf(n); assertTrue(n < s.size); assertEquals(30, Hevc.units(c).count { c[it[0]].toInt() shr 1 and 63 < 32 }); assertEquals(n, Hevc.base(left, n)); assertEquals(0, Hevc.pick(s, s.size, Hevc.Info(5, i.setup, false, 0f, 1f), true).size)
        assertNull(Mp4.video(open(File(assets, "c.mp4")))?.let { Hevc.alpha(it) }); assertNull(Hevc.info(listOf(i.setup.copyOfRange(setup[0][0], setup[0][1]), i.setup.copyOfRange(setup[1][0], setup[1][1]))))
    }

    @Test fun formatsWithoutADecoderAreNamed() {
        fun box(n: String, vararg p: ByteArray): ByteArray { val d = p.fold(ByteArray(0)) { a, b -> a + b }; val z = d.size + 8; return byteArrayOf(0, 0, (z shr 8).toByte(), z.toByte()) + n.toByteArray() + d }
        fun mov(codec: String, depth: Int) = open(temp(".mov", box("ftyp", "qt  ".toByteArray(), ByteArray(4)) + box("moov", box("trak", box("mdia", box("hdlr", ByteArray(8), "soun".toByteArray()))), box("trak", box("mdia", box("hdlr", ByteArray(8), "vide".toByteArray()), box("minf", box("stbl", box("stsd", ByteArray(8), box(codec, ByteArray(74), byteArrayOf(0, depth.toByte(), -1, -1))))))))))
        assertTrue(Alpha.refusal(mov("ap4h", 32))!!.let { "ProRes 4444" in it && "transparency" in it }); assertTrue(Alpha.refusal(mov("rle ", 32))!!.contains("QuickTime Animation")); assertFalse(Alpha.refusal(mov("apcn", 24))!!.contains("transparency")); assertNull(Alpha.refusal(mov("avc1", 24))); for (n in listOf("alpha.webm", "c.mp4", "pic.png")) assertNull(Alpha.refusal(open(File(assets, n))))
    }

    @Test fun matteSides() {
        val n = 160; fun rgb(r: Int, g: Int, b: Int) = -0x1000000 or (r shl 16) or (g shl 8) or b
        fun make(f: (Int, Int) -> Int) = IntArray(n * n) { f(it % n, it / n) }
        fun disc(x: Int, y: Int) = (x - 40) * (x - 40) + (y - 80) * (y - 80) < 900
        val colour = { x: Int, y: Int -> if (disc(x, y)) rgb(200, 90 + y / 4, 40) else rgb(0, 0, 0) }; val matte = { x: Int, y: Int -> if (disc(x, y)) rgb(255, 255, 255) else rgb(0, 0, 0) }
        assertEquals("right", Alpha.guess(make { x, y -> if (x < 80) colour(x, y) else matte(x - 80, y) }, n, n)); assertEquals("left", Alpha.guess(make { x, y -> if (x >= 80) colour(x - 80, y) else matte(x, y) }, n, n)); assertEquals("below", Alpha.guess(make { x, y -> if (y < 80) colour(x / 2, y * 2) else matte(x / 2, (y - 80) * 2) }, n, n)); assertEquals("above", Alpha.guess(make { x, y -> if (y >= 80) colour(x / 2, (y - 80) * 2) else matte(x / 2, y * 2) }, n, n))
        assertEquals("a photo", "", Alpha.guess(make { x, y -> rgb(x + 40, y + 30, 90) }, n, n)); assertEquals("black bars", "", Alpha.guess(make { x, y -> if (x < 40 || x > 120) rgb(0, 0, 0) else rgb(x, y, 200) }, n, n)); assertEquals("text on paper", "", Alpha.guess(make { x, y -> if (x / 5 % 2 == 0 && y / 7 % 2 == 0) rgb(0, 0, 0) else rgb(250, 250, 250) }, n, n)); assertEquals("black", "", Alpha.guess(IntArray(n * n) { -0x1000000 }, n, n))
        val s = Src("/x", w = 3840, h = 1080, video = true); val r = Alpha.set(s, "right"); assertEquals(1920 to 1080, r.w to r.h); assertEquals(1920 to 1080, Alpha.set(r, "left-pre").let { it.w to it.h }); assertEquals(3840 to 540, Alpha.set(r, "below").let { it.w to it.h }); assertEquals(s, Alpha.set(r, "")); val t = Src("/y", w = 1080, h = 3840, rot = 90, video = true); assertEquals(1920, Alpha.set(t, "right").dw); assertEquals(1080, Alpha.set(t, "right").dh); assertTrue(Alpha.packed("left-pre")); assertFalse(Alpha.packed("vp9"))
    }
}
