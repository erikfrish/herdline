package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.ui.components.StatusStrip
import io.github.erikfrish.herdline.ui.components.StripSeverity
import io.github.erikfrish.herdline.ui.components.EmphasizedDecelerate
import io.github.erikfrish.herdline.ui.components.Press
import io.github.erikfrish.herdline.ui.components.Rise
import io.github.erikfrish.herdline.ui.components.enter
import io.github.erikfrish.herdline.ui.components.exit
import io.github.erikfrish.herdline.ui.components.jelly
import io.github.erikfrish.herdline.ui.components.pressScale
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.material3.minimumInteractiveComponentSize
import android.content.ClipData
import android.content.ClipboardManager
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Badge
import io.github.erikfrish.herdline.ui.components.CrookSpinner
import androidx.compose.material3.Icon
import io.github.erikfrish.herdline.data.CodeHighlight
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import io.github.erikfrish.herdline.ui.theme.LocalThemeTokens
import io.github.erikfrish.herdline.ui.theme.ensureContrast
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.IngressChildren
import io.github.erikfrish.herdline.core.MarkerKind
import io.github.erikfrish.herdline.core.StopRefused
import io.github.erikfrish.herdline.core.LiveToolRun
import io.github.erikfrish.herdline.core.TranscriptBlock
import androidx.compose.foundation.verticalScroll
import io.github.erikfrish.herdline.core.TranscriptDetachment
import io.github.erikfrish.herdline.core.TranscriptImage
import io.github.erikfrish.herdline.core.TranscriptSteer
import io.github.erikfrish.herdline.ui.components.ChatIcon
import io.github.erikfrish.herdline.ui.components.CopyIcon
import io.github.erikfrish.herdline.ui.components.QuoteIcon
import io.github.erikfrish.herdline.ui.components.StatusLabel
import io.github.erikfrish.herdline.ui.components.rememberTick
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** What the history area shows; Crossfade keys on it, so a fading screen keeps its own state. */
internal enum class ChatPhase { Nothing, Empty, Unavailable, Loading, List }

/**
 * The history's shape while it loads: a question bubble and an answer's
 * lines, breathing faintly; still with motion off. Never a pretend message.
 */
@Composable
internal fun ChatSkeleton(colors: ChatColors, motion: Boolean, modifier: Modifier) {
    // The transition exists only while it may move: a running one asks for a frame every vsync, read or not.
    val glow = if (motion) {
        androidx.compose.animation.core.rememberInfiniteTransition(label = "skeleton").animateFloat(
            0.35f, 0.7f,
            androidx.compose.animation.core.infiniteRepeatable(tween(900), androidx.compose.animation.core.RepeatMode.Reverse),
            label = "skeletonGlow",
        ).value
    } else {
        0.5f
    }
    val shade = colors.border.copy(alpha = glow)
    Column(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp).testTag("chat:loading"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.align(Alignment.End).size(width = 180.dp, height = 40.dp).clip(RoundedCornerShape(16.dp)).background(shade))
        Spacer(Modifier.size(8.dp))
        listOf(0.9f, 0.75f, 0.55f).forEach { width ->
            Box(Modifier.fillMaxWidth(width).height(14.dp).clip(RoundedCornerShape(8.dp)).background(shade))
        }
    }
}

internal fun Gap.dp() = when (this) {
    Gap.None -> 0.dp
    Gap.Turn -> ChatSpace.turn
    Gap.Block -> ChatSpace.block
    Gap.Tool -> ChatSpace.tool
}

/** What a Working row names: the running tool, else Thinking when that is the newest item. */
@Composable
internal fun workingOn(items: List<ChatItem>): String? {
    val last = items.lastOrNull()
    val tool = (items.lastOrNull { it is ChatItem.Tool } as? ChatItem.Tool)?.takeIf { it.running }
    return when {
        // What the agent said it is doing, as OMP shows it; else the tool's name.
        tool != null -> tool.call?.intent ?: tool.call?.name ?: tool.result?.name
        last is ChatItem.Thinking -> stringResource(R.string.chat_thinking)
        else -> null
    }
}

/**
 * A live row under the transcript (a question, an approval, the working or error row): it fades and
 * glides in as the agent asks (P26: 200 ms emphasized-decelerate in, 150 ms out), the rows below
 * making room; still with motion off.
 */
@Composable
internal fun androidx.compose.foundation.lazy.LazyItemScope.LiveGap(content: @Composable () -> Unit) {
    // No fade on the way out: a removed row fading where it stood is drawn over the rows that glide
    // into its place at the list's bottom (the settled approval line over its tool row).
    val arrive = if (io.github.erikfrish.herdline.ui.components.motionAllowed()) {
        Modifier.animateItem(fadeInSpec = enter(), placementSpec = io.github.erikfrish.herdline.ui.components.glide(), fadeOutSpec = null)
    } else Modifier
    Box(arrive.padding(top = ChatSpace.turn)) { content() }
}

/**
 * A question, an approval or an ask card arriving under the transcript (S3): it rises [Rise] from
 * behind the composer edge (the list clips it there) with Glide while it fades in as [LiveGap] does.
 */
@Composable
internal fun androidx.compose.foundation.lazy.LazyItemScope.RisingGap(content: @Composable () -> Unit) {
    LiveGap { Box(Modifier.riseIn(Rise)) { content() } }
}

/**
 * A row that opens, closes or grows (a tool, a run, Thinking) eases to its new height in 200 ms, short
 * enough that a streaming run never lags behind the end the list follows; with motion off it jumps.
 */
@Composable
internal fun Modifier.chatResize(): Modifier =
    if (io.github.erikfrish.herdline.ui.components.motionAllowed()) animateContentSize(enter()) else this

/**
 * The recorded agent kind, then the tab title in a quieter style on the
 * first labelled line; no engine is inferred from message text.
 */
@Composable
internal fun AgentLabel(colors: ChatColors, tabTitle: String?, agent: String) {
    Text(
        agent,
        style = ChatType.label.copy(color = colors.accentText),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(bottom = 4.dp),
    )
}

/**
 * Under a finished reply, as Tern draws it: Copy (the turn's text with its Markdown), then the quiet
 * [metrics] line (`16:03 · 6.0s · 338 tok · $0.02`). A tap on that line opens the rest in place: the token
 * [details] (`in 85 · out 253 · cache 65K · ttft 3.3s · 42.9 tok/s`), Quote, and for the newest reply its
 * recorded model ([meta]). Without a metrics line, Quote and the model sit beside Copy.
 */
@Composable
internal fun CopyReply(reply: String, colors: ChatColors, meta: ChatFooterData? = null, onQuote: ((String) -> Unit)? = null, metrics: String? = null, details: String? = null) {
    val context = LocalContext.current
    val model = meta?.model?.takeIf { it.isNotBlank() }
    val tick = rememberTick()
    var open by remember { mutableStateOf(false) }
    // The tap answers in place: a check for a moment, then Copy again.
    var copied by remember { mutableStateOf(0) }
    LaunchedEffect(copied) { if (copied > 0) { kotlinx.coroutines.delay(1500); copied = 0 } }
    val metricStyle = ChatType.meta.copy(color = colors.dim, fontSize = 12.sp)
    val opens = details != null || onQuote != null || model != null
    val extras = @Composable {
        onQuote?.let { quote -> QuietAction(QuoteIcon, stringResource(R.string.chat_quote), colors, "chat:quote") { tick(); quote(quoted(reply)) } }
        model?.let {
            Text(it, style = metricStyle, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp).testTag("chat:reply_meta"))
        }
    }
    Column {
        // The 48 dp target reaches left of the text start so the 15 dp icon's own edge lines up with the reply text.
        Row(Modifier.offset(x = (-QUIET_INSET).dp), verticalAlignment = Alignment.CenterVertically) {
            QuietAction(if (copied > 0) Icons.Default.Check else CopyIcon, stringResource(if (copied > 0) R.string.chat_copied else R.string.chat_copy), colors, "chat:copy_reply") {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("reply", reply))
                tick()
                copied++
            }
            if (metrics != null) {
                val label = stringResource(R.string.chat_reply_details)
                Text(
                    metrics, style = metricStyle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .wrapContentHeight(Alignment.CenterVertically)
                        .then(if (opens) Modifier.clickable(onClickLabel = label, role = Role.Button) { tick(); open = !open } else Modifier)
                        .padding(horizontal = 4.dp)
                        .testTag("chat:reply_metrics"),
                )
            } else {
                extras()
            }
        }
        if (metrics != null) {
            val still = !io.github.erikfrish.herdline.ui.components.motionAllowed()
            AnimatedVisibility(
                open,
                enter = if (still) androidx.compose.animation.EnterTransition.None else androidx.compose.animation.fadeIn() + androidx.compose.animation.expandVertically(),
                exit = if (still) androidx.compose.animation.ExitTransition.None else androidx.compose.animation.fadeOut() + androidx.compose.animation.shrinkVertically(),
            ) {
                // Same inset as the line above: the details sit under the metrics text, Quote under Copy.
                Column(Modifier.offset(x = (-QUIET_INSET).dp)) {
                    details?.let {
                        Text(it, style = metricStyle, maxLines = 3, modifier = Modifier.padding(start = 52.dp, end = 4.dp).testTag("chat:reply_details"))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) { extras() }
                }
            }
        }
    }
}

