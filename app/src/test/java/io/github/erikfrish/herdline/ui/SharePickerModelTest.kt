package io.github.erikfrish.herdline.ui

import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.ui.places.Here
import io.github.erikfrish.herdline.ui.places.PlaceHost
import io.github.erikfrish.herdline.ui.places.PlaceLeaf
import io.github.erikfrish.herdline.ui.places.PlacePane
import io.github.erikfrish.herdline.ui.places.PlaceStatus
import io.github.erikfrish.herdline.ui.places.PlacesModel
import org.junit.Assert.assertEquals
import org.junit.Test

class SharePickerModelTest {
    private val a = Node(id = "a", name = "Alpha", address = "192.0.2.1", user = "u")
    private val b = Node(id = "b", name = "Beta", address = "192.0.2.2", user = "u")

    private fun leaf(node: Node, pane: String, program: String?, offline: Boolean = false) =
        PlaceLeaf(node.id, node.title, "boot", "s", "Space", null, "t$pane", "Tab $pane", "Title $pane",
            PlacePane(pane, "Title $pane", program, PlaceStatus.Idle, false, null, 1), offline)

    private fun host(node: Node, offline: Boolean = false, loading: Boolean = false) =
        PlaceHost(node, node.title, offline, loading, "boot", PlaceStatus.Idle, emptyList())

    @Test
    fun aHostWithNoConnectionOffersConnectNotAgentsAndNothingIsConnectedForTheUser() {
        val hosts = shareHosts(listOf(a, b), PlacesModel(listOf(host(a)), listOf(leaf(a, "1", "omp"))), null)
        assertEquals(listOf(ShareHostState.Ready, ShareHostState.Offline), hosts.map { it.state })
        assertEquals(emptyList<PlaceLeaf>(), hosts[1].agents)
    }

    @Test
    fun onlyRunningAgentsOtherThanTheSourcePaneAreOffered() {
        val model = PlacesModel(listOf(host(a)), listOf(leaf(a, "1", "omp"), leaf(a, "2", null), leaf(a, "3", "claude")))
        val agents = shareHosts(listOf(a), model, Here("a", "1")).single().agents
        assertEquals(listOf("3"), agents.map { it.pane.id })
        // A share from another app has no source pane.
        assertEquals(listOf("1", "3"), shareHosts(listOf(a), model, null).single().agents.map { it.pane.id })
    }

    @Test
    fun aLostLinkOrAConnectingHostOffersNoAgents() {
        val model = PlacesModel(listOf(host(a, offline = true), host(b, loading = true)), listOf(leaf(a, "1", "omp")))
        assertEquals(listOf(ShareHostState.Offline, ShareHostState.Connecting), shareHosts(listOf(a, b), model, null).map { it.state })
    }
}
