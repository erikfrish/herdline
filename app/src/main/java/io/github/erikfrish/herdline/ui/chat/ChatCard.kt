package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.ui.components.ChoiceColors
import io.github.erikfrish.herdline.ui.components.pressScale

/** The one frame of a live card: native cards, asks and forms. [border] is the outline unless a tone or selection overrides it. */
@Composable
fun ChatCard(
    colors: ChatColors,
    modifier: Modifier = Modifier,
    border: Color = colors.outline,
    padding: Dp = ChatSpace.card,
    content: @Composable () -> Unit,
) {
    Column(
        modifier.fillMaxWidth().clip(ChatShapes.card).border(1.dp, border, ChatShapes.card).background(colors.surf).padding(padding),
        verticalArrangement = Arrangement.spacedBy(ChatSpace.sm),
    ) { content() }
}

enum class ChatButtonKind { Primary, Secondary, Quiet, Danger }

/** The one button set of live cards; the primary action goes last in a [ChatActions] row. */
@Composable
fun ChatButton(
    onClick: () -> Unit,
    colors: ChatColors,
    modifier: Modifier = Modifier,
    kind: ChatButtonKind = ChatButtonKind.Secondary,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val pad = ButtonDefaults.ContentPadding
    // One source for the ripple and the squash, which sits before the button's own clip and background.
    val press = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val face = modifier.pressScale(press, io.github.erikfrish.herdline.ui.components.Press.Button)
    when (kind) {
        ChatButtonKind.Primary -> Button(
            onClick, face, enabled = enabled, contentPadding = pad, interactionSource = press,
            colors = ButtonDefaults.buttonColors(containerColor = colors.accentText, contentColor = colors.bg),
            content = content,
        )
        ChatButtonKind.Danger -> OutlinedButton(
            onClick, face, enabled = enabled, contentPadding = pad, border = BorderStroke(1.dp, colors.err.copy(alpha = 0.4f)), interactionSource = press,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.err), content = content,
        )
        ChatButtonKind.Quiet -> TextButton(
            onClick, face, enabled = enabled, contentPadding = pad, interactionSource = press,
            colors = ButtonDefaults.textButtonColors(contentColor = colors.muted), content = content,
        )
        ChatButtonKind.Secondary -> OutlinedButton(
            onClick, face, enabled = enabled, contentPadding = pad, border = BorderStroke(1.dp, colors.outline), interactionSource = press,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.text), content = content,
        )
    }
}

/** A [ChatButton]'s label. */
@Composable
fun ChatButtonText(text: String) = Text(text, maxLines = 1, softWrap = false, style = ChatType.button)

/** The row of a card's actions, wrapping, right-aligned, primary last. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatActions(modifier: Modifier = Modifier, content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ChatSpace.sm, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(ChatSpace.xs),
        content = content,
    )
}

/** A rounded tab or chip: filled and accent-outlined when [on]. */
@Composable
fun ChatPill(label: String, on: Boolean, colors: ChatColors, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Text(
        label,
        modifier.minimumInteractiveComponentSize().clip(CircleShape).background(if (on) colors.hover else Color.Transparent)
            .border(1.dp, if (on) colors.accentText else colors.outline, CircleShape)
            .selectable(selected = on, role = androidx.compose.ui.semantics.Role.Tab, onClick = onClick).padding(horizontal = 12.dp, vertical = 5.dp),
        color = if (on) colors.text else colors.muted, style = ChatType.label.copy(fontWeight = null), maxLines = 1,
    )
}

/** A scrolling strip of [ChatPill] tabs, [step] the current one. */
@Composable
fun ChatStepTabs(labels: List<String>, step: Int, colors: ChatColors, modifier: Modifier = Modifier, onStep: (Int) -> Unit) {
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(ChatSpace.sm)) {
        labels.forEachIndexed { i, label -> ChatPill(label, i == step, colors) { onStep(i) } }
    }
}

/** The colours of a choice row (radio or check) on a card. */
fun chatChoiceColors(c: ChatColors, text: Color = c.text) = ChoiceColors(c.accentText, text, c.muted, c.dim)