/** Half of a quiet action's 48 dp target beyond its 15 dp icon. */
private const val QUIET_INSET = 16.5f

/** [text] as a Markdown quote, ready for the user's reply below it. */
internal fun quoted(text: String): String = text.trimEnd().lines().joinToString("\n") { "> $it" } + "\n\n"

/** A small icon action in a message's quiet line: 48 dp to hit, drawn at 15 dp, said by [label]. */
@Composable
private fun QuietAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, colors: ChatColors, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).let { m ->
            val press = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            m.pressScale(press, io.github.erikfrish.herdline.ui.components.Press.Icon).clip(CircleShape)
                .clickable(interactionSource = press, indication = androidx.compose.material3.ripple(), role = Role.Button, onClickLabel = label, onClick = onClick)
        }
            .semantics { contentDescription = label }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        // Copy's check pops in as the Send face does, so "done" looks the same everywhere; Copy fades back.
        val motion = io.github.erikfrish.herdline.ui.components.motionAllowed()
        AnimatedContent(
            icon,
            transitionSpec = {
                when {
                    !motion -> androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
                    targetState == Icons.Default.Check -> (scaleIn(jelly(0.001f), 0.6f) + fadeIn(tween(120))) togetherWith fadeOut(tween(100))
                    else -> fadeIn(exit()) togetherWith fadeOut(exit())
                }
            },
            label = "quietIcon",
        ) { Icon(it, null, Modifier.size(16.dp), tint = colors.muted) }
    }
}

/**
 * A message's one long-press arbiter. Compose's selection gesture does not consume the down, so a parent
 * `detectTapGestures` would fire beside it. The text is a child: it gets the down first (Main pass is bottom-up), its
 * long-press wait starts first and so ends first, and it writes [selection] in that same call. [onHold] therefore runs
 * as the hold completes, finger still down, only when nothing got selected; the rest of the press is then taken from
 * the children, so no selection can follow. A gesture whose down a child took ([OwnsPress]) is not this one's at all.
 */
private fun Modifier.messageHold(selection: SelectionState, onPress: (Boolean) -> Unit, onHold: () -> Unit): Modifier = pointerInput(selection) {
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false)
        if (first.isConsumed) return@awaitEachGesture
        onPress(true)
        try {
            // Ends early on a lift, a second finger, a drag (a scroll) or a move a child consumed.
            val ended = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == first.id } ?: break
                    if (event.changes.size > 1 || !change.pressed || change.isConsumed ||
                        (change.position - first.position).getDistance() > viewConfiguration.touchSlop
                    ) break
                }
                true
            }
            if (ended == null && selection.selectedTexts.none { it.isNotEmpty() }) {
                onHold()
                do {
                    val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        } finally {
            onPress(false)
        }
    }
}

private data object MessageActionsKey

@Composable
private fun HoldableMessage(
    text: String,
    colors: ChatColors,
    user: Boolean,
    onPrefill: ((String) -> Unit)?,
    onRewind: (() -> Unit)? = null,
    agent: String? = null,
    model: (() -> String?)? = null,
    metrics: String? = null,
    details: String? = null,
    content: @Composable (Modifier, Boolean, SelectionState) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var down by remember { mutableStateOf(false) }
    val selection = rememberSelectionState()
    val haptics = io.github.erikfrish.herdline.ui.components.rememberHaptics()
    val label = stringResource(R.string.chat_message_actions)
    // A long press on a word selects it; beside the text (padding, blank area) it opens the card, and so do the
    // selection menu's "Message actions" and the accessibility long-click, so Edit and Rewind stay reachable.
    val hold = if (text.isBlank() && onRewind == null) Modifier else Modifier
        .appendTextContextMenuComponents {
            item(MessageActionsKey, label) { close(); selection.clear(); open = true }
        }
        .messageHold(selection, onPress = { down = it }, onHold = { haptics.hold(); open = true })
        .semantics { onLongClick(label) { open = true; true } }
    content(hold, down, selection)
    if (open) MessageHoldCard(
        text, user, agent, model?.invoke(), metrics, details, onPrefill, onRewind,
        onDismiss = { open = false },
    )
}

@Composable
internal fun LoadOlder(loading: Boolean, colors: ChatColors, onLoad: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        if (loading) {
            CrookSpinner(Modifier.size(18.dp), color = colors.accent)
        } else {
            Text(
                stringResource(R.string.chat_load_older),
                style = ChatType.button.copy(color = colors.accentText),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onLoad)
                    .padding(horizontal = 16.dp, vertical = 15.dp)
                    .testTag("chat:older"),
            )
        }
    }
}

/** A session with nothing in it yet: a bubble, the fact, and where to start. */
@Composable
internal fun EmptyChat(colors: ChatColors, modifier: Modifier) {
    Column(modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(ChatIcon, null, Modifier.size(40.dp), tint = colors.border)
        Text(
            stringResource(R.string.chat_empty),
            style = ChatType.body.copy(color = colors.muted),
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("chat:empty"),
        )
        Text(stringResource(R.string.chat_empty_hint), style = ChatType.meta.copy(color = colors.dim), textAlign = TextAlign.Center)
    }
}

/** Back to the newest message from a history read with nothing new below: an arrow in a 48 dp circle. */
@Composable
internal fun JumpToLatest(colors: ChatColors, modifier: Modifier, writing: Boolean, onClick: () -> Unit) {
    val spoken = if (writing) stringResource(R.string.chat_jump_writing) else stringResource(R.string.chat_jump_latest)
    val press = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Box(
        modifier
            .size(CompactPillSize)
            .pressScale(press, Press.Button)
            .clip(CircleShape)
            .background(colors.surf)
            .border(1.dp, colors.border, CircleShape)
            .clickable(interactionSource = press, indication = androidx.compose.material3.ripple(), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = spoken }
            .testTag("chat:jump_latest"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(24.dp), tint = colors.accentText)
        if (writing) Box(Modifier.align(Alignment.TopEnd).padding(9.dp).size(7.dp).background(colors.accent, CircleShape))
    }
}

/** [compact]: arrow over the bare count in one 48 dp square; the full plural is still what TalkBack reads. */
@Composable
internal fun LatestPill(count: Int, colors: ChatColors, modifier: Modifier, compact: Boolean, onClick: () -> Unit) {
    val spoken = pluralStringResource(R.plurals.chat_latest_new, count, count)
    val shape = if (compact) MaterialTheme.shapes.medium else CircleShape
    val press = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val frame = modifier
        // A floor, not a size: at large font scales the count needs more than 48 dp and must not clip.
        .then(if (compact) Modifier.sizeIn(minWidth = CompactPillSize, minHeight = CompactPillSize) else Modifier.minimumInteractiveComponentSize().height(PillHeight))
        .pressScale(press, Press.Button)
        .clip(shape)
        .background(colors.surf)
        .border(1.dp, colors.border, shape)
        .clickable(interactionSource = press, indication = androidx.compose.material3.ripple(), role = Role.Button, onClick = onClick)
        .semantics { contentDescription = spoken }
        .testTag("chat:latest")
    if (compact) {
        Column(frame, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(16.dp), tint = colors.accentText)
            RollingCount(count) {
                Text(
                    if (it > 99) "99+" else it.toString(),
                    style = ChatType.button.copy(color = colors.accentText),
                    maxLines = 1,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
        }
    } else {
        Row(
            frame.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(16.dp), tint = colors.accentText)
            RollingCount(count) { Text(pluralStringResource(R.plurals.chat_latest_new, it, it), style = ChatType.button.copy(color = colors.accentText), modifier = Modifier.clearAndSetSemantics {}) }
        }
    }
}

/** A count that changes rolls: the new number slides up a third of its height in 150 ms while the old one leaves; still with motion off. */
@Composable
private fun RollingCount(count: Int, content: @Composable (Int) -> Unit) {
    val motion = io.github.erikfrish.herdline.ui.components.motionAllowed()
    AnimatedContent(
        count,
        transitionSpec = {
            if (motion) (slideInVertically(tween(150, easing = EmphasizedDecelerate)) { it / 3 } + fadeIn(tween(150))) togetherWith (slideOutVertically(tween(150)) { -it / 3 } + fadeOut(tween(100)))
            else androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
        },
        label = "latestCount",
    ) { content(it) }
}

