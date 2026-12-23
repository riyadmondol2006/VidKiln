package com.riyadm.vidkiln

import com.riyadm.vidkiln.engine.gl.Hdr
import com.riyadm.vidkiln.engine.gl.HdrMath
import com.riyadm.vidkiln.engine.media.Mp4Hdr
import com.riyadm.vidkiln.export.ExportService
import com.riyadm.vidkiln.export.ExportSpec
import com.riyadm.vidkiln.model.Item
import com.riyadm.vidkiln.model.Kind
import com.riyadm.vidkiln.model.Project
import com.riyadm.vidkiln.model.Src
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.util.Random
import kotlin.math.abs

/** The colour maths against published numbers, without a phone. */
class HdrMathTest {
    private fun grey(v: Float) = floatArrayOf(v, v, v)
    private fun near(what: String, want: Float, got: Float, by: Float) = assertTrue("$what: $got, expected $want", abs(want - got) <= by)

    @Test fun pqMatchesSt2084() { for ((nits, e) in listOf(0f to 0f, .1f to .0623f, 1f to .1499f, 100f to .5081f, 203f to .5807f, 1000f to .7518f, 4000f to .9026f, 10000f to 1f)) { near("PQ of $nits", e, HdrMath.pq(nits), .0002f); if (nits > 0) near("back to $nits", nits, HdrMath.unpq(HdrMath.pq(nits)), nits * .001f) } }
    /** BT.2100: half signal at a twelfth of the light. BT.2408: white at 75% HLG and 58% PQ is 203 nits, an 18% grey card at 38% of either is 26. */
    @Test fun hlgMatchesBt2100() {
        near("a twelfth", .5f, HdrMath.hlg(1f / 12), 1e-5f); near("full light", 1f, HdrMath.hlg(1f), 1e-5f); near("nothing", 0f, HdrMath.hlg(0f), 0f); for (i in 0..100) near("round trip $i", i / 100f, HdrMath.hlg(HdrMath.unhlg(i / 100f)), 1e-4f)
        near("white", 203f, HdrMath.nits(grey(.75f), 1)[0], 1f); near("grey card", 26f, HdrMath.nits(grey(.38f), 1)[0], 1f); near("peak", 1000f, HdrMath.nits(grey(1f), 1)[0], 1f); near("grey card in PQ", 26f, HdrMath.nits(grey(.38f), 2)[0], 1f)
    }
    @Test fun sdrWhiteLandsAtReferenceWhite() { near("HLG", .75f, HdrMath.code(grey(1f), 1)[1], .002f); near("PQ", .5807f, HdrMath.code(grey(1f), 2)[1], .001f); assertEquals(721f, HdrMath.yuv(HdrMath.code(grey(1f), 1))[0], 1.5f); assertEquals(573f, HdrMath.yuv(HdrMath.code(grey(1f), 2))[0], 1.5f) }
    @Test fun workingSignalAndBack() { val r = Random(1); for (tone in 1..2) repeat(2000) { val c = FloatArray(3) { r.nextFloat() * if (tone == 2) .75f else 1f }; val b = HdrMath.code(HdrMath.work(c, tone), tone, 1000f); val x = HdrMath.nits(c, tone); val y = HdrMath.nits(b, tone); for (i in 0..2) near("tone $tone ${c.toList()}", x[i], y[i], x.max() * .002f + .01f) } }

    @Test fun rollOffBendsWithoutCornersOrCuts() { for ((from, to) in listOf(1000f to 203f, 4000f to 203f, 10000f to 203f, 4000f to 1000f)) {
        var last = -1f; var i = 0f; while (i <= 1f) { val n = HdrMath.unpq(HdrMath.pq(from) * i); val o = HdrMath.roll(n, from, to); assertTrue("$from to $to falls at $n: $o after $last", o >= last - 1e-3f); assertTrue("never brighter: $n gives $o", o <= n * 1.001f + .01f); assertTrue(o <= to * 1.001f); last = o; i += 1 / 512f }
        near("top of $from", to, HdrMath.roll(from, from, to), to * .002f); near("beyond the top", to, HdrMath.roll(from * 2, from, to), to * .002f); near("dark parts stay", 10f, HdrMath.roll(10f, from, to), .05f); val a = HdrMath.roll(from * .5f, from, to); assertTrue("half of $from keeps detail: $a of $to", a < to * .999f) }
        assertEquals("nothing to do", 700f, HdrMath.roll(700f, 1000f, 1000f), 0f) }
    @Test fun sdrConversionKeepsHueAndOrder() {
        var last = -1f; for (i in 0..200) { val v = HdrMath.sdr(grey(i / 200f), 1)[0]; assertTrue("grey $i: $v after $last", v >= last); last = v }; near("peak is white", 1f, last, .002f); val white = HdrMath.sdr(grey(.75f), 1)[0]; assertTrue("HLG white is bright but not clipped: $white", white in .85f..0.95f); near("middle grey stays", HdrMath.enc(26f / 203), HdrMath.sdr(grey(.38f), 1)[0], .01f)
        val r = Random(2); repeat(2000) { val c = FloatArray(3) { r.nextFloat() }; val w = HdrMath.work(c, 1); if (w.min() < 0) return@repeat; val s = HdrMath.sdr(c, 1); val a = w.map { HdrMath.dec(it) }; val b = s.map { HdrMath.dec(it) }; val k = b.max() / a.max(); for (i in 0..2) near("${c.toList()} keeps its colour", a[i] * k, b[i], .004f); assertTrue(k <= 1.001f) }
        repeat(2000) { val s = HdrMath.sdr(FloatArray(3) { r.nextFloat() }, 1); assertTrue("in range ${s.toList()}", s.all { it in 0f..1f && it.isFinite() }) }
        // The same orange, brighter and brighter: it never turns yellow or white.
        val hue = (1..20).map { e -> val s = HdrMath.sdr(FloatArray(3) { i -> HdrMath.pq(floatArrayOf(50f, 25f, 6f)[i] * e) }, 2).map { HdrMath.dec(it) }; (s[1] / s[0]) to (s[2] / s[0]) }; assertTrue("$hue", hue.all { abs(it.first - hue[0].first) < .01f && abs(it.second - hue[0].second) < .01f })
    }

