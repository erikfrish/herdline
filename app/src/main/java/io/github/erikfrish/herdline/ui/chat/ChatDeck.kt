package io.github.erikfrish.herdline.ui.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.erikfrish.herdline.data.DeckProgressStore
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AskDialog
import io.github.erikfrish.herdline.core.AskRefusal
import io.github.erikfrish.herdline.core.BoolDeck
import io.github.erikfrish.herdline.core.ChatDialog
import io.github.erikfrish.herdline.core.ChatForm
import io.github.erikfrish.herdline.core.ChatFormAnswer
import io.github.erikfrish.herdline.core.DeckCard
import io.github.erikfrish.herdline.core.FormBlock
import io.github.erikfrish.herdline.core.OmpAsk
import io.github.erikfrish.herdline.core.OmpControl
import io.github.erikfrish.herdline.core.Verdict
import io.github.erikfrish.herdline.core.formText
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.components.rememberHaptics
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max

/** How far a card goes before it counts as swiped, and where the tick plays. */
private val SWIPE_THRESHOLD = 96.dp

/**
 * OMP's `<booldeck>` form, from an OMP that lists its dialogs: the text around the deck, then the deck.
 * The answers go as OMP's own deck submits them, `{data: {card: true|false}}`, a skipped card left out.
 */
@Composable
internal fun DeckFormCard(
    dialog: ChatDialog,
    form: ChatForm,
    colors: ChatColors,
    submitting: Boolean,
    submitError: String?,
    onSubmit: (JSONObject, String) -> Unit,
    blocked: String?,
    modifier: Modifier = Modifier,
) {
    DeckFrame(modifier.testTag("chat:deck")) {
        Text(stringResource(R.string.form_from_agent), style = ChatType.label.copy(color = colors.muted))
        if (dialog.title.isNotBlank()) {
            Text(dialog.title, style = ChatType.heading2.copy(color = colors.text), modifier = Modifier.semantics { heading() })
        }
        form.sections.forEach { section ->
            if (formText(section.title).isNotBlank()) FormBlockView(FormBlock.Text(section.title, heading = true), colors)
            section.blocks.forEach { FormBlockView(it, colors) }
        }
        // An unconfirmed send is final here: the host may hold the answers already, so none is resent, and the
        // "sending" the ChatView keeps for it is not shown as progress.
        val unconfirmed = submitError == FORM_UNCONFIRMED
        ChatDeck(dialog.id, form.cards, colors, submitting && !unconfirmed, submitError != null, blocked, dialog.submittable && !unconfirmed, unconfirmed) { verdicts, summary ->
            onSubmit(JSONObject().put("data", BoolDeck.data(form.cards, verdicts)), summary)
        }
    }
}

