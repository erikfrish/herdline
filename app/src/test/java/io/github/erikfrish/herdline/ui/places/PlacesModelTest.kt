package io.github.erikfrish.herdline.ui.home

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

class HomeModelTest {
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
        homeModel(hosts.map { (node, view) -> HostInput(node, view, node.id in offline) })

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
        assertEquals(HomeStatus.NeedsYou, api.tabs[1].status)
        assertEquals(HomeStatus.Idle, api.tabs[0].status)
        assertEquals(HomeStatus.NeedsYou, api.status)
        assertEquals(HomeStatus.Done, host.spaces[1].status)
        assertEquals(HomeStatus.NeedsYou, host.status)
    }

    @Test
    fun workingOutranksDoneAndABareShellIsIdle() {
        val m = model(lab to view("w" to listOf(T("a", listOf(AgentStatus.Done, AgentStatus.Working)), T("s", listOf(null)))))
        val tabs = m.hosts.single().spaces.single().tabs
        assertEquals(HomeStatus.Working, tabs[0].status)
        assertEquals(HomeStatus.Idle, tabs[1].status)
        assertFalse(tabs[1].panes.single().isAgent)
    }

    @Test
    fun anOfflineHostIsAnErrorWhateverItsLastViewSaid() {
        val m = model(lab to view("w" to listOf(T("a", listOf(AgentStatus.Working)))), offline = setOf("a"))
        assertEquals(HomeStatus.Error, m.hosts.single().status)
        assertTrue(m.leaves.single().offline)
    }

    @Test
    fun aHostWithNoViewYetIsLoadingAndEmpty() {
        val host = model(lab to null).hosts.single()
        assertTrue(host.loading)
        assertEquals(HomeStatus.Idle, host.status)
        assertTrue(host.spaces.isEmpty())
    }

    @Test
    fun theHostIsNamedOnlyWithMoreThanOneAttached() {
        assertFalse(model(lab to view("w" to listOf(T("a", listOf(AgentStatus.Idle))))).showHost)
        val two = model(lab to view("w" to listOf(T("a", listOf(AgentStatus.Idle)))), other to view("w" to listOf(T("a", listOf(AgentStatus.Idle)))))
        assertTrue(two.showHost)
        val items = two.placeItems({ _, _ -> false })
        assertEquals(2, items.filterIsInstance<PlaceItem.Host>().size)
        // One host: no host line, whatever its name.
        val one = model(lab to view("w" to listOf(T("a", listOf(AgentStatus.Idle))))).placeItems({ _, _ -> false })
        assertTrue(one.none { it is PlaceItem.Host })
    }

    @Test
    fun hostsWithTheSameTitleAreNumberedAndOthersAreNot() {
        val labels = model(lab to null, other to null, twin to null).hosts.associate { it.nodeId to it.label }
        assertEquals("lab · 1", labels["a"])
        assertEquals("talos", labels["b"])
        assertEquals("lab · 2", labels["c"])
    }

    @Test
    fun panesShowUnderASplitTabOnlyWhenItIsOpen() {
        val m = model(lab to view("w" to listOf(T("split", listOf(AgentStatus.Working, null)), T("one", listOf(AgentStatus.Idle)))))
        val closed = m.placeItems({ _, _ -> false })
        assertEquals(0, closed.count { it is PlaceItem.Pane })
        val open = m.placeItems({ _, tab -> tab.label == "split" })
        assertEquals(2, open.count { it is PlaceItem.Pane })
        // A one-pane tab never lists its pane.
        assertEquals(2, open.filterIsInstance<PlaceItem.Tab>().size)
    }

    @Test
    fun sectionsRunNeedsYouWorkingDoneIdleAndEmptyOnesAreLeftOut() {
        val m = model(
            lab to view(
                "w" to listOf(
                    T("i", listOf(AgentStatus.Idle)), T("d", listOf(AgentStatus.Done)), T("w", listOf(AgentStatus.Working)), T("n", listOf(AgentStatus.Blocked)),
                ),
            ),
        )
        assertEquals(listOf(HomeStatus.NeedsYou, HomeStatus.Working, HomeStatus.Done, HomeStatus.Idle), homeSections(m.agents).map { it.status })
        val noDone = model(lab to view("w" to listOf(T("i", listOf(AgentStatus.Idle)), T("n", listOf(AgentStatus.Blocked)))))
        assertEquals(listOf(HomeStatus.NeedsYou, HomeStatus.Idle), homeSections(noDone.agents).map { it.status })
    }

    @Test
    fun idleIsCappedToTheNewestFiveAndTheRestIsCounted() {
        val tabs = (0 until 8).map { T("t$it", listOf(AgentStatus.Idle), seq = it.toLong()) }
        val m = model(lab to view("w" to tabs))
        val idle = homeSections(m.agents).single()
        assertEquals(5, idle.rows.size)
        assertEquals(3, idle.hidden)
        // Newest first: the highest state-change order leads.
        assertEquals(listOf("t7", "t6", "t5", "t4", "t3"), idle.rows.map { it.tab })
        val all = homeSections(m.agents, showAllIdle = true).single()
        assertEquals(8, all.rows.size)
        assertEquals(0, all.hidden)
    }

    @Test
    fun theCapNeverHidesWhatNeedsYouOrIsWorking() {
        val tabs = (0 until 7).map { T("n$it", listOf(AgentStatus.Blocked)) } + (0 until 7).map { T("w$it", listOf(AgentStatus.Working)) }
        val sections = homeSections(model(lab to view("w" to tabs)).agents)
        assertEquals(listOf(7, 7), sections.map { it.rows.size })
        assertEquals(listOf(0, 0), sections.map { it.hidden })
    }

    @Test
    fun idleRecencyFromWhenTheStateWasSeenBeatsTheStateChangeOrder() {
        val m = model(lab to view("w" to listOf(T("old", listOf(AgentStatus.Idle), seq = 9), T("new", listOf(AgentStatus.Idle), seq = 1))))
        val seen = mapOf("new" to 100L)
        val order = homeSections(m.agents, recency = { seen[it.tab] ?: 0L }).single().rows.map { it.tab }
        assertEquals(listOf("new", "old"), order)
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
    fun theInboxHoldsNeedsYouAndDoneNewestFirstAndSkipsDismissedOnes() {
        val m = model(
            lab to view(
                "w" to listOf(
                    T("done", listOf(AgentStatus.Done), seq = 2), T("ask", listOf(AgentStatus.Blocked), seq = 5),
                    T("busy", listOf(AgentStatus.Working), seq = 9), T("idle", listOf(AgentStatus.Idle), seq = 1),
                ),
            ),
        )
        val events = homeEvents(m.agents, emptySet())
        assertEquals(listOf("ask", "done"), events.map { it.leaf.tab })
        val seen = setOf(events.first().key)
        assertEquals(listOf("done"), homeEvents(m.agents, seen).map { it.leaf.tab })
    }

    @Test
    fun aDismissalEndsWhenTheAgentMovesOn() {
        val asking = model(lab to view("w" to listOf(T("a", listOf(AgentStatus.Blocked), seq = 1)))).agents
        val key = asking.single().eventKey
        // Still asking: the mark holds.
        assertEquals(setOf(key), liveDismissals(asking, setOf(key)))
        // Answered and later asking again, a new state change: the old mark names nothing, so the new ask shows.
        val again = model(lab to view("w" to listOf(T("a", listOf(AgentStatus.Blocked), seq = 2)))).agents
        assertTrue(liveDismissals(again, setOf(key)).isEmpty())
        assertEquals(1, homeEvents(again, setOf(key)).size)
        // Now working: nothing to dismiss, and no event.
        val working = model(lab to view("w" to listOf(T("a", listOf(AgentStatus.Working), seq = 3)))).agents
        assertTrue(liveDismissals(working, setOf(key)).isEmpty())
        assertTrue(homeEvents(working, emptySet()).isEmpty())
    }

    @Test
    fun marksOfAHostWithoutAViewSurviveUntilItAnswers() {
        val asking = model(lab to view("w" to listOf(T("a", listOf(AgentStatus.Blocked), seq = 1)))).agents
        val key = asking.single().eventKey
        // Right after a restart the host has no agents yet: its mark waits, another host's moved-on mark goes.
        val stale = "boot\u0000b\u0000p\u0000NeedsYou\u00001"
        assertEquals(setOf(key), liveDismissals(emptyList(), setOf(key, stale), seen = setOf("b")))
        assertEquals(setOf(key), liveDismissals(emptyList(), setOf(key), seen = emptySet()))
        assertTrue(liveDismissals(emptyList(), setOf(stale), seen = setOf("b")).isEmpty())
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
    fun jumpWithNothingTypedOffersWhatNeedsYouThenRecentWithoutRepeats() {
        val m = model(
            lab to view("w" to listOf(T("ask", listOf(AgentStatus.Blocked)), T("a", listOf(AgentStatus.Idle)), T("b", listOf(AgentStatus.Done)))),
        )
        val ask = m.hosts.single().spaces.single().tabs[0]
        val a = m.hosts.single().spaces.single().tabs[1]
        val idle = m.jumpIdle(mapOf("a" to listOf("t:" + a.id, "t:" + ask.id, "p:gone", "t:gone")))
        assertEquals(listOf("ask"), idle.needsYou.map { it.tab })
        // The asking tab is already above; an unknown place is skipped.
        assertEquals(listOf("a"), idle.recent.map { it.tab })
    }

    @Test
    fun steppingWalksTheBoardOrderAndWraps() {
        val m = model(lab to view("w" to listOf(T("i", listOf(AgentStatus.Idle)), T("n", listOf(AgentStatus.Blocked)), T("w", listOf(AgentStatus.Working)))))
        val order = homeOrder(m.agents)
        assertEquals(listOf("n", "w", "i"), order.map { it.tab })
        assertEquals("w", stepAgent(order, order[0].key, 1)?.tab)
        assertEquals("n", stepAgent(order, order[2].key, 1)?.tab)
        assertEquals("i", stepAgent(order, order[0].key, -1)?.tab)
        // Not on an agent (a shell): the first one.
        assertEquals("n", stepAgent(order, "elsewhere", 1)?.tab)
        assertNull(stepAgent(emptyList(), null, 1))
    }

    @Test
    fun aSplitTabOpensTheFocusedPaneElseTheFirstAgent() {
        val m = model(lab to view("w" to listOf(T("split", listOf(null, AgentStatus.Working)))))
        val tab = m.hosts.single().spaces.single().tabs.single()
        assertEquals(tab.panes[1].id, tab.entry?.id)
        assertEquals(tab.panes[1].id, m.paneFor(HomeGo("a", tab = tab.id)))
        assertEquals("x", m.paneFor(HomeGo("a", pane = "x")))
    }

    @Test
    fun railInitialsTakeTwoWordsOrTheFirstTwoLetters() {
        assertEquals("FB", tabInitials("fix build"))
        assertEquals("DE", tabInitials("deploy"))
        assertEquals("A", tabInitials("a"))
        assertEquals("?", tabInitials(" "))
    }
}
