package io.github.erikfrish.herdline.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The composer bar's tab swipe over real touches, with the clock under the test's hand: a committed swipe steps
 * once, leaves the bar off-screen, and brings it back as soon as the shown tab changes, also between tabs of the
 * same name (four `zsh` tabs), well before the 3 s a step that never lands waits.
 */
class ComposerBarSwipeTest {
    @get:Rule val compose = createComposeRule()

    private val steps = mutableListOf<Int>()
    private var current by mutableStateOf("t2")

    private fun host() = compose.setContent {
        Box(
            Modifier.size(360.dp, 64.dp).testTag("bar")
                .composerSwipe(enabled = true, current = current, previous = "zsh", next = "zsh") { steps += it },
        ) {
            Box(Modifier.fillMaxSize().background(Color.Red))
        }
    }

    /** Whether the bar's own content is drawn where it rests: a corner the neighbour's centred name never reaches. */
    private fun barInPlace(): Boolean {
        val image = compose.onNodeWithTag("bar").captureToImage().toPixelMap()
        return image[image.width / 10, image.height / 10] == Color.Red
    }

    @Test fun tabsOfTheSameNameStillReleaseTheBar() {
        host()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("bar").performTouchInput {
            val from = Offset(300.dp.toPx(), 32.dp.toPx())
            down(from)
            for (step in 1..10) moveTo(from - Offset(step * 24.dp.toPx(), 0f))
            up()
        }
        compose.mainClock.advanceTimeBy(400)
        compose.runOnIdle { assertEquals(listOf(1), steps.toList()) }
        assertFalse("the bar waits off-screen for the tab", barInPlace())

        // The next tab is shown; its neighbours have the same names as before.
        compose.runOnIdle { current = "t3" }
        compose.mainClock.advanceTimeBy(100)
        assertTrue("the bar came back with the new tab", barInPlace())
        compose.runOnIdle { assertEquals(listOf(1), steps.toList()) }
    }
}
