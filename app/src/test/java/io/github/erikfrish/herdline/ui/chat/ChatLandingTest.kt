package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.MarkerKind
import io.github.erikfrish.herdline.ui.components.BEAT_MS
import io.github.erikfrish.herdline.ui.components.beatPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatLandingTest {
    /** The phase a loop started at [composedAt] shows at [at]: where it started, plus the time it has run. */
    private fun shownAt(composedAt: Long, at: Long, period: Int = BEAT_MS, lag: Int = 0) =
        Math.floorMod(beatPhase(composedAt, period, lag) + (at - composedAt), period.toLong())

    @Test
    fun `glyphs composed at different times show one phase`() {
        // A tab's arc composed now, the drawer's 4.7 s later: in any later frame they agree.
        for (at in listOf(10_000L, 13_333L, 99_999L)) {
            assertEquals(shownAt(5_000L, at), shownAt(9_700L, at))
            assertEquals(shownAt(5_000L, at, BEAT_MS * 2), shownAt(123L, at, BEAT_MS * 2))
        }
    }

    @Test
    fun `the dots keep one evenly spaced wave, however long it runs`() {
        // Each dot trails the one before it by the same lag, after any number of periods.
        for (at in listOf(1_000L, 61_000L, 3_600_000L)) {
            val dots = (0 until 3).map { shownAt(500L, at, lag = it * 150) }
            assertEquals(Math.floorMod(dots[0] - 150, BEAT_MS.toLong()), dots[1])
            assertEquals(Math.floorMod(dots[1] - 150, BEAT_MS.toLong()), dots[2])
        }
    }

    private fun run(from: Long, before: String?) = landStep(ReplyLanding(), running = true, reply = before, now = from, touching = false, onScreen = true).state

    @Test
    fun `a run that ends on a new reply lands it, one that ends on none lands nothing`() {
        val on = run(0L, "r1")
        // While it runs, a newer reply is the one landing; the old one is not.
        assertTrue(on.landing("r2"))
        assertFalse(on.landing("r1"))
        val landed = landStep(on, running = false, reply = "r2", now = 4_000L, touching = false, onScreen = true).state
        assertEquals("r2", landed.landed)
        assertEquals(4_000L, landed.landedAt)
        assertFalse(landed.landing("r2"))
        // Stopped with no new reply: nothing lands, the run is over.
        val stopped = landStep(on, running = false, reply = "r1", now = 4_000L, touching = false, onScreen = true).state
        assertNull(stopped.landed)
        assertNull(stopped.runFrom)
        // A Chat that never saw the run lands nothing either.
        assertNull(landStep(ReplyLanding(), running = false, reply = "r2", now = 1L, touching = false, onScreen = true).state.landed)
    }

    @Test
    fun `only a long turn buzzes, with no finger down, on screen, once per gap`() {
        fun cue(state: ReplyLanding, now: Long, touching: Boolean = false, onScreen: Boolean = true) =
            landStep(state, running = false, reply = "r2", now = now, touching = touching, onScreen = onScreen)
        val on = run(0L, "r1")
        assertFalse(cue(on, 3_000L).cue)
        assertFalse(cue(on, LONG_TURN_MS - 1).cue)
        assertTrue(cue(on, LONG_TURN_MS).cue)
        assertFalse(cue(on, 12_000L, touching = true).cue)
        assertFalse(cue(on, 12_000L, onScreen = false).cue)
        assertEquals(12_000L, cue(on, 12_000L).state.cuedAt)
        // A buzz less than the gap ago keeps this landing quiet; one past it does not.
        val recently = on.copy(cuedAt = 12_000L - LAND_CUE_GAP_MS + 1)
        assertFalse(cue(recently, 12_000L).cue)
        assertTrue(cue(recently, 12_001L).cue)
    }

    @Test
    fun `the Working row ends on a stop line the run wrote, not on an old one`() {
        val asked = listOf<ChatItem>(ChatItem.User("u", "do it"))
        val stopped = asked + ChatItem.Marker("m", MarkerKind.Stopped, "")
        assertTrue(runStopped(stopped, base = "u"))
        assertTrue(runStopped(asked + ChatItem.Marker("m", MarkerKind.StoppedByYou, ""), base = "u"))
        // The stop line was already there when the run began (a send not read yet): it still runs.
        assertFalse(runStopped(stopped, base = "m"))
        // A failed attempt may be retried; a reply is no stop.
        assertFalse(runStopped(asked + ChatItem.Marker("f", MarkerKind.Failed, "529"), base = "u"))
        assertFalse(runStopped(asked, base = null))
    }
}