/**
 * The user's own message: a bubble at the list's end edge, as chats put it, at most [BubbleMaxWidth]
 * wide, so in landscape or on a wide window it sits at the edge, never mid-screen (B6); its container drawn at [alpha] strength
 * (pale while it has left the editor but the history doesn't show it yet); [above] says how OMP took it
 * in, [below] where a send still on its way stands.
 */
@Composable
private fun UserBubble(text: String, colors: ChatColors, dense: Boolean, modifier: Modifier = Modifier, alpha: () -> Float = { 1f }, tag: String = "chat:user", above: String? = null, below: (@Composable () -> Unit)? = null, images: List<TranscriptImage> = emptyList(), hold: Modifier = Modifier, selection: SelectionState? = null, down: Boolean = false) {
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        // The small corner points at the end edge, where the turn sits; it mirrors in RTL.
        val shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomEnd = 4.dp, bottomStart = 16.dp)
        val bubbleWidth = minOf(maxWidth * 0.85f, BubbleMaxWidth)
        Column(horizontalAlignment = Alignment.End) {
            above?.let { Text(it, style = ChatType.meta.copy(color = colors.muted), modifier = Modifier.padding(bottom = 4.dp).testTag("chat:steer")) }
            // One hold, one outcome, over the text and its attachments alike: a long press on a word selects it
            // (see [messageHold]); on the padding or an attachment it opens the message's actions.
            Column(
                horizontalAlignment = Alignment.End,
                modifier = hold,
            ) {
            if (text.isNotBlank()) Box(
                Modifier
                    .widthIn(max = bubbleWidth)
                    .pressScale(down, Press.Panel)
                    .clip(shape)
                    // A send in flight fades its container toward the page; the text stays at full contrast.
                    .drawBehind { drawRect(androidx.compose.ui.graphics.lerp(colors.bg, colors.userBubble, alpha())) }
                    .border(1.dp, colors.bubbleEdge, shape)
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .testTag(tag),
            ) {
                Markdown(text, colors, dense = dense, selection = selection ?: rememberSelectionState())
            }
            if (images.isNotEmpty()) {
                Row(Modifier.padding(top = 6.dp).widthIn(max = bubbleWidth).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    images.forEach { ChatImageThumb(it, colors) }
                }
            }
            }
            below?.invoke()
        }
    }
}

/**
 * A send the history doesn't show yet, there the moment it left the editor: with a small progress
 * while it is on its way, a check once the agent took it (and, after a while, that it waits
 * for the step under way), or solid with Retry and Edit when it was refused. Nothing here blocks the
 * composer; the phase changes in place, the alpha eased between them.
 */
@Composable
internal fun OutgoingBubble(out: Outgoing, colors: ChatColors, dense: Boolean, modifier: Modifier) {
    val phase = out.phase
    val motion = io.github.erikfrish.herdline.ui.components.motionAllowed()
    val alpha = animateFloatAsState(
        when (phase) {
            // As solid as it will stay in the history: a message sent looks sent.
            OutgoingPhase.Sending, OutgoingPhase.Sent, OutgoingPhase.Queued, OutgoingPhase.Failed -> 1f
            OutgoingPhase.Unconfirmed -> 0.8f
        },
        io.github.erikfrish.herdline.ui.components.motionSpec(motion, enter()),
        label = "outgoingAlpha",
    )
    UserBubble(out.text, colors, dense, modifier, alpha = { alpha.value }, tag = "chat:outgoing", below = { OutgoingStatus(out, phase, colors, motion) })
}

/** The one quiet line under a send on its way, by [phase]; it changes in place, never moving the bubble. */
@Composable
private fun OutgoingStatus(out: Outgoing, phase: OutgoingPhase, colors: ChatColors, motion: Boolean) {
    val doubtful by produceState(System.currentTimeMillis() - out.takenAt >= OUTGOING_DOUBT_MS, out, out.takenAt) {
        val left = OUTGOING_DOUBT_MS - (System.currentTimeMillis() - out.takenAt)
        value = left <= 0
        if (left > 0) kotlinx.coroutines.delay(left)
        value = true
    }
    val tick = rememberTick()
    androidx.compose.animation.AnimatedContent(
        phase,
        transitionSpec = {
            (fadeIn(if (motion) enter() else tween(0)) togetherWith fadeOut(if (motion) exit() else tween(0)))
                .using(androidx.compose.animation.SizeTransform(clip = false) { _, _ -> if (motion) enter() else androidx.compose.animation.core.snap() })
        },
        contentAlignment = Alignment.CenterEnd,
        label = "outgoingStatus",
    ) { shown ->
        val meta = ChatType.meta.copy(color = colors.muted)
        when (shown) {
            OutgoingPhase.Sending -> Row(
                Modifier.padding(top = 4.dp).heightIn(min = 16.dp).testTag("chat:outgoing_sending"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                WorkingDots(colors)
                Text(stringResource(R.string.chat_outgoing_sending), style = meta)
            }
            OutgoingPhase.Sent -> Row(
                Modifier.padding(top = 4.dp).heightIn(min = 16.dp).testTag("chat:outgoing_sent"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (doubtful) {
                    Text(stringResource(R.string.chat_outgoing_unconfirmed), style = meta, modifier = Modifier.testTag("chat:outgoing_doubt"))
                } else {
                    Icon(Icons.Default.Check, null, Modifier.size(12.dp), tint = colors.muted)
                    Text(stringResource(R.string.chat_outgoing_sent), style = meta)
                }
            }
            OutgoingPhase.Queued -> Row(Modifier.padding(top = 4.dp).heightIn(min = 16.dp).testTag("chat:outgoing_queued"), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.chat_outgoing_unconfirmed), style = meta)
            }
            // No answer either way: said without a spinner; the composer's notice holds Check. It stays until
            // the history shows it or the user lets it go.
            OutgoingPhase.Unconfirmed -> Row(Modifier.testTag("chat:outgoing_unconfirmed"), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.chat_outgoing_not_confirmed), style = meta, modifier = Modifier.padding(end = 4.dp))
                out.onDiscard?.let { discard -> OutgoingAction(stringResource(R.string.chat_outgoing_discard), colors, "chat:outgoing_discard") { tick(); discard() } }
            }
            OutgoingPhase.Failed -> @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class) androidx.compose.foundation.layout.FlowRow(Modifier.testTag("chat:outgoing_failed"), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.chat_outgoing_failed), style = ChatType.meta.copy(color = colors.err), modifier = Modifier.padding(end = 4.dp))
                // Another session runs in the pane now: the one tap says where it goes, in words; else the circular arrow.
                out.onRetry?.let { retry ->
                    if (out.toNewSession) OutgoingAction(stringResource(R.string.composer_send_new_session), colors, "chat:outgoing_retry") { tick(); retry() }
                    else OutgoingIcon(Icons.Default.Refresh, stringResource(R.string.chat_outgoing_retry), colors.accentText, "chat:outgoing_retry") { tick(); retry() }
                }
                out.onEdit?.let { edit -> OutgoingAction(stringResource(R.string.chat_outgoing_edit), colors, "chat:outgoing_edit") { tick(); edit() } }
                out.onDismiss?.let { dismiss -> OutgoingIcon(Icons.Default.Close, stringResource(R.string.chat_outgoing_dismiss), colors.muted, "chat:outgoing_dismiss") { tick(); dismiss() } }
            }
        }
    }
}

/** A quiet icon action, 48 dp to touch, named for TalkBack. */
@Composable
private fun OutgoingIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tint: Color, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(20.dp), tint = tint)
    }
}

@Composable
private fun OutgoingAction(label: String, colors: ChatColors, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp).testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = ChatType.action.copy(color = colors.accentText))
    }
}

/** How long a send waits for its answer before its bubble shows a progress. */
internal const val OUTGOING_SPINNER_MS = 300L

