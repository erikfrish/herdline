package io.github.erikfrish.herdline

import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.ReasonCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectTest {
    @Test fun aLinkLostOnItsOwnReconnectsButOneTheUserClosedOrThatNeedsADecisionDoesNot() {
        assertTrue(reconnectsByItself(Connection.State.Disconnected("timeout")))
        assertTrue(reconnectsByItself(Connection.State.Disconnected(Connection.State.Disconnected.CORE_RESTARTED)))
        assertFalse(reconnectsByItself(Connection.State.Disconnected("timeout", byUser = true)))
        assertFalse(reconnectsByItself(Connection.State.Disconnected(ReasonCode.UNSUPPORTED_BACKEND)))
        assertFalse(reconnectsByItself(Connection.State.AuthRejected(0, "h:22")))
        assertFalse(reconnectsByItself(Connection.State.Failed("no route")))
    }

    @Test fun theWaitDoublesFromOneSecondAndStopsAtThirty() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), (0..6).map(::reconnectDelayMs))
    }
}
