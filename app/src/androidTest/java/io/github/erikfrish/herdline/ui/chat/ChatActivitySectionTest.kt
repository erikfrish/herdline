package io.github.erikfrish.herdline.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.remember
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasParent
import androidx.compose.ui.test.hasTestTag
import io.github.erikfrish.herdline.core.TranscriptBlock
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import org.junit.Rule
import org.junit.Test

/** The one activity section ending the history: a failed child shows folded, opens on a tap, and finished detail stays in its call. */
class ChatActivitySectionTest {
    @get:Rule val compose = createComposeRule()

    private val colors @androidx.compose.runtime.Composable get() = chatColors(Color(0xFF57C6BC))
    private val kids = listOf(
        Subagent("a", name = "alpha", status = SubagentStatus.Completed),
        Subagent("b", name = "bravo", status = SubagentStatus.Failed, error = "boom"),
        Subagent("c", name = "charlie", status = SubagentStatus.Running),
    )

    @Test fun aFailedChildShowsFoldedAndOpensOnATap() {
        compose.setContent { HerdlineTheme(dark = true) { ChatActivity(null, kids, colors) } }
        compose.onNodeWithTag("chat:activity:subagents").assertIsDisplayed()
        compose.onNodeWithText("failed", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("bravo").assertDoesNotExist()
        compose.onNodeWithTag("chat:activity:subagents").performClick()
        compose.onNodeWithText("bravo", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("charlie", useUnmergedTree = true).assertIsDisplayed()
        // Completed detail lives in its task call, not twice.
        compose.onNodeWithText("alpha").assertDoesNotExist()
    }

    @Test fun aCompletedChildsDetailOpensInItsHistoricalTaskCall() {
        val tool = ChatItem.Tool(
            "t", TranscriptBlock.ToolCall("t", "task", "{}", null, false),
            TranscriptBlock.ToolResult("t", "task", "ok", false, emptyList(), false),
            subagents = listOf(kids[0]),
        )
        compose.setContent { HerdlineTheme(dark = true) { ChatRow(tool, colors, remember { androidx.compose.runtime.mutableStateMapOf() }, false) } }
        compose.onNodeWithText("alpha").assertDoesNotExist()
        compose.onNode(hasParent(hasTestTag("chat:tool")) and hasClickAction()).performClick()
        compose.onNodeWithText("alpha", useUnmergedTree = true).assertIsDisplayed()
    }
}
