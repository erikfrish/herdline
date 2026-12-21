package io.github.erikfrish.herdline.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.components.jelly
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.components.rememberTick

internal data class HoldPreview(val text: String, val truncated: Boolean, val lineCount: Int)

/** Count logical lines in the full message, even when only its prefix is displayed. */
internal fun holdCardPreview(text: String, maxChars: Int = 1200): HoldPreview {
    require(maxChars >= 0)
    var end = minOf(text.length, maxChars)
    if (end in 1 until text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
    var lines = if (text.isEmpty()) 0 else 1
    text.forEachIndexed { i, ch ->
        if (ch == '\r' || (ch == '\n' && (i == 0 || text[i - 1] != '\r'))) lines++
    }
    return HoldPreview(text.take(end), end < text.length, lines)
}

internal enum class HoldAction(val label: Int, val tag: String) {
    Copy(R.string.chat_copy, "chat:hold_copy"),
    Quote(R.string.hold_quote, "chat:hold_quote"),
    Edit(R.string.hold_edit, "chat:hold_edit"),
    Rewind(R.string.hold_rewind, "chat:rewind_user"),
    Select(R.string.chat_select_text, "chat:select_user"),
}

internal fun buildHoldActions(user: Boolean, hasText: Boolean, canPrefill: Boolean, canRewind: Boolean) = buildList {
    if (hasText) {
        add(HoldAction.Copy)
        if (canPrefill) add(if (user) HoldAction.Edit else HoldAction.Quote)
    }
    if (user && canRewind) add(HoldAction.Rewind)
    if (hasText) add(HoldAction.Select)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MessageHoldCard(
    text: String,
    user: Boolean,
    agent: String?,
    model: String?,
    metrics: String?,
    details: String?,
    onPrefill: ((String) -> Unit)?,
    onRewind: (() -> Unit)?,
    onSelect: () -> Unit,
    onDismiss: () -> Unit,
) {
    val preview = remember(text) { holdCardPreview(text) }
    val actions = remember(text, user, onPrefill != null, onRewind != null) {
        buildHoldActions(user, text.isNotBlank(), onPrefill != null, onRewind != null)
    }
    val motion = motionAllowed()
    val tick = rememberTick()
    val context = LocalContext.current
    Dialog(onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0.32f) }
        val scale = remember { Animatable(if (motion) 0.92f else 1f) }
        LaunchedEffect(motion) {
            if (motion) scale.animateTo(1f, jelly()) else scale.snapTo(1f)
        }
        val title = stringResource(R.string.chat_message_actions)
        val colors = MaterialTheme.colorScheme
        val type = MaterialTheme.typography
        Surface(
            modifier = Modifier.padding(16.dp).widthIn(max = ProseMaxWidth).fillMaxWidth()
                .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
                .semantics { paneTitle = title },
            shape = MaterialTheme.shapes.extraLarge,
            color = colors.surfaceContainerHigh,
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (user) stringResource(R.string.chat_you) else agent?.takeIf { it.isNotBlank() } ?: stringResource(R.string.hold_assistant),
                        modifier = Modifier.semantics { heading() }, style = type.titleMedium,
                    )
                    if (!model.isNullOrBlank()) Surface(shape = CircleShape, color = colors.secondaryContainer) {
                        Text(model, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = type.labelMedium)
                    }
                }
                if (preview.text.isNotBlank()) Surface(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                    shape = MaterialTheme.shapes.large,
                    color = colors.surface,
                    shadowElevation = 2.dp,
                ) {
                    Text(preview.text, Modifier.verticalScroll(rememberScrollState()).padding(16.dp), style = type.bodyMedium)
                }
                if (preview.truncated) Text(stringResource(R.string.hold_truncated, preview.lineCount), style = type.labelMedium, color = colors.onSurfaceVariant)
                if (!metrics.isNullOrBlank()) Text(metrics, style = type.bodySmall)
                if (!details.isNullOrBlank()) Text(details, style = type.bodySmall, fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant)
                ChatActions(if (user) Modifier.testTag("chat:user_actions") else Modifier) {
                    actions.forEach { action ->
                        FilledTonalButton(
                            modifier = Modifier.testTag(action.tag),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            colors = if (action == HoldAction.Rewind) ButtonDefaults.filledTonalButtonColors(
                                containerColor = colors.errorContainer, contentColor = colors.onErrorContainer,
                            ) else ButtonDefaults.filledTonalButtonColors(),
                            onClick = {
                                tick()
                                onDismiss()
                                when (action) {
                                    HoldAction.Copy -> context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(title, text))
                                    HoldAction.Quote -> onPrefill?.invoke(quoted(text))
                                    HoldAction.Edit -> onPrefill?.invoke(text)
                                    HoldAction.Rewind -> onRewind?.invoke()
                                    HoldAction.Select -> onSelect()
                                }
                            },
                        ) { Text(stringResource(action.label)) }
                    }
                }
            }
        }
    }
}
