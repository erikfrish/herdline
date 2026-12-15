package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.Pane
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Tab
import io.github.erikfrish.herdline.core.Workspace
import io.github.erikfrish.herdline.core.paneTabTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Test

class SessionNavigatorTest {
    private class FakeLink(override var view: ShellView?, override var connected: Boolean = true) : SessionLink {
        val asked = mutableListOf<String>()
        override fun focusPane(pane: String) {
            asked += "pane:$pane"
        }
        override fun focusTab(tab: String) {
            asked += "tab:$tab"
        }
    }

    private fun pane(id: String, tab: String, focused: Boolean = false) = Pane(id, "w1", tab, null, null, focused)

    private fun view(panes: List<Pane>, tabs: List<String> = panes.map { it.tab }.distinct(), boot: String = "b1") = ShellView(
        revision = 1,
        boot = boot,
        focusedWorkspace = "w1",
        focusedTab = panes.firstOrNull { it.focused }?.tab,
        focusedPane = panes.firstOrNull { it.focused }?.id,
        updateAvailable = null,
        workspaces = listOf(Workspace("w1", 1, "ws", null, null, null, null, false, "t1", true, AgentStatus.Idle)),
        tabs = tabs.mapIndexed { i, t -> Tab(t, "w1", i + 1, t, false, false, AgentStatus.Idle) },
        panes = panes,
        agents = emptyList(),
    )

    private val shown = view(listOf(pane("p1", "t1", focused = true), pane("p2", "t2"), pane("p3", "t3")))

    private fun entered(link: FakeLink, kept: NavigatorKept = NavigatorKept()) =
        SessionNavigator(link, "n1", "s1", kept).also { assertTrue(it.enter(ReadingTarget("p1", "b1"), ready = true)) }

    private fun seen(nav: SessionNavigator, view: ShellView?, frameFocus: String?, reading: String?, chat: Boolean = true) = { timedOut: Boolean ->
        TerminalSeen("n1", "s1", live = true, view = view, frameFocus = frameFocus, reading = reading, chatShown = chat, choice = nav.choices, timedOut = timedOut)
    }

    @Test
    fun aPaneIsReadHereOnlyOnceTheScreenEnteredOnALiveLink() {
        val link = FakeLink(shown)
        val nav = SessionNavigator(link, "n1", "s1", NavigatorKept())
        nav.readHere("p2")
        assertNull(nav.chosenReading)
        assertTrue(nav.enter(ReadingTarget("p1", "b1"), ready = true))
        assertFalse(nav.enter(ReadingTarget("p3", "b1"), ready = true))
        link.connected = false
        nav.readHere("p2")
        assertEquals(ReadingTarget("p1", "b1"), nav.chosenReading)
        link.connected = true
        nav.readHere("p2")
        assertEquals(ReadingTarget("p2", "b1"), nav.chosenReading)
        assertEquals("p2", nav.lastRead["t2"])
        // A pane the live view does not have is no choice.
        nav.readHere("gone")
        assertEquals(ReadingTarget("p2", "b1"), nav.chosenReading)
    }

    @Test
    fun aTabWithNoPaneYetIsReadWhereHerdrLandsTheFocus() {
        // t4 is listed before any of its panes: the choice waits for Herdr's focus.
        val early = view(shown.panes, tabs = listOf("t1", "t2", "t3", "t4"))
        val link = FakeLink(early)
        val nav = entered(link)
        val landed = mutableListOf<Int>()
        nav.chooseTab("t4", ready = true, view = early, shownTab = "t1", land = { landed += it })
        assertEquals(listOf(1), landed)
        assertEquals(listOf("tab:t4"), link.asked)
        assertEquals("t4", nav.pendingTab)
        // A desktop still on another tab lands nothing.
        nav.onDesktopPane("p1", early)
        assertEquals("t4", nav.pendingTab)
        val later = view(shown.panes + pane("p4", "t4", focused = true), tabs = listOf("t1", "t2", "t3", "t4"))
        link.view = later
        nav.onDesktopPane("p4", later)
        assertNull(nav.pendingTab)
        assertEquals(ReadingTarget("p4", "b1"), nav.chosenReading)
    }

