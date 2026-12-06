package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.IngressQueued
import io.github.erikfrish.herdline.core.QUEUE_STEERING
import io.github.erikfrish.herdline.core.TranscriptBlock
import io.github.erikfrish.herdline.core.TranscriptEntry
import io.github.erikfrish.herdline.core.TranscriptKind
import io.github.erikfrish.herdline.data.Draft
import org.junit.Assert.assertEquals
import org.junit.Test

class DeliveredSteerTest {
    private fun user(offset: Long, text: String) =
        TranscriptEntry("u$offset", null, offset, offset + 10, TranscriptKind.Message, "user", listOf(TranscriptBlock.Text(text, false)))

    private val queued = QueuePanel.Queue(listOf(IngressQueued("r1", "also check logs", QUEUE_STEERING)))

    @Test
    fun `a steer the history shows leaves the queue before the endpoint's next read`() {
        // Sent when the history ended at 100; it arrived as a user message past that.
        val draft = Draft().queuedWith("r1", "also check logs", emptyList(), after = 100)
        assertEquals(QueuePanel.Hidden, withoutDelivered(queued, draft, listOf(user(40, "start"), user(120, "also check logs "))))
        // Not yet in the history: it still waits.
        assertEquals(queued, withoutDelivered(queued, draft, listOf(user(40, "start"))))
    }

    @Test
    fun `an earlier message with the same text, or a send it knows nothing of, is not that steer`() {
        val draft = Draft().queuedWith("r1", "also check logs", emptyList(), after = 100)
        assertEquals(queued, withoutDelivered(queued, draft, listOf(user(40, "also check logs"))))
        // Sent before the history was read: no point to match from, so the endpoint's list stands.
        val unread = Draft().queuedWith("r1", "also check logs", emptyList())
        assertEquals(queued, withoutDelivered(queued, unread, listOf(user(120, "also check logs"))))
        // One queued at the desktop carries no id of ours.
        val desktop = QueuePanel.Queue(listOf(IngressQueued(null, "also check logs", QUEUE_STEERING)))
        assertEquals(desktop, withoutDelivered(desktop, draft, listOf(user(120, "also check logs"))))
    }
}
