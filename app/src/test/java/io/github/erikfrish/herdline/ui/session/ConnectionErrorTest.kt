package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.Connection.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionErrorTest {
    @Test fun aRejectedJumpDoesNotEditTheDestinationOrAReplacementHop() {
        val jump = io.github.erikfrish.herdline.data.Node(name = "jump", address = "gate", user = "a", port = 2222)
        val end = jump.copy(id = "end", address = "desktop", jumpId = jump.id)
        val denied = State.AuthRejected(0, "gate:2222")
        assertEquals(jump, denied.failedHop(listOf(jump, end)))
        assertNull(denied.failedHop(listOf(end)))
        assertNull(denied.failedHop(listOf(jump.copy(port = 22), end)))
        assertNull(State.AuthRejected(2, "gate:2222").failedHop(listOf(jump, end)))
    }

    @Test
    fun nativeTextIsClassifiedByWhatItSays() {
        assertEquals(ConnectionErrorKind.Network, connectionErrorKind(State.Failed("Connection timed out")))
        assertEquals(ConnectionErrorKind.Network, connectionErrorKind(State.Disconnected("Network is unreachable")))
        assertEquals(ConnectionErrorKind.Other, connectionErrorKind(State.Failed("password left unanswered")))
    }

    @Test
    fun statesKeepTheirKinds() {
        assertEquals(ConnectionErrorKind.MissingSession, connectionErrorKind(State.Disconnected(State.Disconnected.INVALID_SESSION)))
        assertEquals(ConnectionErrorKind.HostKey, connectionErrorKind(State.UntrustedHostKey(0, "h:22", "SHA256:x", true)))
        assertEquals(ConnectionErrorKind.Auth, connectionErrorKind(State.AuthRejected(0, "h:22")))
        assertEquals(ConnectionErrorKind.Update, connectionErrorKind(State.HerdrMissing))
        assertEquals(ConnectionErrorKind.Setup, connectionErrorKind(State.SetupFailed(1, "")))
        assertNull(connectionErrorKind(State.Disconnected("x", byUser = true)))
        assertNull(connectionErrorKind(State.Connecting))
    }

    @Test
    fun settingsAreOfferedOnlyWhereASettingIsTheLikelyCause() {
        assertTrue(connectionErrorOffersSettings(State.Failed("timed out")))
        assertTrue(connectionErrorOffersSettings(State.AuthRejected(0, "h:22")))
        assertFalse(connectionErrorOffersSettings(State.UntrustedHostKey(0, "h:22", "f", false)))
        assertFalse(connectionErrorOffersSettings(State.HerdrMissing))
    }

    @Test
    fun detailsAreBoundedAndOnlyFreeTextIsFolded() {
        val long = connectionErrorDetails(State.SetupFailed(2, "x".repeat(10_000) + "disk full"))!!
        assertEquals(DETAILS_LIMIT, long.length)
        assertTrue(long.endsWith("disk full"))
        assertNull(connectionErrorDetails(State.Disconnected(State.Disconnected.INVALID_SESSION)))
        assertTrue(connectionErrorDetails(State.Failed("boom"))!!.contains("boom"))
        assertTrue(connectionErrorDetails(State.UntrustedHostKey(0, "h:22", "SHA256:abc", true))!!.contains("SHA256:abc"))
    }
}
