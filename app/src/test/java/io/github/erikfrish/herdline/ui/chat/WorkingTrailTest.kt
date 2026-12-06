package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.MarkerKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkingTrailTest {
    private val asked = listOf<ChatItem>(ChatItem.User("u", "do it"))

    @Test
    fun `OMP's endpoint, not a background job's working, says when its turn runs`() {
        // Owner case: the turn ended (endpoint idle), a background job keeps Herdr's pane working.
        assertTrue(turnFromProgram("omp", readOnlyProbe = false))
        // An OMP read only through the host's probe has no endpoint to ask.
        assertFalse(turnFromProgram("omp", readOnlyProbe = true))
        assertFalse(turnFromProgram("claude", readOnlyProbe = false))
        val omp = io.github.erikfrish.herdline.core.Agent("w1:p1", "w1", "t1", null, "omp", null, AgentStatus.Working, false)
        assertEquals(AgentStatus.Idle, chatStatus(true, "w1:p1", omp, running = false))
        assertEquals(AgentStatus.Working, chatStatus(true, "w1:p1", omp.copy(status = AgentStatus.Idle), running = true))
        // A wait on the user's answer is the pane's own word, whatever the endpoint reads.
        assertEquals(AgentStatus.Blocked, chatStatus(true, "w1:p1", omp.copy(status = AgentStatus.Blocked), running = false))
    }

    @Test
    fun `a new prompt after an ended turn starts its own clock`() {
        // The ended turn's clock goes with it; the next turn starts at its own first read.
        assertNull(runStart(1_000L, AgentStatus.Idle, sawIdle = true, asked, now = 95_000L))
        assertEquals(96_000L, runStart(null, AgentStatus.Working, sawIdle = true, asked, now = 96_000L))
    }

    @Test
    fun `the Working row waits for the read that shows the reply`() {
        // Herdr turned idle; the history in hand is still the one the row was shown over.
        assertTrue(workingTrails(AgentStatus.Idle, asked, asked, expired = false))
        assertTrue(workingTrails(AgentStatus.Done, asked, asked, expired = false))
        // The newer read landed: the row goes as the reply comes.
        val replied = asked + ChatItem.Assistant("a", "done", truncated = false)
        assertFalse(workingTrails(AgentStatus.Idle, asked, replied, expired = false))
    }

    @Test
    fun `a reply or stop already shown, a dialog, or a trail run out keeps no row`() {
        val replied = asked + ChatItem.Assistant("a", "done", truncated = false)
        assertFalse(workingTrails(AgentStatus.Idle, replied, replied, expired = false))
        val stopped = asked + ChatItem.Marker("m", MarkerKind.Stopped, "")
        assertFalse(workingTrails(AgentStatus.Idle, stopped, stopped, expired = false))
        assertFalse(workingTrails(AgentStatus.Blocked, asked, asked, expired = false))
        assertFalse(workingTrails(AgentStatus.Idle, asked, asked, expired = true))
        // Never shown working here: nothing to keep.
        assertFalse(workingTrails(AgentStatus.Idle, null, asked, expired = false))
    }
}
