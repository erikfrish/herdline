package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.TranscriptPage
import io.github.erikfrish.herdline.core.TranscriptTodoPhase
import io.github.erikfrish.herdline.core.TranscriptTodoTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatActivityTest {
    private fun phase(name: String, vararg tasks: Pair<String, String>) = TranscriptTodoPhase(name, tasks.map { TranscriptTodoTask(it.first, it.second) })

    @Test
    fun summaryNamesThePhaseWithTheInProgressTask() {
        val list = listOf(
            phase("One", "a" to "completed", "b" to "completed"),
            phase("Two", "c" to "completed", "d" to "in_progress", "e" to "pending"),
            phase("Three", "f" to "pending"),
        )
        val summary = todoSummary(list)!!
        assertEquals(TodoSummary("Two", 1, 3, "d"), summary)
        assertEquals("Two · 1/3 — d", todoLine(summary))
    }

    @Test
    fun withoutAnInProgressTaskTheFirstOpenPhaseShowsNoCurrent() {
        val summary = todoSummary(listOf(phase("One", "a" to "completed"), phase("", "b" to "pending", "c" to "abandoned")))!!
        assertEquals("0/2", todoLine(summary))
    }

    @Test
    fun wirePageCarriesTodosAndAbsenceStaysNull() {
        val base = """{"identity":{"pane_id":"p","terminal_id":"t","path":"/f"},"size":1,"start":0,"end":1,"entries":[]"""
        val page = TranscriptPage.parse(base + ""","todos":[{"name":"P","tasks":[{"content":"x","status":"in_progress"},{"status":"pending"}]}]}""")
        assertEquals(listOf(phase("P", "x" to "in_progress")), page.todos)
        assertNull(TranscriptPage.parse("$base}").todos)
    }

    @Test
    fun nothingOpenOrNoListIsHidden() {
        assertNull(todoSummary(null))
        assertNull(todoSummary(emptyList()))
        assertNull(todoSummary(listOf(phase("One", "a" to "completed", "b" to "abandoned"), phase("Empty"))))
    }

    @Test
    fun aliveSubagentsAreCollectedAcrossToolCardsOnePerId() {
        fun sub(id: String, status: SubagentStatus) = Subagent(id, status = status)
        val items = listOf(
            ChatItem.Tool("t1", null, null, subagents = listOf(sub("a", SubagentStatus.Running), sub("b", SubagentStatus.Completed))),
            ChatItem.Assistant("x", "hi", false),
            ChatItem.Tool("t2", null, null, subagents = listOf(sub("c", SubagentStatus.Pending), sub("a", SubagentStatus.Running), sub("d", SubagentStatus.Failed))),
        )
        assertEquals(listOf("a", "c"), aliveSubagents(items).map { it.id })
        assertEquals(emptyList<Subagent>(), aliveSubagents(emptyList()))
    }

    @Test
    fun anOlderPageNeverReplacesTheNewerTodoList() {
        val identity = io.github.erikfrish.herdline.core.TranscriptIdentity(paneId = "p", terminalId = "t", pid = null, path = "/f")
        val newer = listOf(phase("New", "a" to "pending"))
        val history = ChatHistory(identity, 100, 200, emptyList(), todos = newer)
        val older = TranscriptPage(identity, false, 200, 0, 100, emptyList(), true, listOf(phase("Old", "z" to "pending")))
        assertEquals(newer, history.merge(older, appended = false).todos)
        val latest = TranscriptPage(identity, false, 300, 200, 300, emptyList(), true, listOf(phase("Newest", "y" to "pending")))
        assertEquals("Newest", history.merge(latest, appended = true).todos!!.single().name)
        // A newer page that carries no list keeps the one already known.
        assertEquals(newer, history.merge(latest.copy(todos = null), appended = true).todos)
    }

    @Test
    fun activityIsDrawnOnlyWithAnOpenTodoOrALiveSubagent() {
        assertEquals(false, hasActivity(null, emptyList()))
        assertEquals(false, hasActivity(listOf(phase("One", "a" to "completed")), emptyList()))
        assertEquals(true, hasActivity(listOf(phase("One", "a" to "pending")), emptyList()))
    }
}
