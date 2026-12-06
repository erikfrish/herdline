package io.github.erikfrish.herdline.ui.session

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.snap
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import io.github.erikfrish.herdline.ui.components.enter
import io.github.erikfrish.herdline.ui.components.exit
import io.github.erikfrish.herdline.ui.components.glide
import io.github.erikfrish.herdline.ui.components.motionAllowed
import kotlinx.coroutines.launch
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.ui.theme.LocalThemeTokens
import kotlinx.coroutines.delay

/** What a banner is about (BN-1 §3): its glyph, its precedence and how long it stays. */
internal enum class NoteKind { Finished, Attention, Problem }

/**
 * One banner: Herdr's notification, or a problem the host reported
 * unprompted. [title] is the system notification's title and [location]
 * its body; [pane] the pane it names, if any. [id] tells two equal notes apart.
 */
internal data class AgentNote(
    val title: String,
    val location: String?,
    val kind: NoteKind,
    val pane: String?,
    val id: Long,
)

/**
 * The banners waiting, one shown at a time (BN-1 §3): attention and problems
 * before completions, the oldest first within each, and a newer note for a
 * pane replacing the older one for it.
 */
internal data class BannerQueue(val notes: List<AgentNote> = emptyList()) {
    val shown: AgentNote? get() = notes.firstOrNull { it.kind != NoteKind.Finished } ?: notes.firstOrNull()

    fun add(note: AgentNote) = BannerQueue(notes.filterNot { note.pane != null && it.pane == note.pane } + note)

    fun dismiss(id: Long) = BannerQueue(notes.filterNot { it.id == id })

    /**
     * What is left once [viewedPane] is on screen and [blocked] (null: not
     * known yet) are the panes still waiting for input: a completion of the
     * pane on screen says nothing new, an attention note goes when its pane
     * leaves Blocked, and one for [chatPane], the pane open in Chat, goes at
     * once: its question is already there, under the banner.
     */
    fun settle(viewedPane: String?, blocked: Set<String>?, chatPane: String? = null) = BannerQueue(
        notes.filterNot {
            when (it.kind) {
                NoteKind.Finished -> it.pane != null && it.pane == viewedPane
                NoteKind.Attention -> it.pane != null && (it.pane == chatPane || blocked != null && it.pane !in blocked)
                NoteKind.Problem -> false
            }
        },
    )
}

/** How often a completion's hairline steps toward its time-out: small enough to read as a smooth shrink. */
private const val HAIRLINE_STEP_MS = 50L

/** How long a completion stays before the reader's accessibility timeout stretches it. */
private const val FINISHED_MILLIS = 8_000L

/** How far a downward pull on the banner gives against its rubber band. */
private val BANNER_GIVE = 24.dp

/**
 * Whether a banner let go at [offset] (negative is up) with [velocity] (px/s) leaves: past 40% of its
 * [height] upward, or flicked up faster than [flingPx]; else it springs back.
 */
internal fun bannerLeaves(offset: Float, height: Float, velocity: Float, flingPx: Float): Boolean =
    offset < -0.4f * height || velocity < -flingPx

/**
 * [note]'s banner over the top edge of the box it is placed in (BN-1),
 * nothing while [note] is null. The banner is an overlay: a box's other
 * children are measured with the box's whole size whether a banner shows or
 * not, so the terminal grid under it never changes and no resize is sent.
 * It never takes focus, and only its own bounds take touches.
 *
 * It goes on a horizontal swipe, an upward fling, ✕ (also a screen-reader
 * action), Open, and, for a completion, after its time. [openable] says
 * whether Open is offered: the note's pane still exists and is not on
 * screen. [onOpen] focuses exactly that pane and answers false when it has
 * closed meanwhile, which the banner then says instead of its location.
 * [below] is the height of what sits at the top edge over it, such as the
 * outage strip: the banner starts under that, never over it, and moves
 * without motion when it changes.
 */
@Composable
internal fun BoxScope.AgentBannerSlot(
    note: AgentNote?,
    openable: Boolean,
    openLabel: String?,
    onOpen: (String) -> Boolean,
    onDismiss: (Long) -> Unit,
    below: Dp = 0.dp,
) {
    if (note == null) return
    // A new note starts fresh: its own swipe state, time and slide in.
    key(note.id) {
        val visible = remember { MutableTransitionState(false).apply { targetState = true } }
        AnimatedVisibility(
            visibleState = visible,
            enter = slideInVertically(enter()) { -it },
            modifier = Modifier.align(Alignment.TopCenter).padding(top = below),
        ) {
            AgentBanner(note, openable, openLabel, onOpen) { onDismiss(note.id) }
        }
    }
}

