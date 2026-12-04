package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.TranscriptEntry
import io.github.erikfrish.herdline.core.TranscriptKind
import io.github.erikfrish.herdline.core.TranscriptUsage
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** What one answer cost, summed over the assistant messages of its turn. */
data class ReplyMetrics(
    val at: Long?,
    val durationMs: Long?,
    val input: Long,
    val output: Long,
    val cacheRead: Long?,
    val ttftMs: Long?,
) {
    /**
     * Output tokens per second after the first token, when both times are known and the generation
     * after it lasted long enough to mean something (a one-word reply gives no rate).
     */
    val tokensPerSecond: Double?
        get() {
            val d = durationMs ?: return null
            val t = ttftMs ?: return null
            if (d - t < MIN_RATE_WINDOW_MS || output <= 0) return null
            return output / ((d - t) / 1000.0)
        }
}

/** The shortest generation after the first token a tok/s figure is drawn for. */
private const val MIN_RATE_WINDOW_MS = 500L

/** 950, 2.9K, 235K, 1.2M: a token count at a glance. */
fun compactCount(n: Long): String {
    fun one(v: Double, unit: String) = "%.1f".format(Locale.ROOT, v).removeSuffix(".0") + unit
    return when {
        n < 1_000 -> n.toString()
        n < 10_000 -> one(n / 1_000.0, "K")
        n < 1_000_000 -> "${Math.round(n / 1_000.0)}K"
        n < 10_000_000 -> one(n / 1_000_000.0, "M")
        else -> "${Math.round(n / 1_000_000.0)}M"
    }
}

/** 7.8s, 20m16s, 1h02m. */
fun metricDuration(ms: Long): String {
    val s = ms / 1000.0
    return when {
        ms < 60_000 -> "%.1fs".format(Locale.ROOT, s)
        ms < 3_600_000 -> "${ms / 60_000}m%02ds".format(Locale.ROOT, (ms / 1000) % 60)
        else -> "${ms / 3_600_000}h%02dm".format(Locale.ROOT, (ms / 60_000) % 60)
    }
}

/**
 * The line under a reply. By default just the time and how long it took (`16:50 · 20m16s`); [full] adds the tokens:
 * `16:50 · Δ 20m16s · in 2.9K · out 1.8K · cache 235K · ttft 7.8s · 95.7 tok/s`; unknown parts left out, null with nothing to say.
 */
fun metricsLine(m: ReplyMetrics, zone: ZoneId = ZoneId.systemDefault(), full: Boolean = false): String? {
    if (!full) {
        val took = m.durationMs?.takeIf { it > 0 }?.let(::metricDuration) ?: return null
        return (listOfNotNull(clock(m, zone)) + took).joinToString(" · ")
    }
    val tps = m.tokensPerSecond
    val said = m.input > 0 || m.output > 0
    val facts = listOfNotNull(
        m.durationMs?.takeIf { it > 0 }?.let { "Δ ${metricDuration(it)}" },
        if (said) "in ${compactCount(m.input)}" else null,
        if (said) "out ${compactCount(m.output)}" else null,
        m.cacheRead?.takeIf { it > 0 }?.let { "cache ${compactCount(it)}" },
        m.ttftMs?.takeIf { it > 0 }?.let { "ttft ${metricDuration(it)}" },
        tps?.let { (if (it >= 100) Math.round(it).toString() else "%.1f".format(Locale.ROOT, it)) + " tok/s" },
    )
    // A bare time says nothing the message doesn't already, and a bare duration only repeats the short line.
    if (facts.size == 1 && m.durationMs?.let { it > 0 } == true || facts.isEmpty()) return null
    return (listOfNotNull(clock(m, zone)) + facts).joinToString(" · ")
}

private fun clock(m: ReplyMetrics, zone: ZoneId): String? =
    m.at?.let { java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(it).atZone(zone)) }

private fun sum(usages: List<TranscriptUsage>, at: Long?): ReplyMetrics? {
    if (usages.isEmpty()) return null
    fun total(pick: (TranscriptUsage) -> Long?): Long? = usages.mapNotNull(pick).takeIf { it.isNotEmpty() }?.sum()
    return ReplyMetrics(
        at = at,
        durationMs = total { it.durationMs },
        input = usages.sumOf { it.input },
        output = usages.sumOf { it.output },
        cacheRead = total { it.cacheRead },
        ttftMs = usages.firstNotNullOfOrNull { it.ttftMs },
    )
}

/**
 * Metrics per turn of [entries]' current branch: turn 0 is whatever precedes the first user message,
 * turn k the one after the k-th. Assistant messages without a recorded usage add nothing.
 */
fun turnMetrics(entries: List<TranscriptEntry>): List<ReplyMetrics?> {
    val turns = mutableListOf<MutableList<TranscriptEntry>>(mutableListOf())
    for (e in currentBranch(entries)) {
        if (e.kind != TranscriptKind.Message) continue
        if (e.role == "user" && e.blocks.any { it is io.github.erikfrish.herdline.core.TranscriptBlock.Text }) turns += mutableListOf<TranscriptEntry>()
        else if (e.role == "assistant") turns.last() += e
    }
    return turns.map { t -> sum(t.mapNotNull { it.usage }, t.lastOrNull { it.usage != null }?.timestamp) }
}

/** Each reply's metrics line by the key [turnReplies] gives it. */
fun replyMetricLines(lines: List<ChatLine>, entries: List<TranscriptEntry>, zone: ZoneId = ZoneId.systemDefault(), full: Boolean = false): Map<String, String> {
    val turns = turnMetrics(entries)
    val out = HashMap<String, String>()
    var turn = 0
    lines.forEachIndexed { i, line ->
        val item = (line as? ChatLine.Single)?.item
        if (item is ChatItem.User) turn++
        val next = (lines.getOrNull(i + 1) as? ChatLine.Single)?.item
        if (i == lines.lastIndex || next is ChatItem.User) turns.getOrNull(turn)?.let { m -> metricsLine(m, zone, full)?.let { out[line.key] = it } }
    }
    return out
}

/** The session's cost so far: the recorded cost of every assistant message loaded; null with none. */
fun sessionCost(entries: List<TranscriptEntry>): Double? =
    currentBranch(entries).filter { it.role == "assistant" }.mapNotNull { it.usage?.cost }.takeIf { it.isNotEmpty() }?.sum()
