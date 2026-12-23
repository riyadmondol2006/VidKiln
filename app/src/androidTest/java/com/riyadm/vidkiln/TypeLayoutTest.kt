package com.riyadm.vidkiln

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.riyadm.vidkiln.engine.Geometry
import com.riyadm.vidkiln.engine.TextPainter
import com.riyadm.vidkiln.model.*
import com.riyadm.vidkiln.ui.TypeLayout
import com.riyadm.vidkiln.ui.textPresets
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** The cursor on the picture is only right while [TypeLayout] agrees with the painter that draws the letters. */
@RunWith(AndroidJUnit4::class)
class TypeLayoutTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext; private val painter = TextPainter(app); private val geo = Geometry(app)
    private fun lay(s: TextStyle) = TypeLayout(app, painter, s, 1080, 1080)
    private val long = "Several words that have to wrap\nand a second line"

    @Test fun boxesMatchTheEngine() {
        val texts = listOf("Hi", long, "বাংলা লেখা এখানে", "مرحبا بالعالم", "👩‍👩‍👧 ok 🎉", "straße", "line\n")
        for ((n, p) in textPresets) for (t in texts) for (s in listOf(p, p.copy(caps = true, spacing = .1f), p.copy(vertical = true), p.copy(curve = .4f), p.copy(curve = -.6f), p.copy(bgWide = true, align = 2, italic = true, bold = true))) { val q = s.copy(text = t); val l = lay(q); val (w, h) = geo.baseSize(Item(kind = Kind.TEXT, text = q), 1080, 1920, 0); assertTrue("$n \"$t\" $q: $w x $h, cursor box ${l.w} x ${l.h}", abs(w - l.w) <= 2 && abs(h - l.h) <= 2) }
    }
    @Test fun cursorMovesThroughTheText() {
        val l = lay(TextStyle(long, font = "Poppins Bold")); val a = l.caret(0); val b = l.caret(7); assertTrue("to the right", b[0] > a[0]); val last = l.caret(long.length); assertTrue("down the lines", last[1] > a[1]); for (i in 0..long.length) { val c = l.caret(i); assertTrue("inside the box at $i", c[0] in 0f..l.w && c[3] in 0f..l.h) }
        for (i in listOf(0, 3, 12, 34, long.length)) { val c = l.caret(i); assertEquals("a tap lands where the cursor is", i, l.at((c[0] + c[2]) / 2, (c[1] + c[3]) / 2)) }; assertEquals(8 to 13, l.word(10)); assertTrue(l.step(3, 1) > 7); assertEquals(0, l.step(3, -1)); assertEquals(long.length, l.step(long.length, 1))
    }
    @Test fun otherScripts() {
        val ar = lay(TextStyle("مرحبا بالعالم")); assertTrue("right to left", ar.caret(0)[0] > ar.caret(5)[0]); val e = "a👩‍👩‍👧b"; val em = lay(TextStyle(e)); val c = em.caret(e.length - 1); assertTrue("never inside an emoji", em.at((c[0] + em.caret(1)[0]) / 2, (c[1] + c[3]) / 2) in setOf(1, e.length - 1))
        val v = lay(TextStyle("abc", vertical = true)); assertTrue("vertical text goes down", v.caret(2)[1] > v.caret(1)[1]); val caps = lay(TextStyle("aßb", caps = true)); assertTrue(caps.caret(2)[0] > caps.caret(1)[0] && caps.caret(3)[0] > caps.caret(2)[0]); assertFalse(caps.marks(0, 3).isEmpty)
    }
}
