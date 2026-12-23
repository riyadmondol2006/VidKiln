package com.riyadm.vidkiln

import com.riyadm.vidkiln.model.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class TranscriptTest {
    private fun s(v: Double) = Math.round(v * SEC)
    private fun vid(id: String, dur: Double, trans: Double = 0.0) = Item(id = id, kind = Kind.VIDEO, dur = s(dur), trimIn = SEC, src = Src(id, dur = 60 * SEC, video = true, audio = true), trans = if (trans > 0) Trans("fade", s(trans)) else null)
    private fun snd(id: String, start: Double, dur: Double) = Item(id = id, kind = Kind.AUDIO, start = s(start), dur = s(dur), src = Src(id, dur = 60 * SEC, audio = true))
    /** A caption whose words are given as "text from to" in project seconds. */
    private fun cap(id: String, start: Double, end: Double, vararg w: Triple<String, Double, Double>) = Item(id = id, kind = Kind.TEXT, caption = true, start = s(start), dur = s(end) - s(start), text = TextStyle(w.joinToString(" ") { it.first }), words = w.map { Word(s(it.second) - s(start), s(it.third) - s(start), it.first) })
    private fun key(p: Project, vararg w: String) = Transcript.lines(p).flatMap { it.words }.filter { it.s in w }.map { it.key }.toSet()

    /** Every moment that is left must show and play the same source time as before. */
    private fun inSync(a: Project, b: Project, cuts: List<LongRange>, tracks: (Project) -> List<Item>, skip: List<LongRange> = emptyList()) {
        var seen = 0; var t = 7_000L
        while (t < a.dur) {
            if (cuts.none { t >= it.first - 40_000 && t < it.last + 40_000 } && skip.none { t in it }) {
                val n = Transcript.after(cuts, t); val was = tracks(a).filter { t >= it.start && t < it.end }.map { it.src!!.uri to it.srcTime(t - it.start) }; val now = tracks(b).filter { n >= it.start && n < it.end }.map { it.src!!.uri to it.srcTime(n - it.start) }
                assertEquals("items at $t", was.map { it.first }.sorted(), now.map { it.first }.sorted()); for ((u, x) in was) assertTrue("$u at $t: $x", now.any { it.first == u && abs(it.second - x) <= 2 }); seen++
            }
            t += 20_000
        }
        assertTrue("checked $seen moments", seen > 50)
    }

    @Test fun cutKeepsClipsVoiceAndTitlesTogether() {
        val p = Project(main = listOf(vid("a", 6.0), vid("b", 5.0)), audio = listOf(snd("voice", .5, 10.0)), layers = listOf(Item(id = "t", kind = Kind.TEXT, start = s(4.0), dur = SEC, text = TextStyle("Hi")), Item(id = "u", kind = Kind.STICKER, start = s(8.0), dur = SEC))).laidOut()
        val c = listOf(s(1.0)..s(1.5), s(3.0)..s(3.25), s(5.5)..s(7.0)); val n = Transcript.cut(p, c)
        assertEquals(p.dur - Transcript.length(c), n.dur); assertEquals(4, n.main.size); assertEquals(4, n.audio.size); assertEquals(s(3.25), n.find("t")!!.start); assertEquals(SEC, n.find("t")!!.dur); assertEquals(s(5.75), n.find("u")!!.start)
        inSync(p, n, c, { it.main }); inSync(p, n, c, { it.audio }); assertEquals(n.all.count(), n.all.map { it.id }.toSet().size)
    }
    @Test fun transitionsStayInSync() {
        val p = Project(main = listOf(vid("a", 5.0, .8), vid("b", 5.0, 1.0), vid("c", 5.0, 1.0), vid("d", 5.0)), audio = listOf(snd("voice", .0, 17.2))).laidOut()
        val over = p.main.dropLast(1).mapIndexed { i, x -> p.main[i + 1].start..x.end }
        for (c in listOf(listOf(s(1.0)..s(2.0)), listOf(s(4.0)..s(4.5)), listOf(s(4.4)..s(4.6)), listOf(s(4.8)..s(5.5)), listOf(s(3.5)..s(4.15), s(5.1)..s(7.9)), listOf(s(3.0)..s(9.5)), listOf(0L..s(4.15)), listOf(s(8.25)..s(8.4), s(9.25)..s(12.0)))) {
            val n = Transcript.cut(p, c); assertEquals("$c", p.dur - Transcript.length(c), n.mainEnd); assertEquals("$c", n.mainEnd, n.audio.maxOf { it.end }); inSync(p, n, c, { it.audio }); inSync(p, n, c, { it.main }, over)
        }
        val hard = Transcript.cut(p, listOf(s(4.4)..s(4.6))); assertNull(hard.main[0].trans); assertEquals(2, hard.main.count { it.trans != null }); val soft = Transcript.cut(p, listOf(s(3.5)..s(4.15))); assertTrue(soft.main.any { it.id != "a" && it.src!!.uri == "a" && (it.trans?.dur ?: SEC) < s(.8) })
        assertEquals("a sliver between two cuts goes too", p.dur - s(.58), Transcript.cut(p, listOf(s(5.42)..s(5.7), s(5.72)..s(6.0))).dur); assertEquals("so does one beside a clip edge", p.dur - s(.7), Transcript.cut(p, listOf(s(4.22)..s(4.9))).dur)
    }
    @Test fun captionsLoseWordsAndKeepTiming() {
        val p = Project(main = listOf(vid("a", 10.0)), layers = listOf(cap("x", 1.0, 4.0, Triple("So", 1.0, 1.4), Triple("um,", 1.5, 1.9), Triple("hello", 2.0, 2.5), Triple("there", 2.6, 3.8)).let { it.copy(text = it.text!!.copy(text = "So um,\nHELLO there", spans = listOf(Span(7, 12, 5), Span(3, 6, 6)))) }, cap("y", 4.5, 5.0, Triple("uh", 4.5, 5.0)), cap("z", 6.0, 7.0, Triple("bye", 6.0, 6.8)))).laidOut()
        val l = Transcript.lines(p); val c = Transcript.ranges(l, emptyList(), key(p, "um,", "uh")); assertEquals(listOf(s(1.5)..s(1.9), s(4.5)..s(5.0)), c)
        val n = Transcript.cut(p, c); val x = n.find("x")!!; assertEquals("So\nHELLO there", x.text?.text); assertEquals(listOf(Span(3, 8, 5)), x.text?.spans); assertEquals(listOf("So", "hello", "there"), x.words.map { it.s }); assertEquals(s(.6), x.words[1].a); assertEquals(s(2.6), x.dur)
        assertNull(n.find("y")); assertEquals(s(5.1), n.find("z")!!.start); assertEquals(p.find("z")!!.words, n.find("z")!!.words); assertEquals(s(9.1), n.dur)
    }
    @Test fun trimmedCaptionsKeepTheirHiddenWords() {
        val p0 = Project(layers = listOf(cap("x", 0.0, 4.0, Triple("one", .0, .9), Triple("two", 1.0, 1.9), Triple("um", 2.0, 2.9), Triple("four", 3.0, 3.9)))); val p = Edit.trimLeft(p0, "x", SEC)
        assertEquals(listOf("two", "um", "four"), Transcript.lines(p).single().words.map { it.s })
        val x = Transcript.cut(p, listOf(s(2.0)..s(2.9))).find("x")!!; assertEquals("one two four", x.text!!.text); assertEquals(listOf(-SEC, 0L, s(1.1)), x.words.map { it.a })
    }
    @Test fun fillersAreSoundsOnly() {
        for (w in listOf("um", "Um,", "ummm...", "uh", "Uhh", "uhm", "erm", "hmm.", "Hm", "ähm", "euh")) assertTrue(w, Transcript.filler(w))
        for (w in listOf("like", "so", "well", "er", "her", "hum", "human", "umbrella", "uh-huh", "mm-hmm", "ah", "oh", "mm", "", "…")) assertFalse(w, Transcript.filler(w))
    }
    @Test fun pausesAndRangesJoin() {
        val p = Project(layers = listOf(cap("x", 0.0, 9.0, Triple("a", 0.0, .5), Triple("um", .6, .9), Triple("uh", 1.0, 1.3), Triple("b", 3.0, 3.4), Triple("c", 3.3, 4.0), Triple("d", 5.0, 5.5)))); val l = Transcript.lines(p); val g = Transcript.gaps(l, s(.7))
        assertEquals(listOf(s(1.3) to s(3.0), s(4.0) to s(5.0)), g.map { it.a to it.b })
        assertEquals("breath between struck words goes too", listOf(s(.6)..s(1.3)), Transcript.ranges(l, g, key(p, "um", "uh")))
        assertEquals("a pause beside struck words has no gap left on that side", listOf(s(.6)..s(3.0) - Transcript.BREATH, s(4.0) + Transcript.BREATH..s(5.0) - Transcript.BREATH), Transcript.ranges(l, g, key(p, "um", "uh") + g.map { it.key }))
        assertEquals("overlapping neighbours keep their sound", listOf(s(3.4)..s(4.0)), Transcript.ranges(l, g, key(p, "c"))); assertTrue(Transcript.ranges(l, g, setOf("gone")).isEmpty())
        val tight = Project(layers = listOf(cap("t", 0.0, 3.0, Triple("a", 0.0, 1.0), Triple("um", .4, 1.4), Triple("b", .8, 2.0), Triple("uh", 2.0, 2.0)))); val k = Transcript.lines(tight)
        for (w in listOf("um", "uh")) assertFalse("$w goes even when it is squeezed or has no length", w in Transcript.cut(tight, Transcript.ranges(k, emptyList(), key(tight, w))).layers.single().text!!.text)
    }
    @Test fun musicAndPinnedItemsStayWhole() {
        val music = snd("m", 0.0, 10.0).let { it.copy(src = it.src!!.copy(uri = "asset:music/Rise.ogg"), props = mapOf("fo" to 1f)) }
        val p = Project(main = listOf(vid("a", 10.0)), audio = listOf(music, snd("bed", 0.0, 10.0).copy(lane = 1, pinned = true), snd("late", 9.0, 5.0).copy(lane = 2, pinned = true), snd("v", 0.0, 10.0).copy(lane = 3, props = mapOf("fi" to 1f, "fo" to 1f))), markers = listOf(Marker(s(1.2)), Marker(s(5.0), "x"), Marker(s(6.0), "beat"))).laidOut()
        val n = Transcript.cut(p, listOf(s(1.0)..s(2.0), s(4.0)..s(4.5))); for (id in listOf("m", "bed")) { assertEquals(s(8.5), n.find(id)!!.dur); assertEquals(1, n.audio.count { it.src!!.uri == p.find(id)!!.src!!.uri }) }
        assertEquals(p.find("late"), n.find("late")); val v = n.audio.filter { it.src!!.uri == "v" }.sortedBy { it.start }; assertEquals(3, v.size); assertEquals(listOf(setOf("fi"), emptySet(), setOf("fo")), v.map { it.props.keys }); assertEquals(listOf(s(3.5) to "x", s(6.0) to "beat"), n.markers.map { it.t to it.name })
    }
    @Test fun stillsAndTheirKeyframesShorten() {
        val k = mapOf("x" to listOf(Key(0, 0f), Key(s(10.0), 1f))); val photo = Item(id = "p", kind = Kind.IMAGE, dur = s(10.0), src = Src("p"), keys = k, animOut = Anim("fade"))
        val p = Project(main = listOf(photo), layers = listOf(Item(id = "t", kind = Kind.TEXT, start = SEC, dur = s(6.0), text = TextStyle("Hi"), keys = mapOf("y" to listOf(Key(s(1.5), 1f), Key(s(5.0), 2f)))))).laidOut(); val n = Transcript.cut(p, listOf(s(2.0)..s(4.0)))
        val a = n.main.single(); assertEquals("p", a.id); assertEquals(s(8.0), a.dur); assertNotNull(a.animOut)
        for (t in listOf(0.0, 1.0, 1.99, 4.0, 4.5, 7.0, 9.9)) assertEquals("at $t", photo.v("x", s(t)), a.v("x", Transcript.after(listOf(s(2.0)..s(4.0)), s(t))), 1e-3f)
        val t = n.find("t")!!; assertEquals(s(4.0), t.dur); assertEquals(1f, t.v("y", 0), 0f); assertEquals(p.find("t")!!.v("y", s(3.0)), t.v("y", SEC), 1e-3f); assertEquals(2f, t.v("y", s(3.0)), 1e-3f); for (l in listOf(a.keys, t.keys).flatMap { it.values }) assertEquals(l.map { it.t }.sorted(), l.map { it.t })
    }
    @Test fun titlesShowOnceAndLinksFollow() {
        val pip = Item(id = "pip", kind = Kind.VIDEO, start = 0, dur = s(8.0), src = Src("q", dur = 60 * SEC, video = true)); val p = Project(main = listOf(vid("a", 8.0).copy(graphic = "bulletin", animIn = Anim("fade"), animOut = Anim("fade"))), layers = listOf(pip, Item(id = "s", kind = Kind.STICKER, start = s(6.0), dur = SEC, lane = 1, parent = "pip"), Item(id = "gone", kind = Kind.NULL, start = SEC, dur = SEC, lane = 2), Item(id = "k", kind = Kind.TEXT, start = s(3.0), dur = SEC, lane = 2, parent = "gone"))).laidOut()
        val n = Transcript.cut(p, listOf(SEC..s(2.0))); assertEquals(listOf("bulletin", "bulletin"), n.main.map { it.graphic }); assertEquals("the title carries on after the cut", listOf(0L to 8 * SEC, -2 * SEC to 6 * SEC), n.main.map { it.graphicA to it.graphicB }); assertEquals(listOf(true, false), n.main.map { it.animIn != null }); assertEquals(listOf(false, true), n.main.map { it.animOut != null }); val part = n.layers.filter { it.src?.uri == "q" }.maxBy { it.start }
        assertNotEquals("pip", part.id); assertEquals(part.id, n.find("s")!!.parent); assertNull(n.find("gone")); assertNull(n.find("k")!!.parent)
        assertEquals(listOf("fr_line", "fr_line"), Transcript.cut(p.update("a") { it.copy(graphic = "fr_line") }, listOf(SEC..s(2.0))).main.map { it.graphic })
    }
    @Test fun nothingToCutChangesNothing() {
        val p = Project(main = listOf(vid("a", 4.0))).laidOut(); assertSame(p, Transcript.cut(p, emptyList())); assertSame(p, Transcript.cut(p, listOf(s(9.0)..s(10.0)))); assertSame("the whole project never goes", p, Transcript.cut(p, listOf(0L..s(4.0)))); assertTrue(Transcript.lines(p).isEmpty())
        val even = Project(layers = listOf(Item(id = "c", kind = Kind.TEXT, caption = true, dur = s(4.0), text = TextStyle("one two")))); assertEquals(listOf(0L, s(2.0)), Transcript.lines(even).single().words.map { it.a }); assertEquals("two", Transcript.cut(even, listOf(0L..s(2.0))).layers.single().text!!.text)
    }
}
