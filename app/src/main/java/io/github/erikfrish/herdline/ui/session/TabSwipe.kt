package io.github.erikfrish.herdline.ui.session

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Tab
import io.github.erikfrish.herdline.ui.EDGE_SWIPE_DP
import io.github.erikfrish.herdline.core.tabTitle
import io.github.erikfrish.herdline.ui.components.EmphasizedDecelerate
import io.github.erikfrish.herdline.ui.components.Haptics
import io.github.erikfrish.herdline.ui.components.StatusGlyph
import io.github.erikfrish.herdline.ui.components.SwipeIntent
import io.github.erikfrish.herdline.ui.components.SwipeVerdict
import io.github.erikfrish.herdline.ui.components.TabSwipeSink
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.components.statusSpoken
import io.github.erikfrish.herdline.ui.components.swipeStarts
import kotlin.math.abs
import kotlin.math.sign
import androidx.compose.ui.unit.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Sideways travel, in dp, past which a let-go opens the neighbour: the peek arms. */
internal const val PEEK_COMMIT_DP = 64f

/** A fling carries on for this share of a second of its speed before the commit is judged. */
internal const val FLING_PROJECTION = 0.25f

/** How long a committed swipe waits for its tab before the slide-in no longer belongs to it. */
internal const val LANDING_MS = 3_000L

/** The card's and the slide-in's time: Motion's standard 200 ms. */
private const val PEEK_MS = 200

/** The card is all in at this many commit distances, so it moves faster than the finger. */
private const val REVEAL_AT = 1.5f

/** Past the walk's end the pill is pulled in against this rubber band. */
private const val RUBBER = 0.3f
private const val RUBBER_REACH_DP = 48f

/** Where the end pill waits outside its spot. */
private const val PILL_WAIT_DP = 16f

/**
 * Where a released swipe goes: 1 the next tab, -1 the previous, 0 nowhere. Physical: a drag to the left
 * ([dx] < 0) shows the next tab whatever the layout direction. The release is projected forward by
 * [FLING_PROJECTION] of its [velocityX] (px/s); a fling back against the drag goes nowhere.
 */
internal fun swipeStep(dx: Float, velocityX: Float, commitPx: Float): Int {
    if (dx == 0f) return 0
    val projected = dx + velocityX * FLING_PROJECTION
    if (abs(projected) < commitPx || (projected > 0f) != (dx > 0f)) return 0
    return if (dx < 0f) 1 else -1
}

/** The tab a drag of [dx] points at: 1 next, -1 previous, 0 none yet. */
internal fun stepOf(dx: Float): Int = if (dx < 0f) 1 else if (dx > 0f) -1 else 0

/** [distance] pulled against a rubber band that never gives more than [reach]. */
internal fun rubber(distance: Float, reach: Float, constant: Float = RUBBER): Float =
    if (distance <= 0f || reach <= 0f) 0f else reach * (1f - 1f / (distance * constant / reach + 1f))

/** "12s", "4m", "2h", "3d": how long a tab has been in its state, short enough for the card. */
internal fun inStateText(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "${s}s"
        s < 3600 -> "${s / 60}m"
        s < 86_400 -> "${s / 3600}h"
        else -> "${s / 86_400}d"
    }
}

/** A tab's status and since when this screen has seen it in it ([StatusClock]). */
internal data class StatusSince(val status: AgentStatus, val since: Long)

/**
 * Since when each tab of [tabs] has been in its status, from [before]: a tab whose status changed (or
 * that is new) starts at [now], one that kept it keeps its time. Tabs gone are dropped.
 */
internal fun statusClock(before: Map<String, StatusSince>, tabs: List<Tab>, now: Long): Map<String, StatusSince> =
    tabs.associate { tab ->
        val was = before[tab.id]
        tab.id to if (was != null && was.status == tab.status) was else StatusSince(tab.status, now)
    }

