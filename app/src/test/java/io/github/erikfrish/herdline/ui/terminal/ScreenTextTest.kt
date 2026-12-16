package io.github.erikfrish.herdline.ui.terminal

import io.github.erikfrish.herdline.core.RenderFrame
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Word and selection boundaries, the screen text and the last output, over frames built by hand. */
class ScreenTextTest {
    private fun ascii(row: Int, col: Int, text: String, flags: Int = 0) =
        RenderFrame.Run(row, col, text.length, flags or RenderFrame.ASCII, 0, 0, text)

    private fun wide(row: Int, col: Int, text: String) = RenderFrame.Run(row, col, 2, RenderFrame.WIDE, 0, 0, text)
    private fun narrow(row: Int, col: Int, text: String) = RenderFrame.Run(row, col, 1, 0, 0, 0, text)

    private fun frame(cols: Int, rows: Int, vararg runs: RenderFrame.Run, cursor: RenderFrame.Cursor = RenderFrame.Cursor(0, 0, false, 0)) =
        RenderFrame(cols, rows, cursor, 0, 0, 0, null, emptyList(), runs.toList())

    private fun word(f: RenderFrame, col: Int, row: Int = 0) = wordAt(rowCells(f, row), col)

    @Test
    fun aWordOfLettersAndAsciiPunctuationIsOnePathOrOption() {
        val f = frame(30, 1, ascii(0, 0, "cd /usr/bin --help"))
        assertEquals(3..10, word(f, 5))
        assertEquals(12..17, word(f, 17))
        assertNull(word(f, 2))
        assertNull(word(f, 25))
    }

    @Test
    fun accentedAndCyrillicLettersStayInTheirWord() {
        val f = frame(20, 1, ascii(0, 0, "ls "), narrow(0, 3, "п"), narrow(0, 4, "р"), narrow(0, 5, "é"))
        assertEquals(3..5, word(f, 4))
    }

    @Test
    fun aWideCharacterIsAlwaysSelectedWhole() {
        val f = frame(20, 1, wide(0, 0, "你"), wide(0, 2, "好"), ascii(0, 5, "ok"))
        // The second column of 你 is that character's tail.
        assertEquals(0..3, word(f, 1))
        assertEquals(0..3, word(f, 3))
        assertEquals(5..6, word(f, 6))
        assertEquals(1, tailOf(rowCells(f, 0), 0))
        assertEquals(0, headOf(rowCells(f, 0), 1))
    }

    @Test
    fun cjkPunctuationAndBordersAreWordsOfTheirOwn() {
        val f = frame(20, 1, wide(0, 0, "你"), wide(0, 2, "，"), wide(0, 4, "好"), narrow(0, 6, "│"), ascii(0, 7, "x"))
        assertEquals(0..1, word(f, 0))
        assertEquals(2..3, word(f, 2))
        assertEquals(6..6, word(f, 6))
        assertEquals(7..7, word(f, 7))
    }

    @Test
    fun hiddenAndFaintTextIsNeitherReadNorCopied() {
        val f = frame(
            16, 1,
            ascii(0, 0, "pw "), ascii(0, 3, "secret", RenderFrame.INVISIBLE), ascii(0, 10, "ghost", RenderFrame.FAINT), ascii(0, 15, "z"),
        )
        assertEquals("pw" + " ".repeat(13) + "z", screenLines(f)[0])
        assertNull(rowCells(f, 0, readable = true)[3])
        assertEquals("s", rowCells(f, 0)[3])
    }

