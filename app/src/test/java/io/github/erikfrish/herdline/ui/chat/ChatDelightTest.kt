package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.TranscriptTodoPhase
import io.github.erikfrish.herdline.core.TranscriptTodoTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatDelightTest {
    @Test
    fun subagentColorIsStablePerSeedAndThemed() {
        assertEquals(subagentColor("explorer", true), subagentColor("explorer", true))
        assertTrue(subagentColor("explorer", true) != subagentColor("explorer", false))
        val seen = (0 until 60).map { subagentColor("agent$it", true) }.toSet()
        assertEquals(6, seen.size)
    }

    @Test
    fun colorSeedPrefersNameThenId() {
        val named = Subagent("x1", name = "scout", status = SubagentStatus.Running)
        assertEquals("scout", named.colorSeed())
        assertEquals("x2", Subagent("x2", status = SubagentStatus.Running).colorSeed())
    }

    @Test
    fun emptyArgumentsAreHidden() {
        assertTrue(isEmptyArgs(""))
        assertTrue(isEmptyArgs(" { } "))
        assertTrue(isEmptyArgs("{}"))
        assertFalse(isEmptyArgs("""{"ms":5}"""))
    }

    @Test
    fun todoSegmentsCapAndMarkProgress() {
        fun p(vararg s: String) = listOf(TranscriptTodoPhase("p", s.map { TranscriptTodoTask("t", it) }))
        assertEquals(
            listOf(TodoSegment.Done, TodoSegment.Active, TodoSegment.Pending),
            todoSegments(p("completed", "in_progress", "pending")),
        )
        assertEquals(12, todoSegments(p(*Array(30) { "pending" })).size)
        assertTrue(todoSegments(emptyList()).isEmpty())
    }
}
