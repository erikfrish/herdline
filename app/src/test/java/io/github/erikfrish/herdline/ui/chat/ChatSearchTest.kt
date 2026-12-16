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

class ChatSearchRevealTest {
    private fun tool(key: String, output: String, args: String = "{}", subagents: List<Subagent> = emptyList()) = ChatItem.Tool(
        key,
        TranscriptBlock.ToolCall("c$key", "bash", args, null, false),
        TranscriptBlock.ToolResult("c$key", "bash", output, false, emptyList(), false),
        subagents = subagents,
    )
    private fun single(item: ChatItem) = ChatLine.Single(item, Gap.Turn, labelled = false)
    private val long = (1..40).joinToString("\n") { "line $it" }

    @Test fun hitInTheTailOpensTheRowButNotTheFullOutput() {
        val keys = revealKeys(single(tool("t", long)), "line 40")
        assertEquals(listOf("t"), keys)
    }

    @Test fun hitInHiddenLinesOpensTheFullOutput() {
        assertEquals(listOf("t", "more:t"), revealKeys(single(tool("t", long)), "line 2"))
    }

    @Test fun hitInArgumentsOpensThem() {
        assertEquals(listOf("t", "args:t"), revealKeys(single(tool("t", "ok", args = "{\"path\":\"needle.kt\"}")), "needle"))
    }

    @Test fun hitInSubagentOutputOpensItsRowAndFullOutput() {
        val child = Subagent("a1", status = SubagentStatus.Failed, output = long)
        assertEquals(listOf("t", "t:sub:a1", "more:t:sub:a1"), revealKeys(single(tool("t", "ok", subagents = listOf(child))), "line 2"))
    }

    @Test fun thinkingAndGroupsOpen() {
        assertEquals(listOf("th"), revealKeys(single(ChatItem.Thinking("th", "find needle here")), "needle"))
        val group = ChatLine.ToolGroup(listOf(tool("1", "x"), tool("2", "needle")), Gap.Tool, labelled = false)
        assertEquals(listOf(group.key, "2"), revealKeys(group, "needle"))
    }

    @Test fun blankQueryOpensNothing() {
        assertEquals(emptyList<String>(), revealKeys(single(tool("t", long)), " "))
    }

    @Test fun failedChildOfAnEarlierTurnStaysInItsRow() {
        val failed = Subagent("f", status = SubagentStatus.Failed)
        val done = Subagent("d", status = SubagentStatus.Completed)
        assertEquals(listOf("f", "d"), rowSubagents(listOf(failed, done), emptySet()).map { it.id })
        assertEquals(listOf("d"), rowSubagents(listOf(failed, done), setOf("f")).map { it.id })
    }
}
