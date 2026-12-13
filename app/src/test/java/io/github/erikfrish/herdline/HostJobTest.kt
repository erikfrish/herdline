package io.github.erikfrish.herdline

import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.FakeNativeLink
import io.github.erikfrish.herdline.data.Backend
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.ui.session.HostAction
import io.github.erikfrish.herdline.ui.session.hostAction
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HostJobTest {
    private val node = Node(name = "n", address = "h", user = "u", backendKey = Backend.Tern.key)
    private val connection = Connection(node, FakeNativeLink()).also { it.settingUp() }
    private var resumed = 0

    private fun run(document: Result<String> = Result.success("{}"), current: Boolean = true, job: (String) -> String) =
        runBlocking { runHostJob(connection, Dispatchers.IO, { document }, job, { current }) { resumed++ } }

    @Test fun aStartThatWorksReconnects() {
        var route: String? = null
        run { route = it; """{"exit_status":0,"output":"Tern started"}""" }
        assertEquals("{}", route)
        assertEquals(1, resumed)
        assertEquals(Connection.State.SettingUp, connection.state.value)
    }

    @Test fun aStartThatFailsShowsItsOutputAndDoesNotReconnect() {
        run { """{"exit_status":1,"output":"tern did not answer on /run/user/1000/tern/daemon.sock"}""" }
        assertEquals(Connection.State.SetupFailed(1, "tern did not answer on /run/user/1000/tern/daemon.sock"), connection.state.value)
        assertEquals(0, resumed)
    }

    @Test fun aLinkThatBrokeOrARouteThatCannotBeBuiltIsAFailureWithItsReason() {
        run { throw IOException("connection reset") }
        assertEquals(Connection.State.SetupFailed(null, "connection reset"), connection.state.value)
        var ran = false
        run(document = Result.failure(IllegalStateException("The key can't be read"))) { ran = true; "{}" }
        assertEquals(false, ran)
        assertEquals(Connection.State.SetupFailed(null, "The key can't be read"), connection.state.value)
        assertEquals(0, resumed)
    }

    @Test fun aConnectionReplacedMeanwhileIsNotReconnected() {
        run(current = false) { """{"exit_status":0,"output":""}""" }
        assertEquals(0, resumed)
    }

    @Test fun startIsOfferedOnlyWhereTheDaemonIsNotRunning() {
        val notRunning = Connection.State.Disconnected(Connection.State.Disconnected.TERN_NOT_RUNNING)
        assertEquals(HostAction.StartServer, hostAction(notRunning, Backend.Tern))
        assertNull(hostAction(Connection.State.Disconnected("connection reset"), Backend.Tern))
        assertNull(hostAction(Connection.State.TernMissing, Backend.Tern))
        assertNull(hostAction(Connection.State.SettingUp, Backend.Tern))
    }

    @Test fun anOpenCodeServerIsStartedOnlyWhereNoneRunsAndNeverInstalled() {
        val notRunning = Connection.State.Disconnected(Connection.State.Disconnected.OPENCODE_NOT_RUNNING)
        assertEquals(HostAction.StartOpenCode, hostAction(notRunning, Backend.OpenCode))
        assertEquals(HostAction.RetryStart, hostAction(Connection.State.SetupFailed(1, "x"), Backend.OpenCode))
        assertNull(hostAction(Connection.State.OpenCodeMissing, Backend.OpenCode))
        assertNull(hostAction(Connection.State.HerdrMissing, Backend.OpenCode))
    }

    @Test fun aFailedTernStartIsRetriedAsAStartNeverAsAHerdrInstall() {
        assertEquals(HostAction.RetryStart, hostAction(Connection.State.SetupFailed(1, "x"), Backend.Tern))
        assertNull(hostAction(Connection.State.HerdrMissing, Backend.Tern))
        assertEquals(HostAction.RetrySetup, hostAction(Connection.State.SetupFailed(1, "x"), Backend.Herdr))
        assertEquals(HostAction.InstallHerdr, hostAction(Connection.State.HerdrMissing, Backend.Herdr))
        assertNull(hostAction(Connection.State.SetupFailed(1, "x"), Backend.HerdrCore))
    }
}
