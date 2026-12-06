package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.ComposerCheck
import io.github.erikfrish.herdline.core.IngressProbe
import io.github.erikfrish.herdline.core.IngressSend
import io.github.erikfrish.herdline.core.IngressState
import io.github.erikfrish.herdline.core.REASON_UNSUPPORTED
import io.github.erikfrish.herdline.data.Draft
import io.github.erikfrish.herdline.data.PendingSend
import io.github.erikfrish.herdline.data.PendingState
import io.github.erikfrish.herdline.data.SentRecord
import io.github.erikfrish.herdline.data.SentState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Chat's optimistic send: the text leaves the editor with the tap, and the answer moves its bubble on. */
class OptimisticSendTest {
    private val queued = SentRecord("fix the build", "ingress:r1", submit = true, SentState.Queued, at = 2)
    private val inFlight = Draft("", 0, 0, boot = "boot1", agent = "omp", sent = queued, updatedAt = 2)

    @Test fun anAcceptedSendIsSentUnlessTheAgentsQueueShowsIt() {
        val accepted = IngressSend.Accepted("r1", "prompt", IngressState(idle = false, queued = emptyList()))
        assertEquals(BubbleStep.Sent, bubbleAfter(accepted, typed = false, editorFree = true, queuedHere = false))
        // A queued follow-up is listed with Withdraw: its bubble goes rather than say it twice.
        assertEquals(BubbleStep.Unsend, bubbleAfter(accepted, typed = false, editorFree = false, queuedHere = true))
    }

    @Test fun aRefusalKeepsTheBubbleFailedForRetryWhateverTheEditorHolds() {
        val refused = IngressSend.Refused("agent_blocked")
        assertEquals(BubbleStep.Failed, bubbleAfter(refused, typed = false, editorFree = true, queuedHere = false))
        assertEquals(BubbleStep.Failed, bubbleAfter(refused, typed = false, editorFree = false, queuedHere = false))
    }

    @Test fun noEndpointTypesTheTextFromTheEditorOnlyWhenNothingWasWrittenSince() {
        assertEquals(BubbleStep.TypeIn, bubbleAfter(IngressSend.Absent, typed = true, editorFree = true, queuedHere = false))
        // The user's new words are never overwritten, and a Retry would ask the same absent endpoint.
        assertEquals(BubbleStep.FailedNoRetry, bubbleAfter(IngressSend.Absent, typed = true, editorFree = false, queuedHere = false))
        assertEquals(BubbleStep.TypeIn, bubbleAfter(IngressSend.Refused(REASON_UNSUPPORTED), typed = true, editorFree = true, queuedHere = false))
    }

    @Test fun doubtNeitherFailsNorConfirmsTheBubble() {
        assertEquals(BubbleStep.Doubt, bubbleAfter(IngressSend.Uncertain("r1"), typed = false, editorFree = true, queuedHere = false))
    }

    @Test fun theUserTypesOnWhileADetachedSendIsOnItsWay() {
        // The record is unsettled until the answer, yet the field is the user's again.
        assertTrue(inFlight.unsettled)
        val typed = editedDraft(inFlight, sending = true, "and the tests", 13, 13, detached = true)
        assertEquals("and the tests", typed?.text)
        assertEquals(queued, typed?.sent)
        // A send that keeps its text in the editor stays frozen until its answer, as before.
        assertNull(editedDraft(inFlight.copy(text = "fix the build"), sending = true, "fix the build!", 14, 14))
    }

    @Test fun theKeyboardsLateCommitOfTheSentWordIsNotTyping() {
        assertTrue(lateCommit("fix the build", "build", sinceClearMs = 50))
        assertFalse(lateCommit("fix the build", "build", sinceClearMs = LATE_COMMIT_MS + 1))
        // A new word, even right away, is the user's.
        assertFalse(lateCommit("fix the build", "and", sinceClearMs = 50))
        assertFalse(lateCommit("fix the build", " ", sinceClearMs = 50))
    }

    @Test fun sendWaitsForNoProbeWhereTheDraftIsBoundToAnEndpointProgram() {
        val paneRefused = ComposerCheck.Gate(false, "editor_hidden")
        // Before the first probe answers, the pane's check does not speak for the endpoint.
        assertEquals(true, composerSendGate(true, null, paneRefused, endpointExpected = true)?.ok)
        assertEquals(true, composerSendGate(true, null, null, endpointExpected = true)?.ok)
        // A program without an endpoint still goes by the pane's check.
        assertEquals(paneRefused, composerSendGate(true, null, paneRefused, endpointExpected = false))
        // A real refusal still holds it.
        assertEquals(REASON_UNSUPPORTED, composerSendGate(true, IngressProbe.Unsupported(listOf("send")), null, endpointExpected = true)?.reason)
        assertEquals(paneRefused, composerSendGate(true, IngressProbe.Absent, paneRefused, endpointExpected = true))
    }

    @Test fun eachAnswerLeavesThePendingSendWhereARestartFindsIt() {
        val waiting = PendingSend("r1", "fix the build", emptyList(), 2, PendingState.Sending)
        val other = waiting.copy(id = "r2")
        val draft = Draft().withPending(waiting).withPending(other)
        // Taken by the agent, shown in its queue, or typed into the pane: no bubble comes back after a restart.
        for (step in listOf(BubbleStep.Sent, BubbleStep.Unsend, BubbleStep.TypeIn)) {
            assertEquals(listOf(other), draft.pendingAfter("r1", step).pending)
        }
        // Refused: it comes back failed, with Retry; in doubt: it comes back not confirmed, never as sent.
        for (step in listOf(BubbleStep.Failed, BubbleStep.FailedNoRetry)) {
            assertEquals(listOf(waiting.copy(state = PendingState.Failed), other), draft.pendingAfter("r1", step).pending)
        }
        assertEquals(PendingState.Unconfirmed, draft.pendingAfter("r1", BubbleStep.Doubt).pending.first().state)
        assertEquals(other, draft.pendingAfter("r1", BubbleStep.Doubt).pending.last())
    }
}
