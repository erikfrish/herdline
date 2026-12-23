package io.github.erikfrish.herdline.service

import io.github.erikfrish.herdline.core.Agent
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.ShellView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentSummaryTest {
    private fun view(boot: String, agents: List<Pair<String, AgentStatus>>) = ShellView(
        revision = 1, boot = boot, focusedWorkspace = null, focusedTab = null, focusedPane = null, updateAvailable = null,
        workspaces = emptyList(), tabs = emptyList(), panes = emptyList(),
        agents = agents.map { (pane, status) -> Agent(pane, "w1", "w1:t1", null, "omp", null, status, false) },
    )

    private fun node(id: String, connected: Boolean, view: ShellView?) = NodeSnapshot(connected, view)

    @Test
    fun oneDaemonAttachedTwiceCountsItsAgentsOnce() {
        for ((firstBoot, secondBoot) in listOf("b1" to "b1", "core-daemon-42-1" to "core-daemon-42-2")) {
            val agents = listOf("p1" to AgentStatus.Working, "p2" to AgentStatus.Idle)
            val summary = agentSummary(listOf(
                node("a", true, view(firstBoot, agents)),
                node("b", true, view(secondBoot, agents)),
                node("c", true, view("other-daemon", listOf("p1" to AgentStatus.Working))),
            ))
            assertEquals(AgentSummary(working = 2, waiting = 0, idle = 1, done = 0, unknown = 0, connected = 3, unavailable = 0), summary)
        }
    }

    @Test
    fun aLostNodesRetainedViewCountsNoAgentsAndOneUnavailable() {
        val summary = agentSummary(
            listOf(
                node("live", true, view("b1", listOf("p1" to AgentStatus.Idle))),
                node("lost", false, view("b2", listOf("p1" to AgentStatus.Working, "p2" to AgentStatus.Blocked))),
                node("connecting", true, null),
            ),
        )
        assertEquals(AgentSummary(working = 0, waiting = 0, idle = 1, done = 0, unknown = 0, connected = 1, unavailable = 2), summary)
        assertTrue(summary.partial)
        assertFalse(summary.active)
    }

    @Test
    fun noNodesIsAllZeroAndUnavailable() {
        val summary = agentSummary(emptyList())
        assertEquals(AgentSummary(0, 0, 0, 0, 0, 0, 0), summary)
        assertFalse(summary.available)
        assertFalse(summary.partial)
    }

    @Test
    fun manyAgentsAreCountedExactly() {
        val agents = (0 until 200).map { "w$it" to AgentStatus.Working } +
            (0 until 2).map { "b$it" to AgentStatus.Blocked } +
            (0 until 2000).map { "i$it" to AgentStatus.Idle }
        val summary = agentSummary(listOf(node("a", true, view("b1", agents))))
        assertEquals(AgentSummary(working = 200, waiting = 2, idle = 2000, done = 0, unknown = 0, connected = 1, unavailable = 0), summary)
        assertTrue(summary.active)
    }

    @Test
    fun doneAndUnknownKeepTheirOwnCounts() {
        val summary = agentSummary(
            listOf(node("a", true, view("b1", listOf("p1" to AgentStatus.Done, "p2" to AgentStatus.Done, "p3" to AgentStatus.Unknown)))),
        )
        assertEquals(AgentSummary(working = 0, waiting = 0, idle = 0, done = 2, unknown = 1, connected = 1, unavailable = 0), summary)
        assertFalse(summary.active)
        // The card's Idle count holds the finished ones: an agent done with its turn is at rest.
        assertEquals(2, summary.atRest)
    }

    @Test
    fun theNowBarClockRunsOnlyForOneWorkerAndKeepsItsStartWhileThatAgentWorks() {
        val one = agentSummary(listOf(node("a", true, view("b1", listOf("p1" to AgentStatus.Working, "p2" to AgentStatus.Idle)))))
        val two = agentSummary(listOf(node("a", true, view("b1", listOf("p1" to AgentStatus.Working, "p2" to AgentStatus.Working)))))
        val asking = agentSummary(listOf(node("a", true, view("b1", listOf("p1" to AgentStatus.Working, "p2" to AgentStatus.Blocked)))))
        val clock = WorkClock()
        assertEquals(100L, clock.since(one, 100))
        assertEquals("the same agent still working keeps its start", 100L, clock.since(one, 500))
        assertEquals("several working: the counts, no clock", null, clock.since(two, 600))
        assertEquals(null, clock.since(asking, 700))
        assertEquals("working alone again starts anew", 800L, clock.since(one, 800))
    }

    @Test
    fun progressSegmentsScaleByWaitingWorkingAndAtRest() {
        assertEquals(emptyList<ProgressSegment>(), summaryProgressSegments(AgentSummary(0, 0, 0, 0, 0, 1, 0)))
        val mixed = summaryProgressSegments(AgentSummary(working = 2, waiting = 1, idle = 1, done = 0, unknown = 0, connected = 1, unavailable = 0))
        assertEquals(
            listOf(
                ProgressSegment(25, LiveGlyph.NeedsInput.color),
                ProgressSegment(50, LiveGlyph.Working.color),
                ProgressSegment(25, 0xFF3E4650.toInt()),
            ),
            mixed,
        )
        // Even 1 working agent among 200 idle keeps a clear minimum visible slice (14%).
        val tiny = summaryProgressSegments(AgentSummary(working = 1, waiting = 0, idle = 200, done = 0, unknown = 0, connected = 1, unavailable = 0))
        assertEquals(
            listOf(
                ProgressSegment(14, LiveGlyph.Working.color),
                ProgressSegment(86, 0xFF3E4650.toInt()),
            ),
            tiny,
        )
    }
}
