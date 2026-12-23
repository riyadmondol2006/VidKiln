package com.riyadm.vidkiln

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Gainmap
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.opengl.GLES30
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.riyadm.vidkiln.engine.*
import com.riyadm.vidkiln.engine.gl.*
import com.riyadm.vidkiln.engine.media.*
import com.riyadm.vidkiln.export.*
import com.riyadm.vidkiln.model.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.abs

/**
 * HDR on a real device or emulator. The clips are 320 x 180, 10 bit: eight grey bars over four BT.2020 colours, at the signals below. hlg.mp4 and pq.mp4 are AV1, which Android decodes in software;
 * hlg265.mp4 is HEVC Main 10 and dolby.mp4 the same with a Dolby Vision 8.4 record, which need a phone. What a device cannot do is skipped with a message.
 */
@RunWith(AndroidJUnit4::class)
class HdrTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext; private val dir = File(ctx.cacheDir, "hdr").apply { mkdirs() }
    private var egl: Egl? = null; private var rd: Renderer? = null; private val r: Renderer get() = rd!!
    @Before fun up() { Gl.debug = true; egl = Egl().also { it.current() }; rd = Renderer(ctx, false, 4) }
    @After fun down() { rd?.release(); egl?.release() }
    private fun file(n: String) = File(dir, n).also { f -> InstrumentationRegistry.getInstrumentation().context.assets.open(n).use { i -> f.outputStream().use { i.copyTo(it) } } }
    private fun clip(s: Src) = Item(id = s.name, kind = if (s.video) Kind.VIDEO else Kind.IMAGE, src = s, dur = if (s.dur > 0) s.dur else SEC)
    private fun clip(n: String): Item { val s = Probe.src(ctx, file(n).path); assumeTrue("This Android version cannot read $n", s != null); return clip(s!!) }
    private fun only(i: Item, w: Int = 320, h: Int = 180) = Project(w = w, h = h, main = listOf(i)).laidOut()
    private fun white() = Item(kind = Kind.COLOR, fill = "#FFFFFF", dur = SEC)

    private val hlg = floatArrayOf(0f, .1f, .25f, .5f, .65f, .75f, .9f, 1f); private val pq = FloatArray(8) { HdrMath.pq(floatArrayOf(0f, 5f, 50f, 100f, 203f, 400f, 600f, 1000f)[it]) }
    private val colours = listOf(floatArrayOf(.75f, .2f, .1f), floatArrayOf(.2f, .7f, .2f), floatArrayOf(.1f, .2f, .75f), floatArrayOf(.7f, .55f, .2f))
    private fun grey(v: Float) = floatArrayOf(v, v, v)
    /** The working signal at a point of an HDR frame. */
    private class Frame(val w: Int, val h: Int, val px: FloatArray) { fun at(x: Float, y: Float): FloatArray { val i = ((y * h).toInt().coerceIn(0, h - 1) * w + (x * w).toInt().coerceIn(0, w - 1)) * 4; return px.copyOfRange(i, i + 3) }; fun bar(i: Int) = at((i + .5f) / 8, .33f); fun patch(i: Int) = at((i + .5f) / 4, .85f) }
    private fun hdr(p: Project, t: Long, w: Int = 320, h: Int = 180): Frame { egl!!.current(); r.hdr = true; assumeTrue("This GPU cannot draw half-float pictures", r.hdr); val f = r.render(p, t, w, h, true); Gl.check("hdr"); val o = Frame(w, h, Gl.readF(f)); r.pool.put(f); r.hdr = false; assertTrue("not a number", o.px.all { it.isFinite() }); return o }
    private fun sdr(p: Project, t: Long, w: Int = 320, h: Int = 180): Bitmap { egl!!.current(); r.hdr = false; val f = r.render(p, t, w, h, true); Gl.check("sdr"); val b = Player.grab(w, h) { Gl.read(f, it) }; r.pool.put(f); return b }
    /** Runs [f] unless this device has no decoder for the clip. */
    private fun <T> decoded(n: String, f: () -> T): T = try { assumeTrue("The emulator reads 10-bit video frames as if they were 8-bit, so $n needs a real phone", Build.HARDWARE !in setOf("ranchu", "goldfish")); f() } catch (e: IllegalStateException) { Log.w("VidKilnHdr", "$n", e); assumeTrue("This device cannot decode $n: ${e.message}", false); throw e }
    private fun near(what: String, want: FloatArray, got: FloatArray, by: Float) = assertTrue("$what: ${got.toList()}, expected ${want.toList()}", want.indices.all { abs(want[it] - got[it]) <= by })
    private fun levels(n: String, f: Frame, tone: Int, by: Float) {
        val g = if (tone == 1) hlg else pq; for (i in 0..7) near("$n bar $i", grey(g[i]), HdrMath.code(f.bar(i), tone), by); val got = (0..3).map { HdrMath.code(f.patch(it), tone).toList() }; Log.i("VidKilnHdr", "$n colours $got")
        // Without raw YUV access the driver converts the colours, and some, above all emulators, use the matrix of ordinary video.
        if (Build.VERSION.SDK_INT >= 29 && "GL_EXT_YUV_target" in GLES30.glGetString(GLES30.GL_EXTENSIONS).orEmpty()) for (i in 0..3) near("$n colour $i", FloatArray(3) { colours[i][it] * if (tone == 2) .8f else 1f }, got[i].toFloatArray(), by * 1.5f)
    }

    @Test fun filesTellWhatTheyAre() {
        for (n in listOf("hlg.mp4", "pq.mp4", "hlg265.mp4", "dolby.mp4")) { val s = Probe.src(ctx, file(n).path); if (s == null) Log.w("VidKilnHdr", "$n is not readable here") else if (Build.VERSION.SDK_INT >= 29) assertTrue(n, s.hdr) }
        assumeTrue("Android tells HDR video apart from version 10 on", Build.VERSION.SDK_INT >= 29); assertFalse(Probe.src(ctx, file("a.mp4").path)!!.hdr); assertFalse(Probe.src(ctx, file("pic.png").path)!!.hdr); assertTrue(Hdr.inProject(only(clip("hlg265.mp4")))); assertFalse(Hdr.inProject(only(clip("a.mp4")))); assertEquals(1000f, HdrMath.peak(Mp4Hdr.read(ctx, file("pq.mp4").path)))
        val ex = MediaExtractor(); ex.open(ctx, file("dolby.mp4").path); val f = ex.getTrackFormat(ex.track("video/")); if (f.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION) { assertEquals(8 to 4, f.dolby()); assertEquals(1, f.tone()) }; ex.release()
    }
    @Test fun hlgLevels() = decoded("hlg.mp4") { levels("hlg", hdr(only(clip("hlg.mp4")), SEC / 2), 1, .02f) }
    @Test fun pqLevels() = decoded("pq.mp4") { levels("pq", hdr(only(clip("pq.mp4")), SEC / 2), 2, .02f) }
    @Test fun hevcLevels() = decoded("hlg265.mp4") { levels("hevc", hdr(only(clip("hlg265.mp4")), SEC / 2), 1, .02f) }
    @Test fun dolbyBaseLayerLevels() = decoded("dolby.mp4") { levels("dolby", hdr(only(clip("dolby.mp4")), SEC / 2), 1, .02f) }

    @Test fun hdrFootageInAnSdrProject() { for ((n, tone, g) in listOf(Triple("hlg.mp4", 1, hlg), Triple("pq.mp4", 2, pq))) decoded(n) { val b = sdr(only(clip(n)), SEC / 2); val got = (0..7).map { Color.green(b.getPixel(20 + it * 40, 60)) }; val want = g.map { (HdrMath.sdr(grey(it), tone)[1] * 255).toInt() }; Log.i("VidKilnHdr", "$n in SDR $got, formula $want")
        for (i in 0..7) assertTrue("$n bar $i: $got, expected $want", abs(got[i] - want[i]) <= 6); assertTrue("highlights stay apart: $got", got.zipWithNext().all { (a, c) -> c > a }); assertTrue("white is white", got[7] >= 250) } }

    /** SDR white in an HDR picture is 203 nits: 75% HLG, 58% PQ, and exactly that in the bytes an encoder gets. */
    @Test fun sdrWhiteIsNotBlinding() {
        val p = Project(w = 64, h = 64, main = listOf(white()), layers = listOf(Item(kind = Kind.TEXT, dur = SEC, text = TextStyle("HHH", size = .5f)))); near("white", grey(1f), hdr(p, 0, 64, 64).at(.5f, .5f), .004f)
        r.hdr = true; val f = r.render(p, 0, 64, 64, true); for ((tone, code) in listOf(1 to 721, 2 to 573)) { val o = r.p010(f, tone, false); val b = ByteBuffer.allocateDirect(o.w * o.h * 4).order(ByteOrder.nativeOrder()); Gl.read(o, b); r.pool.put(o); val s = b.asShortBuffer(); fun at(i: Int) = (s.get(i).toInt() and 0xFFFF) shr 6
assertTrue("luma ${at(64 * 32 + 32)}, expected $code", abs(at(64 * 32 + 32) - code) <= 2); assertTrue("no colour", abs(at(64 * 64 + 64 * 8 + 10) - 512) <= 1 && abs(at(64 * 64 + 64 * 8 + 11) - 512) <= 1) }
        val m = r.meter(f); val l = Gl.readF(m); assertEquals(203f, l[0], 3f); assertEquals(203f, l[1], 3f); r.pool.put(m); r.pool.put(f)
    }
    /** An SDR project must look the same whether it is drawn for SDR or HDR. */
    @Test fun sdrContentLooksTheSameInHdr() {
        val a = clip("a.mp4"); val text = Item(kind = Kind.TEXT, dur = 2 * SEC, text = TextStyle("Same", size = .2f, outline = 0xFF000000.toInt(), glow = 0xFFFF0000.toInt(), shadow = 0xFF000000.toInt())); val base = Project(w = 320, h = 180, main = listOf(a.copy(fit = "fill")))
        val cases = linkedMapOf("plain" to base, "text" to base.copy(layers = listOf(text)), "graded" to base.update(a.id) { it.copy(lut = "cin1", props = mapOf("a.exp" to .3f, "a.con" to .4f, "a.sat" to .5f, "cv.m.2" to .3f, "h.0.s" to .5f, "a.vig" to .4f)) }, "sticker" to base.copy(layers = listOf(Item(kind = Kind.STICKER, sticker = "sun", dur = SEC, blend = "screen", props = mapOf("s.a" to .6f)))),
            "photo" to only(clip("pic.png")), "group" to base.copy(layers = listOf(Item(kind = Kind.GROUP, dur = SEC, group = Project(w = 320, h = 180, main = listOf(white().copy(fill = "#406080"))), props = mapOf("scale" to .5f), blend = "overlay"))), "transition" to Project(w = 320, h = 180, main = listOf(a.copy(dur = SEC, trans = Trans("flashw", 500_000)), white().copy(fill = "#D08040"))).laidOut())
        for ((n, p) in cases) for (t in if (n == "transition") listOf(700_000L, 900_000L) else listOf(400_000L)) { val x = sdr(p, t); val y = hdr(p, t); var worst = 0f; var sum = 0f; for (j in 0 until 180 step 3) for (i in 0 until 320 step 3) { val c = x.getPixel(i, j); val q = (j * 320 + i) * 4; for ((k, v) in listOf(Color.red(c), Color.green(c), Color.blue(c)).withIndex()) { val d = abs(v - y.px[q + k] * 255); if (d > worst) worst = d; sum += d } }
            Log.i("VidKilnHdr", "$n worst $worst mean ${sum / (60 * 107 * 3)}"); assertTrue("$n differs by $worst", worst < 9 && sum / (60 * 107 * 3) < 1) }
    }
    /** Every shader once more, now in its HDR form and with real highlights where the clip can be decoded. */
    @Test fun everyShaderWorksInHdr() {
        val bad = ArrayList<String>(); val v = runCatching { clip("hlg.mp4").also { hdr(only(it), 0) } }.getOrNull() ?: clip("a.mp4"); val base = only(v.copy(dur = SEC)); fun run(n: String, p: Project, t: Long = 300_000) = try { hdr(p, t, 96, 54) } catch (e: ShaderError) { bad += "$n: ${e.message}"; null }
        for (d in Effects.all) run(d.id, base.copy(layers = listOf(Item(kind = Kind.EFFECT, dur = SEC, fx = listOf(Fx(d.id)))))); for (d in Effects.backgrounds) run(d.id, only(white().copy(fill = d.id))); for ((m, _) in Shaders.blendModes) run(m, base.copy(layers = listOf(white().copy(fill = "#8060C0", blend = m, props = mapOf("scale" to .6f)))))
        for (d in Transitions.all) run(d.id, Project(w = 96, h = 54, main = listOf(v.copy(dur = SEC, trans = Trans(d.id, 400_000)), v.copy(id = "2", dur = SEC))).laidOut(), 800_000); for (q in Params.adjust + Params.hsl + Params.curves + Params.wheels) run(q.id, base.update(v.id) { it.copy(props = mapOf(q.id to q.max * .5f)) }); for (l in Looks.all) run(l.id, base.update(v.id) { it.copy(lut = l.id) }); run("key", base.update(v.id) { it.copy(keyColor = 0xFF19B24B.toInt()) }); run("sharp", base.update(v.id) { it.copy(props = mapOf("sr" to 1f, "a.cla" to .5f)) })
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }
    @Test fun highlightsSurviveGrading() = decoded("hlg.mp4") { val v = clip("hlg.mp4"); for ((n, i) in listOf("plain" to v, "look" to v.copy(lut = "cin1"), "curve" to v.copy(props = mapOf("cv.m.2" to .3f)), "hue" to v.copy(props = mapOf("h.0.s" to .4f)), "contrast" to v.copy(props = mapOf("a.con" to .5f)))) { val f = hdr(only(i), SEC / 2); val y = (0..7).map { f.bar(it)[1] }; assertTrue("$n: $y", y[7] > 1.6f && y.drop(5).zipWithNext().all { (a, b) -> b > a + .05f }) }
        val f = hdr(only(v).copy(layers = listOf(white().copy(fill = "#404040", blend = "add"))), SEC / 2); assertTrue("added light stops at white and leaves highlights: ${f.bar(7).toList()}", f.bar(7)[1] > 1.9f) }

    /** The platform can write Ultra HDR photos itself from Android 14 on, so the test makes its own: a grey picture whose right half is four times as bright in HDR. */
    private fun ultra(): Src {
        assumeTrue("Ultra HDR needs Android 14", Build.VERSION.SDK_INT >= 34); val b = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 200, 200)) }; val m = Bitmap.createBitmap(80, 45, Bitmap.Config.ARGB_8888).apply { for (y in 0 until 45) for (x in 0 until 80) setPixel(x, y, if (x < 40) Color.BLACK else Color.WHITE) }
        b.gainmap = Gainmap(m).apply { setRatioMin(1f, 1f, 1f); setRatioMax(4f, 4f, 4f); setGamma(1f, 1f, 1f); displayRatioForFullHdr = 4f; minDisplayRatioForHdrTransition = 1f }; val f = File(dir, "ultra.jpg"); f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 97, it) }; return Probe.src(ctx, f.path)!! }
    @Test fun ultraHdrPhoto() { val s = ultra(); assertTrue("found", s.hdr)
        val h = hdr(only(clip(s)), 0); near("dark half", grey(200 / 255f), h.at(.2f, .5f), .02f); near("bright half", grey(HdrMath.enc(HdrMath.dec(200 / 255f) * 4)), h.at(.8f, .5f), .05f); val o = sdr(only(clip(s)), 0); assertTrue("ordinary in SDR", abs(Color.green(o.getPixel(250, 90)) - 200) <= 3) }

    /** Undoing "Replace media" finds the photo still loaded. It is as bright as before, although the item held an SDR clip in between. */
    @Test fun undoBringsHighlightsBack() { val s = clip(ultra()).copy(id = "x"); val v = clip("a.mp4").copy(id = "x"); val want = hdr(only(s), 0).at(.8f, .5f); assertTrue("${want.toList()}", want[1] > 1.2f); assertTrue(hdr(only(v), 0).px.max() <= 1.001f); near("bright half", want, hdr(only(s), 0).at(.8f, .5f), .01f) }

    // ---- export ----
    private fun tenBit(): String = Encoders.mimes.flatMap { (c, m) -> Encoders.list(c).map { i -> val k = i.getCapabilitiesForType(m); "${i.name}: P010 ${MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010 in k.colorFormats}, 10-bit surface ${0x7F00AAA2 in k.colorFormats}, profiles ${k.profileLevels.map { it.profile }.distinct()}" } }.joinToString("\n")
    private fun formats(p: Project): List<Hdr.Format> { Log.i("VidKilnHdr", "encoders\n${tenBit()}"); val l = Hdr.formats(p); Log.i("VidKilnHdr", "HDR formats $l, screen ${Hdr.screen(ctx)}"); assumeTrue("This device has no 10-bit encoder, so HDR export cannot be tested. Encoders:\n${tenBit()}", l.isNotEmpty()); return l }
    private fun export(p: Project, s: ExportSpec, n: String): File { val f = File(ctx.getExternalFilesDir(null), "$n.mp4"); val e = Exporter(ctx, p, s, f, {}); e.run(); assertEquals("lost frames", 0, e.lost); egl!!.current(); return f }
    private fun track(f: File): MediaFormat { val ex = MediaExtractor(); ex.open(ctx, f.path); return ex.getTrackFormat(ex.track("video/")).also { ex.release() } }

    @Test fun hdrExportsRoundTrip() { val v = clip("pq.mp4"); val p = only(v); val l = formats(p); decoded("pq.mp4") { hdr(p, 0) }
        for (o in l) for (fine in if (o.hw) listOf(true, false) else listOf(true)) { val n = "hdr_${o.id}_${o.codec}_$fine"; val f = export(p, ExportSpec(codec = o.codec, short = minOf(360, o.short), fps = 30, mbps = 6f, hdr = o.id, fine = fine), n); val t = track(f); val tone = Hdr.tone(o.id); Log.i("VidKilnHdr", "$n $t")
            assertEquals("$n standard", MediaFormat.COLOR_STANDARD_BT2020, t.int(MediaFormat.KEY_COLOR_STANDARD)); assertEquals("$n transfer", if (tone == 1) MediaFormat.COLOR_TRANSFER_HLG else MediaFormat.COLOR_TRANSFER_ST2084, t.int(MediaFormat.KEY_COLOR_TRANSFER)); assertEquals("$n range", MediaFormat.COLOR_RANGE_LIMITED, t.int(MediaFormat.KEY_COLOR_RANGE)); assertTrue(Probe.src(ctx, f.path)!!.hdr)
            if (tone == 2) { val i = Mp4Hdr.read(ctx, f.path); assertNotNull("$n has no mastering data", i); val (cll, fall) = HdrMath.light(i!!); assertTrue("$n MaxCLL $cll", cll in 900..1150); assertTrue("$n MaxFALL $fall", fall in 150..450) }
            val b = decoded(n) { hdr(only(clip(Probe.src(ctx, f.path)!!)), SEC / 2) }; val nits = floatArrayOf(0f, 5f, 50f, 100f, 203f, 400f, 600f, 1000f); val got = (0..7).map { HdrMath.dec(b.bar(it)[1]) * 203 }; Log.i("VidKilnHdr", "$n nits $got"); for (i in 2..7) assertTrue("$n bar $i: $got", abs(got[i] - nits[i]) <= nits[i] * .12f); assertTrue("$n black ${got[0]}", got[0] < 1.5f) } }
    @Test fun sdrWhiteAfterHdrExport() { val p = only(white()); for (o in formats(p)) { val f = export(p, ExportSpec(codec = o.codec, short = 360, fps = 15, mbps = 3f, hdr = o.id), "hdr_white_${o.id}_${o.codec}"); decoded("the export") { near("white in ${o.id}", grey(1f), hdr(only(clip(Probe.src(ctx, f.path)!!)), SEC / 2).at(.5f, .5f), .03f) } } }
    @Test fun sdrExportOfHdrFootage() { val f = decoded("hlg.mp4") { export(only(clip("hlg.mp4")), ExportSpec(short = 360, fps = 30, mbps = 6f), "hdr_to_sdr") }; val t = track(f); assertTrue("still tagged as HDR", t.tone() == 0); val b = sdr(only(clip(Probe.src(ctx, f.path)!!)), SEC / 2); val got = (0..7).map { Color.green(b.getPixel(20 + it * 40, 60)) }; for (i in 0..7) assertEquals("bar $i of $got", HdrMath.sdr(grey(hlg[i]), 1)[1] * 255, got[i].toFloat(), 12f) }

    @Test fun instantCopyKeepsHdr() { var done = 0
        for (n in listOf("hlg265.mp4", "dolby.mp4", "pq.mp4")) { if (n == "pq.mp4" && Build.VERSION.SDK_INT < 34) continue; val c = clip(n); val p = only(c); assertTrue(Exporter.canCopy(p)); val f = File(dir, "copy_$n"); Exporter(ctx, p, ExportSpec("copy"), f, {}).run(); val a = track(file(n)); val b = track(f)
            for (k in listOf(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.KEY_COLOR_RANGE)) assertEquals("$n $k", a.int(k), b.int(k)); assertEquals("$n samples", sums(file(n)), sums(f)); if (n == "pq.mp4") assertArrayEquals("mastering data", Mp4Hdr.read(ctx, file(n).path), Mp4Hdr.read(ctx, f.path)); if (n == "dolby.mp4" && Build.VERSION.SDK_INT >= 33) assertEquals(a.getString(MediaFormat.KEY_MIME), b.getString(MediaFormat.KEY_MIME)); done++ }; assertTrue(done > 0) }
    private fun sums(f: File): List<Long> { val ex = MediaExtractor(); ex.open(ctx, f.path); ex.selectTrack(ex.track("video/")); val b = ByteBuffer.allocate(1 shl 20); val l = ArrayList<Long>(); while (true) { val n = ex.readSampleData(b, 0); if (n < 0) break; l += CRC32().also { it.update(b.array(), 0, n) }.value; ex.advance() }; ex.release(); return l }
    @Test fun tenBitWindowContext() { val l = Hdr.screen(ctx); assumeTrue("This screen is not HDR", l.isNotEmpty()); val e = runCatching { Egl(deep = true) }.getOrNull(); assumeTrue("No 10-bit EGL surfaces", e != null); try { assertTrue(e!!.current()); Log.i("VidKilnHdr", "HDR surfaces: ${l.filter { e.shows(it) }} of $l") } finally { e?.release(); egl!!.current() } }
}
