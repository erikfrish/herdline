package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AttachmentKind
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.TranscriptBlock
import io.github.erikfrish.herdline.core.TranscriptEntry
import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.core.TranscriptKind
import io.github.erikfrish.herdline.core.TranscriptPage
import io.github.erikfrish.herdline.data.Binding
import io.github.erikfrish.herdline.data.Draft
import io.github.erikfrish.herdline.data.DraftAttachment
import io.github.erikfrish.herdline.data.SentRecord
import io.github.erikfrish.herdline.data.SentState
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** TC-RCPT: a receipt nothing watches proves only that Herdr took the input. */
class HandedReceiptTest {
    private val answeredAt = 1_000_000L

    private fun file(id: String) = DraftAttachment(id, "content://$id", AttachmentKind.entries.first(), "$id.png", size = 1L)

    @Test
    fun anUnwatchedReceiptSettlesHandedClearsTheEditorAndDropsItsFiles() {
        val queued = Draft(
            text = "tc-rcpt-ok",
            sent = SentRecord("tc-rcpt-ok", "r1", submit = true, SentState.Queued, answeredAt - 100),
            attachments = listOf(file("a1"), file("a2")),
        )
        assertTrue(queued.unsettled)
        val after = answeredDraft(queued, "tc-rcpt-ok", "tc-rcpt-ok", "r1", submit = true, watched = false, historyFrom = 7, carried = setOf("a1"), now = answeredAt)
        assertEquals(SentState.Handed, after.sent?.state)
        assertNull(after.sent?.historyFrom)
        assertEquals("", after.text)
        assertEquals(listOf("a2"), after.attachments.map { it.id })
        assertFalse(after.unsettled)
        assertTrue(after.copy(text = "next").mayDeliver(Binding.Bound))
        assertEquals(HANDED_WINDOW, sentNoticeLeft(after.sent, answeredAt))
        // Typed while the answer was on its way: kept, cursor at its end.
        val typed = answeredDraft(queued, "tc-rcpt-ok more", "tc-rcpt-ok", "r1", submit = true, watched = false, historyFrom = null, carried = emptySet(), now = answeredAt)
        assertEquals("tc-rcpt-ok more", typed.text)
        assertEquals(typed.text.length, typed.selectionStart)
    }

    @Test
    fun aWatchedReceiptStillWaitsInPaneWithTheEditorAndFiles() {
        val queued = Draft(text = "hi", attachments = listOf(file("a1")))
        val after = answeredDraft(queued, "hi", "hi", "r1", submit = true, watched = true, historyFrom = 7, carried = setOf("a1"), now = answeredAt)
        assertEquals(SentState.InPane, after.sent?.state)
        assertEquals("hi", after.text)
        assertEquals(listOf("a1"), after.attachments.map { it.id })
        assertTrue(after.unsettled)
        assertNull(sentNoticeLeft(after.sent, answeredAt))
    }

    @Test
    fun aHandedNoticeNeverSaysSentAndOffersCheckFirst() {
        val insert = SentRecord("a", "r1", submit = false, SentState.Handed, answeredAt)
        assertEquals(R.string.composer_handed_insert, sentNoticeText(insert))
        assertTrue(sentNoticeChecks(insert))
        // Only a proven delivery says Sent, and it asks for no check.
        val confirmed = insert.copy(submit = true, state = SentState.Confirmed)
        assertEquals(R.string.composer_sent_to, sentNoticeText(confirmed))
        assertFalse(sentNoticeChecks(confirmed))
    }

    @Test
    fun theHandedNoticeNamesThePaneAsAtTheTapAfterItClosesAndAReload() {
        val queued = Draft(text = "tc-rcpt-ok", sent = sentAfter(Connection.Delivery.Queued("r1"), null, "tc-rcpt-ok", submit = false, now = answeredAt - 100, to = "ws › tab"))
        val after = answeredDraft(queued, "tc-rcpt-ok", "tc-rcpt-ok", "r1", submit = false, watched = false, historyFrom = null, carried = emptySet(), now = answeredAt, to = queued.sent?.to)
        // The pane closed: the live title has fallen back to "Pane"; restart reads the draft back.
        val reloaded = Draft.fromJson(JSONObject(after.toJson().toString())).sent!!
        assertEquals(SentState.Handed, reloaded.state)
        assertEquals("ws › tab", sentNoticeName(reloaded, "Pane"))
        // A draft stored before the field existed reads null and names the live pane.
        val old = JSONObject(after.toJson().toString()).apply { getJSONObject("sent").remove("to") }
        val legacy = Draft.fromJson(old).sent!!
        assertNull(legacy.to)
        assertEquals("Pane", sentNoticeName(legacy, "Pane"))
    }