@Composable
private fun AgentBanner(note: AgentNote, openable: Boolean, openLabel: String?, onOpen: (String) -> Boolean, onDismiss: () -> Unit) {
    val dismiss by rememberUpdatedState(onDismiss)
    var closed by remember { mutableStateOf(false) }
    var pressed by remember { mutableStateOf(false) }
    val swipe = rememberSwipeToDismissBoxState(positionalThreshold = { it * 0.4f })
    val accessibility = LocalAccessibilityManager.current
    val motion = motionAllowed()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val givePx = with(density) { BANNER_GIVE.toPx() }
    val gapPx = with(density) { 16.dp.toPx() }
    // Where the finger has the banner: up 1:1, down against a rubber band; [pull] is the raw drag.
    val lift = remember { Animatable(0f) }
    var pull by remember { mutableStateOf(0f) }
    var height by remember { mutableStateOf(0) }
    var leaving by remember { mutableStateOf(false) }
    // Every way out (✕, Open, the time, an upward drag or flick) slides up out of sight, then goes.
    val leave: () -> Unit = {
        if (!leaving) {
            leaving = true
            if (!motion) dismiss() else scope.launch {
                lift.animateTo(-(height + gapPx), exit())
                dismiss()
            }
        }
    }
    // Only a completion times out; its hairline shrinks over the time, both paused while pressed. Timed by
    // delays, never an awaited animation: a running animation keeps the UI from ever being idle for the
    // banner's whole life. The hairline reads [left] in the draw phase only.
    var spent by remember { mutableLongStateOf(0L) }
    val left = remember { mutableFloatStateOf(1f) }
    if (note.kind == NoteKind.Finished) {
        val total = accessibility?.calculateRecommendedTimeoutMillis(FINISHED_MILLIS, containsIcons = true, containsText = true, containsControls = true) ?: FINISHED_MILLIS
        LaunchedEffect(pressed) {
            if (pressed) return@LaunchedEffect
            while (spent < total) {
                val step = if (motion) minOf(HAIRLINE_STEP_MS, total - spent) else total - spent
                delay(step)
                spent += step
                left.floatValue = 1f - spent.toFloat() / total
            }
            leave()
        }
    }
    val flingPx = with(density) { 600.dp.toPx() }
    val tokens = LocalThemeTokens.current
    val dismissLabel = stringResource(R.string.banner_dismiss)
    val location = if (closed) stringResource(R.string.banner_pane_closed) else note.location
    val announcement = location?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.banner_announcement, note.title, it) }
        ?: stringResource(R.string.banner_announcement_title, note.title)
    val pane = note.pane.takeIf { openable && !closed }
    val open = {
        if (pane != null) {
            if (onOpen(pane)) leave() else closed = true
        }
    }
    val openAction = pane?.let { stringResource(R.string.banner_open_action, openLabel ?: note.title) }
    SwipeToDismissBox(
        state = swipe,
        backgroundContent = {},
        onDismiss = { dismiss() },
        modifier = Modifier
            .padding(8.dp)
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .graphicsLayer { translationY = lift.value }
            .onSizeChanged { height = it.height }
            .testTag("banner"),
    ) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            shadowElevation = 3.dp,
            modifier = Modifier
                .fillMaxWidth()
                .draggable(
                    rememberDraggableState { delta ->
                        if (!leaving) {
                            pull += delta
                            val shown = if (pull < 0f) pull else rubber(pull, givePx)
                            scope.launch { lift.snapTo(shown) }
                        }
                    },
                    Orientation.Vertical,
                    onDragStopped = { velocity ->
                        pull = 0f
                        if (bannerLeaves(lift.value, height.toFloat(), velocity, flingPx)) leave()
                        else if (!leaving) lift.animateTo(0f, if (motion) glide() else snap())
                    },
                )
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        pressed = true
                        waitForUpOrCancellation(PointerEventPass.Initial)
                        pressed = false
                    }
                }
                .semantics(mergeDescendants = true) {
                    contentDescription = announcement
                    liveRegion = LiveRegionMode.Polite
                    customActions = listOfNotNull(
                        openAction?.let { label -> CustomAccessibilityAction(label) { open(); true } },
                        CustomAccessibilityAction(dismissLabel) { leave(); true },
                    )
                },
        ) {
            Box {
                Row(
                    Modifier.heightIn(min = 64.dp).padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // The shape carries the kind; the colour only repeats it. material-icons-core has no
                    // Error glyph, so attention uses the app's own needs-input diamond, as its notification does.
                    val (glyph, tint) = when (note.kind) {
                        NoteKind.Finished -> rememberVectorPainter(Icons.Default.CheckCircle) to tokens.statusText.of(AgentStatus.Done)
                        NoteKind.Attention -> painterResource(R.drawable.ic_needs_input) to tokens.statusText.of(AgentStatus.Blocked)
                        NoteKind.Problem -> rememberVectorPainter(Icons.Default.Warning) to MaterialTheme.colorScheme.error
                    }
                    Icon(glyph, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
                    Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.Center) {
                        Text(note.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!location.isNullOrBlank()) {
                            Text(
                                location,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (pane != null) {
                        TextButton(onClick = open, modifier = Modifier.heightIn(min = 48.dp).testTag("banner:open")) {
                            Text(stringResource(R.string.banner_open))
                        }
                    }
                    IconButton(onClick = leave, modifier = Modifier.testTag("banner:dismiss")) {
                        Icon(Icons.Default.Close, dismissLabel, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                // A completion says it will go: its time left, as a hairline along the bottom; none with motion off.
                if (note.kind == NoteKind.Finished && motion) {
                    val hairline = MaterialTheme.colorScheme.outline
                    Box(
                        Modifier.align(Alignment.BottomStart).fillMaxWidth().height(1.dp)
                            .drawBehind { drawRect(hairline, size = size.copy(width = size.width * left.floatValue)) },
                    )
                }
            }
        }
    }
}
