package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.RenderFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SiblingPeekTest {
    private fun run(row: Int, col: Int, text: String, flags: Int = 0) =
        RenderFrame.Run(row, col, text.length, RenderFrame.ASCII or flags, 0, 0, text)

    private fun frame(vararg runs: RenderFrame.Run) = RenderFrame(
        16, 9, RenderFrame.Cursor(0, 0, true, 0), 0, 0, 0, null,
        listOf(
            RenderFrame.PaneArea("active", RenderFrame.CellRect(0, 0, 4, 9), true, false, false),
            RenderFrame.PaneArea("side", RenderFrame.CellRect(4, 1, 6, 7), false, false, false),
        ),
        runs.toList(),
    )

    @Test fun clipsAllEdgesAndPreservesInternalSpacingAndWideCells() {
        val screen = frame(
            run(0, 4, "above"), run(1, 0, "leftinsideRIGHT"), run(2, 0, "left"),
            RenderFrame.Run(3, 5, 2, RenderFrame.WIDE, 0, 0, "界"), run(3, 8, "ok!"), run(8, 4, "below"),
        )
        assertEquals("inside\n\n 界 ok", extractPaneExcerpt(screen, "side"))
    }

    @Test fun takesLastOutputRowsAfterTrimmingBlankAndHiddenRows() {
        val screen = frame(run(1, 4, "old"), run(2, 4, "two"), run(3, 4, "three "),
            run(4, 4, "secret", RenderFrame.INVISIBLE), run(5, 4, "hint", RenderFrame.FAINT))
        assertEquals("two\nthree", extractPaneExcerpt(screen, "side", 2))
        assertNull(extractPaneExcerpt(screen, "side", 0))
    }

    @Test fun missingOrBlankPaneDoesNotOfferChatInsertion() {
        val screen = frame(run(1, 0, "left"), run(1, 4, "   "))
        assertNull(extractPaneExcerpt(null, "side"))
        assertNull(extractPaneExcerpt(screen, "absent"))
        assertNull(extractPaneExcerpt(screen, "side"))
    }
}
