package io.github.erikfrish.herdline.ui.terminal

import io.github.erikfrish.herdline.core.RenderFrame
import org.junit.Assert.assertEquals
import org.junit.Test

class PredictiveEchoTest {
    private var now = 0L
    private val echo = PredictiveEcho { now }
    private val pane = RenderFrame.PaneArea("one", RenderFrame.CellRect(0, 0, 32, 4), true, false, false)

    private fun run(col: Int, text: String) = RenderFrame.Run(1, col, text.length, RenderFrame.ASCII, 0, 0, text)

    private fun frame(
        x: Int = 2,
        y: Int = 1,
        visible: Boolean = true,
        area: RenderFrame.PaneArea = pane,
        runs: List<RenderFrame.Run> = emptyList(),
    ) = RenderFrame(50, 4, RenderFrame.Cursor(x, y, visible, 0), 0, 0, 0, null, listOf(area), runs)

    @Test fun acknowledgesOnlyTheMatchingPrefixAcrossRunsAndGaps() {
        val initial = frame()
        echo.onText(initial, "a ")
        echo.onText(initial, "bc")
        echo.onFrame(initial)
        assertEquals("a bc", echo.text)
        val partial = frame(5, runs = listOf(run(0, "> a"), run(4, "b")))
        echo.onFrame(partial)
        assertEquals("c", echo.text)
        assertEquals(5, echo.startCol)
        assertEquals(1, echo.startRow)
        echo.onText(partial, "~")
        assertEquals("c~", echo.text)
        echo.onFrame(frame(7, runs = listOf(run(2, "a bc~"))))
        assertEquals("", echo.text)
    }

    @Test fun backspaceAndClearDoNotRestoreOldPredictions() {
        echo.onText(frame(), "ab")
        echo.onBackspace()
        assertEquals("a", echo.text)
        echo.onBackspace()
        echo.onBackspace()
        assertEquals("", echo.text)
        echo.onText(frame(), "c")
        echo.clear()
        echo.onText(frame(10), "d")
        assertEquals("d", echo.text)
        assertEquals(10, echo.startCol)
    }

    @Test fun rejectsNonAsciiAndNeverCrossesTheSplit() {
        for (bad in listOf("\n", "\t", "\u001b", "\u007f", "é", "ab\r")) {
            echo.onText(frame(), "a")
            echo.onText(frame(), bad)
            assertEquals(bad, "", echo.text)
        }
        val edge = frame(30)
        echo.onText(edge, " ~")
        assertEquals(" ~", echo.text)
        echo.onText(edge, "!")
        assertEquals("", echo.text)
    }

    @Test fun unsafeFramesBlockBothNewAndPendingPredictions() {
        for (unsafe in listOf(null, frame(visible = false), frame(area = pane.copy(focused = false)),
            frame(area = pane.copy(alternateScreen = true)), frame(area = pane.copy(mouseReporting = true)), frame(32))) {
            echo.onText(frame(), "a")
            echo.onFrame(unsafe)
            assertEquals("", echo.text)
            echo.onText(unsafe, "b")
            assertEquals("", echo.text)
        }
    }

    @Test fun suppressesSensitivePromptsEvenAcrossStyles() {
        for (prompt in listOf("PASSWORD:", "Passphrase", "PIN:", "Enter PIN", "Passcode", "secret", "Token :", "Verification code", "OTP:")) {
            val sensitive = frame(20, runs = listOf(run(0, prompt.take(2)), run(2, prompt.drop(2))))
            echo.onText(frame(20), "a")
            echo.onFrame(sensitive)
            echo.onText(sensitive, "b")
            assertEquals(prompt, "", echo.text)
        }
    }

    @Test fun discardsDivergentEchoOrCursorMovement() {
        for (changed in listOf(frame(1), frame(6), frame(y = 2), frame(area = pane.copy(id = "two")),
            frame(4, runs = listOf(run(2, "ax"))))) {
            echo.onText(frame(), "abc")
            echo.onFrame(changed)
            assertEquals("", echo.text)
        }
    }

    @Test fun oldPredictionsExpireEvenAfterPartialEcho() {
        echo.onText(frame(), "ab")
        now = 2500
        val partial = frame(3, runs = listOf(run(2, "a")))
        echo.onFrame(partial)
        assertEquals("b", echo.text)
        now++
        echo.onFrame(partial)
        assertEquals("", echo.text)
    }
}
