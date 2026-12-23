package com.riyadm.vidkiln

import com.riyadm.vidkiln.model.*
import org.junit.Assert.*
import org.junit.Test

class KeysTest {
    private fun item(vararg k: Pair<String, List<Key>>, dur: Long = 4 * SEC) = Item(id = "a", kind = Kind.AUDIO, dur = dur, keys = mapOf(*k))
    private fun Item.at(id: String) = keys.getValue(id).map { it.t }

    @Test fun movesOnePropertyAndKeepsTheRest() {
        val it = item("vol" to listOf(Key(0, .2f), Key(SEC, 1f, "back"), Key(3 * SEC, .5f))); val n = KeyEdit.move(it, SEC, 2 * SEC)
        assertEquals(listOf(Key(0, .2f), Key(2 * SEC, 1f, "back"), Key(3 * SEC, .5f)), n.keys["vol"]); assertEquals(it.copy(keys = n.keys), n)
    }
    @Test fun movesEveryPropertyAtThatTime() {
        val it = item("x" to listOf(Key(SEC, 1f, "inout"), Key(3 * SEC, 2f)), "y" to listOf(Key(SEC + 30_000, 3f, "hold")), "rot" to listOf(Key(2 * SEC, 9f)))
        val n = KeyEdit.move(it, SEC, 1_500_000)
        assertEquals(listOf(Key(1_500_000, 1f, "inout"), Key(3 * SEC, 2f)), n.keys["x"]); assertEquals("a key within the snap distance comes along", listOf(Key(1_500_000, 3f, "hold")), n.keys["y"]); assertEquals(it.keys["rot"], n.keys["rot"])
    }
    @Test fun movesOnlyTheNamedProperties() {
        val it = item("vol" to listOf(Key(SEC, 1f)), "pan" to listOf(Key(SEC, 0f))); val n = KeyEdit.move(it, SEC, 2 * SEC, setOf("vol"))
        assertEquals(listOf(2 * SEC), n.at("vol")); assertEquals(listOf(SEC), n.at("pan"))
    }
    @Test fun staysInsideTheItem() {
        val it = item("vol" to listOf(Key(SEC, 1f)))
        assertEquals(listOf(0L), KeyEdit.move(it, SEC, -5 * SEC).at("vol")); assertEquals(listOf(4 * SEC), KeyEdit.move(it, SEC, 99 * SEC).at("vol"))
        val cut = item("vol" to listOf(Key(SEC, 1f), Key(9 * SEC, 0f))); assertEquals("a key hidden by a trim does not widen the range", listOf(4 * SEC, 9 * SEC), KeyEdit.move(cut, SEC, 8 * SEC).at("vol"))
    }
    @Test fun neverPassesOrMergesIntoANeighbour() {
        val it = item("vol" to listOf(Key(SEC, 0f), Key(2 * SEC, 1f), Key(3 * SEC, 0f)))
        assertEquals(listOf(SEC, 3 * SEC - KeyEdit.GAP, 3 * SEC), KeyEdit.move(it, 2 * SEC, 4 * SEC).at("vol")); assertEquals(listOf(SEC, SEC + KeyEdit.GAP, 3 * SEC), KeyEdit.move(it, 2 * SEC, 0).at("vol"))
        assertTrue(KeyEdit.GAP > Edit.KEY_SNAP)
    }
    @Test fun theTightestNeighbourLimitsTheGroup() {
        val it = item("x" to listOf(Key(SEC, 0f), Key(3 * SEC, 1f)), "y" to listOf(Key(SEC, 0f), Key(2 * SEC, 1f))); val n = KeyEdit.move(it, SEC, 4 * SEC)
        assertEquals(2 * SEC - KeyEdit.GAP, n.at("x")[0]); assertEquals(2 * SEC - KeyEdit.GAP, n.at("y")[0])
    }
    @Test fun keysThatAreAlreadyTooCloseOnlyMoveApart() {
        val it = item("vol" to listOf(Key(SEC, 0f), Key(SEC + 10_000, 1f)))
        assertSame(it, KeyEdit.move(it, SEC, 2 * SEC)); assertEquals(listOf(500_000L, SEC + 10_000), KeyEdit.move(it, SEC, 500_000).at("vol")); assertEquals(listOf(SEC, 2 * SEC), KeyEdit.move(it, SEC + 10_000, 2 * SEC).at("vol"))
    }
    @Test fun nothingThereMeansNoChange() {
        val it = item("vol" to listOf(Key(SEC, 1f)))
        assertSame(it, KeyEdit.move(it, 2 * SEC, 3 * SEC)); assertSame(it, KeyEdit.move(it, SEC, SEC)); assertSame(it, KeyEdit.move(it, SEC, 2 * SEC, setOf("x"))); assertSame(it, KeyEdit.drag(it, "x", SEC, 2 * SEC, 0f)); assertSame(it, KeyEdit.drag(it, "vol", 3 * SEC, 2 * SEC, 0f))
        val bare = item(); assertSame(bare, KeyEdit.move(bare, 0, SEC)); assertEquals(SEC, KeyEdit.target(bare, SEC, 2 * SEC))
    }
    @Test fun dragSetsTimeAndValueOfOneProperty() {
        val it = item("vol" to listOf(Key(0, 1f), Key(SEC, 1f, "cubicin"), Key(2 * SEC, 1f)), "pan" to listOf(Key(SEC, .3f))); val n = KeyEdit.drag(it, "vol", SEC, 5 * SEC, .4f)
        assertEquals(Key(2 * SEC - KeyEdit.GAP, .4f, "cubicin"), n.keys.getValue("vol")[1]); assertEquals(it.keys["pan"], n.keys["pan"]); assertSame(it, KeyEdit.drag(it, "vol", SEC, SEC, 1f))
    }
    @Test fun addedPointSitsOnTheCurve() {
        val it = item("vol" to listOf(Key(0, 0f, "cubicin"), Key(2 * SEC, 2f))); val v = it.v("vol", SEC); val n = KeyEdit.add(it, "vol", SEC)
        assertEquals(.25f, v, 1e-4f); assertEquals(Key(SEC, v, "cubicin"), n.keys.getValue("vol")[1]); assertSame("a key is already there", it, KeyEdit.add(it, "vol", 30_000))
        val flat = item().copy(props = mapOf("vol" to .7f)); assertEquals(listOf(Key(SEC, .7f)), KeyEdit.add(flat, "vol", SEC).keys["vol"]); assertEquals(1f, KeyEdit.add(item(), "vol", SEC).v("vol", 0), 0f)
    }
    @Test fun timesCanLeaveOutOneProperty() {
        val it = item("vol" to listOf(Key(0, 1f), Key(SEC, 1f)), "pan" to listOf(Key(SEC, 0f), Key(2 * SEC, 0f)))
        assertEquals(listOf(0L, SEC, 2 * SEC), KeyEdit.times(it)); assertEquals(listOf(SEC, 2 * SEC), KeyEdit.times(it, "vol")); assertEquals(Edit.keyTimes(it), KeyEdit.times(it, "x"))
    }
}
