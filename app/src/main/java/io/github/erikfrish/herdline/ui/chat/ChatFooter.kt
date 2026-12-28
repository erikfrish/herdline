package io.github.erikfrish.herdline.ui.chat

import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import io.github.erikfrish.herdline.ui.components.enter
import io.github.erikfrish.herdline.ui.components.exit
import io.github.erikfrish.herdline.ui.components.Press
import io.github.erikfrish.herdline.ui.components.pressScale
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.github.erikfrish.herdline.ui.theme.color
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.core.claudeChatIntegration
import io.github.erikfrish.herdline.core.geminiChatIntegration
import kotlinx.coroutines.launch
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.OmpContext
import io.github.erikfrish.herdline.core.OmpModels
import io.github.erikfrish.herdline.core.TranscriptEntry
import io.github.erikfrish.herdline.core.TranscriptKind
import io.github.erikfrish.herdline.core.TranscriptUsage
import io.github.erikfrish.herdline.ui.chat.tsp.OmpFileOver
import io.github.erikfrish.herdline.ui.chat.tsp.OmpModelMentionOver
import io.github.erikfrish.herdline.ui.chat.tsp.OmpSkillMentionOver
import io.github.erikfrish.herdline.ui.chat.tsp.OmpSlashOver
import io.github.erikfrish.herdline.ui.chat.tsp.TspCompletionOver
import io.github.erikfrish.herdline.ui.chat.tsp.TspDockOver
import io.github.erikfrish.herdline.ui.chat.tsp.rememberTspColors
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.components.BEAT_MS
import io.github.erikfrish.herdline.ui.components.beatOffset
import io.github.erikfrish.herdline.ui.components.InfoSheet
import io.github.erikfrish.herdline.ui.session.AgentControls
import io.github.erikfrish.herdline.ui.session.rememberPaneAgentSession
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import kotlinx.coroutines.delay

/** Recorded metadata of the latest assistant message, never a guessed live model or session total. */
internal data class ChatFooterData(val model: String?, val provider: String?, val usage: TranscriptUsage?)

/**
 * A running turn as the line over the editor shows it. [onStop] is Chat's
 * existing checked Stop route, offered by the composer's own button;
 * [activity] what the agent says it is doing, [since] when the turn began
 * (epoch ms), both null when the history doesn't say.
 */
internal data class WorkingFooterState(
    val onStop: (() -> Unit)?, val stopping: Boolean,
    val problem: String?, val reason: String?,
    val activity: String? = null, val since: Long? = null,
    /** The agent waits on the user's answer: the glyph stops and turns into the Blocked mark. */
    val waiting: Boolean = false,
    /** When the reply landed (epoch ms): the line says Done with a check, its clock frozen there, until it folds away. */
    val ended: Long? = null,
)

internal fun chatFooterData(entries: List<TranscriptEntry>): ChatFooterData {
    val latest = currentBranch(entries).lastOrNull { it.kind == TranscriptKind.Message && it.role == "assistant" }
    return ChatFooterData(latest?.model, latest?.provider, latest?.usage)
}

internal fun replyCost(cost: Double?, locale: Locale = Locale.getDefault()): String? {
    if (cost == null || !cost.isFinite() || cost < 0) return null
    return NumberFormat.getCurrencyInstance(locale).apply {
        currency = Currency.getInstance("USD")
        minimumFractionDigits = if (cost > 0 && cost < 0.01) 4 else 2
        maximumFractionDigits = minimumFractionDigits
    }.format(cost)
}

/** A turn's running time: 0:07, 12:40, 1:02:05. */
internal fun turnClock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val (h, m, sec) = Triple(s / 3600, s / 60 % 60, s % 60)
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** The folder a path ends in, as a status line names it: `~` for home, else its last segment whole. */
internal fun folderOf(cwd: String, home: String? = null): String {
    val path = cwd.trimEnd('/')
    if (path.isEmpty()) return "/"
    if (home != null && path == home.trimEnd('/')) return "~"
    return path.substringAfterLast('/')
}

/** A token count as a glance reads it: 950, 12.4K, 1.2M, in the user's locale. */
internal fun shortCount(count: Long, locale: Locale = Locale.getDefault()): String =
    android.icu.text.CompactDecimalFormat.getInstance(locale, android.icu.text.CompactDecimalFormat.CompactStyle.SHORT).format(count)