    @Test
    fun aTabWithAPaneReadOnThisPhoneOpensExactlyThatPane() {
        val twoPanes = view(listOf(pane("p1", "t1", focused = true), pane("p2", "t2"), pane("p5", "t2")))
        val link = FakeLink(twoPanes)
        val nav = entered(link)
        nav.readHere("p5")
        link.asked.clear()
        nav.chooseTab("t2", ready = true, view = twoPanes, shownTab = "t1", land = {})
        assertEquals(listOf("pane:p5"), link.asked)
        assertNull(nav.pendingTab)
        // Not ready: nothing is chosen or asked.
        link.asked.clear()
        nav.chooseTab("t1", ready = false, view = twoPanes, shownTab = "t2", land = {})
        assertEquals(emptyList<String>(), link.asked)
    }

    @Test
    fun aTabAskedOfALostLinkNeverHoldsTheNextLink() {
        val early = view(shown.panes, tabs = listOf("t1", "t2", "t3", "t4"))
        val kept = NavigatorKept()
        val lost = entered(FakeLink(early), kept)
        lost.readHere("p2")
        lost.chooseTab("t4", ready = true, view = early, shownTab = "t2", land = {})
        assertEquals("t4", lost.pendingTab)
        // Retry: a new link, the same screen. The pane read in each tab stays; the pending tab does not.
        val next = SessionNavigator(FakeLink(early), "n1", "s1", kept)
        assertNull(next.pendingTab)
        assertFalse(next.entered)
        assertEquals("p2", next.lastRead["t2"])
    }

    @Test
    fun aStepNamesTheNeighbourTabOnlyOnTheRunOnScreen() {
        val nav = entered(FakeLink(shown))
        assertEquals("t2", nav.stepTarget("b1", shown.tabsOf("w1"), "t1", 1))
        assertEquals("t3", nav.stepTarget("b1", shown.tabsOf("w1"), "t2", 1))
        assertEquals("t1", nav.stepTarget("b1", shown.tabsOf("w1"), "t2", -1))
        assertNull(nav.stepTarget("b1", shown.tabsOf("w1"), "t3", 1))
        assertNull(nav.stepTarget("b1", shown.tabsOf("w1"), "t1", -1))
        assertNull(nav.stepTarget("b0", shown.tabsOf("w1"), "t1", 1))
        assertNull(nav.stepTarget("b1", shown.tabsOf("w1"), "gone", 1))
    }

    @Test
    fun aCreatedTabIsReadOnceItsRunShowsItUnlessAnotherChoiceCameFirst() {
        val link = FakeLink(shown)
        val nav = entered(link)
        val created = Connection.CreatedTab("b1", "t9", "p9", "term")
        nav.created(created)
        assertNull(nav.landCreated(shown))
        assertEquals(created, nav.createdTab)
        val withIt = view(shown.panes + pane("p9", "t9"))
        assertEquals(created, nav.landCreated(withIt))
        assertNull(nav.createdTab)

        nav.created(created)
        nav.readHere("p2")
        assertNull(nav.landCreated(withIt))
        assertNull(nav.createdTab)

        nav.created(created)
        assertNull(nav.landCreated(view(withIt.panes, boot = "b2")))
        assertNull(nav.createdTab)
    }

    @Test
    fun keysAreHeldOnlyFromThePaneWhoseProgramIsStillStarting() = runBlocking {
        val nav = entered(FakeLink(shown))
        assertTrue(nav.takesKeys("p1"))
        val older = CompletableDeferred<Unit>()
        val olderStart = launch { nav.whileAgentStarts("p1") { older.await() } }
        yield()
        assertFalse(nav.takesKeys("p1"))
        val newer = CompletableDeferred<Unit>()
        val newerStart = launch { nav.whileAgentStarts("p9") { newer.await() } }
        yield()
        assertFalse(nav.takesKeys("p9"))
        assertTrue(nav.takesKeys("p1"))
        // An older start finishing never frees the newer one.
        older.complete(Unit)
        olderStart.join()
        assertFalse(nav.takesKeys("p9"))
        newer.complete(Unit)
        newerStart.join()
        assertTrue(nav.takesKeys("p9"))
    }

    @Test
    fun aStartCancelledPartwayReleasesTheHold() = runBlocking {
        val nav = entered(FakeLink(shown))
        val start = launch { nav.whileAgentStarts("p9") { awaitCancellation() } }
        yield()
        assertFalse(nav.takesKeys("p9"))
        start.cancelAndJoin()
        assertTrue(nav.takesKeys("p9"))
    }

