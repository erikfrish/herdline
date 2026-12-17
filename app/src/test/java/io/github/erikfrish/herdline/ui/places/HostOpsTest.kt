package io.github.erikfrish.herdline.ui.places

import io.github.erikfrish.herdline.core.Capabilities
import io.github.erikfrish.herdline.data.Backend
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostOpsTest {
    private fun caps(backend: Backend, json: String) = Capabilities.parse(JSONObject(json), backend)

    @Test
    fun herdrClosesAndTernCreatesWithoutSourceOrEnv() {
        assertEquals(Ending.Close, HostOps(Backend.Herdr, null).tabEnding)
        assertTrue(HostOps(Backend.Herdr, null).workspaceSourceAndEnv)
        assertFalse(HostOps(Backend.Tern, null).workspaceSourceAndEnv)
    }

    @Test
    fun t3ArchivesAndOrcaEndsTheSession() {
        val ok = """{"tab.close":null,"pane.close":"unsupported_backend","workspace.close":"unsupported_backend"}"""
        assertEquals(Ending.Archive, HostOps(Backend.T3Code, caps(Backend.T3Code, ok)).tabEnding)
        assertEquals(Ending.EndSession, HostOps(Backend.Orca, caps(Backend.Orca, ok)).tabEnding)
        assertFalse(HostOps(Backend.T3Code, caps(Backend.T3Code, ok)).can("workspace.close"))
        assertFalse(HostOps(Backend.Orca, caps(Backend.Orca, ok)).can("pane.close"))
    }

    @Test
    fun openCodeArchivesTabAndNeverClosesWorkspaceOrPane() {
        val ops = HostOps(Backend.OpenCode, caps(Backend.OpenCode, """{"tab.close":null,"workspace.close":null,"pane.close":null}"""))
        assertEquals(Ending.Archive, ops.tabEnding)
        assertFalse(ops.can("workspace.close"))
        assertFalse(ops.can("pane.close"))
    }

    @Test
    fun anActionTheBackendLeavesOutIsOff() {
        assertFalse(HostOps(Backend.T3Code, caps(Backend.T3Code, "{}")).can("tab.rename"))
        assertNull(HostOps(Backend.Herdr, caps(Backend.Herdr, """{"tab.close":"unsupported_backend"}""")).tabEnding)
    }
}