    @Test
    fun theHandedWindowRunsSixtySecondsFromTheStoredAnswerAlsoAfterARestart() {
        val draft = Draft(text = "", sent = SentRecord("tc-rcpt-ok", "r1", submit = true, SentState.Handed, answeredAt))
        // A restart reads the record back from disk with its answer time.
        val back = Draft.fromJson(JSONObject(draft.toJson().toString()))
        assertEquals(draft.sent, back.sent)
        assertEquals(40_000L, sentNoticeLeft(back.sent, answeredAt + 20_000))
        assertEquals(1L, sentNoticeLeft(back.sent, answeredAt + 59_999))
        assertEquals(0L, sentNoticeLeft(back.sent, answeredAt + 60_000))
        // A proven Chat send keeps its 8 s.
        val confirmed = back.sent!!.copy(state = SentState.Confirmed)
        assertEquals(1L, sentNoticeLeft(confirmed, answeredAt + 7_999))
        assertEquals(0L, sentNoticeLeft(confirmed, answeredAt + 8_000))
    }

    @Test
    fun theTimerEndsAtSixtySecondsEvenWhenTheWallClockStepsBack() = runBlocking {
        val sent = SentRecord("tc-rcpt-ok", "r1", submit = true, SentState.Handed, answeredAt)
        var wall = answeredAt
        var slept = 0L
        // The wall clock steps back an hour while the timer waits.
        awaitSentNoticeEnd(sent, clock = { wall }, sleep = { check(slept == 0L) { "re-armed" }; slept += it; wall -= 3_600_000L })
        assertEquals(HANDED_WINDOW, slept)
        // Read after a backward step past the answer (or a restart then):
        // the rest is one window from now, never until the clock gets back.
        assertEquals(HANDED_WINDOW, sentNoticeLeft(sent, answeredAt - 3_600_000L))
        slept = 0L
        awaitSentNoticeEnd(sent, clock = { answeredAt - 3_600_000L }, sleep = { slept += it })
        assertEquals(HANDED_WINDOW, slept)
        // Read after the window: no wait at all.
        slept = -1L
        awaitSentNoticeEnd(sent, clock = { answeredAt + 61_000 }, sleep = { slept = it })
        assertEquals(0L, slept)
    }

    @Test
    fun theNoticeEndsWithReuseTypingOrTheNextDelivery() {
        val a = SentRecord("A", "r1", submit = true, SentState.Handed, answeredAt)
        assertTrue(sentNoticeShown(a, "", live = true))
        assertFalse(sentNoticeShown(a, "", live = false))
        // Reuse puts the text back, and any typing fills the editor: the slot is free.
        assertFalse(sentNoticeShown(a, "A", live = true))
        assertFalse(sentNoticeShown(a, "x", live = true))
        // The next tap replaces the record, queued first: no notice, no window.
        val queued = SentRecord("B", "", submit = true, SentState.Queued, answeredAt + 10_000)
        assertFalse(sentNoticeShown(queued, "", live = true))
        assertNull(sentNoticeLeft(queued, answeredAt + 10_000))
        // Nothing unsettled ever shows it.
        for (state in listOf(SentState.InPane, SentState.Uncertain, SentState.Unlocked)) {
            assertFalse(sentNoticeShown(a.copy(state = state), "", live = true))
        }
    }

    @Test
    fun aReceiptWatchReadsPastTheFirstWindowWithoutMovingItsSendBoundary() = runBlocking {
        val instance = TranscriptIdentity("p1", "term1", 42, "/h/.omp/agent/sessions/x/a.jsonl")
        val sent = SentRecord("sent turn", "r1", true, SentState.InPane, answeredAt, historyFrom = 100)
        val next = 100L + 256 * 1024
        val turn = TranscriptEntry("u1", null, next, next + 80, TranscriptKind.Message, "user", listOf(TranscriptBlock.Text("sent turn", false)))
        val older = turn.copy(id = "old", offset = 20, end = 80)
        var now = answeredAt
        val requested = mutableListOf<Long>()
        val landed = awaitPtyTurn(
            sent, instance,
            read = { offset ->
                requested += offset
                if (offset == 100L) TranscriptPage(instance, false, next + 80, 20, next, listOf(older))
                else TranscriptPage(instance, false, next + 80, next, next + 80, listOf(turn))
            },
            working = { false }, clock = { now }, sleep = { now += it },
        )
        assertTrue("a new user turn on the second page confirms", landed)
        assertEquals(listOf(100L, next), requested)
    }

