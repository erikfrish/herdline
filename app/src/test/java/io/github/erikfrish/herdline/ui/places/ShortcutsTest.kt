package io.github.erikfrish.herdline.ui.places

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShortcutsTest {
    private fun space(id: String, label: String, vararg tabs: PlaceTab) =
        PlaceSpace(id, label, 1, null, PlaceStatus.Idle, tabs.toList(), false)

    private fun tab(id: String, focused: Boolean, withPane: Boolean = true) = PlaceTab(
        id, id, 1, id, PlaceStatus.Idle,
        if (withPane) listOf(PlacePane("p$id", id, null, PlaceStatus.Idle, true, null, null)) else emptyList(), focused, false,
    )

    @Test
    fun aWorkspaceIsFoundByIdBeforeName() {
        val spaces = listOf(space("w1", "api"), space("w2", "web"))
        assertEquals("w2", pickSpace(spaces, "w2", "api")?.id)
    }

    @Test
    fun aGoneIdFallsBackToTheOneWorkspaceWithThatName() {
        assertEquals("w3", pickSpace(listOf(space("w3", "api"), space("w2", "web")), "w1", "api")?.id)
    }

    @Test
    fun anAmbiguousOrMissingNameIsNeverGuessed() {
        assertNull(pickSpace(listOf(space("a", "api"), space("b", "api")), "w1", "api"))
        assertNull(pickSpace(listOf(space("a", "web")), "w1", "api"))
        assertNull(pickSpace(listOf(space("a", "web")), "w1", null))
    }

    @Test
    fun aWorkspaceOpensItsFocusedTabElseTheFirstWithAPane() {
        assertEquals("b", spaceEntry(space("w", "x", tab("a", false), tab("b", true)))?.first?.id)
        assertEquals("b", spaceEntry(space("w", "x", tab("a", false, withPane = false), tab("b", false)))?.first?.id)
        assertNull(spaceEntry(space("w", "x", tab("a", false, withPane = false))))
    }

    @Test
    fun onlyShortcutsOfDeletedHostsAreRetired() {
        val pinned = listOf(hostShortcutId("n1"), spaceShortcutId("n2", "w1"), spaceShortcutId("n1", "w9"), "other")
        assertEquals(listOf(spaceShortcutId("n2", "w1")), staleShortcutIds(pinned, setOf("n1")))
    }
}
