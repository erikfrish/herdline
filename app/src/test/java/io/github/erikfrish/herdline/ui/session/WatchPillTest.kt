package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.Agent
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.Pane
import io.github.erikfrish.herdline.core.ReasonCode
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Tab
import io.github.erikfrish.herdline.core.Workspace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchPillTest {
    private fun view(status: AgentStatus) = ShellView(
        revision = 1,
        boot = "boot",
        focusedWorkspace = "w",
        focusedTab = "a",
        focusedPane = "p1",
        updateAvailable = null,
        workspaces = listOf(Workspace("w", 1, "Project", null, null, null, null, false, "a", true, status)),
        tabs = listOf(
            Tab("a", "w", 1, "Alpha", false, true, status),
            Tab("b", "w", 2, "Beta", false, false, AgentStatus.Idle),
        ),
        panes = listOf(
            Pane("p1", "w", "a", null, null, true),
            Pane("p2", "w", "b", null, null, false),
        ),
        agents = listOf(Agent("p1", "w", "a", "agent", "omp", null, status, true)),
    )

    @Test fun hidesWhenViewingWatchedTab() {
        assertNull(watchedTabState(view(AgentStatus.Done), "a", "a"))
    }

    @Test fun hidesWhenTabVanishes() {
        assertNull(watchedTabState(view(AgentStatus.Done), "missing", "b"))
        assertNull(watchedTabState(null, "a", "b"))
        assertNull(watchedTabState(view(AgentStatus.Done), null, "b"))
    }

    @Test fun splitTabReportsThePaneThatNeedsAttention() {
        val snapshot = view(AgentStatus.Working)
        val split = snapshot.copy(
            panes = snapshot.panes + Pane("p3", "w", "a", null, null, false),
            agents = snapshot.agents + Agent("p3", "w", "a", null, "claude", null, AgentStatus.Blocked, false),
        )
        assertEquals(WatchedTab("a", "p3", "Alpha", AgentStatus.Blocked, "claude"), watchedTabState(split, "a", "b"))
    }

    @Test fun unknownIsNotAnErrorUnlessTheTerminalWasLost() {
        val snapshot = view(AgentStatus.Unknown)
        val lost = snapshot.copy(panes = listOf(snapshot.panes.first().copy(unsupported = ReasonCode.TERMINAL_LOST)))
        assertEquals(false, watchedTabState(snapshot, "a", "b")?.failed)
        assertEquals(true, watchedTabState(lost, "a", "b")?.failed)
    }

    @Test fun silentWhileTheOtherTabWorksThenSaysHowItEnded() {
        assertNull(watchedTabState(view(AgentStatus.Working), "a", "b"))
        listOf(AgentStatus.Blocked, AgentStatus.Done, AgentStatus.Idle).forEach { status ->
            val watched = watchedTabState(view(status), "a", "b")
            assertEquals("a", watched?.tabId)
            assertEquals("p1", watched?.paneId)
            assertEquals(status, watched?.status)
        }
    }
}
