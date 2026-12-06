package io.github.erikfrish.herdline.ui.session

import androidx.compose.runtime.MonotonicFrameClock
import io.github.erikfrish.herdline.core.Agent
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Tab
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabSwipeModelTest {
    private val commit = 64f

    @Test
    fun aLetGoPastTheCommitDistanceOrAFlingTowardItOpensTheNeighbour() {
        assertEquals(1, swipeStep(-64f, 0f, commit))
        assertEquals(-1, swipeStep(70f, 0f, commit))
        assertEquals(0, swipeStep(-40f, 0f, commit))
        // A fling carries on for a quarter of its speed: 40 px + 0.25 * 120 px/s is not enough, at 1000 px/s it is.
        assertEquals(0, swipeStep(-40f, -40f, commit))
        assertEquals(1, swipeStep(-40f, -1000f, commit))
    }

    @Test
    fun aFlingBackAgainstTheDragGoesNowhere() {
        assertEquals(0, swipeStep(-80f, 1000f, commit))
        assertEquals(0, swipeStep(80f, -2000f, commit))
    }

    @Test
    fun theEndPillsRubberBandNeverPassesItsReach() {
        assertEquals(0f, rubber(0f, 48f), 0f)
        assertTrue(rubber(80f, 48f) in 15f..17f)
        assertTrue(rubber(10_000f, 48f) < 48f)
        assertTrue(rubber(200f, 48f) > rubber(100f, 48f))
    }

    @Test
    fun timeInStateIsShort() {
        assertEquals("12s", inStateText(12_400))
        assertEquals("4m", inStateText(4 * 60_000L + 59_000))
        assertEquals("2h", inStateText(2 * 3_600_000L))
        assertEquals("3d", inStateText(3 * 86_400_000L))
    }

    private fun tab(id: String, number: Int, status: AgentStatus, label: String = "t$number") =
        Tab(id, "w", number, label, zoomed = false, focused = false, status = status)

    @Test
    fun aTabKeepsItsTimeWhileItKeepsItsStatusAndStartsAgainOnAChange() {
        val first = statusClock(emptyMap(), listOf(tab("a", 1, AgentStatus.Working), tab("b", 2, AgentStatus.Idle)), now = 100)
        val later = statusClock(first, listOf(tab("a", 1, AgentStatus.Working), tab("b", 2, AgentStatus.Blocked)), now = 900)
        assertEquals(100L, later["a"]!!.since)
        assertEquals(StatusSince(AgentStatus.Blocked, 900), later["b"])
        assertFalse("a closed tab is dropped", statusClock(later, listOf(tab("a", 1, AgentStatus.Working)), 1000).containsKey("b"))
    }

    @Test
    fun thePeekNamesTheNeighbourInTheStripsOrderWithWhatItAsks() {
        val tabs = listOf(tab("a", 1, AgentStatus.Idle, "one"), tab("b", 2, AgentStatus.Blocked, "two"), tab("c", 3, AgentStatus.Working, "three"))
        val view = ShellView(
            revision = 1, boot = "b", focusedWorkspace = "w", focusedTab = "a", focusedPane = null, updateAvailable = null,
            workspaces = emptyList(), tabs = tabs, panes = emptyList(),
            agents = listOf(
                Agent("p1", "w", "b", null, "omp", "Reading files", AgentStatus.Working, false),
                Agent("p2", "w", "b", null, "omp", "Allow rm -rf build?", AgentStatus.Blocked, false),
            ),
        )
        val clock = mapOf("b" to StatusSince(AgentStatus.Blocked, 1_000))
        val next = tabPeek(view, tabs, current = "a", step = 1, host = "lab", clock = clock, now = 61_000)!!
        assertEquals("two", next.title)
        assertEquals("the agent that asks speaks for the tab", "Allow rm -rf build?", next.says)
        assertEquals(60_000L, next.inStateMs)
        assertEquals(2 to 3, next.position to next.count)
        assertNull("no tab before the first", tabPeek(view, tabs, "a", -1, "lab", clock, 0))
        assertNull(tabPeek(view, tabs, "c", 1, "lab", clock, 0))
        assertEquals(1, othersWorking(tabs, "a"))
        assertEquals(0, othersWorking(tabs, "c"))
    }

    /** A clock whose frames are 16 ms apart, so the springs settle at once. */
    private object Frames : MonotonicFrameClock {
        private var t = 0L
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = onFrame(t.also { t += 16_000_000L })
    }

    @Test
    fun ticksOnEachArmedFlipAndOnALetGoWithNothingThatWay() = runBlocking(Frames) {
        var ticks = 0
        val steps = mutableListOf<Int>()
        val state = TabSwipeState(this, { ticks++ }, commit, clock = { 0L })
        state.has = { it == 1 }
        state.onStep = { steps += it }
        state.drag(-30f)
        assertEquals(0, ticks)
        state.drag(-70f)
        assertTrue(state.armed)
        state.drag(-50f)
        state.drag(-90f)
        assertEquals("armed, disarmed, armed", 3, ticks)
        state.release(-90f, 0f)
        assertEquals(listOf(1), steps)
        assertEquals("a commit is no tick", 3, ticks)
        // Toward the start of the walk: no armed state, one tick on the let-go, nothing opened.
        state.drag(80f)
        assertFalse(state.armed)
        state.release(80f, 0f)
        assertEquals(4, ticks)
        assertEquals(listOf(1), steps)
    }

    @Test
    fun theSlideInBelongsOnlyToTheTabTheSwipeOpened() = runBlocking(Frames) {
        var now = 0L
        val state = TabSwipeState(this, {}, commit, clock = { now })
        state.has = { true }
        state.release(-100f, 0f)
        assertEquals(1, state.takeLanding())
        assertEquals("taken once", 0, state.takeLanding())
        state.release(100f, 0f)
        now = LANDING_MS + 1
        assertEquals("a tab that came too late is another change", 0, state.takeLanding())
    }

    @Test
    fun theUnderlineLeansTowardThePulledNeighbourUpToThirtyPercentAndNotWhereThereIsNone() = runBlocking(Frames) {
        val state = TabSwipeState(this, {}, commit, clock = { 0L })
        state.has = { it == 1 }
        state.drag(-32f)
        assertEquals(0.15f, state.lean, 1e-4f)
        state.drag(-200f)
        assertEquals("capped at the commit distance", LEAN_SHARE, state.lean, 1e-4f)
        state.drag(40f)
        assertEquals("no tab that way: no lean", 0f, state.lean, 0f)
        assertEquals(-0.15f, leanOf(32f, commit), 1e-4f)
    }
}
