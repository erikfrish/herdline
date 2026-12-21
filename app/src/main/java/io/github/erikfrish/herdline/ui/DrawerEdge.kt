package io.github.erikfrish.herdline.ui

import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material3.DrawerValue
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** Release speed in dp/s that settles the drawer the way it was flung, however far it came. */
internal const val DRAWER_FLING_DP = 400f

/** Delay (ms) before a press starting near the system Back edge can claim the drawer drag, giving SystemUI time to take Back first. */
internal const val BACK_EDGE_GUARD_MS = 250L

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
 * release speed in px/s (0 when the gesture is cut short, also when the detector itself goes away mid-drag: a
 * rotation, an inset change, the screen leaving), so a started drag always ends. [active] is read at each press.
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
        val guardBand = from + 12.dp.toPx()
        if (!active() || down.position.x < from || down.position.x > from + band.toPx() || down.position.y < top.toPx()) return@awaitEachGesture
        val nearBackEdge = down.position.x < guardBand
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var locked = false
        var ended = false
        var last = down.position.x
        try {
            while (true) {
                // Before locking, watch Final so horizontally scrollable blocks (code, diff, tables) claim the drag first.
                // Once locked, switch to Initial so children never see the drawer's moves.
                val event = awaitPointerEvent(if (locked) PointerEventPass.Initial else PointerEventPass.Final)
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change == null || event.changes.size > 1) return@awaitEachGesture
                if (!locked) {
                    if (!change.pressed || change.isConsumed) return@awaitEachGesture
                    val dx = change.position.x - down.position.x
                    val dy = change.position.y - down.position.y
                    if (abs(dy) >= slop && abs(dy) >= abs(dx)) return@awaitEachGesture
                    if (dx <= -slop) return@awaitEachGesture
                    if (dx < slop || dx < 2 * abs(dy)) continue
                    if (nearBackEdge && change.uptimeMillis - down.uptimeMillis < BACK_EDGE_GUARD_MS) continue
                    locked = true
                    onStart()
                }
                tracker.addPosition(change.uptimeMillis, change.position)
                onDrag(change.position.x - last)
                last = change.position.x
                change.consume()
                if (!change.pressed) {
                    ended = true
                    onEnd(tracker.calculateVelocity().x)
                    return@awaitEachGesture
                }
            }
        } finally {
            // Cut short (a second finger, a lost pointer) or cancelled: the drawer settles, never stays half open.
            if (locked && !ended) onEnd(0f)
        }
    }
}

/**
 * Moves a Material drawer by the edge swipe through its own drag state ([DrawerDrag]): one drag under the
 * drawer's mutex from [start] to [end], so the finger takes over from an open or close animation still running
 * instead of fighting it frame by frame, and each step lands in order. [end] settles the drawer by
 * [drawerSettlesOpen], through [settle] (open or close), once every step has been applied.
 */
internal class DrawerFollow(
    private val scope: CoroutineScope,
    private val state: () -> AnchoredDraggableState<DrawerValue>,
    private val settle: suspend (open: Boolean) -> Unit,
) {
    private var steps: Channel<Float>? = null
    private var drag: Job? = null

    fun start() {
        steps?.close()
        val inbox = Channel<Float>(Channel.UNLIMITED)
        steps = inbox
        val drawer = state()
        drag = scope.launch {
            drawer.anchoredDrag { anchors ->
                for (delta in inbox) {
                    val from = drawer.offset.takeUnless { it.isNaN() } ?: continue
                    dragTo((from + delta).coerceIn(anchors.minPosition(), anchors.maxPosition()), 0f)
                }
            }
        }
    }

    fun drag(delta: Float) {
        steps?.trySend(delta)
    }

    /** The finger let go at [velocityDp] dp/s (positive opens), or the drag was cut short (0). */
    fun end(velocityDp: Float) {
        val inbox = steps ?: return
        steps = null
        inbox.close()
        val running = drag
        scope.launch {
            running?.join()
            val drawer = state()
            settle(drawerSettlesOpen(drawer.progress(DrawerValue.Closed, DrawerValue.Open), velocityDp))
        }
    }
}
