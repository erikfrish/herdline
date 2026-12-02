package io.github.erikfrish.herdline.core

import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeliveryReceiptsTest {
    private val problems = mutableListOf<String>()

    private fun collect(run: (DeliveryReceipts) -> Unit): List<Connection.DeliveryUpdate> {
        val replay = MutableSharedFlow<Connection.DeliveryUpdate>(replay = 64)
        run(DeliveryReceipts(replay) { problems += it })
        return replay.replayCache
    }

    @Test fun anAnswerAfterTheTrackConfirmsItOnce() {
        val got = collect { it.track("r1") { true }; it.settle("r1", confirmed = true, reason = null); it.settle("r1", true, null) }
        assertEquals(listOf<Connection.DeliveryUpdate>(Connection.DeliveryUpdate.Confirmed("r1")), got)
    }

    @Test fun anAnswerThatCameFirstSettlesAtTheTrack() {
        val got = collect { it.settle("r2", confirmed = false, reason = null); it.track("r2") { true } }
        assertEquals(listOf<Connection.DeliveryUpdate>(Connection.DeliveryUpdate.Uncertain("r2")), got)
        assertTrue(problems.isEmpty())
    }

    @Test fun anAnswerNobodyAwaitsThatRefusedIsAProblem() {
        collect { it.settle("r3", confirmed = false, reason = "boom") }
        assertEquals(listOf("boom"), problems)
    }

    @Test fun aLinkGoneBeforeTheTrackSettlesEveryPendingOneUncertain() {
        val got = collect { it.track("a") { true }; it.track("b") { false } }
        assertEquals(setOf<Connection.DeliveryUpdate>(Connection.DeliveryUpdate.Uncertain("a"), Connection.DeliveryUpdate.Uncertain("b")), got.toSet())
    }

    @Test fun theEarlyCacheIsBounded() {
        val got = collect { b ->
            for (i in 0 until 40) b.settle("e$i", true, null)
            b.track("e0") { true }
            b.track("e39") { true }
        }
        // e0 was evicted, so it waits; e39 is still there and confirms.
        assertEquals(listOf<Connection.DeliveryUpdate>(Connection.DeliveryUpdate.Confirmed("e39")), got)
    }
}
