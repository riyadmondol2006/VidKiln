package com.riyadm.vidkiln

import com.riyadm.vidkiln.model.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class ModelTest {
    private fun vid(id: String, dur: Long = 4 * SEC, src: Long = 10 * SEC) = Item(id = id, kind = Kind.VIDEO, dur = dur, src = Src("x", dur = src, video = true, audio = true))
    private fun proj(vararg i: Item) = Project(main = i.toList()).laidOut()

    @Test fun transitionsOverlapClips() {
        val p = proj(vid("a").copy(trans = Trans("fade", SEC)), vid("b"))
        assertEquals(3 * SEC, p.main[1].start); assertEquals(7 * SEC, p.dur)
        assertNull("last clip cannot hold a transition", proj(vid("a").copy(trans = Trans("fade"))).main[0].trans)
    }
    @Test fun splitKeepsSourceContinuity() {
        val (p, id) = Edit.split(proj(vid("a").copy(trimIn = SEC, speed = 2f)), "a", SEC)
        assertEquals(2, p.main.size); assertEquals(id, p.main[1].id); assertEquals(3 * SEC, p.main[1].trimIn); assertEquals(4 * SEC, p.dur)
    }
    @Test fun splitCurvePreservesTimeMapping() {
        val p0 = Edit.setCurve(proj(vid("a")), "a", listOf(CurvePt(0f, 1f), CurvePt(.5f, 4f), CurvePt(1f, .5f)))
        val a = p0.main[0]; val t = a.dur / 3; val (p, _) = Edit.split(p0, "a", t)
        assertTrue(abs(p.main[1].trimIn - a.srcTime(t)) < 2000)
        for (k in 1..9) { val r = (a.dur - t) * k / 10; assertTrue("k=$k", abs(p.main[1].srcTime(r) - a.srcTime(t + r)) < 90_000) }
    }
    @Test fun curveDurationIsIntegral() {
        val p = Edit.setCurve(proj(vid("a")), "a", listOf(CurvePt(0f, 2f), CurvePt(1f, 2f)))
        assertTrue(abs(p.dur - 2 * SEC) < 1000); assertTrue(abs(p.main[0].srcTime(SEC) - 2 * SEC) < 1000)
        val back = Edit.setSpeed(p, "a", 1f); assertEquals(4 * SEC, back.dur)
    }
    @Test fun keyframesSurviveTrimAndSplit() {
        val it = vid("a").copy(keys = mapOf("x" to listOf(Key(0, 0f), Key(4 * SEC, 1f))))
        val (p, _) = Edit.split(proj(it), "a", 2 * SEC)
        assertEquals(.25f, p.main[0].v("x", SEC), 1e-3f); assertEquals(.5f, p.main[1].v("x", 0), 1e-3f); assertEquals(.75f, p.main[1].v("x", SEC), 1e-3f)
        val l = Edit.dragLeft(proj(it), "a", SEC); assertEquals(.25f, l.main[0].v("x", 0), 1e-3f); assertEquals(SEC, l.main[0].trimIn)
    }
    @Test fun layersFollowTheirClipUnlessPinned() {
        val p = proj(vid("a"), vid("b")).copy(layers = listOf(Item(id = "t", kind = Kind.TEXT, start = 5 * SEC, dur = SEC), Item(id = "q", kind = Kind.TEXT, start = 5 * SEC, dur = SEC, lane = 1, pinned = true)))
        val n = Edit.trimRight(p, "a", 2 * SEC)
        assertEquals(3 * SEC, n.find("t")!!.start); assertEquals(5 * SEC, n.find("q")!!.start)
        val d = Edit.delete(p, setOf("a")); assertEquals(SEC, d.find("t")!!.start)
    }
    @Test fun trimLimits() {
        val p = proj(vid("a", 4 * SEC, 5 * SEC)); assertEquals(5 * SEC, Edit.dragRight(p, "a", 60 * SEC).dur); assertEquals(p, Edit.dragLeft(p, "a", -SEC))
        assertEquals(Edit.MIN, Edit.dragRight(p, "a", -60 * SEC).dur)
    }
    @Test fun lanesNeverOverlap() {
        var p = Project(); repeat(6) { p = Edit.addLayer(p, Item(kind = Kind.TEXT, start = it * SEC / 2, dur = 2 * SEC)) }
        p = Edit.moveBy(p, setOf(p.layers[0].id, p.layers[3].id), 700_000)
        for (a in p.layers) for (b in p.layers) if (a.id != b.id && a.lane == b.lane) assertTrue(a.end <= b.start || b.end <= a.start)
    }
    @Test fun groupRoundTrip() {
        val p = Project(layers = listOf(Item(id = "a", kind = Kind.TEXT, start = SEC, dur = SEC), Item(id = "b", kind = Kind.STICKER, start = 2 * SEC, dur = SEC, lane = 1)))
        val (g, id) = Edit.group(p, setOf("a", "b")); assertEquals(1, g.layers.size); assertEquals(2 * SEC, g.find(id)!!.dur)
        val u = Edit.ungroup(g, id!!); assertEquals(setOf(SEC, 2 * SEC), u.layers.map { it.start }.toSet())
    }
    @Test fun cutRangesClosesGaps() {
        val p = Edit.cutRanges(proj(vid("a", 10 * SEC)), "a", listOf(SEC..2 * SEC, 5 * SEC..6 * SEC))
        assertEquals(listOf(0L, 2 * SEC, 6 * SEC), p.main.map { it.trimIn }); assertEquals(8 * SEC, p.dur)
    }
    @Test fun cloneRemapsEffectParameters() {
        val it = Item(kind = Kind.VIDEO, fx = listOf(Fx("blur", "u1")), props = mapOf("fx.u1.r" to .4f)); val c = with(Edit) { it.cloned() }
        assertEquals(.4f, c.props["fx.${c.fx[0].uid}.r"]); assertNotEquals("u1", c.fx[0].uid)
    }
    @Test fun jsonRoundTripAndHistory() {
        val p = proj(vid("a").copy(text = TextStyle("হ্যালো"), fx = listOf(Fx("blur")), keys = mapOf("x" to listOf(Key(5, 1f, "back")))), vid("b"))
        assertEquals(p, Project.parse(p.encode()))
        val h = History(p); h.push("Move", p.copy(name = "1"), "m"); h.push("Move", p.copy(name = "2"), "m"); assertEquals("2", h.now.name); assertEquals(p, h.undo()); assertEquals("2", h.redo().name)
        val back = History(h.now, History.decode(h.encode())); assertTrue(back.canUndo); assertEquals(p, back.undo())
    }
    @Test fun easingEndpoints() { for (n in Ease.presets.keys + "cb:0.2,1.4,0.6,1") { assertEquals(n, 0f, Ease.eval(n, 0f), 0f); assertEquals(n, 1f, Ease.eval(n, 1f), 0f); assertTrue(n, Ease.eval(n, .5f).isFinite()) } }
    @Test fun subtitles() {
        val c = Subs.parse("\uFEFF1\r\n00:00:01,500 --> 00:00:03,000\r\n<i>Hello</i>\r\nworld\r\n\r\n2\r\n01:02:03.004 --> 01:02:04.005\r\nBye\r\n")
        assertEquals(2, c.size); assertEquals("Hello\nworld", c[0].text); assertEquals(1_500_000L, c[0].a); assertEquals(3723_004_000L, c[1].a)
        assertEquals(c, Subs.parse(Subs.srt(c))); assertEquals(c, Subs.parse(Subs.vtt(c)))
    }
    @Test fun cubeParsing() {
        val s = StringBuilder("TITLE \"t\"\nLUT_3D_SIZE 2\n"); for (b in 0..1) for (g in 0..1) for (r in 0..1) s.append("${1 - r} $g $b\n")
        val c = Cube.parse(s.toString()); assertEquals(2, c.n); assertEquals(255, c.data[0].toInt() and 255); assertEquals(0, c.data[3].toInt() and 255)
        assertThrows(IllegalArgumentException::class.java) { Cube.parse("hello") }
    }
    @Test fun mergeProjects() {
        val p = Edit.merge(proj(vid("a")), proj(vid("a")).copy(layers = listOf(Item(id = "t", kind = Kind.TEXT, start = SEC)))); assertEquals(8 * SEC, p.mainEnd); assertEquals(5 * SEC, p.layers[0].start); assertEquals(2, p.main.map { it.id }.toSet().size)
    }

    // ---- regressions ----
    private fun txt(id: String, start: Long, dur: Long = SEC, lane: Int = 0) = Item(id = id, kind = Kind.TEXT, start = start, dur = dur, lane = lane, text = TextStyle(id))
    private fun clash(p: Project) = listOf(p.layers, p.audio).any { l -> l.any { a -> l.any { b -> a.id != b.id && a.lane == b.lane && a.start < b.end && b.start < a.end } } }
    private fun caption() = Project(layers = listOf(Item(id = "c", kind = Kind.TEXT, caption = true, dur = 3 * SEC, text = TextStyle("one two\nthree"), words = listOf(Word(0, SEC, "one"), Word(SEC, 2 * SEC, "two"), Word(2 * SEC, 3 * SEC, "three")))))

    @Test fun stretchingAnItemNeverCoversItsNeighbour() {
        val p = proj(vid("v")).copy(layers = listOf(txt("a", 0), txt("b", 2 * SEC)))
        val r = Edit.dragRight(p, "a", 3 * SEC); assertFalse(clash(r)); assertEquals(4 * SEC, r.find("a")!!.dur); assertFalse(clash(Edit.dragLeft(p, "b", -2 * SEC)))
        assertEquals("a trim that hits nothing keeps lanes and order", p.layers.map { it.id to it.lane }, Edit.dragRight(p, "a", SEC / 2).layers.map { it.id to it.lane })
    }
    @Test fun deletingAClipKeepsTheSpacingOfItsOverlays() {
        val one = proj(vid("v")).copy(layers = listOf(txt("a", 0), txt("b", SEC), txt("c", 2 * SEC))); assertEquals(listOf(0L, SEC, 2 * SEC), Edit.delete(one, setOf("v")).layers.map { it.start })
        val p = proj(vid("v"), vid("w"), vid("x")).copy(layers = listOf(txt("a", 4 * SEC), txt("b", 5 * SEC), txt("c", 6 * SEC))); assertEquals(listOf(4 * SEC, 5 * SEC, 6 * SEC), Edit.delete(p, setOf("w")).layers.map { it.start })
    }
    @Test fun musicFromTheStartStaysThere() {
        val p = proj(vid("a"), vid("b"), vid("c")).copy(audio = listOf(Item(id = "m", kind = Kind.AUDIO, dur = 12 * SEC), Item(id = "v", kind = Kind.AUDIO, start = SEC, dur = SEC, lane = 1)))
        val r = Edit.reorder(p, "a", 2); assertEquals(0L, r.find("m")!!.start); assertEquals("a voice on the clip follows it", 9 * SEC, r.find("v")!!.start)
        assertEquals(0L, Edit.addMain(p, listOf(vid("n")), 0).find("m")!!.start)
    }
    @Test fun groupingMainClipsKeepsOverlaysInPlace() {
        val p = proj(vid("a"), vid("b").copy(trans = Trans("fade", SEC)), vid("c")).copy(layers = listOf(txt("t", SEC), txt("u", 5 * SEC), txt("z", 9 * SEC)))
        val (g, id) = Edit.group(p, setOf("a", "b")); assertEquals(p.mainEnd, g.mainEnd); assertEquals("fade", g.find(id)!!.trans?.id)
        for (k in listOf("t", "u", "z")) assertEquals(k, p.find(k)!!.start, g.find(k)!!.start)
        val u = Edit.ungroup(g, id!!); assertEquals(p.main.map { it.id to it.start }, u.main.map { it.id to it.start }); assertEquals("fade", u.find("b")!!.trans?.id); for (k in listOf("t", "u", "z")) assertEquals(k, p.find(k)!!.start, u.find(k)!!.start)
    }
    @Test fun groupedLayersStayOnTheirClip() {
        val p = proj(vid("a"), vid("b"), vid("c")).copy(layers = listOf(txt("t", 3 * SEC, 2 * SEC), txt("u", 9 * SEC, SEC, 1))); val (g, id) = Edit.group(p, setOf("b", "c", "t", "u")); val q = g.find(id)!!.group!!
        assertEquals("starts before the group", 0L, q.find("t")!!.start); assertEquals(5 * SEC, q.find("u")!!.start)
    }
    @Test fun ungroupingTwoCopiesNeverRepeatsIds() {
        val (g, id) = Edit.group(Project(layers = listOf(txt("a", 0), txt("b", 0, SEC, 1).copy(parent = "a"))), setOf("a", "b")); val (d, made) = Edit.duplicate(g, setOf(id!!)); val u = Edit.ungroup(Edit.ungroup(d, id), made.first())
        assertEquals(4, u.layers.map { it.id }.toSet().size); assertTrue(u.layers.filter { it.parent != null }.let { l -> l.size == 2 && l.map { it.parent }.toSet().size == 2 && l.all { u.find(it.parent) != null } })
    }
    @Test fun linksSurviveCopyMergeAndDelete() {
        val p = Project(layers = listOf(txt("m", 0), txt("n", 0, SEC, 1).copy(parent = "m", maskBy = "m")))
        val (d, made) = Edit.duplicate(p, setOf("m", "n")); val n = d.layers.first { it.id in made && it.parent != null }; assertTrue(n.parent in made && n.maskBy in made)
        val q = Edit.merge(proj(vid("a")), p).layers.first { it.maskBy != null }; assertNotEquals("m", q.maskBy); assertEquals(q.parent, q.maskBy)
        val x = Edit.delete(p, setOf("m")).find("n")!!; assertNull(x.parent); assertNull(x.maskBy)
    }
    @Test fun trimmingACaptionKeepsItsText() {
        val r = Edit.dragRight(caption(), "c", -SEC); assertEquals("one two\nthree", r.layers[0].text!!.text); assertEquals(caption().layers[0].words, Edit.dragRight(r, "c", SEC).layers[0].words)
        val l = Edit.trimLeft(caption(), "c", SEC); assertEquals("one two\nthree", l.layers[0].text!!.text); assertEquals(0L, l.layers[0].words[1].a)
    }
    @Test fun splittingACaptionNeitherRepeatsNorDropsWords() {
        val (p, _) = Edit.split(caption(), "c", 1_600_000); assertEquals(listOf("one two", "three"), p.layers.map { it.text!!.text }); assertEquals(3, p.layers.sumOf { it.words.size })
        val (q, _) = Edit.split(Edit.dragRight(caption(), "c", -1_500_000), "c", SEC); assertEquals("trimmed words stay with the last part", listOf("one", "two three"), q.layers.map { it.text!!.text })
    }
    @Test fun splittingOnAKeyframeKeepsItsEasing() {
        val i = vid("a").copy(keys = mapOf("x" to listOf(Key(0, 0f), Key(2 * SEC, 1f, "hold"), Key(4 * SEC, 0f)))); val (p, _) = Edit.split(proj(i), "a", 2 * SEC); assertEquals("hold", p.main[1].keys["x"]!![0].e); assertEquals(1f, p.main[1].v("x", SEC), 1e-3f)
    }
    @Test fun splittingInsideATransitionCarriesOverlaysAlong() {
        val p = proj(vid("a").copy(trans = Trans("fade", SEC)), vid("b"), vid("c")).copy(layers = listOf(txt("t", 8 * SEC))); val (q, _) = Edit.split(p, "b", 3 * SEC + 200_000)
        assertEquals(8 * SEC - p.find("c")!!.start, q.find("t")!!.start - q.find("c")!!.start)
    }
    @Test fun splittingASpeedRampKeepsTheFootage() {
        val curves = listOf(listOf(0f to 3f, .3f to 3f, .5f to .4f, .7f to 3f, 1f to 3f), listOf(0f to 5f, .4f to 5f, .5f to .25f, .6f to 5f, 1f to 5f), listOf(0f to .5f, 1f to 2.5f)).map { c -> c.map { CurvePt(it.first, it.second) } }
        for (c in curves) for (n in 1..19) {
            val p = Edit.setCurve(proj(vid("a", 20 * SEC, 20 * SEC)), "a", c); val a = p.main[0]; val t = a.dur * n / 20; val (l, r) = Edit.split(p, "a", t).first.main
            assertEquals("no jump at the cut", r.trimIn.toDouble(), l.srcTime(l.dur).toDouble(), 2000.0); assertEquals("same last frame", a.srcTime(a.dur).toDouble(), r.srcTime(r.dur).toDouble(), 2000.0)
            for (k in 0..20) { assertEquals(a.srcTime(l.dur * k / 20).toDouble(), l.srcTime(l.dur * k / 20).toDouble(), 260_000.0); assertEquals(a.srcTime(t + r.dur * k / 20).toDouble(), r.srcTime(r.dur * k / 20).toDouble(), 260_000.0) }
            for (q in listOf(l, r)) for (k in 1 until q.curve.lastIndex) assertTrue("room to drag", q.curve[k + 1].x - q.curve[k - 1].x > .0405f)
        }
    }
    @Test fun replacingAndSpeedStayInsideTheFile() {
        val p = Edit.setCurve(proj(vid("a", 8 * SEC)), "a", listOf(CurvePt(0f, 1f), CurvePt(1f, 2f))); val i = Edit.replace(p, "a", Src("y", dur = 2 * SEC, video = true)).main[0]; assertTrue(i.trimIn + i.srcSpan <= 2 * SEC); assertTrue(i.curve.isEmpty())
        val s = Edit.replace(Edit.setSpeed(proj(vid("a")), "a", 2f), "a", Src("z")).main[0]; assertEquals(Kind.IMAGE, s.kind); assertEquals(1f, s.speed, 0f)
        assertEquals(200_000L, Edit.setSpeed(Edit.setSpeed(proj(vid("a", 200_000, 200_000)), "a", 16f), "a", 1f).dur)
    }
    @Test fun editingAnItemShorterThanAFrameDoesNotCrash() { val p = Project(layers = listOf(txt("m", 0, 10_000))); assertEquals(p, Edit.dragLeft(p, "m", 5_000)); assertEquals(p, Edit.trimRight(p, "m", 5_000)); assertEquals(Edit.MIN, Edit.dragRight(p, "m", 5_000).dur) }
    @Test fun groupMovesSkipLockedItems() { val p = Edit.moveBy(Project(layers = listOf(txt("a", SEC).copy(locked = true), txt("b", 2 * SEC))), setOf("a", "b"), SEC); assertEquals(listOf(SEC, 3 * SEC), p.layers.map { it.start }) }
    @Test fun setValuePicksTheNearestKeyAndIgnoresNaN() {
        val i = txt("a", 0).copy(keys = mapOf("x" to listOf(Key(0, 0f), Key(66_000, 0f)))); assertEquals(listOf(0f, 1f), Edit.setValue(i, "x", 40_000, 1f).keys["x"]!!.map { it.v }); assertSame(i, Edit.setValue(i, "x", 0, Float.NaN))
    }
    @Test fun applyToAllKeepsTextAndMediaAnimationsApart() {
        val p = Project(layers = listOf(txt("a", 0).copy(animIn = Anim("type")), txt("b", 0, SEC, 1), Item(id = "s", kind = Kind.STICKER, lane = 2))); val q = Edit.applyToAll(p, p.layers[0], "anim"); assertEquals("type", q.find("b")!!.animIn?.id); assertEquals("b", q.find("b")!!.text!!.text); assertNull(q.find("s")!!.animIn)
        val m = proj(vid("a").copy(backdrop = "blur", props = mapOf("bdb" to .9f)), vid("b")); assertEquals(.9f, Edit.applyToAll(m, m.main[0], "backdrop").main[1].p("bdb"), 0f)
    }
    @Test fun damagedFilesAreRepairedOnLoad() {
        val p = Project.parse("""{"w":0,"h":0,"fps":0,"main":[{"kind":"VIDEO","dur":-5,"speed":0,"trans":{"id":"fade"}},{"kind":"VIDEO","dur":9223372036854775807}],"layers":[{"kind":"TEXT","start":-99,"dur":5,"lane":2000000000,"text":{"font":"user:../../shared_prefs/x.xml"},"keys":{"x":[{"t":9,"v":1},{"t":2,"v":3}]}}]}""")
        assertTrue(p.w > 0 && p.h > 0 && p.fps > 0 && p.all.all { it.dur > 0 && it.start >= 0 && it.end > it.start && it.speed > 0 && it.lane < 1000 }); assertEquals("", p.layers[0].text!!.font); assertEquals(listOf(2L, 9L), p.layers[0].keys["x"]!!.map { it.t })
    }
    @Test fun strayNaNNeverBlocksSaving() { val p = Project.parse(proj(vid("a").copy(props = mapOf("x" to Float.NaN, "y" to .5f))).encode()); assertEquals(mapOf("y" to .5f), p.main[0].props) }
    @Test fun formatVersionIsAlwaysWritten() { assertTrue("\"version\":1" in proj(vid("a")).encode()); assertEquals(1, Project.parse("{}").version) }
    @Test fun historySurvivesARenameAndAmendKeepsRedo() {
        val p = proj(vid("a")); val h = History(p); h.push("Rate", p.copy(fps = 60)); val back = History(h.now.copy(name = "New"), History.decode(h.encode())); assertTrue(back.canUndo); assertEquals(p.copy(name = "New"), back.undo())
        h.undo(); h.amend { q -> q.update("a") { it.copy(src = it.src!!.copy(proxy = "/p")) } }; assertEquals(2, h.labels.size); assertEquals("/p", h.now.main[0].src!!.proxy); assertTrue(h.canRedo); assertEquals("/p", h.redo().main[0].src!!.proxy); assertEquals(60, h.now.fps)
    }
    @Test fun savedHistoryIsBounded() {
        val h = History(Project()); repeat(50) { h.push("$it", Project(name = "p", fps = 24 + it)) }; assertEquals(30, History.decode(h.encode()).size)
        val big = Project(layers = List(1500) { txt("t$it", it * SEC) }); val g = History(big); repeat(9) { g.push("$it", big.copy(fps = 24 + it)) }; val s = History.decode(g.encode()); assertTrue("${s.size}", s.size in 2..4); assertEquals(g.now, s.last().project)
    }
    @Test fun blankLinesDoNotBreakSubtitles() { val c = listOf(Subs.Cue(0, SEC, "a\n\nb"), Subs.Cue(SEC, 2 * SEC, "c")); assertEquals(listOf("a\nb", "c"), Subs.parse(Subs.srt(c)).map { it.text }); assertEquals(listOf("a\nb", "c"), Subs.parse(Subs.vtt(c)).map { it.text }) }
}
