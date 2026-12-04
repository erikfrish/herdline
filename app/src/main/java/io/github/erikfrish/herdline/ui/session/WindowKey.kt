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

/**
 * What the session header still carries. Beside an open sidebar, the sidebar
 * is the one tab switcher and its own collapse control the way back: the
 * header drops ←, the ▾ and the tab strip; folded, they return.
 */
internal data class HeaderChrome(val up: Boolean, val tabStrip: Boolean, val placeChevron: Boolean)

internal fun headerChrome(wide: Boolean, sidebarOpen: Boolean, tabStripSetting: Boolean): HeaderChrome {
    val sidebarSwitches = wide && sidebarOpen
    return HeaderChrome(up = !sidebarSwitches, tabStrip = tabStripSetting && !sidebarSwitches, placeChevron = !sidebarSwitches)
}

/**
 * What TerminalView takes as its window (its `windowKey`): a new key refits
 * the grid to the view, while any other height change is transient chrome and
 * keeps the grid's rows. The pane bar is in it (OBS-Z1): it stays while the
 * tab is split, and kept rows under it would hide Herdr's top row. Nothing
 * here depends on the grid, so the refit it asks for cannot change it.
 */
internal fun sessionWindowKey(windowPx: Pair<Int, Int>, imeBottomPx: Int, orientation: Int, paneBar: Boolean): List<Any> =
    listOf(windowPx, imeBottomPx, orientation, paneBar)
