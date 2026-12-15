package io.github.erikfrish.herdline.ui.components

import kotlin.math.abs
import kotlin.math.max

/** Where one touch stands as a tab swipe. */
enum class SwipeVerdict { Pending, Swiping, Dead }

/** How long after touchdown a sideways move may still become the swipe: text selection starts later (500 ms). */
const val SWIPE_INTENT_MS = 450L

/** At most this much vertical travel per unit of horizontal one when the swipe is recognised. */
const val SWIPE_SLANT = 0.4f

/** The screen's sides this far in belong to the system's Back gesture: no swipe starts there. */
const val SWIPE_EDGE_DP = 24f

/** Past touch slop, the extra sideways travel a swipe needs. */
const val SWIPE_EXTRA_DP = 4f

/** Mostly vertical travel beyond this ends the swipe for the rest of the touch. */
const val SWIPE_VERTICAL_DP = 24f

/**
 * The one test for a sideways tab swipe, shared by every surface that hears
 * it (Chat, the cards, the bottom bar, the terminal). [travelPx] is touch slop
 * plus [SWIPE_EXTRA_DP]; [verticalPx] is [SWIPE_VERTICAL_DP]. Distances are
 * from touchdown, in px; times in ms since it.
 */
class SwipeIntent(private val travelPx: Float, private val verticalPx: Float) {
    /** Before recognition: whether a touch now [dx], [dy] from where it landed, [elapsedMs] later, is the swipe. */
    fun recognise(dx: Float, dy: Float, elapsedMs: Long): SwipeVerdict {
        val across = abs(dx)
        val down = abs(dy)
        if (down > verticalPx && down > across) return SwipeVerdict.Dead
        if (across >= travelPx) {
            return if (down <= SWIPE_SLANT * across && elapsedMs <= SWIPE_INTENT_MS) SwipeVerdict.Swiping else SwipeVerdict.Dead
        }
        return if (elapsedMs > SWIPE_INTENT_MS) SwipeVerdict.Dead else SwipeVerdict.Pending
    }

    /** After recognition: false once the touch turned mostly vertical, which retracts the swipe. */
    fun holds(dx: Float, dy: Float): Boolean = !(abs(dy) > verticalPx && abs(dy) > abs(dx))

    companion object {
        fun of(density: Float, touchSlopPx: Float) = SwipeIntent(touchSlopPx + SWIPE_EXTRA_DP * density, SWIPE_VERTICAL_DP * density)
    }
}

/** The share of the width, from the left, that belongs to the drawer's swipe; the tabs' swipe has the rest. */
const val DRAWER_ZONE = 0.35f

/**
 * Whether a touch at [x] across a window [width] px wide may start a tab swipe: only in the right
 * part of the screen, past the drawer's [DRAWER_ZONE], and not within [SWIPE_EDGE_DP] of the right
 * side or its system gesture inset ([rightInset]).
 */
fun swipeStarts(x: Float, width: Float, density: Float, rightInset: Float): Boolean =
    x >= width * DRAWER_ZONE && x <= width - max(SWIPE_EDGE_DP * density, rightInset)

/** What a recognised tab swipe tells the screen as it goes: its travel, then its release or its end without one. */
interface TabSwipeSink {
    fun drag(dx: Float)
    fun release(dx: Float, velocityX: Float)
    fun cancel()
}
