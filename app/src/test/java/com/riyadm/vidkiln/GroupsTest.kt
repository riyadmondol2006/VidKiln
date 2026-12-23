package com.riyadm.vidkiln

import com.riyadm.vidkiln.model.*
import org.junit.Assert.*
import org.junit.Test

class GroupsTest {
    private fun col(id: String, d: Long) = Item(id = id, kind = Kind.COLOR, fill = "#FF0000", dur = d)
    private val inner = Project(w = 1920, h = 1080, main = listOf(col("a", 2 * SEC), col("b", 2 * SEC)), layers = listOf(Item(id = "t", kind = Kind.TEXT, start = SEC, dur = 2 * SEC, text = TextStyle("hi"), props = mapOf("x" to .1f, "scale" to .5f), parent = null))).laidOut()
    private fun host(g: Item) = Project(w = 1920, h = 1080, main = listOf(col("m", 10 * SEC)), layers = listOf(g)).laidOut()

    @Test fun plainGroupComesApartInPlace() { val p = Groups.open(host(Item(id = "g", kind = Kind.GROUP, group = inner, start = SEC, dur = 4 * SEC)), "g"); assertNull(p.find("g")); assertEquals(3, p.layers.size); assertEquals(listOf(SEC, 2 * SEC, 3 * SEC), p.layers.map { it.start }.sorted()); assertEquals(1, p.main.size) }
    @Test fun poseCarriesOver() { val p = Groups.open(host(Item(id = "g", kind = Kind.GROUP, group = inner, start = 0, dur = 4 * SEC, props = mapOf("x" to .2f, "scale" to .5f, "rot" to 90f, "alpha" to .5f))), "g"); val t = p.layers.first { it.kind == Kind.TEXT }
        assertEquals(.25f, t.p("scale"), 1e-4f); assertEquals(90f, t.p("rot"), 1e-4f); assertEquals(.5f, t.p("alpha"), 1e-4f); assertEquals("a step right turns into a step down", .2f, t.p("x"), 1e-4f); assertEquals(.1f * .5f * 1920 / 1080, t.p("y"), 1e-4f) }
    @Test fun trimAndSpeedCarryOver() { val p = Groups.open(host(Item(id = "g", kind = Kind.GROUP, group = inner, start = 0, trimIn = SEC, dur = SEC, speed = 2f)), "g"); val t = p.layers.first { it.kind == Kind.TEXT }; assertEquals(0L, t.start); assertEquals(SEC, t.dur); val c = p.layers.filter { it.kind == Kind.COLOR }.sortedBy { it.start }; assertEquals(listOf(0L, SEC / 2), c.map { it.start }); assertEquals(listOf(SEC / 2, SEC / 2), c.map { it.dur }) }
    @Test fun mainTrackGroupKeepsTheTrackLength() { val g = Item(id = "g", kind = Kind.GROUP, group = inner, dur = 4 * SEC); val p = Project(main = listOf(col("x", SEC), g, col("y", SEC))).laidOut(); val q = Groups.open(p, "g"); assertEquals(p.mainEnd, q.mainEnd); assertEquals(4, q.main.size); assertEquals("x", q.main.first().id); assertEquals("y", q.main.last().id); assertEquals(1, q.layers.size) }
    @Test fun warnsOnlyWhenSomethingIsLost() { assertFalse(Groups.loses(Item(kind = Kind.GROUP, props = mapOf("scale" to .5f)))); assertTrue(Groups.loses(Item(kind = Kind.GROUP, lut = "cin2"))) }
}
