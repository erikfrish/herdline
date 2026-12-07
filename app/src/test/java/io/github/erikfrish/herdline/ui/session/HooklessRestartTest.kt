package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.parseRestartReply
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HooklessRestartTest {
    private fun refusal(code: String) = parseRestartReply("""{"outcome":"refused","reason":"$code"}""")

    @Test
    fun offeredOnlyForTheProcessTheCoreWouldRestartNotWhileRunningOrAfterARefusalThatWouldRepeat() {
        assertTrue(hooklessRestartOffer(20, HintRestart.Idle))
        // The core names no process where its restart would refuse up front (`not_omp`, `busy`, ...).
        assertFalse(hooklessRestartOffer(null, HintRestart.Idle))
        assertFalse(hooklessRestartOffer(20, HintRestart.Running))
        // A refusal that clears up (text in OMP's input box, a turn under way) offers it again; one that would
        // only fail the same way does not.
        assertTrue(hooklessRestartOffer(20, HintRestart.Refused("editor_not_empty")))
        assertTrue(hooklessRestartOffer(20, HintRestart.Refused("busy")))
        assertFalse(hooklessRestartOffer(20, HintRestart.Refused("hook_not_staged")))
        assertFalse(hooklessRestartOffer(20, HintRestart.Refused("env_unrepeatable")))
    }

    @Test
    fun theCoresRestartableProcessIsReadFromTheView() {
        val view = ShellView.parse(
            """{"revision":1,"boot":"b","workspaces":[],"tabs":[],"agents":[],"panes":[
            {"id":"p1","workspace":"w","tab":"t","focused":false,"chat":"hookless_omp","restartable":4242},
            {"id":"p2","workspace":"w","tab":"t","focused":false,"chat":"hookless_omp","restartable":null},
            {"id":"p3","workspace":"w","tab":"t","focused":false}]}""",
        )
        assertEquals(listOf(4242L, null, null), view.panes.map { it.restartable })
    }

    @Test
    fun theDialogSaysANewSessionStartsWhereNoneWasWritten() {
        assertEquals(R.string.restart_confirm_fresh, restartConfirmRes(fresh = true))
        assertEquals(R.string.restart_confirm, restartConfirmRes(fresh = false))
    }

    @Test
    fun onlyAFreshProvedSessionsHintOffersTheRestart() {
        assertEquals(ChatHintContent(R.string.chat_probe_lease, null, null), probeHintContent(R.string.chat_probe_lease, true, HintRestart.Idle))
        assertEquals(
            ChatHintContent(R.string.chat_probe_fresh_restart, null, ChatHintAction.RestartWithChat),
            probeHintContent(R.string.chat_probe_fresh_restart, true, HintRestart.Idle),
        )
        assertEquals(ChatHintContent(R.string.chat_probe_fresh_restart, null, null), probeHintContent(R.string.chat_probe_fresh_restart, false, HintRestart.Idle))
        assertEquals(ChatHintContent(R.string.restart_running, null, null), probeHintContent(R.string.chat_probe_fresh_restart, true, HintRestart.Running))
        assertEquals(
            ChatHintContent(R.string.chat_probe_fresh_restart, null, ChatHintAction.RestartWithChat, note = R.string.restart_reason_editor_not_empty),
            probeHintContent(R.string.chat_probe_fresh_restart, true, HintRestart.Refused("editor_not_empty")),
        )
    }

    @Test
    fun aConfirmedRestartReidentifiesThePaneOnlyOnceItCameBack() = runBlocking {
        val restart = HooklessRestart()
        val restarted = mutableListOf<String>()
        val identified = mutableListOf<String>()
        // Nothing asked: a confirm restarts nothing.
        coroutineScope { restart.confirm(this, { restarted += it; Result.success(false) }, { identified += it }) }
        assertTrue(restarted.isEmpty())

        restart.ask("w1:p1", 20, fresh = true)
        assertEquals(RestartAsk("w1:p1", 20, fresh = true), restart.asking)
        val gate = CompletableDeferred<Result<Boolean>>()
        coroutineScope {
            restart.confirm(this, { restarted += it; gate.await() }, { identified += it })
            assertNull(restart.asking)
            // Under way whatever the pane runs meanwhile (the agent quits, a new one starts).
            assertEquals(HintRestart.Running, restart.phaseOf("w1:p1", null))
            assertEquals(HintRestart.Idle, restart.phaseOf("w1:p2", 20))
            // A second ask while it runs opens no dialog.
            restart.ask("w1:p1", 20, fresh = false)
            assertNull(restart.asking)
            gate.complete(Result.success(true))
        }
        assertEquals(listOf("w1:p1"), restarted)
        assertEquals(listOf("w1:p1"), identified)
        assertEquals(HintRestart.Idle, restart.phaseOf("w1:p1", 30))

        // Refused (text in OMP's box): the core's reason stays with that process, nothing is identified.
        restart.ask("w1:p1", 30, fresh = false)
        coroutineScope { restart.confirm(this, { refusal("editor_not_empty") }, { identified += it }) }
        assertEquals(HintRestart.Refused("editor_not_empty"), restart.phaseOf("w1:p1", 30))
        assertEquals(listOf("w1:p1"), identified)
    }

    @Test
    fun aNewOmpInThePaneIsOfferedAfreshUnlessTheHostCannotRestartAny() = runBlocking {
        val restart = HooklessRestart()
        restart.ask("w1:p1", 30, fresh = false)
        coroutineScope { restart.confirm(this, { refusal("not_omp") }, {}) }
        assertEquals(HintRestart.Refused("not_omp"), restart.phaseOf("w1:p1", 30))
        // Another OMP started by hand: no stale "Not restarted…", the offer is back.
        assertEquals(HintRestart.Idle, restart.phaseOf("w1:p1", 31))
        assertTrue(hooklessRestartOffer(31, restart.phaseOf("w1:p1", 31)))
        // While the pane runs nothing the core would restart, the old refusal is not shown either.
        assertEquals(HintRestart.Idle, restart.phaseOf("w1:p1", null))

        // The hook cannot be loaded: the process the failed restart left is another one, and it fails the same way.
        restart.ask("w1:p1", 31, fresh = false)
        coroutineScope { restart.confirm(this, { refusal("hook_not_loaded") }, {}) }
        assertEquals(HintRestart.Refused("hook_not_loaded"), restart.phaseOf("w1:p1", 32))
        assertFalse(hooklessRestartOffer(32, restart.phaseOf("w1:p1", 32)))
    }
}
