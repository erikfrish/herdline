package io.github.erikfrish.herdline.ui.places

import io.github.erikfrish.herdline.data.Node
import org.junit.Assert.assertEquals
import org.junit.Test

class HostLabelsTest {
    private val labA = Node(id = "a", name = "lab", address = "192.0.2.145", user = "alice")
    private val labB = Node(id = "b", name = "lab", address = "198.51.100.4", port = 2222, user = "bob", session = "work")
    private val talos = Node(id = "t", name = "talos2", address = "192.0.2.2", user = "alice")

    @Test
    fun hostsSharingATitleAreQualifiedAndAnUnsharedOneIsNot() {
        val labels = hostLabels(listOf(labA, labB, talos))
        assertEquals("lab · alice@192.0.2.145", labels["a"])
        assertEquals("lab · bob@198.51.100.4:2222 · work", labels["b"])
        assertEquals("talos2", labels["t"])
    }

    @Test
    fun twoSavedCopiesOfOneServerStillReadApart() {
        val labels = hostLabels(listOf(labA, labA.copy(id = "a2"), labB))
        assertEquals("lab · alice@192.0.2.145", labels["a"])
        assertEquals("lab · alice@192.0.2.145 · 2", labels["a2"])
    }
}
