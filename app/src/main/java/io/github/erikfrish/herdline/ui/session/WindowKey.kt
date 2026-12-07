package io.github.erikfrish.herdline.ui.session

/**
 * Whether the pane bar is under the tab row: not while typing in a short
 * window, only with a view and a tab ([tabPanes], that tab's pane count, null
 * without them), and then for a split tab (its pane chips), or on a wide
 * window in Terminal ([chatMode] false), where it is also the pane toolbar.
 * Chat has no toolbar: its Split and Zoom live in the header ⋮.
 */
internal fun paneBarShown(typingShort: Boolean, tabPanes: Int?, wide: Boolean, chatMode: Boolean): Boolean =
    !typingShort && tabPanes != null && (tabPanes > 1 || (wide && !chatMode))

/** The widest Chat column on a wide window: transcript, reply menus and composer share it, centered. */
internal const val CHAT_COLUMN_DP = 720

/** What the stacked composer takes of it: its 12 dp side padding lines the field up with the transcript's 16 dp gutters. */
internal const val CHAT_COMPOSER_COLUMN_DP = CHAT_COLUMN_DP - 8

/** The transcript's prose width in that column: its 16 dp gutters each side. */
internal const val CHAT_PROSE_WIDE_DP = CHAT_COLUMN_DP - 32

/** A pane the drawer asked the session on screen to go to; [tab] when it was picked as a tab. */
data class PaneRequest(val pane: String, val tab: String?, val seq: Int)

/**
 * What TerminalView takes as its window (its `windowKey`): a new key refits
 * the grid to the view, while any other height change is transient chrome and
 * keeps the grid's rows. The pane bar is in it (OBS-Z1): it stays while the
 * tab is split, and kept rows under it would hide Herdr's top row. So are the
 * header and the status bar a short window hides while typing ([typingShort],
 * [statusTopPx]): both come back after the keyboard is down, the status bar
 * a few frames later, and rows kept from the taller view would cut off the
 * grid's top row. Nothing here depends on the grid, so the refit it asks for
 * cannot change it.
 */
internal fun sessionWindowKey(
    windowPx: Pair<Int, Int>,
    imeBottomPx: Int,
    orientation: Int,
    paneBar: Boolean,
    typingShort: Boolean,
    statusTopPx: Int,
): List<Any> = listOf(windowPx, imeBottomPx, orientation, paneBar, typingShort, statusTopPx)
