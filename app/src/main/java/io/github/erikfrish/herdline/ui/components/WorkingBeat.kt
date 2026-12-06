package io.github.erikfrish.herdline.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.StartOffsetType

/**
 * The one beat every "agent works" loop sits on: the Working dots' wave, the arcs and pulses of the
 * status glyphs, the activity line's shimmer. Each loop's period is this or a whole multiple of it.
 */
const val BEAT_MS = 1_200

/**
 * Where on a loop of [period] ms a glyph composed at [nowMs] starts, [lag] ms behind the shared
 * clock: every loop that starts here, however late it was composed, shows the same phase as all
 * the others in any frame. The clock is the frame clock's own (uptime), so no ticker runs.
 */
internal fun beatPhase(nowMs: Long, period: Int, lag: Int = 0): Int = Math.floorMod(nowMs - lag, period.toLong()).toInt()

/**
 * The `initialStartOffset` that puts an infinite transition of [period] ms on the shared beat, [lag]
 * ms behind it (a wave's later dots). Read it once per glyph, at first composition (`remember`).
 */
fun beatOffset(period: Int = BEAT_MS, lag: Int = 0, nowMs: Long = SystemClock.uptimeMillis()): StartOffset =
    StartOffset(beatPhase(nowMs, period, lag), StartOffsetType.FastForward)
