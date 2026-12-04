package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.Agent
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.Pane
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Tab
import io.github.erikfrish.herdline.core.Workspace
import io.github.erikfrish.herdline.data.SessionPlace
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTargetTest {
    private fun pane(id: String, tab: String, focused: Boolean = false) = Pane(id, "w1", tab, null, null, focused)

    private fun view(panes: List<Pane>, agents: List<Agent> = emptyList(), boot: String = "b1") = ShellView(
        revision = 1,
        boot = boot,
        focusedWorkspace = "w1",
        focusedTab = panes.firstOrNull { it.focused }?.tab,
        focusedPane = panes.firstOrNull { it.focused }?.id,
        updateAvailable = null,
        workspaces = listOf(Workspace("w1", 1, "ws", null, null, null, null, false, "t2", true, AgentStatus.Idle)),
        tabs = panes.map { it.tab }.distinct().mapIndexed { i, t -> Tab(t, "w1", i + 1, t, false, false, AgentStatus.Idle) },
        panes = panes,
        agents = agents,
    )

    private fun omp(pane: String, tab: String) = Agent(pane, "w1", tab, null, "omp", null, AgentStatus.Idle, false)

    @Test
    fun desktopMovesNeverMoveTheTarget() {
        val read = ReadingTarget("p1", "b1")
        assertEquals(read, readingFor(read, "b1", opened = null, desktop = "p2"))
        assertEquals(read, readingFor(read, "b1", opened = "p3", desktop = "p2"))
    }

    @Test
    fun aNewDaemonRunAdoptsAgainOpenedFirst() {
        val read = ReadingTarget("p1", "b1")
        assertEquals(ReadingTarget("p2", "b2"), readingFor(read, "b2", opened = null, desktop = "p2"))
        assertEquals(ReadingTarget("p3", "b2"), readingFor(null, "b2", opened = "p3", desktop = "p2"))
        assertEquals(read, readingFor(read, null, opened = "p3", desktop = "p2"))
        assertNull(readingFor(null, "b1", opened = null, desktop = null))
    }

    @Test
    fun retryKeepsTheExactPaneRatherThanTheNewLinksDesktopFocus() {
        val saved = SessionPlace("core-id-42+host:1:2-7", "t2", "p3")
        val first = view(listOf(pane("p1", "t1", true), pane("p2", "t2"), pane("p3", "t2")), boot = "core-id-42+host:1:2-8")
        assertNull(sessionEntry(null, saved))
        val resumed = requireNotNull(sessionEntry(first, saved))
        assertEquals("p3", resumed.id)
        assertEquals("t2", first.spokenTab(resumed.tab, "host")?.title)
        assertEquals("p2", sessionEntry(first, saved, opened = "p2")?.id)
        assertFalse(sessionEntryReady(first, resumed, chat = false, chatPending = true, frameFocus = "p1"))
        assertTrue(sessionEntryReady(first, resumed, chat = true, chatPending = false, frameFocus = "p1"))
        // A focus acknowledgement alone cannot expose Terminal while its frame is still for tab 1.
        val focused = first.copy(focusedPane = "p3", focusedTab = "t2")
        assertFalse(sessionEntryReady(focused, resumed, chat = false, chatPending = false, frameFocus = "p1"))
        assertTrue(sessionEntryReady(focused, resumed, chat = false, chatPending = false, frameFocus = "p3"))
    }

    @Test
    fun aRestartedCoreServerReturnsToTheSavedTabWhileThatTabStillHoldsThePane() {
        // The server's pid and run are new; the holder kept the terminals and their tab labels.
        val saved = SessionPlace("core-c1-42+boot:1:2-7", "t2", "p3")
        val restarted = view(listOf(pane("p1", "t1", true), pane("p2", "t2"), pane("p3", "t2")), boot = "core-c1-77+boot:1:9-1")
        assertEquals("p3", sessionEntry(restarted, saved)?.id)
        // The pane left that tab, or another core answers: the desktop's focus, as for any new run.
        val moved = restarted.copy(panes = listOf(pane("p1", "t1", true), pane("p3", "t3")), tabs = restarted.tabs + Tab("t3", "w1", 3, "t3", false, false, AgentStatus.Idle))
        assertEquals("p1", sessionEntry(moved, saved)?.id)
        assertEquals("p1", sessionEntry(restarted.copy(boot = "core-c2-77-1"), saved)?.id)
    }

    @Test
    fun reopenDoesNotSelectTerminalBeforeTheSavedChatIsValidated() {
        val saved = SessionPlace("b1", "t2", "p2")
        assertNull(sessionEntry(null, saved))
        assertNull(sessionHeaderMode(ready = false, chat = false, retained = null))
        assertEquals(true, sessionHeaderMode(ready = false, chat = false, retained = true))
        assertEquals(true, sessionHeaderMode(ready = true, chat = true, retained = null))
        assertEquals(false, sessionHeaderMode(ready = true, chat = false, retained = null))
    }

    @Test
    fun aMissingOrReusedPaneFallsBackOnlyWithAnAuthoritativeView() {
        val saved = SessionPlace("b1", "t2", "p2")
        val first = view(listOf(pane("p1", "t1", true), pane("p2", "t2")))
        assertNull(sessionEntry(null, saved, opened = "p2"))
        assertNull(sessionEntry(first.copy(boot = ""), saved))
        assertEquals("p1", sessionEntry(first.copy(boot = "b2"), saved)?.id)
        val gone = first.copy(panes = first.panes.take(1), tabs = first.tabs.take(1))
        assertEquals("p1", sessionEntry(gone, saved, opened = "p2")?.id)
        assertNull(sessionEntry(gone.copy(panes = emptyList(), tabs = emptyList()), saved))
    }

    @Test
    fun acknowledgedRestoreWithoutAMatchingFrameExpiresWithoutRefocusing() = runBlocking {
        val landed = MutableStateFlow(false)
        var requests = 0
        val focus = suspend { requests++; true }
        assertFalse(restoreTerminal(50, focus, landed))
        assertEquals(1, requests)
        landed.value = true
        assertTrue(restoreTerminal(1_000, { true }, landed))
    }

    @Test
    fun aClosedPaneKeepsTheTargetAndSaysSo() {
        val read = ReadingTarget("gone", "b1")
        val shown = view(listOf(pane("p2", "t1", focused = true)))
        assertEquals(read, readingFor(read, shown.boot, opened = null, desktop = "p2"))
        assertTrue(readingClosed(read, shown))
        assertFalse(readingClosed(ReadingTarget("p2", "b1"), shown))
        // Another run's view says nothing about this run's pane.
        assertFalse(readingClosed(read, shown.copy(boot = "b2")))
    }

    @Test
    fun aTabChoiceReadsLastReadThenFocusedThenOmpThenFirst() {
        val shown = view(
            listOf(pane("a", "t1"), pane("b", "t1"), pane("c", "t1", focused = true), pane("d", "t2"), pane("e", "t2"), pane("f", "t3")),
            agents = listOf(omp("e", "t2")),
        )
        assertEquals("b", paneForTab(shown, "t1", mapOf("t1" to "b")))
        // A last-read pane that closed falls through to the next rule.
        assertEquals("c", paneForTab(shown, "t1", mapOf("t1" to "gone")))
        assertEquals("e", paneForTab(shown, "t2", emptyMap()))
        assertEquals("f", paneForTab(shown, "t3", emptyMap()))
        assertNull(paneForTab(shown, "t9", emptyMap()))
        assertEquals("e", paneForWorkspace(shown, "w1", emptyMap()))
    }

    @Test
    fun theDesktopIsNamedOnlyWhenElsewhere() {
        assertEquals("p2", desktopElsewhere("p1", "p2"))
        assertNull(desktopElsewhere("p1", "p1"))
        assertNull(desktopElsewhere(null, "p2"))
        assertNull(desktopElsewhere("p1", null))
    }


    // SN-1, the m126 fixture: t5 and t6 both "l6-read" in "lab", t4 differing only in case, u1 "l6-read" in "other".
    private fun sameNames(): ShellView {
        val labels = listOf("a", "b", "c", "L6-read", "l6-read", "l6-read")
        val tabs = labels.mapIndexed { i, l -> Tab("t${i + 1}", "w1", i + 1, l, false, false, AgentStatus.Idle) } +
            Tab("u1", "w2", 1, "l6-read", false, false, AgentStatus.Idle)
        return ShellView(
            revision = 1,
            boot = "b1",
            focusedWorkspace = "w1",
            focusedTab = "t5",
            focusedPane = "p5",
            updateAvailable = null,
            workspaces = listOf(
                Workspace("w1", 1, "lab", null, null, null, null, false, "t5", true, AgentStatus.Idle),
                Workspace("w2", 2, "other", null, null, null, null, false, "u1", false, AgentStatus.Idle),
            ),
            tabs = tabs,
            panes = tabs.map { Pane("p-" + it.id, it.workspace, it.id, null, null, it.id == "t5") },
            agents = emptyList(),
        )
    }

    private fun ShellView.spoken(read: String, desktop: String): DesktopSpoken {
        val readTab = spokenTab(read, "node")!!
        val desktopTab = spokenTab(desktop, "node")!!
        val sameWorkspace = tabs.first { it.id == read }.workspace == tabs.first { it.id == desktop }.workspace
        return desktopSpoken(readTab, desktopTab, sameWorkspace)
    }

    @Test
    fun aDesktopTabNamedAsTheOneReadHereIsSaidByItsPlaceInTheWorkspace() {
        // Acceptance 1: reading t6, the desktop on t5 is "l6-read, tab 5 of 6", not "l6-read" again.
        assertEquals(DesktopSpoken.Numbered("l6-read", 5, 6), sameNames().spoken("t6", "t5"))
    }

    @Test
    fun aDesktopOnAnotherPaneOfTheTabReadHereIsSaidAsThisTab() {
        assertEquals(DesktopSpoken.SameTab, sameNames().spoken("t6", "t6"))
    }

    @Test
    fun aDesktopTabNamedAsTheOneReadHereInAnotherWorkspaceIsSaidByThatWorkspace() {
        assertEquals(DesktopSpoken.InWorkspace("l6-read", "other"), sameNames().spoken("t6", "u1"))
        // And back: reading u1, the desktop on t6 is in "lab".
        assertEquals(DesktopSpoken.InWorkspace("l6-read", "lab"), sameNames().spoken("u1", "t6"))
    }

    @Test
    fun aDesktopTabWithAnotherNameIsSaidByNameEvenWhenOnlyItsCaseDiffers() {
        assertEquals(DesktopSpoken.Named("c"), sameNames().spoken("t6", "t3"))
        // The displayed text differs, so it is no collision.
        assertEquals(DesktopSpoken.Named("L6-read"), sameNames().spoken("t6", "t4"))
    }

    @Test
    fun aWorkspaceWithNoReadableLabelIsSaidAsTheHeaderSaysIt() {
        val view = sameNames().let { v -> v.copy(workspaces = v.workspaces.map { if (it.id == "w2") it.copy(label = " ") else it }) }
        assertEquals(DesktopSpoken.InWorkspace("l6-read", "node"), view.spoken("t6", "u1"))
    }

    @Test
    fun aDesktopWorkspaceSaidAsTheOneReadHereIsSaidByItsPlace() {
        // SHOULD-1, acceptance 5: both workspaces "ws", reading t6, the desktop on u1 is "in workspace 2 of 2".
        val sameLabel = sameNames().let { v -> v.copy(workspaces = v.workspaces.map { it.copy(label = "ws") }) }
        assertEquals(DesktopSpoken.InWorkspaceNumbered("l6-read", 2, 2), sameLabel.spoken("t6", "u1"))
        assertEquals(DesktopSpoken.InWorkspaceNumbered("l6-read", 1, 2), sameLabel.spoken("u1", "t6"))
        // Both unreadable: both said as the node's title, so numbered too.
        val unreadable = sameNames().let { v -> v.copy(workspaces = v.workspaces.map { it.copy(label = " ") }) }
        assertEquals(DesktopSpoken.InWorkspaceNumbered("l6-read", 2, 2), unreadable.spoken("t6", "u1"))
        // The place is by Workspace.number, not list order.
        val reordered = sameLabel.let { v -> v.copy(workspaces = v.workspaces.reversed()) }
        assertEquals(DesktopSpoken.InWorkspaceNumbered("l6-read", 2, 2), reordered.spoken("t6", "u1"))
    }
}