    @Test
    fun aReceiptWatchAcceptsRereadRowsButNeverAResetOrAnotherInstance() = runBlocking {
        val instance = TranscriptIdentity("p1", "term1", 42, "/h/.omp/agent/sessions/x/a.jsonl")
        val sent = SentRecord("sent turn", "r1", true, SentState.InPane, answeredAt, historyFrom = 100)
        val turn = TranscriptEntry("u1", null, 200, 280, TranscriptKind.Message, "user", listOf(TranscriptBlock.Text("sent turn", false)))
        val reread = TranscriptPage(instance, false, 280, 99, 280, listOf(turn))
        assertTrue(awaitPtyTurn(sent, instance, read = { reread }, working = { false }, clock = { answeredAt }, sleep = { error("the matching reread must confirm") }))
        for (page in listOf(reread.copy(start = 100, end = 99), reread.copy(reset = true), reread.copy(identity = instance.copy(pid = 43)))) {
            var reads = 0
            assertFalse(awaitPtyTurn(sent, instance, read = { reads++; page }, working = { false }, clock = { answeredAt }, sleep = { error("invalid page must end the watch") }))
            assertEquals(1, reads)
        }
        var now = answeredAt
        var reads = 0
        assertFalse(awaitPtyTurn(sent, instance, read = { reads++; null }, working = { false }, clock = { now }, sleep = { now += it }))
        assertEquals(20, reads)
        assertEquals(answeredAt + 20_000, now)
    }

    @Test
    fun aFirstSendWaitsForTheWorkingAgentToCreateItsHistory() = runBlocking {
        val instance = TranscriptIdentity("p1", "term1", 42, "/h/.omp/agent/sessions/x/fresh.jsonl")
        val sent = SentRecord("first turn", "r1", true, SentState.InPane, answeredAt, historyFrom = 0)
        val turn = TranscriptEntry("u1", null, 100, 180, TranscriptKind.Message, "user", listOf(TranscriptBlock.Text("first turn", false)))
        var now = answeredAt
        val finishedAt = answeredAt + 30_000
        val landed = awaitPtyTurn(
            sent, instance,
            read = {
                if (now <= finishedAt) TranscriptPage(instance, false, 0, 0, 0, emptyList())
                else TranscriptPage(instance, false, 180, 0, 180, listOf(turn))
            },
            working = { now < finishedAt }, clock = { now }, sleep = { now += it },
        )
        assertTrue("a slow first assistant turn must not leave a delivered Send locked", landed)
    }

    @Test
    fun anImageSendReadBackFromDiskCanConfirmWithoutUnlockOrResend() = runBlocking {
        val instance = TranscriptIdentity("p1", "term1", 42, "/h/.omp/agent/sessions/x/a.jsonl")
        val original = SentRecord("already sent", "r-image", true, SentState.InPane, answeredAt,
            historyFrom = 0, submittedText = "already sent", submittedImages = 1, submittedHashes = listOf("b".repeat(64)))
        val restored = Draft.fromJson(Draft(text = original.text, sent = original).toJson()).sent!!
        assertEquals(original, restored)
        val turn = TranscriptEntry("u-image", null, 100, 200, TranscriptKind.Message, "user", listOf(
            TranscriptBlock.Text("[Image #1, 1079x310] already sent", false),
            TranscriptBlock.Image(1, io.github.erikfrish.herdline.core.ImageSource.Blob("b".repeat(64))),
        ))
        assertTrue(awaitPtyTurn(restored, instance,
            read = { TranscriptPage(instance, false, 200, 0, 200, listOf(turn)) },
            working = { false }, clock = { answeredAt + 60_000 },
            sleep = { error("an already recorded image turn must settle immediately") }))
    }

    private companion object {
        const val HANDED_WINDOW = 60_000L
    }
}
