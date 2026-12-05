package io.github.erikfrish.herdline.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Read-only details in a bottom sheet (P13): [title] and an ✕ on one row, a
 * scrollable body below. Whatever the user must decide or acknowledge stays a
 * dialog. [closeTag] names the ✕ for tests; the sheet is its own window, so it
 * exposes its content's test tags itself.
 */
@Composable
fun InfoSheet(
    title: String?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    closeTag: String = "sheet:close",
    content: @Composable ColumnScope.() -> Unit,
) {
    AppSheet(title, onDismiss, modifier, closeTag) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}
