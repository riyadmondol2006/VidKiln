package com.riyadm.vidkiln

import com.riyadm.vidkiln.data.Kine
import com.riyadm.vidkiln.data.PbOut
import com.riyadm.vidkiln.model.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

/** KineMaster projects, built field by field from the known layout of the format. */
class KineTest {
    private var ids = 1L
    private fun file(title: String = "Trip", w: Int = 16, h: Int = 9, body: PbOut.() -> Unit): ByteArray {
        val o = ByteArrayOutputStream(); fun be(v: Int) { for (i in 3 downTo 0) o.write(v ushr (8 * i)) }
        fun chunk(t: String, b: ByteArray) { o.write(t.toByteArray()); be(b.size); o.write(b) }
        o.write(byteArrayOf(0xF3.toByte(), 0x4B, 0x4D, 0xEA.toByte())); be(1); chunk("KHDR", PbOut().int(106, w).int(107, h).str(109, title).done()); chunk("TLIN", PbOut().apply(body).done()); chunk("FTRX", ByteArray(0)); return o.toByteArray()
    }
    private fun PbOut.item(list: Int, type: Int, field: Int, id: Long = ids++, f: PbOut.() -> Unit) = msg(list) { long(1, id); long(2, 7); int(3, type); msg(field, f) }
    private fun PbOut.clip(ms: Int, path: String = "kmm://path-rel/contents/a.mp4", id: Long = ids++, f: PbOut.() -> Unit = {}) = item(1, 1, 4, id) { str(153, path); int(135, ms); int(142, 1920); int(143, 1080); int(168, 100); int(144, 100); f() }
    private fun PbOut.cut(ms: Int = 0, id: String = "none", overlap: Int = 100) = item(1, 2, 5) { str(101, id); int(103, ms); int(105, overlap) }
    private fun PbOut.common(a: Int, b: Int, z: Long = 0, f: PbOut.() -> Unit = {}) = msg(100) { int(100, a); int(101, b); long(105, z); f() }
    private fun PbOut.key(t: Float, x: Float, y: Float, s: Float = 1f, rot: Float = 0f, ease: Int = 1) = msg(108) { float(101, t); float(102, s); float(103, x); float(104, y); float(105, rot); float(107, s); float(108, s); msg(109) { int(101, ease) } }
    private val media: (String) -> Src? = { p -> when { "a.mp4" in p -> Src("/m/a.mp4", "a.mp4", 1920, 1080, 0, 20 * SEC, true, true, 30f); "tall" in p -> Src("/m/tall.jpg", "tall.jpg", 1000, 2000); "song" in p -> Src("/m/song.mp3", "song.mp3", dur = 60 * SEC, audio = true); else -> null } }
    private fun open(b: ByteArray, width: ((TextStyle) -> Float)? = null) = Kine.read(b, "id", 5, media, { null }, width)
    private fun near(a: Float, b: Float, e: Float = .002f) = assertEquals(a, b, e)

    @Test fun canvasAndSettings() {
        val p = open(file("My film", 9, 16) { clip(4000); packed(103, 500, 1500); int(130, 60); msg(135) { bool(1, true); float(2, 1.5f); bool(3, false); float(4, 2f) }; bool(127, true); int(128, 80); int(133, 9); int(134, 16) }).project
        assertEquals("My film", p.name); assertEquals(1080, p.w); assertEquals(1920, p.h); assertEquals(60, p.fps); assertEquals(listOf(500_000L, 1_500_000L), p.markers.map { it.t }); assertEquals(1_500_000L, p.set.aIn); assertEquals(0L, p.set.aOut); assertTrue(p.set.autoVolume); near(.8f, p.set.master)
    }
    @Test fun wideCanvas() { val p = open(file(w = 235, h = 100) { clip(1000) }).project; assertEquals(1080, p.h); assertEquals(2538, p.w) }

    @Test fun trimAndSpeed() {
        val p = open(file { clip(10_000) { int(128, 1000); int(129, 3000) }; cut(); clip(10_000) { int(168, 200) }; cut(); clip(3000, "kmm://color/FF336699") { bool(147, true) } }).project; val (a, b, c) = p.main
        assertEquals(6 * SEC, a.dur); assertEquals(SEC, a.trimIn); assertEquals(Kind.VIDEO, a.kind); assertEquals(5 * SEC, b.dur); near(2f, b.speed); assertEquals(6 * SEC, b.start); assertEquals(Kind.COLOR, c.kind); assertEquals("#336699", c.fill); assertEquals(3 * SEC, c.dur); assertEquals(14 * SEC, p.mainEnd)
    }
    /** Layers sit at absolute times, so every cut has to stay where it was, whatever the transition. */
    @Test fun transitionsKeepTheTimeline() {
        for (overlap in listOf(100, 50, 0)) {
            val p = open(file { clip(4000); cut(1000, "com.nexstreaming.kinemaster.builtin4.transition.clockwipe", overlap); clip(4000); cut(1500, "x.unknownthing", 100); clip(4000) }).project; val m = p.main; val lap = 10_000L * overlap
            assertEquals("clock", m[0].trans!!.id); assertEquals("fade", m[1].trans!!.id); assertEquals(null, m[2].trans); assertEquals(4 * SEC - lap, m[1].start); assertEquals(4 * SEC - lap + 2_500_000, m[2].start); assertEquals(m[2].start + 4 * SEC, p.mainEnd); assertEquals(SEC, m[0].trans!!.dur)
        }
        assertTrue(open(file { clip(4000); cut(1500, "x.unknownthing"); clip(4000) }).notes.any { "transition" in it })
    }
    @Test fun longTransitionBetweenShortClips() { val p = open(file { clip(1000); cut(900, "slideleft"); clip(1000); cut(); clip(1000) }).project; assertEquals(100_000L, p.main[1].start); assertEquals(1_100_000L, p.main[2].start) }

