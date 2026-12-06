package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.IngressSend
import io.github.erikfrish.herdline.core.TranscriptBlock
import io.github.erikfrish.herdline.core.TranscriptEntry
import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.core.TranscriptKind
import io.github.erikfrish.herdline.core.TranscriptPage
import io.github.erikfrish.herdline.data.SentRecord
import io.github.erikfrish.herdline.data.SentState
import io.github.erikfrish.herdline.ui.chat.Outgoing
import io.github.erikfrish.herdline.ui.chat.OutgoingPhase
import io.github.erikfrish.herdline.ui.chat.takeOverBubbles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** QA 0.6.190 N3: a send no answer confirmed, and a failed one, once the agent's process is gone. */
class UnconfirmedSendTest {
    private val old = TranscriptIdentity("w1:p1", "t40", 101, "/h/.omp/agent/sessions/x/chat.jsonl")
    private val resumed = old.copy(pid = 202)
    private val other = old.copy(pid = 303, path = "/h/.omp/agent/sessions/x/new.jsonl")
    private val sent = SentRecord("N3b send while omp frozen", "ingress:r1", true, SentState.Uncertain, 1, historyFrom = 500)

    private fun user(offset: Long, text: String) =
        TranscriptEntry("u$offset", null, offset, offset + 1, TranscriptKind.Message, "user", listOf(TranscriptBlock.Text(text, truncated = false)))

    private fun page(vararg entries: TranscriptEntry, size: Long = 900, end: Long = 900) =
        TranscriptPage(resumed, reset = false, size = size, start = 500, end = end, entries = entries.toList())

    @Test fun anUnconfirmedSendStaysUnknownOnlyWhileItsOwnProcessRuns() {
        assertEquals(UnconfirmedFate.Alive, unconfirmedFate(sent, old, old, null))
        // Nothing reads the pane's agent: no one can say.
        assertEquals(UnconfirmedFate.Unknown, unconfirmedFate(sent, old, null, null))
    }

    @Test fun theSameSessionResumedSaysByItsFileWhetherItLanded() {
        assertEquals(UnconfirmedFate.NotSent, unconfirmedFate(sent, old, resumed, page(user(520, "something else"))))
        assertEquals(UnconfirmedFate.Landed, unconfirmedFate(sent, old, resumed, page(user(520, sent.text))))
        // A user message from before the tap is not this send.
        assertEquals(UnconfirmedFate.NotSent, unconfirmedFate(sent, old, resumed, page(user(400, sent.text))))
        // A read that did not reach the file's end cannot say it is not there; no read at all says nothing.
        assertEquals(UnconfirmedFate.Unknown, unconfirmedFate(sent, old, resumed, page(end = 700)))
        assertEquals(UnconfirmedFate.Unknown, unconfirmedFate(sent, old, resumed, null))
        assertEquals(UnconfirmedFate.Unknown, unconfirmedFate(sent.copy(historyFrom = null), old, resumed, page()))
    }

    @Test fun anotherSessionInThePaneNeverHadIt() {
        assertEquals(UnconfirmedFate.NotSent, unconfirmedFate(sent, old, other, null))
    }

    @Test fun anEndpointRecordKeepsWhereTheHistoryEndedAtTheTap() {
        assertEquals(500L, sentAfterIngress(IngressSend.Uncertain("r1"), null, "hi", 9, historyFrom = 500)?.historyFrom)
    }

    @Test fun aNewControllerTakesOverEveryBubbleAClosedOneLeft() {
        // N3a: Chat was left while omp was stopped, its controller closed; the bubble's Retry still called it.
        var stale = 0
        var mine = 0
        val failed = Outgoing(1, "a", 0, record = "r1").apply { failed(retry = { stale++ }, edit = null) }
        val sending = Outgoing(2, "b", 0, record = "r2")
        val someoneElses = Outgoing(3, "c", 0, record = "r9").apply { failed(retry = { stale++ }, edit = null) }
        takeOverBubbles(
            listOf(failed, sending, someoneElses),
            mine = setOf("r1", "r2"),
            failed = { it.failed(retry = { mine++ }, edit = null) },
            unconfirmed = { out -> out.onDiscard = { mine++ } },
        )
        failed.onRetry!!()
        assertEquals(1 to 0, mine to stale)
        // Nobody is left to answer a send still on its way: not confirmed, with Discard.
        assertEquals(OutgoingPhase.Unconfirmed, sending.phase)
        sending.onDiscard!!()
        assertEquals(2, mine)
        someoneElses.onRetry!!()
        assertEquals(1, stale)
        assertSame(OutgoingPhase.Failed, someoneElses.phase)
    }

    @Test fun aRefusedSendWrittenForAnotherSessionSaysWhereItsRetryGoes() {
        // QA 0.6.190 e: the composer already followed the new session, so the button said Retry.
        val out = Outgoing(1, "a", 0, record = "r1").apply { failed(retry = {}, edit = null); session = old.path }
        assertEquals(true, io.github.erikfrish.herdline.ui.chat.retriesToNewSession(out, other.path))
        assertEquals(false, io.github.erikfrish.herdline.ui.chat.retriesToNewSession(out, resumed.path))
        assertEquals(false, io.github.erikfrish.herdline.ui.chat.retriesToNewSession(out, null))
    }

    @Test fun aResendTakesThePlaceOfTheBubbleNoAnswerConfirmed() {
        // QA 0.6.190 F-C1: Unlock + Send left the first bubble under the reply as a ghost.
        val held = Outgoing(1, "C1 held then check", 0, record = "r1").apply { phase = OutgoingPhase.Unconfirmed }
        val delivered = Outgoing(2, "C1 held then check", 0, record = "r0").apply { phase = OutgoingPhase.Sent }
        val other = Outgoing(3, "something else", 0, record = "r2").apply { phase = OutgoingPhase.Unconfirmed }
        assertEquals(listOf(held), io.github.erikfrish.herdline.ui.chat.replacedBy(listOf(held, delivered, other), "C1 held then check"))
    }
}
