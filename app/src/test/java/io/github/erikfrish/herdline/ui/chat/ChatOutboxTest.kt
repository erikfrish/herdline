package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.data.PendingSend
import io.github.erikfrish.herdline.data.PendingState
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

    @Test fun aFirstPromptTheHistoryShowsBelowALaterSteerNeverLingers() {
        // An omp-native session written only once its first turn ended: the prompt and the steer
        // that followed it reach the history in one read, the steer the newest.
        val prompt = Outgoing(1, "hello", 1_000).also { it.phase = OutgoingPhase.Sent }
        val steer = Outgoing(2, "native stop", 5_000).also { it.phase = OutgoingPhase.Sent }
        val outbox = mutableListOf(prompt, steer)
        settleOutbox(outbox, newestUser = null, now = 6_000)
        val users = listOf(ChatItem.User("u1", "hello", 2_000), ChatItem.User("u2", "native stop", 31_000))
        assertEquals(listOf(1L), landedEarlier(outbox, users).map { it.id })
        settleOutbox(outbox, newestUser = "u2", now = 32_000, newestText = "native stop", newestAt = 31_000, users = users)
        assertEquals(emptyList<Long>(), outbox.map { it.id })

        // Not yet seen against any history: the same, by text and time.
        val fresh = mutableListOf(Outgoing(3, "hello", 1_000).also { it.phase = OutgoingPhase.Sent }, Outgoing(4, "native stop", 5_000).also { it.phase = OutgoingPhase.Sent })
        settleOutbox(fresh, newestUser = "u2", now = 32_000, newestText = "native stop", newestAt = 31_000, users = users)
        assertEquals(emptyList<Long>(), fresh.map { it.id })

        // A message older than a send's baseline is not that send: it keeps waiting.
        val later = mutableListOf(Outgoing(5, "hello", 40_000))
        settleOutbox(later, newestUser = "u2", now = 40_000)
        val more = users + ChatItem.User("u3", "other", 41_000)
        assertEquals(emptyList<Long>(), landedEarlier(later, more).map { it.id })
        // Each history message lands one send only: a second "hello" sent after it still waits.
        val twice = mutableListOf(Outgoing(6, "hello", 1_000), Outgoing(7, "hello", 1_500))
        settleOutbox(twice, newestUser = null, now = 1_600)
        assertEquals(listOf(6L), landedEarlier(twice, more).map { it.id })
    }

    @Test fun onlyASendTheAgentTookGoesAfterItsWindowWithoutTheHistory() {
        val taken = sent(1, at = 0).also { it.phase = OutgoingPhase.Sent }
        val outbox = mutableListOf(taken)
        settleOutbox(outbox, newestUser = "u1", now = OUTGOING_KEPT_MS)
        assertEquals(listOf(1L), outbox.map { it.id })
        settleOutbox(outbox, newestUser = "u1", now = OUTGOING_KEPT_MS + 1)
        assertEquals(emptyList<Long>(), outbox.map { it.id })
        // Not confirmed delivered (on its way, or no answer said): it never goes by itself.
        val unsure = mutableListOf(sent(2, at = 0), sent(3, at = 0).also { it.phase = OutgoingPhase.Unconfirmed })
        settleOutbox(unsure, newestUser = "u1", now = 0)
        settleOutbox(unsure, newestUser = "u1", now = OUTGOING_KEPT_MS * 10)
        assertEquals(listOf(2L, 3L), unsure.map { it.id })
    }

    private fun pending(id: String, state: PendingState) = PendingSend(id, "text $id", emptyList(), 5, state)

    @Test fun aNewMemoryShowsEverySendNotConfirmedDeliveredAgain() {
        // A reconnect or restart: the memory is new, the draft still holds them.
        val memory = ChatMemory()
        val held = listOf(pending("r1", PendingState.Unconfirmed), pending("r2", PendingState.Failed))
        val back = memory.restore("p", held)
        assertEquals(listOf("r1" to OutgoingPhase.Unconfirmed, "r2" to OutgoingPhase.Failed), back.map { it.record to it.phase })
        assertEquals(listOf("text r1", "text r2"), memory.of("p").outbox.map { it.text })
        // Shown once: a second pass adds nothing.
        assertEquals(emptyList<Outgoing>(), memory.restore("p", held))
    }

    @Test fun aPendingSendLeavesTheDraftOnlyOnceItsBubbleWent() {
        val memory = ChatMemory()
        val held = listOf(pending("r1", PendingState.Unconfirmed), pending("r2", PendingState.Unconfirmed))
        memory.restore("p", held)
        assertEquals(emptyList<String>(), settledPending(memory.of("p").outbox, held))
        // The history showed r1 (or the user discarded it): only r1 is settled.
        memory.unsend("p", memory.of("p").outbox.first { it.record == "r1" })
        assertEquals(listOf("r1"), settledPending(memory.of("p").outbox, held))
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

    @Test fun theHistorysOwnCopyOfASendIsNamedBeforeItIsSettledSoItIsNeverDrawnTwice() {
        val memory = ChatMemory()
        val out = memory.post("p", "fix the build")!!
        val outbox = memory.of("p").outbox
        settleOutbox(outbox, newestUser = "u1", now = System.currentTimeMillis())
        out.phase = OutgoingPhase.Sent
        // The frame the history shows it: Chat leaves this bubble out right away.
        assertEquals(out, landedSend(outbox, newestUser = "u2", newestText = "fix the build"))
        settleOutbox(outbox, newestUser = "u2", now = System.currentTimeMillis(), newestText = "fix the build")
        assertEquals(emptyList<Long>(), outbox.map { it.id })
        assertEquals(null, landedSend(outbox, newestUser = "u2", newestText = "fix the build"))
    }

    @Test fun aFailedSendIsNeitherTakenByANewerMessageNorExpiredAndARetryLandsInItsPlace() {
        val memory = ChatMemory()
        val outbox = memory.of("p").outbox
        val failed = sent(1, at = 0).also(outbox::add)
        settleOutbox(outbox, newestUser = "u1", now = 0)
        failed.failed(retry = {}, edit = {})
        // A message sent from the desktop meanwhile is not this one.
        settleOutbox(outbox, newestUser = "u2", now = OUTGOING_KEPT_MS * 2, newestText = "other")
        assertEquals(listOf(failed), outbox.toList())
        // Retry: the failed bubble gives way to a new send of the same text, which the history then settles.
        memory.unsend("p", failed)
        val again = memory.post("p", "m1")!!
        assertEquals(OutgoingPhase.Sending, again.phase)
        settleOutbox(outbox, newestUser = "u2", now = System.currentTimeMillis())
        settleOutbox(outbox, newestUser = "u3", now = System.currentTimeMillis(), newestText = "m1")
        assertEquals(emptyList<Outgoing>(), outbox.toList())
    }

    @Test fun aFailedSendCarriesItsDismissAndLosesItWhenItGoesAgain() {
        val outbox = ChatMemory().of("p").outbox
        val failed = sent(1, at = 0).also(outbox::add)
        var dismissed = 0
        failed.failed(retry = {}, edit = {}, dismiss = { dismissed++ })
        failed.onDismiss!!()
        assertEquals(1, dismissed)
        failed.failed(retry = null, edit = null)
        assertEquals(null, failed.onDismiss)
    }

    @Test fun aQuoteMarksEveryLineAndLeavesRoomToReply() {
        assertEquals("> a\n> \n> b\n\n", quoted("a\n\nb\n"))
    }

    @Test
    fun aQueuedSendIsNotTakenForAnotherMessageAndNeverExpires() {
        val waiting = Outgoing(1, "then run the tests", 0).also { it.phase = OutgoingPhase.Queued }
        val outbox = mutableListOf(waiting)
        settleOutbox(outbox, "u1", 1_000)
        settleOutbox(outbox, "u2", OUTGOING_KEPT_MS * 2, "typed at the desktop")
        assertEquals(listOf(waiting), outbox)
        settleOutbox(outbox, "u3", OUTGOING_KEPT_MS * 2, "then run the tests")
        assertEquals(emptyList<Outgoing>(), outbox)
    }
}