    @Test fun speedRamp() {
        near(1f, Kine.rampSpeed(.5f)); near(.125f, Kine.rampSpeed(0f)); near(16f, Kine.rampSpeed(1f)); near(8.5f, Kine.rampSpeed(.75f))
        val p = open(file { clip(8000) { msg(210) { int(101, 0); floats(102, 0f, .5f, .5f, .5f, 1f, .5f) } }; cut(); clip(1000) }).project; assertEquals(8f * SEC, p.main[0].dur.toFloat(), 40_000f); assertEquals(8 * SEC, p.main[0].srcSpan)
        val q = open(file { clip(8000) { msg(210) { int(101, 0); floats(102, 0f, .25f, .5f, .25f, 1f, .25f) } }; cut(); clip(1000) }).project.main[0]; assertEquals(8 / .5625f * SEC, q.dur.toFloat(), 200_000f); near(.5625f, q.speedAt(q.dur / 2), .01f); assertEquals(4f * SEC, q.srcTime(q.dur / 2).toFloat(), 80_000f)
    }

    @Test fun panAndZoomOfAPhoto() {
        // The left half first, then the whole height in the middle.
        val i = open(file { clip(4000, "kmm://path-rel/contents/b_a.mp4") { bool(147, true); int(108, 0); int(109, 75_000); int(110, 50_000); int(111, 25_000); int(112, 0); int(113, 100_000); int(114, 100_000); int(115, 0) } }).project.main[0]
        assertEquals("fill", i.fit); near(2f, i.v("zoom", 0)); near(-.25f, i.v("zx", 0)); near(0f, i.v("zy", 0)); near(1f, i.v("zoom", i.dur)); near(0f, i.v("zx", i.dur))
        val same = open(file { clip(4000) { int(108, 0); int(109, 100_000); int(110, 100_000); int(111, 0); bool(175, true) } }).project.main[0]; assertEquals("fit", same.fit); assertFalse(same.has("zoom"))
    }
    @Test fun volumeColorAndSound() {
        val i = open(file { clip(4000) { int(144, 150); packed(165, 0, 2000); packed(166, 100, 0); msg(192) { float(1, .5f); float(11, -.5f) }; msg(193) { str(1, "lut_m03"); float(2, .4f) }; int(183, -3); str(188, "Chipmunk"); str(189, "Bass_booster"); str(191, "Cathedral"); bool(148, true); bool(179, true) } }).project.main[0]
        near(1.5f, i.v("vol", 0)); near(0f, i.v("vol", 3 * SEC)); near(.5f, i.p("a.bri")); near(-90f, i.p("a.hue")); assertEquals("mon3", i.lut); near(.4f, i.p("lut")); near(-3f, i.p("pitch")); assertEquals("chipmunk", i.voice); assertEquals("bassup", i.eq); assertEquals("cathedral", i.reverb); assertTrue(i.muted); assertTrue(i.p("a.vig") > 0)
    }

