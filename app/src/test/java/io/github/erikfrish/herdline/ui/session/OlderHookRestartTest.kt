package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.HostError
import io.github.erikfrish.herdline.core.IngressProbe
import io.github.erikfrish.herdline.core.hostError
import io.github.erikfrish.herdline.data.Binding
import io.github.erikfrish.herdline.core.parseRestartReply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OlderHookRestartTest {
    private val unsupported = IngressProbe.Unsupported(listOf("send_basic"))

    @Test
    fun replyParsing() {
        assertEquals(false, parseRestartReply("""{"outcome":"ok"}""").getOrNull())
        // A session never written came back as a new one: the draft may follow it.
        assertEquals(true, parseRestartReply("""{"outcome":"ok","fresh":true}""").getOrNull())
        val refused = parseRestartReply("""{"outcome":"refused","reason":"busy"}""")
        assertEquals(HostError.Refused("busy"), refused.exceptionOrNull()?.hostError)
        assertEquals("busy", restartReason(refused.exceptionOrNull()))
        assertEquals(HostError.Unreadable, parseRestartReply("{}").exceptionOrNull()?.hostError)
        assertEquals("failed", restartReason(parseRestartReply("{}").exceptionOrNull()))
    }

    @Test
    fun offeredForAnOmpWithTheOlderHookInChatWhereNothingElseDelivers() {
        assertTrue(olderHookOffer(true, "omp", unsupported, AgentStatus.Idle, steerRoute = false))
        assertTrue(olderHookOffer(true, "omp", unsupported, AgentStatus.Done, steerRoute = false))
        // Working with no Steer on the pane either: the same line says why (LiveQA 1b), instead of a pane-size offer.
        assertTrue(olderHookOffer(true, "omp", unsupported, AgentStatus.Working, steerRoute = false))
        // Working where the pane steers: Steer is the slot's verb, no restart line covers it.
        assertFalse(olderHookOffer(true, "omp", unsupported, AgentStatus.Working, steerRoute = true))
        assertFalse(olderHookOffer(true, "omp", unsupported, AgentStatus.Blocked, steerRoute = false))
        assertFalse(olderHookOffer(true, "omp", unsupported, null, steerRoute = false))
        assertFalse(olderHookOffer(false, "omp", unsupported, AgentStatus.Idle, steerRoute = false))
        assertTrue(olderHookOffer(true, "pi", unsupported, AgentStatus.Idle, steerRoute = false))
        assertFalse(olderHookOffer(true, "claude", unsupported, AgentStatus.Idle, steerRoute = false))
        // No endpoint at all (an OMP started without Herdline's hook, which Tern still reads): a restart loads it.
        assertTrue(olderHookOffer(true, "omp", IngressProbe.Absent, AgentStatus.Idle, steerRoute = false))
        assertTrue(olderHookOffer(true, "omp", IngressProbe.Absent, AgentStatus.Working, steerRoute = false))
        assertFalse(olderHookOffer(true, "omp", IngressProbe.Absent, AgentStatus.Working, steerRoute = true))
        // An omp-native host before its OMP wrote a session: no endpoint yet, and none needed.
        assertFalse(olderHookOffer(true, "omp", IngressProbe.Absent, AgentStatus.Idle, steerRoute = false, hostStandIn = true))
        assertFalse(olderHookOffer(true, "omp", null, AgentStatus.Idle, steerRoute = false))
        // A hook left on the session OMP rolled out of: offered even mid-turn, the restart itself refuses a busy OMP.
        assertTrue(olderHookOffer(true, "omp", IngressProbe.Unusable(SESSION_MOVED), AgentStatus.Working, steerRoute = false))
        assertFalse(olderHookOffer(true, "omp", IngressProbe.Unusable("many"), AgentStatus.Idle, steerRoute = false))
    }

    @Test
    fun noticeChoiceByPhase() {
        val base = NoticeFacts(
            binding = Binding.Bound, holdsDraft = false, unsettled = false, pending = false, steer = SteerPhase.Idle,
            sent = null, sentHasIngressId = false, steadyUnknown = false, mismatched = false, targetGone = false,
            unlockedShown = false, blocked = null, refused = false, reading = true, desktopElsewhere = false,
            steerRoute = false, queueVerb = false, attachReady = true, panelUnsupported = false,
            remoteDraftConfirmed = false, sentShown = false,
        )
        assertEquals(ComposerNotice.OlderHook, composerNotice(base.copy(olderHook = true, blocked = "pane_sized_elsewhere")))
        assertEquals(ComposerNotice.RestartRunning, composerNotice(base.copy(olderHook = true, restart = RestartPhase.Running)))
        assertEquals(
            ComposerNotice.RestartRefused("busy"),
            composerNotice(base.copy(olderHook = true, restart = RestartPhase.Refused("busy"))),
        )
        assertEquals(ComposerNotice.Blocked("pane_sized_elsewhere"), composerNotice(base.copy(blocked = "pane_sized_elsewhere")))
    }

    @Test
    fun aRestartThatCannotLoadTheHookIsNotOfferedAgain() {
        // The hook could not be staged, the agent came back without its endpoint, or its environment can't be
        // kept: another try fails the same way.
        for (code in listOf("hook_not_staged", "hook_not_loaded", "hook_unsupported", "env_unrepeatable")) {
            assertTrue(code, restartGivesUp(code))
            assertTrue(code, restartReasonRes(code) != restartReasonRes("failed"))
        }
        // An agent that exited after the restart says so; a new one started by hand may be offered again.
        assertTrue(restartReasonRes("agent_exited") != restartReasonRes("failed"))
        // A busy agent or a draft in its box clears up: the offer comes back.
        for (code in listOf("busy", "editor_not_empty", "did_not_exit", "agent_exited", "failed")) assertFalse(code, restartGivesUp(code))
    }
}
