package io.github.erikfrish.herdline.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchConnectsTest {
    @Test
    fun aHostTheUserDisconnectedStaysDownWhileItIsShown() {
        // QA 0.6.198: Disconnect from a Hosts card reconnected at once: the shown host lost its link record and the
        // launch rule brought it back. Disconnected by the user, it is in `left` and stays down.
        assertFalse(launchConnects("lab", attached = false, left = setOf("lab")))
    }

    @Test
    fun aShownHostWithNoLinkTheUserDidNotLeaveComesUp() {
        assertTrue(launchConnects("lab", attached = false, left = setOf("other")))
        assertFalse(launchConnects("lab", attached = true, left = emptySet()))
    }
}
