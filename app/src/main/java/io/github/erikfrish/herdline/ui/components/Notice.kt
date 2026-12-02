package io.github.erikfrish.herdline.ui.components

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.chat.ChatColors
import io.github.erikfrish.herdline.ui.chat.ChatType
import io.github.erikfrish.herdline.ui.chat.chatColors

// The regular notice block's layout ([NoticeRow]), shared with its budget in
// [ComposerFit], in dp: padding, bodySmall's line height, the gap above the
// action row, and an action's layout height. A Material button lays out
// 48 dp around its 40 dp container, so its own 4 dp above and below make
// every visible gap 8 dp. A notice is one sentence, at most two lines on a
// phone, also at font scale 1.3.
internal const val NOTICE_PAD_TOP = 8
internal const val NOTICE_PAD_SIDE = 12
internal const val NOTICE_PAD_UNDER_ACTIONS = 4
internal const val NOTICE_LINE = 16
internal const val NOTICE_LINES = 2
internal const val NOTICE_GAP = 4
internal const val NOTICE_ACTION = 48


/**
 * [primary] marks the action that delivers the draft (filled); the rest are
 * outlined. [description] replaces [label] for TalkBack when the label alone
 * would not say where the action leads. A disabled action stays shown.
 */
internal data class NoticeAction(
    val label: String,
    val tag: String? = null,
    val primary: Boolean = false,
    val description: String? = null,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/**
 * The regular notice block: its text, then its actions inline at the end
 * while the text fits one line beside them, or on their own row once it wraps.
 * A [warning] notice sits on the warning background; the rest keep the
 * same layout without it, so the budget is the same either way. Un[padded]
 * (the side column's [ComposerFit.Side]) it is always stacked, its text at
 * most [lines] (the larger editor shows it whole), and its actions
 * share the column's width, however narrow, each still 48 dp tall.
 */
@Composable
internal fun NoticeRow(text: String, actions: List<NoticeAction>, warning: Boolean, accent: Color, modifier: Modifier = Modifier, padded: Boolean = true, lines: Int = NOTICE_LINES) {
    val colors = chatColors(accent)
    // Once the text wrapped beside the actions it stays stacked, so the layout never flips back and forth.
    var wrapped by remember(text) { mutableStateOf(false) }
    val body = @Composable { textModifier: Modifier ->
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = if (warning) colors.blocked else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (padded) Int.MAX_VALUE else lines,
            overflow = if (padded) TextOverflow.Clip else TextOverflow.Ellipsis,
            modifier = textModifier,
            onTextLayout = { if (!wrapped && actions.isNotEmpty() && it.lineCount > 1) wrapped = true },
        )
    }
    // A confirmation or a step in progress keeps the neutral style; the
    // warning block is only for why nothing may go.
    val block = (if (warning) modifier.background(colors.warnBg, MaterialTheme.shapes.medium) else modifier)
        .padding(
            start = NOTICE_PAD_SIDE.dp,
            end = NOTICE_PAD_SIDE.dp,
            top = if (padded) NOTICE_PAD_TOP.dp else 0.dp,
            bottom = if (!padded) 0.dp else if (actions.isEmpty()) NOTICE_PAD_TOP.dp else NOTICE_PAD_UNDER_ACTIONS.dp,
        )
    if (wrapped || !padded) {
        Column(block, verticalArrangement = Arrangement.spacedBy(NOTICE_GAP.dp)) {
            body(Modifier)
            if (actions.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    actions.forEach { NoticeButton(it, colors, if (padded) Modifier else Modifier.weight(1f, fill = false)) }
                }
            }
        }
    } else {
        Row(block, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            body(Modifier.weight(1f))
            actions.forEach { NoticeButton(it, colors) }
        }
    }
}

/** Fit follows this actual layout. A frame losing Insert/Steer must not give the history extra rows. */
@Composable
internal fun FittedWorkingNotice(text: String, alternatives: List<String>, insert: NoticeAction?, accent: Color, modifier: Modifier = Modifier) {
    val colors = chatColors(accent)
    val style = MaterialTheme.typography.bodySmall
    val measurer = rememberTextMeasurer()
    val insertLabel = stringResource(R.string.composer_insert_no_enter)
    val buttonPadding = ButtonDefaults.ContentPadding
    val touchHeight = LocalMinimumInteractiveComponentSize.current
    BoxWithConstraints(
        modifier.background(colors.warnBg, MaterialTheme.shapes.medium)
            .padding(start = NOTICE_PAD_SIDE.dp, end = NOTICE_PAD_SIDE.dp, top = NOTICE_PAD_TOP.dp, bottom = NOTICE_PAD_UNDER_ACTIONS.dp),
    ) {
        val density = LocalDensity.current
        val width = Constraints(maxWidth = constraints.maxWidth)
        val textHeight = with(density) { alternatives.maxOf { measurer.measure(it, style, constraints = width).size.height }.toDp() }
        val labelHeight = with(density) { measurer.measure(insertLabel, ChatType.button, maxLines = 1).size.height.toDp() }
        val actionHeight = maxOf(NOTICE_ACTION.dp, touchHeight, labelHeight + buttonPadding.calculateTopPadding() + buttonPadding.calculateBottomPadding())
        Column(verticalArrangement = Arrangement.spacedBy(NOTICE_GAP.dp)) {
            Text(text, Modifier.heightIn(min = textHeight), color = colors.blocked, style = style)
            // Space only: no invisible button or stale action for TalkBack or taps.
            if (insert == null) Spacer(Modifier.height(actionHeight))
            else NoticeButton(insert, colors, Modifier.heightIn(min = actionHeight))
        }
    }
}

/**
 * One notice action: a Material button, 40 dp drawn in its 48 dp target;
 * filled when it delivers the draft, outlined otherwise, both in the
 * accent's text-safe variant. Its label ellipsizes when [modifier] narrows it.
 */
@Composable
internal fun NoticeButton(action: NoticeAction, colors: ChatColors, modifier: Modifier = Modifier) {
    val target = modifier
        .then(action.tag?.let { Modifier.testTag(it) } ?: Modifier)
        .then(action.description?.let { d -> Modifier.semantics { contentDescription = d } } ?: Modifier)
    val label = @Composable { Text(action.label, style = ChatType.button, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    if (action.primary) {
        // accentText, not the raw accent: under white the NodeColors are
        // 2.9–3.3:1 (Teal 3.24), while their accentText (55% towards black in
        // light, white in dark) is over 10:1 under white or near-black ink.
        val dark = colors.bg.luminance() < 0.5f
        Button(
            onClick = action.onClick,
            enabled = action.enabled,
            modifier = target,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentText,
                contentColor = if (dark) Color(0xFF10151C) else Color.White,
            ),
        ) { label() }
    } else {
        OutlinedButton(
            onClick = action.onClick,
            enabled = action.enabled,
            modifier = target,
            // The raw accent is under 3:1 on the light warning block (Teal 2.85).
            border = BorderStroke(1.dp, colors.accentText),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.accentText),
        ) { label() }
    }
}

