package io.github.erikfrish.herdline.service

import android.app.Notification
import android.content.Context
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.erikfrish.herdline.R

/** Counts only: the same face is safe on the lock screen. */
internal class AgentSummaryNotification(
    private val context: Context,
    private val summary: AgentSummary,
) {
    private val glyph = liveGlyph(summary)
    val title: String
    val icon get() = glyph.icon
    private val detail: String

    init {
        fun count(id: Int, n: Int) = context.resources.getQuantityString(id, n, n)
        title = when (glyph) {
            LiveGlyph.Disconnected -> context.getString(R.string.live_summary_offline)
            LiveGlyph.Partial -> context.getString(R.string.live_summary_partial)
            LiveGlyph.NeedsInput -> count(R.plurals.live_summary_waiting, summary.waiting)
            LiveGlyph.Working -> count(R.plurals.live_summary_working, summary.working)
            LiveGlyph.Done -> context.getString(R.string.live_summary_quiet)
        }
        detail = buildList {
            if (summary.partial) add(count(R.plurals.live_summary_unavailable, summary.unavailable))
            if (summary.available) {
                // What the title already counts is not said twice.
                if (glyph == LiveGlyph.Partial && summary.waiting > 0) add(count(R.plurals.live_summary_waiting, summary.waiting))
                if (glyph != LiveGlyph.Working && summary.working > 0) add(context.getString(R.string.live_summary_active, summary.working))
                if (summary.atRest > 0) add(context.getString(R.string.live_summary_rest, summary.atRest))
            }
            if (summary.unknown > 0) add(context.getString(R.string.live_summary_unknown, summary.unknown))
            if (isEmpty()) {
                add(
                    if (summary.available) count(R.plurals.live_summary_connected, summary.working + summary.waiting)
                    else context.getString(R.string.live_summary_scope_offline),
                )
            }
        }.joinToString(" · ")
    }

    /** [clock]: the builder shows a running chronometer. */
    fun build(builder: NotificationCompat.Builder, clock: Boolean = false): Notification {
        val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) nowBarFrame(summary) else null
        builder
            .setSmallIcon(glyph.icon)
            // One UI's ProgressStyle header puts the chronometer right after the title with no gap.
            .setContentTitle(if (clock && frame != null) "$title\u2002·\u2002" else title)
            .setContentText(detail)
            .setShortCriticalText(
                summaryChip(
                    summary,
                    ask = context.getString(R.string.live_chip_ask),
                    run = context.getString(R.string.live_chip_run),
                    ok = context.getString(R.string.live_chip_ok),
                ),
            )
            .setTicker("$title, $detail")
            .setColor(glyph.color)
        if (frame != null) {
            builder.setStyle(progressStyle(frame))
            // Keep EXTRA_BIG_TEXT populated for callers/tests inspecting the expanded copy.
            builder.extras.putCharSequence(Notification.EXTRA_BIG_TEXT, detail)
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(detail))
        }
        return builder.build()
    }

    private fun progressStyle(frame: NowBarFrame): NotificationCompat.ProgressStyle {
        val style = NotificationCompat.ProgressStyle()
            // Off: the system would fade everything past the tracker.
            .setStyledByProgress(false)
            .setProgressIndeterminate(frame.indeterminate)
        if (!frame.indeterminate) {
            style.setProgress(frame.progress)
        }
        for (segment in frame.segments) {
            style.addProgressSegment(NotificationCompat.ProgressStyle.Segment(segment.length).setColor(segment.color))
        }
        for (point in frame.points) {
            style.addProgressPoint(NotificationCompat.ProgressStyle.Point(point.position).setColor(point.color))
        }
        frame.tracker?.let { style.setProgressTrackerIcon(IconCompat.createWithResource(context, it)) }
        return style
    }
}

internal fun liveGlyph(summary: AgentSummary): LiveGlyph = when {
    !summary.available -> LiveGlyph.Disconnected
    summary.partial -> LiveGlyph.Partial
    summary.waiting > 0 -> LiveGlyph.NeedsInput
    summary.working > 0 -> LiveGlyph.Working
    summary.unknown > 0 -> LiveGlyph.Partial
    else -> LiveGlyph.Done
}

/** The status chip's words, at most 7 characters with 3-letter words: "3 run", "2 ask", "2·3" (asking·working), "70 ok". */
internal fun summaryChip(summary: AgentSummary, ask: String, run: String, ok: String): String {
    fun compact(n: Int) = if (n > 99) "99+" else n.toString()
    return when (liveGlyph(summary)) {
        LiveGlyph.Disconnected -> "×"
        LiveGlyph.Partial -> "?"
        LiveGlyph.NeedsInput ->
            if (summary.working > 0) "${compact(summary.waiting)}·${compact(summary.working)}" else "${compact(summary.waiting)} $ask"
        LiveGlyph.Working -> "${compact(summary.working)} $run"
        LiveGlyph.Done -> if (summary.atRest > 0) "${compact(summary.atRest)} $ok" else ok
    }
}

internal data class ProgressSegment(val length: Int, val color: Int)

internal data class ProgressPoint(val position: Int, val color: Int)

/** The bar state rendered by Android 16's [NotificationCompat.ProgressStyle]. */
internal data class NowBarFrame(
    val segments: List<ProgressSegment>,
    val points: List<ProgressPoint>,
    val progress: Int,
    @DrawableRes val tracker: Int?,
    val indeterminate: Boolean = false,
)

internal const val BAR_TOTAL = 100

/** Minimum visible slice so a small active fraction stays readable on the bar. */
internal const val MIN_SLICE = 16

/**
 * The bar for [summary], or null when nothing is connected.
 *
 * Working: uses the OS's native 60/120 Hz indeterminate animation styled with exactly one
 * Herdline-colored segment (AOSP Notification.ProgressStyle uses a single Segment's color to
 * tint the indeterminate bar instead of falling back to system blue).
 * Waiting only: determinate amber slice + diamond beacon. At rest: calm sage line.
 */
internal fun nowBarFrame(summary: AgentSummary): NowBarFrame? {
    val total = summary.waiting + summary.working + summary.atRest + summary.unknown
    if (!summary.available || total == 0) return null
    if (summary.working > 0) {
        val color = if (summary.waiting > 0) NowBarInk.Amber else NowBarInk.Core
        return NowBarFrame(
            segments = listOf(ProgressSegment(BAR_TOTAL, color)),
            points = emptyList(),
            progress = 0,
            tracker = null,
            indeterminate = true,
        )
    }
    if (summary.waiting > 0) {
        val waiting = if (summary.waiting >= total) {
            BAR_TOTAL
        } else {
            (summary.waiting.toLong() * BAR_TOTAL / total).toInt().coerceIn(MIN_SLICE, BAR_TOTAL - MIN_SLICE)
        }
        val segments = buildList {
            add(ProgressSegment(waiting, NowBarInk.Amber))
            if (waiting < BAR_TOTAL) add(ProgressSegment(BAR_TOTAL - waiting, NowBarInk.Track))
        }
        return NowBarFrame(segments, emptyList(), waiting, R.drawable.ic_nowbar_beacon)
    }
    // Unread statuses must not look like a calm fleet.
    val calm = liveGlyph(summary) == LiveGlyph.Done
    return NowBarFrame(listOf(ProgressSegment(BAR_TOTAL, if (calm) NowBarInk.Sage else NowBarInk.Track)), emptyList(), BAR_TOTAL, null)
}
