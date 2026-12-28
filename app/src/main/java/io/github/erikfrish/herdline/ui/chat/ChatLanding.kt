package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.ui.components.EmphasizedDecelerate
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.ui.components.BEAT_MS
import io.github.erikfrish.herdline.ui.components.StatusGlyph
import io.github.erikfrish.herdline.ui.components.beatOffset
import io.github.erikfrish.herdline.ui.components.glide
import io.github.erikfrish.herdline.ui.components.motionAllowed

/** A turn at least this long may buzz once as its reply lands: the user likely looked away. */
internal const val LONG_TURN_MS = 10_000L

/** At most one landing buzz this often. */
internal const val LAND_CUE_GAP_MS = 10_000L

/** How long the strip says Done, with its check, before it folds away. */
internal const val DONE_HOLD_MS = 600L

/**
 * The reply landing (S1), as Chat watched it: [runFrom] when a run was first seen on screen
 * (monotonic ms) and [before] the newest reply's key then; [landed] the reply that ended the last
 * run and [landedAt] when; [cuedAt] the last landing that buzzed.
 */
internal data class ReplyLanding(
    val runFrom: Long? = null,
    val before: String? = null,
    val landed: String? = null,
    val landedAt: Long? = null,
    val cuedAt: Long? = null,
) {
    /** Whether [reply], drawn now, is the one landing: a run is still on record and it is newer than the run's start. */
    fun landing(reply: String?): Boolean = runFrom != null && reply != null && reply != before
}

/** One step of [landStep]: the new state, and whether the landing buzzes (one [io.github.erikfrish.herdline.ui.components.Haptic.Tick]). */
internal data class LandStep(val state: ReplyLanding, val cue: Boolean)

/**
 * [state] at [now] with the run [running] (its row shown, trail included) and [reply] the newest
 * reply's key. A run that ends on a new reply lands it; one that ends without (a stop) lands
 * nothing. The landing buzzes only after a turn of [LONG_TURN_MS] or more, with no finger on the
 * screen ([touching]), the pane [onScreen], and no buzz in the last [LAND_CUE_GAP_MS].
 */
internal fun landStep(state: ReplyLanding, running: Boolean, reply: String?, now: Long, touching: Boolean, onScreen: Boolean): LandStep {
    if (running) return LandStep(if (state.runFrom == null) state.copy(runFrom = now, before = reply) else state, false)
    val from = state.runFrom ?: return LandStep(state, false)
    if (!state.landing(reply)) return LandStep(state.copy(runFrom = null, before = null), false)
    val cue = now - from >= LONG_TURN_MS && !touching && onScreen && state.cuedAt.let { it == null || now - it >= LAND_CUE_GAP_MS }
    return LandStep(ReplyLanding(landed = reply, landedAt = now, cuedAt = if (cue) now else state.cuedAt), cue)
}

/** What the working line's glyph says: the agent works, waits on the user, or is done. */
internal enum class WorkFace { Working, Waiting, Done }

/**
 * The working line's glyph: the beat's dots while the agent works, one still amber Blocked
 * mark while it waits on the user (their turn: the motion stops), and a check that strokes in as
 * the reply lands, the dots gathering to the centre first.
 */
@Composable
internal fun WorkGlyph(face: WorkFace, colors: ChatColors, modifier: Modifier = Modifier) {
    val motion = motionAllowed()
    AnimatedContent(
        face,
        transitionSpec = {
            if (motion) (fadeIn(tween(120, delayMillis = 120)) + scaleIn(tween(120, delayMillis = 120), 0.6f)) togetherWith (scaleOut(tween(120), 0f) + fadeOut(tween(120)))
            else fadeIn(tween(0)) togetherWith fadeOut(tween(0))
        },
        contentAlignment = Alignment.Center,
        modifier = modifier,
        label = "workGlyph",
    ) { shown ->
        when (shown) {
            WorkFace.Working -> WorkingDots(colors)
            WorkFace.Waiting -> StatusGlyph(AgentStatus.Blocked, 10.dp, Modifier.testTag("chat:working_waiting"))
            WorkFace.Done -> DrawnCheck(colors.done, motion, Modifier.size(10.dp).testTag("chat:working_done"))
        }
    }
}

