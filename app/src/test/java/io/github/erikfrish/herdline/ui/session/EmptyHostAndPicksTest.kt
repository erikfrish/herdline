package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.Pane
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Tab
import io.github.erikfrish.herdline.core.Workspace
import io.github.erikfrish.herdline.data.MAX_ATTACHMENTS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmptyHostAndPicksTest {
    private fun workspace(id: String, label: String) = Workspace(id, 1, label, null, null, null, null, false, "t1", true, AgentStatus.Idle)

    private fun view(workspaces: List<Workspace>, panes: List<Pane>) = ShellView(
        revision = 1, boot = "b1", focusedWorkspace = workspaces.firstOrNull()?.id, focusedTab = null, focusedPane = null,
        updateAvailable = null, workspaces = workspaces,
        tabs = panes.map { Tab(it.tab, it.workspace, 1, it.tab, false, false, AgentStatus.Idle) },
        panes = panes, agents = emptyList(),
    )

    private val connected = Connection.State.Connected("1.0")

    @Test
    fun onlyAConnectedHostWithNothingOpenOffersTheFirstWorkspace() {
        assertTrue(hostEmpty(connected, view(emptyList(), emptyList())))
        // A listing still on its way, or a link not up, is not an empty host.
        assertFalse(hostEmpty(connected, null))
        assertFalse(hostEmpty(Connection.State.Connecting, view(emptyList(), emptyList())))
        assertFalse(hostEmpty(Connection.State.Disconnected("gone"), view(emptyList(), emptyList())))
        // A workspace whose first pane has not come yet holds something: the terminal's wait says so instead.
        assertFalse(hostEmpty(connected, view(listOf(workspace("w1", "ws")), emptyList())))
        assertFalse(hostEmpty(connected, view(listOf(workspace("w1", "ws")), listOf(Pane("w1:p1", "w1", "t1", null, null, true)))))
    }

    @Test
    fun picksPastTheLimitAddWhatFitsAndSaySoAndABusyDraftTakesNone() {
        assertEquals(PickOutcome(3, null), pickOutcome(picked = 3, held = 0, busy = false))
        assertEquals(PickOutcome(2, PICKS_OVER_LIMIT), pickOutcome(picked = 4, held = MAX_ATTACHMENTS - 2, busy = false))
        // A full draft adds nothing, yet still says why.
        assertEquals(PickOutcome(0, PICKS_OVER_LIMIT), pickOutcome(picked = 1, held = MAX_ATTACHMENTS, busy = false))
        assertEquals(PickOutcome(0, PICKS_WHILE_BUSY), pickOutcome(picked = 1, held = 0, busy = true))
        assertEquals(PickOutcome(0, PICKS_WHILE_BUSY), pickOutcome(picked = 4, held = MAX_ATTACHMENTS - 2, busy = true))
    }

    @Test
    fun workspacesSharingALabelAreNumberedInHerdrsOrderAndALoneOneIsNot() {
        val suffixes = workspaceSuffixes(listOf(workspace("a", "herdline"), workspace("b", "lab"), workspace("c", "herdline"), workspace("d", "herdline")))
        assertEquals(mapOf("a" to 1, "c" to 2, "d" to 3), suffixes)
    }
}