    @Test fun layerPlacement() {
        // A 960 x 540 picture's worth of canvas: full HD at half size on a 1280 x 720 canvas, its middle at a quarter.
        val i = open(file { clip(5000); item(2, 8, 11) { str(101, "a.mp4"); int(109, 1920); int(110, 1080); int(108, 20_000); common(1000, 3000) { int(103, 500); key(0f, 320f, 180f, .5f, 90f) } } }).project.layers.single()
        assertEquals(SEC, i.start); assertEquals(2 * SEC, i.dur); assertEquals(500_000L, i.trimIn); near(-.25f, i.p("x")); near(-.25f, i.p("y")); near(.75f, i.p("scale")); near(90f, i.p("rot"))
    }
    @Test fun croppedLayerKeepsItsPlace() {
        // Left half of the picture: its middle lies a quarter of the picture to the left.
        val i = open(file { clip(5000); item(2, 8, 11) { str(101, "a.mp4"); int(109, 1920); int(110, 1080); common(0, 3000) { bool(135, true); int(132, 2); float(128, -960f); float(129, -540f); float(130, 0f); float(131, 540f); key(0f, 640f, 360f, .5f) } } }).project.layers.single()
        near(.5f, i.p("cr")); near(0f, i.p("cl")); near(-240f / 1280, i.p("x")); near(0f, i.p("y")); assertEquals("ellipse", i.mask.shape)
        // 480 x 540 on a canvas where a half picture fits at 640 x 720
        near(.75f, i.p("scale"))
    }
    @Test fun keyframesAndCurves() {
        val i = open(file { clip(5000); item(2, 7, 9) { str(101, "tall"); common(0, 4000) { key(0f, 0f, 360f, .36f, 0f, 6); key(.5f, 1280f, 360f, .36f, 0f, 8); key(1f, 0f, 360f, .72f) } } }).project.layers.single(); val k = i.keys.getValue("x")
        near(-.5f, i.v("x", 0)); near(.5f, i.v("x", 2 * SEC)); near(-.5f, i.v("x", 4 * SEC)); assertEquals("cb:1,0,0,1", k[0].e); assertTrue(k.size > 10); near(1f, i.v("scale", 0)); near(2f, i.v("scale", 4 * SEC)); assertFalse("rot" in i.keys)
        near(0f, i.v("x", 3 * SEC), .02f)
    }
    @Test fun holdAndCustomCurves() {
        fun at(e: PbOut.() -> Unit, t: Long) = open(file { clip(5000); item(2, 8, 11) { str(101, "a.mp4"); int(109, 1920); int(110, 1080); common(0, 2000) { for (q in 0..1) msg(108) { float(101, q.toFloat()); float(102, 1f); float(103, q * 1280f); float(104, 360f); msg(109, e) } } } }).project.layers.single().v("x", t)
        near(-.5f, at({ int(101, 16) }, 1_900_000)); near(0f, at({ int(101, 17) }, 1_500_000), .04f); near(.25f, at({ int(101, 0); floats(102, 0f, 0f, .5f, .75f, 1f, 1f) }, SEC), .02f)
    }
    @Test fun looksOfALayer() {
        val i = open(file { clip(5000); item(2, 8, 11) { str(101, "a.mp4"); int(109, 1920); int(110, 1080); bool(119, true); int(118, 0xFF00FF00.toInt()); float(120, .8f); float(121, .4f); bool(155, true); int(156, 0x80FF0000.toInt()); float(157, 225f); float(158, .1f)
            common(0, 3000) { int(136, 15); int(121, 128); bool(122, true); int(109, 60); int(110, 500); int(111, 98); int(112, 600); int(113, 89); msg(141) { float(101, 0f); float(102, 192f); float(103, -108f); for (n in 104..109) float(n, 0f) } } } }).project.layers.single()
        assertEquals("multiply", i.blend); near(.502f, i.p("alpha")); near(1f, i.p("fh")); assertEquals(Anim("scaleup", 500_000), i.animIn); assertEquals("wipeu", i.animOut!!.id); assertEquals(600_000L, i.animOut!!.dur); assertEquals("pulse", i.animLoop!!.id); assertEquals(0xFF00FF00.toInt(), i.keyColor); assertTrue(i.p("k.hi") > i.p("k.lo")); near(45f, i.p("s.an")); near(.502f, i.p("s.a")); near(.1f, i.p("c0x")); near(-.1f, i.p("c0y")); assertFalse(i.has("c1x"))
    }
    @Test fun oldAnimationsAndAlphaKeys() {
        val i = open(file { clip(5000); item(2, 8, 11) { str(101, "a.mp4"); common(0, 4000) { int(106, 7); int(107, 800); msg(142) { float(1, 0f); float(2, 0f) }; msg(142) { float(1, 1f); float(2, 1f) } } } }).project.layers.single(); assertEquals("fade", i.animIn!!.id); assertEquals(800_000L, i.animOut!!.dur); assertEquals("floating", i.animLoop!!.id); near(.5f, i.v("alpha", 2 * SEC))
    }
    @Test fun order() { val l = open(file { clip(5000); for (z in listOf(3L, 1L, 2L)) item(2, 8, 11) { str(101, "a.mp4"); common(0, 3000, z) { str(127, "z$z") } } }).project.layers.sortedBy { it.lane }.map { it.name }; assertEquals(listOf("z1", "z2", "z3"), l) }
    @Test fun maskLayers() {
        val p = open(file { clip(5000); item(2, 8, 11) { str(101, "a.mp4"); common(0, 3000, 1) { str(127, "shape"); bool(124, true); int(125, 1); int(126, 4) } }; item(2, 8, 11) { str(101, "a.mp4"); common(500, 3000, 2) { str(127, "inside"); bool(124, true); int(125, 2); int(126, 4) } } }).project; val (a, b) = p.layers.sortedBy { it.lane }; assertEquals(a.id, b.maskBy); assertTrue(a.hidden); assertFalse(b.hidden)
    }