/** What the usage sheet tells: the model, the context's fill and the session's cost, each only where known. */
internal data class UsageFacts(
    val model: String?, val provider: String?,
    val tokens: Long?, val window: Long?, val percent: Double?,
    val sessionCost: String?, val last: TranscriptUsage?,
)

/** The usage sheet's facts from OMP's control line (when there is one) and the loaded transcript. */
internal fun usageFacts(models: OmpModels?, context: OmpContext?, entries: List<TranscriptEntry>?): UsageFacts {
    val recorded = entries?.let(::chatFooterData)
    val current = models?.current
    val window = context?.contextWindow ?: current?.contextWindow
    val percent = context?.percent ?: if (context?.tokens != null && window != null && window > 0) context.tokens * 100.0 / window else null
    return UsageFacts(
        model = current?.id?.takeIf { it.isNotBlank() } ?: recorded?.model?.takeIf { it.isNotBlank() },
        provider = current?.provider?.takeIf { it.isNotBlank() } ?: recorded?.provider?.takeIf { it.isNotBlank() },
        tokens = context?.tokens, window = window, percent = percent,
        sessionCost = entries?.let { sessionCost(it) }?.takeIf { it > 0 }?.let { replyCost(it) },
        // A provider that reports no usage writes zeros: no counts are known, so none are said.
        last = recorded?.usage?.takeIf { it.input > 0 || it.output > 0 || it.totalTokens > 0 },
    )
}

/** The cost the bar shows: the session's, from the recorded replies. */
internal fun sessionCostText(entries: List<TranscriptEntry>?): String? =
    entries?.let { sessionCost(it) }?.takeIf { it > 0 }?.let { replyCost(it) }

/** A tap on the meter or the cost opens this: context, model and last reply as three cards, no host round trip. */
@Composable
internal fun UsageSheet(facts: UsageFacts, onDismiss: () -> Unit) {
    InfoSheet(stringResource(R.string.chat_usage_title), onDismiss, Modifier.testTag("chat:usage")) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (facts.tokens != null || facts.window != null) UsageContextCard(facts)
            if (facts.provider != null || facts.model != null) UsageModelCard(facts.provider, facts.model)
            if (facts.last != null || facts.sessionCost != null) UsageMetricsCard(facts.last, facts.sessionCost)
        }
    }
}

@Composable
private fun UsageCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(16.dp).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

@Composable
private fun UsageContextCard(facts: UsageFacts) {
    val percent = facts.percent
    val colors = chatColors(MaterialTheme.colorScheme.primary)
    val fill = when {
        percent == null -> colors.accent
        percent >= io.github.erikfrish.herdline.ui.chat.tsp.CONTEXT_FULL * 100 -> colors.err
        percent >= io.github.erikfrish.herdline.ui.chat.tsp.CONTEXT_WARN * 100 -> colors.blocked
        else -> colors.accent
    }
    val subtitle = when {
        facts.tokens != null && facts.window != null -> stringResource(R.string.chat_usage_tokens_of, shortCount(facts.tokens), shortCount(facts.window))
        facts.tokens != null -> stringResource(R.string.chat_usage_tokens, shortCount(facts.tokens))
        else -> stringResource(R.string.chat_usage_window_size, shortCount(facts.window ?: 0))
    }
    UsageCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.chat_usage_context_label), style = MaterialTheme.typography.titleSmall)
                Text(subtitle, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (percent != null) {
                Text("${Math.round(percent)}%", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"))
            }
        }
        if (percent != null) {
            val progress = (percent / 100).toFloat().coerceIn(0f, 1f)
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).clearAndSetSemantics {},
                color = fill,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
        }
    }
}

@Composable
private fun UsageModelCard(provider: String?, model: String?) {
    UsageCard {
        provider?.let {
            UsageRow(stringResource(R.string.chat_usage_provider)) {
                Text(
                    it,
                    Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                )
            }
        }
        if (provider != null && model != null) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        model?.let {
            UsageRow(stringResource(R.string.chat_usage_model)) {
                Text(it, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), textAlign = TextAlign.End)
            }
        }
    }
}

@Composable
private fun UsageRow(label: String, value: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { value() }
    }
}

