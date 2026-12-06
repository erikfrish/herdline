package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.StopRefused
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class StopOutcomeTest {
    private fun said(waitMs: Long, call: suspend () -> Result<Boolean>): List<String?> {
        val words = mutableListOf<String?>()
        runBlocking { stopOutcome(waitMs, call) { words += it } }
        return words
    }

    @Test
    fun a_host_slower_than_the_wait_is_not_confirmed_first_then_its_own_answer_replaces_it() {
        assertEquals(listOf("unconfirmed", "key_unsent"), said(20) { delay(300); Result.failure(StopRefused("key_unsent")) })
        assertEquals(listOf("unconfirmed", null), said(20) { delay(300); Result.success(true) })
    }

    @Test
    fun a_prompt_answer_is_said_once_and_never_as_not_confirmed() {
        assertEquals(listOf<String?>(null), said(5_000) { Result.success(true) })
        assertEquals(listOf<String?>("agent_changed"), said(5_000) { Result.failure(StopRefused("agent_changed")) })
    }

    @Test
    fun a_server_with_nothing_running_and_a_lost_answer_each_leave_words() {
        assertEquals(listOf<String?>("none_running"), said(5_000) { Result.success(false) })
        assertEquals(listOf<String?>("unconfirmed"), said(5_000) { Result.failure(IOException("no answer")) })
    }

    @Test
    fun a_taken_stop_keeps_stopping_until_the_turn_ends_and_says_so_when_it_never_does() {
        // The turn ends a moment after the host took the stop (its waiting approval denied, the run unwound).
        val endsAt = System.nanoTime() + 250_000_000L
        assertEquals(true, runBlocking { stopSettles(5_000) { System.nanoTime() < endsAt } })
        // A turn that still runs when the wait ends: not confirmed, never silent.
        assertEquals(false, runBlocking { stopSettles(300) { true } })
    }

    @Test
    fun once_a_taken_stop_reads_idle_herdrs_stale_wait_gives_way_so_send_comes_back() {
        // Herdr still says the agent waits on its approval; OMP itself already reads idle.
        assertEquals(io.github.erikfrish.herdline.core.AgentStatus.Idle, afterStop(io.github.erikfrish.herdline.core.AgentStatus.Blocked, stopEnded = true, running = false))
        assertEquals(io.github.erikfrish.herdline.core.AgentStatus.Idle, afterStop(io.github.erikfrish.herdline.core.AgentStatus.Working, stopEnded = true, running = false))
        // OMP not read yet, or running again (a new turn): Herdr's word stands.
        assertEquals(io.github.erikfrish.herdline.core.AgentStatus.Blocked, afterStop(io.github.erikfrish.herdline.core.AgentStatus.Blocked, stopEnded = true, running = null))
        assertEquals(io.github.erikfrish.herdline.core.AgentStatus.Blocked, afterStop(io.github.erikfrish.herdline.core.AgentStatus.Blocked, stopEnded = true, running = true))
        // No stop of ours: an idle OMP with a dialog open (an extension's own question) still reads as waiting.
        assertEquals(io.github.erikfrish.herdline.core.AgentStatus.Blocked, afterStop(io.github.erikfrish.herdline.core.AgentStatus.Blocked, stopEnded = false, running = false))
    }
}