    @Test fun text() {
        val f = file { clip(5000); item(2, 4, 7) { str(101, "Hello\nthere"); int(104, 0xFFFF0000.toInt()); int(122, 2); bool(137, true); bool(105, true); int(106, 0xFF000000.toInt()); bool(114, true); int(115, -1); str(103, "kmm://font/Some Font"); bool(119, true); common(0, 3000) { float(137, .25f); key(0f, 640f, 540f, 2f); key(1f, 640f, 540f, 4f) } } }
        val i = open(f) { 320f / 720 / 1.25f }.project.layers.single(); val t = i.text!!
        assertEquals("Hello\nthere", t.text); assertEquals(2, t.align); assertTrue(t.bold); near(45f, t.shadowAngle); assertEquals(-1, t.outline); assertEquals(Int.MIN_VALUE, t.bg)
        // Our font runs a quarter narrower here, so it is set larger to fill the same width.
        near(45f / 720 * 2 * 1.25f, t.size); near(1f, i.v("scale", 0)); near(2f, i.v("scale", 3 * SEC)); near(.25f, i.p("y")); assertTrue(open(f).notes.any { "Some Font" in it })
    }
    @Test fun captionsKeepTheirWords() {
        fun w(a: Float, b: Float, c: Float) = open(file { clip(9000); item(2, 4, 7) { str(101, "one two"); bool(135, true); int(138, 3); msg(140) { int(1, 0); msg(2) { str(1, "one"); float(2, a); float(3, b) }; msg(2) { str(1, "two"); float(2, b); float(3, c) } }; common(4000, 6000) } }).project.layers.single()
        for (i in listOf(w(0f, .8f, 1.9f), w(0f, 800f, 1900f), w(4000f, 4800f, 5900f))) { assertTrue(i.caption); assertEquals(listOf("one", "two"), i.words.map { it.s }); assertEquals(800_000f, i.words[1].a.toFloat(), 2000f); assertEquals(1_900_000f, i.words[1].b.toFloat(), 2000f); assertEquals("swap", i.animLoop!!.id) }
    }
    @Test fun drawing() {
        val i = open(file { clip(5000); item(2, 6, 10) { msg(1) { int(1, 1); floats(2, 0f, 0f, 640f, 360f); int(3, -1); float(4, 7.2f); int(8, 1) }; msg(1) { int(1, 2) }; msg(1) { int(1, 1); floats(2, 128f, 72f, 1280f, 720f); int(3, 0xFF112233.toInt()); float(4, 7.2f); bool(7, true); int(8, 2); int(10, 3) }; common(0, 3000) { float(137, .1f); key(0f, 640f, 360f) } } }).project.layers.single()
        assertEquals(Kind.DRAW, i.kind); val s = i.strokes.single(); assertEquals("arrow", s.tool); near(.1f, s.pts[0]); near(.1f, s.pts[1]); near(1f, s.pts[2]); near(.01f, s.size); near(1f, i.p("scale"))
    }
    @Test fun soundTiedToAClip() {
        val p = open(file { clip(3000); cut(); clip(3000, id = 99); item(2, 3, 6) { str(112, "kmm://path-rel/contents/song.mp3"); int(106, 60_000); int(101, 500); int(102, 4500); int(107, 2000); int(108, 54_000); long(120, 99); long(121, 7); int(111, 60) }; item(2, 3, 6) { str(112, "song"); int(106, 5000); int(101, 0); int(102, 5000); bool(116, true); bool(128, true); bool(126, true) } }).project; val (a, b) = p.audio
        assertEquals(3_500_000L, a.start); assertEquals(4 * SEC, a.dur); assertEquals(2 * SEC, a.trimIn); near(.6f, a.p("vol")); assertEquals(0L, b.start); assertTrue(b.loop); assertEquals(6 * SEC, b.dur)
    }
    @Test fun missingFilesAndStoreItems() {
        val r = open(file { clip(3000, "content://media/external/video/7") { str(184, "Beach.mp4") }; item(2, 10, 13) { str(101, "kmm://assetitemid/com.shop.weird"); int(103, 2); common(0, 1000) }; item(2, 10, 13) { str(101, "kmm://assetitemid/com.x.mosaic"); int(103, 1); common(0, 1000) }; item(2, 10, 13) { str(101, "zzz"); int(103, 1); common(0, 1000) } })
        val i = r.project.main[0]; assertTrue(i.src!!.uri.startsWith("missing:")); assertEquals("Beach.mp4", i.src!!.name); assertEquals(1920, i.src!!.w); assertEquals("mosaic", r.project.layers.single().fx.single().id); assertTrue(r.notes.any { "Beach.mp4" in it }); assertTrue(r.notes.any { "sticker" in it }); assertTrue(r.notes.any { "effect" in it })
    }
    @Test fun groups() {
        fun g(from: Int) = open(file { clip(9000); msg(2) { long(1, 5); int(3, 11); msg(15) { common(2000, 5000); msg(101) { int(3, 8); msg(11) { str(101, "a.mp4"); common(from, from + 1000) } } } } }).project.layers.single().start
        assertEquals(2_500_000L, g(2500)); assertEquals(2_500_000L, g(500))
    }
    @Test fun titles() { val i = open(file { clip(5000) { str(132, "kmm://assetitemid/com.nexstreaming.kinemaster.16v9.builtin.title.comic"); int(160, 1000); int(161, 3000); msg(194) { int(1, 0); str(2, "text1"); str(3, "BOOM") }; msg(194) { int(1, 1); str(2, "color"); str(3, "#FF0000") } } }).project.main[0]; assertEquals("comic", i.graphic); assertEquals("BOOM", i.graphicText); assertEquals(SEC, i.graphicA); assertEquals(3 * SEC, i.graphicB) }

    // ---- the timeline ----
    /** Sound tied to a clip starts exactly where the original had that clip, so it tells where every cut belongs. */
    private fun PbOut.mark(id: Long) = item(2, 3, 6) { str(112, "song"); int(106, 5000); int(101, 0); int(102, 5000); long(120, id); long(121, 7) }
    @Test fun cutsStayBetweenTwoTransitions() { val p = open(file { clip(4000); cut(1000, "crossfade"); clip(2000); cut(1000, "crossfade"); clip(1500) }).project; assertEquals(listOf(0L, 3 * SEC, 4 * SEC), p.main.map { it.start }); assertEquals(5_500_000L, p.mainEnd) }
    @Test fun cutsStayForAnyMix() {
        val r = java.util.Random(7); repeat(400) { n ->
            val p = open(file { val c = 2 + r.nextInt(9); var last = 0; for (i in 0 until c) { val ms = listOf(34, 60, 120, 500, 1000, 1500, 4000)[r.nextInt(7)]; val id = 1000L + i
                if (i > 0) { val top = minOf(last, ms); if (r.nextInt(4) == 0) cut() else cut(1 + r.nextInt((top - 1).coerceAtLeast(1)), "crossfade", listOf(100, 50, 0, 73)[r.nextInt(4)]) }
                when (r.nextInt(4)) { 0 -> { clip(ms, "kmm://color/FF336699", id) { bool(147, true) }; last = ms }; 1 -> { val v = listOf(50, 150, 333, 1600)[r.nextInt(4)]; clip(ms, id = id) { int(168, v) }; last = ms * 100 / v }; 2 -> { clip(ms, id = id) { msg(210) { int(101, 1 + r.nextInt(7)) } }; last = ms / 16 }; else -> { clip(ms, id = id); last = ms } }; mark(id) } }).project
            val at = p.audio.map { it.start }; assertEquals("run $n", at.zipWithNext().fold(listOf(0L)) { l, (_, b) -> l + maxOf(b, l.last() + 1) }.takeIf { at.zipWithNext().all { (a, b) -> b > a } } ?: p.main.map { it.start }, p.main.map { it.start }); assertSame(p, p.laidOut())
        }
    }
    @Test fun rampsPlayTheWholeClip() { for (k in 1..7) { val i = open(file { clip(8000) { msg(210) { int(101, k) } }; cut(); clip(1000) }).project.main[0]; assertEquals("ramp $k", i.dur.toFloat(), SpeedMap(i.curve, i.span).total.toFloat(), i.dur * .002f) } }
    @Test fun layerThatStartsBeforeTheProject() {
        val i = open(file { clip(9000); item(2, 8, 11) { str(101, "a.mp4"); int(109, 1920); int(110, 1080); int(115, 200); common(-1000, 3000) { int(103, 500); int(109, 50); int(110, 400); key(0f, 0f, 360f); key(1f, 1280f, 360f) } } }).project.layers.single()
        assertEquals(0L, i.start); assertEquals(3 * SEC, i.dur); assertEquals(2_500_000L, i.trimIn); near(-.25f, i.v("x", 0)); near(0f, i.v("x", SEC)); near(.5f, i.v("x", 3 * SEC)); assertEquals(null, i.animIn)
    }
    @Test fun soundThatStartsBeforeTheProject() { val i = open(file { clip(3000, id = 9); item(2, 3, 6) { str(112, "song"); int(106, 60_000); int(101, -500); int(102, 1500); int(108, 58_000); int(140, 100); packed(123, 0, 1000); packed(124, 100, 0); long(120, 9); long(121, 7) } }).project.audio.single(); assertEquals(0L, i.start); assertEquals(1_500_000L, i.dur); assertEquals(500_000L, i.trimIn); near(.5f, i.v("vol", 0)) }

