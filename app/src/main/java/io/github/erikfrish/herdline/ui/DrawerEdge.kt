package io.github.erikfrish.herdline.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.Dp
import kotlin.math.abs

/** Release speed in dp/s that settles the drawer the way it was flung, however far it came. */
internal const val DRAWER_FLING_DP = 400f

/** Whether a drawer let go at [progress] (0 closed, 1 open) and [velocityDp] dp/s (positive opens) settles open. */
internal fun drawerSettlesOpen(progress: Float, velocityDp: Float): Boolean = when {
    velocityDp >= DRAWER_FLING_DP -> true
    velocityDp <= -DRAWER_FLING_DP -> false
    else -> progress >= 0.5f
}

/**
 * The drawer's edge swipe, watched on the session itself instead of on a strip drawn over it. A press that starts
 * in the [band] just right of [edge] (where the system's Back zone ends) and below [top] stays with whatever is under
 * it, the composer's +, Esc, a tab chip, the terminal, until it is clearly a rightward drag; a press inside the
 * system zone is never looked at, so Back keeps it. From then on the drag is the drawer's and the content's press is
 * cancelled: [onStart] once, [onDrag] with each step in px so the drawer follows the finger, and [onEnd] with the
 * release speed in px/s (0 when the gesture is cut short). [active] is read at each press.
 */
internal fun Modifier.drawerEdge(
    active: () -> Boolean,
    edge: Dp,
    band: Dp,
    top: Dp,
    onStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onEnd: (Float) -> Unit,
): Modifier = pointerInput(edge, band, top) {
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        // Before the children see it: once the drag is the drawer's, they never get its moves.
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val from = edge.toPx()
        if (!active() || down.position.x < from || down.position.x > from + band.toPx() || down.position.y < top.toPx()) return@awaitEachGesture
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var locked = false
        var last = down.position.x
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id }
            if (change == null || event.changes.size > 1) {
                if (locked) onEnd(0f)
                return@awaitEachGesture
            }
            if (!locked) {
                if (!change.pressed) return@awaitEachGesture
                val dx = change.position.x - down.position.x
                val dy = change.position.y - down.position.y
                if (abs(dy) >= slop && abs(dy) >= abs(dx)) return@awaitEachGesture
                if (dx <= -slop) return@awaitEachGesture
                if (dx < slop || dx < 2 * abs(dy)) continue
                locked = true
                onStart()
            }
            tracker.addPosition(change.uptimeMillis, change.position)
            onDrag(change.position.x - last)
            last = change.position.x
            change.consume()
            if (!change.pressed) {
                onEnd(tracker.calculateVelocity().x)
                return@awaitEachGesture
            }
        }
    }
}
