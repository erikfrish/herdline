package io.github.erikfrish.herdline.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class TodoTextTest {
    @Test
    fun checklistTextBecomesPhasesWithStatuses() {
        val phases = parseTodoText("Overall: 1/3 done.\nImplement\n- [x] a\n- [ ] b (in progress)\nShip:\n- [ ] c")
        assertEquals(listOf("Implement", "Ship"), phases.map { it.name })
        assertEquals(listOf("completed", "in_progress"), phases[0].tasks.map { it.status })
        assertEquals("b", phases[0].tasks[1].content)
        assertEquals("pending", phases[1].tasks.single().status)
    }
}
