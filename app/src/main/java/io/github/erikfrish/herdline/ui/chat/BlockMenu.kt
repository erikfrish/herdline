package io.github.erikfrish.herdline.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.LocalAgentTransfer

/** Puts [text] on the clipboard as a plain-text clip labelled [label]. */
internal fun copyToClipboard(context: Context, label: String, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
}

/**
 * The one long-press menu of a block of text (code, a diff, a tool's or a subagent's output), shaped like the table
 * cell's: Copy, the full view when [onOpen] is given, and Send to agent where a picker is hosted. TalkBack gets the
 * same menu as the block's "Block actions" long-click action.
 */
@Composable
internal fun BlockMenu(text: String, onOpen: (() -> Unit)?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    val haptics = io.github.erikfrish.herdline.ui.components.rememberHaptics()
    val label = stringResource(R.string.chat_block_actions)
    val context = LocalContext.current
    val transfer = LocalAgentTransfer.current
    val open by rememberUpdatedState(onOpen)
    Box(
        modifier
            .pointerInput(Unit) { detectTapGestures(onLongPress = { haptics.hold(); shown = true }) }
            .semantics { onLongClick(label) { shown = true; true } },
    ) {
        content()
        if (shown) DropdownMenu(true, { shown = false }, Modifier.testTag("chat:block:menu")) {
            DropdownMenuItem(
                { Text(stringResource(R.string.chat_copy)) },
                { shown = false; copyToClipboard(context, "output", text) },
                Modifier.testTag("chat:block:copy"),
            )
            if (onOpen != null) DropdownMenuItem(
                { Text(stringResource(R.string.chat_viewer_open)) },
                { shown = false; open?.invoke() },
                Modifier.testTag("chat:block:open"),
            )
            transfer?.let { send ->
                DropdownMenuItem(
                    { Text(stringResource(R.string.transfer_to_agent)) },
                    { shown = false; send(text) },
                    Modifier.testTag("chat:block:transfer"),
                )
            }
        }
    }
}

/** Whether [text] runs past the lines a tool's output shows by default: only then is there more to open. */
internal fun isLongOutput(text: String): Boolean {
    var lines = 1
    for (i in 0 until text.lastIndex) if (text[i] == '\n' && ++lines > TOOL_TAIL_LINES) return true
    return false
}

/**
 * A tool's or subagent's output ([text], always whole) with the one full view every long block shares: the text
 * in the same viewer as code and diffs, reached by an "Open" row under [content] or the block's long-press menu.
 */
@Composable
internal fun FullOutput(text: String, language: String, colors: ChatColors, modifier: Modifier = Modifier, inset: androidx.compose.ui.unit.Dp = 0.dp, content: @Composable () -> Unit) {
    val long = remember(text) { isLongOutput(text) }
    var wide by androidx.compose.runtime.saveable.rememberSaveable(text) { mutableStateOf(false) }
    if (wide) {
        if (isUnifiedDiff(text)) DiffViewer(text, colors) { wide = false } else CodeViewer(text, language, colors) { wide = false }
    }
    androidx.compose.foundation.layout.Column(modifier) {
        BlockMenu(text, if (long) ({ wide = true }) else null) { content() }
        if (long) androidx.compose.foundation.layout.Box(
            Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clickable(role = Role.Button) { wide = true }.padding(horizontal = inset).testTag("chat:output:open"),
            contentAlignment = androidx.compose.ui.Alignment.CenterStart,
        ) { Text(stringResource(R.string.chat_viewer_open), style = ChatType.action.copy(color = colors.accentText)) }
    }
}