/** A plain OMP's deck, read by the host from the `ask` form it intercepts; answered through the control line. */
@Composable
internal fun OmpDeckCard(asked: AskDialog, cards: List<DeckCard>, control: OmpControl, colors: ChatColors, modifier: Modifier = Modifier) {
    var sending by remember(asked.id) { mutableStateOf(false) }
    var failed by remember(asked.id) { mutableStateOf(false) }
    // After "uncertain" OMP may already have the answers: nothing goes twice.
    var uncertain by remember(asked.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    DeckFrame(modifier.testTag("ask:deck")) {
        Text(stringResource(R.string.form_from_agent), style = ChatType.label.copy(color = colors.muted))
        asked.questions.first().cardIntro.forEach { Text(it, style = ChatType.prose(false).copy(color = colors.text)) }
        ChatDeck(asked.id, cards, colors, sending, failed, blocked = null, enabled = !uncertain, unconfirmed = uncertain) { verdicts, _ ->
            sending = true
            failed = false
            scope.launch {
                val reason = control.answer(asked.id, BoolDeck.answers(cards, verdicts))
                sending = false
                if (reason == null) {
                    haptics.sent()
                } else {
                    haptics.failed()
                    failed = true
                    if (OmpAsk.refusal(reason) == AskRefusal.Uncertain) uncertain = true
                }
                control.refreshDialogs()
            }
        }
    }
}

/** One card's answer as the summary lists it. */
private data class DeckLine(val question: String, val verdict: Verdict, val label: String)

/**
 * The deck itself: one card at a time, swiped right for its yes side, left for its no side, up to skip,
 * or the same from the buttons; Undo brings the last card back. Each move over the card is the deck's,
 * so neither the tab swipe nor the list takes it. A card past the threshold ticks; let go there it flies
 * off and the next rises (with motion off it fades). After the last card the answers go at once
 * ([onSubmit], with their summary line) and the deck folds to that line, which opens to the list.
 * [failed]: the host did not take them; they can go again or a card can be undone.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatDeck(
    key: String,
    cards: List<DeckCard>,
    colors: ChatColors,
    sending: Boolean,
    failed: Boolean,
    blocked: String?,
    enabled: Boolean,
    unconfirmed: Boolean = false,
    onSubmit: (List<Verdict>, String) -> Unit,
) {
    // Closed from the tap that sends the answers, not from the frame `sending` arrives in: no card is undone,
    // no verdict added and nothing sent twice in between.
    val latch = rememberSendLatch(key, sending)
    val sending = sending || latch.held
    // The answers so far live beyond this composition: a tab switch or a restart picks up at the same card.
    val context = LocalContext.current
    val store = remember { DeckProgressStore.get(context) }
    val saveKey = remember(key, cards) { BoolDeck.progressKey(key, cards) }
    var codes by remember(saveKey) { mutableStateOf(BoolDeck.restore(store.get(saveKey), cards.size)) }
    LaunchedEffect(saveKey, codes) { store.put(saveKey, codes) }
    val complete by rememberUpdatedState(codes.length == cards.size && !failed)
    // Answered whole and not refused: the dialog is gone, and so is its progress.
    DisposableEffect(saveKey) { onDispose { if (complete) store.clear(saveKey) } }
    val verdicts = remember(codes) { codes.map { Verdict.entries[it - '0'] } }
    val yes = cards.first().yes
    val no = cards.first().no
    val res = LocalContext.current.resources
    val summaryOf = { v: List<Verdict> ->
        BoolDeck.summary(
            BoolDeck.tally(v), yes, no,
            count = { n, side -> res.getString(R.string.deck_count, n, side) },
            skipped = { n -> res.getQuantityString(R.plurals.deck_skipped_count, n, n) },
        )
    }
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val motion = motionAllowed()
    val density = LocalDensity.current
    val threshold = with(density) { SWIPE_THRESHOLD.toPx() }
    val offset = remember(key) { Animatable(Offset.Zero, Offset.VectorConverter) }
    val rise = remember(key) { Animatable(1f) }
    val fade = remember(key) { Animatable(1f) }
    var cardSize by remember { mutableStateOf(IntSize.Zero) }
    var flying by remember(key) { mutableStateOf(false) }
    val live = enabled && blocked == null && !sending
    val submit by rememberUpdatedState(onSubmit)

    fun offscreen(v: Verdict): Offset = when (v) {
        Verdict.Yes -> Offset(cardSize.width * 1.5f, offset.value.y)
        Verdict.No -> Offset(-cardSize.width * 1.5f, offset.value.y)
        Verdict.Skip -> Offset(offset.value.x, -cardSize.height * 1.5f - 200f)
    }

    fun decide(v: Verdict) {
        if (flying || !live || codes.length >= cards.size) return
        flying = true
        scope.launch {
            try {
                if (motion) offset.animateTo(offscreen(v), spring(stiffness = Spring.StiffnessMediumLow))
                else fade.animateTo(0f, tween(90))
                // The verdicts as they are now, not as this composition saw them.
                val next = BoolDeck.swipe(codes.map { Verdict.entries[it - '0'] }, cards.size, v)
                codes = next.joinToString("") { it.ordinal.toString() }
                offset.snapTo(Offset.Zero)
                if (next.size == cards.size) {
                    fade.snapTo(1f)
                    latch.fire()
                    submit(next, summaryOf(next))
                } else if (motion) {
                    rise.snapTo(0f)
                    flying = false
                    rise.animateTo(1f, spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow))
                } else {
                    fade.animateTo(1f, tween(120))
                }
            } finally {
                flying = false
            }
        }
    }

    fun undo() {
        if (flying || sending || latch.held || codes.isEmpty()) return
        val last = Verdict.entries[codes.last() - '0']
        haptics.tick()
        codes = codes.dropLast(1)
        flying = true
        scope.launch {
            try {
                if (motion) {
                    rise.snapTo(1f)
                    offset.snapTo(offscreen(last))
                    offset.animateTo(Offset.Zero, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow))
                } else {
                    fade.snapTo(0f)
                    fade.animateTo(1f, tween(120))
                }
            } finally {
                flying = false
            }
        }
    }
    // A fresh lambda each time: equal references to the local function would keep the first composition's.
    val decideNow by rememberUpdatedState<(Verdict) -> Unit> { decide(it) }
    val flyingNow by rememberUpdatedState(flying)

    val at = verdicts.size
    if (at >= cards.size) {
        val lines = cards.zip(verdicts).map { (card, v) -> DeckLine(card.question, v, sideLabel(card, v)) }
        DeckSummary(summaryOf(verdicts), lines, colors, key)
        when {
            sending -> Text(stringResource(R.string.deck_sending), style = ChatType.meta.copy(color = colors.muted), modifier = Modifier.testTag("deck:sending"))
            unconfirmed -> Text(stringResource(R.string.deck_unconfirmed), style = ChatType.body.copy(color = colors.err), modifier = Modifier.testTag("deck:unconfirmed"))
            failed -> {
                Text(stringResource(R.string.deck_not_taken), style = ChatType.body.copy(color = colors.err), modifier = Modifier.testTag("deck:failed"))
                ChatActions {
                    ChatButton(::undo, colors, Modifier.testTag("deck:undo")) { ChatButtonText(stringResource(R.string.deck_undo)) }
                    ChatButton({ if (!latch.held) { latch.fire(); submit(verdicts, summaryOf(verdicts)) } }, colors, Modifier.testTag("deck:resend"), ChatButtonKind.Primary, enabled = enabled && blocked == null) {
                        ChatButtonText(stringResource(R.string.deck_send_again))
                    }
                }
            }
        }
        blocked?.let { Text(it, style = ChatType.meta.copy(color = colors.muted)) }
        return
    }

    val card = cards[at]
    val o = offset.value
    val pull = (max(abs(o.x), -o.y) / threshold).coerceIn(0f, 1f)
    val leaning = BoolDeck.verdictFor(o.x, o.y, 0f, 0f, threshold * 0.25f)
    val edge = when (leaning) {
        Verdict.Yes -> lerp(colors.outline, colors.done, pull)
        Verdict.No -> lerp(colors.outline, colors.err, pull)
        Verdict.Skip -> lerp(colors.outline, colors.dim, pull)
        null -> colors.outline
    }
    val spoken = stringResource(R.string.deck_card_spoken, at + 1, cards.size, card.question, card.yes, card.no)
    val skipLabel = stringResource(R.string.deck_skip)
    // Above the hint and buttons that follow, so a card flies over them.
    Box(Modifier.fillMaxWidth().zIndex(1f).padding(top = ChatSpace.xs, bottom = ChatSpace.md)) {
        if (at + 1 < cards.size) {
            // The next card waits under this one and comes up as this one leaves.
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        val s = 0.94f + 0.04f * pull
                        scaleX = s
                        scaleY = s
                        translationY = (1f - pull) * 10.dp.toPx()
                    }
                    .clip(ChatShapes.panel)
                    .border(1.dp, colors.outline.copy(alpha = 0.25f), ChatShapes.panel)
                    .background(lerp(colors.surf, colors.bg, 0.5f)),
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .onSizeChanged { cardSize = it }
                .graphicsLayer {
                    val now = offset.value
                    translationX = now.x
                    translationY = now.y + (1f - rise.value) * 12.dp.toPx()
                    rotationZ = (now.x / max(cardSize.width, 1)) * 14f
                    val s = 0.95f + 0.05f * rise.value
                    scaleX = s
                    scaleY = s
                    alpha = fade.value
                }
                .clip(ChatShapes.panel)
                .border(if (leaning == null) 1.dp else 2.dp, if (leaning == null) colors.outline.copy(alpha = 0.35f) else edge, ChatShapes.panel)
                .background(colors.surf)
                .semantics {
                    contentDescription = spoken
                    if (live) {
                        customActions = listOf(
                            CustomAccessibilityAction(card.yes) { decideNow(Verdict.Yes); true },
                            CustomAccessibilityAction(card.no) { decideNow(Verdict.No); true },
                            CustomAccessibilityAction(skipLabel) { decideNow(Verdict.Skip); true },
                        )
                    }
                }
                .pointerInput(key, live) {
                    if (!live) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (flyingNow) return@awaitEachGesture
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        var drag = Offset.Zero
                        var moved = false
                        var past = false
                        val slop = viewConfiguration.touchSlop
                        while (true) {
                            // Ahead of the card's children: a drag over a code block still moves the card.
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val total = change.position - down.position
                            if (!moved) {
                                if (total.getDistance() < slop) continue
                                // Downwards is the list's scroll, not a verdict: the touch is not the deck's.
                                if (total.y > 0 && total.y > abs(total.x)) return@awaitEachGesture
                                moved = true
                            }
                            // From here every move over the card is the deck's: the tab swipe, the list and
                            // the card's children see it taken.
                            change.consume()
                            tracker.addPosition(change.uptimeMillis, change.position)
                            drag = total
                            val beyond = BoolDeck.verdictFor(drag.x, drag.y, 0f, 0f, threshold) != null
                            if (beyond && !past) haptics.tick()
                            past = beyond
                            val to = drag
                            scope.launch { offset.snapTo(to) }
                        }
                        if (!moved) return@awaitEachGesture
                        val velocity = tracker.calculateVelocity()
                        val verdict = BoolDeck.verdictFor(drag.x, drag.y, velocity.x, velocity.y, threshold)
                        if (verdict != null) {
                            if (!past) haptics.tick()
                            decideNow(verdict)
                        } else {
                            scope.launch {
                                if (motion) offset.animateTo(Offset.Zero, spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium))
                                else offset.snapTo(Offset.Zero)
                            }
                        }
                    }
                }
                .testTag("deck:card"),
        ) {
            Column(Modifier.fillMaxWidth().padding(ChatSpace.card), verticalArrangement = Arrangement.spacedBy(ChatSpace.sm)) {
                if (card.blocks.none { it !is FormBlock.Field }) Text(card.question, style = ChatType.prose(false).copy(color = colors.text))
                card.blocks.forEach { FormBlockView(it, colors) }
            }
            if (leaning != null) {
                Text(
                    when (leaning) {
                        Verdict.Yes -> card.yes
                        Verdict.No -> card.no
                        Verdict.Skip -> skipLabel
                    },
                    style = ChatType.label.copy(color = edge),
                    modifier = Modifier
                        .align(
                            when (leaning) {
                                Verdict.Yes -> Alignment.TopStart
                                Verdict.No -> Alignment.TopEnd
                                Verdict.Skip -> Alignment.BottomCenter
                            },
                        )
                        .padding(ChatSpace.sm)
                        .graphicsLayer { alpha = pull }
                        .clip(ChatShapes.card)
                        .background(colors.surf)
                        .border(1.dp, edge, ChatShapes.card)
                        .padding(horizontal = ChatSpace.sm, vertical = ChatSpace.xs)
                        .clearAndSetSemantics { },
                )
            }
        }
    }
    Text(
        stringResource(R.string.deck_hint, card.no, card.yes),
        style = ChatType.meta.copy(color = colors.muted, textAlign = TextAlign.Center),
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics { },
    )
    val canAct = live && !flying
    DeckProgress(verdicts, cards.size, colors)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ChatSpace.sm)) {
        ChatButton({ haptics.tick(); decide(Verdict.No) }, colors, Modifier.weight(1f).heightIn(min = 48.dp).testTag("deck:no"), ChatButtonKind.Secondary, canAct) {
            Icon(Icons.Default.Close, null, Modifier.size(18.dp))
            Spacer(Modifier.width(ChatSpace.sm))
            ChatButtonText(card.no)
        }
        ChatButton({ haptics.tick(); decide(Verdict.Yes) }, colors, Modifier.weight(1f).heightIn(min = 48.dp).testTag("deck:yes"), ChatButtonKind.Primary, canAct) {
            Icon(Icons.Default.Check, null, Modifier.size(18.dp))
            Spacer(Modifier.width(ChatSpace.sm))
            ChatButtonText(card.yes)
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        ChatButton(::undo, colors, Modifier.heightIn(min = 48.dp).testTag("deck:undo"), ChatButtonKind.Quiet, enabled = !flying && !sending && at > 0) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, null, Modifier.size(18.dp))
            Spacer(Modifier.width(ChatSpace.sm))
            ChatButtonText(stringResource(R.string.deck_undo))
        }
        ChatButton({ haptics.tick(); decide(Verdict.Skip) }, colors, Modifier.heightIn(min = 48.dp).testTag("deck:skip"), ChatButtonKind.Quiet, canAct) { ChatButtonText(skipLabel) }
    }
    blocked?.let { Text(it, style = ChatType.meta.copy(color = colors.muted)) }
}

@Composable
private fun sideLabel(card: DeckCard, verdict: Verdict): String = when (verdict) {
    Verdict.Yes -> card.yes
    Verdict.No -> card.no
    Verdict.Skip -> stringResource(R.string.deck_skipped)
}

/** Most cards that still get a dot each; a longer deck shows a counter over a thin bar. */
private const val MAX_DOTS = 8

/** Where the deck stands: a dot per card for a short deck, else "3 / 12" over a thin bar. */
@Composable
private fun DeckProgress(verdicts: List<Verdict>, cards: Int, colors: ChatColors) {
    if (cards <= MAX_DOTS) {
        DeckDots(verdicts, cards, colors)
        return
    }
    val spoken = stringResource(R.string.deck_progress, verdicts.size, cards)
    Column(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = spoken }.testTag("deck:dots"),
        verticalArrangement = Arrangement.spacedBy(ChatSpace.xs),
    ) {
        Text(
            stringResource(R.string.form_count, verdicts.size + 1, cards),
            style = ChatType.label.copy(color = colors.muted, textAlign = TextAlign.Center),
            modifier = Modifier.fillMaxWidth(),
        )
        LinearProgressIndicator(
            progress = { verdicts.size.toFloat() / cards },
            modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
            color = colors.accentText,
            trackColor = colors.outline.copy(alpha = 0.25f),
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
    }
}

/** One dot per card: answered ones in their side's colour, the current one ringed, the rest faint. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeckDots(verdicts: List<Verdict>, cards: Int, colors: ChatColors) {
    val spoken = stringResource(R.string.deck_progress, verdicts.size, cards)
    val motion = motionAllowed()
    FlowRow(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = spoken }.testTag("deck:dots"),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        repeat(cards) { i ->
            val fill = when (verdicts.getOrNull(i)) {
                Verdict.Yes -> colors.done
                Verdict.No -> colors.err
                Verdict.Skip -> colors.dim
                null -> Color.Transparent
            }
            val shown by animateColorAsState(fill, io.github.erikfrish.herdline.ui.components.motionSpec(motion, tween(150)), label = "deckDot")
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(shown)
                    .border(1.dp, if (i == verdicts.size) colors.accentText else if (fill == Color.Transparent) colors.rule else fill, CircleShape),
            )
        }
    }
}

/** The quiet line a finished deck folds to: "✓ 9 Fix · 2 Ignore · 1 skipped", opening to each card's answer. */
@Composable
private fun DeckSummary(summary: String, lines: List<DeckLine>, colors: ChatColors, key: String) {
    var open by rememberSaveable(key) { mutableStateOf(false) }
    val state = stringResource(if (open) R.string.deck_hide_answers else R.string.deck_show_answers)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button) { open = !open }
            .semantics(mergeDescendants = true) { stateDescription = state }
            .testTag("deck:summary"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(summary, style = ChatType.body.copy(color = colors.text, fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f))
        DisclosureArrow(open, 18.dp, colors.dim)
    }
    if (open) {
        Column(Modifier.fillMaxWidth().testTag("deck:lines"), verticalArrangement = Arrangement.spacedBy(ChatSpace.xs)) {
            lines.forEach { line ->
                val spoken = stringResource(R.string.deck_line_spoken, line.question, line.label)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 32.dp).clearAndSetSemantics { contentDescription = spoken },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(line.question, style = ChatType.body.copy(color = colors.text), modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(ChatSpace.md))
                    Text(
                        line.label,
                        style = ChatType.body.copy(
                            color = when (line.verdict) {
                                Verdict.Yes -> colors.done
                                Verdict.No -> colors.err
                                Verdict.Skip -> colors.muted
                            },
                            fontStyle = if (line.verdict == Verdict.Skip) FontStyle.Italic else FontStyle.Normal,
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                }
            }
        }
    }
}