    // ---- placement ----
    /** Middle and size of what a picture layer shows, in the units of a 1280 x 720 canvas, worked out the way the renderer places its corners. */
    private fun box(i: Item, t: Long): FloatArray {
        val fw = 1 - i.v("cl", t) - i.v("cr", t); val fh = 1 - i.v("ct", t) - i.v("cb", t); val color = i.kind == Kind.COLOR; val sw = (i.src?.dw ?: 1) * fw; val sh = (i.src?.dh ?: 1) * fh; val k = minOf(1280 / sw, 720 / sh)
        val w = (if (color) 1280f else sw * k) * i.v("scale", t) * i.v("sx", t); val h = (if (color) 720f else sh * k) * i.v("scale", t) * i.v("sy", t); val a = Math.toRadians(i.v("rot", t).toDouble()); val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat(); val px = i.v("px", t) * w; val py = i.v("py", t) * h
        return floatArrayOf(640 + i.v("x", t) * 1280 + px - (px * c - py * s), 360 + i.v("y", t) * 720 + py - (px * s + py * c), w, h)
    }
    private fun at(x: Float, y: Float, w: Float, h: Float, b: FloatArray) = assertArrayEquals(floatArrayOf(x, y, w, h), b, 1.5f)
    private fun layer(f: PbOut.() -> Unit) = open(file { clip(5000); item(2, 8, 11) { str(101, "a.mp4"); int(109, 1920); int(110, 1080); common(0, 4000, 0, f) } }).project.layers.single()
    private fun PbOut.crop(l: Float, t: Float, r: Float, b: Float) { float(128, l); float(129, t); float(130, r); float(131, b) }
    private fun PbOut.wide(t: Float, sx: Float, sy: Float, rot: Float = 0f) = msg(108) { float(101, t); float(102, sx); float(103, 640f); float(104, 360f); float(105, rot); float(107, sx); float(108, sy) }

    @Test fun croppedLayerTurnsAroundThePicture() {
        // The left half, 240 units left of the middle at half size, goes over the top to the right.
        val i = layer { crop(-960f, -540f, 0f, 540f); key(0f, 640f, 360f, .5f); key(1f, 640f, 360f, .5f, 180f) }; at(400f, 360f, 480f, 540f, box(i, 0)); at(640f, 120f, 480f, 540f, box(i, 2 * SEC)); at(880f, 360f, 480f, 540f, box(i, 4 * SEC)); at(470.3f, 190.3f, 480f, 540f, box(i, SEC))
        val still = layer { crop(-960f, -540f, 0f, 540f); key(0f, 640f, 360f, .5f, 90f) }; at(640f, 120f, 480f, 540f, box(still, 0)); assertFalse(still.has("px"))
    }
    @Test fun widthAndHeightGrowOnTheirOwn() { val i = layer { wide(0f, .5f, .5f); wide(1f, 1f, .5f) }; at(640f, 360f, 960f, 540f, box(i, 0)); at(640f, 360f, 1440f, 540f, box(i, 2 * SEC)); at(640f, 360f, 1920f, 540f, box(i, 4 * SEC)) }
    @Test fun croppedLayerWithoutKeyframes() = at(160f, 360f, 960f, 1080f, box(layer { crop(-960f, -540f, 0f, 540f); float(137, 1.5f); float(138, 1.5f) }, 0))
    @Test fun trackedCropGrowsAroundThePicture() {
        val i = layer { crop(-960f, -540f, 0f, 540f); key(0f, 640f, 360f, .5f); for (q in 0..40) msg(143) { int(1, q * 100); float(2, q * 2f); float(3, 0f); float(4, 1 + q / 40f); float(5, 1 + q / 40f) } }; at(400f, 360f, 480f, 540f, box(i, 0)); at(640 + 80 - 480f, 360f, 960f, 1080f, box(i, 4 * SEC))
    }
    @Test fun croppedColor() { val i = open(file { clip(5000); item(2, 7, 9) { str(101, "kmm://color/FF00FF00"); common(0, 3000) { crop(-160f, -90f, 0f, 90f); key(0f, 640f, 360f, 2f) } } }).project.layers.single(); at(480f, 360f, 320f, 360f, box(i, 0)); assertFalse(i.has("cr")) }
    /** In place of an overlay of 600 x 200 units: a wide sticker of ours fills it, a square one keeps its shape. */
    @Test fun stickersFitTheirPlace() { for ((name, a, w) in listOf(Triple("subscribe", 3f, 600f), Triple("crown", 1f, 200f), Triple("phone", .5f, 100f))) {
        val i = Kine.read(file { clip(5000); item(2, 10, 13) { str(101, "com.shop.$name"); common(0, 3000) { float(137, 600f / 1280); float(138, 200f / 720); key(0f, 640f, 360f) } } }, "id", 5, media, aspect = { a }).project.layers.single(); val h = 720 * .32f * i.v("scale", 0); near(w, h * a, .5f); assertFalse(i.has("sy")) } }
    @Test fun layerWithoutASize() { val i = open(file { clip(5000); item(2, 8, 11) { str(101, "a.mp4"); common(0, 3000) { key(0f, 640f, 360f, .5f) } } }).project.layers.single(); at(640f, 360f, 960f, 540f, box(i, 0)) }
    /** Whoever finds the picture later gets it in its own shape. */
    @Test fun missingPortraitPhotoKeepsItsShape() { val i = open(file { clip(5000); item(2, 7, 9) { str(101, "content://media/external/images/7"); common(0, 3000) { float(137, 360f / 1280); float(138, 640f / 720); key(0f, 640f, 360f) } } }).project.layers.single(); at(640f, 360f, 360f, 640f, box(i, 0)); assertFalse(i.has("sy")); assertEquals(.5625f, i.src!!.dw / i.src!!.dh.toFloat(), .01f); assertEquals(1f, i.v("scale", 0) * 720 / 640, .01f) }
    @Test fun tightPanAndZoom() { val i = open(file { clip(4000) { int(108, 45_000); int(109, 55_000); int(110, 55_000); int(111, 45_000); bool(175, true) } }).project.main[0]; near(10f, i.p("zoom"), .01f) }
    @Test fun opacityInASingleKeyframe() { near(.5f, layer { msg(108) { float(101, 0f); float(102, 1f); float(103, 640f); float(104, 360f); float(106, .5f) } }.p("alpha")) }