    @Test fun p010Packing() {
        assertEquals(64 shl 6, HdrMath.p010(HdrMath.yuv(grey(0f))[0])); assertEquals(940 shl 6, HdrMath.p010(HdrMath.yuv(grey(1f))[0])); for (g in listOf(0f, .3f, 1f)) { val y = HdrMath.yuv(grey(g)); assertEquals(512 shl 6, HdrMath.p010(y[1])); assertEquals(512 shl 6, HdrMath.p010(y[2])) }
        near("blue Cb", 960f, HdrMath.yuv(floatArrayOf(0f, 0f, 1f))[1], .1f); near("red Cr", 960f, HdrMath.yuv(floatArrayOf(1f, 0f, 0f))[2], .1f); near("yellow Cb", 64f, HdrMath.yuv(floatArrayOf(1f, 1f, 0f))[1], .1f); assertEquals("low bits stay empty", 0, HdrMath.p010(333.4f) and 63); assertEquals(1019 shl 6, HdrMath.p010(5000f)); assertEquals(4 shl 6, HdrMath.p010(-9f))
    }
    @Test fun staticInfoLayout() { val b = HdrMath.info(1000f, .005f, 812f, 143f); assertEquals(25, b.size); fun u(i: Int) = (b[i].toInt() and 255) or (b[i + 1].toInt() and 255 shl 8)
        assertEquals(listOf(0, 34000, 16000, 13250, 34500, 7500, 3000, 15635, 16450, 1000, 50, 812, 143), listOf(b[0].toInt()) + (0..11).map { u(1 + it * 2) }); assertEquals(812f, HdrMath.peak(b)); assertEquals(1000f, HdrMath.peak(HdrMath.measured(b, 0f, 0f))); assertNull(HdrMath.peak(null)); assertEquals(640 to 90, HdrMath.light(HdrMath.measured(b, 640f, 90f)))
        assertTrue(HdrMath.whole(b)); val bare = HdrMath.measured(ByteArray(25), 800f, 90f); assertEquals("a file that states nothing but its light levels", 800f, HdrMath.peak(bare)); assertFalse(HdrMath.whole(bare)) }

    private fun asset(n: String) = File("src/androidTest/assets/$n")
    private fun read(f: File) = FileInputStream(f).use { Mp4Hdr.read(it.channel) }
    @Test fun masteringBoxes() {
        assertArrayEquals(HdrMath.info(1000f, .005f, 1000f, 290f), read(asset("pq.mp4"))); assertNull(read(asset("hlg.mp4"))); assertNull(read(asset("beat.ogg"))); val f = File.createTempFile("hdr", ".mp4"); try {
            val a = asset("hlg.mp4").readBytes(); f.writeBytes(a); val i = HdrMath.info(600f, .01f, 555f, 77f); assertTrue(Mp4Hdr.write(f, i)); assertArrayEquals("new boxes", i, read(f)); assertEquals(a.size + 44L, f.length()); val j = HdrMath.measured(i, 444f, 66f); assertTrue(Mp4Hdr.write(f, j)); assertArrayEquals("over the old ones", j, read(f)); assertEquals(a.size + 44L, f.length())
            // With the index first and nothing spare behind it, sample positions would move, so the file must stay as it is.
            fun box(t: String, b: ByteArray) = java.nio.ByteBuffer.allocate(8 + b.size).putInt(8 + b.size).put(t.toByteArray()).put(b).array()
            var at = 0; var moov = 0; while (at < a.size) { val n = java.nio.ByteBuffer.wrap(a).getInt(at); if (String(a, at + 4, 4) == "moov") moov = at; at += n }
            val m = a.copyOfRange(moov, a.size); val stuck = m + box("mdat", ByteArray(99)); f.writeBytes(stuck); assertFalse(Mp4Hdr.write(f, i)); assertArrayEquals(stuck, f.readBytes()); val roomy = m + box("free", ByteArray(100)) + box("mdat", ByteArray(99) { 7 }); f.writeBytes(roomy); assertTrue(Mp4Hdr.write(f, i)); assertArrayEquals(i, read(f)); assertEquals(roomy.size.toLong(), f.length()); assertArrayEquals("media stays put", roomy.takeLast(107).toByteArray(), f.readBytes().takeLast(107).toByteArray())
        } finally { f.delete() } }

