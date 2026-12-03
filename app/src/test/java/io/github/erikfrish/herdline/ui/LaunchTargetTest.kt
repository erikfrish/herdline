package io.github.erikfrish.herdline.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Where a launching intent's extras lead: the mapping a notification tap relies on. */
class LaunchTargetTest {
    @Test
    fun aPaneNotificationOpensItsSessionAndPaneInChat() {
        assertEquals(LaunchTarget.Session("n1", "p3", chat = true), launchTarget("n1", "p3", chat = true, agents = false))
    }

    @Test
    fun aNodeWithoutAPaneOpensTheSessionAloneEvenIfChatWasAsked() {
        assertEquals(LaunchTarget.Session("n1", null, chat = false), launchTarget("n1", null, chat = true, agents = false))
    }

    @Test
    fun aSummaryOpensTheAgentsListAndANodeWinsOverIt() {
        assertEquals(LaunchTarget.Agents, launchTarget(null, null, chat = false, agents = true))
        assertEquals(LaunchTarget.Session("n1", null, chat = false), launchTarget("n1", null, chat = false, agents = true))
    }

    @Test
    fun aPlainLaunchKeepsWhateverWasOpen() {
        assertNull(launchTarget(null, null, chat = false, agents = false))
    }
}
