package io.github.erikfrish.herdline.ui.session

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.ReasonCode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * A tab whose pane the phone draws as a card (a desktop-only mod panel, a
 * lost, ended or starting terminal) stays swipeable: a sideways swipe on the
 * card, the content area exactly as SessionScreen builds it, changes tab once.
 * Real touch events, never callbacks.
 */
class PaneCardSwipeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aSwipeOnAnyUnsupportedPaneCardChangesTab() {
        val steps = mutableListOf<Int>()
        var reason by mutableStateOf(ReasonCode.MOD_PANEL)
        compose.setContent {
            MaterialTheme {
                val swipes = Modifier.headerSwipes(enabled = true, target = reason, horizontalOnly = true) { swipe ->
                    when (swipe) {
                        HeaderSwipe.Left -> steps += 1
                        HeaderSwipe.Right -> steps += -1
                        else -> Unit
                    }
                }
                Box(Modifier.size(360.dp, 640.dp).then(if (paneCardSwipes(reason)) swipes else Modifier).testTag("content")) {
                    UnsupportedPaneCard(reason, Color.Blue, closeLabel = R.string.session_close_tab, close = {})
                }
            }
        }
        for (code in listOf(ReasonCode.MOD_PANEL, ReasonCode.TERMINAL_LOST, ReasonCode.TERMINAL_FINISHED, ReasonCode.TERMINAL_STARTING)) {
            reason = code
            compose.waitForIdle()
            steps.clear()
            for (dx in listOf(-1f, 1f, -1f)) {
                compose.onNodeWithTag("content").performTouchInput {
                    down(center)
                    moveTo(center + Offset(dx * 120.dp.toPx(), 0f))
                    up()
                }
                compose.waitForIdle()
            }
            assertEquals(code, listOf(1, -1, 1), steps.toList())
        }
    }
}
