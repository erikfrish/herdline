package io.github.erikfrish.herdline.ui.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PasteGuardTest {
    @Test
    fun lineBreaksAndEscapeSequencesAskFirst() {
        assertFalse(pasteNeedsConfirm("git status"))
        assertTrue(pasteNeedsConfirm("git status\n"))
        assertTrue(pasteNeedsConfirm("git status\r\n"))
        assertTrue(pasteNeedsConfirm("\u001b[1m"))
        assertTrue(pasteNeedsConfirm("a\nb"))
        assertTrue(pasteNeedsConfirm("a\rb"))
    }

    @Test
    fun theConfirmationShowsControlCharactersAndCutsLongText() {
        assertEquals("a\u2400b", pastePreview("a\u001bb"))
        assertEquals("1\n2\n…", pastePreview("1\n2\n3\n4", maxLines = 2))
        assertEquals("1\n2", pastePreview("1\r\n2\r\n"))
        assertEquals("x".repeat(10) + "…", pastePreview("x".repeat(50), maxChars = 10))
    }
}