/** One neighbour as the peek card says it. */
internal data class TabPeek(
    val title: String,
    val status: AgentStatus,
    /** What its agent last said or asks; null when it has none. */
    val says: String?,
    val host: String,
    /** How long it has been in [status]; null when this screen has not seen it change. */
    val inStateMs: Long?,
    /** Its place in the walk, from 1, and the walk's length. */
    val position: Int,
    val count: Int,
)

/**
 * The tab [step] away from [current] in [tabs] (the tab strip's order), as the card shows it; null at an
 * end of the walk. [clock] says how long each has been in its state at [now].
 */
internal fun tabPeek(view: ShellView, tabs: List<Tab>, current: String?, step: Int, host: String, clock: Map<String, StatusSince>, now: Long): TabPeek? {
    val at = tabs.indexOfFirst { it.id == current }
    if (at < 0) return null
    val tab = tabs.getOrNull(at + step) ?: return null
    val agents = view.agents.filter { it.tab == tab.id }
    // The agent that wants the person speaks for the tab, then any with something to say.
    val says = (agents.filter { it.status == AgentStatus.Blocked } + agents).firstNotNullOfOrNull { it.title?.takeIf(String::isNotBlank) }
    val since = clock[tab.id]?.takeIf { it.status == tab.status }?.since
    return TabPeek(view.tabTitle(tab.id), tab.status, says, host, since?.let { now - it }, at + step + 1, tabs.size)
}

/** Tabs of [tabs] other than [current] whose agents work: "All caught up · N working". */
internal fun othersWorking(tabs: List<Tab>, current: String?): Int = tabs.count { it.id != current && it.status == AgentStatus.Working }

/**
 * The side a tab chosen in [order] (the host's tabs, workspace by workspace) comes in from: 1 when it sits
 * after the shown one, -1 before it, however far; 0 for the same tab or one [order] lacks (another host, a
 * cold open), which do not slide.
 */
internal fun landingStep(order: List<String>, from: String?, to: String): Int {
    val a = order.indexOf(from ?: return 0)
    val b = order.indexOf(to)
    return if (a < 0 || b < 0) 0 else (b - a).sign
}

/**
 * The tab swipe as the screen shows it: the finger's travel ([drag]), whether a let-go now opens the
 * neighbour ([armed]), and a committed step waiting for its tab ([takeLanding]). Every surface's swipe
 * ([tabSwipe], the terminal's own) reports here, so one card answers them all. [has] says whether a
 * step has a tab; [onStep] takes it. Ticks: each armed flip, and a let-go with no tab that way.
 */
@Stable
internal class TabSwipeState(
    private val scope: CoroutineScope,
    private val tick: () -> Unit,
    private val commitPx: Float,
    private val clock: () -> Long,
) : TabSwipeSink {
    var has: (Int) -> Boolean = { false }
    var onStep: (Int) -> Unit = {}

    var drag by mutableFloatStateOf(0f)
        private set
    var armed by mutableStateOf(false)
        private set

    /** The card's own alpha: 1 while it follows the finger, faded out after a commit. */
    var fade by mutableFloatStateOf(1f)
        private set

    /** A committed swipe's card is fading: it keeps saying the tab it opened, not that tab's own neighbour. */
    var committing by mutableStateOf(false)
        private set

    /**
     * How far the strip's underline leans toward the neighbour the finger pulls in (I1): a signed share,
     * positive toward the next tab, of [LEAN_SHARE] of the way; none once a swipe has committed.
     */
    val lean: Float get() = if (committing || !has(stepOf(drag))) 0f else leanOf(drag, commitPx)

    private var landing = 0
    private var landingAt = 0L
    private var settle: Job? = null

    override fun drag(dx: Float) {
        settle?.cancel()
        fade = 1f
        committing = false
        drag = dx
        val now = has(stepOf(dx)) && abs(dx) >= commitPx
        if (now != armed) {
            armed = now
            tick()
        }
    }

    override fun release(dx: Float, velocityX: Float) {
        armed = false
        val step = swipeStep(dx, velocityX, commitPx)
        if (step != 0 && has(step)) {
            land(step)
            onStep(step)
            committing = true
            settle = scope.launch {
                Animatable(1f).animateTo(0f, tween(PEEK_MS)) { fade = value }
                drag = 0f
                fade = 1f
                committing = false
            }
        } else {
            if (!has(stepOf(dx))) tick()
            springBack()
        }
    }

    override fun cancel() {
        armed = false
        springBack()
    }

    private fun springBack() {
        settle?.cancel()
        val from = drag
        settle = scope.launch {
            // Critically damped: back without a wobble.
            Animatable(from).animateTo(0f, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 420f, visibilityThreshold = 0.5f)) { drag = value }
        }
    }

    /** A tab change of [step] (its sign: the side the new tab sits on) is on its way; 0 is none. */
    fun land(step: Int) {
        if (step == 0) return
        landing = step
        landingAt = clock()
    }

    /** The step of the last tab change ([land]: a swipe, a tap, the drawer), once, when its tab has come; 0 for none. */
    fun takeLanding(): Int {
        val step = landing.takeIf { clock() - landingAt <= LANDING_MS } ?: 0
        landing = 0
        return step
    }
}

