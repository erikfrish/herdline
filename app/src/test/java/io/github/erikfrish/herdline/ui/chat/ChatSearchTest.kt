package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.TranscriptBlock
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatSearchTest {
    private fun single(item: ChatItem) = ChatLine.Single(item, Gap.Turn, labelled = false)
    private fun tool(key: String, output: String) = ChatItem.Tool(
        key,
        TranscriptBlock.ToolCall("c$key", "bash", "{\"command\":\"ls\"}", null, false),
        TranscriptBlock.ToolResult("c$key", "bash", output, false, emptyList(), false),
    )

    private val lines = listOf(
        single(ChatItem.User("u", "Fix the Parser")),
        single(ChatItem.Assistant("a", "Looking at parser.kt", false)),
        ChatLine.ToolGroup(listOf(tool("1", "ok"), tool("2", "PARSER error"), tool("3", "done")), Gap.Tool, labelled = false),
        single(ChatItem.Thinking("t", "nothing here")),
    )

    @Test fun blankQueryMatchesNothing() {
        assertEquals(emptyList<Int>(), findChatMatches(lines, ""))
        assertEquals(emptyList<Int>(), findChatMatches(lines, "  "))
    }

    @Test fun matchesIgnoreCaseAcrossUserAssistantAndToolGroups() {
        // Indices are positions in the lines, which is what the list items map to after its header rows.
        assertEquals(listOf(0, 1, 2), findChatMatches(lines, "parser"))
    }

    @Test fun toolArgumentsAndThinkingAreSearched() {
        assertEquals(listOf(2), findChatMatches(lines, "command"))
        assertEquals(listOf(3), findChatMatches(lines, "NOTHING"))
    }

    @Test fun noMatch() {
        assertEquals(emptyList<Int>(), findChatMatches(lines, "zebra"))
    }
}
