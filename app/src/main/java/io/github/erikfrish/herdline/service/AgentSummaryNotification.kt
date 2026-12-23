package io.github.erikfrish.herdline.service

import android.app.Notification
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.erikfrish.herdline.R

/** Counts only: the same face is safe on the lock screen. */
internal class AgentSummaryNotification(private val context: Context, private val summary: AgentSummary) {
    private val glyph = when {
        !summary.available -> LiveGlyph.Disconnected
        summary.partial -> LiveGlyph.Partial
        summary.waiting > 0 -> LiveGlyph.NeedsInput
        summary.working > 0 -> LiveGlyph.Working
        summary.unknown > 0 -> LiveGlyph.Partial
        else -> LiveGlyph.Done
    }
    val title: String
    val icon get() = glyph.icon
    private val detail: String
    private val chip: String

    init {
        fun count(id: Int, n: Int) = context.resources.getQuantityString(id, n, n)
        fun compact(n: Int) = if (n > 99) "99+" else n.toString()
        title = when (glyph) {
            LiveGlyph.Disconnected -> context.getString(R.string.live_summary_offline)
            LiveGlyph.Partial -> context.getString(R.string.live_summary_partial)
            LiveGlyph.NeedsInput -> count(R.plurals.live_summary_waiting, summary.waiting)
            LiveGlyph.Working -> count(R.plurals.live_summary_working, summary.working)
            LiveGlyph.Done -> context.getString(R.string.live_summary_quiet)
        }
        chip = when (glyph) {
            LiveGlyph.Disconnected -> "×"
            LiveGlyph.Partial -> "?"
            LiveGlyph.NeedsInput -> compact(summary.waiting)
            LiveGlyph.Working -> compact(summary.working)
            LiveGlyph.Done -> "✓"
        }
        detail = buildList {
            if (summary.partial) add(count(R.plurals.live_summary_unavailable, summary.unavailable))
            if (!summary.available) {
                if (!summary.partial) add(context.getString(R.string.live_summary_scope_offline))
            } else if (glyph == LiveGlyph.NeedsInput || glyph == LiveGlyph.Working || glyph == LiveGlyph.Partial) {
                if (glyph == LiveGlyph.Partial && summary.waiting > 0) add(count(R.plurals.live_summary_waiting, summary.waiting))
                if (summary.working > 0) add(context.getString(R.string.live_summary_active, summary.working))
                if (summary.atRest > 0) add(context.getString(R.string.live_summary_rest, summary.atRest))
            } else {
                add(count(R.plurals.live_summary_connected, summary.working + summary.atRest + summary.unknown))
            }
            if (summary.unknown > 0) add(context.getString(R.string.live_summary_unknown, summary.unknown))
        }.joinToString(" · ")
    }

    private val segments: List<ProgressSegment> = summaryProgressSegments(summary)
    private val useProgressStyle: Boolean = summary.available && (summary.working > 0 || summary.waiting > 0)

    fun build(builder: NotificationCompat.Builder): Notification {
        // One UI's ProgressStyle header places the chronometer directly after the title with zero gap.
        val headline = if (useProgressStyle && summary.working > 0) "$title\u2002·\u2002" else title
        builder
            .setSmallIcon(glyph.icon)
            .setContentTitle(headline)
            .setContentText(detail)
            .setShortCriticalText(chip)
            .setTicker("$title, $detail")
            .setColor(glyph.color)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && useProgressStyle) {
            val activeProgress = segments
                .filter { it.color == LiveGlyph.NeedsInput.color || it.color == LiveGlyph.Working.color }
                .sumOf { it.length }
            val splitPoint = if (summary.waiting > 0 && summary.working > 0) segments.firstOrNull()?.length else null
            val style = PromotedProgress.build(context, segments, activeProgress, splitPoint, glyph.icon)
            builder.setStyle(style)
            // Keep EXTRA_BIG_TEXT populated for callers/tests inspecting the expanded copy.
            builder.extras.putCharSequence(Notification.EXTRA_BIG_TEXT, detail)
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(detail))
        }
        return builder.build()
    }
}

/** One proportional color segment in the Android 16 Live Update progress bar. */
internal data class ProgressSegment(val length: Int, val color: Int)

private const val BAR_TOTAL = 100
private const val MIN_VISIBLE_SHARE = 14
private const val REST_SEGMENT_COLOR = 0xFF3E4650.toInt()

/** Proportional segments for waiting, working, and resting agents, normalized to 100 with a minimum visible slice. */
internal fun summaryProgressSegments(summary: AgentSummary): List<ProgressSegment> {
    val total = summary.waiting + summary.working + summary.atRest
    if (total <= 0) return emptyList()
    var waitingLen = if (summary.waiting > 0) {
        ((summary.waiting.toLong() * BAR_TOTAL) / total).toInt().coerceAtLeast(MIN_VISIBLE_SHARE)
    } else 0
    var workingLen = if (summary.working > 0) {
        ((summary.working.toLong() * BAR_TOTAL) / total).toInt().coerceAtLeast(MIN_VISIBLE_SHARE)
    } else 0
    val minRest = if (summary.atRest > 0) MIN_VISIBLE_SHARE else 0
    val activeSum = waitingLen + workingLen
    val maxActive = BAR_TOTAL - minRest
    if (activeSum > maxActive && activeSum > 0) {
        waitingLen = (waitingLen * maxActive) / activeSum
        workingLen = maxActive - waitingLen
    }
    val restLen = (BAR_TOTAL - waitingLen - workingLen).coerceAtLeast(0)
    val restColor = if (waitingLen == 0 && workingLen == 0) LiveGlyph.Done.color else REST_SEGMENT_COLOR
    return buildList(3) {
        if (waitingLen > 0) add(ProgressSegment(waitingLen, LiveGlyph.NeedsInput.color))
        if (workingLen > 0) add(ProgressSegment(workingLen, LiveGlyph.Working.color))
        if (restLen > 0) add(ProgressSegment(restLen, restColor))
    }
}

@RequiresApi(Build.VERSION_CODES.BAKLAVA)
private object PromotedProgress {
    fun build(
        context: Context,
        segments: List<ProgressSegment>,
        activeProgress: Int,
        splitPoint: Int?,
        trackerIcon: Int,
    ): NotificationCompat.ProgressStyle {
        val style = NotificationCompat.ProgressStyle()
            .setProgressIndeterminate(false)
            .setStyledByProgress(false)
        for (seg in segments) {
            style.addProgressSegment(NotificationCompat.ProgressStyle.Segment(seg.length).setColor(seg.color))
        }
        if (splitPoint != null && splitPoint > 0) {
            style.addProgressPoint(
                NotificationCompat.ProgressStyle.Point(splitPoint).setColor(LiveGlyph.NeedsInput.color),
            )
        }
        style.setProgress(activeProgress.coerceIn(0, BAR_TOTAL))
        style.setProgressTrackerIcon(IconCompat.createWithResource(context, trackerIcon))
        return style
    }
}