@Composable
private fun UsageMetricsCard(last: TranscriptUsage?, cost: String?) {
    val cells = buildList {
        if (last != null) {
            add(stringResource(R.string.chat_usage_input) to last.input.toString())
            add(stringResource(R.string.chat_usage_output) to last.output.toString())
            add(stringResource(R.string.chat_usage_total) to last.totalTokens.toString())
        }
        cost?.let { add(stringResource(R.string.chat_usage_cost) to it) }
    }
    UsageCard {
        if (last != null) Text(stringResource(R.string.chat_usage_last_reply), style = MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            cells.forEach { (label, value) ->
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(value, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"))
                }
            }
        }
    }
}

/**
 * A row of dots with a swell running left to right while the agent works, on the shared beat
 * ([beatOffset]): every loop on screen shows the same phase. Drawn only, no recomposition. With
 * motion off they stand still at full strength, and the words beside them say the same.
 */
@Composable
internal fun WorkingDots(colors: ChatColors, modifier: Modifier = Modifier) {
    // The transition exists only while it may move: a running one asks for a frame every vsync, read or not.
    val start = remember { beatOffset(BEAT_MS) }
    val beat = if (!motionAllowed()) null else rememberInfiniteTransition(label = "workingDots").animateFloat(
        0f, 1f, infiniteRepeatable(tween(BEAT_MS, easing = LinearEasing), initialStartOffset = start), label = "swell",
    )
    val color = colors.working
    Canvas(modifier.size(width = 24.dp, height = 12.dp).testTag("chat:working_dots")) {
        val pitch = size.width / WORKING_DOTS
        repeat(WORKING_DOTS) { i ->
            val swell = beat?.let { dotSwell(it.value, i) } ?: 1f
            drawCircle(color, radius = (1f + swell).dp.toPx(), center = Offset(pitch * (i + 0.5f), center.y), alpha = 0.3f + 0.7f * swell)
        }
    }
}

private const val WORKING_DOTS = 5

/** How far dot [i] is up, 0..1, at [phase] of the beat: one crest crosses the row per beat, and the loop has no seam. */
private fun dotSwell(phase: Float, i: Int): Float {
    val up = (1f + kotlin.math.cos(2f * Math.PI.toFloat() * (phase - i.toFloat() / WORKING_DOTS))) / 2f
    return up * up
}

/**
 * Chat's one line while the link is down (B4): what the agent does now is not known, so no dots and no
 * Stop, only that Chat is reconnecting, for how long, and when a run was on screen ([running]) that the
 * agent keeps running on the host. It is no warning: the composer keeps the draft, and the line goes the
 * moment the link is back.
 */
/**
 * [ReconnectingStrip] while [since] is set; when the link returns it stays one line more, "✓ Online · Ns" in the
 * done tint for [ONLINE_HOLD_MS], then folds away, so the recovery is seen without a height jump.
 */
@Composable
internal fun ReconnectingStripHost(since: Long?, running: Boolean, colors: ChatColors, modifier: Modifier = Modifier) {
    var last by remember { mutableStateOf(since) }
    var online by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(since) {
        val before = last
        if (since != null) {
            last = since
            online = null
        } else if (before != null) {
            online = ((System.currentTimeMillis() - before) / 1000).coerceAtLeast(0)
            delay(ONLINE_HOLD_MS)
            online = null
            last = null
        }
    }
    val live = since ?: last
    androidx.compose.animation.AnimatedVisibility(
        visible = live != null && (since != null || online != null),
        enter = androidx.compose.animation.EnterTransition.None,
        exit = if (motionAllowed()) fadeOut(tween(220)) + androidx.compose.animation.shrinkVertically(tween(220)) else androidx.compose.animation.ExitTransition.None,
    ) {
        ReconnectingStrip(live ?: 0L, running, colors, modifier, online)
    }
}

private const val ONLINE_HOLD_MS = 1200L

