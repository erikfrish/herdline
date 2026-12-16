package io.github.erikfrish.herdline.service

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import io.github.erikfrish.herdline.R

/** Counts only: the same face is safe on the lock screen. */
internal class AgentSummaryNotification(context: Context, summary: AgentSummary) {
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
            add(context.getString(R.string.app_name))
            if (summary.partial) add(count(R.plurals.live_summary_unavailable, summary.unavailable))
            if (!summary.available) {
                if (!summary.partial) add(context.getString(R.string.live_summary_scope_offline))
            } else if (glyph == LiveGlyph.NeedsInput || glyph == LiveGlyph.Partial) {
                if (glyph == LiveGlyph.Partial && summary.waiting > 0) add(count(R.plurals.live_summary_waiting, summary.waiting))
                if (summary.working > 0) add(context.getString(R.string.live_summary_active, summary.working))
                if (summary.atRest > 0) add(context.getString(R.string.live_summary_rest, summary.atRest))
            } else {
                add(count(R.plurals.live_summary_connected, summary.working + summary.atRest + summary.unknown))
            }
            if (summary.unknown > 0) add(context.getString(R.string.live_summary_unknown, summary.unknown))
        }.joinToString(" · ")
    }

    fun build(builder: NotificationCompat.Builder): Notification = builder
        .setSmallIcon(glyph.icon)
        .setContentTitle(title)
        .setContentText(detail)
        .setShortCriticalText(chip)
        .setTicker("$title, $detail")
        .setColor(glyph.color)
        .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
        .build()
}
