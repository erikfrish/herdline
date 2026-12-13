package io.github.erikfrish.herdline.ui

import io.github.erikfrish.herdline.data.MemoryPrefs
import io.github.erikfrish.herdline.data.TargetStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchConnectsTest {
    @Test
    fun disconnectSurvivesRelaunchUntilReconnectOrRemovalOfThatHost() {
        val prefs = MemoryPrefs()
        fun launches(host: String) = launchConnects(host, false, TargetStore(prefs).disconnected.value)
        val targets = TargetStore(prefs)
        targets.setDisconnected("lab", true)
        assertFalse(launches("lab"))
        assertTrue(launches("other"))
        targets.setDisconnected("other", true)
        targets.setDisconnected("lab", false)
        assertTrue(launches("lab"))
        assertFalse(launches("other"))
        targets.forget("other")
        assertTrue(launches("other"))
    }

    @Test
    fun aShownHostWithNoLinkTheUserDidNotLeaveComesUp() {
        assertTrue(launchConnects("lab", attached = false, left = setOf("other")))
        assertFalse(launchConnects("lab", attached = true, left = emptySet()))
    }
}
