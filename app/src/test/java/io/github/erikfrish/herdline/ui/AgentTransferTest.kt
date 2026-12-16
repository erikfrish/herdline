package io.github.erikfrish.herdline.ui

import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.data.Draft
import io.github.erikfrish.herdline.data.SentRecord
import io.github.erikfrish.herdline.data.SentState
import io.github.erikfrish.herdline.ui.session.sharedOnto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTransferTest {
    private val alice = TranscriptIdentity("w1:p4", "term_4", 4100, "/h/.omp/agent/sessions/w/a.jsonl")

    @Test
    fun sharedTextGoesAfterWhatTheDraftHoldsAndKeepsItsBinding() {
        val draft = Draft(text = "fix the build", selectionStart = 13, selectionEnd = 13, boot = "b1", agent = "omp", instance = alice)
        val next = sharedOnto(draft, "https://example.org", "b2", "claude", null, 5)!!
        assertEquals("fix the build\nhttps://example.org", next.text)
        assertEquals(next.text.length, next.selectionEnd)
        // A written draft is never rebound by a share.
        assertEquals("b1", next.boot)
        assertEquals(alice, next.instance)
    }

    @Test
    fun aCursorInsideTheDraftStaysWhereTheUserLeftIt() {
        val next = sharedOnto(Draft(text = "abcdef", selectionStart = 2, selectionEnd = 2, boot = "b", agent = "omp"), "x", "b", "omp", null, 1)!!
        assertEquals(2, next.selectionStart)
    }

    @Test
    fun anEmptyDraftFollowsThePaneItWasSharedTo() {
        val next = sharedOnto(null, "text", "b2", "omp", alice, 5)!!
        assertEquals("text", next.text)
        assertEquals("b2", next.boot)
        assertEquals(alice, next.instance)
        // A chat agent that names no session yet is bound to the first it names.
        assertTrue(sharedOnto(null, "text", "b2", "omp", null, 5)!!.awaitsSession)
    }

    @Test
    fun aHeldDraftTakesNothing() {
        val held = Draft(text = "sent", sent = SentRecord("sent", "r", true, SentState.Uncertain, 1))
        assertNull(sharedOnto(held, "x", "b", "omp", null, 1))
    }

    @Test
    fun twoSharesBeforeAPickAreOneAndNeitherIsLost() {
        val first = mergedShare(null, "one", external = true)!!
        val both = mergedShare(first, "two", external = false)!!
        assertEquals("one\n\ntwo", both.text)
        assertTrue(both.external)
        assertNull(mergedShare(first, "x".repeat(SHARE_MAX_CHARS), external = true))
    }

    @Test
    fun aShareArrivingWhileAnotherWasBeingAddedStaysPending() {
        val done = PendingShare("one")
        assertNull(afterDelivered(done, done))
        assertEquals(PendingShare("two"), afterDelivered(PendingShare("one\n\ntwo"), done))
        val code = "    return result\n"
        assertEquals(PendingShare(code, true), afterDelivered(mergedShare(done, code, true), done))
    }

    @Test
    fun onlyPlainTextSharesAreTaken() {
        assertTrue(isTextShare("android.intent.action.SEND", "text/plain"))
        assertTrue(isTextShare("android.intent.action.SEND", "text/plain; charset=utf-8"))
        assertEquals(false, isTextShare("android.intent.action.SEND", "image/png"))
        assertEquals(false, isTextShare("android.intent.action.VIEW", "text/plain"))
        assertEquals(false, isTextShare("android.intent.action.SEND", null))
    }
}
