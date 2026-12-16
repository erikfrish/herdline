package io.github.erikfrish.herdline.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.ui.places.PlaceLeaf
import io.github.erikfrish.herdline.ui.places.PlacePane
import io.github.erikfrish.herdline.ui.places.PlaceStatus
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AgentPickerTest {
    @get:Rule val compose = createComposeRule()
    private val a = Node(id = "a", name = "Alpha", address = "192.0.2.1", user = "u")
    private val b = Node(id = "b", name = "Beta", address = "192.0.2.2", user = "u")

    private fun leaf() = PlaceLeaf("a", "Alpha", "boot", "s", "Space", null, "t1", "Tab", "Fix build",
        PlacePane("p1", "Fix build", "omp", PlaceStatus.Idle, false, null, 1), false)

    @Test fun coldShareOffersConnectPerHostAndKeepsTheTextShown() {
        val connected = mutableListOf<String>()
        var dismissed = 0
        compose.setContent {
            HerdlineTheme(dark = false) {
                AgentPicker(
                    hosts = listOf(ShareHost(a, "Alpha", ShareHostState.Offline, emptyList()), ShareHost(b, "Beta", ShareHostState.Offline, emptyList())),
                    text = "https://example.org/x", busy = false, note = null,
                    onPick = {}, onConnect = { connected += it.id }, onDismiss = { dismissed++ },
                )
            }
        }
        compose.onNodeWithTag("transfer:text").assertIsDisplayed()
        compose.onNodeWithTag("transfer:connect:b").performClick()
        assertEquals(listOf("b"), connected)
        // Connecting is not dismissing: the text is still there for the pick.
        assertEquals(0, dismissed)
        compose.onNodeWithTag("transfer:text").assertIsDisplayed()
    }

    @Test fun tappingOneAgentPicksOnlyThatAgent() {
        val picked = mutableListOf<String>()
        compose.setContent {
            HerdlineTheme(dark = false) {
                AgentPicker(
                    hosts = listOf(ShareHost(a, "Alpha", ShareHostState.Ready, listOf(leaf()))),
                    text = "hello", busy = false, note = null, onPick = { picked += it.pane.id }, onConnect = {}, onDismiss = {},
                )
            }
        }
        compose.onNodeWithTag("transfer:agent:${leaf().key}").performClick()
        assertEquals(listOf("p1"), picked)
    }

    @Test fun noSavedHostsSaysSoInsteadOfAnEmptySheet() {
        compose.setContent {
            HerdlineTheme(dark = false) { AgentPicker(emptyList(), "hello", false, null, {}, {}, {}) }
        }
        compose.onNodeWithTag("transfer:no_hosts").assertIsDisplayed()
    }
}
