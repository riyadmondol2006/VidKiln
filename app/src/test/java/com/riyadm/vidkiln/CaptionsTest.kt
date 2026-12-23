package com.riyadm.vidkiln

import com.riyadm.vidkiln.model.*
import com.riyadm.vidkiln.ui.parseTime
import com.riyadm.vidkiln.ui.timecode
import org.junit.Assert.*
import org.junit.Test

class CaptionsTest {
    private fun cap(id: String, start: Long, text: String, dur: Long = 2 * SEC, timed: Boolean = true): Item { val w = text.split(' '); val st = dur / w.size; return Item(id = id, kind = Kind.TEXT, caption = true, start = start, dur = dur, text = TextStyle(text), words = if (timed) w.mapIndexed { i, s -> Word(i * st, (i + 1) * st, s) } else emptyList()) }
    private fun proj(vararg i: Item) = Project(layers = i.toList() + Item(id = "title", kind = Kind.TEXT, start = 0, dur = SEC, lane = 5, text = TextStyle("one two")))
    private fun Project.say() = Captions.all(this).map { it.text!!.text }

    @Test fun retypingKeepsTheTimesOfWordsThatStay() {
        val i = cap("a", 0, "one two three four"); val n = Captions.retype(i, "one two and three four"); assertEquals(listOf("one", "two", "and", "three", "four"), n.words.map { it.s }); assertEquals(i.words.first(), n.words.first()); assertEquals(i.words.last(), n.words.last()); assertTrue(n.words.zipWithNext().all { (a, b) -> a.b <= b.a && a.b > a.a })
        assertEquals(listOf(i.words[0], i.words[3]), Captions.retype(i, "one four").words); assertEquals(i.words.map { it.a }, Captions.retype(i, "uno dos tres cuatro").words.map { it.a }); assertTrue(Captions.retype(i, "").words.isEmpty())
    }
    @Test fun wordColorsFollowTheText() {
        val s = listOf(Span(4, 7, 1)); assertEquals(listOf(Span(5, 8, 1)), Captions.spans(s, "one two", "xone two")); assertEquals(listOf(Span(4, 8, 1)), Captions.spans(s, "one two", "one twxo")); assertEquals(s, Captions.spans(s, "one two", "one two more")); assertEquals(emptyList<Span>(), Captions.spans(s, "one two", "one ")); assertEquals(listOf(Span(6, 9, 1)), Captions.spans(s, "one two", "one a two"))
    }
    @Test fun splitAtTheCursor() {
        val p = proj(cap("a", SEC, "one two three four").let { it.copy(text = it.text!!.copy(spans = listOf(Span(8, 13, 7)))) }, cap("b", 4 * SEC, "last")); val (n, id) = Captions.split(p, "a", 8); assertNotNull(id); val a = n.find("a")!!; val b = n.find(id)!!
        assertEquals("one two", a.text!!.text); assertEquals("three four", b.text!!.text); assertEquals(SEC, a.dur); assertEquals(2 * SEC, b.start); assertEquals(3 * SEC, b.end); assertEquals(0L, b.words.first().a); assertEquals(listOf(Span(0, 5, 7)), b.text!!.spans); assertTrue(a.text!!.spans.isEmpty())
        val (m, mid) = Captions.split(p, "a", 10); assertEquals("one two th", m.find("a")!!.text!!.text); assertEquals("ree four", m.find(mid)!!.text!!.text); assertEquals(listOf("ree", "four"), m.find(mid)!!.words.map { it.s }); assertTrue(m.find("a")!!.end == m.find(mid)!!.start)
        assertNull(Captions.split(p, "a", 0).second); assertNull(Captions.split(p, "a", 18).second); assertNull("titles are not captions", Captions.split(p, "title", 3).second); assertNotNull(Captions.split(proj(cap("c", 0, "no times here", timed = false)), "c", 3).second)
    }
    @Test fun mergeWithTheNext() {
        val p = proj(cap("a", 0, "one two"), cap("b", 3 * SEC, "three").let { it.copy(text = it.text!!.copy(spans = listOf(Span(0, 5, 3)))) }); val n = Captions.merge(p, "a"); assertEquals(listOf("one two three"), n.say()); val a = n.find("a")!!; assertEquals(5 * SEC, a.end); assertEquals(3 * SEC, a.words.last().a); assertEquals(listOf(Span(8, 13, 3)), a.text!!.spans)
        assertSame("the last one has no next", n, Captions.merge(n, "a")); val (s, id) = Captions.split(p, "a", 4); assertEquals(listOf("one two", "three"), Captions.merge(s, "a").say()); assertNotNull(id)
    }
    @Test fun shiftKeepsDistancesAndStopsAtZero() {
        val p = proj(cap("a", SEC, "one"), cap("b", 4 * SEC, "two")); assertEquals(listOf(SEC * 3 / 2, SEC * 9 / 2), Captions.all(Captions.shift(p, SEC / 2)).map { it.start }); val n = Captions.shift(p, -3 * SEC); assertEquals(listOf(0L, 3 * SEC), Captions.all(n).map { it.start }); assertEquals("titles stay", 0L, n.find("title")!!.start)
    }
    @Test fun newTimes() {
        val p = proj(cap("a", 2 * SEC, "one two")); val n = Captions.retime(p, "a", SEC, 3 * SEC).find("a")!!; assertEquals(SEC to 3 * SEC, n.start to n.end); assertEquals("words stay where they are spoken", 2 * SEC, n.start + n.words.first().a)
        val far = Captions.retime(p, "a", 8 * SEC, 9 * SEC).find("a")!!; assertEquals(8 * SEC to 9 * SEC, far.start to far.end); val back = Captions.retime(p, "a", 0, SEC).find("a")!!; assertEquals(0L to SEC, back.start to back.end); assertSame("an end before the start changes nothing", p, Captions.retime(p, "a", 3 * SEC, 2 * SEC))
    }
    @Test fun findAndReplaceEverywhere() {
        val p = proj(cap("a", 0, "Colour and colour"), cap("b", 3 * SEC, "a.b"), cap("c", 6 * SEC, "um")); assertEquals(2, Captions.count(p, "colour")); assertEquals(1, Captions.count(p, "colour", true)); assertEquals("dots are plain text", 1, Captions.count(p, "."))
        assertEquals("color and color", Captions.replace(p, "colour", "color").say()[0]); assertEquals("\$1 and \$1", Captions.replace(p, "colour", "\$1").say()[0]); val n = Captions.replace(p, "um", ""); assertEquals("an emptied caption goes", 2, Captions.all(n).size); assertEquals("titles are left alone", "one two", Captions.replace(p, "one", "x").find("title")!!.text!!.text)
        assertEquals("and", Captions.replace(p, "colour", "").say()[0]); assertSame(p, Captions.replace(p, "nowhere", "x"))
    }
    /** What a highlight needs: every word has a length and ends before the next one starts. */
    private fun Item.inOrder() = words.all { it.b > it.a } && words.zipWithNext().all { (a, b) -> a.b <= b.a }
    @Test fun joiningKeepsWordsInOrder() {
        val cut = Edit.trimRight(proj(cap("a", 0, "one two three four", 4 * SEC)), "a", SEC); assertEquals("a trim only hides words", 4, cut.find("a")!!.words.size); val p = cut.copy(layers = cut.layers + cap("b", SEC, "five six", SEC)); val n = Captions.merge(p, "a").find("a")!!
        assertEquals("one two three four five six", n.text!!.text); assertEquals(6, n.words.size); assertTrue("${n.words}", n.inOrder()); assertEquals("five is still spoken at one second", SEC, n.words[4].a)
        val over = proj(cap("a", 0, "one two"), cap("b", SEC, "three four").copy(lane = 1)); assertTrue(Captions.merge(over, "a").find("a")!!.inOrder())
        val left = Edit.trimLeft(proj(cap("a", 0, "wonderful two three four", 4 * SEC)), "a", 5 * SEC / 2); val (s, id) = Captions.split(left, "a", 4); assertTrue("${s.find(id)!!.words}", s.find(id)!!.inOrder())
    }
    @Test fun anyMixOfEditsKeepsWordsInOrder() {
        val r = java.util.Random(7); val say = listOf("a", "two", "words more", "", "longer", "x y z")
        repeat(300) { round -> var p = proj(cap("a", 0, "one two three four five", 5 * SEC), cap("b", 5 * SEC, "six seven eight", 3 * SEC), cap("c", 8 * SEC, "nine ten")); repeat(14) {
            val i = Captions.all(p).let { l -> l[r.nextInt(l.size)] }; val t = i.text!!.text
            p = when (r.nextInt(7)) { 0 -> Captions.split(p, i.id, r.nextInt(t.length + 1)).first; 1 -> Captions.merge(p, i.id); 2 -> p.update(i.id) { x -> val at = r.nextInt(t.length + 1); val n = t.take(at) + say[r.nextInt(say.size)] + t.drop(minOf(t.length, at + r.nextInt(4))); if (n.isBlank()) x else Captions.retype(x, n) }
                3 -> Edit.trimLeft(p, i.id, i.start + (i.dur * r.nextFloat()).toLong()); 4 -> Edit.trimRight(p, i.id, i.start + (i.dur * r.nextFloat()).toLong()); 5 -> Captions.retime(p, i.id, i.start + r.nextInt(900_000) - 450_000, i.end + r.nextInt(900_000) - 450_000); else -> Captions.shift(p, r.nextInt(900_000) - 450_000L) }
            for (c in Captions.all(p)) { assertTrue("round $round: ${c.words}", c.inOrder()); assertEquals("round $round: ${c.text!!.text}", c.text!!.text.split(Regex("\\s+")).count { it.isNotEmpty() }, c.words.size) }
            for (l in p.layers.groupBy { it.lane }.values) assertTrue("round $round: captions in one lane overlap", l.sortedBy { it.start }.zipWithNext().all { (a, b) -> a.end <= b.start })
        } }
    }
    /** Times typed to the millisecond have to arrive exactly, or a caption slides under the one before it and jumps to another row. */
    @Test fun typedTimesDoNotPushCaptionsAside() {
        val bad = (0L until 90_000L step 7).filter { ms -> parseTime(timecode(ms * 1000, 30)) != ms * 1000 }; assertTrue("${bad.size} times came back changed, such as ${bad.take(3)}", bad.isEmpty()); assertNull(parseTime("NaN")); assertNull(parseTime("Infinity"))
        val p = proj(cap("a", 0, "one", 1_001_000), cap("b", 1_001_000, "two", SEC)); val n = Captions.retime(p, "b", parseTime("00:01.001")!!, 3 * SEC); assertEquals(p.find("a")!!.lane, n.find("b")!!.lane); assertEquals(1_001_000L, n.find("b")!!.start)
    }
}
