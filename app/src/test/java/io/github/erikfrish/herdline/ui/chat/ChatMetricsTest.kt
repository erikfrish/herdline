package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.TranscriptBlock
import io.github.erikfrish.herdline.core.TranscriptEntry
import io.github.erikfrish.herdline.core.TranscriptKind
import io.github.erikfrish.herdline.core.TranscriptUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneOffset

class ChatMetricsTest {
    private val utc = ZoneOffset.UTC

    @Test
    fun countsAreShort() {
        assertEquals("950", compactCount(950))
        assertEquals("2.9K", compactCount(2_900))
        assertEquals("2K", compactCount(2_000))
        assertEquals("12K", compactCount(12_400))
        assertEquals("235K", compactCount(235_000))
        assertEquals("1.2M", compactCount(1_200_000))
        assertEquals("15M", compactCount(15_000_000))
    }

    @Test
    fun durationsRead() {
        assertEquals("7.8s", metricDuration(7_800))
        assertEquals("20m16s", metricDuration(20 * 60_000 + 16_000))
        assertEquals("1h02m", metricDuration(3_600_000 + 2 * 60_000))
    }

    @Test
    fun fullLineLikeTern() {
        // 16:50 UTC
        val at = 16 * 3_600_000L + 50 * 60_000L
        val m = ReplyMetrics(at, 20 * 60_000L + 16_000, 2_900, 1_800, 235_000, 7_800)
        // 1800 / ((1_216_000 - 7_800) / 1000) = 1.49 tok/s
        assertEquals("in 2.9K · out 1.8K · cache 235K · ttft 7.8s · 1.5 tok/s", metricsLine(m, utc, full = true))
    }

    @Test
    fun tokensPerSecondNeedsBothTimes() {
        assertEquals(100.0, ReplyMetrics(null, 11_000, 0, 1_000, null, 1_000).tokensPerSecond!!, 1e-9)
        assertNull(ReplyMetrics(null, 11_000, 0, 1_000, null, null).tokensPerSecond)
        assertNull(ReplyMetrics(null, null, 0, 1_000, null, 1_000).tokensPerSecond)
        assertNull(ReplyMetrics(null, 500, 0, 1_000, null, 1_000).tokensPerSecond)
        // A one-word reply: 4 tokens in 12 ms after the first one is no rate (seen live as "333 tok/s").
        assertNull(ReplyMetrics(null, 3_500, 4, 4, null, 3_488).tokensPerSecond)
    }

    @Test
    fun unknownPartsAreLeftOut() {
        val m = ReplyMetrics(3_600_000L * 9, null, 120, 45, null, null)
        assertEquals("in 120 · out 45", metricsLine(m, utc, full = true))
        assertEquals("in 1 · out 2", metricsLine(ReplyMetrics(null, 1_500, 1, 2, 0, null), utc, full = true))
        assertEquals("in 0 · out 1.2K · ttft 1.0s · 120 tok/s", metricsLine(ReplyMetrics(null, 11_000, 0, 1_200, null, 1_000), utc, full = true))
    }

    @Test
    fun shortLineIsTimeDurationTokensAndCost() {
        val m = ReplyMetrics(3_600_000L * 9, 2_700, 120, 45, 5, 400)
        assertEquals("09:00 · 2.7s · 165 tok", metricsLine(m, utc))
        assertEquals("2.7s · 165 tok", metricsLine(m.copy(at = null), utc))
        assertEquals("09:00 · 165 tok", metricsLine(m.copy(durationMs = null), utc))
        assertEquals("09:00 · 2.7s · 165 tok · $0.02", metricsLine(m.copy(cost = 0.02), utc))
        // A provider that reports no charge shows none, never "$0.00".
        assertEquals("09:00 · 2.7s · 165 tok", metricsLine(m.copy(cost = 0.0), utc))
        assertNull(metricsLine(ReplyMetrics(1_000, null, 0, 0, null, null), utc))
    }

    @Test
    fun nothingKnownSaysNothing() {
        assertNull(metricsLine(ReplyMetrics(1_000, null, 0, 0, null, null), utc, full = true))
        assertNull(metricsLine(ReplyMetrics(null, null, 0, 0, null, null), utc, full = true))
        // Only the time and the duration are known: the short line says them, the details add nothing.
        assertNull(metricsLine(ReplyMetrics(1_000, 700, 0, 0, null, null), utc, full = true))
    }

    @Test
    fun aReplyWithoutUsageCountsNoTokens() {
        val unreported = listOf(entry("u1", null, "user"), entry("a1", "u1", "assistant", usage(0, 0, null)))
        assertNull(usageFacts(null, null, unreported).last)
        val reported = listOf(entry("u1", null, "user"), entry("a1", "u1", "assistant", usage(12, 3, null)))
        assertEquals(15L, usageFacts(null, null, reported).last?.totalTokens)
    }

    private fun entry(id: String, parent: String?, role: String, usage: TranscriptUsage? = null, at: Long? = null, blocks: List<TranscriptBlock> = listOf(TranscriptBlock.Text(id, false))) =
        TranscriptEntry(id, parent, 0, 1, TranscriptKind.Message, role, blocks, at, usage)

    private fun usage(input: Long, output: Long, cost: Double?, cache: Long? = null, dur: Long? = null, ttft: Long? = null) =
        TranscriptUsage(input, output, input + output, cost, cache, null, dur, ttft)

    @Test
    fun turnsSumTheirAssistantMessages() {
        val entries = listOf(
            entry("u1", null, "user"),
            entry("a1", "u1", "assistant", usage(100, 10, 0.5, 1000, 2000, 400), at = 111),
            entry("a2", "a1", "assistant", usage(50, 20, 0.25, null, 1000, 300), at = 222),
            entry("u2", "a2", "user"),
            entry("a3", "u2", "assistant", null),
        )
        val turns = turnMetrics(entries)
        assertEquals(3, turns.size)
        assertNull(turns[0])
        assertEquals(ReplyMetrics(222, 3000, 150, 30, 1000, 400, cost = 0.75), turns[1])
        assertNull(turns[2])
        assertEquals(0.75, sessionCost(entries)!!, 1e-9)
        assertNull(sessionCost(listOf(entry("u1", null, "user"))))
    }

    @Test
    fun linesCarryTheirTurnsMetricsOnTheReplyKey() {
        val entries = listOf(
            entry("u1", null, "user"),
            entry("a1", "u1", "assistant", usage(100, 10, null, null, 2000, 500), at = 3_600_000L * 10),
        )
        val lines = chatLines(chatItems(entries))
        val replies = turnReplies(lines)
        val metrics = replyMetricLines(lines, entries, utc, full = true)
        assertEquals(replies.keys, metrics.keys)
        assertEquals("in 100 · out 10 · ttft 0.5s · 6.7 tok/s", metrics.values.single())
    }
}