    @Test
    fun terminalFromChatOnAnotherPaneFocusesItOnceAndShowsItWhenViewAndFrameLand() {
        val link = FakeLink(shown)
        val nav = entered(link)
        nav.readHere("p2")
        link.asked.clear()
        val shownTerminal = mutableListOf<Pair<String?, Boolean>>()
        nav.openTerminal("p2", chatMode = true, keyboard = true, view = shown, seen = seen(nav, shown, "p1", "p2")) { p, k -> shownTerminal += p to k }
        assertEquals(listOf("pane:p2"), link.asked)
        assertEquals("p2", nav.terminalOpening?.pane)
        // A repeat tap while it opens asks nothing more.
        nav.openTerminal("p2", chatMode = true, keyboard = true, view = shown, seen = seen(nav, shown, "p1", "p2")) { p, k -> shownTerminal += p to k }
        assertEquals(listOf("pane:p2"), link.asked)
        // The view moved but the frame still draws p1: Chat stays.
        val there = view(listOf(pane("p1", "t1"), pane("p2", "t2", focused = true), pane("p3", "t3")))
        nav.landTerminal(seen(nav, there, "p1", "p2")) { p, k -> shownTerminal += p to k }
        assertEquals(emptyList<Pair<String?, Boolean>>(), shownTerminal)
        nav.landTerminal(seen(nav, there, "p2", "p2")) { p, k -> shownTerminal += p to k }
        assertEquals(listOf<Pair<String?, Boolean>>("p2" to true), shownTerminal)
        assertNull(nav.terminalOpening)
    }

    @Test
    fun aPendingTerminalIsDroppedByALaterChoiceAndFailsOnceItsWaitRunsOut() {
        val link = FakeLink(shown)
        val nav = entered(link)
        nav.readHere("p2")
        val shownTerminal = mutableListOf<String?>()
        nav.openTerminal("p2", chatMode = true, keyboard = false, view = shown, seen = seen(nav, shown, "p1", "p2")) { p, _ -> shownTerminal += p }
        nav.chose()
        nav.landTerminal(seen(nav, shown, "p1", "p2")) { p, _ -> shownTerminal += p }
        assertNull(nav.terminalOpening)
        assertNull(nav.terminalFailed)

        nav.openTerminal("p2", chatMode = true, keyboard = false, view = shown, seen = seen(nav, shown, "p1", "p2")) { p, _ -> shownTerminal += p }
        nav.terminalLate = nav.terminalOpening
        nav.landTerminal(seen(nav, shown, "p1", "p2")) { p, _ -> shownTerminal += p }
        assertNull(nav.terminalOpening)
        assertEquals("p2", nav.terminalFailed)
        // The failure names the pane's tab as the header does.
        assertEquals(shown.paneTabTitle("p2"), nav.terminalTitle)
        assertEquals(emptyList<String?>(), shownTerminal)
    }

    @Test
    fun fromTerminalTheTerminalShowsAtOnceWithNoRequest() {
        val link = FakeLink(shown)
        val nav = entered(link)
        link.asked.clear()
        val shownTerminal = mutableListOf<String?>()
        nav.openTerminal(null, chatMode = true, keyboard = false, view = shown, seen = seen(nav, shown, "p1", "p1")) { p, _ -> shownTerminal += p }
        nav.openTerminal("p2", chatMode = false, keyboard = false, view = shown, seen = seen(nav, shown, "p1", "p2", chat = false)) { p, _ -> shownTerminal += p }
        assertEquals(listOf(null, "p2"), shownTerminal)
        assertEquals(emptyList<String>(), link.asked)
    }

    @Test
    fun aRestartedCoreForgetsEveryPaneChosenById() {
        val early = view(shown.panes, tabs = listOf("t1", "t2", "t3", "t4"))
        val nav = entered(FakeLink(early))
        nav.readHere("p2")
        nav.chooseTab("t4", ready = true, view = early, shownTab = "t2", land = {})
        nav.coreRestarted()
        assertNull(nav.chosenReading)
        assertFalse(nav.entered)
        assertNull(nav.pendingTab)
        assertTrue(nav.lastRead.isEmpty())
    }
}
