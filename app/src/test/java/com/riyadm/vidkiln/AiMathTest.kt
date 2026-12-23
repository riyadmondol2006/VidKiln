package com.riyadm.vidkiln

import com.riyadm.vidkiln.engine.ai.*
import com.riyadm.vidkiln.export.Bake
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** The signal processing around the sound and picture networks, with simple stand-ins for the networks themselves. */
class AiMathTest {
    private val rnd = java.util.Random(7)
    private fun noise(n: Int, k: Float = 1f) = FloatArray(n) { (rnd.nextFloat() * 2 - 1) * k }

    @Test fun fftMatchesTheDefinitionAndComesBack() { for (n in listOf(480, 512, 560, 768, 4480)) {
        val a = noise(n); val b = noise(n); val re = a.copyOf(); val im = b.copyOf(); val f = Fft(n); f.run(re, im)
        for (k in listOf(0, 1, 7, n / 3, n / 2, n - 1)) { var x = 0.0; var y = 0.0; for (i in 0 until n) { val w = -2 * PI * (i.toLong() * k % n) / n; x += a[i] * cos(w) - b[i] * sin(w); y += a[i] * sin(w) + b[i] * cos(w) }; assertEquals("$n re $k", x.toFloat(), re[k], 2e-3f); assertEquals("$n im $k", y.toFloat(), im[k], 2e-3f) }
        f.run(re, im, true); for (i in 0 until n) { assertEquals(a[i], re[i], 2e-6f); assertEquals(b[i], im[i], 2e-6f) } } }

    private fun resampled(up: Int, down: Int, x: FloatArray): FloatArray { val o = ArrayList<Float>(); val r = Resample(up, down) { b, n -> for (i in 0 until n) o += b[i] }; var i = 0; while (i < x.size) { val n = minOf(1 + rnd.nextInt(3000), x.size - i); r.push(x.copyOfRange(i, i + n), n); i += n }; r.end(); return o.toFloatArray() }
    @Test fun resamplingKeepsTonesInPlace() {
        fun tone(rate: Int, n: Int, hz: Double) = FloatArray(n) { sin(2 * PI * hz * it / rate).toFloat() }
        val d = resampled(1, 3, tone(48000, 30001, 1000.0)); assertEquals(10001, d.size); val dw = tone(16000, 10001, 1000.0); for (i in 100 until 9900) assertEquals("at $i", dw[i], d[i], 2e-3f)
        val u = resampled(2, 1, tone(24000, 12000, 3000.0)); assertEquals(24000, u.size); val uw = tone(48000, 24000, 3000.0); for (i in 100 until 23900) assertEquals("at $i", uw[i], u[i], 2e-3f)
        val hush = resampled(1, 3, tone(48000, 30000, 11000.0)); assertTrue("folded tone ${hush.drop(200).dropLast(200).maxOf { abs(it) }}", hush.drop(200).dropLast(200).all { abs(it) < 2e-3f }) }

    @Test fun windowsHandEveryFrameOutOnceWithItsNeighbours() { for (total in listOf(1, 9, 10, 11, 25, 97)) {
        val buf = IntArray(10); val got = ArrayList<Int>(); val w = Windows(10, 4, 2, { f, c -> System.arraycopy(buf, f, buf, 0, c) }) { n, a, b -> for (i in a until b) { got += buf[i]; if (got.size > 4) assertTrue(i >= 4); if (n == 10 && got.size < total - 2) assertTrue(i < 10) } }
        for (t in 0 until total) { w.room(); buf[w.fill] = t; w.next() }; w.end(); assertEquals((0 until total).toList(), got) } }

