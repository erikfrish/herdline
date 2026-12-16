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

/**
 * Adds "Quote" to the system selection menu of the Markdown inside [content]: the selected words go to [onQuote]
 * as a Markdown quote ([quoted]), for the composer to take after its draft. Nothing is copied or sent. A null
 * [onQuote] (no composer to receive it) leaves the menu as it is.
 *
 * The selection's text is only readable through the menu's own Copy item, so Quote runs that item with the
 * clipboard write held back ([QuoteTap]); a plain Copy still reaches the real clipboard. The item shows only
 * while Copy does, that is, over a non-empty selection.
 */
@Composable
internal fun ReplyQuoteScope(onQuote: ((String) -> Unit)?, content: @Composable () -> Unit) {
    if (onQuote == null) {
        content()
        return
    }
    val quote by rememberUpdatedState(onQuote)
    val real = LocalClipboard.current
    val tap = remember(real) { QuoteTap(real) }
    val label = stringResource(R.string.chat_quote_selection)
    val menu = Modifier
        .appendTextContextMenuComponents {
            // The filters run after every builder, so this resets before Copy is seen again.
            tap.copy = null
            item(QuoteKey, label) {
                val taken = tap.take(this) ?: return@item
                quote(quoted(taken))
            }
        }
        .filterTextContextMenuComponents { part ->
            if (part is TextContextMenuItem && part.key === TextContextMenuKeys.CopyKey) tap.copy = part
            part.key !== QuoteKey || tap.copy != null
        }
    CompositionLocalProvider(LocalClipboard provides tap) { Box(menu) { content() } }
}

private data object QuoteKey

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
