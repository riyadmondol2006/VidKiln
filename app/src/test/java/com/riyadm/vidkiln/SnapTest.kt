package com.riyadm.vidkiln

import com.riyadm.vidkiln.model.Snap
import com.riyadm.vidkiln.model.Snap.Box
import org.junit.Assert.*
import org.junit.Test

class SnapTest {
    private val tol = .02f
    private fun at(cx: Float, cy: Float, w: Float = .2f, h: Float = .1f) = Box(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
    private fun move(b: Box, vararg o: Box) = Snap.move(b, o.toList(), true, tol, tol)
    private fun near(want: Float, got: Float) = assertEquals(want, got, 1e-4f)

    @Test fun nothingNearLeavesTheBoxAlone() { val h = move(at(.24f, .25f, .06f, .06f)); near(0f, h.dx); near(0f, h.dy); assertFalse(h.any) }
    @Test fun centerAndEdges() {
        val c = move(at(.51f, .49f)); near(-.01f, c.dx); near(.01f, c.dy); assertTrue(c.guides.any { it.upright && it.at == .5f && it.kind == Snap.Why.CENTER }); assertTrue(c.guides.any { !it.upright && it.at == .5f })
        val e = move(at(.11f, .955f)); near(-.01f, e.dx); near(-.005f, e.dy); assertTrue(e.guides.any { it.upright && it.at == 0f }); assertTrue(e.guides.any { !it.upright && it.at == 1f })
    }
    @Test fun thirdsAndSafeArea() { near(1 / 3f - .34f, move(at(.34f, .3f, .05f, .05f)).dx); val s = move(at(.165f, .3f)); near(-.005f, s.dx); assertEquals(Snap.Why.SAFE, s.guides.single { it.upright }.kind); near(.06f, s.guides.single { it.upright }.at) }
    @Test fun otherLayersPullEdgesAndCenters() {
        val o = Box(.42f, .2f, .56f, .32f); val h = move(at(.685f, .62f, .24f), o); near(-.005f, h.dx); val g = h.guides.single { it.upright }; near(.56f, g.at); near(.2f, g.from); near(2 / 3f, g.to); assertEquals(Snap.Why.LAYER, g.kind)
        near(.49f - .485f, move(at(.485f, .62f, .1f), o).dx) // Its middle is nearer than the middle of the picture.
    }
    @Test fun evenGaps() {
        val a = Box(.1f, .4f, .2f, .5f); val b = Box(.76f, .4f, .86f, .5f); val m = move(at(.47f, .45f, .12f), a, b); near(.01f, m.dx); assertEquals(2, m.gaps.size); m.gaps.forEach { assertTrue(it.across); near(.22f, it.to - it.from) }
        val row = move(at(.595f, .45f, .1f), Box(.1f, .4f, .2f, .5f), Box(.31f, .4f, .43f, .5f)); near(.59f, .595f + row.dx) // The gap of .11 carries on.
        assertTrue("other rows do not count", move(at(.47f, .8f, .12f), a, b).gaps.isEmpty())
    }
    @Test fun turnedBoxIsItsOutline() { val b = Box.of(floatArrayOf(.5f, .1f, .9f, .5f, .5f, .9f, .1f, .5f)); assertEquals(Box(.1f, .1f, .9f, .9f), b) }
    @Test fun sizeStopsAtALine() {
        val b = at(.5f, .5f, .4f, .2f); val (k, g) = Snap.size(b, 2.46f, emptyList(), true, tol, tol); near(2.5f, k); assertEquals(setOf(0f, 1f), g.filter { it.upright }.map { it.at }.toSet())
        val (n, none) = Snap.size(b, 1.3f, emptyList(), true, .005f, .005f); near(1.3f, n); assertTrue(none.isEmpty())
    }
    @Test fun safeAreasDifferByShape() { assertEquals(1, Snap.safe(true).size); assertEquals(2, Snap.safe(false).size) }
}