/** The most the strip's underline leans toward a neighbour while a swipe drags, a share of the way there. */
internal const val LEAN_SHARE = 0.3f

/** The underline's lean for a drag of [dx]: `min(|dx| / commit, 1) × 30%`, toward the tab the drag pulls in (+1 next). */
internal fun leanOf(dx: Float, commitPx: Float): Float = stepOf(dx) * (abs(dx) / commitPx).coerceAtMost(1f) * LEAN_SHARE

@Composable
internal fun rememberTabSwipeState(haptics: Haptics): TabSwipeState {
    val scope = rememberCoroutineScope()
    val commit = with(LocalDensity.current) { PEEK_COMMIT_DP.dp.toPx() }
    return remember(scope, haptics, commit) { TabSwipeState(scope, haptics::tick, commit, android.os.SystemClock::uptimeMillis) }
}

/**
 * Hears the tab swipe over this surface without taking part in it: it never consumes before it has
 * recognised one ([SwipeIntent]), so taps, scrolling, selection and pinch keep working underneath. A
 * child that scrolls (a wide code block or table, the list, the terminal) consumes the move and the
 * swipe dies for that touch. Touches landing on Back's edges or the drawer's band never start one; a
 * second finger ends it. Once recognised, the touch is the swipe's: its moves are consumed so nothing
 * under it clicks.
 */
internal fun Modifier.tabSwipe(enabled: Boolean, sink: TabSwipeSink): Modifier = composed {
    val enabledNow by rememberUpdatedState(enabled)
    val view = LocalView.current
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val insets = WindowInsets.systemGestures
    val leftInset = insets.getLeft(density, direction).toFloat()
    val rightInset = insets.getRight(density, direction).toFloat()
    var left by remember { mutableFloatStateOf(0f) }
    this
        .onPlaced { left = it.positionInWindow().x }
        .pointerInput(sink) {
            val intent = SwipeIntent.of(density.density, viewConfiguration.touchSlop)
            awaitEachGesture {
                // Seen first, before a child consumes the press, so a tap target is no dead zone.
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val starts = swipeStarts(down.position.x + left, view.width.toFloat(), density.density, leftInset, rightInset, EDGE_SWIPE_DP * density.density)
                if (!enabledNow || !starts) return@awaitEachGesture
                val tracker = VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)
                var swiping = false
                try {
                    while (true) {
                        // After the children: whatever they took is theirs.
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null || event.changes.count { it.pressed } > 1) return@awaitEachGesture
                        val dx = change.position.x - down.position.x
                        val dy = change.position.y - down.position.y
                        if (change.isConsumed && change.positionChangeIgnoreConsumed() != Offset.Zero) return@awaitEachGesture
                        tracker.addPosition(change.uptimeMillis, change.position)
                        if (!swiping) {
                            if (!change.pressed) return@awaitEachGesture
                            when (intent.recognise(dx, dy, change.uptimeMillis - down.uptimeMillis)) {
                                SwipeVerdict.Pending -> continue
                                SwipeVerdict.Dead -> return@awaitEachGesture
                                SwipeVerdict.Swiping -> swiping = true
                            }
                        }
                        change.consume()
                        if (!change.pressed) {
                            swiping = false
                            sink.release(dx, tracker.calculateVelocity().x)
                            return@awaitEachGesture
                        }
                        if (!intent.holds(dx, dy)) return@awaitEachGesture
                        sink.drag(dx)
                    }
                } finally {
                    if (swiping) sink.cancel()
                }
            }
        }
}