/** A check stroked in over Settle (240 ms); at once with motion off. */
@Composable
private fun DrawnCheck(color: Color, motion: Boolean, modifier: Modifier) {
    val drawn = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(Unit) { drawn.animateTo(1f, tween(240, delayMillis = 120, easing = EmphasizedDecelerate)) }
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val whole = Path().apply {
            moveTo(w * 0.12f, h * 0.54f)
            lineTo(w * 0.40f, h * 0.80f)
            lineTo(w * 0.88f, h * 0.22f)
        }
        val measure = PathMeasure().apply { setPath(whole, false) }
        val part = Path()
        measure.getSegment(0f, measure.length * drawn.value, part, true)
        drawPath(part, color, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/**
 * A soft light sweeping left to right over a line of text while [on]: a band 40% of the width, from
 * the text's own colour up to [light], over 1800 ms, then 600 ms of rest; on the shared beat. The
 * sweep is drawn only (no recomposition); off, or with motion off, the text is drawn as it is.
 */
internal fun Modifier.shimmer(on: Boolean, light: Color): Modifier = composed {
    if (!on || !motionAllowed()) return@composed this
    val start = remember { beatOffset(BEAT_MS * 2) }
    val sweep = rememberInfiniteTransition(label = "shimmer").animateFloat(
        0f, 1f,
        infiniteRepeatable(keyframes { durationMillis = BEAT_MS * 2; 0f at 0 using LinearEasing; 1f at 1800 }, initialStartOffset = start),
        label = "sweep",
    )
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        val band = size.width * 0.4f
        val x = -band + (size.width + band) * sweep.value
        drawRect(Brush.horizontalGradient(listOf(Color.Transparent, light, Color.Transparent), startX = x, endX = x + band), blendMode = BlendMode.SrcAtop)
    }
}

/**
 * A thing arriving from the composer: it starts [distance] lower (and at [scaleFrom] around
 * [origin]) and glides to rest. Only on its first composition, and only while [fresh]; still with
 * motion off.
 */
internal fun Modifier.riseIn(distance: Dp, fresh: Boolean = true, scaleFrom: Float = 1f, origin: TransformOrigin = TransformOrigin.Center): Modifier = composed {
    val motion = motionAllowed()
    val risen = remember { Animatable(if (motion && fresh) 0f else 1f) }
    LaunchedEffect(Unit) { risen.animateTo(1f, glide()) }
    val px = with(LocalDensity.current) { distance.toPx() }
    graphicsLayer {
        val v = risen.value
        if (v < 1f) {
            translationY = (1f - v) * px
            if (scaleFrom != 1f) {
                val s = scaleFrom + (1f - scaleFrom) * v
                scaleX = s
                scaleY = s
                transformOrigin = origin
            }
        }
    }
}

/**
 * A message just sent: its place at the list's end opens from nothing, so a list held on its end slides up with it,
 * and the bubble comes out from under the composer. Only on its first composition, and only while [fresh].
 */
internal fun Modifier.sentIn(fresh: Boolean): Modifier = composed {
    val motion = motionAllowed()
    val open = remember { Animatable(if (motion && fresh) 0f else 1f) }
    LaunchedEffect(Unit) { open.animateTo(1f, glide()) }
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, (placeable.height * open.value).toInt()) { placeable.place(0, 0) }
    }
}

/** The status line of a sent bubble, which the history's row for it, there [since], has no more: its height eases away. */
internal fun Modifier.shedStatus(since: Long?): Modifier = composed {
    if (since == null || !motionAllowed()) return@composed this
    val left = remember { Animatable(if (android.os.SystemClock.uptimeMillis() - since < SHED_WITHIN_MS) 1f else 0f) }
    LaunchedEffect(Unit) { left.animateTo(0f, glide()) }
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height + (20.dp.toPx() * left.value).toInt().coerceAtLeast(0)) { placeable.place(0, 0) }
    }
}

private const val SHED_WITHIN_MS = 500L

/** A box for [WorkGlyph] where the line has room for one glyph: dots, mark or check stay centred in it. */
@Composable
internal fun WorkGlyphSlot(face: WorkFace, colors: ChatColors) {
    Box(Modifier.size(width = 24.dp, height = 12.dp), contentAlignment = Alignment.Center) { WorkGlyph(face, colors) }
}