@Composable
internal fun ChatRow(
    item: ChatItem,
    colors: ChatColors,
    expanded: MutableMap<String, Boolean>,
    dense: Boolean,
    onPrefill: ((String) -> Unit)? = null,
    onRewind: (() -> Unit)? = null,
    agent: String? = null,
    model: (() -> String?)? = null,
    metrics: String? = null,
    details: String? = null,
) {
    val open = expanded[item.key] == true
    val toggle = { expanded[item.key] = !open }
    when (item) {
        // The row ends on the prose edge, so a bubble never sits far right of the reply.
        is ChatItem.User -> Column(horizontalAlignment = Alignment.End) {
            HoldableMessage(item.text, colors, user = true, onPrefill = onPrefill, onRewind = onRewind) { hold, down, selection ->
                UserBubble(item.text, colors, dense, images = item.images, hold = hold, selection = selection, down = down)
            }
        }
        is ChatItem.Assistant -> Column(Modifier.fillMaxWidth()) {
            // A reply still being written reads its own text here, so only this row recomposes as it grows,
            // shows it as it is revealed, and the Markdown heals its open end; the same blocks once finished.
            val text = if (item.streaming) LocalLiveText.current[item.key] ?: item.text else item.text
            val shown = revealed(text, item.streaming)
            HoldableMessage(shown, colors, user = false, onPrefill = onPrefill, agent = agent, model = model, metrics = metrics, details = details) { hold, _, selection ->
                Markdown(shown, colors, modifier = Modifier.fillMaxWidth().testTag("chat:assistant").then(hold), dense = dense, selection = selection, streaming = item.streaming)
            }
            if (item.truncated) Text(stringResource(R.string.chat_truncated), style = ChatType.meta.copy(color = colors.dim), modifier = Modifier.padding(top = 4.dp))
        }
        is ChatItem.Thinking -> {
            val count = remember(item.text) { item.text.trimEnd().lines().size }
            val steps = remember(item.text) { thoughtSteps(item.text) }
            val hint = steps.lastOrNull()?.let { if (it.count > 1) "${it.title} ×${it.count}" else it.title }
            Aside(pluralStringResource(R.plurals.chat_thought_lines, count, count), hint, colors, open, toggle, italic = true, ink = thinkingInk(colors), bar = thinkingInk(colors)) {
                ThoughtRail(item.text, steps, colors)
            }
        }
        is ChatItem.Tool -> ToolRow(item, colors, expanded)
        // A harness notice reads as one quiet line, its own first line as the hint; it opens to the whole.
        is ChatItem.Note -> Aside(
            if (item.role == "custom") stringResource(R.string.chat_note_notice) else item.role,
            item.text.lineSequence().firstOrNull { it.isNotBlank() },
            colors, open, toggle, italic = false,
        ) {
            Markdown(item.text, colors, color = colors.muted, dense = dense)
        }
        is ChatItem.Compaction -> CompactionDivider(colors, open, toggle) {
            Markdown(item.summary, colors, color = colors.muted, dense = dense)
        }
        is ChatItem.Boundary -> HistoryBoundary(colors)
        is ChatItem.Marker -> MarkerRow(item, colors)
        is ChatItem.Image -> Box(Modifier.widthIn(max = LocalProseMaxWidth.current).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
            ChatImageThumb(item.image, colors)
        }
    }
}

/** Thinking's own violet, lifted to AA on the page. */
@Composable
private fun thinkingInk(colors: ChatColors): Color {
    val dark = LocalThemeTokens.current.dark
    return ensureContrast(Color(if (dark) 0xFFB9A4F0 else 0xFF6D28D9), listOf(colors.bg), 4.5f, if (dark) Color.White else Color.Black)
}

/** A one-line, plain disclosure (Thinking, notes) that opens to [content] under a 2 dp bar. */
@Composable
private fun Aside(
    title: String,
    hint: String?,
    colors: ChatColors,
    open: Boolean,
    onToggle: () -> Unit,
    italic: Boolean,
    ink: Color = colors.dim,
    bar: Color = colors.rule,
    content: @Composable () -> Unit,
) {
    val state = stringResource(if (open) R.string.chat_state_expanded else R.string.chat_state_collapsed)
    Column(Modifier.fillMaxWidth().chatResize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onToggle).semantics { stateDescription = state },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DisclosureArrow(open, 16.dp, colors.dim)
            val style = (if (italic) ChatType.aside.copy(fontStyle = FontStyle.Italic) else ChatType.meta).copy(color = ink)
            Text(title, style = style, maxLines = 1)
            if (!open && hint != null) {
                Text(hint, style = ChatType.meta.copy(color = colors.dim), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
        }
        if (open) Barred(bar, 2.dp) { content() }
    }
}

/** [content] beside a leading bar of [color]. */
@Composable
private fun Barred(color: Color, width: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(Modifier.width(width).fillMaxHeight().background(color))
        Box(Modifier.padding(start = 12.dp).weight(1f)) { content() }
    }
}

@Composable
private fun CompactionDivider(colors: ChatColors, open: Boolean, onToggle: () -> Unit, content: @Composable () -> Unit) {
    val state = stringResource(if (open) R.string.chat_state_expanded else R.string.chat_state_collapsed)
    Column(Modifier.fillMaxWidth().chatResize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onToggle).semantics { stateDescription = state },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.weight(1f).height(1.dp).background(colors.border))
            Text(stringResource(R.string.chat_compacted), style = ChatType.meta.copy(color = colors.dim))
            Box(Modifier.weight(1f).height(1.dp).background(colors.border))
        }
        if (open) Barred(colors.rule, 2.dp) { content() }
    }
}

/**
 * A stop, a failed run or one plan item in the app's own words. The glyph is decoration:
 * TalkBack hears the word, then the item, as one line. A failure is no stop: its own word in
 * the error colour, muted, then its message after a dot.
 */
@Composable
private fun MarkerRow(item: ChatItem.Marker, colors: ChatColors) {
    val word = when (item.kind) {
        MarkerKind.StoppedByYou -> stringResource(R.string.chat_marker_stopped_by_you)
        MarkerKind.Stopped -> stringResource(R.string.chat_marker_stopped)
        MarkerKind.Failed -> if (item.attempts > 1) {
            pluralStringResource(R.plurals.chat_marker_failed_after, item.attempts, item.attempts)
        } else {
            stringResource(R.string.chat_marker_failed)
        }
        MarkerKind.Done -> stringResource(R.string.chat_marker_done)
        MarkerKind.ToDo -> stringResource(R.string.chat_marker_to_do)
    }
    val glyph = when (item.kind) {
        MarkerKind.Done -> "✓"
        MarkerKind.ToDo -> "○"
        MarkerKind.StoppedByYou, MarkerKind.Stopped, MarkerKind.Failed -> null
    }
    val spoken = if (item.text.isBlank()) word else stringResource(R.string.chat_marker_item_spoken, word, item.text)
    val failed = item.kind == MarkerKind.Failed
    Row(
        Modifier
            .widthIn(max = LocalProseMaxWidth.current)
            .fillMaxWidth()
            // Its words as the node's text too, so tools that read the tree by text find it; TalkBack says [spoken].
            .clearAndSetSemantics { contentDescription = spoken; text = androidx.compose.ui.text.AnnotatedString(spoken) }
            .testTag(if (failed) "chat:failed" else "chat:marker"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (glyph != null) Text(glyph, style = ChatType.meta.copy(color = colors.dim))
        Text(
            buildAnnotatedString {
                if (failed) {
                    withStyle(ChatType.meta.toSpanStyle().copy(color = colors.err)) {
                        append(word)
                        if (item.text.isNotBlank()) {
                            append(" · ")
                            append(item.text)
                        }
                    }
                    return@buildAnnotatedString
                }
                withStyle(ChatType.meta.toSpanStyle().copy(color = colors.muted)) { append(word) }
                if (item.text.isNotBlank()) {
                    append("  ")
                    append(item.text)
                }
            },
            style = ChatType.aside.copy(color = colors.text),
        )
    }
}

/**
 * The compaction divider's look with the boundary's own words in its place.
 * Nothing opens: it has no body, and the text itself says what it is, so it
 * wraps instead of being cut.
 */
@Composable
private fun HistoryBoundary(colors: ChatColors) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("chat:history_boundary"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.weight(0.15f).height(1.dp).background(colors.border))
        Text(
            stringResource(R.string.chat_history_boundary),
            style = ChatType.meta.copy(color = colors.dim),
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        Box(Modifier.weight(0.15f).height(1.dp).background(colors.border))
    }
}

/** "New session in this pane": every line below is the session the pane's agent moved to (designer §1 R). */
@Composable
internal fun NewSessionDivider(colors: ChatColors) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("chat:new_session"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.weight(0.15f).height(1.dp).background(colors.border))
        Text(
            stringResource(R.string.chat_new_session_divider),
            style = ChatType.meta.copy(color = colors.dim),
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        Box(Modifier.weight(0.15f).height(1.dp).background(colors.border))
    }
}

@Composable
private fun ToolGlyph(state: ToolState, colors: ChatColors, waiting: Boolean = false) {
    Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
        // An ask that waits for the user is paused, not working: a still glyph, never a turning arc.
        if (waiting && state == ToolState.Running) {
            Icon(Icons.Default.Lock, stringResource(R.string.chat_tool_waiting), Modifier.size(16.dp), tint = colors.blocked)
            return@Box
        }
        when (state) {
            ToolState.Running -> {
                // On the shared working beat, as the footer's dots and every working glyph; still with motion off.
                val spoken = stringResource(R.string.chat_tool_running)
                Box(Modifier.semantics { contentDescription = spoken }) {
                    io.github.erikfrish.herdline.ui.components.StatusGlyph(AgentStatus.Working, 8.dp, tint = colors.working)
                }
            }
            ToolState.Failed -> Icon(Icons.Default.Close, stringResource(R.string.chat_tool_failed), Modifier.size(16.dp), tint = colors.err)
            ToolState.Partial -> Icon(Icons.Default.Warning, stringResource(R.string.chat_tool_partial), Modifier.size(16.dp), tint = colors.err)
            ToolState.Denied -> Icon(Icons.Default.Lock, stringResource(R.string.chat_tool_denied), Modifier.size(16.dp), tint = colors.blocked)
            ToolState.Done -> Icon(Icons.Default.Check, stringResource(R.string.chat_tool_done), Modifier.size(16.dp), tint = colors.done)
        }
    }
}

