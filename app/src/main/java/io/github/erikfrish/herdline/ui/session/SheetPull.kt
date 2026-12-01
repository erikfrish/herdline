package io.github.erikfrish.herdline.ui.session

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * A sheet whose own drag is off (its list scrolls instead) still closes from
 * its top: a downward drag that starts within [zone] of the top moves the
 * content with the finger and, past [threshold] or on a downward fling, calls
 * [onDismiss]; short of that it springs back. A drag that starts lower is
 * the list's, and a tap anywhere is still a tap: nothing is taken before the
 * touch slop.
 *
 * Read on the Initial pass, ahead of the list: the header may be the list's
 * own sticky item, whose scroll would otherwise take the drag first. The drag
 * is read outside the layer it moves, or the finger would stay put relative
 * to the content.
 */
internal fun Modifier.pullToDismiss(onDismiss: () -> Unit, zone: Dp = 96.dp, threshold: Dp = 120.dp): Modifier = composed {
    var pull by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val tick = io.github.erikfrish.herdline.ui.components.rememberTick()
    pointerInput(Unit) {
        val top = zone.toPx()
        val far = threshold.toPx()
        val flick = 1500.dp.toPx()
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.position.y > top) return@awaitEachGesture
            val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
            // Before the slop: nothing is taken, so a tap or an upward drag stays the content's.
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                    ?: return@awaitEachGesture
                if (!change.pressed || change.isConsumed) return@awaitEachGesture
                val dy = change.position.y - down.position.y
                if (dy < -slop) return@awaitEachGesture
                if (dy > slop) {
                    change.consume()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    pull = dy - slop
                    break
                }
            }
            var dragged = pull
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                dragged = (change.position.y - down.position.y - slop).coerceAtLeast(0f)
                pull = dragged
                tracker.addPosition(change.uptimeMillis, change.position)
                change.consume()
            }
            if (dragged > far || tracker.calculateVelocity().y > flick) {
                tick()
                dismiss()
            } else {
                scope.launch { animate(pull, 0f) { value, _ -> pull = value } }
            }
        }
    }.graphicsLayer { translationY = pull }
}
