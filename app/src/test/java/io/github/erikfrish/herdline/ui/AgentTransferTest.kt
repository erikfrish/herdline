package io.github.erikfrish.herdline.ui

import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.data.Draft
import io.github.erikfrish.herdline.data.MAX_ATTACHMENTS
import io.github.erikfrish.herdline.data.SentRecord
import io.github.erikfrish.herdline.data.SentState
import io.github.erikfrish.herdline.ui.session.sharedOnto
import io.github.erikfrish.herdline.ui.session.takesImagesFor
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
    fun sharedImagesAloneBindTheDraftToThePickedAgentAndSurviveARestart() {
        val image = io.github.erikfrish.herdline.data.DraftAttachment(
            "i1", "content://own/shared/x/a.png", io.github.erikfrish.herdline.core.AttachmentKind.IMAGE, "a.png", 10, awaitsUpload = true,
        )
        val next = sharedOnto(null, "", "b2", "omp", alice, 5, listOf(image), inline = true)!!
        val restored = Draft.fromJson(next.toJson())
        assertEquals(next, restored)
        assertTrue(restored.attachments.single().awaitsUpload)
        val same = io.github.erikfrish.herdline.data.InstanceRead.Read(alice)
        val replaced = io.github.erikfrish.herdline.data.InstanceRead.Read(alice.copy(pid = 4200))
        assertEquals(io.github.erikfrish.herdline.data.Binding.Bound, restored.binding("b2", "omp", same))
        // Another agent in that pane gets nothing until the user confirms it.
        assertEquals(io.github.erikfrish.herdline.data.Binding.AgentRestarted, restored.binding("b2", "omp", replaced))
        assertNull(restored.followed("b2", "omp", replaced))
        // After text already there, an image sits at its end.
        assertEquals(4, sharedOnto(Draft(text = "look", boot = "b2", agent = "omp", instance = alice), "", "b2", "omp", alice, 5, listOf(image), inline = true)!!.attachments.single().at)
    }

    @Test
    fun sharedImagesJoinOnlyADraftOfTheAgentTheyWerePickedFor() {
        val written = Draft(text = "look", boot = "b", agent = "omp", instance = alice)
        val replaced = alice.copy(pid = 4200)
        assertTrue(written.takesImagesFor(alice))
        assertEquals(false, written.takesImagesFor(replaced))
        assertEquals("a draft of no known agent", false, written.copy(instance = null, awaitsSession = true).takesImagesFor(alice))
        assertTrue("an empty draft binds to the pick", Draft(instance = replaced).takesImagesFor(alice))
        assertTrue((null as Draft?).takesImagesFor(alice))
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
    fun imagesAndTextSharedInTurnStayTogetherAndLeaveTogether() {
        val image = mergedShare(null, "", external = true, images = listOf("a"))!!
        val both = mergedShare(image, "look", external = true, images = listOf("b"))!!
        assertEquals(PendingShare("look", true, listOf("a", "b")), both)
        // Only the newer share is still pending once the first went into a draft.
        assertEquals(PendingShare("look", true, listOf("b")), afterDelivered(both, image))
        val captioned = PendingShare("look", true, listOf("a"))
        assertEquals(PendingShare("", true, listOf("b")), afterDelivered(captioned.copy(images = listOf("a", "b")), captioned))
        // Past a draft's file limit the first share stays as it was.
        assertNull(mergedShare(image, "", external = true, images = List(MAX_ATTACHMENTS) { "i$it" }))
    }

    @Test
    fun aRestoredShareLosesOnlyThePartADraftTook() {
        val first = PendingShare("look", true, listOf("a"))
        val both = mergedShare(first, "and this", external = true, images = listOf("b"))!!
        val tookFirst = { images: List<String> -> images == listOf("a") }
        assertEquals(PendingShare("and this", true, listOf("b")), restoredShare(both, 4, 1, tookFirst))
        // A newer share of text alone stays too.
        assertEquals(PendingShare("and this", true), restoredShare(mergedShare(first, "and this", external = true)!!, 4, 1, tookFirst))
        assertNull(restoredShare(first, 4, 1, tookFirst))
        assertEquals("the delivery did not get there", both, restoredShare(both, 4, 1) { false })
        assertEquals("nothing was under way", both, restoredShare(both, 0, 0) { true })
    }

    @Test
    fun aNewChatForAShareStartsOnlyAProgramThatCanTakeIt() {
        val listed = listOf("claude", "herdline-omp", "gemini")
        assertEquals("claude", shareProgram("claude", listed, images = false))
        // Claude takes no files, a Shell no chat: both fall back to omp.
        assertEquals("herdline-omp", shareProgram("claude", listed, images = true))
        assertEquals("herdline-omp", shareProgram("", listed, images = false))
        assertNull(shareProgram(null, listOf("claude"), images = true))
    }

    @Test
    fun imageSharesAreReadOnlyFromOtherAppsProviders() {
        assertTrue(isImageShare("android.intent.action.SEND", "image/png"))
        assertTrue(isImageShare("android.intent.action.SEND_MULTIPLE", "image/*"))
        assertEquals(false, isImageShare("android.intent.action.VIEW", "image/png"))
        assertEquals(false, isImageShare("android.intent.action.SEND", "text/plain"))
        val own = "io.github.erikfrish.herdline.updates"
        assertTrue(mayReadShared("content", "media", own))
        assertEquals(false, mayReadShared("file", null, own))
        assertEquals(false, mayReadShared("content", own, own))
        assertEquals(false, mayReadShared("content", "0@$own", own))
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
