package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import io.github.erikfrish.herdline.ui.LocalAgentTransfer
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** A long code block opens full screen, searches there, and closing it leaves the chat where it was. */
class ViewerReadingTest {
    @get:Rule val compose = createComposeRule()

    private val code = (1..60).joinToString("\n") { "val line$it = ${if (it % 20 == 0) "needle" else "hay"}" }
    private val md = "```kotlin\n$code\n```"

    @Test fun holdingCopyTransfersTheEntireDiffAndClosesTheViewer() {
        val diff = (1..60).joinToString("\n") { "+added $it" }
        val received = mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(LocalAgentTransfer provides { received.add(it); Unit }) {
                HerdlineTheme(dark = true) { DiffBlock(diff, chatColors(Color.Cyan)) }
            }
        }
        compose.onNodeWithTag("chat:diff:open").performClick()
        compose.onNodeWithTag("chat:viewer:copy").performTouchInput { longClick() }
        compose.onNodeWithTag("chat:viewer").assertDoesNotExist()
        assertEquals(listOf(diff), received)
    }

    @Test fun largeDiffOpensAndCloses() {
        compose.setContent {
            HerdlineTheme(dark = true) {
                DiffBlock((1..60).joinToString("\n") { "+added $it" }, chatColors(Color.Cyan))
            }
        }
        compose.onNodeWithTag("chat:diff:open").performClick()
        compose.onNodeWithTag("chat:viewer").assertExists()
        compose.onNodeWithTag("chat:viewer:close").performClick()
        compose.onNodeWithTag("chat:diff:open").assertExists()
    }

    @Test fun searchCountsHitsAndCloseKeepsTheChatPosition() {
        val scroll = androidx.compose.foundation.ScrollState(0)
        compose.setContent {
            HerdlineTheme(dark = false) {
                Column(Modifier.verticalScroll(scroll)) {
                    androidx.compose.foundation.layout.Spacer(Modifier.height(600.dp))
                    Markdown(md, chatColors(Color(0xFF3366FF)))
                    androidx.compose.foundation.layout.Spacer(Modifier.height(1200.dp))
                }
            }
        }
        compose.onNodeWithTag("chat:code:open").performScrollTo()
        compose.waitForIdle()
        val before = scroll.value
        compose.onNodeWithTag("chat:code:open").performClick()
        compose.onNodeWithTag("chat:viewer").assertExists()
        compose.onNodeWithTag("chat:viewer:search").performClick()
        compose.onNodeWithTag("chat:viewer:query").performTextInput("NEEDLE")
        compose.onNodeWithTag("chat:viewer:count").assertTextEquals("1 / 3")
        compose.onNodeWithTag("chat:viewer:next").performClick()
        compose.onNodeWithTag("chat:viewer:count").assertTextEquals("2 / 3")
        compose.onNodeWithTag("chat:viewer:wrap").performClick()
        compose.onNodeWithTag("chat:viewer:close").performClick()
        compose.onNodeWithTag("chat:viewer").assertDoesNotExist()
        assertEquals(before, scroll.value)
    }

}