@Composable
internal fun ReconnectingStrip(since: Long, running: Boolean, colors: ChatColors, modifier: Modifier = Modifier, onlineSeconds: Long? = null) {
    val now by produceState(System.currentTimeMillis(), since) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1000)
        }
    }
    Row(
        modifier.fillMaxWidth().heightIn(min = 36.dp).padding(horizontal = 16.dp).testTag("chat:reconnecting"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onlineSeconds != null) {
            Text(stringResource(R.string.chat_online_again, "${onlineSeconds}s"), style = ChatType.meta.copy(color = io.github.erikfrish.herdline.core.AgentStatus.Done.color()), maxLines = 1, modifier = Modifier.weight(1f).testTag("chat:online"))
        } else {
            Text(stringResource(if (running) R.string.chat_reconnecting else R.string.outage_reconnecting), style = ChatType.meta.copy(color = colors.muted), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(turnClock(now - since), style = ChatType.meta.copy(color = colors.dim, fontFeatureSettings = "tnum"), maxLines = 1)
        }
    }
}

/**
 * The one line over the editor while a turn runs: breathing dots, what the
 * agent does now (a new step slides in over the old one), and the turn's
 * clock. Stop is the composer's button while the field is empty; with text
 * typed that button steers, so [draftTyped] moves Stop onto this line. Never both.
 */
@Composable
internal fun WorkingStrip(working: WorkingFooterState, cached: Boolean, colors: ChatColors, draftTyped: Boolean) {
    val motion = motionAllowed()
    val ended = working.ended
    val now by produceState(ended ?: System.currentTimeMillis(), working.since, ended) {
        while (working.since != null && ended == null) {
            value = System.currentTimeMillis()
            delay(1000)
        }
    }
    val activity = working.activity?.takeIf { it.isNotBlank() } ?: stringResource(R.string.chat_working)
    // E1: each step holds the line for STEP_DWELL_MS; a newer one replaces the one waiting, so a burst reads as steps.
    // Waiting on the user flips the glyph at once, so the words flip with it: a change of waiting skips the dwell.
    var step by remember { mutableStateOf(activity) }
    var stepWaiting by remember { mutableStateOf(working.waiting) }
    var stepAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(activity, working.waiting) {
        if (activity == step && stepWaiting == working.waiting) return@LaunchedEffect
        if (stepWaiting == working.waiting) delay(dwellLeft(stepAt, android.os.SystemClock.uptimeMillis()))
        step = activity
        stepWaiting = working.waiting
        stepAt = android.os.SystemClock.uptimeMillis()
    }
    val what = if (ended != null) stringResource(R.string.status_done) else shownStep(activity, step, stepWaiting, working.waiting)
    val face = when {
        ended != null -> WorkFace.Done
        working.waiting -> WorkFace.Waiting
        else -> WorkFace.Working
    }
    // Only the agent's own activity shimmers: not a wait on the user, a Stop on its way, or Done.
    val sweeping = face == WorkFace.Working && !working.stopping && working.problem == null
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("chat:working")) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 36.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WorkGlyphSlot(face, colors)
            AnimatedContent(
                targetState = what,
                transitionSpec = {
                    if (motion) {
                        (slideInVertically(enter()) { it / 2 } + fadeIn(enter())) togetherWith
                            (slideOutVertically(exit()) { -it / 2 } + fadeOut(exit()))
                    } else {
                        fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                    }
                },
                modifier = Modifier.weight(1f),
                label = "workingWhat",
            ) { shown ->
                Text(shown, style = ChatType.meta.copy(color = colors.muted), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.shimmer(sweeping && shown == what, colors.text).testTag("chat:working_what"))
            }
            if (cached) Text(stringResource(R.string.chat_footer_cached), style = ChatType.meta.copy(color = colors.blocked), maxLines = 1)
            working.since?.let { since ->
                Text(turnClock(now - since), style = ChatType.meta.copy(color = colors.dim, fontFeatureSettings = "tnum"), maxLines = 1, modifier = Modifier.testTag("chat:working_clock"))
            }
            // Only while the composer's button is Steer: an empty composer already offers Stop.
            working.onStop?.takeIf { draftTyped && !working.stopping && ended == null }?.let { stop ->
                val label = stringResource(R.string.chat_stop_run)
                val press = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                Box(
                    Modifier.heightIn(min = 48.dp).clip(CircleShape)
                        .clickable(interactionSource = press, indication = androidx.compose.material3.ripple(), onClickLabel = label, role = androidx.compose.ui.semantics.Role.Button, onClick = stop)
                        .testTag("chat:stop_pill"),
                    contentAlignment = Alignment.Center,
                ) {
                    // The pill's face squashes under the finger, as the composer's Stop does (A2).
                    Row(
                        Modifier.heightIn(min = 32.dp).pressScale(press, Press.Button).background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape).padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(10.dp).background(MaterialTheme.colorScheme.onSurface, androidx.compose.foundation.shape.RoundedCornerShape(2.dp)))
                        Text(stringResource(R.string.chat_stop), style = ChatType.button.copy(color = MaterialTheme.colorScheme.onSurface), maxLines = 1)
                    }
                }
            }
        }
        val note = when {
            working.problem == "unconfirmed" -> stringResource(R.string.chat_stop_failed)
            working.problem == "none_running" -> stringResource(R.string.chat_stop_none_running)
            working.problem != null -> stringResource(stopRefusalRes(working.problem))
            working.stopping -> stringResource(R.string.chat_stopping)
            working.onStop == null -> working.reason
            else -> null
        }
        if (note != null) Text(note, style = ChatType.meta.copy(color = colors.muted),
            modifier = Modifier.padding(bottom = 4.dp).testTag(if (working.stopping && working.problem == null) "chat:stopping" else "chat:stop:problem"))
    }
}

