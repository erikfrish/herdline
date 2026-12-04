package io.github.erikfrish.herdline.core

import org.junit.Assert.assertEquals
import org.junit.Test

class RowContextTest {
    @Test
    fun saysEachNameOnce() {
        assertEquals("work · lab", rowContext("work", "lab", "work · work"))
        assertEquals("sresume · lab · work", rowContext("sresume", "lab", "work · sresume"))
        assertEquals("lab · work", rowContext(null, "lab", "work"))
        assertEquals("Work", rowContext("Work", "", "work"))
        assertEquals("lab · api · build", rowContext(null, "lab", "api › build"))
    }
}
