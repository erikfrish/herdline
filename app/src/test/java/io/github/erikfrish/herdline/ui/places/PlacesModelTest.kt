package io.github.erikfrish.herdline.ui.places

import io.github.erikfrish.herdline.core.Agent
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.Pane
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Tab
import io.github.erikfrish.herdline.core.Workspace
import io.github.erikfrish.herdline.data.Node
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacesModelTest {
    private val lab = Node(id = "a", name = "lab", address = "192.0.2.1", user = "u")
    private val other = Node(id = "b", name = "talos", address = "192.0.2.2", user = "u")
    private val twin = Node(id = "c", name = "lab", address = "192.0.2.3", user = "u")

    /** A tab with one pane per entry; a null status is a shell. [seq] orders state changes. */
    private data class T(val label: String, val panes: List<AgentStatus?>, val seq: Long = 0)

    private fun view(vararg spaces: Pair<String, List<T>>, boot: String = "boot"): ShellView {
        val workspaces = mutableListOf<Workspace>()
        val tabs = mutableListOf<Tab>()
        val panes = mutableListOf<Pane>()
        val agents = mutableListOf<Agent>()
        spaces.forEachIndexed { w, (name, list) ->
            val ws = "w$w"
            workspaces += Workspace(ws, w + 1, name, null, null, null, null, false, "", false, AgentStatus.Idle)
            list.forEachIndexed { t, spec ->
                val tab = "$ws-t$t"
                // Herdr's own tab status is not what the model reads: panes are.
                tabs += Tab(tab, ws, t + 1, spec.label, false, false, AgentStatus.Idle)
                spec.panes.forEachIndexed { p, status ->
                    val pane = "$tab-p$p"
                    panes += Pane(pane, ws, tab, null, "/work/${spec.label}", false)
                    if (status != null) agents += Agent(pane, ws, tab, null, "omp", "task ${spec.label}$p", status, false, spec.seq)
                }
            }
        }
        return ShellView(1, boot, null, null, null, null, workspaces, tabs, panes, agents)
    }

    private fun model(vararg hosts: Pair<Node, ShellView?>, offline: Set<String> = emptySet()) =
        placesModel(hosts.map { (node, view) -> HostInput(node, view, node.id in offline) })

    @Test
    fun aTabSpaceAndHostShowTheirWorstChildState() {
        val m = model(
            lab to view(
                "api" to listOf(T("a", listOf(AgentStatus.Idle)), T("b", listOf(AgentStatus.Working, AgentStatus.Blocked))),
                "web" to listOf(T("c", listOf(AgentStatus.Done)), T("d", listOf(null))),
            ),
        )
        val host = m.hosts.single()
        val api = host.spaces[0]
        assertEquals(PlaceStatus.NeedsYou, api.tabs[1].status)
        assertEquals(PlaceStatus.Idle, api.tabs[0].status)
        assertEquals(PlaceStatus.NeedsYou, api.status)
        assertEquals(PlaceStatus.Done, host.spaces[1].status)
        assertEquals(PlaceStatus.NeedsYou, host.status)
    }

    @Test
    fun workingOutranksDoneAndABareShellIsIdle() {
        val m = model(lab to view("w" to listOf(T("a", listOf(AgentStatus.Done, AgentStatus.Working)), T("s", listOf(null)))))
        val tabs = m.hosts.single().spaces.single().tabs
        assertEquals(PlaceStatus.Working, tabs[0].status)
        assertEquals(PlaceStatus.Idle, tabs[1].status)
        assertFalse(tabs[1].panes.single().isAgent)
    }

    @Test
    fun anOfflineHostIsAnErrorWhateverItsLastViewSaid() {
        val m = model(lab to view("w" to listOf(T("a", listOf(AgentStatus.Working)))), offline = setOf("a"))
        assertEquals(PlaceStatus.Error, m.hosts.single().status)
        assertTrue(m.leaves.single().offline)
    }

    @Test
    fun aHostWithNoViewYetIsLoadingAndEmpty() {
        val host = model(lab to null).hosts.single()
        assertTrue(host.loading)
        assertEquals(PlaceStatus.Idle, host.status)
        assertTrue(host.spaces.isEmpty())
    }

    @Test
    fun theHostIsNamedOnlyWithMoreThanOneAttached() {
        assertFalse(model(lab to view("w" to listOf(T("a", listOf(AgentStatus.Idle))))).showHost)
        val two = model(lab to view("w" to listOf(T("a", listOf(AgentStatus.Idle)))), other to view("w" to listOf(T("a", listOf(AgentStatus.Idle)))))
        assertTrue(two.showHost)
    }

    @Test
    fun hostsWithTheSameTitleAreNumberedAndOthersAreNot() {
        val labels = model(lab to null, other to null, twin to null).hosts.associate { it.nodeId to it.label }
        assertEquals("lab · 1", labels["a"])
        assertEquals("talos", labels["b"])
        assertEquals("lab · 2", labels["c"])
    }

    @Test
    fun theNeedsYouCountIsEveryAskingAgentOnEveryHost() {
        val m = model(
            lab to view("w" to listOf(T("a", listOf(AgentStatus.Blocked, AgentStatus.Blocked)), T("b", listOf(AgentStatus.Working)))),
            other to view("w" to listOf(T("c", listOf(AgentStatus.Blocked)), T("d", listOf(null)))),
        )
        assertEquals(3, m.needsYou)
    }

    @Test
    fun jumpFindsAgentsAndShellsAcrossHostsByAnyContextWord() {
        val m = model(
            lab to view("api" to listOf(T("build", listOf(AgentStatus.Working)), T("scratch", listOf(null)))),
            other to view("web" to listOf(T("deploy", listOf(AgentStatus.Idle)))),
        )
        assertEquals(listOf("scratch"), m.leaves.jump("scratch").map { it.tab })
        // Host, workspace, program and directory all match; every word must.
        assertEquals(listOf("deploy"), m.leaves.jump("talos web").map { it.tab })
        assertEquals(2, m.leaves.jump("omp").size)
        assertEquals(listOf("build"), m.leaves.jump("lab api omp").map { it.tab })
        assertTrue(m.leaves.jump("nothing here").isEmpty())
        assertTrue(m.leaves.jump("  ").isEmpty())
    }

    @Test
    fun jumpResultsListWhatNeedsYouFirst() {
        val m = model(lab to view("w" to listOf(T("a", listOf(AgentStatus.Idle)), T("b", listOf(AgentStatus.Blocked)))))
        assertEquals(listOf("b", "a"), m.leaves.jump("omp").map { it.tab })
    }

    @Test
    fun aSplitTabOpensTheFocusedPaneElseTheFirstAgent() {
        val m = model(lab to view("w" to listOf(T("split", listOf(null, AgentStatus.Working)))))
        val tab = m.hosts.single().spaces.single().tabs.single()
        assertEquals(tab.panes[1].id, tab.entry?.id)
    }

    @Test
    fun aOnePaneTabTheUserNamedKeepsThatNameWhileItsAgentRetitlesAfterItsFolder() {
        // QA 0.6.198: herdr-core tab "gb" listed in Jump as "gc", its OMP's title after a cd.
        val v = ShellView(
            1, "boot", null, null, null, null,
            listOf(Workspace("w", 1, "work", null, null, null, null, false, "", false, AgentStatus.Idle)),
            listOf(Tab("t1", "w", 1, "gb", false, false, AgentStatus.Idle), Tab("t2", "w", 2, "OMP", false, false, AgentStatus.Idle)),
            listOf(Pane("p1", "w", "t1", null, "/work/gc", false), Pane("p2", "w", "t2", null, "/work", false)),
            listOf(
                Agent("p1", "w", "t1", null, "omp", "π > gc", AgentStatus.Idle, false),
                Agent("p2", "w", "t2", null, "omp", "π > fix the build", AgentStatus.Idle, false),
            ),
        )
        val leaves = model(lab to v).leaves
        assertEquals(listOf("gb"), leaves.jump("gc").map { it.title })
        // A tab herdr-core named after its program is still named by its agent's task.
        assertEquals("fix the build", leaves.single { it.tabId == "t2" }.title)
    }
}
