package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.ui.components.NoticeAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerSlotsTest {
    @Test
    fun stopTakesTheSlotOnlyWhileAStoppableTurnHasNoDraft() {
        for (face in SlotFace.entries) {
            assertEquals(PrimaryAction.Stop, primaryAction(face, canStop = true, hasText = false))
        }
        // Typing turns it back into the slot's own verb.
        assertEquals(PrimaryAction.Send, primaryAction(SlotFace.Send, canStop = true, hasText = true))
        assertEquals(PrimaryAction.Steer, primaryAction(SlotFace.Steer, canStop = true, hasText = true))
        assertEquals(PrimaryAction.Queue, primaryAction(SlotFace.Queue, canStop = true, hasText = true))
        assertEquals(PrimaryAction.Steer, primaryAction(SlotFace.Steer, canStop = true, hasText = false, hasAttachments = true))
        assertEquals(PrimaryAction.Queue, primaryAction(SlotFace.Queue, canStop = true, hasText = false, hasAttachments = true))
        assertEquals(PrimaryAction.Send, primaryAction(SlotFace.Send, canStop = true, hasText = false, hasAttachments = true))
        // Nothing to stop: Send stays, and Steer or Queue with no draft show no dead button.
        assertEquals(PrimaryAction.Send, primaryAction(SlotFace.Send, canStop = false, hasText = false))
        assertEquals(PrimaryAction.None, primaryAction(SlotFace.Steer, canStop = false, hasText = false))
        assertEquals(PrimaryAction.None, primaryAction(SlotFace.Queue, canStop = false, hasText = false))
        assertEquals(PrimaryAction.Steer, primaryAction(SlotFace.Steer, canStop = false, hasText = true))
    }

    @Test
    fun theHintNamesTheStateAndOfflineOutranksWorking() {
        assertEquals(FieldHint.Message, fieldHint(offline = false, working = false, queues = false))
        // Only a Queue verb may say queue; otherwise typing steers.
        assertEquals(FieldHint.WorkingSteer, fieldHint(offline = false, working = true, queues = false))
        assertEquals(FieldHint.WorkingQueue, fieldHint(offline = false, working = true, queues = true))
        assertEquals(FieldHint.Offline, fieldHint(offline = true, working = false, queues = false))
        // A draft typed offline is kept, not queued, whatever the agent was doing.
        assertEquals(FieldHint.Offline, fieldHint(offline = true, working = true, queues = true))
        assertEquals(FieldHint.Answer, fieldHint(offline = false, working = true, queues = false, asking = true))
        assertEquals(FieldHint.Offline, fieldHint(offline = true, working = true, queues = false, asking = true))
    }

    @Test
    fun theNoticeLineKeepsOneActionAndLeavesTheRestToThePlusMenu() {
        assertNull(noticeLine(null))
        val check = NoticeAction("Check") {}
        val unlock = NoticeAction("Unlock") {}
        val two = noticeLine(Notice("Not confirmed", check, unlock))!!
        assertSame(check, two.action)
        assertEquals(listOf(unlock), two.overflow)
        assertTrue(two.warning)
        val one = noticeLine(Notice("Restart OMP", unlock, warning = false))!!
        assertSame(unlock, one.action)
        assertTrue(one.overflow.isEmpty())
        val bare = noticeLine(Notice("Sending…", warning = false))!!
        assertNull(bare.action)
        assertTrue(bare.overflow.isEmpty())
    }

    @Test
    fun theCaretShowsOnlyWhileSomethingCanTypeIntoTheField() {
        // Keyboard hidden, no hardware keyboard: no caret, so no blink and no frames.
        assertEquals(false, caretShown(cardOpen = false, imeVisible = false, hardKeyboard = false))
        assertEquals(true, caretShown(cardOpen = false, imeVisible = true, hardKeyboard = false))
        assertEquals(true, caretShown(cardOpen = false, imeVisible = false, hardKeyboard = true))
        // An open card takes the input: no caret under it.
        assertEquals(false, caretShown(cardOpen = true, imeVisible = true, hardKeyboard = true))
    }
}
