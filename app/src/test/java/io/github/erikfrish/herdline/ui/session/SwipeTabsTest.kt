package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.Agent
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.Pane
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Tab
import io.github.erikfrish.herdline.core.Workspace
import io.github.erikfrish.herdline.data.DrawerOrder
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Test

class SwipeTabsTest {
    private val node = Node(id = "n1", name = "host", address = "h", user = "u")

    private fun ws(id: String, n: Int) = Workspace(id, n, id, null, null, null, null, false, "", n == 1, AgentStatus.Idle)

    // w1: a, b; w2: c. Activity (latest first): c, a, b.
    private val view = ShellView(
        revision = 1, boot = "b1", focusedWorkspace = "w1", focusedTab = "a", focusedPane = "pa", updateAvailable = null,
        workspaces = listOf(ws("w1", 1), ws("w2", 2)),
        tabs = listOf(
            Tab("a", "w1", 1, "a", false, false, AgentStatus.Idle),
            Tab("b", "w1", 2, "b", false, false, AgentStatus.Idle),
            Tab("c", "w2", 1, "c", false, false, AgentStatus.Idle),
        ),
        panes = listOf("a" to "w1", "b" to "w1", "c" to "w2").map { (t, w) -> Pane("p$t", w, t, null, null, false) },
        agents = listOf("a" to 5L, "b" to 3L, "c" to 9L).map { (t, seq) ->
            Agent("p$t", if (t == "c") "w2" else "w1", t, null, "omp", null, AgentStatus.Idle, false, seq)
        },
    )

    private fun order(by: DrawerOrder, workspace: String = "w1", current: String = "a") =
        swipeTabs(view, node, Settings(drawerOrder = by), workspace, current).map { it.id }

    @Test
    fun lastActivityWalksTheDrawersOrderAcrossWorkspaces() {
        assertEquals(listOf("c", "a", "b"), order(DrawerOrder.LastActivity))
    }

    @Test
    fun workspaceOrderStaysInTheShownWorkspace() {
        assertEquals(listOf("a", "b"), order(DrawerOrder.Workspace))
        assertEquals(listOf("c"), order(DrawerOrder.Workspace, "w2", "c"))
    }

    @Test
    fun inboxAndActivityGroupByStatusBeforeRecency() {
        val statusView = view.copy(
            agents = listOf(
                Agent("pa", "w1", "a", null, "omp", null, AgentStatus.Working, false, 5L),
                Agent("pb", "w1", "b", null, "omp", null, AgentStatus.Blocked, false, 3L),
                Agent("pc", "w2", "c", null, "omp", null, AgentStatus.Idle, false, 9L),
            ),
        )
        assertEquals(
            listOf("b", "a", "c"),
            swipeTabs(statusView, node, Settings(drawerOrder = DrawerOrder.LastActivity), "w1", "a").map { it.id },
        )
        assertEquals(
            listOf("b", "a", "c"),
            swipeTabs(statusView, node, Settings(drawerLayout = io.github.erikfrish.herdline.data.DrawerLayout.Inbox), "w1", "a").map { it.id },
        )
    }

    @Test
    fun aStepFollowsTheActivityOrder() {
        val nav = SessionNavigator(object : SessionLink {
            override val view = this@SwipeTabsTest.view
            override val connected = true
            override fun focusPane(pane: String) = Unit
            override fun focusTab(tab: String) = Unit
        }, "n1", "s1", NavigatorKept())
        val tabs = swipeTabs(view, node, Settings(drawerOrder = DrawerOrder.LastActivity), "w1", "a")
        assertEquals("c", nav.stepTarget("b1", tabs, "a", -1))
        assertEquals("b", nav.stepTarget("b1", tabs, "a", 1))
    }
}
