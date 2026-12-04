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
    /** What the provider says the turn cost; null when it reports none. */
    val cost: Double? = null,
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
 * The line under a reply: the time, how long it took, its tokens and, when the provider charged
 * anything, its cost (`16:03 · 6.0s · 338 tok · $0.02`). [full] is the line a tap opens under it,
 * only what the short one doesn't say: `in 85 · out 253 · cache 65K · ttft 3.3s · 42.9 tok/s`.
 * Unknown parts are left out; null with nothing to say.
 */
fun metricsLine(m: ReplyMetrics, zone: ZoneId = ZoneId.systemDefault(), full: Boolean = false): String? {
    val said = m.input > 0 || m.output > 0
    if (!full) {
        val facts = listOfNotNull(
            m.durationMs?.takeIf { it > 0 }?.let(::metricDuration),
            if (said) "${compactCount(m.input + m.output)} tok" else null,
            m.cost?.takeIf { it > 0 }?.let { replyCost(it, Locale.US) },
        )
        // A bare time says nothing the message doesn't already.
        if (facts.isEmpty()) return null
        return (listOfNotNull(clock(m, zone)) + facts).joinToString(" · ")
    }
    val tps = m.tokensPerSecond
    return listOfNotNull(
        if (said) "in ${compactCount(m.input)}" else null,
        if (said) "out ${compactCount(m.output)}" else null,
        m.cacheRead?.takeIf { it > 0 }?.let { "cache ${compactCount(it)}" },
        m.ttftMs?.takeIf { it > 0 }?.let { "ttft ${metricDuration(it)}" },
        tps?.let { (if (it >= 100) Math.round(it).toString() else "%.1f".format(Locale.ROOT, it)) + " tok/s" },
    ).takeIf { it.isNotEmpty() }?.joinToString(" · ")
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
        cost = usages.mapNotNull { it.cost }.takeIf { it.isNotEmpty() }?.sum(),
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
