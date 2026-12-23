package com.riyadm.vidkiln

import android.media.MediaCodec
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.riyadm.vidkiln.engine.audio.*
import com.riyadm.vidkiln.engine.gl.*
import com.riyadm.vidkiln.engine.media.*
import com.riyadm.vidkiln.export.*
import com.riyadm.vidkiln.model.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Transparent video in and out on a real decoder and GPU. All sample clips are 160 x 96 at 30 fps and show the same picture:
 * the upper half is orange with alpha rising from 0 at the left to 255 at the right, the lower half is grey 30 + 2n with alpha 255 - 2n in frame n.
 */
@RunWith(AndroidJUnit4::class)
class AlphaTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext; private val dir = File(ctx.cacheDir, "alpha").apply { mkdirs() }
    private var egl: Egl? = null; private var rd: Renderer? = null; private val r get() = rd!!
    @Before fun up() { Gl.debug = true; egl = Egl().also { it.current() }; rd = Renderer(ctx, false, 4) }
    @After fun down() { rd?.release(); egl?.release(); AlphaExport.oldPhone = false }
    private fun media(n: String): Src { val f = File(dir, n); if (!f.exists()) InstrumentationRegistry.getInstrumentation().context.assets.open(n).use { i -> f.outputStream().use { i.copyTo(it) } }; return checkNotNull(Probe.src(ctx, f.path)) { "$n cannot be opened" } }
    private fun item(s: Src, dur: Long = s.dur) = Item(id = File(s.uri).name + s.alpha, kind = Kind.VIDEO, src = s, dur = dur)
    private fun clear(vararg i: Item, w: Int = 160, h: Int = 96) = Project(w = w, h = h, set = Settings(transparent = true), main = i.toList())
    /** A rendered frame, multiplied, as the engine keeps it. */
    private inner class Shot(p: Project, t: Long, val w: Int = p.w, val h: Int = p.h) {
        private val b = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder()); init { egl!!.current(); val f = r.render(p, t, w, h, true); Gl.check("render"); Gl.read(f, b); r.pool.put(f) }
        fun at(x: Int, y: Int, c: Int) = b.get((y * w + x) * 4 + c).toInt() and 255
        fun a(x: Int, y: Int) = at(x, y, 3)
        fun px(x: Int, y: Int) = (0..3).map { at(x, y, it) }
    }
    private fun time(n: Int) = n * 1_000_000L / 30 + 5000
    private fun ramp(s: Shot, slack: Int, k: Int = 1): String? { for (x in 4 * k until s.w - 4 * k step 3) { val a = s.a(x, 20 * k); val want = (x + .5f) / k * 255 / 159 - .8f; if (abs(a - want) > slack) return "alpha at $x is $a, not ${want.roundToInt()}" }; return null }
    private fun export(p: Project, s: ExportSpec, n: String): File { val f = File(dir, "$n.${s.ext}"); val e = Exporter(ctx, p, s, f, {}); e.run(); Log.i("VidKiln", "alpha test $n ${f.length()} bytes"); assertTrue(f.length() > 500); return f }
    private fun reader(f: File) = Webm(Bytes(RandomAccessFile(f, "r").channel))
    private fun frames(w: Webm, t: Long): List<Webm.Frame> { val k = w.walk(t); return generateSequence { k.next() }.toList() }

    @Test fun kindsAreFound() { for ((n, k) in listOf("alpha.webm" to "vp9", "alpha8.webm" to "vp8", "alphah.mp4" to "hevc", "matte.mp4" to "", "c.mp4" to "")) assertEquals(n, k, media(n).alpha); assertEquals("", Alpha.suggest(ctx, media("c.mp4"))) }

    @Test fun aKnownGradientSurvives() { for (n in listOf("alpha.webm", "alpha8.webm", "alphah.mp4")) for (f in listOf(0, 7, 29)) {
        val s = Shot(clear(item(media(n))), time(f)); assertNull("$n frame $f: ${ramp(s, 4)}", ramp(s, 4)); val p = s.px(150, 20); val a = p[3] / 255f; assertTrue("$n colour $p", abs(p[0] - 250 * a) < 16 && abs(p[1] - 140 * a) < 16 && abs(p[2] - 30 * a) < 18); assertTrue("clear is not clear: ${s.px(0, 20)}", s.px(0, 20).all { it <= 4 }); assertTrue("$n frame $f shows alpha ${s.a(80, 72)}", abs(s.a(80, 72) - (255 - 2 * f)) <= 2) } }

    @Test fun seekingKeepsColourAndAlphaTogether() { val p = clear(item(media("alpha.webm"))); val l = listOf(0, 1, 2, 10, 45, 44, 80, 3, 60, 61, 62, 89, 0, 88, 14, 15, 16, 30, 29); val got = l.map { n -> val s = Shot(p, time(n)); val a = s.a(80, 72); Triple(n, a, s.at(80, 72, 0) * 255f / a) }
        for ((n, a, _) in got) assertTrue("frame $n has the alpha of frame ${(255 - a) / 2f}; $got", abs(a - (255 - 2 * n)) < 2); val off = got.map { it.third - 30 - 2 * it.first }.sorted()[l.size / 2]; assertTrue("grey is off by $off", abs(off) < 7); for ((n, _, c) in got) assertTrue("frame $n has the colour of frame ${(c - 30 - off) / 2}; $got", abs(c - 30 - 2 * n - off) < 2.6f) }

    @Test fun loopsAndCutsStayInStep() { val s = media("alpha.webm"); val one = item(s, SEC); val p = clear(one.copy(id = "a"), one.copy(id = "b", trimIn = 2 * SEC), one.copy(id = "c")).laidOut(); for (n in listOf(28, 29, 30, 31, 45, 59, 60, 61, 0)) { val want = when (n / 30) { 0 -> n; 1 -> n + 30; else -> n - 60 }; val a = Shot(p, time(n)).a(80, 72); assertTrue("timeline frame $n shows ${(255 - a) / 2f}, not $want", abs(a - (255 - 2 * want)) < 2) } }

    @Test fun whatLiesBelowShowsThrough() {
        val blue = Item(id = "blue", kind = Kind.COLOR, fill = "#0000FF", dur = SEC); val c = item(media("alpha.webm"), SEC)
        fun over(w: Int, fit: String) = Shot(Project(w = w, h = 96, main = listOf(blue), layers = listOf(c.copy(fit = fit))), time(5))
        for ((w, fit, y) in listOf(Triple(160, "fit", 20), Triple(160, "fill", 20), Triple(96, "fit", 30))) { val s = over(w, fit); val l = s.px(0, y); val z = s.px(w - 3, y); assertTrue("$fit $w left $l", l[3] == 255 && l[2] > 235); assertTrue("$fit $w right $z", z[3] == 255 && z[0] > 200 && z[2] < 80) }
        val s = over(96, "fill"); assertTrue("cropped left ${s.px(0, 20)}", s.a(0, 20) == 255 && s.at(0, 20, 2) in 190..230); assertTrue("cropped right ${s.px(94, 20)}", s.at(94, 20, 0) in 175..220)
        val g = Shot(Project(w = 96, h = 96, set = Settings(bg = -1), main = listOf(c.copy(fit = "fill", id = "m"))), time(5)); assertTrue("canvas colour ${g.px(1, 20)}", g.a(1, 20) == 255 && g.at(1, 20, 2) > 170)  // an own background must not vanish either
        val i = Shot(clear(c.copy(fx = listOf(Fx("invert")), id = "fx")), time(5)); assertNull(ramp(i, 5))
    }

    @Test fun slowMotionKeepsTransparency() { val s = media("alpha.webm"); for (m in listOf("blend", "flow")) { val p = clear(item(s).copy(id = m, speed = .25f, smooth = m, dur = 4 * SEC)); for (n in listOf(0, 9, 10, 11, 80)) { val x = Shot(p, time(n)); val want = 255 - 2 * (n + .15f) / 4; assertTrue("$m $n: ${x.a(80, 72)}, not $want", abs(x.a(80, 72) - want) < 3); assertNull("$m $n ${ramp(x, 8)}", ramp(x, 8)) } } }

    /** In slow motion two pictures are kept. They are of no use once the matte is looked for elsewhere or the clip was replaced, even if the playhead has not moved. */
    @Test fun slowMotionFollowsChanges() { val s = media("matte.mp4"); val i = item(s).copy(id = "x", speed = .25f, smooth = "blend", dur = 2 * SEC); fun shot(q: Src) = Shot(clear(i.copy(src = q)), time(9))
        assertEquals("the whole picture is solid", 255, shot(s).a(80, 48)); val x = shot(Alpha.set(s, "right")); assertNull("matte ${ramp(x, 9)}", ramp(x, 9)); assertEquals(255, shot(s).a(80, 48)); val y = shot(media("alpha.webm")); assertNull("replaced ${ramp(y, 5)}", ramp(y, 5)) }

    /** When the alpha decoder dies again and again the clip is dropped. No picture may get lost on the way: the preview tries this many times a second. */
    @Test fun aDeadAlphaDecoderLeaksNothing() {
        fun <T> get(o: Any, n: String): T { val f = o.javaClass.getDeclaredField(n); f.isAccessible = true; @Suppress("UNCHECKED_CAST") return f.get(o) as T }
        val q = Renderer(ctx, true, 4); try { val p = clear(item(media("alpha.webm")).copy(id = "x", speed = .25f, smooth = "blend", dur = 8 * SEC)); fun draw(n: Int) { q.pool.put(q.render(p, time(n), 160, 96, true)) }
            draw(0); val v = get<Map<String, VideoSource>>(q.sources, "byItem").getValue("x"); val held = get<List<Fbo>>(q.pool, "lent").size
            var fell = 0; repeat(8) { k -> runCatching { get<MediaCodec>(get(v.cut!!, "lane"), "codec").release() }; draw(8 * (k + 1)); if ("x" in q.broken) fell++ }; assertTrue("the decoder survived", fell > 0); assertEquals("pictures out", held, get<List<Fbo>>(q.pool, "lent").size) } finally { q.release() }
    }
    /** The export looks for these words before it tries the whole film again with other settings. */
    @Test fun missingTransparencyIsSaidPlainly() { val e = runCatching { Shot(clear(item(media("c.mp4").copy(alpha = "hevc"))), 0) }.exceptionOrNull(); assertTrue("$e", e!!.message!!.contains("could not be opened")) }

    @Test fun matteOnOneSide() { val s = Alpha.set(media("matte.mp4"), "right"); assertEquals(160 to 96, s.dw to s.dh); val p = clear(item(s)); for (n in listOf(0, 11, 29)) { val x = Shot(p, time(n)); assertNull("frame $n ${ramp(x, 9)}", ramp(x, 9)); assertTrue("frame $n ${x.a(80, 72)}", abs(x.a(80, 72) - (255 - 2 * n)) < 7); assertTrue("colour ${x.px(150, 20)}", x.at(150, 20, 0) > 200 && x.at(150, 20, 2) < 70) }; val off = Shot(Project(w = 320, h = 96, main = listOf(item(media("matte.mp4")))), 0); assertTrue(off.at(20, 20, 0) > 200 && off.at(310, 20, 2) > 200) }

    /** Reversed, converted and restyled copies are ordinary video files; the transparency has to come along all the same. */
    @Test fun copiesStayTransparent() { val b = Bake(ctx, dir, {}, { false }); val s = media("alpha.webm"); val rv = b.reverse(s); val tr = b.transcode(s, 96); egl!!.current(); assertEquals(160 to 96, rv.dw to rv.dh); assertEquals(160 to 96, tr.dw to tr.dh); assertEquals(3000f, rv.dur / 1000f, 70f)
        for ((n, q, f) in listOf(Triple("converted", tr, { k: Int -> k }), Triple("reversed", rv, { k: Int -> 89 - k }))) for (k in listOf(0, 30, 80)) { val x = Shot(clear(item(q)), time(k)); assertNull("$n $k ${ramp(x, 9)}", ramp(x, 9)); assertTrue("$n frame $k: ${x.a(80, 72)}", abs(x.a(80, 72) - (255 - 2 * f(k))) < 7); val c = x.px(150, 20); assertTrue("$n colour $c", abs(c[0] - 250 * c[3] / 255) < 20 && abs(c[1] - 140 * c[3] / 255) < 20) }
        val st = b.style(s, b.styleImage("ember".takeIf { i -> ctx.assets.list("styles")!!.any { it.startsWith(i) } } ?: ctx.assets.list("styles")!!.first().substringBeforeLast('.'))); egl!!.current(); assertEquals(160 to 96, st.dw to st.dh); val x = Shot(clear(item(st)), time(30)); assertNull("styled ${ramp(x, 9)}", ramp(x, 9)); assertTrue("painted outside", (0..2).all { x.at(4, 20, it) <= x.a(4, 20) + 6 })
        val up = b.upscale(s, 0, SEC / 5); egl!!.current(); assertEquals(320 to 192, up.dw to up.dh); val y = Shot(clear(item(up), w = 320, h = 192), time(3)); assertNull("upscaled ${ramp(y, 9, 2)}", ramp(y, 9, 2)); assertTrue("upscaled ${y.a(160, 144)}", abs(y.a(160, 144) - 249) < 7) }

    private fun roundTrip(n: String, codec: String, sound: String) {
        val p = clear(item(media("alpha.webm")), w = 320, h = 192); val f = export(p, ExportSpec("webm", short = 192, fps = 30, mbps = 4f), n); val w = reader(f); val v = w.picture!!; val a = w.tracks.first { it.audio }
        assertEquals(codec, v.codec); assertTrue(v.alphaMode); assertEquals(320 to 192, v.w to v.h); assertEquals(sound, a.codec); val l = frames(w, v.num); val s = frames(w, a.num); assertEquals(90, l.size); assertTrue("pictures without alpha", l.all { it.addSize > 0 }); assertTrue("jumps ${l.count { it.key }}", l.count { it.key } >= 3); assertEquals(3000.0, w.durationNs / 1e6, 12.0); l.forEachIndexed { i, x -> assertEquals(i * 1e6 / 30, x.us.toDouble(), 600.0) }
        assertTrue("sound ends at ${s.last().us}", s.last().us in 2_900_000..3_020_000 && s.first().us == 0L); w.f.close()
        val q = Probe.src(ctx, f.path)!!; assertTrue("${q.alpha} ${q.audio} ${q.dur}", q.alpha == (if (codec == "V_VP9") "vp9" else "vp8") && (q.audio || sound == "A_FLAC") && abs(q.dur - 3 * SEC) < 60_000); val o = clear(item(q), w = 320, h = 192)
        for (k in listOf(0, 1, 31, 60, 17, 89)) { val x = Shot(o, time(k)); assertNull("$n frame $k ${ramp(x, 7, 2)}", ramp(x, 7, 2)); assertTrue("$n frame $k has alpha ${x.a(160, 144)}", abs(x.a(160, 144) - (255 - 2 * k)) < 4); assertTrue("clear ${x.px(0, 40)}", x.a(0, 40) <= 5); val c = x.px(300, 40); assertTrue("$n colour $c", abs(c[0] - 250 * c[3] / 255) < 20 && abs(c[1] - 140 * c[3] / 255) < 20 && abs(c[2] - 30 * c[3] / 255) < 24) }
        if (q.audio) { var e = 0.0; var c = 0; AudioReader.scan(ctx, f.path, SEC, 2 * SEC) { b, k -> for (i in 0 until k * 2) e += b[i] * b[i]; c += k * 2; true }; assertTrue("silent: ${sqrt(e / c)}", sqrt(e / c) > .03) }
    }
    @Test fun exportRoundTrip() = roundTrip("round", if (android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.any { it.isEncoder && "video/x-vnd.on2.vp9" in it.supportedTypes }) "V_VP9" else "V_VP8", if (AlphaExport.soundNote == null) "A_OPUS" else "A_FLAC")
    @Test fun exportRoundTripOnAnOldPhone() { AlphaExport.oldPhone = true; roundTrip("old", "V_VP8", "A_FLAC") }

    @Test fun exportedSoundIsOnTime() {
        org.junit.Assume.assumeTrue("Before Android 10 the system cannot read FLAC sound in WebM", AlphaExport.soundNote == null || android.os.Build.VERSION.SDK_INT >= 29)
        val f = File(dir, "click.wav"); val n = 48000 * 2; val d = ByteBuffer.allocate(44 + n * 4).order(ByteOrder.LITTLE_ENDIAN); d.put("RIFF".toByteArray()).putInt(36 + n * 4).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(48000).putInt(192000).putShort(4).putShort(16).put("data".toByteArray()).putInt(n * 4); for (i in 0 until n) { val v = if (i in 48000 until 48960) (28000 * kotlin.math.sin(i * .2)).toInt().toShort() else 0; d.putShort(v); d.putShort(v) }; f.writeBytes(d.array())
        val w = Probe.src(ctx, f.path)!!; val p = Project(w = 160, h = 96, set = Settings(transparent = true), main = listOf(Item(kind = Kind.COLOR, fill = "#FF0000", dur = 2 * SEC)), audio = listOf(Item(kind = Kind.AUDIO, src = w, dur = 2 * SEC))); val o = export(p, ExportSpec("webm", short = 96, fps = 25, mbps = 1f), "click"); var at = -1L; var i = 0L; var total = 0L
        AudioReader.scan(ctx, o.path) { b, k -> for (x in 0 until k) { if (at < 0 && abs(b[x * 2]) > .15f) at = i; i++ }; total += k; true }; assertTrue("click at sample $at", abs(at - 48000) < 400); assertTrue("length $total", abs(total - 96000) < 2000)
    }

    /** The colour of clear pixels cannot be seen, but every player that shrinks the picture mixes it into the edge. */
    @Test fun noDarkRimAroundEdges() { val p = Project(w = 320, h = 320, set = Settings(transparent = true), main = listOf(Item(kind = Kind.COLOR, fill = "#FFA01E", dur = SEC, mask = Mask("ellipse"), props = mapOf("m.w" to .5f, "m.h" to .5f, "m.f" to .1f)))); val f = export(p, ExportSpec("webm", short = 320, fps = 30, mbps = 6f, fine = false), "disc"); val q = Probe.src(ctx, f.path)!!; val solid = Shot(Project(w = 320, h = 320, main = listOf(item(q.copy(alpha = "")))), time(3)); val soft = Shot(clear(item(q), w = 320, h = 320), time(3))
        assertTrue("middle ${soft.px(160, 160)}", soft.a(160, 160) > 250); assertTrue("corner ${soft.px(4, 4)}", soft.a(4, 4) < 4); var seen = 0; for (x in 0 until 320) if (soft.a(x, 160) < 200) { val c = solid.px(x, 160); if (abs(x - 160) < 130) { seen++; assertTrue("rim at $x is $c", c[0] > 215 && c[1] in 120..195) } }; assertTrue("$seen rim pixels", seen > 40) }

    @Test fun cancelLeavesNothingBehind() { val f = File(dir, "stop.webm"); var n = 0; val e = Exporter(ctx, clear(item(media("alpha.webm")), w = 320, h = 192), ExportSpec("webm", short = 192, fps = 30, mbps = 4f), f, {}, { ++n > 60 }); try { e.run(); fail("ran to the end") } catch (_: Cancelled) { }; assertFalse(f.exists()) }
    @Test fun partAndSilence() { val f = export(clear(item(media("alpha.webm"))), ExportSpec("webm", short = 96, fps = 15, mbps = 1f, from = SEC, to = 2 * SEC, mute = true), "part"); val w = reader(f); assertEquals(1, w.tracks.size); assertEquals(15, frames(w, 1).size); assertEquals(1000.0, w.durationNs / 1e6, 2.0); w.f.close(); val a = Shot(clear(item(Probe.src(ctx, f.path)!!)), 5000).a(80, 72); assertTrue("starts at alpha $a", abs(a - 195) < 4) }
}
