package io.github.erikfrish.herdline.ui.terminal

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModifierOnlyKeyTest {
    /** The key downs a hardware keyboard and `adb shell input text` send for one shifted character. */
    private fun shifted(key: Int) = listOf(KeyEvent.KEYCODE_SHIFT_LEFT, key)

    @Test fun shiftIsNoKeySoNoneOfARunOfShiftedCharactersIsDropped() {
        // "ABCDEFGH" lost every second letter; "Hello,World!Foo_Bar" lost W, ! (Shift+1) and _ (Shift+minus).
        val letters = (KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_H).toList()
        val hello = listOf(
            KeyEvent.KEYCODE_H, KeyEvent.KEYCODE_W, KeyEvent.KEYCODE_1,
            KeyEvent.KEYCODE_F, KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_B,
        )
        for (keys in listOf(letters, hello)) {
            assertEquals(keys, keys.flatMap(::shifted).filterNot(::isModifierOnly))
        }
    }

    @Test fun everyModifierAndLockKeyIsNoKey() {
        listOf(
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT, KeyEvent.KEYCODE_CTRL_LEFT,
            KeyEvent.KEYCODE_CTRL_RIGHT, KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT,
            KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT, KeyEvent.KEYCODE_FUNCTION,
            KeyEvent.KEYCODE_SYM, KeyEvent.KEYCODE_NUM, KeyEvent.KEYCODE_CAPS_LOCK,
            KeyEvent.KEYCODE_NUM_LOCK, KeyEvent.KEYCODE_SCROLL_LOCK,
        ).forEach { assertTrue("$it", isModifierOnly(it)) }
    }

    @Test fun keysThatTypeEditOrMoveStayKeys() {
        // Shift+Tab is BackTab and Ctrl+C a chord only while Tab and C reach the pane as keys.
        listOf(
            KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_COMMA, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_F1,
        ).forEach { assertFalse("$it", isModifierOnly(it)) }
    }
}
