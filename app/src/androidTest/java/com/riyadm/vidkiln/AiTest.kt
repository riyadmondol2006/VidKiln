package com.riyadm.vidkiln

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.riyadm.vidkiln.engine.ai.*
import com.riyadm.vidkiln.engine.audio.AudioReader
import com.riyadm.vidkiln.engine.audio.Mixer
import com.riyadm.vidkiln.engine.audio.RATE
import com.riyadm.vidkiln.engine.gl.Egl
import com.riyadm.vidkiln.engine.gl.Gl
import com.riyadm.vidkiln.engine.gl.Renderer
import com.riyadm.vidkiln.engine.gl.Shaders
import com.riyadm.vidkiln.engine.media.Alpha
import com.riyadm.vidkiln.engine.media.Probe
import com.riyadm.vidkiln.export.*
import com.riyadm.vidkiln.model.*
import com.riyadm.vidkiln.ui.EditorModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Vocal split, AI voice and AI upscale with the real models. Speeds are logged under VKBENCH. */
@RunWith(AndroidJUnit4::class)
class AiTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext; private val dir = File(ctx.cacheDir, "ai").apply { deleteRecursively(); mkdirs() }
    private fun bake(stop: () -> Boolean = { false }, p: (Float) -> Unit = {}) = Bake(ctx, dir, p, stop)
    private fun media(n: String): Src { val f = File(dir, "in_$n"); if (!f.exists()) InstrumentationRegistry.getInstrumentation().context.assets.open(n).use { i -> f.outputStream().use { i.copyTo(it) } }; return Probe.src(ctx, f.path)!! }
    private fun music(sec: Int): FloatArray { val f = File(dir, "in_music.ogg"); if (!f.exists()) ctx.assets.open("music/Drift.ogg").use { i -> f.outputStream().use { i.copyTo(it) } }; return pcm(f.path, 8 * SEC, (8 + sec) * SEC, sec) }
    private fun pcm(uri: String, from: Long, to: Long, sec: Int): FloatArray { val o = FloatArray(sec * RATE * 2); var k = 0; AudioReader.scan(ctx, uri, from, to) { b, n -> val c = minOf(n * 2, o.size - k); System.arraycopy(b, 0, o, k, c); k += c; k < o.size }; return o }
    private fun file(name: String, x: FloatArray): Src { val w = Bake.Wav(File(dir, "$name.wav")); w.add(x, x.size / 2); return Probe.src(ctx, w.done().path)!! }
    private fun rms(x: FloatArray, a: Int = 0, b: Int = x.size): Float { var s = 0.0; for (i in a until b) s += x[i] * x[i]; return sqrt(s / (b - a)).toFloat() }
    private fun sdr(want: FloatArray, got: FloatArray): Double { var s = 0.0; var e = 0.0; for (i in want.indices) { s += want[i] * want[i]; val d = want[i] - got[i]; e += d * d }; return 10 * log10(s / (e + 1e-9)) }
    private fun <T> timed(what: String, per: Double, f: () -> T): T { val t = System.nanoTime(); val r = f(); Log.i("VKBENCH", "$what: %.2f s, %.2f s per unit".format((System.nanoTime() - t) / 1e9, (System.nanoTime() - t) / 1e9 / per)); return r }

    /** A made-up singer: pulses through three resonances with a little vibrato, 0.7 s on and 0.3 s off. */
    private fun singer(sec: Int, hz: Double, level: Float): FloatArray {
        val n = sec * RATE; var y = DoubleArray(n); var ph = 0.0; for (i in 0 until n) { ph += hz * (1 + .02 * sin(2 * PI * 5.5 * i / RATE)) / RATE; if (ph >= 1) { ph -= 1; y[i] = 1.0 } }
        for ((f, bw) in listOf(700 to 90, 1150 to 110, 2700 to 170)) { val r = exp(-PI * bw / RATE); val a = 2 * r * cos(2 * PI * f / RATE); val o = DoubleArray(n); var p = 0.0; var q = 0.0; for (i in 0 until n) { val v = (1 - r) * y[i] + a * p - r * r * q; q = p; p = v; o[i] = v }; y = o }
        val top = y.maxOf { abs(it) }; return FloatArray(n * 2) { val t = (it / 2) % RATE; val g = if (t < 480) t / 480f else if (t < RATE * 7 / 10) 1f else max(0f, 1 - (t - RATE * 7 / 10) / 480f); (y[it / 2] / top).toFloat() * level * g }
    }

    @Test fun networksAnswerAsOnTheDesktop() { // golden numbers come from the same LiteRT release on a PC
        fun near(w: String, a: Float, b: Float, tol: Float) = assertTrue("$w: $a, expected $b", abs(a - b) <= tol)
        val v = VocalNet(ctx); val s = FloatArray(VocalNet.SIZE) { val t = it / 2048; val k = it / 2 % 1024; (abs(sin(k * .13 + t * .021)) * exp(-k / 180.0) * (30 + 10 * (it % 2))).toFloat() }; val m = FloatArray(VocalNet.SIZE); v.run(s, m); fun at(t: Int, k: Int, c: Int) = m[(t * 1024 + k) * 2 + c]
        near("voice share", at(105, 103, 1), .205f, .03f); near("voice share", at(77, 55, 1), .651f, .03f); near("voice share", at(199, 717, 0), .451f, .03f); near("voice share", at(27, 61, 0), .524f, .03f)
        s.fill(0f); v.run(s, m); assertTrue("silence breaks the vocal model", m.all { it.isFinite() }); v.close()
        val n = VoiceNet(ctx, "clear"); val ph = FloatArray(600 * 128); n.content(FloatArray(600 * 160) { (.3 * sin(it * .05) * sin(it * .0007) + .05 * sin(it * .31)).toFloat() }, ph); near("content", ph[50 * 128 + 3], -.422f, .06f); near("content", ph[400 * 128 + 100], .554f, .06f); near("content", ph[590 * 128 + 17], 3.356f, .15f)
        val pr = FloatArray(600 * 448); n.pitch(FloatArray(600 * 192) { sin(it / 192 * .1 + it % 192 * .2).toFloat() }, FloatArray(600 * 256) { (.3 + .2 * sin(it / 256 * .05 + it % 256 * .1)).toFloat() }, pr); near("pitch", pr[50 * 448 + 349], .183f, .03f); near("pitch", pr[200 * 448 + 401], .188f, .03f)
        val ir = FloatArray(600 * 512); val ap = FloatArray(600 * 240); val pf = FloatArray(600 * 512); n.synth(FloatArray(600 * 128) { sin(it / 128 * .07 + it % 128 * .3).toFloat() }, IntArray(600) { (200 + 20 * sin(it * .03)).toInt() }, FloatArray(2400), ir, ap, pf); near("pulse", ir[100 * 512 + 5], 2.423f, .4f); near("pulse", ir[300 * 512 + 40], 3.295f, .4f); near("filter", pf[100 * 512 + 5], .034f, .03f); n.close()
    }

    @Test fun vocalSplitFindsTheVoiceInAMonoMix() { // the old method cannot do this at all: both channels are the same
        val v = singer(6, 130.0, .35f); val m = music(6); for (i in 0 until m.size / 2) { val c = (m[i * 2] + m[i * 2 + 1]) / 2; m[i * 2] = c; m[i * 2 + 1] = c }; val x = FloatArray(v.size) { v[it] + m[it] }; val s = file("mix", x)
        val (a, b) = timed("vocal split", 6.0) { bake().vocals(s, 0, s.dur) }; assertTrue(a.audio && b.audio); assertEquals(s.dur / 1e6f, a.dur / 1e6f, .01f); val pa = pcm(a.uri, 0, a.dur, 6); val pb = pcm(b.uri, 0, b.dur, 6)
        val q = sdr(v, pa); Log.i("VKBENCH", "vocal SDR $q dB, before ${sdr(v, x)} dB"); assertTrue("SDR $q", q > 9); for (i in x.indices) assertEquals("the parts do not add up at $i", x[i], pa[i] + pb[i], 3e-4f)
    }
    @Test fun vocalSplitLeavesMusicAndSilenceAlone() {
        val x = music(6); x.fill(0f, RATE * 2 * 2, RATE * 2 * 4); val s = file("inst", x); val (a, b) = bake().vocals(s, SEC / 2, 5 * SEC); assertEquals(5f, a.dur / 1e6f, .01f); val v = pcm(a.uri, 0, a.dur, 5); val m = pcm(b.uri, 0, b.dur, 5)
        assertTrue("voice ${rms(v)} music ${rms(m)}", rms(v) < rms(m) * .12f); assertEquals("silence", 0f, rms(v, RATE * 2 * 2, RATE * 2 * 3), 1e-4f)
    }

    private fun pitch(x: FloatArray, from: Int, n: Int): Float { var best = 0.0; var lag = 1; for (l in RATE / 420..RATE / 65) { var s = 0.0; var a = 1e-9; var b = 1e-9; for (i in 0 until n step 2) { val p = x[(from + i) * 2]; val q = x[(from + i + l) * 2]; s += p * q; a += p * p; b += q * q }; val r = s / sqrt(a * b); if (r > best + .02) { best = r; lag = l } }; return RATE.toFloat() / lag }
    @Test fun aiVoiceKeepsTimingAndMovesThePitch() {
        val s = file("sing", singer(8, 130.0, .4f)); for (v in listOf("clear", "deep")) { val want = VoiceNet.voices.first { it.id == v }.hz; val r = timed("AI voice $v", 8.0) { bake().aiVoice(s, 0, s.dur, v) }; assertEquals(s.dur / 1e6f, r.dur / 1e6f, .02f); val x = pcm(r.uri, 0, r.dur, 8)
            for (k in 1..6) { val on = rms(x, (k * RATE + RATE / 10) * 2, (k * RATE + RATE * 6 / 10) * 2); val off = rms(x, (k * RATE + RATE * 82 / 100) * 2, (k * RATE + RATE * 96 / 100) * 2); assertTrue("$v second $k: on $on off $off", on > .02f && off < on * .15f) }
            val hz = listOf(1.2, 2.3, 4.25).map { pitch(x, (it * RATE).toInt(), 4000) }.sorted()[1]; assertTrue("$v at $hz Hz, expected $want", hz in want * .9f..want * 1.1f) }
    }
    @Test fun aiVoiceSurvivesSilenceAndShortClips() { for (x in listOf(FloatArray(RATE * 2), FloatArray(RATE / 10 * 2) { (.2 * sin(it / 2 * .02)).toFloat() }, FloatArray((RATE / 3 + 111) * 2) { (.2 * sin(it / 2 * .02)).toFloat() }, FloatArray((480 * 40 - 1) * 2) { (.2 * sin(it / 2 * .02)).toFloat() })) { val s = file("q${x.size}", x); val r = bake().aiVoice(s, 0, s.dur, "warm"); assertEquals("as long as the original, or a loop would drift", File(s.uri).length(), File(r.uri).length()) } }

    private fun page(w: Int, h: Int): Bitmap { val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(b); c.drawColor(Color.rgb(236, 230, 214)); val p = Paint(Paint.ANTI_ALIAS_FLAG); for (i in 0 until 14) { p.color = Color.HSVToColor(floatArrayOf(i * 27f, .6f, .6f)); p.textSize = 22f + i * 3; c.drawText("Kiln glaze No. $i, fired twice", 12f + i * 9, 34f + i * h / 14f, p); c.drawCircle(w * (.1f + .06f * i), h * (.95f - .05f * i), 8f + i * 2, p); p.strokeWidth = 1f + i % 3; c.drawLine(w * .5f, 0f, w * i / 13f, h.toFloat(), p) }; return b }
    private fun psnr(a: Bitmap, b: Bitmap): Double { assertEquals(a.width, b.width); assertEquals(a.height, b.height); val p = IntArray(a.width * a.height); val q = IntArray(p.size); a.getPixels(p, 0, a.width, 0, 0, a.width, a.height); b.getPixels(q, 0, a.width, 0, 0, a.width, a.height); var e = 0.0; for (i in p.indices) { val d = (p[i] shr 8 and 255) - (q[i] shr 8 and 255); e += d * d }; return 10 * log10(255.0 * 255 / (e / p.size + 1e-9)) }
    private fun half(b: Bitmap): Bitmap { val w = b.width / 2; val h = b.height / 2; val p = IntArray(b.width * b.height); b.getPixels(p, 0, b.width, 0, 0, b.width, b.height); val o = IntArray(w * h) { i -> val k = i / w * 2 * b.width + i % w * 2; val c = intArrayOf(p[k], p[k + 1], p[k + b.width], p[k + b.width + 1]); fun m(s: Int) = (c.sumOf { it ushr s and 255 } + 2) / 4
        (m(24) shl 24) or (m(16) shl 16) or (m(8) shl 8) or m(0) }; return Bitmap.createBitmap(o, w, h, Bitmap.Config.ARGB_8888) }
    @Test fun photoUpscaleBeatsPlainEnlarging() {
        val big = page(1200, 900); val small = half(big); val f = File(dir, "small.png"); f.outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }; var last = 0f; val r = timed("photo upscale, megapixels in", .27) { bake(p = { last = it }).upscale(Probe.src(ctx, f.path)!!, 0, 0) }; assertEquals(1200, r.w); assertEquals(900, r.h); assertEquals(1f, last, 0f); assertFalse(r.video)
        val ai = psnr(big, BitmapFactory.decodeFile(r.uri)); val plain = psnr(big, Bitmap.createScaledBitmap(small, 1200, 900, true)); Log.i("VKBENCH", "photo upscale $ai dB, plain $plain dB"); assertTrue("$ai dB against $plain dB", ai > plain + 1.5)
    }
    @Test fun photoUpscaleKeepsTransparency() { val b = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888); Canvas(b).drawCircle(150f, 100f, 80f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(200, 40, 40) }); val f = File(dir, "clear.png"); f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; val o = BitmapFactory.decodeFile(bake().upscale(Probe.src(ctx, f.path)!!, 0, 0).uri); assertEquals(600, o.width); assertEquals(0, Color.alpha(o.getPixel(5, 5))); assertEquals(255, Color.alpha(o.getPixel(300, 200))); assertTrue(Color.red(o.getPixel(300, 200)) in 190..210) }

    /** The video path enlarges on the GPU and the photo path on the CPU. Both must give the same picture. */
    @Test fun shaderAndCpuAgree() {
        val w = 90; val h = 62; val b = Bitmap.createScaledBitmap(page(360, 248), w, h, true).copy(Bitmap.Config.ARGB_8888, false); val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h); val res = ByteArray(w * h * 4).also { java.util.Random(4).nextBytes(it) }; val k = .0031f; val z = 3; val cpu = IntArray(w * h * 4); Upscale.rows(px, w, h, res, k, z) { y, l -> l.copyInto(cpu, y * w * 2) }
        val egl = Egl(); egl.current(); val r = Renderer(ctx, false, 1); try {
            Gl.debug = true; val a = Gl.upload(b); val t = Gl.rgba(w, h, res); val o = r.pool.get(w * 2, h * 2); o.bind(); r.prog("upscale") { Shaders.HEAD + Upscale.FRAG }.use().tex("a", 0, a).tex("b", 1, t).f("k", k).f("z", z.toFloat()); Gl.draw(); Gl.check("upscale"); val out = ByteBuffer.allocateDirect(w * h * 16).order(ByteOrder.nativeOrder()); Gl.read(o, out); var bad = 0
            for (i in cpu.indices) { val c = cpu[i]; for (q in 0..2) if (abs((out.get(i * 4 + q).toInt() and 255) - (c shr (16 - 8 * q) and 255)) > 2) bad++ }; assertTrue("$bad of ${cpu.size * 3} values differ", bad == 0); r.pool.put(o); Gl.delTex(a, t)
        } finally { r.release(); egl.release() }
    }
    @Test fun clipUpscaleDoublesTheFrameAndKeepsSound() {
        val s = media("c.mp4"); val r = timed("clip upscale ${s.dw}x${s.dh}, frames", 15.0) { bake().upscale(s, SEC, SEC / 2) }; assertEquals(s.dw / 2 * 4, r.dw); assertEquals(s.dh / 2 * 4, r.dh); assertEquals(.5f, r.dur / 1e6f, .1f)
        fun grey(uri: String, t: Long): Float { val m = MediaMetadataRetriever(); m.setDataSource(uri); val b = m.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST)!!; m.release(); return Color.green(b.getPixel(b.width / 2, b.height / 2)).toFloat() }
        assertEquals("the right moment and brightness", grey(s.uri, SEC + 200_000), grey(r.uri, 200_000), 6f)  // every frame of this clip is a little brighter than the last
        val a = media("a.mp4"); if (max(a.dw, a.dh) <= 1920 && a.audio) assertTrue("sound is gone", bake().upscale(a, 0, 200_000).audio)
    }
    @Test fun cancellingLeavesNothingBehind() {
        val x = file("long", singer(6, 150.0, .3f)); val s = media("c.mp4"); val before = dir.list()!!.toSet(); fun stopped(f: (Bake) -> Unit) { var n = 0; try { f(bake({ ++n > 12 })); fail("was not cancelled") } catch (_: Cancelled) { } }
        stopped { it.vocals(x, 0, x.dur) }; stopped { it.aiVoice(x, 0, x.dur, "warm") }; stopped { it.upscale(s, 0, s.dur) }; assertEquals(before, dir.list()!!.toSet())
    }
    @Test fun cancellingInTheLastBlockCounts() { // a short clip is done in one block, after all of it has been read
        val x = file("short", singer(1, 150.0, .3f)); val before = dir.list()!!.toSet(); for (f in listOf<(Bake) -> Unit>({ it.vocals(x, 0, x.dur) }, { it.aiVoice(x, 0, x.dur, "warm") })) { var last = 0f; try { f(bake({ last > .99f }) { last = it }); fail("was not cancelled") } catch (_: Cancelled) { }; assertEquals(before, dir.list()!!.toSet()) }
    }
    @Test fun cancellingReverseLeavesNothingBehind() { val s = media("a.mp4"); val before = dir.list()!!.toSet(); for (step in listOf("intra_", "fw.tmp", "rv_", "ra_")) { try { bake({ dir.list()!!.any { it.startsWith(step) } }).reverse(s); fail("was not cancelled at $step") } catch (_: Cancelled) { }; assertEquals("stopped at $step", before, dir.list()!!.toSet()) } }
    @Test fun aFullPhoneIsToldAtOnce() { val far = 10_000_000 * SEC; val s = file("big", FloatArray(RATE)).copy(dur = far); val before = dir.list()!!.toSet(); for (f in listOf<(Bake) -> Unit>({ it.vocals(s, 0, far) }, { it.aiVoice(s, 0, far, "warm") })) { try { f(bake()); fail("started all the same") } catch (e: Bake.Full) { assertTrue(e.message!!.contains("storage")) }; assertEquals(before, dir.list()!!.toSet()) } }
    @Test fun soundThatEndedEarlierIsNamed() { val s = file("early", music(1)).copy(dur = 5 * SEC); val before = dir.list()!!.toSet(); for (f in listOf<(Bake) -> Unit>({ it.vocals(s, 3 * SEC, SEC) }, { it.aiVoice(s, 3 * SEC, SEC, "warm") })) { try { f(bake()); fail("made something out of nothing") } catch (e: IllegalStateException) { assertTrue("${e.message}", e.message!!.contains("no sound")) }; assertEquals(before, dir.list()!!.toSet()) } }
    /** 91 x 360 cannot be encoded as it is; without care the picture is then a little too low for its frame and gets black lines. */
    @Test fun oddSizesFillTheirFrame() { val r = bake().transcode(media("c.mp4").copy(w = 91, h = 360), 720); assertEquals(90 to 360, r.dw to r.dh); val m = MediaMetadataRetriever(); m.setDataSource(r.uri); val b = m.getFrameAtTime(2_500_000, MediaMetadataRetriever.OPTION_CLOSEST)!!; m.release(); val c = Color.green(b.getPixel(45, 180)); assertTrue("grey $c", c > 100); for ((x, y) in listOf(45 to 0, 45 to 359, 0 to 180, 89 to 180)) assertEquals("edge at $x $y", c.toFloat(), Color.green(b.getPixel(x, y)).toFloat(), 14f) }
    /** With its transparency next to it, a full HD clip is 1920 x 2160, which is more than many encoders take. */
    @Test fun seeThroughFullHdIsMadeToFitTheEncoder() { val r = bake().transcode(Alpha.set(media("matte.mp4"), "right").copy(w = 1920, h = 1080), 1080); assertEquals("below-pre", r.alpha); assertTrue("${r.dw} x ${r.dh}", r.dh in 400..1080 && abs(r.dw * 9f / r.dh / 16 - 1) < .02f) }
    @Test fun paintedPicturesStayTransparent() { val b = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888); Canvas(b).drawCircle(150f, 100f, 80f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(200, 40, 40) }); val f = File(dir, "logo.png"); f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; val k = bake(); val r = k.style(Probe.src(ctx, f.path)!!, k.styleImage("ink")); val o = BitmapFactory.decodeFile(r.uri); assertEquals(300 to 200, o.width to o.height); assertEquals(0, Color.alpha(o.getPixel(5, 5))); assertEquals(255, Color.alpha(o.getPixel(150, 100))) }

    // ---- the same tools from the editor ----
    private fun <T> ui(f: () -> T): T { var r: Result<T>? = null; InstrumentationRegistry.getInstrumentation().runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }
    /** The editor without its screen. */
    private fun editor(p: Project, f: (EditorModel) -> Unit) { val app = ctx.applicationContext as App; assertTrue(app.store.save(p)); val m = ui { EditorModel(app).also { it.open(p.id); it.selection = setOf(p.all.first().id) } }; try { f(m) } finally { ui { m.cancelTask() }; runBlocking { withContext(Dispatchers.Main) { m.leave() } }; ui { m.player.release() }; app.store.delete(p.id) } }
    private fun until(what: String, sec: Int = 240, f: () -> Boolean) { val end = System.nanoTime() + sec * 1_000_000_000L; while (!f()) { if (System.nanoTime() > end) fail(what); Thread.sleep(30) } }
    private fun EditorModel.job(start: EditorModel.() -> Unit) { val n = ui { step }; ui { start() }; until("still working") { ui { task == null } }; assertNull(ui { snack }?.text); assertEquals(n + 1, ui { step }) }
    private fun EditorModel.at(id: String) = ui { project.find(id)!! }
    private fun mix(l: List<Item>, sec: Int): FloatArray { val m = Mixer(ctx); val p = Project(audio = l.mapIndexed { i, q -> q.copy(lane = i, muted = false) }, set = Settings(autoVolume = false)); val n = 1024; val b = FloatArray(n * 2); val o = FloatArray(sec * RATE / n * n * 2); for (k in 0 until o.size / b.size) { m.render(p, k * n.toLong(), b, n, master = false); System.arraycopy(b, 0, o, k * b.size, b.size) }; m.release(); return o }
    /** A new voice used to skip looking for its trim point when it began with the first sample of its clip, and played the beginning of the file. */
    @Test fun trimmedAndSplitSoundStartsAtItsTrimPoint() { val x = music(2); val f = file("cut", x); fun clip(id: String, at: Long, from: Long, dur: Long) = Item(id = id, kind = Kind.AUDIO, src = f, start = at, dur = dur, trimIn = from)
        val one = mix(listOf(clip("a", 0, 0, 2 * SEC)), 2); val two = mix(listOf(clip("a", 0, 0, 700_000), clip("b", 700_000, 700_000, 1_300_000)), 2); for (i in 0 until RATE * 2 * 19 / 10) if (abs(i / 2 - 33600) > 200) assertEquals("sample $i after a split", one[i], two[i], 2e-3f)
        for (t in listOf(50_000L, 500_000L, 1_230_000L)) { val w = mix(listOf(clip("t", 100_000, t, 400_000)), 1); val a = (t * RATE / SEC).toInt(); for (i in 300 until 18_000) assertEquals("sample $i, trimmed by $t", x[(a + i) * 2], w[(4800 + i) * 2], 2e-3f) } }
    @Test fun splitPartsPlayInStepWithALoop() {
        val it = Item(id = "a", kind = Kind.AUDIO, src = file("loop", music(2)), start = 300_000, dur = 4 * SEC, trimIn = 500_000, loop = true, props = mapOf("vol" to .5f, "fi" to 1f)); editor(Project(audio = listOf(it))) { m ->
            m.job { splitVocals() }; assertTrue(m.at("a").muted); val parts = ui { m.project.audio.filter { q -> q.id != "a" } }; assertEquals(listOf("Vocals", "Music"), parts.map { q -> q.name }); val want = mix(listOf(it), 4); val got = mix(parts, 4); assertTrue("nothing to hear", rms(want, RATE * 6) > .005f); val off = want.indices.maxByOrNull { i -> abs(want[i] - got[i]) }!!; val err = rms(FloatArray(want.size) { i -> want[i] - got[i] }, 0); Log.i("VKBENCH", "split parts: largest difference ${want[off] - got[off]} at $off of ${want.size}, rms $err"); for (i in want.indices) assertEquals("sample $i", want[i], got[i], 1e-3f)
            ui { m.undo() }; assertFalse(m.at("a").muted); assertEquals(1, ui { m.project.audio.size }) } }
    @Test fun cancelInTheEditorChangesNothing() { val s = file("stop", singer(20, 150.0, .3f)); val p = Project(audio = listOf(Item(id = "a", kind = Kind.AUDIO, src = s, dur = s.dur))); editor(p) { m -> val media = m.store.media(p.id); ui { m.splitVocals() }; until("no progress") { ui { (m.task?.progress ?: 1f) > .1f } }; ui { m.cancelTask() }; assertNull(ui { m.task }); until("files stay behind", 60) { media.list()!!.isEmpty() }; Thread.sleep(300); assertNull(ui { m.task }); assertEquals(p.audio, ui { m.project.audio }); assertEquals(0, ui { m.step }) } }
    /** The file does not say that its right half is a matte, and a reversed copy knows neither that nor the style. */
    @Test fun takingReverseBackRestoresTheClip() { val s = Alpha.set(media("matte.mp4"), "right").copy(original = media("c.mp4").uri); editor(Project(w = 160, h = 96, main = listOf(Item(id = "v", kind = Kind.VIDEO, src = s, dur = s.dur, style = "ink")))) { m ->
        m.job { reverse() }; val r = m.at("v"); assertEquals("below-pre", r.src!!.alpha); assertNull(r.style); assertEquals(s.uri, r.src.original); m.job { reverse() }; val o = m.at("v"); assertEquals(s, o.src); assertEquals("ink", o.style)
        val late = bake().source(r.src)!!; assertEquals("without undo steps", "right" to 160, late.alpha to late.dw) } }
    @Test fun upscalingATrimmedClipKeepsCutoutAndCameraPathInStep() {
        val s = media("c.mp4"); val path = File(dir, "x.path"); StabPath(LongArray(90) { it * 33_333L }, Array(90) { floatArrayOf(sin(it * .3f) * .02f, 0f, 0f, 0f) }).save(path); val vkm = File(dir, "x.vkm"); MatteFile.Writer(vkm, 4, 4).also { w -> for (i in 0 until 90) w.add(i * 33_333L, ByteArray(16) { (i * 2).toByte() }) }.finish()
        val it = Item(id = "v", kind = Kind.VIDEO, src = s, trimIn = SEC, dur = SEC / 5, stab = path.path, mask = Mask(ai = "matte", file = vkm.path)); editor(Project(w = 320, h = 180, main = listOf(it))) { m ->
            m.job { aiUpscale() }; val n = m.at("v"); assertEquals(0L, n.trimIn); assertTrue("only the used part: ${n.src!!.dur}", n.src.dur in 150_000..260_000); assertEquals(640, n.src.dw); assertArrayEquals(StabPath.load(path).at(SEC + 90_000, .6f), StabPath.load(File(n.stab!!)).at(90_000, .6f), 1e-5f)
            val a = MatteFile(vkm); val b = MatteFile(File(n.mask.file!!)); assertArrayEquals(a.read(a.index(SEC + 90_000)), b.read(b.index(90_000))); a.close(); b.close(); ui { m.undo() }; assertEquals(it, m.at("v").copy(mask = it.mask)); assertEquals(vkm.path, m.at("v").mask.file) } }
    @Test fun pastedStyleLeavesTheSoundAlone() { val s = media("a.mp4"); val a = Item(id = "a", kind = Kind.VIDEO, src = s, dur = SEC, props = mapOf("a.exp" to .5f, "fi" to 2f, "pitch" to 5f)); editor(Project(main = listOf(a, a.copy(id = "b", props = mapOf("fo" to 1f, "nr" to 1f))))) { m -> ui { m.copyStyle(); m.selection = setOf("b"); m.pasteStyle() }; assertEquals(mapOf("a.exp" to .5f, "fo" to 1f, "nr" to 1f), m.at("b").props) } }
    @Test fun everyPresetLoads() { for (v in VoiceNet.voices) { val n = VoiceNet(ctx, v.id); assertTrue(v.id, n.window.any { it > .1f }); n.close() } }
}
