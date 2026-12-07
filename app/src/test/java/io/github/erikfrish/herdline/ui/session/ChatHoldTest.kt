package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.Pane
import io.github.erikfrish.herdline.core.ReasonCode
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Tab
import io.github.erikfrish.herdline.core.Workspace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** QA 0.6.190: a SIGSTOPped omp sent the user from its Chat to another tab's "Terminal ended". */
class ChatHoldTest {
    // t40 runs the omp read in Chat; t5's program ended and Herdr's desktop focuses it.
    private val view = ShellView(
        revision = 1, boot = "b", focusedWorkspace = "w1", focusedTab = "t5", focusedPane = "p5", updateAvailable = null,
        workspaces = listOf(Workspace("w1", 1, "work", "main", null, null, null, false, "t5", true, AgentStatus.Idle)),
        tabs = listOf(
            Tab("t5", "w1", 1, "", false, true, AgentStatus.Idle),
            Tab("t40", "w1", 2, "pitab", false, false, AgentStatus.Idle),
        ),
        panes = listOf(Pane("p5", "w1", "t5", null, "/work", true), Pane("p40", "w1", "t40", null, "/work", false)),
        agents = emptyList(),
    )

    @Test fun aChatWhoseAgentStopsAnsweringStaysOnItsPane() {
        // The agent left the foreground: Chat would not open now, but the user was reading it there.
        val held = nextChatHeld(null, "p40", chatShown = true, ready = true)
        assertEquals("p40", held)
        assertTrue(chatHeld(held, "p40", view, chatWanted = false))
        // Held, it is still Chat on screen: the hold carries on.
        assertEquals("p40", nextChatHeld(held, "p40", chatShown = true, ready = true))
        // A reconnect in between keeps it.
        assertEquals("p40", nextChatHeld(held, null, chatShown = false, ready = false))
    }

    @Test fun theHoldEndsWithThePaneOrAnotherPaneRead() {
        assertFalse(chatHeld("p40", "p40", view.copy(panes = view.panes.filter { it.id != "p40" }), chatWanted = false))
        assertNull(nextChatHeld("p40", "p5", chatShown = false, ready = true))
        assertFalse(chatHeld("p40", "p5", view, chatWanted = false))
        // Never held without having been read in Chat first.
        assertFalse(chatHeld(null, "p40", view, chatWanted = false))
    }

    @Test fun anEndedNativeOmpLeavesChatForItsRestartCard() {
        // Device 0.6.200: the native omp's host was ended; Chat held its pane as an empty "Message …" box.
        val ended = view.copy(panes = view.panes.map { if (it.id == "p40") it.copy(unsupported = ReasonCode.NATIVE_ENDED) else it })
        assertFalse(chatHeld("p40", "p40", ended, chatWanted = false))
    }
}
