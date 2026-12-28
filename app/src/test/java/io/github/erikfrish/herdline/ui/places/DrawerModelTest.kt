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
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerModelTest {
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

    private fun rows(
        m: PlacesModel, idle: List<PlaceHost> = emptyList(), here: Here? = null, folds: DrawerFolds = DrawerFolds(), query: String = "",
    ) = drawerRows(m, idle, here, folds, query)

    private val one = model(lab to view("api" to listOf(T("a", listOf(AgentStatus.Idle)), T("b", listOf(AgentStatus.Working)))))

    @Test
    fun oneHostHasNoHostHeaderAndEndsWithNewWorkspace() {
        val r = rows(one)
        assertTrue(r.none { it is DrawerRow.Host })
        assertEquals(listOf("Space", "Tab", "Tab", "NewWorkspace"), r.map { it::class.simpleName })
    }

    @Test
    fun severalHostsEachGetAGroupHeaderAndNoNewWorkspaceRow() {
        val m = model(lab to view("api" to listOf(T("a", listOf(AgentStatus.Idle)))), other to view("web" to listOf(T("b", listOf(AgentStatus.Idle)))))
        val r = rows(m)
        assertEquals(listOf("a", "b"), r.filterIsInstance<DrawerRow.Host>().map { it.host.nodeId })
        assertTrue(r.none { it is DrawerRow.NewWorkspace })
    }

    @Test
    fun aSavedHostWithoutAConnectionJoinsTheGroupsAndCountsTowardTheHostHeader() {
        val r = rows(one, idle = listOf(idleHost(other, "talos")))
        val hosts = r.filterIsInstance<DrawerRow.Host>()
        assertEquals(listOf(true, false), hosts.map { it.attached })
        assertTrue(r.any { it is DrawerRow.Note && !it.attached })
    }

    @Test
    fun hostsFollowTheSavedOrderWhetherAttachedOrNot() {
        // Saved: twin, talos, lab. lab and twin are attached, talos is not: the drawer still lists twin, talos, lab.
        val m = model(
            lab to view("api" to listOf(T("a", listOf(AgentStatus.Idle)))),
            twin to view("ops" to listOf(T("c", listOf(AgentStatus.Idle)))),
        )
        val r = drawerRows(m, listOf(idleHost(other, "talos")), null, DrawerFolds(), "", order = listOf(twin, other, lab))
        assertEquals(listOf("c", "b", "a"), r.filterIsInstance<DrawerRow.Host>().map { it.host.nodeId })
        // Each host's own rows come right under its header.
        r.forEachIndexed { i, row ->
            if (row is DrawerRow.Host) {
                val next = r[i + 1]
                assertEquals(row.host.nodeId, (next as? DrawerRow.Space)?.host?.nodeId ?: (next as DrawerRow.Note).host.nodeId)
            }
        }
    }

    @Test
    fun needsYouLeadsOnlyWhenSomethingAsksAndListsAgentsFromEveryHost() {
        assertTrue(rows(one).none { it is DrawerRow.NeedsHeader })
        val m = model(
            lab to view("api" to listOf(T("a", listOf(AgentStatus.Blocked)))),
            other to view("web" to listOf(T("b", listOf(AgentStatus.Blocked, AgentStatus.Working)))),
        )
        val r = rows(m)
        assertEquals(DrawerRow.NeedsHeader(2), r.first())
        assertEquals(listOf("a", "b"), r.filterIsInstance<DrawerRow.Needs>().map { it.leaf.nodeId })
    }

    @Test
    fun foldedHostsAndWorkspacesListNothingUnderThem() {
        val m = model(lab to view("api" to listOf(T("a", listOf(AgentStatus.Idle)))), other to view("web" to listOf(T("b", listOf(AgentStatus.Idle)))))
        val hostFolded = rows(m, folds = DrawerFolds(hosts = setOf("a")))
        assertEquals(1, hostFolded.count { it is DrawerRow.Tab })
        assertTrue(hostFolded.filterIsInstance<DrawerRow.Host>().first { it.host.nodeId == "a" }.collapsed)
        val spaceFolded = rows(one, folds = DrawerFolds(spaces = setOf("a:w0")))
        assertEquals(listOf("Space"), spaceFolded.map { it::class.simpleName }.filter { it == "Space" || it == "Tab" })
    }

    @Test
    fun panesShowOnlyUnderASplitTabThatHoldsHereOrAsksOrWasOpened() {
        val m = model(lab to view("w" to listOf(T("split", listOf(AgentStatus.Idle, null)), T("solo", listOf(AgentStatus.Idle)))))
        assertTrue(rows(m).none { it is DrawerRow.Pane })
        val pane = m.hosts.single().spaces.single().tabs[0].panes[1].id
        val here = rows(m, here = Here("a", pane))
        assertEquals(2, here.count { it is DrawerRow.Pane })
        assertTrue(here.filterIsInstance<DrawerRow.Pane>().single { it.pane.id == pane }.current)
        // By hand wins over the default, both ways.
        assertEquals(2, rows(m, folds = DrawerFolds(tabs = mapOf("a:w0-t0" to true))).count { it is DrawerRow.Pane })
        assertTrue(rows(m, here = Here("a", pane), folds = DrawerFolds(tabs = mapOf("a:w0-t0" to false))).none { it is DrawerRow.Pane })
        val asking = model(lab to view("w" to listOf(T("split", listOf(AgentStatus.Blocked, null)))))
        assertEquals(2, rows(asking).count { it is DrawerRow.Pane })
    }

    @Test
    fun theCurrentTabIsMarkedOnceAndOnlyWhenItsPanesAreHidden() {
        val pane = one.hosts.single().spaces.single().tabs[1].panes.single().id
        val tabs = rows(one, here = Here("a", pane)).filterIsInstance<DrawerRow.Tab>()
        assertEquals(listOf(false, true), tabs.map { it.current })
    }

    @Test
    fun aQueryReplacesTheTreeWithJumpResultsAcrossHosts() {
        val m = model(lab to view("api" to listOf(T("build", listOf(AgentStatus.Working)))), other to view("web" to listOf(T("deploy", listOf(AgentStatus.Blocked)))))
        assertEquals(listOf("deploy"), rows(m, query = "talos").filterIsInstance<DrawerRow.Found>().map { it.leaf.tab })
        assertEquals(2, rows(m, query = "omp").filterIsInstance<DrawerRow.Found>().size)
        assertEquals(listOf(DrawerRow.NothingFound), rows(m, query = "zzz"))
        assertFalse(rows(m, query = "omp").any { it is DrawerRow.Host })
    }

    @Test
    fun noHostsAtAllSaysSo() {
        assertEquals(listOf(DrawerRow.NoHosts), rows(model()))
    }

    @Test
    fun theDrawerOpensAtAHostsGroup() {
        val m = model(lab to view("api" to listOf(T("a", listOf(AgentStatus.Blocked)))), other to view("web" to listOf(T("b", listOf(AgentStatus.Idle)))))
        val r = rows(m)
        assertEquals(r.indexOfFirst { it is DrawerRow.Host && it.host.nodeId == "b" }, r.hostIndex("b"))
        assertEquals(0, r.hostIndex("missing"))
    }

    @Test
    fun theDrawerOpensOneRowAboveHereUnlessSomethingAsks() {
        val tabs = (0 until 30).map { T("t$it", listOf(AgentStatus.Idle)) }
        val m = model(lab to view("api" to tabs))
        val pane = m.hosts.single().spaces.single().tabs[20].panes.single().id
        val r = rows(m, here = Here("a", pane))
        val current = r.indexOfFirst { it is DrawerRow.Tab && it.current }
        val h = Here("a", pane)
        assertEquals((current - 2).coerceAtLeast(0), r.openIndex(null, h))
        // Nothing on screen: the top. A host asked for by the header: its group.
        assertEquals(0, rows(m).openIndex(null, null))
        assertEquals(r.hostIndex("a"), rows(m).openIndex("a", null))
        // Something asking above does not pull the open to the top: the active tab wins.
        val asking = model(lab to view("api" to tabs + T("ask", listOf(AgentStatus.Blocked))))
        val askPane = asking.hosts.single().spaces.single().tabs[20].panes.single().id
        val ar = rows(asking, here = Here("a", askPane))
        assertEquals((ar.indexOfFirst { it is DrawerRow.Tab && it.current } - 2).coerceAtLeast(0), ar.openIndex(null, Here("a", askPane)))
    }

    @Test
    fun theDrawerOpensOnTheActiveTabNotTheHostInEveryLayoutWithManyTabs() {
        val tabs = (0 until 60).map { T("t$it", listOf(AgentStatus.Idle)) }
        val m = model(lab to view("api" to tabs), other to view("web" to tabs))
        val pane = m.hosts[1].spaces.single().tabs[45].panes.single().id
        val h = Here("b", pane)
        for (layout in io.github.erikfrish.herdline.data.DrawerLayout.entries) {
            val r = drawerRows(m, emptyList(), h, DrawerFolds(), "", io.github.erikfrish.herdline.data.DrawerView(layout = layout))
            val at = r.hereIndex(h)
            val crossHost = layout == io.github.erikfrish.herdline.data.DrawerLayout.All || layout == io.github.erikfrish.herdline.data.DrawerLayout.Inbox
            assertTrue("$layout has the place", if (crossHost) at >= 0 else at > r.hostIndex("b"))
            assertEquals((at - 2).coerceAtLeast(0), r.openIndex("a", h))
        }
    }

    @Test
    fun allSessionsFlatLayoutListsEveryAttachedHostsTabsWithoutHostHeadersAndTagsEachHost() {
        val m = model(
            lab to view("api" to listOf(T("a", listOf(AgentStatus.Idle)))),
            other to view("web" to listOf(T("b", listOf(AgentStatus.Working)))),
        )
        val idle = listOf(idleHost(twin, "twin"))
        val r = drawerRows(m, idle, null, DrawerFolds(), "", io.github.erikfrish.herdline.data.DrawerView(layout = io.github.erikfrish.herdline.data.DrawerLayout.All))
        val tabs = r.filterIsInstance<DrawerRow.Tab>()
        assertEquals(listOf("a", "b"), tabs.map { it.tab.title })
        assertTrue(tabs.all { it.showHost })
        // Attached hosts get no group header in All layout; detached hosts remain reachable at the end.
        assertEquals(listOf("c"), r.filterIsInstance<DrawerRow.Host>().map { it.host.nodeId })
    }

    @Test
    fun aFoldedWorkspaceOrHostIsWhereTheActivePlaceIs() {
        val m = model(lab to view("api" to listOf(T("a", listOf(AgentStatus.Idle)))), other to view("web" to listOf(T("b", listOf(AgentStatus.Idle)))))
        val pane = m.hosts[1].spaces.single().tabs.single().panes.single().id
        val h = Here("b", pane)
        val space = rows(m, here = h, folds = DrawerFolds(spaces = setOf("b:w0")))
        assertTrue(space[space.hereIndex(h)] is DrawerRow.Space)
        val host = rows(m, here = h, folds = DrawerFolds(hosts = setOf("b")))
        assertTrue(host[host.hereIndex(h)] is DrawerRow.Host)
    }

    @Test
    fun searchListsOnlyWhatTheViewShowsAndCountsTheRest() {
        val m = model(lab to view("api" to listOf(T("build", listOf(AgentStatus.Working)), T("sh", listOf(null)))))
        val v = io.github.erikfrish.herdline.data.DrawerView(hideShells = true)
        val r = drawerRows(m, emptyList(), null, DrawerFolds(), "build", v)
        assertEquals(listOf("build"), r.filterIsInstance<DrawerRow.Found>().map { it.leaf.tab })
        val hidden = drawerRows(m, emptyList(), null, DrawerFolds(), "sh", v)
        assertEquals(listOf(DrawerRow.NothingFound, DrawerRow.Scope(1)), hidden)
    }

    @Test
    fun revealingHiddenMatchesListsThemWithoutChangingTheView() {
        val m = model(lab to view("api" to listOf(T("build", listOf(AgentStatus.Working)), T("sh", listOf(null)))))
        val v = io.github.erikfrish.herdline.data.DrawerView(hideShells = true)
        val r = drawerRows(m, emptyList(), null, DrawerFolds(), "sh", v, revealHidden = true)
        assertEquals(listOf("sh"), r.filterIsInstance<DrawerRow.Found>().map { it.leaf.tab })
        assertEquals(listOf(DrawerRow.Scope(1, revealed = true)), r.filterIsInstance<DrawerRow.Scope>())
        // Nothing hidden: revealing adds no row.
        assertTrue(drawerRows(m, emptyList(), null, DrawerFolds(), "build", v, revealHidden = true).none { it is DrawerRow.Scope })
    }
}
