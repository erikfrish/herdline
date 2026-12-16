package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import io.github.erikfrish.herdline.ui.LocalAgentTransfer
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performTouchInput

import android.content.ClipboardManager
import androidx.compose.ui.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Long-holding a table cell offers value, row, table and Markdown copies. */
class TablesReadingTest {
    @get:Rule val compose = createComposeRule()

    private val md = "| Name | Note |\n|---|:---:|\n| a.kt | one<br>two |\n| b.kt | x y |"

    private fun clip(): String {
        var out = ""
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val c = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(ClipboardManager::class.java)
            out = c.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        }
        return out
    }

    private fun pick(tag: String, cell: String): String {
        compose.onNodeWithText(cell, substring = true).performTouchInput { longClick() }
        compose.onNodeWithTag(tag).performClick()
        return clip()
    }

    private fun show() = compose.setContent {
        HerdlineTheme(dark = false) { Column { Markdown(md, chatColors(Color(0xFF3366FF))) } }
    }

    @Test fun theAccessibilityActionCopiesTheSelectedCellWithoutAPointer() {
        show()
        compose.onNodeWithText("a.kt", substring = true).performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNodeWithTag("chat:table:copy_value").performClick()
        assertEquals("a.kt", clip())
    }

    @Test fun copiesValueRowTableAndMarkdown() {
        show()
        assertEquals("a.kt", pick("chat:table:copy_value", "a.kt"))
        assertEquals("b.kt\tx y", pick("chat:table:copy_row", "b.kt"))
        assertEquals("Name\tNote\na.kt\tone two\nb.kt\tx y", pick("chat:table:copy_table", "a.kt"))
        assertEquals("| Name | Note |\n| :--- | :---: |\n| a.kt | one<br>two |\n| b.kt | x y |", pick("chat:table:copy_markdown", "a.kt"))
    }

    @Test fun transferKeepsTableMarkupAndClosesMenu() {
        val received = mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(LocalAgentTransfer provides { received.add(it); Unit }) {
                HerdlineTheme(dark = true) { Markdown(md, chatColors(Color.Cyan)) }
            }
        }
        compose.onNodeWithText("a.kt").performTouchInput { longClick() }
        compose.onNodeWithTag("chat:table:transfer").performClick()
        compose.onNodeWithTag("chat:table:menu").assertDoesNotExist()
        assertEquals(listOf("| Name | Note |\n| :--- | :---: |\n| a.kt | one<br>two |\n| b.kt | x y |"), received)
    }

    @Test fun openWideOffersViewer() {
        show()
        compose.onNodeWithText("a.kt").performTouchInput { longClick() }
        compose.onNodeWithTag("chat:table:open").performClick()
        compose.onNodeWithTag("chat:viewer").assertExists()
        compose.onNodeWithTag("chat:viewer:close").performClick()
        compose.onNodeWithTag("chat:viewer").assertDoesNotExist()
        compose.onNodeWithText("a.kt").assertExists()
    }
}