/** A tool's name ink: follows [LocalCodeHighlight] — accent in Accent mode, plain text in Classic, category hues in Prism. */
@Composable
private fun toolInk(name: String, colors: ChatColors): Color =
    toolInkFor(name, colors, LocalThemeTokens.current.dark, LocalCodeHighlight.current)

internal fun toolInkFor(name: String, colors: ChatColors, dark: Boolean, highlight: CodeHighlight): Color {
    when (highlight) {
        CodeHighlight.Accent -> return colors.accentText
        CodeHighlight.Classic -> return colors.text
        CodeHighlight.Prism -> Unit
    }
    val base = when (name) {
        "bash", "eval", "ssh", "debug" -> if (dark) 0xFFFFB86C else 0xFFB45309
        "read", "grep", "find", "glob", "lsp", "ast_grep", "search" -> if (dark) 0xFF8BE9FD else 0xFF0E7490
        "edit", "write", "ast_edit", "notebook" -> if (dark) 0xFFFF79C6 else 0xFFBE185D
        "todo" -> if (dark) 0xFF50FA7B else 0xFF15803D
        "task", "ask" -> if (dark) 0xFFBD93F9 else 0xFF6D28D9
        "web_search", "fetch", "browser" -> if (dark) 0xFF82AAFF else 0xFF1D4ED8
        else -> return if (name.startsWith("mcp_")) ensureContrast(Color(if (dark) 0xFF82AAFF else 0xFF1D4ED8), listOf(colors.bg), 4.5f, if (dark) Color.White else Color.Black) else colors.text
    }
    return ensureContrast(Color(base), listOf(colors.bg), 4.5f, if (dark) Color.White else Color.Black)
}

/** Where a tool's output starts: under its name, past the 16 dp glyph and the 8 dp gap. */
private val ToolBodyIndent = 24.dp

/**
 * A tool as one quiet 48 dp head, with no card around it: status glyph,
 * name, what it worked on, its state chip (failed or `exit N`, denied) and
 * a chevron; TalkBack reads the head as one node that expands and
 * collapses. Open, the last [TOOL_TAIL_LINES] lines of the result sit in
 * one frame under the name, with the arguments behind their own
 * disclosure. The glyph and the chip carry the state, never a border.
 */
@Composable
private fun ToolRow(item: ChatItem.Tool, colors: ChatColors, expanded: MutableMap<String, Boolean>) {
    // While the history has no result, OMP's run of the call as the live reply relays it: its output
    // as it grows, then how it ended, drawn as the result will be so the result takes over unchanged.
    val run = if (item.result == null) item.call?.callId?.let { liveToolRun(it, LocalLiveText.current[liveToolKey(it)]) } else null
    val result = item.result ?: run?.takeIf { it.state != LiveToolRun.State.Running }?.let {
        TranscriptBlock.ToolResult(it.callId, item.name, it.out, it.state == LiveToolRun.State.Error, emptyList(), false)
    }
    val live = run?.out?.takeIf { run.state == LiveToolRun.State.Running && it.isNotBlank() }
    val state = toolState(item.copy(result = result))
    val exit = remember(result) { result?.let(::exitCode)?.takeIf { it != 0 } }
    // Only a tap opens it: opening for its output and folding at its end would move the whole chat twice per call.
    val open = expanded[item.key] == true
    val toggle = { expanded[item.key] = !open }
    val summary = if (item.name == ASK_TOOL && state == ToolState.Running) stringResource(R.string.chat_waiting_answer) else item.summary()
    val spoken = listOfNotNull(
        // The name and what it worked on read as one phrase: "run_terminal_cmd: ls".
        if (summary.isBlank()) item.name else "${item.name}: $summary",
        stringResource(
            when (state) {
                ToolState.Running -> if (item.name == ASK_TOOL) R.string.chat_tool_waiting else R.string.chat_tool_running
                ToolState.Failed -> R.string.chat_tool_failed
                ToolState.Denied -> R.string.chat_tool_denied
                ToolState.Partial -> R.string.chat_tool_partial
                ToolState.Done -> R.string.chat_tool_done
            },
        ),
        exit?.takeIf { state == ToolState.Failed }?.let { stringResource(R.string.chat_tool_exit_spoken, it) },
    ).joinToString(", ")
    val stateText = stringResource(if (open) R.string.chat_state_expanded else R.string.chat_state_collapsed)
    Column(Modifier.fillMaxWidth().testTag("chat:tool")) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = toggle)
                .clearAndSetSemantics {
                    contentDescription = spoken
                    stateDescription = stateText
                    if (open) collapse { toggle(); true } else expand { toggle(); true }
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ToolGlyph(state, colors, waiting = item.name == ASK_TOOL)
            Text(item.name, style = ChatType.toolName.copy(color = toolInk(item.name, colors)), maxLines = 1)
            Text(
                summary,
                style = ChatType.toolArg.copy(color = colors.muted),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            when {
                state == ToolState.Failed && exit != null -> StatusLabel(stringResource(R.string.chat_tool_exit, exit), colors.err, compact = true)
                state == ToolState.Failed -> StatusLabel(stringResource(R.string.chat_tool_failed), colors.err, compact = true)
                state == ToolState.Denied -> StatusLabel(stringResource(R.string.chat_tool_denied), colors.blocked, compact = true)
                state == ToolState.Partial -> StatusLabel(stringResource(R.string.chat_tool_partial), colors.err, compact = true)
                else -> Unit
            }
            // The shared disclosure arrow, turned on the glide (still with motion off); the
            // spoken state carries the change, never the motion alone.
            DisclosureArrow(open, 16.dp, colors.dim)
        }
        // Children are not drawn here: the one activity section ending the history shows them (ChatActivity).
        val motion = io.github.erikfrish.herdline.ui.components.motionAllowed()
        AnimatedVisibility(
            open,
            // P26: the shared enter (200 ms emphasized-decelerate) and exit (150 ms); still with motion off.
            enter = if (motion) fadeIn(enter(delayMillis = 50)) + expandVertically(enter()) else androidx.compose.animation.EnterTransition.None,
            exit = if (motion) fadeOut(exit()) + shrinkVertically(exit()) else androidx.compose.animation.ExitTransition.None,
        ) {
            Column(Modifier.padding(start = ToolBodyIndent, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                // Every child keeps its detail here, in the call that spawned them, failed ones included, so an
                // earlier turn's failure stays in the history; only what the activity section ending it draws is not repeated.
                SubagentSection(rowSubagents(item.subagents, LocalActivityChildren.current), colors, expanded, item.key)
                if (result != null && result.answers.isNotEmpty()) {
                    ChatFormAnswers(result.answers, result.timedOut, colors)
                } else if (live != null) {
                    ToolOutput(live, colors, follow = true, language = toolOutputLanguage(item.name, item.call?.args, live))
                } else if (result != null && result.text.isNotBlank()) {
                    val all = expanded["more:" + item.key] == true
                    val (tail, earlier) = remember(result.text) { outputTail(result.text, TOOL_TAIL_LINES) }
                    val shown = if (all) result.text.trimEnd('\n') else tail
                    val todos = remember(shown) { if (item.name == "todo") parseTodoText(shown) else emptyList() }
                    val language = toolOutputLanguage(item.name, item.call?.args, shown)
                    if (todos.isNotEmpty()) TodoCard(todos, colors)
                    else FullOutput(result.text.trimEnd('\n'), language, colors) {
                        if (remember(shown) { isUnifiedDiff(shown) }) DiffBlock(shown, colors, openable = false)
                        else ToolOutput(shown, colors, language = language)
                    }
                    if (!all && earlier > 0) {
                        val total = earlier + TOOL_TAIL_LINES
                        Disclosure(pluralStringResource(R.plurals.chat_show_all_lines, total, total), colors) { expanded["more:" + item.key] = true }
                    }
                }
                if (item.images.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item.images.forEach { ChatImageThumb(it, colors) }
                    }
                }
                if (item.name != "todo") {
                    item.call?.takeIf { !isEmptyArgs(it.args) }?.let { call ->
                        val args = expanded["args:" + item.key] == true
                        Disclosure(stringResource(R.string.chat_tool_arguments), colors, open = args) { expanded["args:" + item.key] = !args }
                        if (args) CodeBlock(call.args, colors, language = if (call.args.trimStart().startsWith("{")) "json" else "")
                    }
                }

                if (item.call?.truncated == true || result?.truncated == true) {
                    Text(stringResource(R.string.chat_truncated), style = ChatType.meta.copy(color = colors.dim))
                }
            }
        }
    }
}

