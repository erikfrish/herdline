package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.ReasonCode
import io.github.erikfrish.herdline.ui.components.Haptic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionFeelTest {
    private val order = listOf("a", "b", "c", "d")

    @Test
    fun aChosenTabComesInFromTheSideItSitsOnHoweverFar() {
        assertEquals(1, landingStep(order, "a", "b"))
        assertEquals(1, landingStep(order, "a", "d"))
        assertEquals(-1, landingStep(order, "d", "a"))
    }

    @Test
    fun theSameTabAnotherHostOrAColdOpenDoNotSlide() {
        assertEquals(0, landingStep(order, "b", "b"))
        assertEquals(0, landingStep(order, null, "b"))
        assertEquals(0, landingStep(order, "a", "elsewhere"))
        assertEquals(0, landingStep(order, "gone", "a"))
    }

    @Test
    fun onlyEndedOrLostTerminalsCloseWithoutAsking() {
        assertTrue(closesAtOnce(ReasonCode.TERMINAL_FINISHED))
        assertTrue(closesAtOnce(ReasonCode.TERMINAL_LOST))
        assertFalse(closesAtOnce(ReasonCode.IDENTITY_UNKNOWN))
    }

    @Test
    fun aPickTicksOnlyWhenTheSelectionChanges() {
        assertTrue(selectionChanged("a", "b"))
        assertFalse(selectionChanged("a", "a"))
        assertTrue(selectionChanged(true, false))
        assertTrue(selectionChanged<String?>(null, "a"))
    }

    @Test
    fun stopAnswersOnceItsCallEnds() {
        assertNull(stopAnswer(wasStopping = false, nowStopping = true, problem = null))
        assertNull(stopAnswer(wasStopping = true, nowStopping = true, problem = "x"))
        // A stop the slot never saw start says nothing.
        assertNull(stopAnswer(wasStopping = false, nowStopping = false, problem = "x"))
        assertEquals(Haptic.Sent, stopAnswer(wasStopping = true, nowStopping = false, problem = null))
        assertEquals(Haptic.Failed, stopAnswer(wasStopping = true, nowStopping = false, problem = "unconfirmed"))
    }
}
