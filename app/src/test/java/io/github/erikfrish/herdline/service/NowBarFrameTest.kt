package io.github.erikfrish.herdline.service

import io.github.erikfrish.herdline.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowBarFrameTest {
    private fun fleet(working: Int = 0, waiting: Int = 0, idle: Int = 0, unknown: Int = 0, connected: Int = 1, unavailable: Int = 0) =
        AgentSummary(working, waiting, idle, done = 0, unknown = unknown, connected = connected, unavailable = unavailable)

    private fun frame(summary: AgentSummary) = requireNotNull(nowBarFrame(summary))

    private fun chip(summary: AgentSummary) = summaryChip(summary, "ask", "run", "ok")

    @Test
    fun workingUsesNativeIndeterminateBarWithSingleHerdlineOrangeSegment() {
        val f = frame(fleet(working = 1, idle = 69))
        assertTrue(f.indeterminate)
        assertEquals(listOf(ProgressSegment(BAR_TOTAL, NowBarInk.Core)), f.segments)
        assertTrue(f.points.isEmpty())
        assertNull(f.tracker)
    }

    @Test
    fun waitingAndWorkingUsesNativeIndeterminateBarWithSingleAmberSegment() {
        val f = frame(fleet(working = 2, waiting = 1, idle = 10))
        assertTrue(f.indeterminate)
        assertEquals(listOf(ProgressSegment(BAR_TOTAL, NowBarInk.Amber)), f.segments)
        assertTrue(f.points.isEmpty())
        assertNull(f.tracker)
    }

    @Test
    fun waitingAloneShowsDeterminateAmberSliceAndBeacon() {
        val f = frame(fleet(waiting = 1, idle = 69))
        assertFalse(f.indeterminate)
        assertEquals(MIN_SLICE, f.progress)
        assertEquals(
            listOf(ProgressSegment(MIN_SLICE, NowBarInk.Amber), ProgressSegment(BAR_TOTAL - MIN_SLICE, NowBarInk.Track)),
            f.segments,
        )
        assertEquals(R.drawable.ic_nowbar_beacon, f.tracker)
    }

    @Test
    fun restIsOneStillLineAndUnknownIsNotCalm() {
        val quiet = frame(fleet(idle = 70))
        assertFalse(quiet.indeterminate)
        assertEquals(listOf(ProgressSegment(BAR_TOTAL, NowBarInk.Sage)), quiet.segments)
        assertNull(quiet.tracker)

        val unknown = frame(fleet(unknown = 2))
        assertFalse(unknown.indeterminate)
        assertEquals(listOf(ProgressSegment(BAR_TOTAL, NowBarInk.Track)), unknown.segments)
        assertNull(unknown.tracker)

        assertNull(nowBarFrame(fleet(idle = 5, connected = 0, unavailable = 1)))
        assertNull(nowBarFrame(fleet()))
    }

    @Test
    fun theChipSaysWhatTheCountIsInSevenCharacters() {
        assertEquals("1 run", chip(fleet(working = 1, idle = 5)))
        assertEquals("2 ask", chip(fleet(waiting = 2)))
        assertEquals("asking first, like the bar", "1·2", chip(fleet(working = 2, waiting = 1)))
        assertEquals("70 ok", chip(fleet(idle = 70)))
        assertEquals("?", chip(fleet(working = 1, unavailable = 1)))
        for (summary in listOf(fleet(working = 500), fleet(waiting = 500), fleet(500, 500), fleet(idle = 500))) {
            assertTrue(chip(summary), chip(summary).length <= 7)
        }
    }
}
