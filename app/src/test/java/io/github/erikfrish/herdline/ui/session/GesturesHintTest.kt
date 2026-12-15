package io.github.erikfrish.herdline.ui.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GesturesHintTest {
    @Test
    fun showsUntilDismissedThenNeverAgain() {
        var stored = false
        var writes = 0
        val first = GesturesHintGate({ stored }, { stored = true; writes++ })
        assertTrue(first.due)
        first.dismiss()
        assertFalse(first.due)
        assertEquals(1, writes)
        // A fresh start reads the persisted flag.
        assertFalse(GesturesHintGate({ stored }, { stored = true }).due)
    }
}
