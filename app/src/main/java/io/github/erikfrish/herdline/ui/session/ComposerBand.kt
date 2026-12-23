package io.github.erikfrish.herdline.ui.session

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import io.github.erikfrish.herdline.ui.components.Haptic
import io.github.erikfrish.herdline.ui.components.Press
import io.github.erikfrish.herdline.ui.components.pressScale
import io.github.erikfrish.herdline.ui.components.rememberHaptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalWindowInfo
import kotlin.math.roundToInt
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.OmpContext
import io.github.erikfrish.herdline.core.REASON_UNSUPPORTED
import io.github.erikfrish.herdline.core.REASON_UNUSABLE
import io.github.erikfrish.herdline.core.RenderFrame
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.data.ComposerAction
import io.github.erikfrish.herdline.data.Draft
import io.github.erikfrish.herdline.ui.chat.ChatType
import io.github.erikfrish.herdline.ui.chat.chatColors
import io.github.erikfrish.herdline.ui.chat.tsp.field
import io.github.erikfrish.herdline.ui.components.NoticeAction
import io.github.erikfrish.herdline.ui.components.glide
import io.github.erikfrish.herdline.ui.components.jelly
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.components.motionSpec
import io.github.erikfrish.herdline.ui.components.rememberTick
import io.github.erikfrish.herdline.ui.glass.GlassMenu
import io.github.erikfrish.herdline.ui.places.hostLabels
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal fun contextHairlineFraction(context: OmpContext?): Float? {
    context ?: return null
    val fraction = context.percent?.div(100.0) ?: run {
        val tokens = context.tokens ?: return null
        val window = context.contextWindow?.takeIf { it > 0 } ?: return null
        tokens.toDouble() / window
    }
    return fraction.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)?.toFloat()
}

internal enum class HairlineTone { Accent, Warning, Error }

internal fun contextHairlineTone(fraction: Float): HairlineTone = when {
    fraction >= 0.88f -> HairlineTone.Error
    fraction >= 0.70f -> HairlineTone.Warning
    else -> HairlineTone.Accent
}

@Composable
private fun Modifier.composerHairline(contextFraction: Float?, working: Boolean, accent: Color, motion: Boolean): Modifier {
    val fraction = contextFraction?.coerceIn(0f, 1f)
    if (fraction == null && !working) return this
    val colors = chatColors(accent)
    val track = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
    val fill = when (contextHairlineTone(fraction ?: 0f)) {
        HairlineTone.Accent -> accent
        HairlineTone.Warning -> colors.blocked
        HairlineTone.Error -> colors.err
    }
    val progress = fraction?.let { animateFloatAsState(it, motionSpec(motion, glide()), label = "context usage") }
    val sweep = if (working && motion) {
        rememberInfiniteTransition(label = "working").animateFloat(
            initialValue = -0.28f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1600, easing = LinearEasing)),
            label = "comet",
        )
    } else null
    val comet = if (sweep != null) remember(colors.working) {
        val clear = colors.working.copy(alpha = 0f)
        Brush.horizontalGradient(listOf(clear, colors.working.copy(alpha = 0.8f), clear))
    } else null
    return drawWithContent {
        drawContent()
        // The outer clip and border remain intact; animate only the drawing, not the field.
        translate(top = 1.dp.toPx()) {
            val edge = Size(size.width, 2.dp.toPx())
            if (progress != null) {
                drawRect(track, size = edge)
                drawRect(fill, size = edge.copy(width = edge.width * progress.value.coerceIn(0f, 1f)), alpha = 0.68f)
            }
            if (sweep != null && comet != null) {
                translate(left = sweep.value * edge.width) {
                    drawRect(comet, size = edge.copy(width = edge.width * 0.28f))
                }
            } else if (working) {
                drawRect(colors.working, size = edge, alpha = 0.32f)
            }
        }
    }
}

internal fun shouldClearFocusOnImeClose(
    previousTarget: Int,
    target: Int,
    peak: Int,
    bottom: Int,
): Boolean = (previousTarget > 0 && target == 0) ||
    (peak > 0 && bottom == 0) ||
    // A smaller positive destination is a keyboard resize, not a dismissal.
    ((target == 0 || target >= peak) && peak - bottom > 1)

private val BandOpenEasing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

// Measure controls at full size throughout. Only the space reserved for them changes;
// the glyphs stay centred in that space rather than getting squeezed by Row.
private fun Modifier.actionReveal(fraction: Float, active: Boolean, vertical: Boolean = false): Modifier {
    val interaction = if (active) Modifier else Modifier.clearAndSetSemantics {}.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
    return then(interaction).graphicsLayer {
        clip = true
        // The two slots have complementary fractions. Never show both copies of + and mic.
        alpha = ((fraction - 0.5f) * 3f).coerceIn(0f, 1f)
    }.layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        val width = if (vertical) child.width else (child.width * fraction).roundToInt()
        val height = if (vertical) (child.height * fraction).roundToInt() else child.height
        layout(width, height) { child.placeRelative((width - child.width) / 2, (height - child.height) / 2) }
    }
}

internal fun composerCollapsed(
    twoRow: Boolean,
    hasTspBar: Boolean,
    namesPane: Boolean = false,
    focused: Boolean = false,
    text: String = "",
    hasAttachments: Boolean = false,
    hasNotice: Boolean = false,
    locked: Boolean = false,
    destinationMismatch: Boolean = false,
    inFlight: Boolean = false,
    menu: Boolean = false,
    cardOpen: Boolean = false,
): Boolean = (twoRow || hasTspBar) && !namesPane && !focused && text.isEmpty() &&
    !hasAttachments && !hasNotice && !locked && !destinationMismatch && !inFlight && !menu && !cardOpen

/**
 * The inline band: + menu · field · Send. The field is one line when empty
 * (48 dp in a 64 dp band), grows to five lines, then scrolls inside. A
 * [compact][ComposerFit.Compact] fit drops the band's padding and keeps one line.
 */
