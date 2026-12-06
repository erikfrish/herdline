package io.github.erikfrish.herdline.ui.components

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import io.github.erikfrish.herdline.HerdlineApp

/**
 * The app's only haptic words; nothing calls a platform haptic constant itself.
 * Each fires with the visual it confirms, never from a composable's body and
 * never while a reply streams.
 */
enum class Haptic {
    /** A tap, selection or step of a small control; a swipe crossing its threshold; a copy. */
    Tick,

    /** A long press registered; a pinch reaching the smallest or largest size. */
    Hold,

    /** Something was accepted: a send or steer taken, an answer taken. Never on the tap itself. */
    Sent,

    /** Attention: a risky action primed, a question arrived ([ArrivalCue] limits those). */
    Armed,

    /** Refused or failed: a send not taken, a guarded action refused, a key that went nowhere. */
    Failed,
}

/**
 * The platform constant for [kind] on API [sdk]: CONFIRM and REJECT exist from
 * API 30 and GESTURE_THRESHOLD_ACTIVATE from 34; older devices get the nearest
 * older one.
 */
internal fun hapticConstant(kind: Haptic, sdk: Int): Int = when (kind) {
    Haptic.Tick -> HapticFeedbackConstants.CLOCK_TICK
    Haptic.Hold -> HapticFeedbackConstants.LONG_PRESS
    Haptic.Sent -> if (sdk >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
    Haptic.Armed -> if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE else HapticFeedbackConstants.CONTEXT_CLICK
    Haptic.Failed -> if (sdk >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
}

/**
 * Plays [kind] unless the app's Haptics setting is off. The view's own haptics
 * follow the system's touch-feedback setting, so it is silent where the user
 * turned that off too. [always] is for a cue with its own switch (the terminal
 * bell), which the app-wide one does not silence.
 */
fun View.haptic(kind: Haptic, always: Boolean = false) {
    if (!always && (context.applicationContext as? HerdlineApp)?.settings?.settings?.value?.haptics == false) return
    performHapticFeedback(hapticConstant(kind, Build.VERSION.SDK_INT))
}

/** The vocabulary bound to the composition's view. */
@Stable
class Haptics internal constructor(private val view: View) {
    fun tick() = view.haptic(Haptic.Tick)
    fun hold() = view.haptic(Haptic.Hold)
    fun sent() = view.haptic(Haptic.Sent)
    fun armed() = view.haptic(Haptic.Armed)
    fun failed() = view.haptic(Haptic.Failed)
    fun play(kind: Haptic) = view.haptic(kind)
}

@Composable
fun rememberHaptics(): Haptics {
    val view = LocalView.current
    return remember(view) { Haptics(view) }
}

/** [Haptic.Tick] for a tap the app acts on (Copy, Quote, Retry, a sheet let go). */
@Composable
fun rememberTick(): () -> Unit {
    val haptics = rememberHaptics()
    return remember(haptics) { haptics::tick }
}

/** No arrival cue this soon after a screen starts: what was already waiting there is not news. */
internal const val ARRIVAL_QUIET_MS = 3_000L

/** At most one arrival cue this often, however many questions or bells come. */
internal const val ARRIVAL_GAP_MS = 2_000L

/**
 * When a question, an approval or a bell that arrived may buzz ([Haptic.Armed]):
 * never in the first [ARRIVAL_QUIET_MS] after [startedAt], then at most once per
 * [ARRIVAL_GAP_MS]. Times are one monotonic clock's milliseconds.
 */
internal class ArrivalCue(private val startedAt: Long) {
    private var last: Long? = null

    /** Whether an arrival at [now] buzzes; one that does starts the next gap. */
    fun allow(now: Long): Boolean {
        if (now - startedAt < ARRIVAL_QUIET_MS) return false
        last?.let { if (now - it < ARRIVAL_GAP_MS) return false }
        last = now
        return true
    }
}

/**
 * The pinch-zoom's feel: [Haptic.Tick] each time the size settles on another
 * whole size, [Haptic.Hold] once on reaching [min] or [max]. A size must pass
 * the midpoint between whole sizes by [band] to count, so a pinch wobbling
 * across a boundary sounds once. A pinch that starts at an end stop is silent
 * there until it has left it.
 */
internal class ZoomSteps(private val min: Float, private val max: Float, private val band: Float = 0.15f) {
    private var level = 0
    private var atStop = false

    fun start(size: Float) {
        level = Math.round(size)
        atStop = size <= min || size >= max
    }

    /** The cue for the pinch now at [size], already clamped to [min]..[max]; null for none. */
    fun move(size: Float): Haptic? {
        val stop = size <= min || size >= max
        if (stop) {
            val first = !atStop
            atStop = true
            level = Math.round(size)
            return if (first) Haptic.Hold else null
        }
        atStop = false
        if (Math.abs(size - level) < 0.5f + band) return null
        level = Math.round(size)
        return Haptic.Tick
    }
}