    // ---- sound ----
    @Test fun volumeLinesReachPastTheEnd() { val i = open(file { clip(8000) { int(129, 4000); packed(165, 0, 2000, 8000); packed(166, 100, 100, 0) }; cut(); clip(1000) }).project.main[0]; assertEquals(4 * SEC, i.dur); near(.667f, i.v("vol", 4 * SEC), .01f) }
    @Test fun trackVolume() {
        fun v(f: PbOut.() -> Unit) = open(file { clip(5000); msg(3) { int(1, 4); int(102, 50) }; msg(2) { long(1, 5); int(14, 4); msg(6) { str(112, "song"); int(106, 5000); int(102, 5000); f() } } }).project.audio.single().v("vol", 0)
        near(.5f, v { }); near(.4f, v { int(111, 80) }); near(.4f, v { int(111, 80); packed(123, 0, 2000); packed(124, 100, 0) })
    }

    // ---- names and notes ----
    @Test fun wordsInsideOtherWords() {
        fun fx(n: String) = open(file { clip(3000); item(2, 9, 12) { str(101, "kmm://assetitemid/com.nexstreaming.kinemaster.basic.effect.$n"); common(0, 1000) } }).project.layers.singleOrNull()?.fx?.single()?.id
        fun st(n: String) = open(file { clip(3000); item(2, 10, 13) { str(101, "kmm://assetitemid/com.nexstreaming.kinemaster.sticker.$n"); common(0, 1000) } }).project.layers.singleOrNull()?.sticker
        fun tr(n: String) = open(file { clip(3000); cut(500, "com.nexstreaming.kinemaster.builtin4.transition.$n"); clip(3000) }).project.main[0].trans!!.id
        fun vo(n: String) = open(file { clip(3000) { str(188, n) } }).project.main[0].voice
        assertEquals("bw", fx("grayscale")); assertEquals("super8", fx("filmgrain")); assertEquals("rays", fx("lightray")); assertEquals("rain", fx("lightrain")); assertEquals("edges", fx("glowedge")); for (n in listOf("train", "theater", "restarting", "knowledge", "spray")) assertEquals(n, null, fx(n))
        assertEquals("rec", st("rec_button")); assertEquals("cloudr", st("rain")); assertEquals("star", st("goldstar")); assertEquals("arrowr", st("downarrow")); assertEquals("live", st("videolive")); for (n in listOf("rectangle", "crystal", "olive", "starter", "microphone", "narrow", "train", "glove", "directional")) assertEquals(n, null, st(n))
        assertEquals("spin", tr("spin.counterclockwise")); assertEquals("clock", tr("clockwipe")); assertEquals("inkwipe", tr("inkdrop")); assertEquals("fade", tr("blink")); assertEquals("fade", tr("discover"))
        assertEquals("woman", vo("Woman")); assertEquals("man", vo("Man")); assertEquals("", vo("Romance")); assertEquals("robot", vo("com.nexstreaming.kinemaster.voice.robot"))
    }
    @Test fun countsInTheNotes() {
        val n = open(file { clip(1000, "content://media/external/video/7") { str(184, "Clip.mp4") }; cut(); clip(1000, "content://media/external/video/8") { str(184, "Clip.mp4") }; cut(); clip(1000, "content://media/external/video/8") { str(184, "Clip.mp4"); str(132, "com.shop.unheardof") }; msg(2) { long(1, 77); int(3, 12); msg(16) { int(1, 1) } } }).notes
        assertTrue("$n", n.any { it.startsWith("2 files are not") }); assertTrue("$n", n.none { "title" in it }); assertTrue("$n", "1 item could not be read." in n)
    }
    @Test fun clipNamedByItsRange() { val asked = ArrayList<String>(); Kine.read(file { item(1, 1, 4) { int(135, 1000); msg(190) { str(1, "kmm://path-rel/contents/a.mp4"); long(3, 0) } } }, "id", 5, { asked += it; media(it) }); assertEquals(listOf("kmm://path-rel/contents/a.mp4"), asked) }
    @Test fun soundWithoutAClipStaysPut() { val p = open(file { for (k in 0..1) msg(1) { msg(4) { str(153, "a.mp4"); int(135, 3000) } }; msg(2) { msg(6) { str(112, "song"); int(106, 9000); int(101, 500); int(102, 1500); int(108, 8000) } } }).project; assertEquals(3 * SEC, p.main[1].start); assertEquals(500_000L, p.audio.single().start) }

