package io.github.erikfrish.herdline.data

import io.github.erikfrish.herdline.core.AgentLauncher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NewTabMemoryTest {
    private val listed = listOf("herdline-omp", "claude")

    @Test fun theSheetOpensOnTheAskedThenTheLastThenOmp() {
        assertEquals("claude", newTabChoice("claude", "herdline-omp", listed))
        assertEquals("claude", newTabChoice(null, "claude", listed))
        // Shell last time stays Shell.
        assertNull(newTabChoice(null, "", listed))
        // Never used: omp, with Chat where it can be staged, else bare.
        assertEquals("herdline-omp", newTabChoice(null, null, listed))
        assertEquals("omp", newTabChoice(null, null, listOf("claude", "omp")))
        // Where the native omp can be made, it is the one a fresh sheet opens on.
        assertEquals("omp-native", newTabChoice(null, null, listed + "omp-native"))
        // A last choice this host no longer lists falls back the same way.
        assertEquals("herdline-omp", newTabChoice(null, "codex", listed))
        assertNull(newTabChoice(null, null, listOf("claude")))
    }

    @Test fun aHostsChoiceAndListAreKeptApartFromAnothers() {
        val memory = NewTabMemory(MemoryPrefs())
        memory.chose("a", "claude")
        memory.chose("b", null)
        memory.listed("a", listOf(AgentLauncher("claude", "Claude")))
        assertEquals("claude", memory.lastKind("a"))
        assertEquals("", memory.lastKind("b"))
        assertNull(memory.lastKind("c"))
        assertEquals(listOf(AgentLauncher("claude", "Claude")), memory.launchers("a"))
        assertEquals(emptyList<AgentLauncher>(), memory.launchers("b"))
    }
}
