package com.riyadm.vidkiln

import com.riyadm.vidkiln.model.*
import com.riyadm.vidkiln.ui.EditorModel
import com.riyadm.vidkiln.ui.SoundTags
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class TextKeysTest {
    private val it0 = Item(id = "t", kind = Kind.TEXT, dur = 4 * SEC, text = TextStyle("Hi", size = .1f, color = 0xFF000000.toInt()))
    private val size = TextKeys.num("ts.size"); private val col = TextKeys.tone("ts.col")

    @Test fun plainTextIsLeftAlone() { assertSame(it0.text, it0.styled(SEC)); val n = TextKeys.set(it0, size, SEC, .2f); assertEquals(.2f, n.text!!.size, 0f); assertTrue(n.keys.isEmpty() && n.props.isEmpty()) }
    @Test fun numbersMoveBetweenKeys() { var i = TextKeys.toggle(it0, listOf(size.id), 0); i = TextKeys.set(i, size, 2 * SEC, .3f); assertEquals(.1f, i.styled(0)!!.size, 1e-5f); assertEquals(.2f, i.styled(SEC)!!.size, 1e-5f); assertEquals(.3f, i.styled(3 * SEC)!!.size, 1e-5f)
        val (p, id) = Edit.split(Project(layers = listOf(i)), "t", SEC); assertEquals("a split keeps the value at the cut", .2f, p.find(id)!!.styled(0)!!.size, 1e-3f) }
    @Test fun colorsFadeByChannel() { var i = TextKeys.toggle(it0, col.parts, 0); i = TextKeys.set(i, col, 2 * SEC, 0xFFFF8040.toInt()); val c = i.styled(SEC)!!.color; assertEquals(0xFF, c ushr 24); assertEquals(128, c shr 16 and 255); assertEquals(64, c shr 8 and 255); assertEquals(32, c and 255); assertEquals(0xFFFF8040.toInt(), i.styled(4 * SEC)!!.color) }
    @Test fun theLastKeyLeavesItsValue() { var i = TextKeys.toggle(it0, col.parts + size.id, SEC); i = TextKeys.set(i, size, SEC, .25f); i = TextKeys.set(i, col, SEC, -1); assertTrue(TextKeys.here(i, col.parts, SEC)); i = TextKeys.toggle(i, col.parts + size.id, SEC); assertTrue(i.keys.isEmpty() && i.props.isEmpty()); assertEquals(.25f, i.text!!.size, 0f); assertEquals(-1, i.text!!.color) }
    @Test fun everyValueRoundTrips() { val s = TextStyle("x"); for (n in TextKeys.nums) { assertEquals(n.id, n.param.def, n.get(s), 1e-6f); assertEquals(n.param.max, n.get(n.set(s, n.param.max)), 0f) }; for (t in TextKeys.tones) assertEquals(0x80123456.toInt(), t.get(t.set(s, 0x80123456.toInt()))); assertEquals(TextKeys.nums.size, TextKeys.nums.map { it.id }.toSet().size) }

    /** What the mixer plays with fades has to be what the points play. */
    private fun fadeGain(i: Item, r: Long): Float { var g = i.v("vol", r); val fi = i.p("fi") * 1e6f; val fo = i.p("fo") * 1e6f; if (fi > 0 && r < fi) g *= r / fi; if (fo > 0 && r > i.dur - fo) g *= (i.dur - r) / fo; return g }
    @Test fun fadesBecomeVolumePoints() {
        val a = Item(kind = Kind.AUDIO, dur = 10 * SEC, props = mapOf("fi" to 2f, "fo" to 3f, "vol" to .8f)); val n = Fades.toKeys(a); assertFalse(Fades.has(n)); assertEquals(4, n.keys["vol"]!!.size); for (k in 0..100) assertEquals("at $k", fadeGain(a, a.dur * k / 100), n.v("vol", n.dur * k / 100), .002f)
        val b = a.copy(props = mapOf("fi" to 4f, "fo" to 8f), keys = mapOf("vol" to listOf(Key(0, 1f), Key(5 * SEC, .2f), Key(10 * SEC, 1.4f)))); val m = Fades.toKeys(b); for (k in 0..100) assertEquals("moving volume at $k", fadeGain(b, b.dur * k / 100), m.v("vol", m.dur * k / 100), .03f); assertSame(it0, Fades.toKeys(it0))
    }
    @Test fun everySoundHasAFilter() {
        for (t in EditorModel.MusicMood.keys) assertTrue(t, SoundTags.moodsOf(t).isNotEmpty()); for (m in SoundTags.music) assertTrue(m, EditorModel.MusicMood.keys.count { SoundTags.mood(it, m) } in 3..12); assertEquals("Other", SoundTags.group("Something new"))
        val d = File("src/main/assets/sfx"); if (d.isDirectory) { val have = d.list()!!.map { it.removeSuffix(".ogg") }.toSet(); for ((g, l) in SoundTags.sorted) assertEquals(g, emptyList<String>(), l.filter { it !in have }); assertEquals(SoundTags.sorted.keys.toList(), SoundTags.groups(SoundTags.sorted.values.flatten())) }
    }
}
