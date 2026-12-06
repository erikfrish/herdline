package io.github.erikfrish.herdline.ui.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnterQuietTest {
    private val enter = EnterQuiet().also { it.enter() }

    @Test fun framesBeforeTheLayoutSettledDoNotCount() {
        enter.frame(0, atGrid = true)
        assertFalse(enter.due(5_000))
        assertTrue(enter.closed)
    }

    @Test fun oldSizeFramesKeepItClosed() {
        enter.settled(1_000, atGrid = false)
        enter.frame(1_010, atGrid = false)
        enter.frame(1_200, atGrid = false)
        assertFalse(enter.due(1_000 + EnterQuiet.HOLD_MS - 1))
    }

    @Test fun itOpensOnceFramesAtTheGridAreQuiet() {
        enter.settled(1_000, atGrid = true)
        assertFalse(enter.due(1_000 + EnterQuiet.QUIET_MS - 1))
        assertTrue(enter.due(1_000 + EnterQuiet.QUIET_MS))
    }

    @Test fun eachFrameAtTheGridRestartsTheQuiet() {
        enter.settled(0, atGrid = false)
        enter.frame(50, atGrid = true)
        enter.frame(150, atGrid = true)
        assertFalse(enter.due(50 + EnterQuiet.QUIET_MS))
        assertEquals(EnterQuiet.QUIET_MS, enter.wait(150))
        assertTrue(enter.due(150 + EnterQuiet.QUIET_MS))
    }

    @Test fun itOpensAtTheHoldEvenWithNoFrameAtTheGrid() {
        enter.settled(0, atGrid = false)
        assertEquals(EnterQuiet.HOLD_MS, enter.wait(0))
        assertTrue(enter.due(EnterQuiet.HOLD_MS))
    }

    @Test fun aFrameStreamAtTheGridCannotHoldItPastTheHold() {
        enter.settled(0, atGrid = true)
        var now = 0L
        while (now < EnterQuiet.HOLD_MS) {
            enter.frame(now, atGrid = true)
            assertFalse(enter.due(now))
            now += 50
        }
        assertTrue(enter.due(EnterQuiet.HOLD_MS))
    }

    @Test fun enteringAgainForgetsTheLastVisit() {
        enter.settled(0, atGrid = true)
        enter.open()
        enter.enter()
        assertFalse(enter.due(EnterQuiet.HOLD_MS * 2))
    }
}
