package io.github.erikfrish.herdline.ui.chat

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** One hold is one outcome: a word selects, the bubble's padding opens the card, a code block opens only its own menu. */
class MessageHoldReadingTest {
    @get:Rule val compose = createComposeRule()

    private fun show(item: ChatItem) = compose.setContent {
        HerdlineTheme(dark = false) {
            ChatRow(item, chatColors(Color(0xFF3366FF)), mutableStateMapOf(), dense = false, onPrefill = {})
        }
    }

    @Test fun holdingAWordSelectsItWithoutTheCard() {
        show(ChatItem.Assistant("a", "alpha", truncated = false))
        compose.onNodeWithText("alpha").performTouchInput { longClick(center) }
        // The system selection menu proves the word got selected, not only that the card stayed away.
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        assertTrue(device.wait(Until.hasObject(By.text("Copy")), 5_000))
        compose.onNodeWithTag("chat:hold_copy").assertDoesNotExist()
    }

    @Test fun holdingTheBubblePaddingOpensTheCard() {
        show(ChatItem.User("u", "alpha"))
        // The tag sits inside the 16 dp padding: 8 dp left of its edge is padding.
        compose.onNodeWithTag("chat:user").performTouchInput {
            down(Offset(-8.dp.toPx(), centerY))
        }
        // No event follows the down, so only the clock can end the hold: the finger is still down.
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithTag("chat:hold_copy").assertExists()
        compose.onNodeWithTag("chat:user").performTouchInput { up() }
    }

    @Test fun holdingACodeBlockOpensOnlyItsMenu() {
        show(ChatItem.Assistant("a", "intro\n\n```kotlin\nval x = 1\n```", truncated = false))
        compose.onNodeWithTag("chat:code").performTouchInput { longClick(Offset(centerX, height - 8.dp.toPx())) }
        compose.onNodeWithTag("chat:block:menu").assertExists()
        compose.onNodeWithTag("chat:hold_copy").assertDoesNotExist()
    }
}