    private fun split(x: FloatArray, mask: (Int) -> Float): Pair<FloatArray, FloatArray> { val a = ArrayList<Float>(); val b = ArrayList<Float>(); val s = VocalSplitter({ _, m -> for (i in m.indices) m[i] = mask(i / 2 % VocalNet.BINS) }) { v, m, n -> for (i in 0 until n * 2) { a += v[i]; b += m[i] } }; var i = 0; while (i < x.size / 2) { val n = minOf(1 + rnd.nextInt(9000), x.size / 2 - i); s.push(x.copyOfRange(i * 2, (i + n) * 2), n); i += n }; s.end(); return a.toFloatArray() to b.toFloatArray() }
    @Test fun splittingAddsUpAndKeepsItsLength() { for (n in listOf(0, 1, 777, 1120, 48000 * 6 + 13)) {
        val x = noise(n * 2, .5f); val (v, m) = split(x) { 1f }; assertEquals(x.size, v.size); for (i in x.indices) { assertEquals("$n voice at $i", x[i], v[i], 2e-5f); assertEquals(0f, m[i], 2e-5f) }
        val (h, g) = split(x) { .25f }; for (i in x.indices) { assertEquals(x[i] * .25f, h[i], 2e-5f); assertEquals(x[i], h[i] + g[i], 1e-6f) } } }
    @Test fun splittingHitsTheRightFrequencies() {
        // A tone at 1 kHz in the left channel and one at 3 kHz in the right; the stand-in calls everything below 2 kHz voice.
        val x = FloatArray(48000 * 2 * 2) { val t = it / 2 / 48000.0; if (it % 2 == 0) (.4 * sin(2 * PI * 1000 * t)).toFloat() else (.4 * sin(2 * PI * 3000 * t)).toFloat() }; val (v, m) = split(x) { if (it < 2000 / (48000.0 / VocalSplitter.N)) 1f else 0f }
        for (i in 20000 until x.size - 20000) if (i % 2 == 0) { assertEquals(x[i], v[i], 2e-3f); assertEquals(0f, m[i], 2e-3f) } else { assertEquals(0f, v[i], 2e-3f); assertEquals(x[i], m[i], 2e-3f) } }

    @Test fun melodyFeaturesMatchTheReference() {
        // Expected numbers come from the published feature code for the same signal.
        val x = FloatArray(16000) { (.3 * sin(2 * PI * 150 * it / 16000.0) + .1 * sin(2 * PI * 457 * it / 16000.0)).toFloat() }; var s = FloatArray(0); var d = FloatArray(0); var runs = 0
        val l = VoiceListener { a, b, o -> s = a.copyOf(); d = b.copyOf(); runs++; o.fill(0f); for (t in 0 until VoiceNet.T) { o[t * 448 + 140] = .5f; o[t * 448 + 141] = .3f } }; l.push(x, x.size); l.end(); assertEquals(1, runs); assertEquals(100, l.track.n); assertEquals(140, l.track.note[50])
        val f = 10 * 192; assertEquals(1.02922f, s[f + 3], 1e-3f); assertEquals(1.88915f, s[f + 5], 1e-3f); assertEquals(1.44868f, s[f + 16], 1e-3f); assertEquals(-1f, s[f + 69], 1e-3f); assertEquals(0f, s[f + 133], 1e-3f)
        val g = 10 * 256; assertEquals(.02543f, d[g], 1e-3f); assertEquals(.639f, d[g + 50], 1e-3f); assertEquals(.03574f, d[g + 106], 1e-3f); assertEquals(.60595f, d[g + 255], 1e-3f)
        l.track.centre(205f); assertEquals(205f, l.track.hz(50), 1.5f) }

    @Test fun vocoderSpeaksAtTheRequestedPitch() {
        val l = VoiceListener { _, _, o -> o.fill(0f); for (t in 0 until VoiceNet.T) o[t * 448 + 192] = 1f }; val x = noise(16000 * 8, .2f); l.push(x, x.size); l.end(); assertEquals(220f, l.track.hz(3), .1f)  // note 192 is two octaves above 55 Hz
        val out = ArrayList<Float>(); val frames = ArrayList<Int>()
        val s = VoiceSpeaker(l.track, FloatArray(512) { 1f }, { _, o -> o.fill(.1f) }, { _, n, _, ir, ap, pf -> frames += n.count { it > 0 }; ir.fill(0f); ap.fill(0f); pf.fill(0f) }, { b, n -> for (i in 0 until n) out += b[i] }); s.push(x, x.size); s.end()
        assertEquals(800 * 240, out.size); val at = out.indices.filter { it in 2000..190000 && out[it] > .45f && out[it] >= out[it - 1] && out[it] > out[it + 1] }; val gap = (at.last() - at.first()).toDouble() / (at.size - 1); assertEquals(24000 / 220.0, gap, .05); assertTrue("pitch is steady", at.zipWithNext().all { (a, b) -> b - a in 109..110 }); assertTrue(frames.size >= 2) }

