package io.github.erikfrish.herdline.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tab swipe's classifier at density 1 with an 8 px touch slop: it needs 12 px sideways. */
class SwipeIntentTest {
    private val intent = SwipeIntent.of(density = 1f, touchSlopPx = 8f)

    @Test
    fun aQuickFlatSidewaysMovePastSlopPlusFourIsTheSwipe() {
        assertEquals(SwipeVerdict.Pending, intent.recognise(11f, 0f, 100))
        assertEquals(SwipeVerdict.Swiping, intent.recognise(-12f, 4f, 100))
        assertEquals(SwipeVerdict.Swiping, intent.recognise(30f, 12f, 449))
    }

    @Test
    fun aSlantedOrLateMoveNeverBecomesOne() {
        assertEquals("steeper than 0.4", SwipeVerdict.Dead, intent.recognise(20f, 9f, 100))
        assertEquals("past the 450 ms window", SwipeVerdict.Dead, intent.recognise(20f, 0f, 451))
        assertEquals("a finger resting past the window", SwipeVerdict.Dead, intent.recognise(2f, 0f, 451))
    }

    @Test
    fun mostlyVerticalTravelPast24KillsItButLessWaits() {
        assertEquals(SwipeVerdict.Pending, intent.recognise(2f, 20f, 100))
        assertEquals(SwipeVerdict.Dead, intent.recognise(2f, 25f, 100))
    }

    @Test
    fun aRecognisedSwipeHoldsUntilItTurnsVertical() {
        assertTrue(intent.holds(-80f, 30f))
        assertTrue(intent.holds(-20f, 22f))
        assertFalse(intent.holds(-20f, 26f))
    }

    @Test
    fun fullScreenTabSwipeKeepsOnlySystemBackEdgesClear() {
        // A 400 px window: 24 px on both sides belong to system Back; everything in between starts a tab swipe.
        assertFalse(swipeStarts(23f, 400f, 1f, 0f))
        assertTrue(swipeStarts(24f, 400f, 1f, 0f))
        assertTrue(swipeStarts(100f, 400f, 1f, 0f))
        assertTrue(swipeStarts(376f, 400f, 1f, 0f))
        assertFalse(swipeStarts(377f, 400f, 1f, 0f))
        // Gesture navigation: Back's 30 px inset on both sides.
        assertFalse(swipeStarts(29f, 400f, 1f, 30f, 30f))
        assertTrue(swipeStarts(30f, 400f, 1f, 30f, 30f))
        assertFalse(swipeStarts(371f, 400f, 1f, 30f, 30f))
        assertTrue(swipeStarts(370f, 400f, 1f, 30f, 30f))
    }
}
