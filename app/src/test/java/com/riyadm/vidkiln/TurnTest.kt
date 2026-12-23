package com.riyadm.vidkiln

import com.riyadm.vidkiln.ui.quarter
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnTest {
    /** The rotate button lets go once the phone was really turned, whichever way, and not because it is tilted a little. */
    @Test fun onlyARealTurnCounts() { for ((a, b) in listOf(0 to 90, 0 to 270, 350 to 80, 90 to 0, 270 to 350, 10 to 285)) assertTrue("$a to $b", quarter(a, b)); for ((a, b) in listOf(0 to 0, 0 to 40, 350 to 20, 90 to 130, 0 to 180, 270 to 300)) assertFalse("$a to $b", quarter(a, b)) }
}
