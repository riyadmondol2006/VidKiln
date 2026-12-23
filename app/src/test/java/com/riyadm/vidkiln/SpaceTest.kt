package com.riyadm.vidkiln

import com.riyadm.vidkiln.model.*
import com.riyadm.vidkiln.ui.Space
import org.junit.Assert.*
import org.junit.Test

class SpaceTest {
    private fun sound(motion: String, vararg p: Pair<String, Float>) = Item(kind = Kind.AUDIO, dur = 12 * SEC, spatial = motion, props = mapOf(*p))
    private fun near(what: String, want: Float, got: Float) = assertEquals(what, want, got, .01f)

    @Test fun planMatchesTheMovement() {
        val i = sound("lr", "sp.d" to 2f); near("starts left", -90f, Space.at(i, 0).az); near("ends right", 90f, Space.at(i, i.dur).az); assertTrue(Space.place(Space.at(i, 0)).x < 0); assertTrue(Space.place(Space.at(i, i.dur)).x > 0); near("half way it is in front", 0f, Space.place(Space.at(i, i.dur / 2)).x); assertTrue(Space.place(Space.at(i, i.dur / 2)).y < 0)
        val f = sound("fb", "sp.d" to 1f); near("comes from further away", 5f, Space.at(f, 0).dist); assertTrue(Space.place(Space.at(f, f.dur)).y > 0); assertEquals(121, Space.path(i).size); assertTrue("nothing moves", Space.path(sound("manual")).isEmpty())
    }
    @Test fun planGoesBothWays() { for (d in listOf(0f, .5f, 1f, 3f, 10f)) near("$d m", d, Space.meters(Space.ring(d))); for (a in listOf(-170f, -90f, 0f, 45f, 135f)) near("$a", a, Space.angle(Space.place(Space.Spot(a, 0f, 3f)))) }
    @Test fun nearerEarIsLouder() { val (l, r) = Space.ears(Space.Spot(60f, 0f, 1f), 0f); assertTrue(r > l); near("right ear", 1 / 1.55f, r); near("left ear", (1 - .55f * .866f) / 1.55f, l); val (a, b) = Space.ears(Space.Spot(180f, 0f, 0f), 0f); near("same behind", a, b); near("softer behind", .86f, a) }
    @Test fun spokenPosition() { assertEquals("in front, 1.0 m away", Space.say(Space.Spot(0f, 0f, 1f)).replace(',', '.').replaceFirst('.', ',')); assertTrue(Space.say(Space.Spot(-40f, 20f, 2f)).startsWith("40° left")); assertTrue(Space.say(Space.Spot(-40f, 20f, 2f)).endsWith("20° up")) }

}
