package io.github.erikfrish.herdline.ui

import io.github.erikfrish.herdline.data.LastViewed
import io.github.erikfrish.herdline.data.Node
import org.junit.Assert.assertEquals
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
}
