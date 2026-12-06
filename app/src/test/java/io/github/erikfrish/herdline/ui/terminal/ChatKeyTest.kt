package io.github.erikfrish.herdline.ui.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatKeyTest {
    private val chat = ExtraKey.Action("Chat") {}
    private fun keys(n: Int) = (0 until n).map { ExtraKey.Text("k$it", "k$it") }

    @Test fun theChatCapEndsTheLastLineWhenItHasRoom() {
        val pages = listOf(listOf(keys(8), keys(3)))
        assertEquals(listOf(listOf(keys(8), keys(3) + chat)), withChatKey(pages, chat, columns = 8, linesPerPage = 2))
    }

    @Test fun aFullLineSendsItToANewLineAndAFullPageToTheNextPage() {
        val roomBelow = listOf(listOf(keys(8)))
        assertEquals(listOf(listOf(keys(8), listOf(chat))), withChatKey(roomBelow, chat, columns = 8, linesPerPage = 2))
        val full = listOf(listOf(keys(8), keys(8)))
        assertEquals(full + listOf(listOf(listOf(chat))), withChatKey(full, chat, columns = 8, linesPerPage = 2))
    }

    @Test fun theDefaultSetKeepsEveryKeyWhereItWas() {
        val pages = extraKeyPages(extraKeysFrom(io.github.erikfrish.herdline.data.DEFAULT_EXTRA_KEY_IDS), 8, 2)
        val with = withChatKey(pages, chat, 8, 2)
        assertEquals(pages.flatten().flatten() + chat, with.flatten().flatten())
        assertEquals(pages.first(), with.first())
    }
}
