package io.github.erikfrish.herdline.ui.chat

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.LocalAgentTransfer

private val TABLE_BREAK = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)

/** A cell's source text on one line: a `<br>` reads as a space, tabs and newlines too, so it fits a TSV field. */
internal fun tableCellText(cell: String): String =
    inlineMarkdown(cell.replace(TABLE_BREAK, " "), androidx.compose.ui.text.SpanStyle()).text
        .replace('\t', ' ').replace('\n', ' ').trim()

/** Row [index] (0 is the header) as tab-separated values. */
internal fun MdBlock.Table.rowTsv(index: Int): String =
    (if (index == 0) header else rows[index - 1]).joinToString("\t", transform = ::tableCellText)

/** The whole table as tab-separated values, header first, one line per row. */
internal fun MdBlock.Table.toTsv(): String = (0..rows.size).joinToString("\n") { rowTsv(it) }

/** The whole table as a GitHub-flavoured Markdown pipe table, alignment kept. */
internal fun MdBlock.Table.toMarkdown(): String {
    fun line(row: List<String>) = row.joinToString(" | ", "| ", " |") { it.replace("|", "\\|") }
    val rule = header.indices.joinToString(" | ", "| ", " |") {
        when (align.getOrNull(it)) {
            ColumnAlign.Center -> ":---:"
            ColumnAlign.End -> "---:"
            ColumnAlign.Start -> ":---"
            null -> "---"
        }
    }
    return (listOf(line(header), rule) + rows.map(::line)).joinToString("\n")
}

/** The long-press menu of one table cell: copy it, its row, the table, or open the table wide. */
@Composable
internal fun TableCellMenu(table: MdBlock.Table, row: Int, column: Int, expanded: Boolean, onDismiss: () -> Unit, onOpen: () -> Unit) {
    val context = LocalContext.current
    fun copy(text: String) {
        copyToClipboard(context, "table", text)
        onDismiss()
    }
    DropdownMenu(expanded, onDismiss, Modifier.testTag("chat:table:menu")) {
        val cell = tableCellText((if (row == 0) table.header else table.rows[row - 1])[column])
        DropdownMenuItem({ Text(stringResource(R.string.chat_table_copy_value)) }, { copy(cell) }, Modifier.testTag("chat:table:copy_value"))
        DropdownMenuItem({ Text(stringResource(R.string.chat_table_copy_row)) }, { copy(table.rowTsv(row)) }, Modifier.testTag("chat:table:copy_row"))
        DropdownMenuItem({ Text(stringResource(R.string.chat_table_copy_table)) }, { copy(table.toTsv()) }, Modifier.testTag("chat:table:copy_table"))
        DropdownMenuItem({ Text(stringResource(R.string.chat_table_copy_markdown)) }, { copy(table.toMarkdown()) }, Modifier.testTag("chat:table:copy_markdown"))
        DropdownMenuItem({ Text(stringResource(R.string.chat_table_open)) }, { onDismiss(); onOpen() }, Modifier.testTag("chat:table:open"))
        LocalAgentTransfer.current?.let { transfer ->
            DropdownMenuItem(
                { Text(stringResource(R.string.transfer_to_agent)) },
                { onDismiss(); transfer(table.toMarkdown()) },
                Modifier.testTag("chat:table:transfer"),
            )
        }
    }
}

/**
 * Calls [onLongPress] on a long hold, with a haptic hold; taps and sideways drags pass through, so the table keeps
 * scrolling. TalkBack offers the same as the node's "Table actions" custom long-click action.
 */
@Composable
internal fun Modifier.onCellLongPress(onLongPress: () -> Unit): Modifier {
    val haptics = io.github.erikfrish.herdline.ui.components.rememberHaptics()
    val label = stringResource(R.string.chat_table_actions)
    val current by rememberUpdatedState(onLongPress)
    return pointerInput(Unit) { detectTapGestures(onLongPress = { haptics.hold(); current() }) }
        .semantics(mergeDescendants = true) { onLongClick(label) { current(); true } }
}
