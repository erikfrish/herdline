package io.github.erikfrish.herdline.ui.chat

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext

/**
 * Debuggable builds only: logs Chat's slow frames while it is shown (tag [JANK_TAG]), each over
 * [JANK_FACTOR] budgets with its layout/draw split, and every [JANK_WINDOW] frames a summary, so a
 * streaming reply can be measured on a device with `adb logcat -s HerdlineJank`. Release builds add nothing.
 */
@Composable
internal fun ChatJankLog(label: String) {
    val context = LocalContext.current
    DisposableEffect(context, label) {
        val window = context.takeIf { it.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 }?.activity()?.window
            ?: return@DisposableEffect onDispose {}
        val thread = HandlerThread("chat-jank").apply { start() }
        val stats = JankStats()
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            val deadline = if (android.os.Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE) else 0L
            val budget = deadline.takeIf { it > 0 } ?: DEFAULT_BUDGET_NS
            if (stats.add(total, budget)) {
                Log.w(JANK_TAG, "$label slow frame ${total / 1_000_000}ms (budget ${budget / 1_000_000}ms): " +
                    "input ${metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) / 1_000_000}ms, " +
                    "anim ${metrics.getMetric(FrameMetrics.ANIMATION_DURATION) / 1_000_000}ms, " +
                    "layout ${metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) / 1_000_000}ms, " +
                    "draw ${metrics.getMetric(FrameMetrics.DRAW_DURATION) / 1_000_000}ms")
            }
            stats.summary()?.let { Log.i(JANK_TAG, "$label $it") }
        }
        window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
        onDispose {
            window.removeOnFrameMetricsAvailableListener(listener)
            thread.quitSafely()
        }
    }
}

/** Counts frames and slow ones; [summary] once per [JANK_WINDOW] frames. Single-threaded (the listener's own thread). */
internal class JankStats {
    private var frames = 0
    private var slow = 0
    private var worstNs = 0L

    /** True when this frame of [totalNs] missed its [budgetNs] by [JANK_FACTOR]. */
    fun add(totalNs: Long, budgetNs: Long): Boolean {
        frames++
        if (totalNs > worstNs) worstNs = totalNs
        val missed = totalNs > budgetNs * JANK_FACTOR
        if (missed) slow++
        return missed
    }

    fun summary(): String? {
        if (frames < JANK_WINDOW) return null
        val line = "frames $frames, slow $slow (${slow * 100 / frames}%), worst ${worstNs / 1_000_000}ms"
        frames = 0
        slow = 0
        worstNs = 0
        return line
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

internal const val JANK_TAG = "HerdlineJank"
private const val JANK_FACTOR = 1.5
private const val JANK_WINDOW = 240
private const val DEFAULT_BUDGET_NS = 16_666_667L
