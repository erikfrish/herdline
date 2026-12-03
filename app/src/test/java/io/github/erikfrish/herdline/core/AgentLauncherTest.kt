package io.github.erikfrish.herdline.core

import org.junit.Assert.assertEquals
import org.junit.Test

class AgentLauncherTest {
    @Test
    fun omp_entries_lead_and_the_rest_follow_alphabetically_by_label() {
        val json = """{"launchers":[
            {"kind":"codex","label":"Codex"},
            {"kind":"reviewer","label":"reviewer"},
            {"kind":"claude","label":"Claude Code"},
            {"kind":"omp","label":"OMP"},
            {"kind":"omp-native","label":"OMP native panel"},
            {"kind":"opencode","label":"OpenCode"},
            {"kind":"herdline-omp","label":"OMP with Chat"},
            {"kind":"","label":"skipped"}
        ]}"""
        val launchers = AgentLauncher.parse(json)
        assertEquals(
            listOf("herdline-omp", "omp-native", "omp", "claude", "codex", "opencode", "reviewer"),
            launchers.map { it.kind },
        )
        assertEquals("Claude Code", launchers.first { it.kind == "claude" }.label)
    }
}
