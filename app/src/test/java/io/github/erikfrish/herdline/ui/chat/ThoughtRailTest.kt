package io.github.erikfrish.herdline.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThoughtRailTest {
    @Test fun preservesIntroAndSeparateBodiesWhenCombiningTitles() {
        val steps = thoughtSteps("Intro\n\n**Plan**\nFirst\n**Plan** Second\n\nStill checking...\n\nStill checking.\n\n**Plan**")
        assertEquals(listOf(
            ThoughtStep("", "Intro"), ThoughtStep("Plan", "First\nSecond", 2),
            ThoughtStep("checking...", "", 2), ThoughtStep("Plan", ""),
        ), steps)
    }

    @Test fun inlineEmphasisDoesNotTurnProseIntoAHeading() {
        assertTrue(thoughtSteps("I **think** so.\nStill part of this paragraph.").isEmpty())
    }
}
