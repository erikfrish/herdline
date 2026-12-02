package io.github.erikfrish.herdline.ui.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.TranscriptEntry
import io.github.erikfrish.herdline.core.TranscriptKind
import io.github.erikfrish.herdline.core.TranscriptUsage
import io.github.erikfrish.herdline.ui.chat.tsp.OmpMeterOver
import io.github.erikfrish.herdline.ui.chat.tsp.OmpSlashOver
import io.github.erikfrish.herdline.ui.chat.tsp.TspCompletionOver
import io.github.erikfrish.herdline.ui.chat.tsp.TspMeterOver
import io.github.erikfrish.herdline.ui.chat.tsp.rememberTspColors
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.glass.GlassAlertDialog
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

/**
 * The session's status line over the editor at rest: the last reply's model
 * and the pane's folder on the left, its cost (or, costless, its tokens) on
 * the right, one quiet line; a tap opens the details.
 */
@Composable
internal fun ChatFooter(data: ChatFooterData, cwd: String?, cached: Boolean, colors: ChatColors) {
    val model = data.model?.takeIf { it.isNotBlank() }
    val cost = remember(data.usage?.cost) { data.usage?.cost?.takeIf { it > 0 }?.let { replyCost(it) } }
    val directory = cwd?.takeIf { it.isNotBlank() }
    if (model == null && directory == null && cost == null && data.usage == null) return
    var details by remember { mutableStateOf(false) }
    val lastReply = stringResource(R.string.chat_footer_last_reply)
    val lastCost = cost?.let { stringResource(R.string.chat_footer_reply_cost, it) }
    val cachedWord = stringResource(R.string.chat_footer_cached)
    val tokens = data.usage?.takeIf { cost == null && it.totalTokens > 0 }?.let { stringResource(R.string.chat_footer_tokens_short, shortCount(it.totalTokens.toLong())) }
    val spoken = listOfNotNull(cachedWord.takeIf { cached }, lastReply.takeIf { model != null }, model, directory, lastCost, tokens).joinToString(", ")
    val style = ChatType.meta.copy(color = colors.muted)
    Row(
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button) { details = true }
            .semantics { contentDescription = spoken }
            .heightIn(min = 36.dp).padding(horizontal = 8.dp).testTag("chat:footer"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (cached) Text(cachedWord, style = style.copy(color = colors.blocked), maxLines = 1)
        Text(
            listOfNotNull(model, directory?.let { folderOf(it) }).joinToString("  ·  "),
            style = style, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).testTag("chat:status_where"),
        )
        (cost ?: tokens)?.let { Text(it, style = style.copy(fontFeatureSettings = "tnum"), maxLines = 1, modifier = Modifier.testTag("chat:status_usage")) }
    }
    if (details) GlassAlertDialog(
        onDismissRequest = { details = false },
        title = { Text(stringResource(R.string.chat_footer_details)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.chat_footer_provenance), style = ChatType.meta.copy(color = colors.muted))
                if (cached) Text(cachedWord, color = colors.blocked)
                data.provider?.let { Text(stringResource(R.string.chat_footer_provider, it)) }
                data.model?.let { Text(stringResource(R.string.chat_footer_model, it)) }
                directory?.let { Text(stringResource(R.string.chat_footer_directory, it)) }
                lastCost?.let { Text(it) }
                data.usage?.let { Text(stringResource(R.string.chat_footer_tokens, it.input, it.output, it.totalTokens)) }
            }
        },
        confirmButton = { TextButton(onClick = { details = false }) { Text(stringResource(R.string.close)) } },
    )
}

/**
 * Three dots breathing in turn while the agent works; with motion off they
 * stand still at full strength, and the words beside them say the same.
 */
@Composable
internal fun WorkingDots(colors: ChatColors, modifier: Modifier = Modifier) {
    val motion = motionAllowed()
    val beat = rememberInfiniteTransition(label = "workingDots")
    Row(modifier.testTag("chat:working_dots"), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { i ->
            val lift by beat.animateFloat(
                initialValue = 0.3f, targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(520, delayMillis = i * 140), RepeatMode.Reverse),
                label = "dot$i",
            )
            val shown = if (motion) lift else 1f
            Box(
                Modifier.size(6.dp).graphicsLayer {
                    alpha = shown
                    scaleX = 0.7f + 0.3f * shown
                    scaleY = 0.7f + 0.3f * shown
                }.background(colors.working, CircleShape),
            )
        }
    }
}

/**
 * The one line over the editor while a turn runs: breathing dots, what the
 * agent does now (a new step slides in over the old one), and the turn's
 * clock. Stop is the composer's button; this line only says why it is
 * missing or how a stop went.
 */
@Composable
internal fun WorkingStrip(working: WorkingFooterState, cached: Boolean, colors: ChatColors) {
    val motion = motionAllowed()
    val now by produceState(System.currentTimeMillis(), working.since) {
        while (working.since != null) {
            value = System.currentTimeMillis()
            delay(1000)
        }
    }
    val what = working.activity?.takeIf { it.isNotBlank() } ?: stringResource(R.string.chat_working)
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp).testTag("chat:working")) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 36.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WorkingDots(colors)
            AnimatedContent(
                targetState = what,
                transitionSpec = {
                    if (motion) {
                        (slideInVertically(tween(220)) { it / 2 } + fadeIn(tween(220))) togetherWith
                            (slideOutVertically(tween(160)) { -it / 2 } + fadeOut(tween(160)))
                    } else {
                        fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                    }
                },
                modifier = Modifier.weight(1f),
                label = "workingWhat",
            ) { shown ->
                Text(shown, style = ChatType.meta.copy(color = colors.muted), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("chat:working_what"))
            }
            if (cached) Text(stringResource(R.string.chat_footer_cached), style = ChatType.meta.copy(color = colors.blocked), maxLines = 1)
            working.since?.let { since ->
                Text(turnClock(now - since), style = ChatType.meta.copy(color = colors.dim, fontFeatureSettings = "tnum"), maxLines = 1, modifier = Modifier.testTag("chat:working_clock"))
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

/**
 * The line over the editor: the session's status at rest, the running turn
 * while one runs, fading one into the other. Reuses Chat's pane memory and
 * the view's folder; performs no read or input.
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
    if (history == null && !tspView.available && !controlOn) return
    val view by connection.view.collectAsState()
    val state by connection.state.collectAsState()
    val cached = state !is Connection.State.Connected || kept.read.problem != null
    val data = remember(history?.entries) { history?.let { chatFooterData(it.entries) } }
    val motion = motionAllowed()
    val tspColors = rememberTspColors(colors.accent)
    Column(Modifier.fillMaxWidth()) {
        if (tspView.available) TspCompletionOver(tspView, tsp, tspColors)
        if (controlOn) OmpSlashOver(control, tspColors)
        AnimatedContent(kept.workingFooter, transitionSpec = { fadeIn(tween(if (motion) 200 else 0)) togetherWith fadeOut(tween(if (motion) 150 else 0)) }, contentKey = { it != null }, label = "statusOrWorking") { working ->
            if (working != null) WorkingStrip(working, cached, colors)
            else if (data != null && !tspView.available && !controlOn) ChatFooter(data, view?.panes?.firstOrNull { it.id == pane }?.cwd, cached, colors)
        }
        if (tspView.available) TspMeterOver(tspView, tsp, tspColors)
        if (controlOn) OmpMeterOver(control, tspColors)
    }
}
