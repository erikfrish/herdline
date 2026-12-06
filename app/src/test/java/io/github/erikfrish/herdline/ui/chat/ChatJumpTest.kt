package io.github.erikfrish.herdline.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatJumpTest {
    @Test
    fun `an end more than two screens away is snapped near first, then glided to`() {
        // 10 items on screen from item 0, the end at 400: snap to 398, glide the last two.
        assertEquals(398, farJumpStart(first = 0, visible = 10, last = 400))
    }

    @Test
    fun `an end within two screens is glided to all the way`() {
        assertNull(farJumpStart(first = 0, visible = 10, last = 20))
        assertNull(farJumpStart(first = 380, visible = 10, last = 400))
        // A tiny list never snaps past where the reader already is.
        assertNull(farJumpStart(first = 1, visible = 0, last = 3))
    }
}
