package io.github.erikfrish.herdline.ui.places

import io.github.erikfrish.herdline.core.Agent
import io.github.erikfrish.herdline.core.ArchivedSession
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.Layout
import io.github.erikfrish.herdline.core.Pane
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Tab
import io.github.erikfrish.herdline.core.Workspace
import io.github.erikfrish.herdline.data.DrawerLayout
import io.github.erikfrish.herdline.data.DrawerOrder
import io.github.erikfrish.herdline.data.DrawerShow
import io.github.erikfrish.herdline.data.DrawerView
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerViewTest {
    private val lab = Node(id = "a", name = "lab", address = "192.0.2.1", user = "u")
    private val other = Node(id = "b", name = "talos", address = "192.0.2.2", user = "u")

    /** A tab with one pane per entry; a null status is a shell. [seq] orders state changes. */
    private data class T(val label: String, val panes: List<AgentStatus?>, val seq: Long? = null)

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

    private fun model(vararg hosts: Pair<Node, ShellView?>) = placesModel(hosts.map { (node, v) -> HostInput(node, v, false) })

    private val idle = AgentStatus.Idle
    private val work = AgentStatus.Working
    private val ask = AgentStatus.Blocked
    private val done = AgentStatus.Done

    private val mixed = model(
        lab to view(
            "api" to listOf(T("build", listOf(work), 5), T("shell", listOf(null)), T("review", listOf(idle), 9)),
            "web" to listOf(T("ui", listOf(ask), 7), T("old", listOf(done), 2), T("split", listOf(idle, work), 3)),
        ),
    )

    private fun shown(v: DrawerView) = mixed.hosts[0].entries(v).map { it.tab.title }

    @Test
    fun defaultViewListsEveryTab() {
        assertEquals(6, shown(DrawerView()).size)
        assertEquals(0, mixed.hiddenTabs(DrawerView()))
    }

    @Test
    fun hideTogglesNeverHideATabThatNeedsYou() {
        val v = DrawerView(hideShells = true, hideIdleDone = true)
        assertEquals(listOf("build", "ui", "split"), shown(v))
        assertEquals(3, mixed.hiddenTabs(v))
    }

    @Test
    fun hideShellsKeepsIdleAgents() {
        assertEquals(listOf("build", "review", "ui", "old", "split"), shown(DrawerView(hideShells = true)))
    }

    @Test
    fun statusChoiceListsExactlyItsTabsAndOverridesTheToggles() {
        val toggles = DrawerView(hideShells = true, hideIdleDone = true)
        assertEquals(listOf("ui"), shown(toggles.copy(show = DrawerShow.NeedsYou)))
        // A split tab with one working pane is Working; Ready is idle or done agent tabs, never a shell.
        assertEquals(listOf("build", "split"), shown(toggles.copy(show = DrawerShow.Working)))
        assertEquals(listOf("review", "old"), shown(toggles.copy(show = DrawerShow.Ready)))
    }

    @Test
    fun aTabSeqIsItsAgentsLatest() {
        assertEquals(3L, mixed.hosts[0].spaces[1].tabs[2].seq)
        assertEquals(null, mixed.hosts[0].spaces[0].tabs[1].seq)
    }

    private fun keys(v: DrawerView = DrawerView()) = lastActivityOrder(mixed.hosts.activityKeys(v))

    @Test
    fun lastActivityIsNewestFirstThenShellsInHerdrOrder() {
        assertEquals(listOf("a:w0-t2", "a:w1-t0", "a:w0-t0", "a:w1-t2", "a:w1-t1", "a:w0-t1"), keys().map { it.key })
    }

    @Test
    fun seqsOfDifferentRunsAreNeverCompared() {
        val rows = listOf(ActivityKey("a1", "x", 5), ActivityKey("b1", "y", 900), ActivityKey("a2", "x", 50), ActivityKey("b2", "y", null))
        assertEquals(listOf("a2", "a1", "b1", "b2"), lastActivityOrder(rows).map { it.key })
    }

    @Test
    fun aLiveChangeMovesNoHeldRowButIsCounted() {
        val before = listOf(ActivityKey("a", "b", 30), ActivityKey("b", "b", 20), ActivityKey("c", "b", 10))
        val fresh = lastActivityOrder(listOf(ActivityKey("a", "b", 30), ActivityKey("b", "b", 20), ActivityKey("c", "b", 40)))
        assertEquals("c", fresh.first().key)
        val held = heldOrder(before, fresh)
        assertEquals(listOf("a", "b", "c"), held.map { it.key })
        assertEquals(1, changedSince(held, fresh))
        assertEquals(0, changedSince(fresh, fresh))
    }

    @Test
    fun aClosedTabDropsOutAndANewOneJoinsAtTheEnd() {
        val before = listOf(ActivityKey("a", "b", 3), ActivityKey("b", "b", 2), ActivityKey("c", "b", 1))
        val fresh = listOf(ActivityKey("a", "b", 3), ActivityKey("c", "b", 1), ActivityKey("n", "b", null))
        assertEquals(listOf("a", "c", "n"), heldOrder(before, fresh).map { it.key })
        // The new tab already sits where the fresh order puts it: nothing would move, so no pill.
        assertEquals(0, changedSince(heldOrder(before, fresh), fresh))
    }

    @Test
    fun aFirstSeqKeepsTheHeldSectionUntilUpdated() {
        val before = listOf(ActivityKey("a", "b", 5), ActivityKey("t", "b", null))
        val fresh = lastActivityOrder(listOf(ActivityKey("a", "b", 5), ActivityKey("t", "b", 6)))
        assertEquals(listOf<Long?>(5, null), heldOrder(before, fresh).map { it.seq })
        assertEquals(1, changedSince(before, fresh))
    }

    private fun rows(v: DrawerView, ranks: Map<String, Int> = emptyMap(), m: PlacesModel = mixed) =
        drawerRows(m, emptyList(), null, DrawerFolds(), "", v, ranks)

    @Test
    fun listLayoutIsTodaysTreeAndOmitsNewTabRowsWhileNarrowing() {
        val r = rows(DrawerView())
        assertEquals(listOf("NeedsHeader", "Needs", "Space", "Tab", "Tab", "Tab", "NewTab", "Space", "Tab", "Tab", "Tab", "NewTab", "NewWorkspace"), r.map { it::class.simpleName })
        val narrow = rows(DrawerView(show = DrawerShow.NeedsYou))
        assertEquals(listOf("NeedsHeader", "Needs", "Space", "Tab", "NewWorkspace"), narrow.map { it::class.simpleName })
    }

    @Test
    fun compactIsFlatWithoutWorkspaceHeadersAndKeepsHerdrOrderByDefault() {
        val r = rows(DrawerView(layout = DrawerLayout.Compact))
        assertTrue(r.none { it is DrawerRow.Space })
        val tabs = r.filterIsInstance<DrawerRow.Tab>()
        assertTrue(tabs.all { it.flat && it.dense })
        assertEquals(listOf("build", "shell", "review", "ui", "old", "split"), tabs.map { it.tab.title })
    }

    @Test
    fun activityOrderInTheListGroupsByStatusWithRecencyInsideEachGroup() {
        val ranks = lastActivityOrder(mixed.hosts.activityKeys(DrawerView())).ranks()
        val r = rows(DrawerView(order = DrawerOrder.LastActivity), ranks)
        val sections = r.filterIsInstance<DrawerRow.Section>().map { it.kind to it.count }
        assertEquals(listOf(InboxKind.Attention to 1, InboxKind.Working to 2, InboxKind.Idle to 3), sections)
        val flat = r.filterIsInstance<DrawerRow.Tab>()
        assertEquals(listOf("ui", "build", "split", "review", "old", "shell"), flat.map { it.tab.title })
        assertTrue(flat.all { it.flat })
        assertTrue(r.none { it is DrawerRow.Space })
        assertTrue(r.none { it is DrawerRow.NeedsHeader })
        // Idle and Working can be collapsed by hand.
        val folded = drawerRows(mixed, emptyList(), null, DrawerFolds(inboxCollapsed = setOf("a:Idle")), "", DrawerView(order = DrawerOrder.LastActivity), ranks)
        assertEquals(listOf("ui", "build", "split"), folded.filterIsInstance<DrawerRow.Tab>().map { it.tab.title })
    }

    @Test
    fun cardsPairTabsAndRailsKeepOneRowPerWorkspace() {
        val cards = rows(DrawerView(layout = DrawerLayout.Cards))
        assertEquals(listOf(2, 1, 2, 1), cards.filterIsInstance<DrawerRow.Cards>().map { it.entries.size })
        assertTrue(cards.filterIsInstance<DrawerRow.Cards>().none { it.workspace })
        val rails = rows(DrawerView(layout = DrawerLayout.Rails)).filterIsInstance<DrawerRow.Rail>()
        assertEquals(listOf(3, 3), rails.map { it.entries.size })
        assertTrue(rails.all { it.newTab })
        assertTrue(rows(DrawerView(layout = DrawerLayout.Rails, hideShells = true)).filterIsInstance<DrawerRow.Rail>().none { it.newTab })
        val flatCards = rows(DrawerView(layout = DrawerLayout.Cards, order = DrawerOrder.LastActivity)).filterIsInstance<DrawerRow.Cards>()
        assertTrue(flatCards.all { it.workspace })
    }

    @Test
    fun aViewThatLeavesNothingSaysSoAndOneHostHasNoHostHeader() {
        val none = model(lab to view("api" to listOf(T("a", listOf(idle), 1))))
        val r = rows(DrawerView(show = DrawerShow.NeedsYou), m = none)
        assertEquals(listOf("NoMatch", "NewWorkspace"), r.map { it::class.simpleName })
        assertTrue(rows(DrawerView(layout = DrawerLayout.Cards), m = none).none { it is DrawerRow.Host })
        val two = model(lab to view("api" to listOf(T("a", listOf(idle), 1))), other to view("w" to listOf(T("b", listOf(work), 2))))
        assertEquals(2, rows(DrawerView(layout = DrawerLayout.Compact), m = two).count { it is DrawerRow.Host })
    }

    @Test
    fun aHostWithOneWorkspaceNamesNoWorkspaceInFlatRows() {
        val one = model(lab to view("api" to listOf(T("a", listOf(idle), 1), T("b", listOf(work), 2))))
        assertTrue(rows(DrawerView(layout = DrawerLayout.Compact), m = one).filterIsInstance<DrawerRow.Tab>().none { it.flat })
        assertTrue(rows(DrawerView(layout = DrawerLayout.Cards, order = DrawerOrder.LastActivity), m = one).filterIsInstance<DrawerRow.Cards>().none { it.workspace })
    }

    @Test
    fun theNeedsYouSectionIgnoresTheView() {
        val v = DrawerView(show = DrawerShow.Ready, hideIdleDone = true)
        assertEquals(listOf("NeedsHeader", "Needs"), rows(v).take(2).map { it::class.simpleName })
    }

    @Test
    fun theCurrentTabIsMarkedInEveryLayout() {
        val here = Here("a", "w1-t0-p0")
        for (layout in DrawerLayout.entries) {
            val r = drawerRows(mixed, emptyList(), here, DrawerFolds(), "", DrawerView(layout = layout), emptyMap())
            val marked = r.flatMap { row ->
                when (row) {
                    is DrawerRow.Tab -> listOfNotNull(row.tab.title.takeIf { row.current })
                    is DrawerRow.Cards -> row.entries.filter { here.holds(it.host, it.tab) }.map { it.tab.title }
                    is DrawerRow.Rail -> row.entries.filter { here.holds(it.host, it.tab) }.map { it.tab.title }
                    else -> emptyList()
                }
            }
            assertEquals("$layout", listOf("ui"), marked)
        }
    }

    @Test
    fun theLabelNamesWhatIsNotDefault() {
        assertEquals(listOf(DrawerLayout.Cards, DrawerOrder.LastActivity, DrawerShow.Working), DrawerView(DrawerLayout.Cards, DrawerOrder.LastActivity, DrawerShow.Working).labelParts())
        assertEquals(listOf(DrawerLayout.List), DrawerView(hideShells = true).labelParts())
        assertTrue(DrawerView().isDefault)
        assertFalse(DrawerView(hideShells = true).isDefault)
    }

    @Test
    fun settingsRoundTripTheView() {
        val v = DrawerView(DrawerLayout.Rails, DrawerOrder.LastActivity, DrawerShow.Ready, hideShells = true, hideIdleDone = true)
        assertEquals(v, Settings().withView(v).drawerView())
        assertEquals(DrawerView(), Settings().withView(v).withView(DrawerView()).drawerView())
    }

    @Test
    fun prefixIsTheLastPathPartAndShort() {
        fun space(label: String) = PlaceSpace("s", label, 1, null, PlaceStatus.Idle, emptyList(), false)
        assertEquals("herdline", workspacePrefix(space("/home/u/herdline")))
        assertEquals("a-very-long…", workspacePrefix(space("a-very-long-workspace-name")))
    }

    // Map geometry.
    private fun leaf(p: String) = Layout.Leaf(p)

    @Test
    fun mapFollowsTheSplitTree() {
        val tree = Layout.Split(true, 0.25, leaf("a"), Layout.Split(false, 0.5, leaf("b"), leaf("c")))
        val cells = miniMap(tree, listOf("a", "b", "c")).associateBy { it.pane }
        assertEquals(MapCell("a", 0f, 0f, 0.25f, 1f), cells["a"])
        assertEquals(MapCell("b", 0.25f, 0f, 0.75f, 0.5f), cells["b"])
        assertEquals(MapCell("c", 0.25f, 0.5f, 0.75f, 0.5f), cells["c"])
    }

    @Test
    fun mapClampsExtremeRatios() {
        val cells = miniMap(Layout.Split(true, 0.0, leaf("a"), leaf("b")), listOf("a", "b"))
        assertEquals(0.2f, cells[0].w, 1e-6f)
    }

    @Test
    fun aTreeThatDoesNotNameThePanesFallsBackToABalancedMap() {
        assertEquals(listOf("a", "b"), miniMap(null, listOf("a", "b")).map { it.pane })
        assertEquals(2, miniMap(null, listOf("a", "b")).distinctBy { it.x }.size)
        assertEquals(listOf("a", "b", "c", "d"), miniMap(Layout.Split(true, 0.5, leaf("a"), leaf("x")), listOf("a", "b", "c", "d")).map { it.pane })
        val grid = miniMap(null, listOf("a", "b", "c", "d"))
        assertEquals(4, grid.size)
        assertEquals(1.0f, grid.sumOf { (it.w * it.h).toDouble() }.toFloat(), 1e-5f)
        assertEquals(emptyList<MapCell>(), miniMap(null, emptyList()))
    }

    private val two = model(
        lab to view("api" to listOf(T("a", listOf(idle), 1), T("sh", listOf(null)))),
        other to view("w" to listOf(T("b", listOf(work), 2), T("c", listOf(idle), 3), T("sh2", listOf(null)))),
    )

    @Test
    fun eachHostWearsItsOwnViewOrTheDefault() {
        val cards = DrawerView(layout = DrawerLayout.Cards)
        val r = drawerRows(two, emptyList(), null, DrawerFolds(), "", DrawerView(), emptyMap(), own = mapOf("b" to cards))
        assertEquals(mapOf("a" to null, "b" to cards), r.filterIsInstance<DrawerRow.Host>().associate { it.host.nodeId to it.own })
        assertEquals(setOf("a"), r.filterIsInstance<DrawerRow.Tab>().map { it.host.nodeId }.toSet())
        assertEquals(setOf("b"), r.filterIsInstance<DrawerRow.Cards>().flatMap { c -> c.entries.map { it.host.nodeId } }.toSet())
    }

    @Test
    fun aHostsOwnFilterLeavesTheOtherHostsAndThePillAlone() {
        val own = mapOf("b" to DrawerView(hideShells = true))
        val r = drawerRows(two, emptyList(), null, DrawerFolds(), "", DrawerView(), emptyMap(), own)
        assertEquals(listOf("a", "sh", "b", "c"), r.filterIsInstance<DrawerRow.Tab>().map { it.tab.title })
        // The pill counts what the default view hides on the hosts that wear it; a host's sheet counts its own.
        assertEquals(1, two.hiddenTabs(DrawerView(hideShells = true), mapOf("b" to DrawerView())))
        assertEquals(1, two.hosts.first { it.nodeId == "b" }.hiddenTabs(own.getValue("b")))
        assertEquals(listOf("b:w0-t0", "b:w0-t1"), two.hosts.filter { it.nodeId == "b" }.activityKeys(DrawerView(), own).map { it.key })
    }

    @Test
    fun aLoneHostHasNoHeaderSoTheDefaultViewIsItsView() {
        val one = model(lab to view("api" to listOf(T("a", listOf(idle), 1))))
        val r = drawerRows(one, emptyList(), null, DrawerFolds(), "", DrawerView(), emptyMap(), own = mapOf("a" to DrawerView(layout = DrawerLayout.Cards)))
        assertTrue(r.none { it is DrawerRow.Cards })
        assertEquals(1, r.count { it is DrawerRow.Tab })
    }

    @Test
    fun aHostFollowsTheDefaultUntilItGetsItsOwnView() {
        val default = DrawerView(layout = DrawerLayout.Compact)
        val s = Settings().withView(default)
        assertEquals(default, s.viewFor("a"))
        val rails = DrawerView(layout = DrawerLayout.Rails)
        assertEquals(rails, s.withHostView("a", rails).viewFor("a"))
        assertEquals(default, s.withHostView("a", rails).viewFor("b"))
        assertEquals(default, s.withHostView("a", rails).withHostView("a", null).viewFor("a"))
    }

    private val inbox = DrawerView(layout = DrawerLayout.Inbox)

    private fun inboxModel(settled: Int, archived: Int = 0): PlacesModel {
        val tabs = listOf(T("ask", listOf(ask), 100), T("busy", listOf(work), 90)) +
            (1..settled).map { T("s$it", listOf(done), it.toLong()) }
        val v = view("api" to tabs).copy(
            archived = (1..archived).map { ArchivedSession("x$it", "w0", "api", "old$it", 1, it.toLong()) },
        )
        return model(lab to v)
    }

    private fun inboxRows(m: PlacesModel, folds: DrawerFolds = DrawerFolds(), pins: Map<String, List<String>> = emptyMap(), query: String = "") =
        drawerRows(m, emptyList(), null, folds, query, inbox, pins = pins)

    private fun DrawerRow.name() = when (this) {
        is DrawerRow.Section -> kind.name
        is DrawerRow.Tab -> tab.title
        is DrawerRow.ShowMore -> "more$count"
        is DrawerRow.ArchivedTab -> item.title
        else -> "?"
    }

    @Test
    fun inboxOrdersAttentionWorkingRecentArchivedWithWorkingOpen() {
        val m = inboxModel(settled = 12, archived = 2)
        val rows = inboxRows(m)
        val names = rows.filter { it !is DrawerRow.NewWorkspace && it !is DrawerRow.NewTab }.map { it.name() }
        assertEquals(
            listOf("Attention", "ask", "Working", "busy", "Recent") + (12 downTo 3).map { "s$it" } + listOf("more2", "Archived"),
            names,
        )
        assertFalse((rows.first { it is DrawerRow.Section && it.kind == InboxKind.Working } as DrawerRow.Section).collapsed)
        assertTrue((rows.first { it is DrawerRow.Section && it.kind == InboxKind.Archived } as DrawerRow.Section).collapsed)
    }

    @Test
    fun inboxSectionsExpandAndCollapseByHand() {
        val m = inboxModel(settled = 12, archived = 2)
        val host = m.hosts[0]
        val folds = DrawerFolds(
            inboxExpanded = setOf(DrawerFolds().inboxKey(host, InboxKind.Recent), DrawerFolds().inboxKey(host, InboxKind.Archived)),
            inboxCollapsed = setOf(DrawerFolds().inboxKey(host, InboxKind.Working)),
        )
        val names = inboxRows(m, folds).filter { it !is DrawerRow.NewWorkspace && it !is DrawerRow.NewTab }.map { it.name() }
        assertEquals(12, names.count { it.startsWith("s") })
        assertFalse(names.any { it.startsWith("more") })
        assertFalse("busy" in names)
        assertEquals(listOf("Archived", "old2", "old1"), names.takeLast(3))
    }

    @Test
    fun inboxRecentListsPinsFirstAndPinnedAttentionStaysInAttention() {
        val m = inboxModel(settled = 12)
        val pinnedSettled = m.hosts[0].spaces[0].tabs.first { it.title == "s1" }
        val pinnedAsk = m.hosts[0].spaces[0].tabs.first { it.title == "ask" }
        val names = inboxRows(m, pins = mapOf("a" to listOf(pinnedSettled.key, pinnedAsk.key))).map { it.name() }
        assertEquals(listOf("Attention", "ask"), names.take(2))
        assertEquals(listOf("Recent", "s1", "s12"), names.slice(names.indexOf("Recent")..names.indexOf("Recent") + 2))
        assertTrue("more1" in names)
    }

    @Test
    fun globalInboxAcrossMultipleHostsUnifiesSectionsAndTagsHost() {
        val m = model(
            lab to view("api" to listOf(T("a-ask", listOf(ask), 10), T("a-idle", listOf(idle), 5))),
            other to view("web" to listOf(T("b-work", listOf(work), 20), T("b-idle", listOf(done), 15))),
        )
        val rows = inboxRows(m)
        assertEquals(listOf(InboxKind.Attention, InboxKind.Working, InboxKind.Recent), rows.filterIsInstance<DrawerRow.Section>().map { it.kind })
        val tabs = rows.filterIsInstance<DrawerRow.Tab>()
        assertEquals(listOf("a-ask", "b-work", "b-idle", "a-idle"), tabs.map { it.tab.title })
        assertTrue(tabs.all { it.showHost })
    }

    @Test
    fun inboxKeepsDefaultHostsTogetherAndCreatesTabsInTheActiveWorkspace() {
        val custom = other.copy(id = "c", name = "custom")
        val m = model(
            custom to view("custom" to listOf(T("custom-tab", listOf(work)))),
            lab to view("api" to listOf(T("build", listOf(work)))),
            other to view("web" to listOf(T("docs", listOf(idle))), "dev" to listOf(T("test", listOf(work)))),
        )
        val rows = drawerRows(m, emptyList(), Here(other.id, "w1-t0-p0"), DrawerFolds(), "", inbox,
            own = mapOf(custom.id to DrawerView(layout = DrawerLayout.Compact)))
        val feed = rows.takeWhile { it !is DrawerRow.Host }
        assertEquals(listOf(InboxKind.Working, InboxKind.Recent), feed.filterIsInstance<DrawerRow.Section>().map { it.kind })
        assertEquals(setOf(lab.id, other.id), feed.filterIsInstance<DrawerRow.Tab>().map { it.host.nodeId }.toSet())
        val create = feed.filterIsInstance<DrawerRow.NewTab>().single()
        assertEquals(other.id to "dev", create.host.nodeId to create.space.label)
        assertEquals(custom.id, rows.filterIsInstance<DrawerRow.Host>().single().host.nodeId)
        assertEquals(listOf("custom-tab"), rows.drop(feed.size).filterIsInstance<DrawerRow.Tab>().map { it.tab.title })
    }

    @Test
    fun onlyExplicitErrorsReachInboxAttentionWhenStatusIsUnrecognised() {
        val parsed = ShellView.parse(
            """{
                "workspaces":[{"id":"w","label":"api","active_tab":"t"}],
                "tabs":[{"id":"t","workspace":"w","label":"build"}],
                "panes":[{"id":"p","workspace":"w","tab":"t"},{"id":"q","workspace":"w","tab":"t"}],
                "agents":[{"pane":"p","workspace":"w","tab":"t","status":"error"},
                          {"pane":"q","workspace":"w","tab":"t","status":"future"}]
            }""",
        )
        val rows = inboxRows(model(lab to parsed))
        assertEquals(InboxKind.Attention, rows.filterIsInstance<DrawerRow.Section>().single().kind)
        val tab = rows.filterIsInstance<DrawerRow.Tab>().single().tab
        assertEquals(PlaceStatus.Error, tab.status)
        assertEquals(listOf(PlaceStatus.Error, PlaceStatus.Idle), tab.panes.map { it.status })
    }
    @Test
    fun archivedTrailsEveryLayoutAndIsSearchable() {
        val m = inboxModel(settled = 1, archived = 1)
        val rows = drawerRows(m, emptyList(), null, DrawerFolds(), "", DrawerView())
        assertTrue(rows.any { it is DrawerRow.Section && it.kind == InboxKind.Archived && it.count == 1 })
        assertEquals(listOf("old1"), inboxRows(m, query = "old").filterIsInstance<DrawerRow.ArchivedTab>().map { it.item.title })
    }

    @Test
    fun withoutArchivedThereIsNoArchivedSection() {
        val rows = inboxRows(inboxModel(settled = 1))
        assertFalse(rows.any { it is DrawerRow.Section && it.kind == InboxKind.Archived })
    }
}
