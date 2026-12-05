package io.github.erikfrish.herdline.ui.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutSettleTest {
    private val settle = LayoutSettle()

    @Test fun notDueUntilQuiet() {
        settle.arm(1_000)
        assertFalse(settle.due(1_050, fontsIn = true))
        assertTrue(settle.due(1_000 + LayoutSettle.QUIET_MS, fontsIn = true))
    }

    @Test fun everyMoveRestartsTheQuietPeriod() {
        settle.arm(0)
        settle.moved(80)
        assertFalse(settle.due(150, fontsIn = true))
        settle.moved(170)
        assertFalse(settle.due(260, fontsIn = true))
        assertTrue(settle.due(270, fontsIn = true))
    }

    @Test fun waitsForTheFont() {
        settle.arm(0)
        assertFalse(settle.due(500, fontsIn = false))
        assertTrue(settle.due(500, fontsIn = true))
    }

    @Test fun neverHeldPastTheCap() {
        settle.arm(0)
        settle.moved(LayoutSettle.MAX_MS - 10)
        assertTrue(settle.due(LayoutSettle.MAX_MS, fontsIn = false))
    }

    @Test fun movesOutsideAnArmedSettleAreIgnored() {
        settle.moved(500)
        settle.arm(1_000)
        assertEquals(LayoutSettle.QUIET_MS, settle.wait(1_000))
        settle.fire()
        assertFalse(settle.due(5_000, fontsIn = true))
    }
}
