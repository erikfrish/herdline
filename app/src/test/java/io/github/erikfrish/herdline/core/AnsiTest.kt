package io.github.erikfrish.herdline.core

import org.junit.Assert.assertEquals
import org.junit.Test

class AnsiTest {
    private val e = "\u001b"

    @Test
    fun coloursBecomeSpansOverThePlainText() {
        val (text, spans) = ansiText("a $e[0m$e[1m$e[38;5;1mred$e[0m b\r\n$e[38;2;1;2;3mx$e[0m$e[92my$e[0m")
        assertEquals("a red b\nxy", text)
        assertEquals(
            listOf(
                AnsiSpan(2, 5, AnsiStyle(fg = 1, bold = true)),
                AnsiSpan(8, 9, AnsiStyle(fg = AnsiStyle.RGB + 0x010203)),
                AnsiSpan(9, 10, AnsiStyle(fg = 10)),
            ),
            spans,
        )
    }

    @Test
    fun otherSequencesAndCutOnesLeaveNoTrace() {
        assertEquals("link" to emptyList<AnsiSpan>(), ansiText("$e]8;;https://a.b$e\\link$e]8;;$e\\$e[2K"))
        assertEquals("a" to emptyList<AnsiSpan>(), ansiText("a$e[38;5"))
        assertEquals("a" to emptyList<AnsiSpan>(), ansiText("a$e"))
        assertEquals("a", ansiText("$e[38;5ma$e[38;2;1mb").first.dropLast(1))
    }
}
