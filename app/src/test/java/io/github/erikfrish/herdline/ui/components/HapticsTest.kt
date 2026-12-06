package io.github.erikfrish.herdline.ui.components

import android.view.HapticFeedbackConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HapticsTest {
    @Test
    fun eachWordMapsToItsConstantFromApi30AndFallsBackBelow() {
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, hapticConstant(Haptic.Tick, 29))
        assertEquals(HapticFeedbackConstants.LONG_PRESS, hapticConstant(Haptic.Hold, 29))
        assertEquals(HapticFeedbackConstants.CONFIRM, hapticConstant(Haptic.Sent, 30))
        assertEquals(HapticFeedbackConstants.VIRTUAL_KEY, hapticConstant(Haptic.Sent, 29))
        assertEquals(HapticFeedbackConstants.REJECT, hapticConstant(Haptic.Failed, 30))
        assertEquals(HapticFeedbackConstants.LONG_PRESS, hapticConstant(Haptic.Failed, 29))
        // GESTURE_THRESHOLD_ACTIVATE exists from API 34 only.
        assertEquals(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE, hapticConstant(Haptic.Armed, 34))
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, hapticConstant(Haptic.Armed, 33))
    }

    @Test
    fun noArrivalBuzzesInTheFirstThreeSecondsThenAtMostOncePerTwo() {
        val cue = ArrivalCue(startedAt = 10_000)
        assertFalse("what waited at the start is not news", cue.allow(10_000))
        assertFalse(cue.allow(12_999))
        assertTrue(cue.allow(13_000))
        assertFalse("a burst buzzes once", cue.allow(13_500))
        assertFalse(cue.allow(14_999))
        assertTrue(cue.allow(15_000))
    }

    @Test
    fun aRefusedArrivalDoesNotPushTheNextGapBack() {
        val cue = ArrivalCue(startedAt = 0)
        assertTrue(cue.allow(5_000))
        assertFalse(cue.allow(6_500))
        assertTrue("the gap counts from the last buzz, not the last arrival", cue.allow(7_000))
    }

    @Test
    fun aPinchTicksOncePerWholeSizeAndAWobbleAcrossABoundaryOnce() {
        val zoom = ZoomSteps(8f, 24f)
        zoom.start(13f)
        assertNull(zoom.move(13.4f))
        assertEquals(Haptic.Tick, zoom.move(13.7f))
        // Wobbling around the 13/14 boundary sounds no more.
        assertNull(zoom.move(13.4f))
        assertNull(zoom.move(13.7f))
        assertNull(zoom.move(13.36f))
        assertEquals(Haptic.Tick, zoom.move(13.3f))
        assertEquals(Haptic.Tick, zoom.move(12.3f))
    }

    @Test
    fun theEndStopsHoldOnceAndAPinchStartingThereIsSilentUntilItLeaves() {
        val zoom = ZoomSteps(8f, 24f)
        zoom.start(23f)
        assertEquals(Haptic.Hold, zoom.move(24f))
        assertNull("held at the stop, once", zoom.move(24f))
        zoom.start(24f)
        assertNull(zoom.move(24f))
        assertNull(zoom.move(23.6f))
        assertEquals(Haptic.Hold, zoom.move(24f))
        zoom.start(9f)
        assertEquals(Haptic.Hold, zoom.move(8f))
    }
}
