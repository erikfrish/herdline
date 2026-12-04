package io.github.erikfrish.herdline.ui

import io.github.erikfrish.herdline.data.HomeVariant
import org.junit.Assert.assertEquals
import org.junit.Test

class RootRouteTest {
    @Test
    fun aVariantStartsOnItsHomeAndLeadsTheBar() {
        assertEquals("hosts", rootRoute(HomeVariant.Current))
        assertEquals(listOf("hosts", "inbox", "settings"), rootOrder(HomeVariant.Current))
        for (v in listOf(HomeVariant.AgentsPlaces, HomeVariant.Board, HomeVariant.OneList)) {
            assertEquals("inbox", rootRoute(v))
            assertEquals(listOf("inbox", "hosts", "settings"), rootOrder(v))
        }
    }

    @Test
    fun changingVariantMovesTheRootOfTheStack() {
        assertEquals(listOf("inbox", "settings"), rebased(listOf("hosts", "settings"), "inbox"))
        assertEquals(listOf("hosts", "settings"), rebased(listOf("inbox", "settings"), "hosts"))
        assertEquals(listOf("inbox"), rebased(listOf("hosts", "inbox"), "inbox"))
        assertEquals(listOf("hosts", "inbox"), rebased(listOf("hosts", "inbox"), "hosts"))
        assertEquals(listOf("edit:x"), rebased(listOf("edit:x"), "inbox"))
    }
}
