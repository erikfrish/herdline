package io.github.erikfrish.herdline.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/** The blocked row's warning comes only from settled facts. */
class BlockedAnswerTest {
    private fun answer(
        blocked: Boolean = true, shown: Boolean = false, readOnlyProbe: Boolean = false, dialogsPending: Boolean = false,
        controlBound: Boolean = true, controlSupported: Boolean? = null, asksSupported: Boolean? = null,
        noControl: Boolean = false, waitedMs: Long = 0,
    ) = blockedAnswer(blocked, shown, readOnlyProbe, dialogsPending, controlBound, controlSupported, asksSupported, noControl, waitedMs)

    @Test
    fun anAskedOmpWhoseCapabilityIsUnsettledWarnsNothingYet() {
        assertEquals(BlockedAnswer.Pending, answer())
        assertEquals(BlockedAnswer.Pending, answer(controlSupported = true))
        assertEquals(BlockedAnswer.Pending, answer(dialogsPending = true, controlSupported = true, asksSupported = true, waitedMs = ASK_GRACE_MS))
    }

    @Test
    fun supportedAsksWithNoDialogsWarnOnlyAfterTheGrace() {
        assertEquals(BlockedAnswer.Pending, answer(controlSupported = true, asksSupported = true, waitedMs = ASK_GRACE_MS - 1))
        assertEquals(BlockedAnswer.NeedsTerminal, answer(controlSupported = true, asksSupported = true, waitedMs = ASK_GRACE_MS))
    }

    @Test
    fun knownAbsenceWarnsAtOnce() {
        assertEquals(BlockedAnswer.NeedsTerminal, answer(controlSupported = true, asksSupported = false))
        assertEquals(BlockedAnswer.NeedsTerminal, answer(controlSupported = false))
        assertEquals(BlockedAnswer.NeedsTerminal, answer(noControl = true))
        assertEquals(BlockedAnswer.NeedsTerminal, answer(readOnlyProbe = true, dialogsPending = true))
        assertEquals(BlockedAnswer.NeedsTerminal, answer(controlBound = false))
    }

    @Test
    fun anAgentWithNoControlLineDoesNotWaitOnAFirstRead() {
        assertEquals(BlockedAnswer.NeedsTerminal, answer(controlBound = false, dialogsPending = false))
        assertEquals(BlockedAnswer.Pending, answer(controlBound = false, dialogsPending = true))
    }

    @Test
    fun aNeverSettlingProbeEndsInTheWarningAfterTheCap() {
        assertEquals(BlockedAnswer.NeedsTerminal, answer(waitedMs = ASK_SETTLE_CAP_MS))
        assertEquals(BlockedAnswer.NeedsTerminal, answer(dialogsPending = true, waitedMs = ASK_SETTLE_CAP_MS))
    }

    @Test
    fun cardsOrNoBlockShowNoRow() {
        assertEquals(BlockedAnswer.Hidden, answer(shown = true, noControl = true))
        assertEquals(BlockedAnswer.Hidden, answer(blocked = false, noControl = true))
    }
}
