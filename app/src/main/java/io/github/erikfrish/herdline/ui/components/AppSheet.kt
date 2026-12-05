package io.github.erikfrish.herdline.ui.components

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.ui.glass.menuColor
import kotlinx.coroutines.launch

/**
 * The one bottom sheet of the app (P23): fully expanded at once (no half stop),
 * one container colour, and a title row with the ✕ ([SheetCloseButton]) at its
 * trailing end. [header] fills that row before the ✕ (give it weights itself).
 *
 * Scrim tap, back and a swipe down all dismiss through [onDismiss]; M3 offers no
 * way to tell the scrim from a swipe. A sheet that must not lose what is under
 * way (a form being sent) passes `dismissible = false`: then nothing closes it,
 * and the ✕ is not drawn, until it is true again.
 *
 * The sheet is its own window, outside the root that exposes test tags, so it
 * exposes its content's tags itself.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    closeTag: String = "sheet:close",
    dismissible: Boolean = true,
    header: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val open by rememberUpdatedState(dismissible)
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || open })
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = { if (dismissible) onDismiss() },
        sheetState = state,
        containerColor = menuColor(),
        modifier = modifier.semantics { testTagsAsResourceId = true },
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            header()
            if (dismissible) {
                SheetCloseButton(
                    onClose = { scope.launch { state.hide() }.invokeOnCompletion { if (!state.isVisible) onDismiss() } },
                    tag = closeTag,
                )
            }
        }
        content()
    }
}

/** [AppSheet] with a plain title; a null [title] leaves the row to the ✕ alone. */
@Composable
fun AppSheet(
    title: String?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    closeTag: String = "sheet:close",
    dismissible: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) = AppSheet(onDismiss, modifier, closeTag, dismissible, header = {
    if (title != null) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    } else {
        Spacer(Modifier.weight(1f))
    }
}, content = content)
