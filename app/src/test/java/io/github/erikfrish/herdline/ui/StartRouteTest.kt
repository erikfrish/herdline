package io.github.erikfrish.herdline.ui

import io.github.erikfrish.herdline.data.LastViewed
import io.github.erikfrish.herdline.data.Node
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartRouteTest {
    private val a = Node(id = "a", name = "lab", address = "192.0.2.1", user = "u", lastUsed = 5)
    private val b = Node(id = "b", name = "talos", address = "192.0.2.2", user = "u", lastUsed = 9)

    @Test
    fun noHostLeavesAnEmptySessionEvenWithAStaleLastTarget() {
        assertEquals(Start.Empty, startRoute(emptyList(), LastViewed("a", "p1")))
    }

    @Test
    fun theLastViewedHostAndPaneOpen() {
        assertEquals(Start.Session("a", "p1"), startRoute(listOf(a, b), LastViewed("a", "p1")))
    }

    @Test
    fun aLastViewedHostThatWasDeletedFallsBackToTheMostRecentlyUsedOne() {
        assertEquals(Start.Session("b", null), startRoute(listOf(a, b), LastViewed("gone", "p1")))
        assertEquals(Start.Session("b", null), startRoute(listOf(a, b), null))
    }

    @Test
    fun aColdStartConnectsTheHostItWillShowBeforeItsFirstFrame() {
        // A notification's host wins over the one last viewed, as Root opens it.
        assertEquals("b", coldStartHost("b", Start.Session("a", "p1")))
        assertEquals("a", coldStartHost(null, Start.Session("a", "p1")))
        assertNull(coldStartHost(null, Start.Empty))
    }

    @Test
    fun backNeverReplacesTheSessionWithAHostList() {
        assertNull(rootBack(listOf(MAIN), drawerOpen = false))
        assertNull(rootBack(listOf(MAIN, "settings"), drawerOpen = true))
        assertEquals(listOf(MAIN), rootBack(listOf(MAIN, "settings"), drawerOpen = false))
        assertTrue(pagePops(listOf(MAIN, "settings"), listOf(MAIN)))
        assertFalse(pagePops(listOf(MAIN), listOf(MAIN, "settings")))
        assertTrue(backOpensDrawer(listOf(MAIN), pinned = false, drawerOpen = false, managing = false))
        assertFalse(backOpensDrawer(listOf(MAIN), pinned = true, drawerOpen = false, managing = false))
        assertFalse(backOpensDrawer(listOf(MAIN), pinned = false, drawerOpen = true, managing = false))
        assertFalse(backOpensDrawer(listOf(MAIN), pinned = false, drawerOpen = false, managing = true))
        assertFalse(backOpensDrawer(listOf(MAIN, "settings"), pinned = false, drawerOpen = false, managing = false))
    }
}
