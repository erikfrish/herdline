package io.github.erikfrish.herdline.ui.terminal

import android.view.KeyEvent
import io.github.erikfrish.herdline.ui.components.Haptic
import org.junit.Assert.assertEquals
import org.junit.Test

class ModifierLockTest {
    private val ctrl = KeyEvent.META_CTRL_ON
    private val alt = KeyEvent.META_ALT_ON

    @Test fun oneTapLatchesForTheNextKeyAndASecondSlowTapReleases() {
        val on = latchTap(0, 0, ctrl, doubled = false)
        assertEquals(LatchTap(ctrl, 0, Haptic.Tick), on)
        assertEquals(LatchTap(0, 0, Haptic.Tick), latchTap(on.latched, on.locked, ctrl, doubled = false))
    }

    @Test fun aDoubleTapLocksWithHoldAndTheNextTapReleasesTheLock() {
        val locked = latchTap(ctrl, 0, ctrl, doubled = true)
        assertEquals(LatchTap(ctrl, ctrl, Haptic.Hold), locked)
        // A tap on the locked key releases it, even one that comes fast.
        assertEquals(LatchTap(0, 0, Haptic.Tick), latchTap(locked.latched, locked.locked, ctrl, doubled = true))
    }

    @Test fun lockingOneModifierLeavesTheOthersAsTheyWere() {
        val both = latchTap(ctrl or alt, alt, ctrl, doubled = true)
        assertEquals(LatchTap(ctrl or alt, ctrl or alt, Haptic.Hold), both)
        assertEquals(LatchTap(ctrl, ctrl, Haptic.Tick), latchTap(both.latched, both.locked, alt, doubled = false))
    }
}
