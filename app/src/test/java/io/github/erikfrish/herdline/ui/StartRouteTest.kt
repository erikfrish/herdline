package io.github.erikfrish.herdline.ui

import io.github.erikfrish.herdline.data.LastViewed
import io.github.erikfrish.herdline.data.Node
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StartRouteTest {
    private val a = Node(id = "a", name = "lab", address = "192.0.2.1", user = "u", lastUsed = 5)
    private val b = Node(id = "b", name = "talos", address = "192.0.2.2", user = "u", lastUsed = 9)

    @Test
    fun noHostOpensTheAddHostOnboarding() {
        assertEquals(Start.Onboarding, startRoute(emptyList(), LastViewed("a", "p1")))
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
        assertNull(coldStartHost(null, Start.Onboarding))
    }

    @Test
    fun backOnTheSessionGoesToHostsWhereBackLeavesTheApp() {
        assertEquals(listOf(HOSTS), rootBack(listOf(MAIN), sessionShown = true, drawerOpen = false))
        assertNull(rootBack(listOf(HOSTS), sessionShown = false, drawerOpen = false))
        // A page pushed on either pops back to it.
        assertEquals(listOf(MAIN), rootBack(listOf(MAIN, "settings"), sessionShown = false, drawerOpen = false))
        assertEquals(listOf(HOSTS), rootBack(listOf(HOSTS, "edit:a"), sessionShown = false, drawerOpen = false))
        // The onboarding (no host) is the root: Back leaves.
        assertNull(rootBack(listOf(MAIN), sessionShown = false, drawerOpen = false))
        // An open drawer closes first, by its own handler.
        assertNull(rootBack(listOf(MAIN), sessionShown = true, drawerOpen = true))
    }
}
