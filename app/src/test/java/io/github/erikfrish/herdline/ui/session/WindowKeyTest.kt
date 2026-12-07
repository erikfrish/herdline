package io.github.erikfrish.herdline.ui.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowKeyTest {
    @Test
    fun the_pane_bar_shows_for_a_split_tab_or_wide_terminal_never_typing_short() {
        assertTrue(paneBarShown(typingShort = false, tabPanes = 2, wide = false, chatMode = false))
        assertFalse(paneBarShown(typingShort = false, tabPanes = 1, wide = false, chatMode = false))
        assertTrue(paneBarShown(typingShort = false, tabPanes = 1, wide = true, chatMode = false))
        // Wide Chat has no toolbar row (Split and Zoom are in the header menu); a split tab still lists its panes.
        assertFalse(paneBarShown(typingShort = false, tabPanes = 1, wide = true, chatMode = true))
        assertTrue(paneBarShown(typingShort = false, tabPanes = 2, wide = true, chatMode = true))
        // No view or tab yet: no bar, whatever the window.
        assertFalse(paneBarShown(typingShort = false, tabPanes = null, wide = true, chatMode = false))
        assertFalse(paneBarShown(typingShort = true, tabPanes = 2, wide = true, chatMode = false))
    }

    @Test
    fun the_composer_column_lines_up_with_the_transcripts_gutters() {
        // 12 dp composer padding + 4 dp = the transcript's 16 dp gutter at the column's edge.
        assertEquals(CHAT_COLUMN_DP - 2 * 4, CHAT_COMPOSER_COLUMN_DP)
        assertEquals(CHAT_COLUMN_DP - 2 * 16, CHAT_PROSE_WIDE_DP)
    }

    @Test
    fun the_pane_bar_coming_or_going_is_a_new_window() {
        val portrait = 1
        val without = sessionWindowKey(1080 to 2400, 0, portrait, paneBar = false, typingShort = false, statusTopPx = 63)
        val with = sessionWindowKey(1080 to 2400, 0, portrait, paneBar = true, typingShort = false, statusTopPx = 63)
        // The view arrives after the first grid and the bar takes 64 px: a refit, not chrome.
        assertNotEquals(without, with)
        assertEquals(with, sessionWindowKey(1080 to 2400, 0, portrait, paneBar = true, typingShort = false, statusTopPx = 63))
    }

    @Test
    fun the_header_and_status_bar_back_after_typing_short_are_a_new_window() {
        val landscape = 2
        // The keyboard is all the way down, but the header and then the status bar are still to come back.
        val down = sessionWindowKey(2400 to 1080, 0, landscape, paneBar = false, typingShort = true, statusTopPx = 0)
        val header = sessionWindowKey(2400 to 1080, 0, landscape, paneBar = false, typingShort = false, statusTopPx = 0)
        val status = sessionWindowKey(2400 to 1080, 0, landscape, paneBar = false, typingShort = false, statusTopPx = 63)
        // Each shortens the view: a refit to the rows that fit, never rows kept from the taller view.
        assertNotEquals(down, header)
        assertNotEquals(header, status)
    }
}
