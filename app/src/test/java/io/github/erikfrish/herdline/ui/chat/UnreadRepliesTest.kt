package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.MarkerKind
import org.junit.Assert.assertEquals
import org.junit.Test

class UnreadRepliesTest {
    private val question = ChatItem.User("q", "What changed?")
    private val answer = ChatItem.Assistant("a", "Fixed.", false)
    private val seen = ReadBoundary(question.key, false)

    @Test fun onePerCompletedTurnNotPerToolOrParagraph() {
        val items = listOf(question, answer, ChatItem.Thinking("t", "check"), answer.copy(key = "b"), question.copy(key = "q2"), answer.copy(key = "c"))
        assertEquals(1, unreadReplies(items, seen, pending = true))
        assertEquals(2, unreadReplies(items, seen, pending = false))
        assertEquals(0, unreadReplies(items, ReadBoundary("other", false), pending = false))
    }

    @Test fun inPlaceCompletionAndStoppedPartialReply() {
        val boundary = ReadBoundary(answer.key, true)
        val items = listOf(question, answer)
        assertEquals(0, unreadReplies(items, boundary, pending = true))
        assertEquals(1, unreadReplies(items, boundary, pending = false))
        assertEquals(0, unreadReplies(items + ChatItem.Marker("s", MarkerKind.Stopped, ""), seen, pending = false))
        assertEquals(0, unreadReplies(items + ChatItem.Note("n", "tool", "log"), boundary.copy(pending = false), pending = false))
    }
}