/** Arguments with nothing to show: blank, or an empty JSON object (`{}`). */
internal fun isEmptyArgs(args: String): Boolean = args.isBlank() || args.filterNot(Char::isWhitespace) == "{}"

private val ToolOutputPadH = 12.dp
private val ToolOutputPadV = 8.dp

/**
 * A tool's output in its one frame, scrolling sideways. Each http(s)
 * address ([outputLinks]) is a link of its own for taps and TalkBack; a tap
 * that misses every link but lands within a 48 dp-tall box about a link's
 * line opens the nearest one ([nearLink]). Only a tap counts: a long press
 * or a drag opens nothing.
 */
private val PATH_EXT_RE = Regex(""""(?:path|file|file_path)"\s*:\s*"[^"]+\.([A-Za-z0-9]+)(?::[^"]*)?"""")

/** Infers a syntax language for a tool's output from its name, file path extension in args, or JSON shape. */
internal fun toolOutputLanguage(toolName: String, args: String?, text: String): String {
    val trimmed = text.trimStart()
    if (trimmed.startsWith("{") || trimmed.startsWith("[")) return "json"
    if (args != null) {
        val ext = PATH_EXT_RE.find(args)?.groupValues?.getOrNull(1)?.lowercase()
        if (ext != null && syntaxKind(ext) != null) return ext
    }
    val lower = toolName.lowercase()
    return when {
        "bash" in lower || "shell" in lower || "terminal" in lower || "cmd" in lower -> "sh"
        "sql" in lower || "pg_" in lower || "clickhouse" in lower -> "sql"
        "eval" in lower -> if (args?.contains("\"py\"") == true) "py" else if (args?.contains("\"js\"") == true) "js" else ""
        else -> ""
    }
}

@Composable
internal fun ToolOutput(text: String, colors: ChatColors, follow: Boolean = false, language: String = "", styles: List<Triple<Int, Int, SpanStyle>> = emptyList(), framed: Boolean = true) {
    val links = remember(text) { outputLinks(text) }
    val syntax = rememberCodeStyle(colors)
    val linkStyle = TextLinkStyles(SpanStyle(color = colors.accentText, textDecoration = TextDecoration.Underline))
    val shown = remember(text, links, linkStyle, language, syntax, styles) {
        val tokens = if (language.isNotEmpty()) codeTokens(text, language) else emptyList()
        buildAnnotatedString {
            var at = 0
            for (link in links) {
                append(text, at, link.first)
                withLink(LinkAnnotation.Url(text.substring(link.first, link.last + 1), linkStyle)) { append(text, link.first, link.last + 1) }
                at = link.last + 1
            }
            append(text, at, text.length)
            for ((start, end, style) in styles) addStyle(style, start, end)
            for (token in tokens) {
                if (token.start < 0 || token.end > text.length || token.end <= token.start) continue
                if (links.any { token.start <= it.last && token.end > it.first }) continue
                addStyle(syntax.roles.getValue(token.role), token.start, token.end)
            }
        }
    }
    val uri = LocalUriHandler.current
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val shape = ChatShapes.card
    val near = if (links.isEmpty()) Modifier else Modifier.pointerInput(links) {
        val reach = 48.dp.toPx()
        val pad = Offset(ToolOutputPadH.toPx(), ToolOutputPadV.toPx())
        // Inside the sideways scroll and outside the padding: positions are the scrolled content's, so less
        // the padding they are the text layout's own.
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // A scroll consumes the move and cancels; a hold past the long-press time is not a tap.
            val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() } ?: return@awaitEachGesture
            if ((up.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
            val laid = layout ?: return@awaitEachGesture
            val tap = up.position - pad
            val boxes = links.map { link ->
                val line = laid.getLineForOffset(link.first)
                val a = laid.getHorizontalPosition(link.first, usePrimaryDirection = true)
                val b = laid.getHorizontalPosition(link.last + 1, usePrimaryDirection = true)
                floatArrayOf(minOf(a, b), laid.getLineTop(line), maxOf(a, b), laid.getLineBottom(line))
            }
            // A tap on a link itself is the link's own.
            if (boxes.any { (l, t, r, b) -> tap.x in l..r && tap.y in t..b }) return@awaitEachGesture
            val hit = nearLink(tap.x, tap.y, boxes, reach) ?: return@awaitEachGesture
            val link = links[hit]
            runCatching { uri.openUri(text.substring(link.first, link.last + 1)) }
        }
    }
    // Following, the frame holds the tail's lines and scrolls; it keeps to the end while the reader
    // is at it, and stays where they scrolled to otherwise.
    val vertical = if (follow) {
        val scroll = rememberScrollState()
        val atEnd = remember { booleanArrayOf(true) }
        LaunchedEffect(scroll) {
            androidx.compose.runtime.snapshotFlow { scroll.maxValue }.collect { if (atEnd[0] && it != Int.MAX_VALUE) scroll.scrollTo(it) }
        }
        LaunchedEffect(scroll) {
            androidx.compose.runtime.snapshotFlow { scroll.isScrollInProgress }.collect { moving -> if (!moving) atEnd[0] = scroll.value >= scroll.maxValue - 4 }
        }
        Modifier.verticalScroll(scroll)
    } else {
        Modifier
    }
    // Short outputs (e.g. single-line errors or paths) wrap naturally instead of clipping off the right edge.
    val wrap = remember(text) { !text.contains('\n') || text.count { it == '\n' } <= 2 }
    val tall = with(androidx.compose.ui.platform.LocalDensity.current) { (ChatType.toolOutput.lineHeight * TOOL_TAIL_LINES).toDp() } + ToolOutputPadV * 2
    Box(Modifier.fillMaxWidth().then(if (follow) Modifier.heightIn(max = tall) else Modifier).then(if (framed) Modifier.clip(shape).background(colors.codeBg).border(1.dp, colors.border, shape) else Modifier)) {
        Text(
            shown,
            style = ChatType.toolOutput.copy(color = colors.text),
            softWrap = wrap,
            onTextLayout = { layout = it },
            modifier = Modifier
                .then(vertical)
                .then(if (wrap) Modifier else Modifier.horizontalScroll(rememberScrollState()))
                .then(near)
                .padding(horizontal = ToolOutputPadH, vertical = ToolOutputPadV),
        )
    }
}

@Composable
private fun Disclosure(label: String, colors: ChatColors, open: Boolean? = null, onClick: () -> Unit) {
    val state = open?.let { stringResource(if (it) R.string.chat_state_expanded else R.string.chat_state_collapsed) }
    Row(
        Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).semantics { state?.let { stateDescription = it } },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (open != null) {
            DisclosureArrow(open, 14.dp, colors.accentText)
        }
        Text(label, style = ChatType.action.copy(color = colors.accentText))
    }
}

/**
 * The disclosure arrow: one end-pointing glyph that turns to point down when
 * [open] (clockwise in LTR, anticlockwise in RTL, where it starts mirrored).
 * Drawn turned only, so the row never reflows; the row's text or spoken
 * state says open or closed, never the turn alone.
 */
@Composable
internal fun DisclosureArrow(open: Boolean, size: Dp, tint: Color, description: String? = null) {
    val down = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 90f else -90f
    val motion = io.github.erikfrish.herdline.ui.components.motionAllowed()
    val turn by animateFloatAsState(if (open) down else 0f, io.github.erikfrish.herdline.ui.components.motionSpec(motion, io.github.erikfrish.herdline.ui.components.glide()), label = "disclosure")
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, description, Modifier.size(size).graphicsLayer { rotationZ = turn }, tint = tint)
}

/**
 * A run's one 48 dp control row: a disclosure glyph and [content]. TalkBack
 * names the glyph, or, given [spoken], reads the row as that one node in
 * [state] with an expand or collapse action.
 */
@Composable
private fun RunRow(
    open: Boolean,
    colors: ChatColors,
    onClick: () -> Unit,
    spoken: String? = null,
    state: String? = null,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .then(
                if (spoken == null) Modifier else Modifier.clearAndSetSemantics {
                    contentDescription = spoken
                    if (state != null) stateDescription = state
                    if (open) collapse { onClick(); true } else expand { onClick(); true }
                },
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        DisclosureArrow(
            open,
            16.dp,
            colors.dim,
            if (spoken != null) null else stringResource(if (open) R.string.chat_hide_steps else R.string.chat_show_steps),
        )
        content()
    }
}

