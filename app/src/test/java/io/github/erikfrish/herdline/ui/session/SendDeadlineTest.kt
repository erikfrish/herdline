package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.IngressSend
import io.github.erikfrish.herdline.data.Binding
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SendDeadlineTest {
    @Test
    fun `a send no answer reaches is uncertain at its deadline, never Sending for ever`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val never = CompletableDeferred<IngressSend>()
        val outcome = scope.answeredWithin(50L, IngressSend.Uncertain("r1")) { never.await() }
        assertEquals(IngressSend.Uncertain("r1"), outcome)
        // An answer in time stands.
        assertEquals(IngressSend.Absent, scope.answeredWithin(5_000L, IngressSend.Uncertain("r2")) { IngressSend.Absent })
        scope.cancel()
    }

    @Test
    fun `a retry meets the same binding rule as a fresh send`() {
        // OMP replaced in the pane: the retry refuses in words, nothing goes to the old instance.
        assertEquals("agent_restarted", bindingRefusal(Binding.AgentRestarted))
        assertEquals("boot_changed", bindingRefusal(Binding.BootChanged))
        assertEquals("instance_unknown", bindingRefusal(Binding.InstanceUnknown))
        assertNull(bindingRefusal(Binding.Bound))
        assertEquals(io.github.erikfrish.herdline.R.string.reason_agent_restarted, reasonRes("agent_restarted"))
    }

    private val old = io.github.erikfrish.herdline.core.TranscriptIdentity("w1:p1", "t40", 101, "/h/.omp/agent/sessions/x/chat.jsonl")

    @Test
    fun `a retry after omp resumed the same chat goes without a question`() {
        // A new process on the same session file: a restart or resume of this chat.
        val resumed = old.copy(pid = 202)
        assertEquals(RetryRoute.Rebind, retryRoute(Binding.AgentRestarted, old, resumed))
        assertEquals(RetryRoute.Send, retryRoute(Binding.Bound, old, old))
    }

    @Test
    fun `a retry into another chat in that pane asks once, with the one action that sends`() {
        val other = old.copy(pid = 202, path = "/h/.omp/agent/sessions/x/other.jsonl")
        assertEquals(RetryRoute.AskNewSession, retryRoute(Binding.AgentRestarted, old, other))
        // Another omp-like agent on another session asks the same; no read of the pane, a daemon
        // restart or another program says the reason only, and nothing goes.
        assertEquals(RetryRoute.AskNewSession, retryRoute(Binding.AgentRestarted, old, other.copy(agent = "pi")))
        assertEquals(RetryRoute.Refuse, retryRoute(Binding.AgentRestarted, old, null))
        assertEquals(RetryRoute.Refuse, retryRoute(Binding.BootChanged, old, old))
        assertEquals(RetryRoute.Refuse, retryRoute(Binding.AgentChanged, old, other))
    }
}
