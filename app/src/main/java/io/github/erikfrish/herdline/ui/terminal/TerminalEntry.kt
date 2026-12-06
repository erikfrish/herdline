package io.github.erikfrish.herdline.ui.terminal

/**
 * Keeps Terminal blank while it comes on screen until the program has
 * repainted at the grid this view reported, so a frame of the host's old
 * size is never drawn and then redrawn at the new one. [enter] closes it;
 * nothing counts until the layout settled ([settled]), after which frames at
 * the grid ([frame]) open it once they have been quiet for [QUIET_MS], and
 * [HOLD_MS] after the settle it opens whatever came, so a grid no frame ever
 * matches cannot leave the terminal blank.
 */
internal class EnterQuiet {
    var closed = false
        private set
    private var settled = false
    private var holdUntil = 0L
    private var quietUntil = NEVER

    fun enter() {
        closed = true
        settled = false
        quietUntil = NEVER
    }

    /** The layout settled and its grid was reported; [atGrid]: the frame already shown is at that grid. */
    fun settled(nowMs: Long, atGrid: Boolean) {
        if (!closed) return
        settled = true
        holdUntil = nowMs + HOLD_MS
        quietUntil = if (atGrid) nowMs + QUIET_MS else NEVER
    }

    /** A new frame came; one at the reported grid restarts the quiet period. */
    fun frame(nowMs: Long, atGrid: Boolean) {
        if (closed && settled && atGrid) quietUntil = nowMs + QUIET_MS
    }

    fun due(nowMs: Long): Boolean = closed && settled && (nowMs >= holdUntil || nowMs >= quietUntil)

    /** Milliseconds until [due] could hold if no frame comes. */
    fun wait(nowMs: Long): Long = (minOf(holdUntil, quietUntil) - nowMs).coerceAtLeast(1L)

    fun open() {
        closed = false
    }

    companion object {
        const val HOLD_MS = 800L

        /** Frames at the reported grid this long apart: the program has repainted at it. */
        const val QUIET_MS = 120L
        private const val NEVER = Long.MAX_VALUE
    }
}

/**
 * The last frame a previous view of this session drew, shown untouched while
 * this view has none of its own to draw yet, so a reconnect keeps the screen
 * instead of blinking between it and a blank one. Once the view drew its own
 * frame the held one is gone for good.
 */
internal class HeldFrame<F : Any> {
    private var drewOwn = false
    var frame: F? = null
        private set

    /** Holds [value] (null drops it); false when nothing changed, as after the view drew its own frame. */
    fun hold(value: F?): Boolean {
        if (value === frame || (value != null && drewOwn)) return false
        frame = value
        return true
    }

    /** What a draw shows: [own], the view's frame when it may draw it, else the held one; null is the background. */
    fun shown(own: F?): F? {
        if (own == null) return frame
        drewOwn = true
        frame = null
        return own
    }
}
