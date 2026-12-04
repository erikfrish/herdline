package io.github.erikfrish.herdline.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HelpLineTest {
    @Test
    fun theLineIsTheFirstSentence() {
        assertEquals("Off, the terminal asks for plain keys.", helpLine("Off, the terminal asks for plain keys. On, it offers words."))
        assertEquals("关闭时只请求普通按键。", helpLine("关闭时只请求普通按键。开启时提供词语。"))
        assertEquals("First line", helpLine("First line\nSecond line"))
    }

    @Test
    fun aSingleSentenceIsKeptWhole() {
        assertEquals("Pinch the terminal to zoom.", helpLine("Pinch the terminal to zoom."))
        assertEquals("Version 1.2 is current", helpLine("Version 1.2 is current"))
    }

    @Test
    fun theInfoButtonAppearsOnlyWhenTheLineHidesSomething() {
        assertFalse(needsInfo("Short and complete."))
        assertTrue(needsInfo("One. Two."))
        assertTrue(needsInfo("A single sentence that is far too long to fit beside a switch"))
    }
}
