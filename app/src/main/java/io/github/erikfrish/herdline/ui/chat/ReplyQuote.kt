package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.LocalAgentTransfer

/**
 * Adds "Quote" and "Send to agent" to the system selection menu of the text inside [content]. Quote hands the selected
 * words to [onQuote] as a Markdown quote ([quoted]), for the composer to take after its draft; Send to agent hands them,
 * as selected, to the agent picker ([LocalAgentTransfer]) for another agent's draft. Nothing is copied or sent. A null
 * [onQuote] drops Quote; with no picker either the menu stays as it is.
 *
 * The selection's text is only readable through the menu's own Copy item, so each runs that item with the clipboard
 * write held back ([QuoteTap]); a plain Copy still reaches the real clipboard. The items show only while Copy does,
 * that is, over a non-empty selection.
 */
@Composable
internal fun ReplyQuoteScope(onQuote: ((String) -> Unit)?, content: @Composable () -> Unit) {
    val transfer = LocalAgentTransfer.current
    if (onQuote == null && transfer == null) {
        content()
        return
    }
    val quote by rememberUpdatedState(onQuote)
    val send by rememberUpdatedState(transfer)
    val real = LocalClipboard.current
    val tap = remember(real) { QuoteTap(real) }
    val quoteLabel = stringResource(R.string.chat_quote_selection)
    val sendLabel = stringResource(R.string.transfer_to_agent)
    val menu = Modifier
        .appendTextContextMenuComponents {
            // The filters run after every builder, so this resets before Copy is seen again.
            tap.copy = null
            if (quote != null) {
                item(QuoteKey, quoteLabel) {
                    val taken = tap.take(this) ?: return@item
                    quote?.invoke(quoted(taken))
                }
            }
            if (send != null) {
                item(TransferKey, sendLabel) {
                    val taken = tap.take(this) ?: return@item
                    send?.invoke(taken)
                }
            }
        }
        .filterTextContextMenuComponents { part ->
            if (part is TextContextMenuItem && part.key === TextContextMenuKeys.CopyKey) tap.copy = part
            (part.key !== QuoteKey && part.key !== TransferKey) || tap.copy != null
        }
    CompositionLocalProvider(LocalClipboard provides tap) { Box(menu) { content() } }
}

private data object QuoteKey

private data object TransferKey

/** The container's [real] clipboard, but for one Copy that [take] runs and keeps for itself. */
private class QuoteTap(private val real: Clipboard) : Clipboard {
    /** The menu's Copy item as of the last time it was built, null when it had none. */
    var copy: TextContextMenuItem? = null
    private var taking = false
    private var taken: String? = null

    /** What the menu's Copy would have written, or null when it wrote nothing. */
    fun take(session: TextContextMenuSession): String? {
        val item = copy ?: return null
        taking = true
        taken = null
        try {
            item.onClick(session)
        } finally {
            taking = false
        }
        return taken?.takeIf { it.isNotBlank() }.also { taken = null }
    }

    override suspend fun getClipEntry(): ClipEntry? = real.getClipEntry()

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        if (taking) taken = clipEntry?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        else real.setClipEntry(clipEntry)
    }
}
