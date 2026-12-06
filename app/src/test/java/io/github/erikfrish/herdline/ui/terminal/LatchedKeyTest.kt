package io.github.erikfrish.herdline.ui.terminal

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class LatchedKeyTest {
    private val ctrl = KeyEvent.META_CTRL_ON
    private val alt = KeyEvent.META_ALT_ON
    private val shift = KeyEvent.META_SHIFT_ON

    @Test fun aBarKeyUnderCtrlOrAltIsAChord() {
        assertEquals(Latched.Chord('/'.code, ctrl), latched("/", ctrl))
        assertEquals(Latched.Chord('x'.code, alt), latched("x", alt))
    }

    @Test fun shiftUpperCasesTheOneCharacterAlsoInAChord() {
        assertEquals(Latched.Text("A"), latched("a", shift))
        assertEquals(Latched.Chord('C'.code, ctrl or shift), latched("c", ctrl or shift))
    }

    @Test fun withoutALatchOrForLongerTextTheTextGoesAsItIs() {
        assertEquals(Latched.Text("/"), latched("/", 0))
        assertEquals(Latched.Text("ls -la"), latched("ls -la", ctrl))
    }

    @Test fun aCharacterOutsideTheBasicPlaneIsOneCharacter() {
        val emoji = String(Character.toChars(0x1F600))
        assertEquals(Latched.Chord(0x1F600, ctrl), latched(emoji, ctrl))
    }
}
