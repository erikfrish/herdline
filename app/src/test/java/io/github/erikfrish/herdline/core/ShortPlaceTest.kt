package io.github.erikfrish.herdline.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShortPlaceTest {
    @Test fun pathKeepsLastSegment() {
        assertEquals("work", shortPlace("P1QA/home/erikfrish/.cache/herdline-hc-p1/work"))
        assertEquals("work · lab", shortPlace("/home/me/work › lab"))
    }

    @Test fun plainPlaceUnchanged() = assertEquals("work › lab", shortPlace("work › lab"))

    @Test fun firstLineSkipsBlanksAndCuts() {
        assertEquals("Wrote file", firstLine("\n  \nWrote file\nmore"))
        assertEquals(5, firstLine("abcdefghij", 5)!!.length)
        assertNull(firstLine(" \n "))
    }
}
