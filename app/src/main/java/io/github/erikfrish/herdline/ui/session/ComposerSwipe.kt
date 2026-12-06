package io.github.erikfrish.herdline.ui.session

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.min

/** What a finished drag on the composer bar does. */
internal enum class BarSwipe { Spring, Previous, Next }

/** The share of the bar's width a drag must cover to switch tabs. */
internal const val BAR_SWIPE_COMMIT = 0.35f

/** Speed in px/s that switches tabs from a shorter flick. */
internal const val BAR_SWIPE_FLICK = 1200f

/** How long a committed swipe takes to leave the bar. */
private const val BAR_SWIPE_OUT_MS = 120

/** Longest a committed swipe waits off-screen for the tab to change. */
private const val BAR_SWIPE_HOLD_MS = 3000L

/** Past the end of the tabs the bar follows the finger this much. */
private const val RUBBER = 0.2f

/**
 * Whether a drag of [dx] px at [velocity] px/s on a bar [width] px wide switches tabs; a missing neighbour
 * springs back. A drag to the right shows the previous tab.
 */
internal fun barSwipeOutcome(dx: Float, velocity: Float, width: Float, hasPrevious: Boolean, hasNext: Boolean): BarSwipe {
    if (width <= 0f) return BarSwipe.Spring
    val far = abs(dx) >= width * BAR_SWIPE_COMMIT
    val flick = abs(velocity) >= BAR_SWIPE_FLICK && abs(dx) > 0f && (velocity > 0f) == (dx > 0f)
    if (!far && !flick) return BarSwipe.Spring
    return when {
        dx > 0f && hasPrevious -> BarSwipe.Previous
        dx < 0f && hasNext -> BarSwipe.Next
        else -> BarSwipe.Spring
    }
}

/**
 * A browser-style swipe on the bottom bar: the bar follows the finger sideways with the neighbouring tab's name
 * showing in the space it leaves; past a third of its width (or on a flick) the tab changes, else it springs
 * back. The drag locks to the horizontal only when it clearly is one (past touch slop and twice as far across as
 * down), so vertical drags, taps and long presses are untouched; a drag a child already consumed (text selection,
 * the field's cursor) is left alone, and so is a touch that starts inside the system gesture inset, which is the
 * system Back gesture's. A committed swipe waits off-screen until [current] (the shown tab's id) changes: names
 * cannot tell two tabs of the same title apart.
 */
internal fun Modifier.composerSwipe(
    enabled: Boolean,
    current: String?,
    previous: String?,
    next: String?,
    onStep: (Int) -> Unit,
): Modifier = composed {
    val currentNow by rememberUpdatedState(current)
    val enabledNow by rememberUpdatedState(enabled)
    val previousNow by rememberUpdatedState(previous)
    val nextNow by rememberUpdatedState(next)
    val stepNow by rememberUpdatedState(onStep)
    var drag by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val inset = WindowInsets.systemGestures
    val left = inset.getLeft(density, direction)
    val right = inset.getRight(density, direction)
    val style = MaterialTheme.typography.titleSmall
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    this
        .pointerInput(Unit) {
            val slop = viewConfiguration.touchSlop
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = true, pass = PointerEventPass.Initial)
                if (!enabledNow || down.position.x < left || down.position.x > size.width - right) return@awaitEachGesture
                val tracker = VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)
                var locked = false
                while (true) {
                    // After the children: whatever they consumed is theirs.
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                    if (event.changes.size > 1 || (!locked && change.isConsumed)) return@awaitEachGesture
                    val dx = change.position.x - down.position.x
                    val dy = change.position.y - down.position.y
                    if (!locked) {
                        if (abs(dy) >= slop && abs(dy) >= abs(dx)) return@awaitEachGesture
                        if (abs(dx) >= slop && abs(dx) >= 2 * abs(dy)) locked = true else if (!change.pressed) return@awaitEachGesture
                    }
                    if (locked) {
                        tracker.addPosition(change.uptimeMillis, change.position)
                        change.consume()
                        val room = (dx > 0f && previousNow != null) || (dx < 0f && nextNow != null)
                        drag = if (room) dx else dx * RUBBER
                        if (!change.pressed) {
                            val outcome = barSwipeOutcome(dx, tracker.calculateVelocity().x, size.width.toFloat(), previousNow != null, nextNow != null)
                            when (outcome) {
                                BarSwipe.Spring -> scope.launch {
                                    animate(drag, 0f, animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium)) { v, _ -> drag = v }
                                }
                                else -> {
                                  // Out to the edge, the new tab's name filling the bar, and held there until the
                                  // tab has changed; a step that never lands springs back.
                                  val width = size.width.toFloat()
                                  val before = currentNow
                                  scope.launch {
                                    animate(drag, if (outcome == BarSwipe.Next) -width else width, animationSpec = tween(BAR_SWIPE_OUT_MS)) { v, _ -> drag = v }
                                    stepNow(if (outcome == BarSwipe.Next) 1 else -1)
                                    if (changesWithin(BAR_SWIPE_HOLD_MS, before) { currentNow }) drag = 0f
                                    else animate(drag, 0f, animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium)) { v, _ -> drag = v }
                                  }
                                }
                            }
                            return@awaitEachGesture
                        }
                    }
                }
            }
        }
        .drawWithContent {
            val shift = drag
            val name = if (shift > 0f) previousNow else if (shift < 0f) nextNow else null
            if (name != null) {
                val gap = abs(shift)
                val text = measurer.measure(
                    name, style.copy(color = ink.copy(alpha = min(1f, gap / size.width * 3f))),
                    overflow = TextOverflow.Ellipsis, maxLines = 1,
                    constraints = Constraints(maxWidth = (size.width * 0.6f).toInt().coerceAtLeast(1)),
                )
                val center = if (shift > 0f) gap / 2f else size.width - gap / 2f
                drawText(text, topLeft = Offset(center - text.size.width / 2f, (size.height - text.size.height) / 2f))
            }
            translate(left = shift) { this@drawWithContent.drawContent() }
        }
}

/** Whether [read] moves off [from] within [timeout] ms. */
private suspend fun <T> changesWithin(timeout: Long, from: T, read: () -> T): Boolean =
    withTimeoutOrNull(timeout) { snapshotFlow(read).first { it != from } } != null
