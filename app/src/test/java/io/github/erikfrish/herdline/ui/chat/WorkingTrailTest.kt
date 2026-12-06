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

    @Test
    fun `a failed attempt waits unshown while OMP may still retry it`() {
        // Working, or ended but not yet settled: the retry's back-off is still the run.
        assertTrue(failureHeld("f1", running = true, settled = null))
        assertTrue(failureHeld("f1", running = false, settled = null))
        // Ended and stayed ended: the failure says how the run ended.
        assertFalse(failureHeld("f1", running = false, settled = "f1"))
        // A newer failure is held again; no failure holds nothing.
        assertTrue(failureHeld("f2", running = false, settled = "f1"))
        assertFalse(failureHeld(null, running = true, settled = null))
    }

    @Test
    fun `the run clock keeps counting across OMP's retries of the same run`() {
        val failed = asked + ChatItem.Marker("f1", MarkerKind.Failed, "529")
        // The run started at 10 s.
        val (start, turn) = runClock(null, null, AgentStatus.Working, sawIdle = true, asked, now = 10_000L)
        assertEquals(10_000L to "u", start to turn)
        // The attempt failed and the back-off reads idle: the clock waits for the retry.
        val (held, heldTurn) = runClock(start, turn, AgentStatus.Idle, sawIdle = true, failed, now = 40_000L)
        assertEquals(10_000L to "u", held to heldTurn)
        // The retry runs: the same clock, not 0:00.
        assertEquals(10_000L to "u", runClock(held, heldTurn, AgentStatus.Working, sawIdle = true, failed, now = 42_000L))
        // A steer in the run is still that run.
        val steered = failed + ChatItem.User("s", "also this", steer = io.github.erikfrish.herdline.core.TranscriptSteer.Steering)
        assertEquals(10_000L to "u", runClock(held, heldTurn, AgentStatus.Working, sawIdle = true, steered, now = 43_000L))
        // A new prompt is a new run with its own clock.
        val next = failed + ChatItem.User("u2", "again")
        assertEquals(50_000L to "u2", runClock(held, heldTurn, AgentStatus.Working, sawIdle = true, next, now = 50_000L))
        // A run that ended without a failure keeps no clock.
        assertEquals(null to null, runClock(start, turn, AgentStatus.Idle, sawIdle = true, asked, now = 60_000L))
    }
}
