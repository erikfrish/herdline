package io.github.erikfrish.herdline.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.components.rememberHaptics
import kotlinx.coroutines.delay

/** How long the map stays after the list stops moving. */
internal const val READING_MAP_LINGER_MS = 1_200L

internal const val READING_MAP_TAG = "reading-map"

/** The index into [userLines] (positions in `lines` of the user turns) that fraction [at] of [total] lines lands in: the last turn at or before it, else the first. */
internal fun readingMapTurn(userLines: IntArray, total: Int, at: Float): Int {
    if (userLines.isEmpty()) return -1
    val target = (at.coerceIn(0f, 1f) * total).toInt().coerceIn(0, total - 1)
    var lo = 0
    var hi = userLines.size - 1
    var best = 0
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (userLines[mid] <= target) { best = mid; lo = mid + 1 } else hi = mid - 1
    }
    return best
}

/**
 * A thin right-edge map of the conversation: a tick per user turn and the viewport. It shows while the list
 * scrolls, lingers [READING_MAP_LINGER_MS] after, and while held. Dragging it works like a scrollbar: a
 * preview names the user question under the finger, and releasing calls [onJump] with that turn's index in
 * [lines]. A drag cancelled by the system jumps nowhere. Hidden, it takes no touches, so edge swipes reach the
 * list. The system keeps its back gesture. Without motion ([motionAllowed]) it appears
 * and goes at once. Give it a strip wide enough to grab (24dp or more); ticks hug the right edge.
 */