    /** Looks 12 pixels far in every direction, like the largest network allowed. */
    private fun fake(w: Int, h: Int): (ByteArray, ByteArray) -> Unit = { i, o -> for (y in 0 until h) for (x in 0 until w) for (c in 0..3) { var s = 0; for (d in listOf(-12, -5, 0, 7, 12)) { s += i[(y + d).coerceIn(0, h - 1) * w + x] * (d + c); s += i[y * w + (x + d).coerceIn(0, w - 1)] * (3 - d) }; o[(y * w + x) * 4 + c] = (s shr 3).toByte() } }
    @Test fun tilesLeaveNoSeams() { for ((w, h) in listOf(97 to 61, 64 to 64, 1 to 5, 130 to 40)) {
        val px = ByteArray(w * h).also { rnd.nextBytes(it) }; fun run(limit: Int): ByteArray { val t = Tiles(w, h, limit = limit); val r = ByteArray(w * h * 4); t.run(px, r, fake(t.tw, t.th)); return r }
        val whole = run(9999); for (limit in listOf(64, 33, 20)) assertArrayEquals("$w x $h in $limit", whole, run(limit)) } }

    @Test fun enlargingKeepsFlatAreasAndClearEdges() {
        val w = 9; val h = 7; fun up(px: IntArray, res: ByteArray = ByteArray(w * h * 4)): IntArray { val o = IntArray(w * h * 4); Upscale.rows(px, w, h, res, 1 / 255f, 0) { y, l -> l.copyInto(o, y * w * 2) }; return o }
        assertTrue(up(IntArray(w * h) { 0xFF336699.toInt() }).all { it == 0xFF336699.toInt() }); val r = ByteArray(w * h * 4).also { it[(3 * w + 4) * 4 + 2] = 10 }; val o = up(IntArray(w * h) { 0xFF336699.toInt() }, r); assertEquals(0xFF3D70A3.toInt(), o[7 * w * 2 + 8]); assertEquals(1, o.count { it != 0xFF336699.toInt() })
        val cut = up(IntArray(w * h) { if (it % w < 4) 0xFFFF0000.toInt() else 0x0000FF00 }); assertTrue("hidden green shows", cut.all { it shr 8 and 255 == 0 }); assertTrue(cut.any { it == 0 } && cut.any { it == 0xFFFF0000.toInt() }) }
    /** After an upscale the clip's file starts where the clip did, so everything kept by source time has to move along. */
    @Test fun cutoutsAndCameraPathsFollowATrim() {
        val f = File.createTempFile("vkt", ".vkm"); val g = File.createTempFile("vkt", ".vkm"); try {
            val w = MatteFile.Writer(f, 8, 4); for (i in 0..9) w.add(i * 100_000L, ByteArray(32) { (i * 20 + it).toByte() }); w.finish(); MatteFile.later(f, g, 250_000); val a = MatteFile(f); val b = MatteFile(g)
            for (t in listOf(250_000L, 299_999L, 300_000L, 555_000L, 2_000_000L)) { assertEquals(a.index(t), b.index(t - 250_000)); assertArrayEquals("$t", a.read(a.index(t)), b.read(b.index(t - 250_000))) }; a.close(); b.close()
            val s = StabPath(LongArray(60) { it * 33_333L }, Array(60) { floatArrayOf(sin(it * .3f) * .02f, cos(it * .2f) * .01f, 0f, 0f) }); s.later(500_000).save(f); val q = StabPath.load(f); for (t in listOf(500_000L, 510_000L, 1_234_567L)) assertArrayEquals(s.at(t, .6f), q.at(t - 500_000, .6f), 1e-6f)
        } finally { f.delete(); g.delete() } }
    @Test fun wavFilesArePaddedToTheFrame() { val f = File.createTempFile("vkt", ".wav"); try { val w = Bake.Wav(f); w.add(floatArrayOf(.5f, -.5f, 2f, -2f), 2); w.pad(1); assertEquals(2L, w.n); w.pad(9001); assertEquals(9001L, w.n); w.done(); assertEquals(44 + 9001 * 4L, f.length()); val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN); assertEquals(9001 * 4, b.getInt(40)); assertEquals(16383, b.getShort(44).toInt()); assertEquals(-32767, b.getShort(50).toInt()); assertEquals(0, b.getShort(52).toInt()) } finally { f.delete() } }
    @Test fun halfFloatsAreReadRight() { assertEquals(1f, VoiceNet.half(0x3C00), 0f); assertEquals(-2.5f, VoiceNet.half(0xC100), 0f); assertEquals(5.9604645e-8f, VoiceNet.half(1), 0f); assertEquals(0f, VoiceNet.half(0), 0f); assertEquals(.333252f, VoiceNet.half(0x3555), 1e-6f) }
}