    @Test
    fun draggingBackPastThePressedWordKeepsTheWord() {
        val f = frame(30, 2, ascii(0, 0, "one two three"), ascii(1, 0, "next"))
        val cellsOf = { r: Int -> rowCells(f, r) }
        val (first, last) = intArrayOf(4, 0) to intArrayOf(6, 0)
        val (a, b) = dragSelection(first, last, intArrayOf(10, 0), cellsOf)
        assertArrayEquals(intArrayOf(4, 0), a); assertArrayEquals(intArrayOf(10, 0), b)
        // Left of the word: its far end is the anchor.
        val (c, d) = dragSelection(first, last, intArrayOf(1, 0), cellsOf)
        assertArrayEquals(intArrayOf(6, 0), c); assertArrayEquals(intArrayOf(1, 0), d)
        val (e, g) = dragSelection(first, last, intArrayOf(2, 1), cellsOf)
        assertArrayEquals(intArrayOf(4, 0), e); assertArrayEquals(intArrayOf(2, 1), g)
    }

    @Test
    fun aDragEndNeverSplitsAWideCharacter() {
        val f = frame(10, 1, ascii(0, 0, "ab"), wide(0, 2, "你"), ascii(0, 4, "c"))
        val cells = { r: Int -> rowCells(f, r) }
        val forward = dragSelection(intArrayOf(0, 0), intArrayOf(1, 0), intArrayOf(2, 0), cells)
        assertEquals(3, forward.second[0])
        val backward = dragSelection(intArrayOf(4, 0), intArrayOf(4, 0), intArrayOf(3, 0), cells)
        assertEquals(2, backward.second[0])
    }

    @Test
    fun aSelectionOfBlanksHasNoInk() {
        val f = frame(20, 1, ascii(0, 0, "ab"), wide(0, 10, "你"))
        val cells = rowCells(f, 0)
        assertFalse(hasInk(cells, 3, 9))
        assertTrue(hasInk(cells, 1, 5))
        // Only a wide character's tail is selected: still the character.
        assertTrue(hasInk(cells, 11, 11))
    }

    @Test
    fun theLastOutputIsTheBlockAboveThePromptSkippingBlanks() {
        val lines = listOf("old", "", "$ ls", "a", "b", "", "$ ")
        assertEquals(2..4, lastOutput(lines, 6))
        assertEquals(2..4, lastOutput(lines, 5))
        // No cursor shown: the last block on screen.
        assertEquals(6..6, lastOutput(lines, null))
        assertNull(lastOutput(listOf("", ""), 1))
        assertNull(lastOutput(listOf("$ "), 0))
    }

    @Test
    fun theLastOutputSelectionEndsOnTheLastCharacterOfTheLastRow() {
        val f = frame(
            12, 4, ascii(0, 0, "ls"), wide(1, 0, "你"), ascii(1, 2, "ab"), ascii(3, 0, "$"),
            cursor = RenderFrame.Cursor(2, 3, true, 0),
        )
        val (range, text) = lastOutputSelection(f, screenRegion(f))!!
        val (start, end) = range
        assertArrayEquals(intArrayOf(0, 0), start)
        assertArrayEquals(intArrayOf(3, 1), end)
        assertEquals("ls\n你ab", text)
    }

    @Test
    fun theScreenIsTheFocusedPaneOfASplitOrThePopup() {
        val panes = listOf(
            RenderFrame.PaneArea("a", RenderFrame.CellRect(0, 0, 5, 2), true, false, false),
            RenderFrame.PaneArea("b", RenderFrame.CellRect(5, 0, 5, 2), false, false, false),
        )
        val runs = listOf(ascii(0, 0, "left"), ascii(0, 5, "right"), ascii(1, 0, "next"), ascii(1, 5, "other"))
        val split = RenderFrame(10, 2, RenderFrame.Cursor(0, 0, false, 0), 0, 0, 0, null, panes, runs)
        assertEquals("left\nnext", lastOutputSelection(split, screenRegion(split))?.second)
        val popup = RenderFrame(10, 2, RenderFrame.Cursor(0, 0, false, 0), 0, 0, 0, RenderFrame.CellRect(5, 0, 5, 1), panes, runs)
        assertEquals("right", joinedText(regionLines(popup, screenRegion(popup))))
    }
}
