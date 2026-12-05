package io.github.erikfrish.herdline.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionPlaceTest {
    @Test
    fun theChromeASessionLastShowedSurvivesTheRoundTrip() {
        val place = SessionPlace("core-a-1", "t1", "p1", title = "work", chat = false, chatOk = true, bar = false)
        assertEquals(place, decodePlace(encodePlace(place)))
        val unknown = SessionPlace("core-a-1", "t1", "p1")
        assertEquals(unknown, decodePlace(encodePlace(unknown)))
    }

    @Test
    fun aPlaceSavedBeforeTheChromeWasKeptStillLoadsWithoutIt() {
        assertEquals(SessionPlace("b", "t", "p"), decodePlace("b\u0000t\u0000p"))
    }

    @Test
    fun aDamagedPlaceIsDropped() {
        assertNull(decodePlace("b\u0000t"))
        assertNull(decodePlace("b\u0000\u0000p"))
        assertNull(decodePlace("b\u0000t\u0000p\u0000x"))
    }
}
