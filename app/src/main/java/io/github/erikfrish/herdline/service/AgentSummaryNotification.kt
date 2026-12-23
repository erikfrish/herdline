package io.github.erikfrish.herdline.service

import android.app.Notification
import android.content.Context
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.erikfrish.herdline.R

/** Counts only: the same face is safe on the lock screen. [beat] picks the frame of a moving card. */
internal class AgentSummaryNotification(
    private val context: Context,
    private val summary: AgentSummary,
    private val beat: Int = 0,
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
        val ebb = beat % 2 != 0
        val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) nowBarFrame(summary, beat) else null
        builder
            .setSmallIcon(if (ebb) glyph.ebbIcon else glyph.icon)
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
            .setColor(if (ebb) glyph.ebbColor else glyph.color)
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
            .setProgress(frame.progress)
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

/** One still of the bar. [progress] is where the [tracker] stands. */
internal data class NowBarFrame(
    val segments: List<ProgressSegment>,
    val points: List<ProgressPoint>,
    val progress: Int,
    @DrawableRes val tracker: Int?,
)

internal const val BAR_TOTAL = 100

/** The narrowest slice of a count: a thinner one cannot hold its gap and point. */
internal const val MIN_SLICE = 16

/** Waiting never takes so much of the bar that the comet has no road. */
internal const val MAX_WAITING_BESIDE_WORK = 40

/** With the waiting slice, 9 segments at most: past 10 the system merges them all into one. */
internal const val TRACK_CELLS = 8

/**
 * The bar of [summary] at [beat], or null when there is nothing to draw.
 *
 * Working: a comet (copper tail, orange core, ember head) runs one cell a beat and wraps like the
 * connecting weave. Two or more workers send a second one half a track behind, its head a node.
 * Waiting: an amber slice at the start, its halves trading amber and gold. At rest: one sage line.
 */
internal fun nowBarFrame(summary: AgentSummary, beat: Int): NowBarFrame? {
    val total = summary.waiting + summary.working + summary.atRest + summary.unknown
    if (!summary.available || total == 0) return null
    if (!summary.active) {
        // Unread statuses must not look like a calm fleet.
        val calm = liveGlyph(summary) == LiveGlyph.Done
        return NowBarFrame(listOf(ProgressSegment(BAR_TOTAL, if (calm) NowBarInk.Sage else NowBarInk.Track)), emptyList(), BAR_TOTAL, null)
    }

    val waiting = if (summary.waiting == 0) 0 else {
        val most = when {
            summary.working > 0 -> MAX_WAITING_BESIDE_WORK
            summary.waiting < total -> BAR_TOTAL - MIN_SLICE
            else -> BAR_TOTAL
        }
        (summary.waiting.toLong() * BAR_TOTAL / total).toInt().coerceIn(MIN_SLICE, most)
    }
    val lit = if (beat % 2 == 0) NowBarInk.Amber else NowBarInk.Gold
    val dim = if (beat % 2 == 0) NowBarInk.Gold else NowBarInk.Amber

    if (summary.working == 0) {
        val segments = buildList {
            add(ProgressSegment(waiting / 2, lit))
            add(ProgressSegment(waiting - waiting / 2, dim))
            if (waiting < BAR_TOTAL) add(ProgressSegment(BAR_TOTAL - waiting, NowBarInk.Track))
        }
        return NowBarFrame(segments, emptyList(), waiting, R.drawable.ic_nowbar_beacon)
    }

    fun edge(cell: Int) = waiting + (BAR_TOTAL - waiting) * cell / TRACK_CELLS
    // Beat 0 shows the comet whole, for a card that never moves.
    val head = Math.floorMod(beat + 2, TRACK_CELLS)
    val comets = if (summary.working > 1) 2 else 1
    val spacing = TRACK_CELLS / comets
    fun ink(cell: Int) = when (Math.floorMod(head - cell, spacing)) {
        0 -> NowBarInk.Ember
        1 -> NowBarInk.Core
        2 -> NowBarInk.Tail
        else -> NowBarInk.Track
    }
    val segments = buildList {
        if (waiting > 0) add(ProgressSegment(waiting, lit))
        var start = 0
        for (cell in 1..TRACK_CELLS) {
            if (cell < TRACK_CELLS && ink(cell) == ink(start)) continue
            add(ProgressSegment(edge(cell) - edge(start), ink(start)))
            start = cell
        }
    }
    val points = buildList {
        if (waiting > 0) add(ProgressPoint(waiting, dim))
        if (comets == 2) {
            val node = edge((head + spacing) % TRACK_CELLS + 1)
            // The system drops a point on the bar's very end.
            if (node < BAR_TOTAL) add(ProgressPoint(node, NowBarInk.Ember))
        }
    }
    return NowBarFrame(segments, points, edge(head + 1), R.drawable.ic_nowbar_ember)
}

/** Whether the card may spend updates on motion: someone works or waits, and someone can see it. */
internal fun nowBarMoves(summary: AgentSummary?, interactive: Boolean, powerSave: Boolean, animations: Boolean): Boolean =
    summary != null && summary.available && summary.active && interactive && !powerSave && animations
