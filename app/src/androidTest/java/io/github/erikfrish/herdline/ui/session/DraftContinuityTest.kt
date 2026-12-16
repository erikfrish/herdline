package io.github.erikfrish.herdline.ui.session

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.net.Uri
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputContentInfo
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.platform.app.InstrumentationRegistry
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.data.DraftKey
import io.github.erikfrish.herdline.data.DraftStore
import io.github.erikfrish.herdline.data.InstanceRead
import io.github.erikfrish.herdline.data.Node
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DraftContinuityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun keyboardImageAndLargePasteDoNotReplaceEachOther() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val node = Node(name = "Editor", address = "localhost", user = "test")
        val key = DraftKey(node.id, node.session, "pane")
        val store = DraftStore(context.getSharedPreferences("continuity", Context.MODE_PRIVATE))
        val editor = compose.runOnIdle {
            ComposerControllers.acquire(key, store, context, Connection(node)).apply {
                inputs = ComposerInputs(true, true, key.pane, null, null, null, null, InstanceRead.Unread,
                    null, {}, { error("Unexpected delivery") }, { null }, {})
            }
        }
        lateinit var root: View
        var images = emptyList<Uri>()
        try {
            compose.setContent {
                root = LocalView.current
                ComposerBand(
                    editor.value, editor::edit, Color.Blue, "Test", null, agentStatus = null,
                    readOnly = false, menu = false, menuItems = emptyList(), fit = ComposerFit.Regular,
                    noticeActions = emptyList(), inlineNotice = null, onMenu = {}, insertEnabled = true, sendEnabled = true,
                    onInsert = { error("Unexpected insert") }, onSend = { error("Unexpected send") }, destinationMismatch = false,
                    onTerminalKeyboard = {}, onLargerEditor = {}, onFieldFocus = {}, locked = false, inFlight = false,
                    transformation = pasteVisuals(emptyList(), emptyMap(), editor.blocks, Color.Blue),
                    pasteImages = { uris, _ -> images = uris }, blocks = editor.blocks, onToggleBlock = editor::toggleBlock,
                )
            }
            val field = compose.onNodeWithTag("composer:field", useUnmergedTree = true)
            field.performClick()
            val code = "    println(42)\n".repeat(100)
            field.performTextInput(code)
            compose.runOnIdle {
                assertTrue(editor.blocks.single().collapsed)
                val info = EditorInfo()
                val keyboard = checkNotNull(root.onCreateInputConnection(info))
                assertTrue("keyboard offers image paste", info.contentMimeTypes?.contains("image/*") == true)
                val uri = Uri.parse("content://example.org/shared/1")
                val image = InputContentInfo(uri, ClipDescription("image", arrayOf("image/png")), null)
                assertTrue(keyboard.commitContent(image, 0, null))
                assertEquals(listOf(uri), images)
                assertEquals(code, editor.value.text)
                editor.edit(TextFieldValue(code, TextRange(1)))
                assertFalse(editor.blocks.single().collapsed)
                editor.toggleBlock(editor.blocks.single().id)
                assertEquals(code, editor.draft.text)
            }
        } finally {
            compose.runOnIdle { editor.release(); store.forgetNode(node.id) }
        }
    }

    @Test fun anImagePasteKeepsTheUriOutOfThePromptAndCodeRetainsWhitespace() {
        val uri = Uri.parse("content://example.org/shared/1")
        val clip = ClipData("image", arrayOf("image/png"), ClipData.Item(uri))
        var value = TextFieldValue("test", TextRange(1, 3))
        var selected = emptyList<Uri>()
        assertTrue(pasteClip(clip, value, { value = it }) { images, _ -> selected = images })
        assertEquals(listOf(uri), selected)
        assertEquals("test", value.text)
        val code = "    println(42)\n".repeat(100)
        assertTrue(pasteClip(ClipData.newPlainText("code", code), value, { value = it }, null))
        assertEquals("t${code}t", value.text)
        assertEquals(TextRange(1 + code.length), value.selection)
    }

    @Test fun sharePreservesSelectionAndUnsentTextAcrossImmediateBackgroundAndPaneSwitch() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val node = Node(name = "Test", address = "localhost", user = "test")
        val connection = Connection(node)
        val key = DraftKey(node.id, node.session, "pane1")
        val store = DraftStore(context.getSharedPreferences("continuity", Context.MODE_PRIVATE))
        val input = ComposerInputs(true, true, key.pane, null, null, null, null, InstanceRead.Unread,
            null, {}, { error("Unexpected delivery") }, { null }, {})
        instrumentation.runOnMainSync {
            val editor = ComposerControllers.acquire(key, store, context, connection)
            try {
                assertFalse(editor.prefill("Not connected yet"))
                editor.inputs = input
                editor.edit(TextFieldValue("my draft  ", TextRange(1, 5)))
                assertTrue(editor.receive("  log\n    details\n"))
                editor.flush()
                val saved = store.get(key)!!
                assertEquals("my draft  \n  log\n    details\n", saved.text)
                assertEquals(1, saved.selectionStart)
                assertEquals(5, saved.selectionEnd)
                assertNull(saved.sent)
                assertNull(store.get(key.copy(pane = "pane2")))
                editor.inputs = ComposerInputs.None
                assertFalse(editor.receive("not ready"))
            } finally {
                editor.release()
            }
            val restored = ComposerControllers.acquire(key, store, context, connection)
            try {
                assertEquals("my draft  \n  log\n    details\n", restored.value.text)
                assertEquals(TextRange(1, 5), restored.value.selection)
            } finally {
                restored.release()
                store.forgetNode(node.id)
            }
        }
    }
}
