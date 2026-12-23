package com.riyadm.vidkiln

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.riyadm.vidkiln.ui.Lens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LensTest {
    /** The picture is tiny while the keyboard slides in. Zoomed in then and wide again a moment later, it used to ask for a surface of 6480 pixels. */
    @Test fun aGrowingPictureNeverAsksForAHugeSurface() { val l = Lens(); val view = Size(1080f, 600f); val tiny = Size(105f, 59f); l.pinch(Offset(-10f, 0f), Offset(-10f, 0f), 6f, view, tiny, 24f); l.settle(tiny); assertEquals("as sharp as the zoom", 6, l.fine(tiny))
        for (w in listOf(105f, 360f, 540f, 1080f, 1440f, 2400f, 3000f)) for (base in listOf(Size(w, w * 9 / 16), Size(w * 9 / 16, w))) { val f = l.fine(base); assertTrue("$base x $f", f >= 1 && (f == 1 || w * f <= 2160)) } }
}
