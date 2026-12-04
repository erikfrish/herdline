package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.ui.components.NoticeAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerSlotsTest {
    @Test
    fun stopTakesTheSlotOnlyWhileAStoppableTurnHasAnEmptyField() {
        for (face in SlotFace.entries) {
            assertEquals(PrimaryAction.Stop, primaryAction(face, canStop = true, hasText = false))
        }
        // Typing turns it back into the slot's own verb.
        assertEquals(PrimaryAction.Send, primaryAction(SlotFace.Send, canStop = true, hasText = true))
        assertEquals(PrimaryAction.Steer, primaryAction(SlotFace.Steer, canStop = true, hasText = true))
        assertEquals(PrimaryAction.Queue, primaryAction(SlotFace.Queue, canStop = true, hasText = true))
        // Nothing to stop: the slot is the verb, text or not.
        assertEquals(PrimaryAction.Send, primaryAction(SlotFace.Send, canStop = false, hasText = false))
        assertEquals(PrimaryAction.Steer, primaryAction(SlotFace.Steer, canStop = false, hasText = false))
    }

    @Test
    fun theHintNamesTheStateAndOfflineOutranksWorking() {
        assertEquals(FieldHint.Message, fieldHint(offline = false, working = false))
        assertEquals(FieldHint.WorkingQueue, fieldHint(offline = false, working = true))
        assertEquals(FieldHint.Offline, fieldHint(offline = true, working = false))
        // A draft typed offline is kept, not queued, whatever the agent was doing.
        assertEquals(FieldHint.Offline, fieldHint(offline = true, working = true))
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
}