@Composable
internal fun ComposerBand(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    accent: Color,
    /** The draft's pane title, for the placeholder and the field's spoken hint. */
    title: String,
    view: ShellView?,
    /** The node the To-line names after the pane, qualified as hostLabels does. */
    toHost: String = "",
    /** The pane the To-line names: the one on screen (CT-1: in Chat, the one read here). */
    toPane: String? = view?.focusedPane,
    /** Send's spoken hint, in Chat "Sends into ‹pane›'s terminal" (CT-1). */
    sendHint: String? = null,
    agentStatus: AgentStatus?,
    readOnly: Boolean,
    menu: Boolean,
    menuItems: List<ComposerAction>,
    fit: ComposerFit,
    /**
     * The draft's files as a fit without [chips][ComposerFit.chips] shows them
     * at the head of the To-line, or null for none.
     */
    attachmentsLine: String? = null,
    /** A compact notice's actions, 48 dp tall here instead of in their own row. */
    noticeActions: List<NoticeAction>,
    /** A compact notice's sentence, shown first in the field's top line. */
    inlineNotice: String?,
    onMenu: (Boolean) -> Unit,
    insertEnabled: Boolean,
    /** Why Insert is off, shown in its menu item instead of its help; null while it is on. */
    insertReason: String? = null,
    sendEnabled: Boolean,
    /** The slot's verb: Send, Queue behind the running turn (§1 S), or Steer into it. */
    face: SlotFace = SlotFace.Send,
    onInsert: () -> Unit,
    onSend: () -> Unit,
    /** Queue beside Steer for a draft; null where the slot offers no second verb. */
    onQueue: (() -> Unit)? = null,
    queueEnabled: Boolean = true,
    /** Deliveries Send has started: the face flicks as it grows. */
    sends: Int = 0,
    destinationMismatch: Boolean,
    onTerminalKeyboard: () -> Unit,
    onLargerEditor: () -> Unit,
    onFieldFocus: (Boolean) -> Unit,
    /** The draft is held (unsettled): read-only, and shown so (R1). */
    locked: Boolean,
    /** A tap on the lock line: Unlock's confirmation, so "Unlock to edit" is never words without a way. */
    onUnlock: (() -> Unit)? = null,
    /** A delivery is on its way: the To-line says so instead of the agent's status (R9). */
    inFlight: Boolean,
    /** UR3's pickers: the menu offers them only while [attachReason] is null. */
    onAttachImage: () -> Unit = {},
    onAttachFile: () -> Unit = {},
    /** Why files can't be attached now, shown under both attach items; null when they can. */
    attachReason: String? = null,
    fieldCanFocus: Boolean = true,
    /** The To-line names the pane; off in Chat, whose header already does. */
    namesPane: Boolean = true,
    attachments: (@Composable (Modifier) -> Unit)? = null,
    hasAttachments: Boolean = attachments != null || attachmentsLine != null,
    /** Stop the running turn: shown in the slot without a draft; null where no turn runs or none can stop. */
    onStop: (() -> Unit)? = null,
    /** Chat's Stop call is out: the slot keeps Stop, its ring turning, until the answer. */
    stopping: Boolean = false,
    /** Why the last Stop did nothing (Chat's stop problem), read when [stopping] ends. */
    stopProblem: String? = null,
    /** Each increase focuses the field and shows the keyboard (a message's Quote or Edit). */
    focusAsk: Int = 0,
    /** omp-native's bar (model, rate, cost) for the band's bottom row; Send moves into it. Null: the band is one row. */
    tspBar: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
    /** The state's notice as the band's one muted line, in the two-row fit; the others take [inlineNotice]. */
    noticeLine: NoticeLine? = null,
    /** What the empty field says of the state: working (steer or queue) or offline (draft kept). */
    fieldHint: FieldHint = FieldHint.Message,
    /** A card over the composer waits for an answer: the field shows no caret meanwhile. */
    cardOpen: Boolean = false,
    /** omp's next-message prediction: the empty field shows it as its muted placeholder. */
    ghost: String? = null,
    /** Starts phone Live voice; null where Live is unavailable, so Send is exactly as before. */
    onStartLive: (() -> Unit)? = null,
    /** Starts Hex dictation on the host; null where it can't run. Also what the armed Mic does when Live is unavailable. */
    onDictate: (() -> Unit)? = null,
    /** Opens the host's speech model picker. */
    onHexModels: (() -> Unit)? = null,
    transformation: VisualTransformation = VisualTransformation.None,
    pasteImages: PasteImages? = null,
    blocks: List<PasteBlock> = emptyList(),
    onToggleBlock: ((Int) -> Unit)? = null,
    contextFraction: Float? = null,
    working: Boolean = false,
) {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(focusAsk) {
        if (focusAsk > 0 && fieldCanFocus) {
            requester.requestFocus()
            keyboard?.show()
        }
    }
    val lockedDescription = stringResource(R.string.composer_locked_description)
    val sendingDescription = stringResource(R.string.composer_sending_description)
    val hint = if (title.isEmpty()) stringResource(R.string.composer_message_empty) else stringResource(R.string.composer_message, title)
    val context = LocalContext.current
    val lines = value.text.count { it == '\n' } + 1
    val hasText = value.text.isNotBlank()
    // Radius only (M4): the band's heights, paddings and fill are ComposerFit's. Rounder than cards, as the
    // one control the thumb lives on.
    val shape = RoundedCornerShape(24.dp)
    // The only primary action: Send, once the native check allows; while a turn runs and
    // there is no draft, Stop in its place. The two faces swap with a quick scale and fade.
    val tick = rememberTick()
    val haptics = rememberHaptics()
    val motion = motionAllowed()
    // A Stop this slot started answers here: Sent and the ring closes, or Failed and the square shakes.
    // The face stays for that answer even when the turn's end takes Stop away in the same frame.
    var stopMine by remember { mutableStateOf(false) }
    var stopClosing by remember { mutableStateOf(false) }
    var stopShakes by remember { mutableIntStateOf(0) }
    var stopHeld by remember { mutableStateOf(false) }
    val wasStopping = remember { mutableStateOf(false) }
    val problemNow by rememberUpdatedState(stopProblem)
    LaunchedEffect(stopping) {
        val answer = stopAnswer(wasStopping.value, stopping, problemNow)
        wasStopping.value = stopping
        if (answer == null) return@LaunchedEffect
        val mine = stopMine
        stopMine = false
        if (!mine) return@LaunchedEffect
        haptics.play(answer)
        stopHeld = true
        try {
            if (answer == Haptic.Sent) {
                stopClosing = true
                if (motion) delay(STOP_CLOSE_MS)
            } else {
                stopShakes++
                if (motion) delay(STOP_SHAKE_MS)
            }
        } finally {
            stopClosing = false
            stopHeld = false
        }
    }
    val sendPress = remember { MutableInteractionSource() }
    val micPress = remember { MutableInteractionSource() }
    val voiceSlot: @Composable (Boolean) -> Unit = { active ->
        if (voiceButtonShown(onDictate != null, onStartLive != null, locked, inFlight)) {
            val tapAction = onDictate ?: onStartLive
            val longAction = if (onDictate != null) onStartLive else null
            val tapLabel = stringResource(if (onDictate != null) R.string.hex_mic_start else R.string.live_mic)
            val longLabel = if (longAction != null) stringResource(R.string.live_mic) else null
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .pressScale(micPress, Press.Icon)
                    .combinedClickable(
                        enabled = active,
                        onClickLabel = tapLabel,
                        onLongClickLabel = longLabel,
                        role = Role.Button,
                        interactionSource = micPress,
                        indication = LocalIndication.current,
                        hapticFeedbackEnabled = false,
                        onLongClick = if (longAction != null) ({ haptics.hold(); longAction() }) else null,
                    ) { tapAction?.invoke() }
                    .then(if (active) Modifier.testTag("composer:mic") else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                Icon(MicGlyph, tapLabel, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            }
        }
    }
    val canStop = onStop != null || stopping || stopHeld
    val showDraft = !stopHeld
    val primary = primaryAction(face, canStop, showDraft && hasText, showDraft && hasAttachments)
    val sendSlot: @Composable (Boolean) -> Unit = { active ->
      Row(verticalAlignment = Alignment.CenterVertically) {
        if (showDraft && onQueue != null && (hasText || hasAttachments)) {
            val queueLabel = stringResource(R.string.composer_queue)
            TextButton(
                onClick = onQueue,
                enabled = queueEnabled,
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = queueLabel }.testTag("composer:queue_action"),
            ) { Text(queueLabel, maxLines = 1) }
        }
        AnimatedContent(
            targetState = primary,
            transitionSpec = {
                if (motion) (scaleIn(glide(), initialScale = 0.6f) + fadeIn(tween(120))) togetherWith (scaleOut(tween(100), targetScale = 0.6f) + fadeOut(tween(100)))
                else fadeIn(tween(0)) togetherWith fadeOut(tween(0))
            },
            label = "sendOrStop",
        ) { action ->
            when (action) {
                PrimaryAction.Stop -> StopButton(stopping = stopping, closing = stopClosing, shakes = stopShakes, active = active, enabled = active && onStop != null && !stopping && !stopHeld) {
                    tick()
                    stopMine = true
                    onStop?.invoke()
                }
                // Nothing to deliver and nothing to stop: no dead button, the slot keeps its width.
                PrimaryAction.None -> Box(Modifier.size(48.dp))
                else -> Box(
                    Modifier
                        .heightIn(min = 48.dp)
                        .widthIn(min = 48.dp)
                        .clip(CircleShape)
                        // The accessibility node must say what the visuals say: a
                        // greyed Send is disabled even though the tap target stays
                        // clickable so the precheck notice explains the refusal
                        // (lab.3 D5).
                        .semantics { if (!sendEnabled) disabled() }
                        // No tick on the tap: the answer plays Sent or Failed once it comes (ComposerInputs.cue).
                        .clickable(
                            enabled = sendEnabled,
                            onClickLabel = sendHint,
                            role = Role.Button,
                            interactionSource = sendPress,
                            indication = LocalIndication.current,
                            onClick = onSend,
                        )
                        .testTag("composer:send"),
                    contentAlignment = Alignment.Center,
                ) {
                    SendFace(sendEnabled, accent, face, sends, sendPress)
                }
            }
        }
      }
    }
    var focused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val density = LocalDensity.current
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    val imeTarget = WindowInsets.imeAnimationTarget
    val ime = WindowInsets.ime
    val window = LocalWindowInfo.current
    var imeClosing by remember(focused, menu, cardOpen, window, density, imeTarget, ime) { mutableStateOf(false) }
    // A picker owns a separate window. Forget the old peak while it (or the + menu)
    // owns input; its keyboard disappearing isn't a dismissal of this field's IME.
    LaunchedEffect(focused, menu, cardOpen, window, density, imeTarget, ime) {
        if (!focused || menu || cardOpen) return@LaunchedEffect
        var previousTarget = 0
        var peak = 0
        snapshotFlow {
            if (window.isWindowFocused) imeTarget.getBottom(density) to ime.getBottom(density) else null
        }.collect { insets ->
            if (insets == null) {
                imeClosing = false
                previousTarget = 0
                peak = 0
            } else {
                val (target, bottom) = insets
                // Collapse immediately, but keep the input connection until the IME is offscreen.
                // Dropping it mid-slide can switch the keyboard to a taller default layout.
                imeClosing = (imeClosing && target == 0) || shouldClearFocusOnImeClose(previousTarget, target, peak, bottom)
                if (imeClosing && bottom == 0) focusManager.clearFocus()
                previousTarget = target
                peak = if (bottom == target) bottom else maxOf(peak, bottom)
            }
        }
    }
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val hardKeyboard = configuration.hardKeyboardHidden == android.content.res.Configuration.HARDKEYBOARDHIDDEN_NO
    val touch = androidx.compose.ui.platform.LocalInputModeManager.current.inputMode == androidx.compose.ui.input.InputMode.Touch
    val collapsible = composerCollapsed(
        twoRow = fit.twoRow,
        hasTspBar = tspBar != null,
        namesPane = namesPane,
        text = value.text,
        hasAttachments = hasAttachments,
        hasNotice = noticeLine != null || inlineNotice != null || noticeActions.isNotEmpty(),
        locked = locked,
        destinationMismatch = destinationMismatch,
        inFlight = inFlight,
        menu = menu,
        cardOpen = cardOpen,
    )
    // A touch focus can precede the keyboard by several hundred milliseconds. Start the
    // reveal with its first movement, but don't wait indefinitely for a floating IME.
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    val imeShown = WindowInsets.isImeVisible
    val awaitIme = motion && collapsible && focused && !imeClosing && touch && !hardKeyboard && !readOnly && keyboard != null
    var waiting by remember(focused) { mutableStateOf(awaitIme && !imeShown && ime.getBottom(density) == 0) }
    if (waiting) LaunchedEffect(awaitIme, imeShown, ime, density) {
        if (awaitIme && !imeShown) {
            kotlinx.coroutines.withTimeoutOrNull(650L) {
                snapshotFlow { ime.getBottom(density) }.first { it > 0 }
            }
        }
        waiting = false
    }
    val collapsed = collapsible && (!focused || imeClosing || (awaitIme && waiting && !imeShown))
    val hasToolbar = fit.twoRow || tspBar != null
    val target = if (collapsed) 0f else 1f
    val expansion = if (motion) animateFloatAsState(
        target,
        if (collapsed) tween(110, easing = FastOutLinearInEasing) else tween(300, easing = BandOpenEasing),
        label = "composerExpansion",
    ).value else target
    val inline = 1f - expansion
    val bandModifier = Modifier
        .fillMaxWidth()
        .clip(shape)
        // A held draft's field is read-only and looks it (R1).
        // Light: the surface itself (white), so the composer stands off the page; dark keeps its faint lift.
        .background(
            when {
                locked -> MaterialTheme.colorScheme.surfaceContainerLow
                MaterialTheme.colorScheme.surface.luminance() > 0.5f -> MaterialTheme.colorScheme.surfaceContainerLowest
                else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
            },
        )
        .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f), shape)
        .composerHairline(contextFraction, working, accent, motion)
        .heightIn(min = 48.dp + (fit.bandMin - 48).dp * expansion, max = if (hasToolbar) androidx.compose.ui.unit.Dp.Infinity else fit.bandMax.dp)
        .padding(start = 4.dp, end = 4.dp, top = fit.bandTop.dp, bottom = fit.band.dp)
    val plus: @Composable (Boolean) -> Unit = { active ->
        Box {
            val plusPress = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .size(48.dp)
                    .pressScale(plusPress, Press.Icon)
                    .clickable(enabled = active, role = Role.Button, interactionSource = plusPress, indication = LocalIndication.current, onClick = { onMenu(true) })
                    .then(if (active) Modifier.testTag("composer:plus") else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.Add, stringResource(R.string.composer_menu), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            GlassMenu(expanded = active && menu, onDismissRequest = { onMenu(false) }) {
                // UR3's pickers lead the menu, also while they can't be used:
                // then each names why instead of its help.
                val attachItem = @Composable { title: Int, help: Int, tag: String, onClick: () -> Unit ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(stringResource(title))
                                Text(
                                    attachReason ?: stringResource(help),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (attachReason == null) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA)
                                    },
                                )
                            }
                        },
                        enabled = attachReason == null,
                        onClick = onClick,
                        modifier = Modifier.testTag(tag),
                    )
                }
                attachItem(R.string.attachment_attach_image, R.string.attach_image_help, "composer:attach_image", onAttachImage)
                attachItem(R.string.attachment_attach_file, R.string.attach_file_help, "composer:attach_file", onAttachFile)
                if (onStartLive != null) DropdownMenuItem(
                    text = {
                        Column {
                            Text(stringResource(R.string.live_mic))
                            Text(stringResource(R.string.live_mic_help), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    onClick = { onMenu(false); onStartLive() },
                    modifier = Modifier.testTag("composer:menu_live"),
                )
                if (onHexModels != null) DropdownMenuItem(
                    text = { Text(stringResource(R.string.hex_models_menu)) },
                    onClick = { onMenu(false); onHexModels() },
                    modifier = Modifier.testTag("composer:menu_hex_models"),
                )
                menuItems.forEach { action ->
                    when (action) {
                        ComposerAction.Insert -> DropdownMenuItem(
                            text = {
                                Column {
                                    Text(stringResource(R.string.composer_insert_no_enter))
                                    // Off: the reason it is off; on: its help.
                                    Text(
                                        insertReason ?: stringResource(R.string.composer_insert_no_enter_help),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            enabled = insertEnabled,
                            onClick = { onMenu(false); onInsert() },
                            modifier = Modifier.testTag("composer:insert"),
                        )
                        ComposerAction.LargerEditor -> DropdownMenuItem(
                            text = { Text(stringResource(R.string.composer_larger_editor)) },
                            onClick = { onMenu(false); onLargerEditor() },
                        )
                        ComposerAction.TerminalKeyboard -> DropdownMenuItem(
                            text = { Text(stringResource(R.string.composer_terminal_keyboard)) },
                            onClick = onTerminalKeyboard,
                        )
                        // The editor's own paste: into the local draft at the
                        // selection, never to the pane; off while it is held.
                        ComposerAction.Paste -> DropdownMenuItem(
                            text = {
                                Column {
                                    Text(stringResource(R.string.composer_paste_clipboard))
                                    if (locked) {
                                        Text(
                                            stringResource(R.string.composer_locked_reason),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            },
                            enabled = !readOnly,
                            onClick = {
                                onMenu(false)
                                if (!readOnly) pasteClip(context.getSystemService(ClipboardManager::class.java)?.primaryClip, value, onValueChange, pasteImages)
                            },
                        )
                    }
                }
                if (onToggleBlock != null) blocks.forEach { block ->
                    DropdownMenuItem(
                        text = { Text(stringResource(if (block.collapsed) R.string.paste_expand else R.string.paste_fold, block.id)) },
                        onClick = { onMenu(false); onToggleBlock(block.id) },
                    )
                }
                // A notice's further actions: the notice line has room for one.
                noticeLine?.overflow?.forEach { a ->
                    DropdownMenuItem(
                        text = { Text(a.label) },
                        enabled = a.enabled,
                        onClick = { onMenu(false); a.onClick() },
                        modifier = a.tag?.let { Modifier.testTag(it) } ?: Modifier,
                    )
                }
            }
        }
    }
    val fieldRow: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
        // The compact and side fits keep the + before the field; the two-row band has it in its second row.
        if (!fit.twoRow) plus(true)
        else if (inline > 0f) Box(Modifier.actionReveal(inline, collapsed)) { plus(collapsed) }
        // The field's inner width, which the To-line is fitted to by display columns (U1-1).
        var fieldPx by remember { mutableIntStateOf(0) }
        // No keyboard to type with, no caret: an unspecified brush also stops its blink and every
        // frame it costs (a transparent one still blinks unseen).
        ImageKeyboard(pasteImages) {
        BasicTextField(
            value = value,
            visualTransformation = transformation,
            onValueChange = onValueChange,
            readOnly = readOnly,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(if (caretShown(cardOpen, imeShown, hardKeyboard)) accent else Color.Unspecified),
            // Enter writes a newline here; only the buttons deliver.
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                autoCorrectEnabled = true,
                keyboardType = KeyboardType.Text,
            ),
            minLines = 1,
            maxLines = fit.maxLines,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .padding(horizontal = 6.dp)
                .focusRequester(requester)
                .focusProperties { canFocus = fieldCanFocus }
                .onFieldFocus {
                    focused = it
                    onFieldFocus(it)
                }
                .fieldState(locked, inFlight, lockedDescription, sendingDescription, hint)
                .onSizeChanged { if (namesPane) fieldPx = it.width }
                .imagePasteMenu(pasteImages)
                .testTag("composer:field"),
            decorationBox = { inner ->
                // Two rows in every state (UR2, design 528f5b8 and 4bced42): the
                // To-line slot, then the placeholder or the typed text. Regular
                // holds the text row on the + and Send axis, so extra lines
                // and spare height go above; Compact centres the pair.
                val toLineDp = with(LocalDensity.current) { fit.toLine.sp.toDp() }
                val textRowDp = with(LocalDensity.current) { ComposerFit.FIELD_LINE.sp.toDp() }
                val axisGap = fit.axisGap(LocalDensity.current.fontScale).dp
                val expand = (lines >= 2 || blocks.isNotEmpty()) && !fit.compact
                Box(contentAlignment = if (fit.onAxis) Alignment.BottomStart else Alignment.CenterStart) {
                    Column(Modifier.padding(top = fit.field.dp, bottom = fit.field.dp + axisGap)) {
                        // The in-field To-line names the draft's own pane; while
                        // the user views another pane, the "Draft for …" strip
                        // alone names a destination, so this line hides (lab.3 D2).
                        // Compact: the notice leads this line; the To-line takes
                        // what is left and ellipsizes first. The slot keeps its
                        // 16 sp line when empty or hidden, so the placeholder and
                        // the typed text share one baseline and nothing moves on
                        // the first keystroke or the last delete.
                        val to = !destinationMismatch && namesPane
                        // A held draft says it is locked where the To-line goes (R1).
                        val lockLine = locked && hasText
                        // Where no chip row shows, the files' state leads the line,
                        // also while the strip names another destination: it is
                        // what a Send held for attachments waits on.
                        val toFont = if (fit.compact) 12.sp else 11.sp
                        val toEnd = with(LocalDensity.current) { (if (expand) EXPAND_TARGET.dp else 0.dp).roundToPx() }
                        // What leads the line on it takes its own columns and a separator first.
                        val ahead = listOfNotNull(attachmentsLine, inlineNotice).sumOf { columns(it) + DESTINATION_SEPARATOR.length }
                        val toColumns = columnsIn(fieldPx - toEnd, toFont) - ahead
                        val label = if (to && !lockLine) toLabel(view, toPane, agentStatus, inFlight, toColumns, toHost) else null
                        val spoken = label?.let { destinationDescription(it) }
                        val line = listOfNotNull(
                            attachmentsLine,
                            when {
                                lockLine -> stringResource(R.string.composer_locked_line)
                                to -> label?.shown
                                else -> null
                            },
                        ).joinToString(" · ").ifEmpty { null }
                        val lineSpoken = spoken?.let { listOfNotNull(attachmentsLine, it).joinToString(" · ") }
                        // The two-row band reserves the To-line only where something fills it (a Terminal composer
                        // that names its pane, or files); Chat's field is then just the text, centred in its row.
                        if (!fit.twoRow || line != null || inlineNotice != null) Row(
                            Modifier
                                .then(if (lockLine && onUnlock != null) Modifier.heightIn(min = 48.dp) else Modifier.height(toLineDp))
                                .padding(end = if (expand) EXPAND_TARGET.dp else 0.dp)
                                .then(if (lockLine && onUnlock != null) Modifier.clickable(onClickLabel = stringResource(R.string.composer_unlock), onClick = onUnlock) else Modifier)
                                .testTag("composer:to_row"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            inlineNotice?.let {
                                Text(
                                    if (line != null) "$it · " else it,
                                    fontSize = 12.sp,
                                    lineHeight = fit.toLine.sp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("composer:notice"),
                                )
                            }
                            if (line != null) {
                                if (lockLine) LockGlyph()
                                Text(
                                    line,
                                    fontSize = toFont,
                                    lineHeight = fit.toLine.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .weight(1f, fill = inlineNotice == null)
                                        .then(if (lineSpoken != null) Modifier.semantics { contentDescription = lineSpoken } else Modifier),
                                )
                            }
                        }
                        Box(Modifier.padding(end = if (expand && !namesPane) EXPAND_TARGET.dp else 0.dp).heightIn(min = textRowDp).testTag("composer:text_row")) {
                            if (!hasText && transformation === VisualTransformation.None) {
                                // While the To-line names the pane, the placeholder doesn't
                                // repeat it; the field's spoken hint always does.
                                val rowBlank = !(to || lockLine) && inlineNotice == null
                                Text(
                                    when (fieldHint) {
                                        FieldHint.Offline -> stringResource(R.string.composer_hint_offline)
                                        FieldHint.WorkingQueue -> stringResource(R.string.composer_hint_working)
                                        FieldHint.WorkingSteer -> stringResource(R.string.composer_hint_steer)
                                        FieldHint.Message -> ghost ?: if (rowBlank) hint else stringResource(R.string.composer_message_empty)
                                    },
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            }
                            inner()
                        }
                    }
                    // The larger editor's 48 dp target lies over the field's top
                    // end, outside both rows' layout, so it sizes neither; its
                    // glyph sits in the To-line row, which leaves it room. The
                    // field is at least two lines tall whenever it shows.
                    if (expand) {
                        Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .size(EXPAND_TARGET.dp)
                                .clickable(role = Role.Button, onClick = onLargerEditor)
                                .testTag("composer:expand"),
                            contentAlignment = Alignment.TopEnd,
                        ) {
                            Icon(
                                Icons.Default.KeyboardArrowUp,
                                stringResource(R.string.composer_larger_editor),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = fit.field.dp).size(toLineDp),
                            )
                        }
                    }
                }
            },
        )
        }
        noticeActions.forEach { a ->
            TextButton(
                onClick = a.onClick,
                enabled = a.enabled,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .then(a.tag?.let { Modifier.testTag(it) } ?: Modifier),
            ) { Text(a.label, maxLines = 1) }
        }
        if (!hasToolbar) {
            voiceSlot(true)
            sendSlot(true)
        } else if (inline > 0f) {
            Row(Modifier.actionReveal(inline, collapsed)) {
                voiceSlot(collapsed)
                if (primary == PrimaryAction.Stop) Box(Modifier.size(48.dp))
            }
        }
    }
    Box(bandModifier, propagateMinConstraints = true) {
        Column {
            if (fit.twoRow) {
                noticeLine?.let { ComposerNoticeLine(it, accent) }
                attachments?.invoke(Modifier.padding(horizontal = 10.dp))
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = if (fit.twoRow) 10.dp * expansion else 0.dp).weight(1f, fill = false),
                verticalAlignment = if (fit.twoRow) Alignment.CenterVertically else Alignment.Bottom,
                content = fieldRow,
            )
            if (hasToolbar && (!collapsed || expansion > 0f)) {
                Row(
                    Modifier.fillMaxWidth().actionReveal(expansion, !collapsed, vertical = true)
                        .height(ComposerFit.ROW_TARGET.dp).padding(start = if (fit.twoRow) 0.dp else 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        if (fit.twoRow) plus(!collapsed)
                        tspBar?.invoke(this)
                    }
                    voiceSlot(!collapsed)
                    if (primary == PrimaryAction.Stop) {
                        Box(Modifier.size(48.dp))
                    } else {
                        Box(Modifier.graphicsLayer {
                            scaleX = expansion
                            scaleY = expansion
                        }) { sendSlot(!collapsed) }
                    }
                }
            }
        }
        // Both rows reserve space, but the same Stop stays outside their reveal layers.
        if (hasToolbar && primary == PrimaryAction.Stop) {
            Box(Modifier.matchParentSize(), contentAlignment = Alignment.BottomEnd) { sendSlot(true) }
        }
    }
}

/**
 * The To-line for [pane] fitted to [maxColumns] (U1-1): who among its
 * workspace's panes, its state and the workspace; null for a pane not in view.
 * While a delivery is [inFlight] the state says so: the agent's own status
 * beside it would read as nothing happening.
 */
@Composable
private fun toLabel(view: ShellView?, pane: String?, status: AgentStatus?, inFlight: Boolean, maxColumns: Int, host: String): DestinationLabel? {
    pane ?: return null
    val state = if (inFlight) stringResource(R.string.composer_sending) else status?.let { statusLabel(it) }
    return view?.destinationOf(pane, state, maxColumns.coerceAtLeast(1), host)
}

/** The To-line spoken uncut: pane, workspace and state, whatever the room cut from the line. */
@Composable
private fun destinationDescription(label: DestinationLabel): String = label.state?.let {
    stringResource(R.string.composer_destination_description, label.who, label.place, it)
} ?: stringResource(R.string.composer_destination_description_nostate, label.who, label.place)

/** How many digit-wide display columns fit [widthPx] at [fontSize]. */
@Composable
private fun columnsIn(widthPx: Int, fontSize: TextUnit): Int {
    val measurer = rememberTextMeasurer()
    val advance = remember(measurer, fontSize) { measurer.measure("0", TextStyle(fontSize = fontSize)).size.width }
    return if (advance <= 0 || widthPx <= 0) 1 else widthPx / advance
}

/** The 16 dp lock before a held draft's line (R1); the line itself says why. */
@Composable
private fun LockGlyph() {
    Icon(
        Icons.Default.Lock,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(end = 4.dp).size(16.dp),
    )
}

/** Material's disabled content alpha. */
private const val DISABLED_ALPHA = 0.38f

/**
 * The larger editor: an explicit full-height level over the session. Back or
 * ✕ returns with the draft intact; the field is the same state, never a copy.
 */
@Composable
internal fun LargerEditor(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    accent: Color,
    /** The draft's pane title, for the field's spoken hint. */
    title: String,
    view: ShellView?,
    toHost: String = "",
    toPane: String? = view?.focusedPane,
    sendHint: String? = null,
    agentStatus: AgentStatus?,
    readOnly: Boolean,
    sendEnabled: Boolean,
    face: SlotFace,
    insertEnabled: Boolean,
    onInsert: () -> Unit,
    onSend: () -> Unit,
    sends: Int,
    onFieldFocus: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    /** The draft is held (unsettled): read-only, and shown so (R1). */
    locked: Boolean,
    /** A delivery is on its way: the To-line says so instead of the agent's status (R9). */
    inFlight: Boolean,
    notice: Notice?,
    /** The draft's attachment chips, shown above the field in every fit. */
    chips: @Composable (Modifier) -> Unit,
    fieldCanFocus: Boolean,
    transformation: VisualTransformation = VisualTransformation.None,
    pasteImages: PasteImages? = null,
) {
    val lockedDescription = stringResource(R.string.composer_locked_description)
    val sendingDescription = stringResource(R.string.composer_sending_description)
    val hint = if (title.isEmpty()) stringResource(R.string.composer_message_empty) else stringResource(R.string.composer_message, title)
    BackHandler(onBack = onDismiss)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .testTag("composer:editor"),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime).only(WindowInsetsSides.Bottom)),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(48.dp)
                            .clickable(role = Role.Button, onClick = onDismiss)
                            .testTag("composer:editor_close"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.Close, stringResource(R.string.composer_close))
                    }
                    var titlePx by remember { mutableIntStateOf(0) }
                    Column(Modifier.weight(1f).padding(horizontal = 4.dp).onSizeChanged { titlePx = it.width }) {
                        Text(stringResource(R.string.composer_draft), style = MaterialTheme.typography.titleMedium)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (locked) LockGlyph()
                            val label = if (locked) null else toLabel(view, toPane, agentStatus, inFlight, columnsIn(titlePx, MaterialTheme.typography.labelSmall.fontSize), toHost)
                            val spoken = label?.let { destinationDescription(it) }
                            Text(
                                if (locked) stringResource(R.string.composer_locked_line) else label?.shown.orEmpty(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = if (spoken != null) Modifier.semantics { contentDescription = spoken } else Modifier,
                            )
                        }
                    }
                    SendButton(sendEnabled, accent, sendHint, face, sends, onSend)
                }
                chips(Modifier.padding(horizontal = 16.dp))
                ImageKeyboard(pasteImages) {
                BasicTextField(
                    value = value,
                    visualTransformation = transformation,
                    onValueChange = onValueChange,
                    readOnly = readOnly,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(accent),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        autoCorrectEnabled = true,
                        keyboardType = KeyboardType.Text,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .focusProperties { canFocus = fieldCanFocus }
                        .imagePasteMenu(pasteImages)
                        .onFieldFocus(onFieldFocus)
                        .fieldState(locked, inFlight, lockedDescription, sendingDescription, hint)
                        .testTag("composer:field"),
                )
                }
                // The same notice as the inline composer: a held draft says so
                // here too, with Check and Unlock (lab.8.1 R2). An action
                // closes the editor first, so what it opens is not behind it.
                notice?.let { n ->
                    fun closing(a: NoticeAction?) = a?.copy(onClick = { onDismiss(); a.onClick() })
                    NoticeRow(
                        n.copy(first = closing(n.first), second = closing(n.second)),
                        accent,
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("composer:editor_notice"),
                    )
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Disabled as the + menu draws it, and while held with its reason (R2).
                    Column(
                        Modifier
                            .clip(MaterialTheme.shapes.medium)
                            .clickable(enabled = insertEnabled, role = Role.Button, onClick = onInsert)
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                            .testTag("composer:insert"),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            stringResource(R.string.composer_insert_no_enter),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (insertEnabled) chatColors(accent).accentText else MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA),
                        )
                        if (locked) {
                            Text(
                                stringResource(R.string.composer_locked_reason),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Box(Modifier.weight(1f))
                    // The only counter anywhere in the composer.
                    val lines = value.text.count { it == '\n' } + 1
                    Text(
                        "$lines · ${value.text.length}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** The 40 dp slot face inside a 48 dp target. */
@Composable
private fun SendButton(enabled: Boolean, accent: Color, hint: String?, face: SlotFace, sends: Int, onSend: () -> Unit) {
    val press = remember { MutableInteractionSource() }
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .clickable(enabled = enabled, onClickLabel = hint, role = Role.Button, interactionSource = press, indication = LocalIndication.current, onClick = onSend)
            .testTag("composer:send"),
        contentAlignment = Alignment.Center,
    ) {
        SendFace(enabled, accent, face, sends, press)
    }
}

/**
 * Stop the running turn: a round tonal slot where Send sits (surfaceContainerHighest, a square in onSurface),
 * quiet next to the filled primary action and never the accent's Send. It squashes under the finger; while
 * the call is out past [STOP_DWELL_MS] the square shrinks and a ring turns around it ([stopping]); a stop
 * that took closes the ring ([closing]); each of [shakes] shakes the square: the stop did not take.
 */
@Composable
private fun StopButton(stopping: Boolean, closing: Boolean, shakes: Int, active: Boolean, enabled: Boolean, onStop: () -> Unit) {
    val allowed = motionAllowed()
    val press = remember { MutableInteractionSource() }
    // A fast Stop never flashes a ring: it shows only once the call has been out a moment, and closes only if shown.
    var dwelt by remember { mutableStateOf(false) }
    LaunchedEffect(stopping, closing) {
        if (stopping) {
            delay(STOP_DWELL_MS)
            dwelt = true
        } else if (!closing) {
            dwelt = false
        }
    }
    val square by animateDpAsState(if (dwelt) 9.dp else 13.dp, motionSpec(allowed, glide()), label = "stopSquare")
    val sweep = remember { Animatable(STOP_ARC) }
    LaunchedEffect(closing) {
        if (closing && allowed) sweep.animateTo(360f, tween(STOP_CLOSE_MS.toInt())) else sweep.snapTo(if (closing) 360f else STOP_ARC)
    }
    val turn = if (dwelt && !closing && allowed) {
        rememberInfiniteTransition(label = "stopRing").animateFloat(0f, 360f, infiniteRepeatable(tween(1000, easing = LinearEasing)), label = "stopTurn")
    } else null
    val shake = remember { Animatable(0f) }
    LaunchedEffect(shakes) {
        if (shakes == 0 || !allowed) return@LaunchedEffect
        shake.animateTo(0f, keyframes {
            durationMillis = STOP_SHAKE_MS.toInt()
            0f at 0
            4f at 60
            -4f at 120
            2f at 180
        })
    }
    val ring = MaterialTheme.colorScheme.onSurface
    val stopLabel = stringResource(R.string.chat_stop_run)
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .clickable(enabled = enabled, onClickLabel = stringResource(R.string.chat_stop_run), role = Role.Button, interactionSource = press, indication = LocalIndication.current, onClick = onStop)
            .semantics { contentDescription = stopLabel }
            .then(if (active) Modifier.testTag("composer:stop") else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(40.dp)
                .pressScale(press, Press.Button)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape)
                .drawBehind {
                    if (!dwelt) return@drawBehind
                    val stroke = 2.dp.toPx()
                    val inset = 2.dp.toPx() + stroke / 2
                    drawArc(
                        ring,
                        startAngle = -90f + (turn?.value ?: 0f),
                        sweepAngle = sweep.value,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = Size(size.width - 2 * inset, size.height - 2 * inset),
                        style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .graphicsLayer { translationX = shake.value.dp.toPx() }
                    .size(square)
                    .background(MaterialTheme.colorScheme.onSurface, RoundedCornerShape(3.dp)),
            )
        }
    }
}

/** How long a Stop call is out before its ring shows. */
private const val STOP_DWELL_MS = 120L

/** The ring closing into a full circle once a stop took. */
private const val STOP_CLOSE_MS = 250L

/** The square's shake when a stop did not take. */
private const val STOP_SHAKE_MS = 240L

/** The turning arc's sweep while a stop is out, in degrees. */
private const val STOP_ARC = 90f

/**
 * The band's one muted notice line (the two-row fit): the sentence, three lines at most, with the notice's
 * first action beside it; a safety notice ([NoticeLine.warning]) keeps its warning ink. 48 dp tall, the
 * budget [ComposerFit.heightDp] holds for it, whatever it says.
 */
@Composable
private fun ComposerNoticeLine(line: NoticeLine, accent: Color) {
    val colors = chatColors(accent)
    Row(
        Modifier.fillMaxWidth().heightIn(min = ComposerFit.ROW_TARGET.dp).padding(start = 12.dp).testTag("composer:notice"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            line.text,
            style = MaterialTheme.typography.bodySmall,
            color = if (line.warning) colors.blocked else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        line.action?.let { a ->
            TextButton(
                onClick = a.onClick,
                enabled = a.enabled,
                colors = ButtonDefaults.textButtonColors(contentColor = colors.accentText),
                modifier = Modifier
                    .then(a.tag?.let { Modifier.testTag(it) } ?: Modifier)
                    .then(a.description?.let { d -> Modifier.semantics { contentDescription = d } } ?: Modifier),
            ) { Text(a.label, style = ChatType.button, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/**
 * The slot's face: the round Send arrow; the solid word Queue while a send
 * waits for the running turn (§1 S); or the tonal, outlined Steer pill, its
 * glyph and word, while a steer goes into it. The verb is seen before the
 * tap. Its colour glides between on and off and between faces, it pops as
 * it turns on, never on a face change alone, and its mark flicks away once
 * per delivery [sends] counts. The pop and flick only draw: the 48 dp target
 * around it and the delivery itself never wait for them.
 */
@Composable
private fun SendFace(enabled: Boolean, accent: Color, face: SlotFace, sends: Int, press: InteractionSource) {
    val allowed = motionAllowed()
    val onSurface = MaterialTheme.colorScheme.onSurface
    val fillTarget = if (enabled) accent else onSurface.copy(alpha = 0.12f)
    val inkTarget = if (enabled) io.github.erikfrish.herdline.ui.theme.onColor(accent) else onSurface.copy(alpha = DISABLED_ALPHA)
    val fill by animateColorAsState(fillTarget, motionSpec(allowed, glide()), label = "sendFill")
    val ink by animateColorAsState(inkTarget, motionSpec(allowed, glide()), label = "sendInk")
    val pop = remember { Animatable(1f) }
    // Read only by the effects, so a change never recomposes the face.
    val shown = remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(enabled) {
        val fire = popsOnEnable(shown.value, enabled)
        shown.value = enabled
        if (fire && allowed) pop.animateTo(1f, jelly(), initialVelocity = 5.1f) else pop.snapTo(1f)
    }
    val shift = remember { Animatable(0f) }
    val fade = remember { Animatable(1f) }
    val counted = remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(sends) {
        val fire = flicksOnSend(counted.value, sends)
        counted.value = sends
        if (!fire || !allowed) {
            shift.snapTo(0f)
            fade.snapTo(1f)
            return@LaunchedEffect
        }
        coroutineScope {
            launch { shift.animateTo(1f, tween(80, easing = FastOutLinearInEasing)) }
            fade.animateTo(0f, tween(80, easing = FastOutLinearInEasing))
        }
        shift.snapTo(0f)
        fade.animateTo(1f, tween(120))
    }
    val popped = Modifier.pressScale(press, Press.Button).graphicsLayer {
        scaleX = pop.value
        scaleY = pop.value
    }
    val flicked = Modifier.graphicsLayer {
        val away = shift.value * 10.dp.toPx()
        translationX = away
        translationY = -away
        alpha = fade.value
    }
    when (face) {
        // Steer is the filled primary like Send, with its own mark; its accessible label says what it does.
        SlotFace.Steer -> Box(popped.size(40.dp).background(fill, CircleShape).testTag("composer:steer"), contentAlignment = Alignment.Center) {
            Icon(SteerGlyph, stringResource(R.string.composer_steer), tint = ink, modifier = Modifier.size(20.dp).then(flicked))
        }
        SlotFace.Queue -> Box(
            popped
                .height(40.dp)
                .background(fill, CircleShape)
                .padding(horizontal = 14.dp)
                .testTag("composer:queue"),
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(R.string.composer_queue), color = ink, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
        SlotFace.Send -> Box(popped.size(40.dp).background(fill, CircleShape), contentAlignment = Alignment.Center) {
            Icon(
                Icons.Default.Send,
                stringResource(R.string.composer_send),
                tint = ink,
                modifier = Modifier.size(20.dp).then(flicked),
            )
        }
    }
}

/**
 * Steer's mark: a course that runs straight, then bends 45° up and right;
 * not a plane, an arrow forward, or a clock. Mirrored right to left. Drawn
 * here, since the app keeps only the core icons dependency.
 */
private val SteerGlyph: ImageVector by lazy {
    ImageVector.Builder(name = "Steer", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f, autoMirror = true)
        .addPath(
            pathData = addPathNodes("M7,21V13L16,4M10,4H16V10"),
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        .build()
}

/** The target's pane height in rows, when this client's frame shows it. */
internal fun paneRows(frame: RenderFrame?, pane: String): Int? =
    frame?.panes?.firstOrNull { it.id == pane }?.rect?.height

/** "Pane is N rows on Herdr: Send needs 12", or the version without N. */
@Composable
internal fun shortPaneText(frame: RenderFrame?, pane: String): String =
    paneRows(frame, pane)?.let { stringResource(R.string.composer_pane_rows, it) }
        ?: stringResource(R.string.composer_pane_rows_unknown)

/**
 * QF-6c, QF9-N: the focused pane has no row of its own ([paneHasNoRoom]),
 * so the terminal draws only Herdr's border. An overlay at the terminal's
 * top: it changes no height and resizes nothing. Its words stay the same
 * while it shows, so its polite live region speaks once per appearance. Zoom
 * (shared) and Hide keyboard are the user's taps only, offered as
 * [shortPaneOffers] says; the notice takes no focus, and taps on its own
 * bounds stop there, never reaching the terminal under it.
 */
@Composable
internal fun PaneNoRoomNotice(offers: List<ShortPaneOffer>, accent: Color, onZoom: () -> Unit, onHideKeyboard: () -> Unit, modifier: Modifier = Modifier) {
    val reason = stringResource(R.string.terminal_pane_no_room)
    val actions = offers.mapNotNull { offer ->
        when (offer) {
            ShortPaneOffer.Zoom -> NoticeAction(stringResource(R.string.zoom_shared), tag = "terminal:no_room:zoom", onClick = onZoom)
            ShortPaneOffer.HideKeyboard -> NoticeAction(stringResource(R.string.composer_hide_keyboard), tag = "terminal:no_room:hide_keyboard", onClick = onHideKeyboard)
            ShortPaneOffer.Portrait -> null
        }
    }
    NoticeRow(
        Notice(
            if (ShortPaneOffer.Portrait in offers) stringResource(R.string.terminal_pane_no_room_portrait, reason) else reason,
            actions.getOrNull(0),
            actions.getOrNull(1),
        ),
        accent,
        modifier
            .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false).consume() } }
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("terminal:no_room"),
    )
}

/** The refusal code's words, as the native core's own mapping. */
@Composable
internal fun reasonText(reason: String): String = stringResource(reasonRes(reason))

/**
 * The string for a refusal [reason] code. A code this build doesn't know
 * says only that nothing was sent, never a cause it can't vouch for: an
 * unknown `editor_*` code reads as the unreadable box, any other as the
 * neutral refusal, and only `not_connected` says the link is down (UR4).
 */
@StringRes
internal fun reasonRes(reason: String): Int =
    when (reason) {
        "not_connected" -> R.string.reason_not_connected
        "boot_changed" -> R.string.reason_boot_changed
        "pane_missing" -> R.string.reason_pane_missing
        "agent_changed" -> R.string.reason_agent_changed
        "popup_open" -> R.string.reason_popup_open
        "agent_blocked" -> R.string.reason_agent_blocked
        "agent_working" -> R.string.reason_agent_working
        "unsupported_program" -> R.string.reason_unsupported_program
        "not_visible" -> R.string.reason_not_visible
        "scrolled" -> R.string.reason_scrolled
        "remote_draft" -> R.string.reason_remote_draft
        "editor_list_below" -> R.string.reason_editor_list_below
        "editor_dialog_open" -> R.string.reason_editor_dialog_open
        "editor_covered" -> R.string.reason_editor_covered
        "editor_top_missing" -> R.string.reason_editor_top_missing
        "editor_resizing" -> R.string.reason_editor_resizing
        "pane_sized_elsewhere" -> R.string.reason_pane_sized_elsewhere
        "editor_none" -> R.string.reason_editor_none
        "editor_unrecognized" -> R.string.reason_editor_unrecognized
        "editor_caret_unseen" -> R.string.reason_editor_caret_unseen
        "editor_hidden" -> R.string.reason_editor_hidden
        "target_not_visible" -> R.string.reason_target_not_visible
        "resizing" -> R.string.reason_resizing
        "empty_text" -> R.string.reason_empty_text
        "too_large" -> R.string.reason_too_large
        "no_receipt" -> R.string.reason_no_receipt
        "unsettled", MOVE_UNSETTLED -> R.string.reason_unsettled
        MOVE_TARGET_HELD -> R.string.reason_move_target_held
        PICKS_WHILE_BUSY -> R.string.reason_picks_while_busy
        PICKS_OVER_LIMIT -> R.string.reason_picks_over_limit
        "agent_restarted" -> R.string.reason_agent_restarted
        "instance_unknown" -> R.string.reason_instance_unknown
        "agent_idle" -> R.string.agent_idle
        "steer_expired" -> R.string.steer_expired
        "needs_server" -> R.string.reason_needs_server
        "server_discovery" -> R.string.reason_server_discovery
        "steer_not_shown" -> R.string.steer_not_shown
        WRITE_AHEAD_FAILED -> R.string.reason_write_ahead_failed
        "attachment_target" -> R.string.reason_attachment_target
        "attachment_needs_agent" -> R.string.reason_attachment_needs_agent
        "attachment_steer" -> R.string.reason_attachment_steer
        "attachment_missing" -> R.string.reason_attachment_missing
        "attachment_too_many" -> R.string.reason_attachment_too_many
        "attachment_too_large" -> R.string.reason_attachment_too_large
        "attachment_unsupported" -> R.string.reason_attachment_unsupported
        "core_image_needs_ingress" -> R.string.reason_core_image_needs_ingress
        "unconfirmed" -> R.string.composer_uncertain
        // Chat's OMP endpoint (ChatIngress.kt, host/omp/herdline-ingress.ts).
        "instance_changed" -> R.string.reason_agent_restarted
        "dialog_open" -> R.string.reason_dialog_open
        "collab" -> R.string.reason_collab
        "collab_state_unknown" -> R.string.reason_collab_state_unknown
        // A slash command from Chat (ingress-control.ts `run_command`).
        "terminal_only" -> R.string.reason_terminal_only
        "composer_busy" -> R.string.reason_composer_busy
        "not_submitted" -> R.string.reason_not_submitted
        "unknown_command" -> R.string.reason_unknown_command
        "bad_args" -> R.string.reason_bad_args
        "command_attachments" -> R.string.reason_command_attachments
        "command_uncertain" -> R.string.reason_command_uncertain
        "unsupported_type" -> R.string.reason_unsupported_type
        "empty" -> R.string.reason_empty
        "dropped" -> R.string.reason_dropped
        "host_rejected" -> R.string.reason_host_rejected
        REASON_UNSUPPORTED -> R.string.reason_endpoint_unsupported
        REASON_UNUSABLE -> R.string.reason_endpoint_unusable
        else -> if (reason.startsWith("editor_")) R.string.reason_editor_unrecognized else R.string.reason_unknown
    }

/** Reports the field's keyboard focus so the terminal can keep its grid. */
private fun Modifier.onFieldFocus(report: (Boolean) -> Unit): Modifier =
    this.onFocusChanged { report(it.isFocused) }

/**
 * The field's spoken state: sending while in flight, locked once held
 * unconfirmed, otherwise the [hint] naming the pane it writes to.
 */
private fun Modifier.fieldState(locked: Boolean, inFlight: Boolean, lockedDescription: String, sendingDescription: String, hint: String): Modifier =
    semantics {
        contentDescription = when {
            inFlight -> sendingDescription
            locked -> lockedDescription
            else -> hint
        }
    }

/** The larger-editor arrow's touch target, in dp. */
private const val EXPAND_TARGET = 48