/**
 * The peek over the content while a tab swipe goes: a floating card coming in from the side the next
 * screen would (the right for the next tab), vertically centred, faster than the finger, past
 * [PEEK_COMMIT_DP] saying "Let go to open" in the accent; at an end of the walk a small pill pulled in
 * against a rubber band instead. Under reduced motion nothing slides: both fade in with the travel.
 * Drawn only while there is something to show; never in TalkBack's way (Next tab / Previous tab speak).
 */
@Composable
internal fun TabPeekLayer(state: TabSwipeState, previous: TabPeek?, next: TabPeek?, working: Int, modifier: Modifier = Modifier) {
    val side by remember(state) { derivedStateOf { stepOf(state.drag) } }
    if (side == 0) return
    val motion = motionAllowed()
    // Held while a committed card fades: the tab it opened is shown by then, and its neighbours are other tabs.
    val held = remember(state) { arrayOfNulls<TabPeek>(1) }
    if (!state.committing) held[0] = if (side > 0) next else previous
    val peek = held[0]
    val fromRight = side > 0
    val density = LocalDensity.current
    val commit = with(density) { PEEK_COMMIT_DP.dp.toPx() }
    BoxWithConstraints(modifier.fillMaxSize().clearAndSetSemantics {}) {
        val width = constraints.maxWidth.toFloat()
        if (peek == null) {
            val words = if (fromRight) {
                if (working > 0) stringResource(R.string.tab_swipe_caught_up_working, working) else stringResource(R.string.tab_swipe_caught_up)
            } else stringResource(R.string.tab_swipe_no_previous)
            val wait = with(density) { PILL_WAIT_DP.dp.toPx() }
            val reach = with(density) { RUBBER_REACH_DP.dp.toPx() }
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 3.dp,
                modifier = Modifier
                    .align(if (fromRight) Alignment.CenterEnd else Alignment.CenterStart)
                    .padding(horizontal = 12.dp)
                    .graphicsLayer {
                        val pulled = rubber(abs(state.drag), reach)
                        alpha = (pulled / wait).coerceIn(0f, 1f) * state.fade
                        val outside = if (motion) wait - pulled else 0f
                        translationX = if (fromRight) outside else -outside
                    }
                    .testTag("tabswipe:end"),
            ) {
                Text(
                    words,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
            return@BoxWithConstraints
        }
        val cardWidth = min(maxWidth * 0.72f, 400.dp)
        val cardPx = with(density) { cardWidth.toPx() }
        val margin = with(density) { 16.dp.toPx() }
        val accent = MaterialTheme.colorScheme.primary
        val frame by animateColorAsState(if (state.armed) accent else MaterialTheme.colorScheme.outlineVariant, tween(120), label = "peekFrame")
        val wash by animateColorAsState(
            if (state.armed) accent.copy(alpha = 0.10f).compositeOver(MaterialTheme.colorScheme.surfaceContainerHigh) else MaterialTheme.colorScheme.surfaceContainerHigh,
            tween(120), label = "peekWash",
        )
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = wash,
            border = BorderStroke(if (state.armed) 1.5.dp else 1.dp, frame),
            shadowElevation = 8.dp,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .width(cardWidth)
                .graphicsLayer {
                    val travel = abs(state.drag)
                    val reveal = (travel / (REVEAL_AT * commit)).coerceIn(0f, 1f)
                    val rest = width - margin - cardPx
                    val x = if (motion) {
                        val over = rubber(travel - REVEAL_AT * commit, margin * 3f)
                        width + (rest - width) * reveal - over
                    } else rest
                    translationX = if (fromRight) x else width - x - cardPx
                    alpha = (if (motion) 1f else reveal) * state.fade
                }
                .testTag("tabswipe:card"),
        ) {
            PeekCard(peek, state.armed, mirrored = !fromRight)
        }
    }
}