/** The words the working line shows: the held [step], unless it was held under another waiting state than the glyph's, then the live [activity]. */
internal fun shownStep(activity: String, step: String, stepWaiting: Boolean, waiting: Boolean): String = if (stepWaiting != waiting) activity else step

/** The least time one step of the agent's activity holds the working line (E1). */
internal const val STEP_DWELL_MS = 400L

/** How long a new step waits before it may replace the one shown since [shownAt]: what is left of its [STEP_DWELL_MS]. */
internal fun dwellLeft(shownAt: Long, now: Long): Long = (shownAt + STEP_DWELL_MS - now).coerceAtLeast(0L)

/**
 * The lines over the editor: completion, the running turn while one runs, and the
 * context meter. Reuses Chat's pane memory; performs no read or input.
 */
@Composable
internal fun ChatSessionFooter(connection: Connection, pane: String, memory: ChatMemory, colors: ChatColors) {
    val kept = memory.of(pane)
    // An omp-native pane draws its own status (model, context, cost) in the composer: the line here gives way to it.
    val agent = rememberPaneAgentSession(connection, pane)
    val tsp = agent.tsp
    val tspView = agent.tspView
    val history = kept.history
    // An ordinary OMP with a control line draws its model and context in the composer too.
    val control = agent.control
    val controlOn = agent.controls is AgentControls.Control
    // The model bar and the meter also come from an OpenCode or Kilo server.
    val barControl = agent.barControl
    // A Codex started by hand, not on the shared app-server: one quiet line, never a prompt.
    val notAttached by agent.server.notAttached.collectAsState()
    // Claude Code: its permission prompts from the phone (hook), and the meter from its transcript's last turn.
    val claude = history?.identity?.agent == "claude"
    // A Gemini pane has no history until Herdline's launcher binds it: the hint below is for exactly that pane.
    val shellView by connection.view.collectAsState()
    val gemini = history?.identity?.agent == "gemini" || shellView?.agentIn(pane)?.agent.equals("gemini", ignoreCase = true)
    if (history == null && !tspView.available && barControl == null && !gemini) return
    val state by connection.state.collectAsState()
    val cached = state !is Connection.State.Connected || kept.read.problem != null || kept.cachedLate
    val motion = motionAllowed()
    val tspColors = rememberTspColors(colors.accent)
    Column(Modifier.fillMaxWidth()) {
        if (claude) ClaudeHookHint(connection, colors)
        if (gemini) GeminiLauncherHint(connection, colors)
        if (history?.identity?.agent == "codex" && notAttached) {
            Text(
                stringResource(R.string.chat_codex_attach_hint),
                color = colors.muted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("chat:codex_attach_hint"),
            )
        }
        if (tspView.available) {
            TspDockOver(tspView, tsp, tspColors)
            TspCompletionOver(tspView, tsp, tspColors)
        }
        val slashControl = (barControl as? io.github.erikfrish.herdline.core.ModelControl)
        if (slashControl != null) {
            OmpSlashOver(slashControl, control, tspColors)
            OmpSkillMentionOver(slashControl, control, tspColors)
        }
        if (barControl != null) OmpModelMentionOver(barControl, control, tspColors)
        if (controlOn) {
            val shell by connection.view.collectAsState()
            OmpFileOver(control, connection.hostFiles, shell?.panes?.firstOrNull { it.id == pane }?.cwd, tspColors)
        }
        val footer = kept.footer(state is Connection.State.Connected, shellView?.agentIn(pane)?.status)
        // Its height moves on the same spring as the Copy line that takes its place in the list (ChatView).
        AnimatedContent(footer, transitionSpec = {
            (fadeIn(tween(if (motion) 200 else 0)) togetherWith fadeOut(tween(if (motion) 150 else 0)))
                .using(androidx.compose.animation.SizeTransform { _, _ -> if (motion) io.github.erikfrish.herdline.ui.components.glide() else androidx.compose.animation.core.snap() })
        }, contentKey = { it != null }, label = "statusOrWorking") { working ->
            if (working != null) WorkingStrip(working, cached, colors, kept.draftTyped)
        }
        // B4: the run's line while the link is down; it goes, with no fade, the moment the link is back.
        if (footer == null) ReconnectingStripHost(kept.link.reconnecting, kept.link.running, colors)
    }
}

