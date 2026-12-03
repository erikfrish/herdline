package io.github.erikfrish.herdline.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatOutboxTest {
    private fun sent(id: Long, at: Long = 0) = Outgoing(id, "m$id", at)

    @Test fun aSendStaysUntilAUserMessageNewerThanItsTapAppears() {
        val outbox = mutableListOf(sent(1))
        settleOutbox(outbox, newestUser = "u1", now = 10)
        // The history it was anchored to still ends on u1: the pale bubble stays.
        settleOutbox(outbox, newestUser = "u1", now = 20)
        assertEquals(listOf(1L), outbox.map { it.id })
        settleOutbox(outbox, newestUser = "u2", now = 30)
        assertEquals(emptyList<Long>(), outbox.map { it.id })
    }

    @Test fun eachNewUserMessageTakesOnlyTheOldestWaitingSend() {
        val outbox = mutableListOf(sent(1), sent(2))
        settleOutbox(outbox, newestUser = null, now = 0)
        settleOutbox(outbox, newestUser = "u1", now = 1)
        assertEquals(listOf(2L), outbox.map { it.id })
        settleOutbox(outbox, newestUser = "u1", now = 2)
        assertEquals(listOf(2L), outbox.map { it.id })
        settleOutbox(outbox, newestUser = "u2", now = 3)
        assertEquals(emptyList<Long>(), outbox.map { it.id })
    }

    @Test fun aSendTheHistoryNeverShowsGoesAfterItsWindow() {
        val outbox = mutableListOf(sent(1, at = 0))
        settleOutbox(outbox, newestUser = "u1", now = OUTGOING_KEPT_MS)
        assertEquals(listOf(1L), outbox.map { it.id })
        settleOutbox(outbox, newestUser = "u1", now = OUTGOING_KEPT_MS + 1)
        assertEquals(emptyList<Long>(), outbox.map { it.id })
    }

    @Test fun aSendTheFirstReadAlreadyEndsOnIsSettledNotLeftAsADuplicate() {
        val outbox = mutableListOf(sent(1, at = 1_000))
        settleOutbox(outbox, newestUser = "u1", now = 2_000, newestText = "m1", newestAt = 1_500)
        assertEquals(emptyList<Long>(), outbox.map { it.id })
        // The same text sent long before the tap is an earlier message: the send waits as before.
        val again = mutableListOf(sent(2, at = 1_000_000))
        settleOutbox(again, newestUser = "u1", now = 1_000_001, newestText = "m2", newestAt = 1_000)
        assertEquals(listOf(2L), again.map { it.id })
        settleOutbox(again, newestUser = "u2", now = 1_000_002, newestText = "m2", newestAt = 1_000_001)
        assertEquals(emptyList<Long>(), again.map { it.id })
    }

    @Test fun aNewUserMessageSettlesTheSendWithItsTextNotAnOlderOne() {
        val outbox = mutableListOf(sent(1), sent(2))
        settleOutbox(outbox, newestUser = "u0", now = 0)
        settleOutbox(outbox, newestUser = "u1", now = 1, newestText = "m2")
        assertEquals(listOf(1L), outbox.map { it.id })
    }

    @Test fun aQuoteMarksEveryLineAndLeavesRoomToReply() {
        assertEquals("> a\n> \n> b\n\n", quoted("a\n\nb\n"))
    }
}