@Composable
private fun PeekCard(peek: TabPeek, armed: Boolean, mirrored: Boolean) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val align = if (mirrored) TextAlign.End else TextAlign.Start
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        // A tab with no agent has no status to show, and no empty slot for one either.
        val glyph = peek.status != AgentStatus.Unknown
        if (glyph && !mirrored) StatusGlyph(peek.status, 20.dp, Modifier.padding(top = 2.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = if (mirrored) Alignment.End else Alignment.Start) {
            Text(peek.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = align)
            peek.says?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = align) }
            val status = statusSpoken(peek.status)
            val state = when {
                status != null && peek.inStateMs != null -> stringResource(R.string.tab_swipe_since, status, inStateText(peek.inStateMs))
                else -> status
            }
            Text(listOfNotNull(peek.host, state).joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = align)
            Text(
                if (armed) stringResource(R.string.tab_swipe_open) else stringResource(R.string.tab_swipe_position, peek.position, peek.count),
                style = MaterialTheme.typography.labelLarge,
                color = if (armed) MaterialTheme.colorScheme.primary else muted,
                textAlign = align,
            )
        }
        if (glyph && mirrored) StatusGlyph(peek.status, 20.dp, Modifier.padding(top = 2.dp))
    }
}

/**
 * The tab's screen coming in after a tab change on this host ([TabSwipeState.land]: a swipe, a strip tap,
 * a drawer pick): from a fifth of the width on the side the tab sits on, over [PEEK_MS] (emphasized), or
 * a fade under reduced motion. Another host or a cold open moves nothing. Read [tab] as the shown tab's id.
 */
@Composable
internal fun Modifier.tabLanding(state: TabSwipeState, tab: String?): Modifier {
    val motion = motionAllowed()
    val slide = remember { Animatable(0f) }
    val shown = remember { Animatable(1f) }
    val last = remember { mutableStateOf(tab) }
    androidx.compose.runtime.LaunchedEffect(tab) {
        if (last.value == tab) return@LaunchedEffect
        last.value = tab
        val step = state.takeLanding()
        if (step == 0) return@LaunchedEffect
        if (motion) {
            slide.snapTo(0.2f * step)
            // The new tab's first frames are its heaviest: the slide starts after them, so it never jumps.
            androidx.compose.runtime.withFrameNanos {}
            androidx.compose.runtime.withFrameNanos {}
            slide.animateTo(0f, tween(PEEK_MS, easing = EmphasizedDecelerate))
        } else {
            shown.snapTo(0f)
            shown.animateTo(1f, tween(PEEK_MS))
        }
    }
    return graphicsLayer {
        translationX = slide.value * size.width
        alpha = shown.value
    }
}

/** What TalkBack says after Next tab / Previous tab: where it went, or why it went nowhere. */
@Composable
internal fun tabStepWords(peek: TabPeek?, step: Int, working: Int): String = when {
    peek != null -> stringResource(R.string.tab_swipe_announce, peek.title, stringResource(R.string.tab_swipe_position, peek.position, peek.count))
    step < 0 -> stringResource(R.string.tab_swipe_no_previous)
    working > 0 -> stringResource(R.string.tab_swipe_caught_up_working, working)
    else -> stringResource(R.string.tab_swipe_caught_up)
}
