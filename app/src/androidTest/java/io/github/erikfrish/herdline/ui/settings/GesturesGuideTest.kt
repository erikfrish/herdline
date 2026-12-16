package io.github.erikfrish.herdline.ui.settings

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import org.junit.Rule
import org.junit.Test

/** The practice session answers real touches and ticks off what was tried; the bottom bar never swipes. */
class GesturesGuideTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show() = compose.setContent { HerdlineTheme(dark = false) { GesturesGuideScreen(onBack = {}) } }

    @Test
    fun aSidewaysSwipeOnContentChangesTab() {
        show()
        compose.onNodeWithTag("guide:content").performTouchInput { swipeLeft(startX = right * 0.9f, endX = left + width * 0.2f) }
        compose.waitForIdle()
        compose.onNodeWithTag("guide:title").assertIsDisplayed()
        compose.onNodeWithText("Ship to production?").assertIsDisplayed()
    }

    @Test
    fun theCrookAndTheEdgeSwipeBothOpenTheSidebar() {
        show()
        compose.onNodeWithTag("guide:crook").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("guide:scrim").assertIsDisplayed()
        compose.onNodeWithTag("guide:scrim").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("guide:scrim").assertDoesNotExist()
        compose.onNodeWithTag("guide:sandbox").performTouchInput { swipeRight(startX = 40f, endX = width * 0.8f, durationMillis = 150) }
        compose.waitForIdle()
        compose.onNodeWithTag("guide:scrim").assertIsDisplayed()
    }

    @Test
    fun theBottomBarDoesNotSwipe() {
        show()
        compose.onNodeWithTag("guide:bar").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithText("Running the tests…").assertIsDisplayed()
    }

    @Test
    fun titleDownOpensTheSidebar() {
        show()
        compose.onNodeWithTag("guide:title").performTouchInput { swipeDown() }
        compose.waitForIdle()
        compose.onNodeWithTag("guide:scrim").assertIsDisplayed()
    }

    @Test
    fun practiceIsRememberedPerStep() {
        show()
        compose.onNodeWithTag("guide:crook").performClick()
        val tried = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Tried")
        val pending = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Not tried yet")
        compose.onNodeWithTag("guide:Crook").performScrollTo().assert(tried)
        compose.onNodeWithTag("guide:TitleUp").performScrollTo().assert(pending)
        compose.onNodeWithTag("guide:reset").performScrollTo().performClick()
        compose.onNodeWithTag("guide:Crook").performScrollTo().assert(pending)
    }
}