@Composable
internal fun ReadingMap(
    lines: List<ChatLine>,
    list: LazyListState,
    colors: ChatColors,
    modifier: Modifier = Modifier,
    header: Int = 0,
    onJump: (Int) -> Unit,
) {
    val total = lines.size.coerceAtLeast(1)
    val userLines = remember(lines) {
        val out = ArrayList<Int>()
        lines.forEachIndexed { i, l -> if ((l as? ChatLine.Single)?.item is ChatItem.User) out += i }
        out.toIntArray()
    }
    var dragging by remember(list) { mutableStateOf(false) }
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> dragging = true
                is DragInteraction.Stop, is DragInteraction.Cancel -> dragging = false
            }
        }
    }
    var held by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    val moving = dragging || held || (shown && list.isScrollInProgress)
    LaunchedEffect(moving) {
        if (moving) shown = true else {
            delay(READING_MAP_LINGER_MS)
            shown = false
        }
    }
    val motion = motionAllowed()
    val haptics = rememberHaptics()
    val alpha by animateFloatAsState(
        if (shown) 1f else 0f,
        if (motion) tween(if (shown) 120 else 300) else snap(),
        label = "readingMapAlpha",
    )
    // Finger position as a fraction of the strip's height; the viewport's own while not held.
    var finger by remember { mutableFloatStateOf(0f) }
    var hitTop by remember { androidx.compose.runtime.mutableIntStateOf(0) }

    var origin by remember { mutableStateOf(Offset.Zero) }
    var stripSize by remember { mutableStateOf(IntSize.Zero) }
    val turn by remember(userLines, total) {
        derivedStateOf { if (held) readingMapTurn(userLines, total, finger) else -1 }
    }
    val currentJump by rememberUpdatedState(onJump)
    val currentUsers by rememberUpdatedState(userLines)
    val currentTotal by rememberUpdatedState(total)

    Box(
        modifier
            .testTag(READING_MAP_TAG)
            .onGloballyPositioned {
                origin = it.positionInWindow()
                stripSize = it.size
            }
            .graphicsLayer { this.alpha = alpha },
    ) {
        // Only the thumb owns a pointer target. A full-height detector would block the list below it
        // even if it never consumed a drag outside the thumb.
        if (shown) Box(
            Modifier.layout { measurable, constraints ->
                val height = constraints.maxHeight
                val first = (list.firstVisibleItemIndex - header).coerceIn(0, total - 1)
                val visible = list.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
                val span = (visible.toFloat() / total * height).coerceAtLeast(24.dp.toPx()).coerceAtMost(height.toFloat())
                val top = (first.toFloat() / total * height).coerceAtMost(height - span)
                val target = (span.toInt() + 24.dp.roundToPx()).coerceAtMost(height)
                val y = (top.toInt() - 12.dp.roundToPx()).coerceIn(0, height - target)
                val child = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(constraints.maxWidth, target))
                layout(child.width, height) {
                    hitTop = y
                    child.place(0, y)
                }
            }.pointerInput(list, haptics) {
                detectVerticalDragGestures(
                    onDragStart = { at ->
                        finger = ((hitTop + at.y) / stripSize.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                        held = true
                        haptics.hold()
                    },
                    onDragEnd = {
                        held = false
                        val i = readingMapTurn(currentUsers, currentTotal, finger)
                        if (i >= 0) currentJump(currentUsers[i])
                        else currentJump((finger * currentTotal).toInt().coerceIn(0, currentTotal - 1))
                    },
                    onDragCancel = { held = false },
                    onVerticalDrag = { change, _ ->
                        change.consume()
                        finger = ((hitTop + change.position.y) / stripSize.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                    },
                )
            },
        )
        val userTick = colors.muted.copy(alpha = 0.75f)
        val viewMark = colors.accent
        Canvas(Modifier.fillMaxSize()) {
            if (!shown && alpha == 0f) return@Canvas
            val first = (list.firstVisibleItemIndex - header).coerceIn(0, total - 1)
            val visible = list.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
            val h = size.height
            val w = size.width
            if (h <= 0f) return@Canvas
            val x = w - 6.dp.toPx()
            val track = 2.dp.toPx()
            drawLine(colors.muted.copy(alpha = 0.22f), Offset(x, 0f), Offset(x, h), track)
            // Dense histories should not turn the rail into a solid column of markers.
            val spacing = 5.dp.toPx()
            var last = -spacing
            for (idx in userLines) {
                val y = idx.toFloat() / total * h
                if (y - last < spacing) continue
                drawCircle(userTick, track * 0.8f, Offset(x, y))
                last = y
            }
            val width = if (held) 7.dp.toPx() else 4.dp.toPx()
            val span = (if (held) 38.dp.toPx() else (visible.toFloat() / total * h).coerceAtLeast(24.dp.toPx())).coerceAtMost(h)
            val top = if (held) finger * h - span / 2 else first.toFloat() / total * h
            val from = top.coerceIn(0f, h - span)
            val inset = width.coerceAtMost(span) / 2
            drawLine(viewMark, Offset(x, from + inset), Offset(x, from + span - inset), width, StrokeCap.Round)
        }
        if (held && turn >= 0) {
            val item = (lines.getOrNull(userLines[turn]) as? ChatLine.Single)?.item as? ChatItem.User
            if (item != null) {
                val marginPx = with(androidx.compose.ui.platform.LocalDensity.current) { 44.dp.roundToPx() }
                Popup(
                    popupPositionProvider = remember(origin, stripSize, finger, marginPx) {
                        object : PopupPositionProvider {
                            override fun calculatePosition(
                                anchorBounds: IntRect,
                                windowSize: IntSize,
                                layoutDirection: LayoutDirection,
                                popupContentSize: IntSize,
                            ): IntOffset {
                                val right = origin.x.toInt() + stripSize.width - marginPx
                                val x = (right - popupContentSize.width).coerceAtLeast(0)
                                val y = (origin.y + finger * stripSize.height - popupContentSize.height / 2f).toInt()
                                    .coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0))
                                return IntOffset(x, y)
                            }
                        }
                    },
                ) {
                    val shape = RoundedCornerShape(16.dp)
                    Text(
                        text = item.text.trim().lineSequence().firstOrNull { it.isNotBlank() }.orEmpty(),
                        color = colors.text,
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .widthIn(max = 240.dp)
                            .background(colors.surf, shape)
                            .border(1.dp, colors.border, shape)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}