    @Test fun oldExportJobsStillDecode() { val s = Json { ignoreUnknownKeys = true }.decodeFromString(ExportSpec.serializer(), """{"format":"mp4","codec":"hevc","short":1440,"fps":60,"mbps":20.0}"""); assertEquals("", s.hdr); assertEquals(1440, s.short); assertEquals("pq", Json.decodeFromString(ExportSpec.serializer(), Json.encodeToString(ExportSpec.serializer(), s.copy(hdr = Hdr.PQ))).hdr); assertEquals(ExportSpec.suggest(1920, 1080, 30, "hevc") * 1.25f, ExportSpec.suggest(1920, 1080, 30, "hevc", true), .01f) }
    @Test fun hevcLevelFitsTheVideo() { assertEquals(0x400, Hdr.level(1920, 1080, 30, 10f, Int.MAX_VALUE)); assertEquals(0x1000, Hdr.level(1080, 1920, 60, 15f, Int.MAX_VALUE)); assertEquals(0x40000, Hdr.level(3840, 2160, 60, 56f, Int.MAX_VALUE)); assertNull("more than the encoder has", Hdr.level(3840, 2160, 60, 56f, 0x10000)) }
    /** An encoder that says how high it goes gets a level in any case: before Codec 2 Android refuses a profile without one. 4K at 60 frames and the bitrate the app suggests is more than level 5.1 allows. */
    @Test fun everyBitrateHasALevel() { val mbps = ExportSpec.suggest(3840, 2160, 60, "hevc", true); assertTrue(mbps > 40); assertNull(Hdr.level(3840, 2160, 60, mbps, 0x20000)); assertEquals("level 5.1, main tier", 0x10000, Hdr.top(0x20000)); assertEquals(0x10000, Hdr.top(0x10000)); assertEquals(0x1000000, Hdr.top(Int.MAX_VALUE)); assertNull(Hdr.top(0)) }
    @Test fun saferSettingsAndWhatPeopleAreTold() {
        fun chain(s: ExportSpec) = generateSequence(s) { ExportService.fallback(it) }.toList()
        val v = Item(kind = Kind.VIDEO, src = Src("a", video = true, hdr = true)); val p = Project(main = listOf(v)); val q = Project(main = listOf(v.copy(src = Src("b", video = true))))
        val a = ExportSpec(codec = "hevc", short = 2160, fps = 60, hdr = Hdr.HLG); val l = chain(a); assertEquals(listOf("hlg true", "hlg false", " true", " false"), l.take(4).map { "${it.hdr} ${it.fine}" }); assertTrue(l.size < 12); l.last().let { assertEquals("avc 30 720", "${it.codec} ${it.fps} ${it.short}") }
        assertNull("still HDR", ExportService.remark(p, a, l[1])); assertTrue(ExportService.remark(p, a, l[2])!!.let { "standard range" in it && "2160p, 60 fps, HEVC)" in it })
        val c = ExportSpec("copy", "hevc", hdr = Hdr.HLG); val k = chain(c); assertEquals("mp4 hlg", "${k[1].format} ${k[1].hdr}"); assertTrue(ExportService.remark(p, c, k[1])!!.let { "HEVC HDR" in it && "standard range" !in it }); val lost = k.first { it.format == "mp4" && it.hdr.isEmpty() }; assertTrue("the copy promised to keep HDR", "standard range" in ExportService.remark(p, c, lost)!!)
        val d = ExportSpec("copy"); assertTrue("no 10-bit encoder at all", "standard range" in ExportService.remark(p, d, ExportService.fallback(d)!!)!!); assertFalse("standard range" in ExportService.remark(q, d, ExportService.fallback(d)!!)!!)
        val w = chain(ExportSpec("webm", short = 1440)); assertEquals(listOf("1440 true", "1440 false", "1080 false", "720 false"), w.map { "${it.short} ${it.fine}" }); assertTrue(w.all { it.format == "webm" }); assertTrue(ExportService.remark(q, w[0], w[2])!!.contains("1080p, 30 fps, WebM")); assertNull(ExportService.fallback(ExportSpec("gif")))
    }
    @Test fun findsHdrInProjects() { val v = Item(kind = Kind.VIDEO, src = Src("a", video = true, hdr = true)); val s = Item(kind = Kind.VIDEO, src = Src("b", video = true)); assertFalse(Hdr.inProject(Project(main = listOf(s)))); assertTrue(Hdr.inProject(Project(main = listOf(s), layers = listOf(v)))); assertFalse(Hdr.inProject(Project(main = listOf(s, v.copy(hidden = true))))); assertTrue(Hdr.inProject(Project(main = listOf(Item(kind = Kind.GROUP, group = Project(main = listOf(v))))))) }
}
