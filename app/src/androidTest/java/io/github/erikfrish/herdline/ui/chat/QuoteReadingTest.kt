package io.github.erikfrish.herdline.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.Modifier
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import io.github.erikfrish.herdline.ui.LocalAgentTransfer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The selection menu's Quote: it hands the quoted words over and leaves the clipboard alone. */
class QuoteReadingTest {
    @get:Rule val compose = createComposeRule()
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun clip(): String? = compose.runOnUiThread {
        val manager = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.primaryClip?.getItemAt(0)?.text?.toString()
    }

    private fun show(transfer: ((String) -> Unit)? = null, onQuote: ((String) -> Unit)?) {
        compose.runOnUiThread {
            val manager = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            manager.setPrimaryClip(ClipData.newPlainText("keep", "kept"))
        }
        compose.setContent {
            CompositionLocalProvider(LocalAgentTransfer provides transfer) {
                ReplyQuoteScope(onQuote) {
                    Box(Modifier.testTag("reply")) { Markdown("alphabet", chatColors(Color(0xFF57C6BC))) }
                }
            }
        }
        compose.onNodeWithTag("reply").performTouchInput { longClick() }
    }

    @Test fun quoteHandsOverTheSelectionAndKeepsTheClipboard() {
        val got = mutableStateOf<String?>(null)
        show { got.value = it }
        assertTrue(device.wait(Until.hasObject(By.text("Quote")), 5_000))
        device.findObject(By.text("Quote")).click()
        compose.waitUntil(5_000) { got.value != null }
        assertEquals("> alphabet\n\n", got.value)
        assertEquals("kept", clip())
    }

    @Test fun transferUsesRawSelectionEvenWithoutAComposerAndKeepsTheClipboard() {
        val got = mutableStateOf<String?>(null)
        show(transfer = { got.value = it }, onQuote = null)
        val item = By.text("Send to agent")
        if (!device.wait(Until.hasObject(item), 1_000)) device.findObject(By.descContains("More"))?.click()
        device.wait(Until.findObject(item), 5_000).click()
        compose.waitUntil(5_000) { got.value != null }
        assertEquals("alphabet", got.value)
        assertEquals("kept", clip())
    }

    @Test fun copyStillWritesTheClipboardAfterQuote() {
        show { }
        assertTrue(device.wait(Until.hasObject(By.text("Copy")), 5_000))
        device.findObject(By.text("Copy")).click()
        compose.waitUntil(5_000) { clip() == "alphabet" }
    }

    @Test fun withoutAComposerThereIsNoQuote() {
        show(onQuote = null)
        assertTrue(device.wait(Until.hasObject(By.text("Copy")), 5_000))
        assertNull(device.findObject(By.text("Quote")))
    }
}
