package io.github.erikfrish.herdline.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubagentScreenTest {
    private fun tool(key: String, vararg children: Subagent) = ChatItem.Tool(key, null, null, subagents = children.toList())

    @Test fun historicalTurnIncludesCompletedSiblingsAcrossCallsButNotAdjacentTurns() {
        val a = Subagent("a", status = SubagentStatus.Completed)
        val b = Subagent("b", status = SubagentStatus.Completed)
        val items = listOf(
            tool("previous", a.copy(id = "older")), ChatItem.Boundary("session"),
            tool("first", a), ChatItem.Thinking("thought", "checking"), tool("second", b),
            ChatItem.User("prompt", "again"), tool("next", a.copy(id = "newer")),
        )
        val view = resolveSubagent(items, "b")
        assertEquals(b, view?.child)
        assertEquals(listOf(a, b), view?.siblings)
    }

    @Test fun latestSnapshotReplacesTheExactChildWithoutDuplicatingOrReorderingTabs() {
        val live = Subagent("a", name = "review", status = SubagentStatus.Running, stage = "reading")
        val other = live.copy(id = "ab")
        val items = listOf(tool("one", live, other))
        val done = live.copy(status = SubagentStatus.Completed, output = "finished", requests = 4)
        val view = resolveSubagent(items + tool("two", done), "a")
        assertEquals(done, view?.child)
        assertEquals(listOf(done, other), view?.siblings)
        assertNull(resolveSubagent(listOf(tool("remaining", other)), "a"))
    }
}
