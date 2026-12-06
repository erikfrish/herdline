package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionBannersTest {
    private val portrait = 1
    private val landscape = 2

    @Test
    fun aPanelessBannerJustBeforeAPaneNotificationWasItsEcho() {
        val banners = SessionBanners(BannersKept(portrait))
        banners.note("Herdr", "done", NoteKind.Finished, pane = null, now = 1_000)
        banners.paneNoted(1_000 + 200)
        banners.note("Herdr", "done", NoteKind.Finished, pane = "p1", now = 1_200)
        assertEquals(listOf("p1"), banners.queue.notes.map { it.pane })
    }

    @Test
    fun aPanelessBannerLongBeforeAPaneNotificationStays() {
        val banners = SessionBanners(BannersKept(portrait))
        banners.note("Herdr", "done", NoteKind.Finished, pane = null, now = 1_000)
        banners.paneNoted(1_000 + 3_600_000)
        assertEquals(listOf<String?>(null), banners.queue.notes.map { it.pane })
        // Only pane-less banners up to that notification are judged: a later one is weighed by the next.
        banners.note("Herdr", "again", NoteKind.Finished, pane = null, now = 3_700_000)
        assertEquals(2, banners.queue.notes.size)
    }

    @Test
    fun rotatingClosesTheBannerShownOnly() {
        val banners = SessionBanners(BannersKept(portrait))
        banners.problem("lost")
        banners.note("Herdr", "done", NoteKind.Finished, pane = "p1", now = 0)
        banners.rotated(portrait)
        assertEquals(2, banners.queue.notes.size)
        banners.rotated(landscape)
        assertEquals(listOf(NoteKind.Finished), banners.queue.notes.map { it.kind })
        banners.rotated(landscape)
        assertEquals(1, banners.queue.notes.size)
    }

    @Test
    fun theHarnessCardGoesWhenItsPaneOrProgramChanges() {
        val banners = SessionBanners(BannersKept(portrait))
        banners.showHarnessCard("p1", "codex")
        banners.keepHarnessCard("p1", "codex")
        assertEquals(HarnessCardKey("p1", "codex"), banners.harnessCard)
        banners.keepHarnessCard("p1", "claude")
        assertNull(banners.harnessCard)
        banners.showHarnessCard("p1", "codex")
        banners.keepHarnessCard("p2", "codex")
        assertNull(banners.harnessCard)
    }

    @Test
    fun theChatHintGoesOnAPaneChangeOrOnceChatReadsThePane() {
        val banners = SessionBanners(BannersKept(portrait))
        banners.chatHint = "p1"
        banners.keepChatHint("p1", "identity_unknown")
        assertEquals("p1", banners.chatHint)
        banners.keepChatHint("p2", "identity_unknown")
        assertNull(banners.chatHint)
        banners.chatHint = "p1"
        banners.keepChatHint("p1", null)
        assertNull(banners.chatHint)
    }

    @Test
    fun oneProbeRunsAtATimeAndItsOutcomeIsSaidOnlyWhileItsHintShows() {
        val banners = SessionBanners(BannersKept(portrait))
        assertTrue(banners.probeStarts("p1"))
        assertEquals("p1" to R.string.chat_probe_checking, banners.probeHint)
        // A tap on another pane moves the hint there, but starts no second read.
        assertFalse(banners.probeStarts("p2"))
        assertEquals("p2", banners.chatHint)
        banners.probeRefused("p1", R.string.chat_probe_failed)
        assertEquals("p2" to R.string.chat_probe_checking, banners.probeHint)
        banners.probeDone()
        assertTrue(banners.probeStarts("p2"))
        banners.probeRefused("p2", R.string.chat_probe_failed)
        assertEquals("p2" to R.string.chat_probe_failed, banners.probeHint)
        banners.probeBound("p2")
        assertNull(banners.chatHint)
        assertNull(banners.probeHint)
    }

    @Test
    fun aReconnectDropsTheHintButKeepsTheBannersAndTheCard() {
        val kept = BannersKept(portrait)
        val first = SessionBanners(kept)
        first.problem("lost")
        first.showHarnessCard("p1", "codex")
        assertTrue(first.probeStarts("p1"))
        val next = SessionBanners(kept)
        assertNull(next.chatHint)
        assertNull(next.probing)
        assertEquals(1, next.queue.notes.size)
        assertEquals(HarnessCardKey("p1", "codex"), next.harnessCard)
        // Ids stay unique across the reconnect.
        next.problem("again")
        assertEquals(2, next.queue.notes.map { it.id }.distinct().size)
    }
}