    // ---- hostile files ----
    private var wild: java.util.Random? = null
    private val ints = intArrayOf(Int.MIN_VALUE, Int.MAX_VALUE, -1, 0, 1, 100_000, 33, -40_000); private val floats = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, 1e30f, -1e30f, 1e-30f, 0f, -1f, 1000f)
    private fun hit() = wild?.nextInt(25) == 0
    private fun PbOut.i(vararg v: Int) { for (k in v.indices step 2) int(v[k], if (hit()) ints[wild!!.nextInt(ints.size)] else v[k + 1]) }
    private fun PbOut.f(vararg v: Float) { for (k in v.indices step 2) float(v[k].toInt(), if (hit()) floats[wild!!.nextInt(floats.size)] else v[k + 1]) }
    private fun PbOut.lay(z: Int, e: Boolean = true) = msg(100) { i(100, 500, 101, 3500, 103, 200, 104, 100, 105, z, 109, 80, 110, 700, 111, 52, 112, 700, 113, 64, 121, 200, 124, 1, 125, 1 + z % 2, 126, 1, 132, 3, 135, 1, 136, z, 122, 1); if (z % 3 > 0) f(128f, -300f, 129f, -200f, 130f, 500f, 131f, 300f, 133f, 20f); f(137f, .7f, 138f, .5f); if (z == 5) i(116, 2, 120, 300)
        if (e) for (k in 0..2) { msg(108) { f(101f, k / 2f, 102f, 1f + k, 103f, 200f * k, 104f, 360f, 105f, 90f * k, 106f, .5f, 107f, 1f + k, 108f, 1f); msg(109) { i(101, k * 6); floats(102, 0f, 0f, .5f, .8f, 1f, 1f) } }; msg(141) { f(101f, k / 2f, 102f, 10f, 105f, -30f) }; msg(142) { f(1f, k / 2f, 2f, .3f * k) }; msg(143) { i(1, 500 + k * 900); f(2f, 4f, 3f, 5f, 4f, 1.2f, 5f, 1.1f) } } }
    private fun PbOut.colors(one: Int, keys: Int, filter: Int, fk: Int) { msg(one) { f(1f, .5f, 11f, .2f) }; for (k in 0..1) { msg(keys) { f(1f, k.toFloat()); msg(2) { f(3f, k - .5f) }; msg(3) { i(101, 9) } }; msg(fk) { f(1f, k.toFloat()); msg(2) { str(1, "lut_b04"); f(2f, .5f) } } }; msg(filter) { str(1, "lut_w04"); f(2f, .5f) } }
    /** A bit of everything the reader knows. */
    private fun rich() = file { ids = 1; i(111, 1, 130, 30, 133, 16, 134, 9, 127, 1, 128, 90, 124, 3000, 125, 3000, 137, 900); packed(103, 100, 900); msg(135) { bool(1, true); f(2f, 1f); bool(3, true); f(4f, 1f) }; msg(3) { i(1, 1, 100, 1, 102, 70, 107, 200) }
        item(1, 1, 4) { str(153, "a.mp4"); i(135, 9000, 128, 500, 129, 700, 142, 1920, 143, 1080, 144, 90, 168, 150, 124, 90, 116, 0, 117, 90_000, 118, 80_000, 119, 20_000, 120, 10_000, 121, 100_000, 122, 90_000, 123, 0, 180, -50, 181, 100, 182, 60, 183, 3, 201, 1, 206, 1, 207, 40, 160, 100, 161, 900); str(132, "comic"); msg(194) { int(1, 0); str(3, "Hey") }; packed(165, 0, 900, 4000); packed(166, 100, 20, 60); colors(192, 208, 193, 209); str(188, "robot"); str(189, "pop"); str(191, "hall") }
        item(1, 2, 5) { str(101, "cube"); i(103, 900, 105, 60) }; item(1, 1, 4) { str(153, "tall"); bool(147, true); i(135, 3000, 108, 0, 109, 80_000, 110, 60_000, 111, 10_000, 112, 30_000, 113, 90_000, 114, 100_000, 115, 30_000) }; item(1, 2, 5) { str(101, "fade"); i(103, 700, 105, 100) }; item(1, 1, 4) { str(153, "a.mp4"); i(135, 5000, 168, 100); msg(210) { i(101, 0); floats(102, 0f, .2f, .5f, .9f, 1f, .4f) } }
        item(2, 8, 11) { str(101, "a.mp4"); i(108, 9000, 109, 1920, 110, 1080, 114, 80, 115, 200, 118, 5, 119, 1, 144, 1, 151, 1, 152, 9, 155, 1, 156, 9, 161, 1, 162, 9); f(120f, .7f, 121f, .4f, 153f, .2f, 157f, 200f, 158f, .1f, 160f, .1f, 163f, .1f); msg(150) { str(1, "blur") }; colors(136, 148, 137, 149); lay(1) }
        for (z in 2..6) item(2, 7, 9) { str(101, if (z == 4) "kmm://color/FF00FF00" else "tall"); lay(z); colors(116, 123, 117, 124); i(109, 1, 108, 77, 126, 1, 130, 1, 136, 1); f(110f, .8f, 111f, .3f) }
        item(2, 4, 7) { str(101, "Hello there"); i(104, -1, 105, 1, 106, 5, 110, 1, 111, 9, 114, 1, 115, 7, 117, 1, 119, 1, 122, 1, 135, 1, 138, 3, 139, 500); packed(118, 1, 2); f(123f, 200f, 124f, .1f, 126f, .1f, 128f, .2f, 131f, .1f, 132f, .1f, 134f, .1f); msg(140) { for (k in 0..1) msg(2) { str(1, "w$k"); f(2f, k.toFloat(), 3f, k + .8f) } }; lay(7) }
        item(2, 6, 10) { for (t in 2..12) msg(104) { i(1, t, 2, 9, 3, 2); msg(4) { f(1f, 5f, 2f, 9f) }; msg(4) { f(1f, 500f, 2f, 90f) }; f(5f, 1280f, 6f, 720f) }; lay(8) }; item(2, 6, 10) { msg(1) { i(1, 1, 3, 9, 8, 1, 9, 3); f(4f, 9f); floats(2, 1f, 2f, 300f, 400f) }; lay(9) }
        item(2, 10, 13) { str(101, "crown"); i(103, 2); lay(10) }; item(2, 9, 12) { str(101, "blur"); lay(11) }; item(2, 5, 8) { i(101, 1, 102, 9); lay(12) }; msg(2) { long(1, 9); msg(15) { lay(0, false); for (k in 0..1) msg(101) { msg(9) { str(101, "tall"); lay(13 + k) } } } }
        item(2, 3, 6) { str(112, "song"); i(101, 200, 102, 3000, 106, 60_000, 107, 100, 108, 900, 111, 80, 116, 1, 128, 1, 140, 120, 14, 1); packed(123, 0, 500); packed(124, 90, 10); long(120, 1); long(121, 7) } }
    @Test fun wildValues() {
        val whole = open(rich()) { .5f }; assertEquals(whole.notes.toString(), 14, whole.project.layers.size); assertTrue(whole.notes.toString(), whole.notes.none { "read" in it })
        for (seed in 0 until 600) { wild = java.util.Random(seed.toLong()); val b = rich(); wild = null
            try { val r = open(b) { t -> t.text.length * t.size / 2 }; val p = r.project; assertTrue("seed $seed ${r.notes}", r.notes.none { "read" in it }); assertSame(p, p.laidOut()); assertEquals(3, p.main.size); for (i in p.all) { assertTrue("seed $seed", i.dur > 0 && i.start >= 0 && i.trimIn >= 0); assertTrue("seed $seed", i.props.values.all { it.isFinite() } && i.keys.values.all { l -> l.all { it.v.isFinite() } && l.zipWithNext().all { (x, y) -> x.t <= y.t } }) } } catch (e: IllegalStateException) { fail("seed $seed ${e.message}") } catch (e: AssertionError) { throw e } catch (e: Throwable) { throw AssertionError("seed $seed $e ${e.stackTrace.take(3)}") } }
    }
    private fun quick(what: String, f: () -> ByteArray) { val b = f(); val t = System.nanoTime(); try { open(b) } catch (e: IllegalStateException) { assertTrue(what, e.message!!.startsWith("This project")) }; val ms = (System.nanoTime() - t) / 1_000_000; println("$what: $ms ms, ${b.size / 1000} kB"); assertTrue("$what took $ms ms", ms < 5000) }
    @Test(timeout = 30_000) fun hugeProjectsEnd() {
        quick("layers on top of each other") { file { clip(5000); for (z in 0 until 4000) item(2, 8, 11) { str(101, "a.mp4"); common(0, 3000, z.toLong()) } } }
        quick("masks") { file { clip(5000); for (z in 0 until 6000) item(2, 8, 11) { str(101, "a.mp4"); common(z * 10, z * 10 + 9) { bool(124, true); int(125, 1 + z % 2); int(126, 1) } } } }
        quick("sounds") { file { clip(5000); for (z in 0 until 4000) item(2, 3, 6) { str(112, "song"); int(106, 5000); int(102, 5000) } } }
        quick("keyframes") { file { clip(5000); item(2, 8, 11) { str(101, "a.mp4"); common(0, 3_000_000) { for (k in 0 until 40_000) msg(108) { float(101, k / 40_000f); float(103, k % 7f); float(104, k % 5f); msg(109) { int(101, 8) } } } } } }
        quick("tiny items") { file { clip(5000); val b = PbOut().msg(8) { msg(100) { } }.done(); repeat(100_000) { bytes(2, b) } } }
        quick("tiny clips") { file { val b = PbOut().msg(4) { }.done(); repeat(100_000) { bytes(1, b) } } }
        quick("points") { file { clip(5000); item(2, 6, 10) { msg(1) { int(1, 1); bytes(2, ByteArray(8_000_000)) }; common(0, 3000) } } }
        quick("one number after another") { file { clip(5000); bytes(103, ByteArray(8_000_000)) } }
        quick("empty fields") { file { clip(5000); item(2, 8, 11) { str(101, "a.mp4"); val z = ByteArray(8_000_000) { k -> if (k % 2 == 0) 8 else 0 }; bytes(100, z) } } }
        quick("a very long name") { file { clip(5000); item(2, 9, 12) { str(101, "x".repeat(4_000_000)); common(0, 1000) } } }
    }
    @Test fun oneBadLayerInAGroup() {
        val r = open(file { clip(9000); msg(2) { long(1, 5); int(3, 11); msg(15) { common(1000, 5000); for (k in 0..2) msg(101) { msg(11) { str(101, "a.mp4"); if (k == 1) bytes(100, byteArrayOf(8)) else common(2000 + k, 3000) } } } } }); assertEquals(2, r.project.layers.size); assertTrue("1 item could not be read." in r.notes)
    }
    @Test fun damagedFilesFailCleanly() {
        val b = file { clip(4000); cut(500, "fade"); clip(3000); item(2, 4, 7) { str(101, "x"); common(0, 900) { key(0f, 1f, 2f) } } }; val r = java.util.Random(4)
        assertThrows(IllegalStateException::class.java) { open(ByteArray(40)) }
        repeat(3000) { val c = b.copyOf(if (it % 3 == 0) r.nextInt(b.size) else b.size); repeat(1 + it % 4) { if (c.isNotEmpty()) c[r.nextInt(c.size)] = r.nextInt().toByte() }; try { open(c).project.let { p -> p.laidOut(); p.all.forEach { i -> assertTrue(i.dur > 0 && i.start >= 0); i.v("x", i.dur / 2) } } } catch (e: IllegalStateException) { } }
    }
}
