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

    private fun frame(summary: AgentSummary, beat: Int) = requireNotNull(nowBarFrame(summary, beat))

    private fun chip(summary: AgentSummary) = summaryChip(summary, "ask", "run", "ok")

    @Test
    fun theCometRunsForwardOneCellABeatAndLoops() {
        val one = fleet(working = 1, idle = 3)
        assertEquals(
            NowBarFrame(
                listOf(
                    ProgressSegment(12, NowBarInk.Tail),
                    ProgressSegment(13, NowBarInk.Core),
                    ProgressSegment(12, NowBarInk.Ember),
                    ProgressSegment(63, NowBarInk.Track),
                ),
                emptyList(), 37, R.drawable.ic_nowbar_ember,
            ),
            frame(one, 0),
        )
        assertEquals(listOf(37, 50, 62, 75, 87, 100, 12, 25), (0 until TRACK_CELLS).map { frame(one, it).progress })
        assertEquals(frame(one, 0), frame(one, TRACK_CELLS))
    }

    @Test
    fun severalWorkersSendASecondCometWithItsOwnNode() {
        val two = frame(fleet(working = 2), 0)
        assertEquals(2, two.segments.count { it.color == NowBarInk.Ember })
        assertEquals(listOf(ProgressPoint(87, NowBarInk.Ember)), two.points)
    }

    @Test
    fun everyFrameStaysInsideWhatTheSystemDrawsAsSegments() {
        for (working in listOf(0, 1, 2, 200)) for (waiting in listOf(0, 1, 50)) for (idle in listOf(0, 1, 2000)) {
            if (working + waiting + idle == 0) continue
            for (beat in 0 until TRACK_CELLS) {
                val frame = frame(fleet(working, waiting, idle), beat)
                val at = "$working/$waiting/$idle at $beat: $frame"
                assertEquals(at, BAR_TOTAL, frame.segments.sumOf { it.length })
                assertTrue(at, frame.segments.size <= 10)
                assertTrue(at, frame.segments.all { it.length >= 7 })
                assertTrue(at, frame.points.size <= 4)
                assertTrue(at, frame.points.all { it.position in 1 until BAR_TOTAL })
                assertTrue(at, frame.progress in 1..BAR_TOTAL)
            }
        }
    }

    @Test
    fun waitingHoldsTheStartWhileTheCometRunsPastIt() {
        // One of many still gets a slice; most of the fleet still leaves the comet its road.
        for ((summary, slice) in listOf(fleet(1, 1, 200) to MIN_SLICE, fleet(1, 50) to MAX_WAITING_BESIDE_WORK)) {
            val frames = (0 until TRACK_CELLS).map { frame(summary, it) }
            for (frame in frames) {
                assertEquals(slice, frame.segments.first().length)
                assertEquals(slice, frame.points.first().position)
                assertTrue(frame.progress > slice)
            }
            assertEquals(TRACK_CELLS, frames.map { it.progress }.distinct().size)
            assertNotEquals(frames[0].segments.first().color, frames[1].segments.first().color)
        }
    }

    @Test
    fun waitingAlonePulsesInPlace() {
        val asking = fleet(waiting = 1, idle = 1)
        val (even, odd) = frame(asking, 0) to frame(asking, 1)
        assertEquals(listOf(NowBarInk.Amber, NowBarInk.Gold, NowBarInk.Track), even.segments.map { it.color })
        assertEquals(listOf(NowBarInk.Gold, NowBarInk.Amber, NowBarInk.Track), odd.segments.map { it.color })
        assertEquals(50, even.progress)
        assertEquals(even.progress, odd.progress)
        assertEquals(R.drawable.ic_nowbar_beacon, even.tracker)
    }

    @Test
    fun restIsOneStillLineAndUnknownIsNotCalm() {
        val rest = fleet(idle = 8)
        assertEquals(NowBarFrame(listOf(ProgressSegment(BAR_TOTAL, NowBarInk.Sage)), emptyList(), BAR_TOTAL, null), frame(rest, 0))
        assertEquals(frame(rest, 0), frame(rest, 1))
        assertEquals(NowBarInk.Track, frame(fleet(idle = 8, unknown = 1), 0).segments.single().color)
        assertNull(nowBarFrame(fleet(), 0))
        assertNull(nowBarFrame(fleet(connected = 0, unavailable = 1), 0))
    }

    @Test
    fun itMovesOnlyWhenThereIsLifeAndSomeoneToSeeIt() {
        fun moves(summary: AgentSummary?, interactive: Boolean = true, powerSave: Boolean = false, animations: Boolean = true) =
            nowBarMoves(summary, interactive, powerSave, animations)
        assertTrue(moves(fleet(working = 1)))
        assertTrue(moves(fleet(waiting = 1)))
        assertFalse(moves(fleet(idle = 8)))
        assertFalse(moves(null))
        assertFalse(moves(fleet(working = 1), interactive = false))
        assertFalse(moves(fleet(working = 1), powerSave = true))
        assertFalse(moves(fleet(working = 1), animations = false))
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
