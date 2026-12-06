package io.github.erikfrish.herdline.ui.session

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.ReasonCode
import io.github.erikfrish.herdline.ui.components.TabSwipeSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The passive tab swipe over real touches, never callbacks: a sideways drag anywhere but the edges is
 * the swipe, and is released once; vertical drags still scroll; a child that scrolls sideways (a wide
 * code block) keeps its drag and no swipe starts; a tap under it still clicks; and a card the phone
 * draws for a pane stays swipeable whatever its reason.
 */
class TabSwipeTest {
    @get:Rule
    val compose = createComposeRule()

    /** What the sink heard: every release's direction (-1 a drag to the left), and cancels. */
    private class Heard : TabSwipeSink {
        val releases = mutableListOf<Int>()
        var drags = 0
        var cancels = 0
        override fun drag(dx: Float) { drags++ }
        override fun release(dx: Float, velocityX: Float) { releases += if (dx < 0f) -1 else 1 }
        override fun cancel() { cancels++ }
    }

    private val heard = Heard()

    @Test
    fun aSidewaysDragIsTheSwipeWhileVerticalDragsStillScroll() {
        var scroll: androidx.compose.foundation.ScrollState? = null
        compose.setContent {
            val state = rememberScrollState()
            scroll = state
            Box(Modifier.size(300.dp, 400.dp).tabSwipe(true, heard).testTag("chat")) {
                Text((1..200).joinToString("\n") { "Message $it" }, Modifier.fillMaxSize().verticalScroll(state).testTag("chat:scroll"))
            }
        }
        compose.onNodeWithTag("chat").performTouchInput {
            down(center)
            moveTo(center + Offset(-120.dp.toPx(), 0f), 100)
            up()
        }
        compose.runOnIdle {
            assertEquals(listOf(-1), heard.releases.toList())
            assertTrue("the peek follows the finger", heard.drags > 0)
        }
        compose.onNodeWithTag("chat:scroll").performTouchInput { swipeUp() }
        compose.runOnIdle {
            assertTrue("Chat keeps its vertical scrolling", scroll!!.value > 0)
            assertEquals(listOf(-1), heard.releases.toList())
        }
    }

    @Test
    fun aBlockThatScrollsSidewaysKeepsItsDragAndNeverSwitchesTabs() {
        var wide: androidx.compose.foundation.ScrollState? = null
        compose.setContent {
            val state = rememberScrollState()
            wide = state
            Box(Modifier.size(300.dp, 400.dp).tabSwipe(true, heard).testTag("chat")) {
                // A code block wider than the screen, as Chat draws one.
                Text("x".repeat(400), Modifier.size(300.dp, 80.dp).horizontalScroll(state).testTag("chat:code"), softWrap = false)
            }
        }
        compose.onNodeWithTag("chat:code").performTouchInput {
            down(center)
            moveTo(center + Offset(-120.dp.toPx(), 0f), 100)
            up()
        }
        compose.runOnIdle {
            assertTrue("the block scrolls", wide!!.value > 0)
            assertTrue("no tab switch under a scrolling block", heard.releases.isEmpty())
        }
        // Outside the block the same drag still switches tabs.
        compose.onNodeWithTag("chat").performTouchInput {
            down(Offset(center.x, height - 20f))
            moveTo(Offset(center.x - 120.dp.toPx(), height - 20f), 100)
            up()
        }
        compose.runOnIdle { assertEquals(listOf(-1), heard.releases.toList()) }
    }

    @Test
    fun theEdgesStayBacksAndATapStillClicksWhileASwipeOverItDoesNot() {
        var clicks = 0
        compose.setContent {
            Box(Modifier.size(300.dp, 400.dp).tabSwipe(true, heard).testTag("chat")) {
                Box(Modifier.fillMaxSize().clickable { clicks++ })
            }
        }
        // A touch landing within 24 dp of the left side is Back's.
        compose.onNodeWithTag("chat").performTouchInput {
            down(Offset(8.dp.toPx(), centerY))
            moveTo(Offset(140.dp.toPx(), centerY), 100)
            up()
        }
        // Not the swipe's, so the touch stays the content's own: on a phone system Back takes it, here the clickable does.
        compose.runOnIdle {
            assertTrue(heard.releases.isEmpty())
            assertEquals(0, heard.drags)
            clicks = 0
        }
        compose.onNodeWithTag("chat").performTouchInput {
            down(center)
            up()
        }
        compose.runOnIdle { assertEquals("a tap is still a tap", 1, clicks) }
        compose.onNodeWithTag("chat").performTouchInput {
            down(center)
            moveTo(center + Offset(100.dp.toPx(), 0f), 100)
            up()
        }
        compose.runOnIdle {
            assertEquals(listOf(1), heard.releases.toList())
            assertEquals("the swipe's release never clicks", 1, clicks)
        }
    }

    @Test
    fun aSwipeOnAnyUnsupportedPaneCardIsHeard() {
        var reason by mutableStateOf(ReasonCode.MOD_PANEL)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(360.dp, 640.dp).tabSwipe(true, heard).testTag("content")) {
                    UnsupportedPaneCard(reason, Color.Blue, closeLabel = R.string.session_close_tab, close = {})
                }
            }
        }
        for (code in listOf(ReasonCode.MOD_PANEL, ReasonCode.TERMINAL_LOST, ReasonCode.TERMINAL_FINISHED, ReasonCode.TERMINAL_STARTING)) {
            reason = code
            compose.waitForIdle()
            heard.releases.clear()
            for (dx in listOf(-1f, 1f, -1f)) {
                compose.onNodeWithTag("content").performTouchInput {
                    down(center)
                    moveTo(center + Offset(dx * 120.dp.toPx(), 0f), 100)
                    up()
                }
                compose.waitForIdle()
            }
            assertEquals(code, listOf(-1, 1, -1), heard.releases.toList())
        }
    }
}
