package io.github.erikfrish.herdline.ui.terminal

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HeldFrameTest {
    private val old = Any()
    private val own = Any()
    private val held = HeldFrame<Any>()

    @Test fun aNewViewShowsTheHeldFrameUntilItDrawsItsOwn() {
        assertTrue(held.hold(old))
        // No frame yet, or Terminal still entering: the old screen stays.
        assertSame(old, held.shown(null))
        assertSame(old, held.shown(null))
        assertSame(own, held.shown(own))
        assertNull(held.frame)
    }

    @Test fun onceItsOwnFrameIsDrawnAHeldFrameIsRefused() {
        held.hold(old)
        held.shown(own)
        assertFalse(held.hold(Any()))
        // A later blank (a reconnect of this view) is the background, never the old screen.
        assertNull(held.shown(null))
    }

    @Test fun aDroppedHoldBeforeTheFirstDrawIsTheBackground() {
        held.hold(old)
        assertTrue(held.hold(null))
        assertNull(held.shown(null))
        assertFalse(held.hold(null))
    }
}
