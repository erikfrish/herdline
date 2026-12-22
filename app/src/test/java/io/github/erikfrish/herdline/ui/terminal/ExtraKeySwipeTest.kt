package io.github.erikfrish.herdline.ui.terminal

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExtraKeySwipeTest {
    @Test
    fun arrowsAdvertiseAndSendTheirMatchingNavigationKey() {
        fun check(arrow: Int, code: Int, label: String) {
            assertEquals(code, swipeUpKeyCode(arrow))
            assertNull(swipeUpKeyCode(arrow, repeating = true))
            assertEquals(label, swipeUpLabel(arrow))
        }
        check(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MOVE_HOME, "Home")
        check(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MOVE_END, "End")
        check(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP, "PgUp")
        check(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, "PgDn")
        assertNull(swipeUpKeyCode(KeyEvent.KEYCODE_DEL))
        assertNull(swipeUpLabel(KeyEvent.KEYCODE_DEL))
    }

    @Test
    fun quickKeysSendTheDisplayedCtrlChordRatherThanLiteralCaretText() {
        val ctrl = KeyEvent.META_CTRL_ON
        val chords = CtrlQuickKeys.associate { it.label to latched(it.text, ctrl) }
        for (letter in "CDZRLAE") {
            assertEquals(Latched.Chord(letter.lowercaseChar().code, ctrl), chords["^$letter"])
        }
    }
}
