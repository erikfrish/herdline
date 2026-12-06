package io.github.erikfrish.herdline.ui.session

import org.junit.Assert.assertEquals
import org.junit.Test

class RefusalNotesTest {
    private val notes = RefusalNotes()

    @Test fun heldDownTypingThatIsRefusedSaysSoOnceUntilAnInputGoesThrough() {
        assertEquals(listOf(true, false, false), List(3) { notes.typed(sent = false) })
        assertEquals(false, notes.typed(sent = true))
        assertEquals(listOf(true, false), List(2) { notes.typed(sent = false) })
    }

    @Test fun aRefusedPasteAlwaysSaysSoAndAnAcceptedOneEndsTheStreak() {
        assertEquals(true, notes.typed(sent = false))
        assertEquals(true, notes.pasted(sent = false))
        assertEquals(true, notes.pasted(sent = false))
        assertEquals(false, notes.typed(sent = false))
        assertEquals(false, notes.pasted(sent = true))
        assertEquals(true, notes.typed(sent = false))
    }

    @Test fun sentInputNeverShowsTheNote() {
        assertEquals(false, notes.typed(sent = true))
        assertEquals(false, notes.pasted(sent = true))
    }
}