/**
 * A run of steps ([ChatLine.ToolGroup]). Folded it is one two-line row in
 * the shape of an M3 ListItem (counts with failure badges, then the last
 * step), kept at 48 dp rather than ListItem's 72 so history stays dense. A
 * live run draws its last [LIVE_TAIL] steps under an "N earlier" row, and
 * stays that way once it finishes ([runStart]): a run seen live is held
 * open, so its finishing never pulls the steps out from under the eye.
 * A run [answer]ed by a reply draws, when not held, as the "Worked" fold
 * ([WorkedRun]) instead.
 */
@Composable
internal fun ToolGroupRow(group: ChatLine.ToolGroup, colors: ChatColors, expanded: MutableMap<String, Boolean>, answer: ChatItem.Assistant?, dense: Boolean) {
    val live = group.live
    // Kept in the list-wide map, not in the row: a run scrolled away and back is still held.
    LaunchedEffect(group.key, live) { if (live) expanded["held:" + group.key] = true }
    val open = expanded[group.key] == true
    val start = runStart(group, open, held = expanded["held:" + group.key] == true)
    if (answer != null && (start == null || open)) {
        WorkedRun(group, answer, open, colors, expanded, dense)
        return
    }
    val tools = group.tools
    val names = tools.map { it.name }.filter { it.isNotBlank() }.distinct().joinToString(", ")
    val counts = pluralStringResource(R.plurals.chat_tool_group, tools.size, tools.size) + " · " + names
    Column(Modifier.fillMaxWidth().chatResize().testTag("chat:tools")) {
        if (start == null) {
            WorkHeader(group, colors) {
                RunRow(open = false, colors, onClick = { expanded[group.key] = true }) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            RunKindIcons(tools, colors)
                            Text(counts, style = ChatType.toolArg.copy(color = colors.muted), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            RunBadges(group, colors)
                        }
                        tools.lastOrNull()?.let { last ->
                            Text(last.stepLine(), style = ChatType.meta.copy(color = colors.dim), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        } else {
            when {
                open -> RunRow(open = true, colors, onClick = {
                    expanded[group.key] = false
                    expanded.remove("held:" + group.key)
                }) {
                    Text(counts, style = ChatType.toolArg.copy(color = colors.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                start > 0 -> RunRow(open = false, colors, onClick = { expanded[group.key] = true }) {
                    Text(pluralStringResource(R.plurals.chat_run_earlier, start, start), style = ChatType.toolArg.copy(color = colors.muted), maxLines = 1)
                }
            }
            group.steps.drop(start).forEachIndexed { at, step ->
                key(step.key) {
                    if (at > 0 || open || start > 0) Spacer(Modifier.height(ChatSpace.tool))
                    ChatRow(step, colors, expanded, dense)
                }
            }
        }
    }
}

/** Compact category glyphs for the distinct tool kinds in a folded run. */
@Composable
private fun RunKindIcons(tools: List<ChatItem.Tool>, colors: ChatColors) {
    val icons = remember(tools) {
        tools.mapNotNull { t ->
            val n = t.name.lowercase()
            when {
                n in setOf("bash", "shell", "terminal", "exec") -> Icons.Default.PlayArrow
                n in setOf("edit", "write", "patch", "ast_edit") -> Icons.Default.Edit
                n in setOf("grep", "glob", "find", "search", "web_search") -> Icons.Default.Search
                n in setOf("read", "view", "cat") -> Icons.Default.Info
                else -> null
            }
        }.distinct().take(4)
    }
    if (icons.isEmpty()) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        icons.forEach { icon -> Icon(icon, null, Modifier.size(12.dp), tint = colors.dim) }
    }
}

/** A run's failed and denied counts as words on their badges. */
@Composable
private fun RunBadges(group: ChatLine.ToolGroup, colors: ChatColors) {
    if (group.failed > 0) {
        Badge(containerColor = colors.errBg, contentColor = colors.err) {
            Text(pluralStringResource(R.plurals.chat_tool_group_failed, group.failed, group.failed), style = ChatType.meta, maxLines = 1)
        }
    }
    if (group.denied > 0) {
        Badge(containerColor = colors.warnBg, contentColor = colors.blocked) {
            Text(pluralStringResource(R.plurals.chat_tool_group_denied, group.denied, group.denied), style = ChatType.meta, maxLines = 1)
        }
    }
}

/**
 * A run a reply ended, as one row at least `max(48, 12 + 18·fs + 16·fs)` dp
 * tall: "Worked · N tool calls · N thoughts" (with the time between the
 * run's first step and the reply only when the transcript dated both,
 * [RunFold.seconds]), then the failed and denied counts and the tools'
 * names; only the names ellipsize. Open, every step shows as its head,
 * 16 dp in, beside a 1 dp rule under the chevron. Its open state is the
 * group key's in [expanded], so it holds across reads and older pages.
 */
@Composable
private fun WorkedRun(group: ChatLine.ToolGroup, answer: ChatItem.Assistant, open: Boolean, colors: ChatColors, expanded: MutableMap<String, Boolean>, dense: Boolean) {
    val fold = remember(group, answer) { runFold(group, answer) }
    val seconds = fold.seconds
    val title = buildList {
        add(
            if (seconds != null) pluralStringResource(R.plurals.chat_fold_tools_timed, fold.tools, seconds.toInt(), fold.tools)
            else pluralStringResource(R.plurals.chat_fold_tools, fold.tools, fold.tools),
        )
        if (fold.thoughts > 0) add(pluralStringResource(R.plurals.chat_fold_thoughts, fold.thoughts, fold.thoughts))
    }
    val spoken = buildList {
        title.forEach { part -> addAll(part.split(" · ")) }
        if (fold.failed > 0) add(pluralStringResource(R.plurals.chat_tool_group_failed, fold.failed, fold.failed))
        if (fold.denied > 0) add(pluralStringResource(R.plurals.chat_tool_group_denied, fold.denied, fold.denied))
    }.joinToString(", ")
    val state = stringResource(if (open) R.string.chat_state_expanded else R.string.chat_state_collapsed)
    val rule = colors.rule
    Column(Modifier.fillMaxWidth().chatResize().testTag("chat:worked")) {
        WorkHeader(group, colors) {
            RunRow(
                open,
                colors,
                onClick = {
                    expanded[group.key] = !open
                    expanded.remove("held:" + group.key)
                },
                spoken = spoken,
                state = state,
            ) {
                Column(Modifier.weight(1f).padding(vertical = 2.dp)) {
                    Text(title.joinToString(" · "), style = ChatType.fold.copy(color = colors.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RunKindIcons(group.tools, colors)
                        RunBadges(group, colors)
                        Text(
                            fold.names.joinToString(", "),
                            style = ChatType.toolArg.copy(color = colors.dim),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
            }
        }
        if (open) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        val x = 8.dp.toPx().let { if (layoutDirection == LayoutDirection.Ltr) it else size.width - it }
                        drawLine(rule, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
                    }
                    .padding(start = 16.dp),
            ) {
                group.steps.forEachIndexed { at, step ->
                    key(step.key) {
                        if (at > 0) Spacer(Modifier.height(ChatSpace.tool))
                        ChatRow(step, colors, expanded, dense)
                    }
                }
            }
        }
    }
}

/** An end-of-list state row: a card of [fill] in a hairline of [border]. */
@Composable
private fun StateRow(border: Color, fill: Color, tag: String, content: @Composable () -> Unit) {
    val shape = MaterialTheme.shapes.medium
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .clip(shape)
            .background(fill)
            .border(1.dp, border, shape)
            .testTag(tag)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

/**
 * [onStop], when the agent's own server or its pane can stop this turn.
 * Without it, [stopReason] shows Stop disabled with why; with neither there is no Stop.
 */
@Composable
internal fun WorkingRow(
    what: String?,
    colors: ChatColors,
    onStop: (() -> Unit)? = null,
    stopping: Boolean = false,
    stopProblem: String? = null,
    stopReason: String? = null,
    waiting: Boolean = false,
) {
    Column(Modifier.fillMaxWidth().testTag("chat:working"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WorkGlyphSlot(if (waiting) WorkFace.Waiting else WorkFace.Working, colors)
            Text(
                if (what != null) stringResource(R.string.chat_working_on, what) else stringResource(R.string.chat_working),
                style = ChatType.meta.copy(color = colors.muted),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).shimmer(!waiting && !stopping && stopProblem == null, colors.text),
            )
            if (onStop != null) {
                androidx.compose.material3.TextButton(onClick = onStop, enabled = !stopping, modifier = Modifier.heightIn(min = 48.dp).testTag("chat:stop")) {
                    Text(stringResource(R.string.chat_stop), style = ChatType.meta)
                }
            } else if (stopReason != null) {
                androidx.compose.material3.TextButton(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = stopReason }.testTag("chat:stop"),
                ) {
                    Text(stringResource(R.string.chat_stop), style = ChatType.meta)
                }
            }
        }
        if (onStop == null && stopReason != null) Text(stopReason, style = ChatType.meta.copy(color = colors.muted))
        if (stopProblem != null) {
            Text(
                when (stopProblem) {
                    STOP_UNCONFIRMED -> stringResource(R.string.chat_stop_failed)
                    STOP_NONE_RUNNING -> stringResource(R.string.chat_stop_none_running)
                    else -> stringResource(stopRefusalRes(stopProblem))
                },
                style = ChatType.meta.copy(color = colors.muted),
                modifier = Modifier.testTag("chat:stop:problem"),
            )
        } else if (stopping) {
            Text(stringResource(R.string.chat_stopping), style = ChatType.meta.copy(color = colors.muted), modifier = Modifier.testTag("chat:stopping"))
        }
    }
}

/**
 * The sessions this one started, by title (the id where it has none); the server gives no state for
 * them, so none is shown. A cut list says there are more, never passes for the whole.
 */
@Composable
internal fun ChildrenRow(children: IngressChildren, colors: ChatColors) {
    StateRow(colors.border, Color.Transparent, "chat:children") {
        val count = children.sessions.size
        Text(
            if (children.more) stringResource(R.string.chat_children_more, count) else stringResource(R.string.chat_children, count),
            style = ChatType.meta.copy(color = colors.muted),
        )
        children.sessions.forEach { child ->
            Text(
                child.title.ifBlank { child.id },
                style = ChatType.body.copy(color = colors.text),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** More permissions or questions are open than Chat shows: answering these brings the next ones in. */
@Composable
internal fun DialogsMoreRow(colors: ChatColors) {
    StateRow(colors.border, Color.Transparent, "chat:dialogs:more") {
        Text(stringResource(R.string.chat_dialogs_more), style = ChatType.meta.copy(color = colors.muted))
    }
}

/** A Stop that may have pressed its key without a confirmation. */
internal const val STOP_UNCONFIRMED = "unconfirmed"

/** A server Stop whose server had no turn running for the instance. */
private const val STOP_NONE_RUNNING = "none_running"

/** How long a Stop tap waits for the host before it says "not confirmed"; the host's own answer still replaces it. */
internal const val STOP_ANSWER_MS = 20_000L

/**
 * The words a finished Stop call leaves: none once stopped (the turn's end shows it), else the
 * refusal's code, [STOP_NONE_RUNNING] when the server found nothing running, or [STOP_UNCONFIRMED].
 */
internal fun stopProblemOf(result: Result<Boolean>): String? = result.fold(
    { stopped -> if (stopped) null else STOP_NONE_RUNNING },
    { (it as? StopRefused)?.reason ?: STOP_UNCONFIRMED },
)

/**
 * One Stop tap's words, said through [say]: [STOP_UNCONFIRMED] once [waitMs] passes with no answer,
 * then always the answer's own ([stopProblemOf]) when [call] returns, so no tap ends in silence.
 */
internal suspend fun stopOutcome(waitMs: Long, call: suspend () -> Result<Boolean>, say: (String?) -> Unit): Result<Boolean> = coroutineScope {
    val answer = async { call() }
    if (withTimeoutOrNull(waitMs) { answer.await() } == null) say(STOP_UNCONFIRMED)
    answer.await().also { say(stopProblemOf(it)) }
}

/** How long a Stop the host took may take to end the turn (a waiting dialog closed, the run unwound). */
internal const val STOP_SETTLE_MS = 10_000L

/**
 * After the host took a Stop, "Stopping…" holds until the turn ends: true once [running] reads
 * false (each call may read the program itself), false when [settleMs] passes with it still
 * running, so the tap never ends in silence.
 */
internal suspend fun stopSettles(settleMs: Long, running: suspend () -> Boolean): Boolean =
    withTimeoutOrNull(settleMs) { while (running()) delay(STOP_SETTLE_POLL_MS) } != null

private const val STOP_SETTLE_POLL_MS = 150L

/**
 * The status Chat shows once a Stop it sent has ended the turn ([stopEnded]) and the program
 * itself reads idle ([running] false): Herdr's status still reading the wait or the work is stale
 * by then, and Idle brings Send back at once. Any other moment keeps [status].
 */
internal fun afterStop(status: AgentStatus, stopEnded: Boolean, running: Boolean?): AgentStatus =
    if (stopEnded && running == false && (status == AgentStatus.Blocked || status == AgentStatus.Working)) AgentStatus.Idle else status

/** A PTY stop's refusal (`control/pty.rs` `Refusal`) in words; each means no key reached the pane. */
@StringRes
internal fun stopRefusalRes(reason: String): Int =
    when (reason) {
        "boot_changed" -> R.string.stop_refused_boot_changed
        "pane_missing" -> R.string.stop_refused_pane_missing
        "agent_changed" -> R.string.stop_refused_agent_changed
        "popup_open" -> R.string.stop_refused_popup_open
        "not_working" -> R.string.stop_refused_not_working
        "not_visible" -> R.string.stop_refused_not_visible
        "scrolled" -> R.string.stop_refused_scrolled
        "no_stop_key" -> R.string.stop_refused_no_stop_key
        "screen_not_stoppable" -> R.string.stop_refused_screen
        "unsettled" -> R.string.stop_refused_unsettled
        "screen_unread" -> R.string.stop_refused_screen_unread
        "key_unsent" -> R.string.stop_refused_key_unsent
        else -> R.string.stop_refused_other
    }

/** A blocked agent without a usable structured dialog snapshot: keep the terminal route explicit. */
@Composable
internal fun NeedsInputRow(asking: TranscriptBlock.ToolCall?, colors: ChatColors, onTerminal: (() -> Unit)?, problem: String?, answerReason: String? = null) {
    StateRow(colors.blocked, colors.warnBg, "chat:blocked") {
        Text(stringResource(R.string.chat_waiting_answer), style = ChatType.button.copy(color = colors.blocked))
        // One reason, the closest known; the button below says where to answer.
        Text(
            answerReason ?: if (asking != null) stringResource(R.string.chat_blocked_tool, asking.name) else stringResource(R.string.chat_blocked_other),
            style = ChatType.meta.copy(color = colors.text),
        )
        if (!problem.isNullOrBlank()) Text(problem, style = ChatType.meta.copy(color = colors.muted))
        if (onTerminal != null) ChatActions {
            ChatButton(onTerminal, colors, Modifier.testTag("chat:answer_in_terminal"), ChatButtonKind.Primary) {
                ChatButtonText(stringResource(R.string.chat_answer_in_terminal))
            }
        }
    }
}

@Composable
internal fun ErrorRow(tool: ChatItem.Tool, colors: ChatColors, onTerminal: (() -> Unit)?) {
    StateRow(colors.err, colors.errBg, "chat:error") {
        Text(stringResource(R.string.chat_error_title), style = ChatType.button.copy(color = colors.err))
        val reason = tool.result?.text?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()
        Text(
            listOfNotNull(tool.call?.name ?: tool.result?.name, reason).joinToString(": "),
            style = ChatType.meta.copy(color = colors.text),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (onTerminal != null) ChatActions {
            ChatButton(onTerminal, colors) { ChatButtonText(stringResource(R.string.chat_open_terminal)) }
        }
    }
}

/** What a [detachment] adds to Detached: the reason no session is proved now, or nothing when another holds it. */
@StringRes
internal fun detachedCauseRes(detachment: TranscriptDetachment): Int? = when (detachment) {
    is TranscriptDetachment.Refused -> unboundRes(detachment.reason)
    TranscriptDetachment.Rebound -> null
}

/**
 * Over a read-only Chat whose binding ended: Detached, why, and Check
 * again, which identifies the pane's session afresh. The words wrap, so a
 * large font only adds lines; the page below stays as last confirmed.
 */
@Composable
internal fun DetachedStrip(detachment: TranscriptDetachment, checking: Boolean, dense: Boolean, onCheck: () -> Unit) {
    StatusStrip(StripSeverity.Info, tag = "chat:detached") {
        Row(
            Modifier.heightIn(min = 48.dp).padding(start = if (dense) 12.dp else 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(Modifier.weight(1f).padding(vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(stringResource(R.string.chat_detached), style = MaterialTheme.typography.labelLarge)
                detachedCauseRes(detachment)?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
            }
            if (checking) {
                CrookSpinner(Modifier.padding(horizontal = 16.dp).size(18.dp))
            } else {
                TextButton(onClick = onCheck, modifier = Modifier.heightIn(min = 48.dp).testTag("chat:detached:check")) {
                    Text(stringResource(R.string.chat_detached_check))
                }
            }
        }
    }
}
