package io.github.erikfrish.herdline.ui.nodes

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.drag as follow
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.ui.components.glide
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** [ids] with [id] moved [by] places (-1 up, 1 down); unchanged when it is already at that end. */
internal fun moved(ids: List<String>, id: String, by: Int): List<String> {
    val from = ids.indexOf(id)
    val to = from + by
    if (from < 0 || to !in ids.indices) return ids
    return ids.toMutableList().apply { add(to, removeAt(from)) }
}

/**
 * A host card being dragged to a new place among the cards of its group in [list]. The card stays under the finger
 * while the others move out of its way; [arranged] is its group as arranged so far, handed to [onDrop] when the finger
 * lifts. Near an edge of the list the list scrolls, as long as the card can still move that way.
 */
@Stable
internal class HostDrag(
    private val list: LazyListState,
    private val scope: CoroutineScope,
    /** Pixels the list scrolls per frame at most while the card is held at its edge. */
    private val edgeSpeed: Float,
    private val motion: () -> Boolean,
    private val onSwap: () -> Unit,
    private val onDrop: (List<String>) -> Unit,
) {
    /** The card under the finger; null when none is. */
    var key by mutableStateOf<String?>(null)
        private set
    var arranged by mutableStateOf<List<String>>(emptyList())
        private set

    /** Where the card was laid out when picked up, the finger's height on screen then, and how far it moved since. */
    private var picked by mutableIntStateOf(0)
    private var startY = 0f
    private var delta by mutableFloatStateOf(0f)

    /** The card just dropped, gliding from where the finger left it into its place. */
    var settling by mutableStateOf<String?>(null)
        private set
    private val settle = Animatable(0f)
    private var scroller: Job? = null

    private fun item(id: String?): LazyListItemInfo? = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }

    /** How far the card [id] is drawn from where it is laid out. */
    fun offsetOf(id: String): Float = when (id) {
        key -> item(id)?.let { picked + delta - it.offset } ?: 0f
        settling -> settle.value
        else -> 0f
    }

    /** Picks up card [id] of [group] (its ids in order) with the finger at height [y] on screen; a card alone stays. */
    fun start(id: String, group: List<String>, y: Float) {
        if (group.size < 2) return
        val item = item(id) ?: return
        settling = null
        key = id
        arranged = group
        picked = item.offset
        startY = y
        delta = 0f
        scroller = scope.launch {
            while (isActive) {
                withFrameNanos {}
                val speed = edgeScroll()
                if (speed != 0f) {
                    list.scrollBy(speed)
                    swap()
                }
            }
        }
    }

    /** The finger is at height [y] on screen. */
    fun moveTo(y: Float) {
        if (key == null) return
        delta = y - startY
        swap()
    }

    /** The finger lifted, or the gesture was taken away: the card keeps the place it was moved to. */
    fun end() {
        val id = key ?: return
        scroller?.cancel()
        val from = offsetOf(id)
        key = null
        onDrop(arranged)
        if (!motion() || from == 0f) return
        settling = id
        scope.launch {
            settle.snapTo(from)
            settle.animateTo(0f, glide())
            if (settling == id) settling = null
        }
    }

    /** The card trades places with the neighbour its middle is over, if that one is of its group. */
    private fun swap() {
        val id = key ?: return
        val item = item(id) ?: return
        val middle = (picked + delta + item.size / 2f).toInt()
        val target = list.layoutInfo.visibleItemsInfo.firstOrNull {
            it.key != id && it.key in arranged && middle in it.offset until it.offset + it.size
        } ?: return
        // The list holds its scroll on the first visible item: moving that item would scroll the list with it.
        if (item.index == list.firstVisibleItemIndex || target.index == list.firstVisibleItemIndex) {
            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        }
        arranged = moved(arranged, id, arranged.indexOf(target.key) - arranged.indexOf(id))
        onSwap()
    }

    /** How fast the list scrolls with the card held at its edge: negative up, positive down, 0 away from both. */
    private fun edgeScroll(): Float {
        val id = key ?: return 0f
        val item = item(id) ?: return 0f
        val info = list.layoutInfo
        val top = picked + delta
        val bottom = top + item.size
        val zone = item.size / 2f
        val start = info.viewportStartOffset + info.beforeContentPadding
        val end = info.viewportEndOffset - info.afterContentPadding
        val index = arranged.indexOf(id)
        return when {
            top < start + zone && index > 0 -> -edgeSpeed * ((start + zone - top) / zone).coerceAtMost(1f)
            bottom > end - zone && index < arranged.lastIndex -> edgeSpeed * ((bottom - end + zone) / zone).coerceAtMost(1f)
            else -> 0f
        }
    }
}

/**
 * Drags the card [id] of [group] with [drag]: from a [handle] at once, otherwise after a long press, which calls
 * [onStill] when the finger lifts without having moved. [onPicked] says when the card is picked up. The finger is
 * followed on screen, not on the card, which moves under it. A card already held, from its handle, is left to it.
 */
internal fun Modifier.reorderable(
    drag: HostDrag,
    id: String,
    group: List<String>,
    handle: Boolean,
    onPicked: () -> Unit,
    onStill: () -> Unit = {},
): Modifier = composed {
    val where = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val ids by rememberUpdatedState(group)
    val picked by rememberUpdatedState(onPicked)
    val still by rememberUpdatedState(onStill)
    onPlaced { where[0] = it }.pointerInput(drag, id, handle) {
        fun onScreen(at: Offset): Offset? = where[0]?.takeIf { it.isAttached }?.localToRoot(at)
        var mine = false
        var from = Offset.Zero
        var travelled = 0f
        fun begin(at: Offset) {
            mine = drag.key == null
            if (!mine) return
            travelled = 0f
            picked()
            onScreen(at)?.let {
                from = it
                drag.start(id, ids, it.y)
            }
        }
        fun move(change: PointerInputChange) {
            if (!mine) return
            change.consume()
            onScreen(change.position)?.let {
                travelled = maxOf(travelled, (it - from).getDistance())
                drag.moveTo(it.y)
            }
        }
        fun finish(lifted: Boolean) {
            if (!mine) return
            mine = false
            if (lifted && travelled < viewConfiguration.touchSlop) still()
            drag.end()
        }
        if (handle) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                begin(down.position)
                var lifted = false
                try {
                    lifted = follow(down.id, ::move)
                    currentEvent.changes.forEach { if (it.changedToUp()) it.consume() }
                } finally {
                    // A handle has no menu: lifting it is never "still".
                    travelled = Float.MAX_VALUE
                    finish(lifted)
                }
            }
        } else {
            detectDragGesturesAfterLongPress(
                onDragStart = ::begin,
                onDragEnd = { finish(lifted = true) },
                onDragCancel = { finish(lifted = false) },
                onDrag = { change, _ -> move(change) },
            )
        }
    }
}

/**
 * Material Symbols drag_handle. The path data is copied from material-icons-extended (Icons.Filled.DragHandle,
 * Copyright The Android Open Source Project, Apache-2.0), as SymbolIcons.kt does.
 */
internal val DragHandleIcon: ImageVector by lazy {
    ImageVector.Builder(name = "DragHandle", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(pathData = addPathNodes("M20,9H4v2h16V9zM4,15h16v-2H4V15z"), fill = SolidColor(Color.Black))
        .build()
}