/**
 * One quiet line on a Claude pane while the host's hook is absent or outdated: without it Claude's own prompt
 * is the only way to answer. Install runs only on the tap.
 */
@Composable
private fun ClaudeHookHint(connection: io.github.erikfrish.herdline.core.Connection, colors: ChatColors) {
    var setup by remember(connection) { mutableStateOf<io.github.erikfrish.herdline.ui.session.ChatSetup>(io.github.erikfrish.herdline.ui.session.ChatSetup.Unknown) }
    androidx.compose.runtime.LaunchedEffect(connection) {
        setup = io.github.erikfrish.herdline.ui.session.askChatSetup(install = false) { connection.claudeChatIntegration(it) }
    }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    if (setup != io.github.erikfrish.herdline.ui.session.ChatSetup.Absent && setup != io.github.erikfrish.herdline.ui.session.ChatSetup.Outdated) return
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp).testTag("chat:claude_hook_hint"), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(stringResource(R.string.chat_claude_hook_hint), color = colors.muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        TextButton(onClick = {
            scope.launch {
                setup = io.github.erikfrish.herdline.ui.session.ChatSetup.Installing
                setup = io.github.erikfrish.herdline.ui.session.askChatSetup(install = true) { connection.claudeChatIntegration(it) }
            }
        }, modifier = Modifier.testTag("chat:claude_hook_install")) { Text(stringResource(R.string.chat_claude_hook_install)) }
    }
}

/**
 * One quiet line on a Gemini pane while Herdline's launcher and session hook are absent or outdated on the host: without them
 * Chat cannot tell which session the pane runs. Install runs only on the tap.
 */
@Composable
private fun GeminiLauncherHint(connection: io.github.erikfrish.herdline.core.Connection, colors: ChatColors) {
    var setup by remember(connection) { mutableStateOf<io.github.erikfrish.herdline.ui.session.ChatSetup>(io.github.erikfrish.herdline.ui.session.ChatSetup.Unknown) }
    androidx.compose.runtime.LaunchedEffect(connection) {
        setup = io.github.erikfrish.herdline.ui.session.askChatSetup(install = false) { connection.geminiChatIntegration(it) }
    }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    if (setup != io.github.erikfrish.herdline.ui.session.ChatSetup.Absent && setup != io.github.erikfrish.herdline.ui.session.ChatSetup.Outdated) return
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp).testTag("chat:gemini_launcher_hint"), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(stringResource(R.string.chat_gemini_launcher_hint), color = colors.muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        TextButton(onClick = {
            scope.launch {
                setup = io.github.erikfrish.herdline.ui.session.ChatSetup.Installing
                setup = io.github.erikfrish.herdline.ui.session.askChatSetup(install = true) { connection.geminiChatIntegration(it) }
            }
        }, modifier = Modifier.testTag("chat:gemini_launcher_install")) { Text(stringResource(R.string.chat_gemini_launcher_install)) }
    }
}
