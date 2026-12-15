package io.github.erikfrish.herdline.ui.places

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PlaceColorTest {
    @Test
    fun ansiAndNamedAgree() {
        assertEquals(resolvePlaceColor("red"), resolvePlaceColor("ansi1"))
        assertEquals(resolvePlaceColor("cyan"), resolvePlaceColor("ansi6"))
        for (n in listOf("ansi1", "ansi2", "ansi3", "ansi4", "ansi5", "ansi6", "orange", "yellow", "green", "blue", "purple", "pink"))
            assertNotNull(n, resolvePlaceColor(n))
    }

    @Test
    fun hexParses() {
        assertEquals(Color(0xFF3E63DD), resolvePlaceColor("#3e63dd", dark = false))
    }

    @Test
    fun invalidIsNull() {
        for (n in listOf(null, "", " ", "dim", "ansi7", "#12345", "#gggggg", "mauve")) assertNull(n, resolvePlaceColor(n))
    }

    @Test
    fun readableOnBothThemes() {
        assertNotEquals(resolvePlaceColor("#000000", dark = true), Color.Black)
        assertNotEquals(resolvePlaceColor("#ffffff", dark = false), Color.White)
    }

    private fun assertNotEquals(a: Any?, b: Any?) = org.junit.Assert.assertNotEquals(a, b)
}
