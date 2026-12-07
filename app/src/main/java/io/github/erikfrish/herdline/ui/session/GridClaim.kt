package io.github.erikfrish.herdline.ui.session

/** How long Terminal's grid must hold still (a rotation, the keyboard's animation) before the pane is claimed. */
const val GRID_CLAIM_MS = 300L

/**
 * Classic Herdr lays a pane out for whichever client last typed into or focused it, so after a desktop client
 * attached and left, a new grid from this phone (a rotation, the keyboard, a split) changes Herdr's layout but
 * not the pane's size until the user types. Focusing the pane again, as a Fit tap does, gives it this phone's
 * size. [changed] says when a settled grid calls for that: only a grid other than the one this Terminal visit
 * started with or last claimed for the same pane. The first grid of a visit, or of another pane, is only noted:
 * the pane was just opened at it. herdr-core sizes a pane for its interactive viewer and Tern for its grid
 * resize, so neither takes this (see [claimsGrid]).
 */
class GridClaim {
    private var pane: String? = null
    private var cols = 0
    private var rows = 0

    /** Whether Terminal's settled grid [cols]×[rows] on [pane] is a real change that should claim the pane. */
    fun changed(pane: String, cols: Int, rows: Int): Boolean {
        val same = this.pane == pane
        val moved = same && (this.cols != cols || this.rows != rows)
        this.pane = pane
        this.cols = cols
        this.rows = rows
        return moved
    }

    /** Terminal left the screen, or nothing is to be claimed: the next grid starts a new visit. */
    fun reset() {
        pane = null
    }
}

/** The pane a settled Terminal grid is claimed for: classic Herdr only, with Terminal shown on the desktop's pane. */
fun claimsGrid(classic: Boolean, terminalReady: Boolean, terminalShown: Boolean, desktopPane: String?): String? =
    desktopPane.takeIf { classic && terminalReady && terminalShown }
