package io.github.erikfrish.herdline.ui.session

import org.junit.Assert.assertEquals
import org.junit.Test

class ComposerSwipeTest {
    private val width = 1000f

    @Test
    fun a_short_slow_drag_springs_back() {
        assertEquals(BarSwipe.Spring, barSwipeOutcome(200f, 100f, width, true, true))
        assertEquals(BarSwipe.Spring, barSwipeOutcome(-200f, -100f, width, true, true))
    }

    @Test
    fun a_far_drag_or_a_flick_switches_toward_the_neighbour() {
        assertEquals(BarSwipe.Previous, barSwipeOutcome(400f, 0f, width, true, true))
        assertEquals(BarSwipe.Next, barSwipeOutcome(-400f, 0f, width, true, true))
        assertEquals(BarSwipe.Next, barSwipeOutcome(-150f, -2000f, width, true, true))
    }

    @Test
    fun a_flick_back_against_the_drag_does_not_switch() {
        assertEquals(BarSwipe.Spring, barSwipeOutcome(-150f, 2000f, width, true, true))
    }

    @Test
    fun no_neighbour_springs_back() {
        assertEquals(BarSwipe.Spring, barSwipeOutcome(600f, 0f, width, false, true))
        assertEquals(BarSwipe.Spring, barSwipeOutcome(-600f, 0f, width, true, false))
    }
}
