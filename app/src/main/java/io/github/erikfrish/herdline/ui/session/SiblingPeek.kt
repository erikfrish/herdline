package io.github.erikfrish.herdline.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.RenderFrame
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.paneTitle
import io.github.erikfrish.herdline.ui.components.AppSheet
import io.github.erikfrish.herdline.ui.terminal.regionLines

internal fun extractPaneExcerpt(frame: RenderFrame?, paneId: String, maxLines: Int = 24): String? {
    if (frame == null || maxLines <= 0) return null
    val rect = frame.panes.firstOrNull { it.id == paneId }?.rect ?: return null
    val lines = regionLines(frame, rect)
    val end = lines.indexOfLast { it.isNotBlank() } + 1
    if (end == 0) return null
    return lines.subList(maxOf(0, end - maxLines), end).joinToString("\n")
}

@Composable
internal fun SiblingPeekSheet(
    paneId: String,
    view: ShellView,
    frame: RenderFrame?,
    onDismiss: () -> Unit,
    onSwitch: (String) -> Unit,
    onInsert: ((String) -> Unit)? = null,
) {
    val excerpt = remember(frame, paneId) { extractPaneExcerpt(frame, paneId) }
    AppSheet(title = view.paneTitle(paneId), onDismiss = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            view.agentIn(paneId)?.let { statusLabel(it.status) }?.let { label ->
                Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(label, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
                }
            }
            Text(
                excerpt ?: stringResource(R.string.peek_empty),
                Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = { onDismiss(); onSwitch(paneId) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.peek_switch))
            }
            OutlinedButton(
                onClick = { if (excerpt != null && onInsert != null) { onDismiss(); onInsert(excerpt) } },
                enabled = excerpt != null && onInsert != null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.peek_insert)) }
        }
    }
}