/** A finished deck in the transcript: the same summary line, opening to each card's answer. */
@Composable
internal fun DeckAnswers(answers: List<ChatFormAnswer>, colors: ChatColors, modifier: Modifier = Modifier) {
    val yes = answers.firstOrNull { it.verdict == Verdict.Yes }?.answer ?: stringResource(R.string.deck_yes)
    val no = answers.firstOrNull { it.verdict == Verdict.No }?.answer ?: stringResource(R.string.deck_no)
    val skipped = stringResource(R.string.deck_skipped)
    val res = LocalContext.current.resources
    val lines = answers.map { a ->
        val v = a.verdict ?: Verdict.Skip
        DeckLine(a.question.ifBlank { a.name }, v, if (v == Verdict.Skip) skipped else a.answer)
    }
    val summary = BoolDeck.summary(
        BoolDeck.tally(lines.map { it.verdict }), yes, no,
        count = { n, side -> res.getString(R.string.deck_count, n, side) },
        skipped = { n -> res.getQuantityString(R.plurals.deck_skipped_count, n, n) },
    )
    ChatCard(colors, modifier.testTag("chat:deck:answers")) {
        Text(stringResource(R.string.form_answered), style = ChatType.label.copy(color = colors.done))
        DeckSummary(summary, lines, colors, "answers:" + answers.joinToString(",") { it.name })
    }
}

/**
 * The deck's frame: no surface or outline of its own, so the swipeable card is the one thing with an edge. It
 * does not clip: a swiped card flies over it and its neighbours; only the list's own edges (the top bar, the
 * composer) cut it off.
 */
@Composable
private fun DeckFrame(modifier: Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ChatSpace.sm),
    ) { content() }
}
