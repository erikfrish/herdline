package io.github.erikfrish.herdline.ui.session

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.BAD_REPLY
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.REQUEST_FAILED
import io.github.erikfrish.herdline.core.OmpChatIntegration
import io.github.erikfrish.herdline.core.ReasonCode
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.isChatAgent
import io.github.erikfrish.herdline.ui.glass.GroupShape
import io.github.erikfrish.herdline.ui.glass.IconBadge
import io.github.erikfrish.herdline.ui.glass.GlassButton

/** The localized words for a frozen native reason [code], or null for free text, which is shown as it came. */
@StringRes
internal fun coreReasonRes(code: String): Int? = when (code) {
    ReasonCode.TAKES_SIZE -> R.string.hc_reason_takes_size
    ReasonCode.CORE_MANAGED -> R.string.hc_reason_core_managed
    ReasonCode.IDENTITY_UNKNOWN -> R.string.hc_reason_identity_unknown
    ReasonCode.MOD_PANEL -> R.string.hc_reason_mod_panel
    ReasonCode.NATIVE_ENDED -> R.string.hc_reason_native_ended
    ReasonCode.TERMINAL_LOST -> R.string.hc_reason_terminal_lost
    ReasonCode.TERMINAL_FINISHED -> R.string.hc_reason_terminal_finished
    ReasonCode.TERMINAL_STARTING -> R.string.hc_reason_terminal_starting
    ReasonCode.UNSUPPORTED_BACKEND -> R.string.hc_reason_unsupported_backend
    Connection.State.Disconnected.TERN_NOT_RUNNING -> R.string.tern_reason_not_running
    Connection.State.Disconnected.OPENCODE_NOT_RUNNING -> R.string.opencode_reason_not_running
    Connection.State.Disconnected.T3CODE_NOT_RUNNING -> R.string.t3code_reason_not_running
    Connection.State.Disconnected.ORCA_NOT_RUNNING -> R.string.orca_reason_not_running
    Connection.State.Disconnected.INVALID_SESSION -> R.string.hc_reason_invalid_session
    Connection.State.Disconnected.CORE_RESTARTED -> R.string.hc_reason_core_restarted
    "conflict" -> R.string.hc_reason_conflict
    "uncertain" -> R.string.hc_reason_uncertain
    "unconfirmed" -> R.string.hc_reason_unconfirmed
    REQUEST_FAILED -> R.string.hc_reason_request_failed
    BAD_REPLY -> R.string.hc_reason_bad_reply
    else -> null
}

/** [code] in the user's language where it is a frozen code, else as native or the server said it. */
internal fun coreReasonText(context: Context, code: String): String = coreReasonRes(code)?.let(context::getString) ?: code

/** The composable form of [coreReasonText]. */
@Composable
internal fun coreReasonText(code: String): String = coreReasonRes(code)?.let { stringResource(it) } ?: code

/**
 * Whether Chat can read [pane] in [view]: Herdr names a Chat program there,
 * and herdr-core gives no reason against it ([Pane.chat] null; Herdr panes
 * never carry one). Recomputed from every view, so a hook that just
 * published turns Chat on and a stale one turns it off.
 */
internal fun chatReadable(view: ShellView?, pane: String): Boolean =
    view != null && isChatAgent(view.agentIn(pane)?.agent) && view.panes.firstOrNull { it.id == pane }?.chat == null

/**
 * Whether Chat is the only view of [pane]: a native omp Chat reads, which has
 * no terminal the phone could show. Both backends name it [PaneKind.Mod]:
 * herdr-core's omp-native mod panel, and an omp in a Tern pane drawing its UI
 * as Tern surfaces.
 */
internal fun chatOnly(view: ShellView?, pane: String): Boolean =
    view?.panes?.firstOrNull { it.id == pane }?.kind == io.github.erikfrish.herdline.core.PaneKind.Mod && chatReadable(view, pane)

/**
 * Whether [pane] is an omp-native block ([PaneKind.Mod]): it has no terminal, so the header offers no
 * Chat/Terminal choice for it in any state, its omp ended included.
 */
internal fun nativePane(view: ShellView?, pane: String?): Boolean =
    pane != null && view?.panes?.firstOrNull { it.id == pane }?.kind == io.github.erikfrish.herdline.core.PaneKind.Mod

/**
 * The pane Terminal shows: [reading] while it is an omp-native block whose omp ended, so its tab stays on
 * screen with the ended card and its Restart, else the desktop's focused pane [desktop], which can be
 * another tab's.
 */
internal fun terminalPane(reading: String?, desktop: String?, view: ShellView?): String? =
    reading?.takeIf { pane -> view?.panes?.any { it.id == pane && it.unsupported == ReasonCode.NATIVE_ENDED } == true } ?: desktop

/**
 * Why the shown pane has no terminal, as the card over Terminal says it ([Pane.unsupported]); null in Chat,
 * which reads the session whatever the terminal is, and for a live terminal.
 */
internal fun unsupportedShown(record: io.github.erikfrish.herdline.core.Pane?, chatMode: Boolean): String? =
    record?.unsupported.takeIf { !chatMode }

/** Whether the host runs nothing yet (a server just started): connected, and [view] holds no workspace and no pane. */
internal fun hostEmpty(state: Connection.State, view: ShellView?): Boolean =
    state is Connection.State.Connected && view != null && view.panes.isEmpty() && view.workspaces.isEmpty()

/**
 * Over a herdr-core pane that has no running terminal ([Pane.unsupported]):
 * why, in place of a blank screen, and never an offer to type. It covers the
 * terminal, takes its taps, and changes no grid. A lost or ended terminal
 * offers what its words ask for: [close], labelled [closeLabel] (the pane of
 * a split, else its tab, as the ⋮ menu closes them). An omp-native tab whose
 * omp ended offers [restart] first, which starts it again on its session;
 * [restarting] while that runs, [restartError] a refusal's restart reason code.
 */
@Composable
internal fun BoxScope.UnsupportedPaneCard(
    reason: String,
    accent: Color,
    @StringRes closeLabel: Int? = null,
    close: (() -> Unit)? = null,
    restart: (() -> Unit)? = null,
    restarting: Boolean = false,
    restartError: String? = null,
) {
    Box(
        Modifier
            .matchParentSize()
            .background(MaterialTheme.colorScheme.surface)
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
            .padding(20.dp)
            .testTag("session:pane_unsupported"),
        contentAlignment = Alignment.Center,
    ) {
        CoreCard(
            icon = Icons.Default.Info,
            tone = accent,
            title = stringResource(unsupportedTitle(reason)),
            body = coreReasonText(reason),
        ) {
            if (reason == ReasonCode.NATIVE_ENDED && restart != null) {
                GlassButton(
                    stringResource(if (restarting) R.string.hc_native_restarting else R.string.hc_native_restart),
                    onClick = restart,
                    primary = true,
                    enabled = !restarting,
                    accent = accent,
                    modifier = Modifier.testTag("session:pane_unsupported:restart"),
                )
                restartError?.let {
                    Text(
                        stringResource(restartReasonRes(it)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            if (closesAtOnce(reason) && close != null && closeLabel != null) {
                GlassButton(stringResource(closeLabel), onClick = close, accent = accent, modifier = Modifier.testTag("session:pane_unsupported:close"))
            }
        }
    }
}

@StringRes
internal fun unsupportedTitle(reason: String): Int = when (reason) {
    ReasonCode.MOD_PANEL -> R.string.hc_mod_panel_title
    ReasonCode.NATIVE_ENDED -> R.string.hc_native_ended_title
    ReasonCode.TERMINAL_FINISHED -> R.string.hc_terminal_finished_title
    ReasonCode.TERMINAL_STARTING -> R.string.hc_terminal_starting_title
    else -> R.string.hc_terminal_lost_title
}

/** How long a terminal may take to draw before it says it waits. */
internal const val WAITING_NOTICE_MS = 1_500L

/**
 * Over a live terminal this phone cannot type into yet: no frame drawn, or
 * its control not yet held. Small and at the top, so what is drawn stays
 * readable; no input, so a tap still reaches the terminal.
 */
@Composable
internal fun BoxScope.TerminalWaitingPill() {
    // A connect lands its first frame within a second: the notice is for a wait that lasts, never a blink on the way in.
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(WAITING_NOTICE_MS); late = true }
    if (!late) return
    Text(
        stringResource(R.string.terminal_waiting),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = 8.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("session:terminal_waiting"),
    )
}

/** A connected host with no session at all: what to do first, in one tap. */
@Composable
internal fun BoxScope.EmptyHost(accent: Color, onNew: (() -> Unit)?) {
    Column(
        Modifier.align(Alignment.Center).widthIn(max = 360.dp).padding(24.dp).testTag("session:empty_host"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.empty_host_title), style = MaterialTheme.typography.titleMedium)
        if (onNew == null) return@Column
        Text(
            stringResource(R.string.empty_host_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        GlassButton(
            stringResource(R.string.new_workspace),
            onClick = onNew,
            primary = true,
            accent = accent,
            modifier = Modifier.fillMaxWidth().testTag("session:empty_host:new"),
        )
    }
}

/** What this host's Chat integration for OMP is, as the Chat hint reads it. */
internal sealed interface ChatSetup {
    /** Not asked yet, or the call is unavailable. */
    data object Unknown : ChatSetup
    data object Absent : ChatSetup
    data object Outdated : ChatSetup
    data object Installing : ChatSetup
    data object Installed : ChatSetup
    /** The host's own error, shown as it came. */
    data class Failed(val message: String) : ChatSetup
}

/** [result] as the hint reads it: a host it could not reach or read, or an error without words, stays [ChatSetup.Unknown], never absent. */
internal fun chatSetupOf(result: Result<OmpChatIntegration>): ChatSetup = result.fold(
    onSuccess = { reply ->
        when (reply.state) {
            OmpChatIntegration.State.Absent -> ChatSetup.Absent
            OmpChatIntegration.State.Outdated -> ChatSetup.Outdated
            OmpChatIntegration.State.Installed -> ChatSetup.Installed
            OmpChatIntegration.State.Error -> reply.message?.takeIf { it.isNotBlank() }?.let(ChatSetup::Failed) ?: ChatSetup.Unknown
        }
    },
    onFailure = { ChatSetup.Unknown },
)

/**
 * Asks the host through [call]: its status, or with [install], installs. An install that did not reach
 * the host or got no readable answer asks for the status again, so the hint shows what the host now holds.
 */
internal suspend fun askChatSetup(install: Boolean, call: suspend (OmpChatIntegration.Action) -> Result<OmpChatIntegration>): ChatSetup {
    if (!install) return chatSetupOf(call(OmpChatIntegration.Action.Status))
    val installed = call(OmpChatIntegration.Action.Install)
    return if (installed.isSuccess) chatSetupOf(installed) else chatSetupOf(call(OmpChatIntegration.Action.Status))
}

/** The one way forward a Chat hint offers, if any. */
internal enum class ChatHintAction { NewTab, Install, Restart, RestartWithChat }

/** The session restart the hint of an installed Chat offers: not asked, under way, or refused with the core's reason code. */
internal sealed interface HintRestart {
    data object Idle : HintRestart
    data object Running : HintRestart
    data class Refused(val code: String) : HintRestart
}

/** A Chat hint's text, as a string resource or the host's literal words, and its action. */
internal data class ChatHintContent(@StringRes val text: Int?, val literal: String?, val action: ChatHintAction?, @StringRes val note: Int? = null)

/**
 * What the hint says for [reason] on an OMP pane ([omp]), a Pi pane ([pi]) or another agent, given [setup]. Only
 * OMP and Pi with an unknown identity have a setup: Install while the host says absent or outdated, the restart
 * step once it is installed, and for OMP New tab whenever the state is unknown or failed, so there is always a
 * way forward (a new tab starts OMP; Pi has no launcher with the hook, so its hint has the host's words only).
 */
internal fun chatHintContent(reason: String, omp: Boolean, setup: ChatSetup, pi: Boolean = false, restart: HintRestart = HintRestart.Idle): ChatHintContent = when {
    reason != ReasonCode.IDENTITY_UNKNOWN -> ChatHintContent(coreReasonRes(reason), reason.takeIf { coreReasonRes(it) == null }, null)
    pi -> when (setup) {
        ChatSetup.Unknown -> ChatHintContent(R.string.hc_chat_hint_pi, null, null)
        ChatSetup.Absent, ChatSetup.Outdated -> ChatHintContent(R.string.hc_chat_hint_pi, null, ChatHintAction.Install)
        ChatSetup.Installing -> ChatHintContent(R.string.hc_chat_hint_installing_pi, null, null)
        ChatSetup.Installed -> installedHint(R.string.hc_chat_hint_restart_pi, restart)
        is ChatSetup.Failed -> ChatHintContent(null, setup.message, null)
    }
    !omp -> ChatHintContent(R.string.hc_chat_hint_other, null, null)
    else -> when (setup) {
        ChatSetup.Unknown -> ChatHintContent(R.string.hc_chat_hint_omp, null, ChatHintAction.NewTab)
        ChatSetup.Absent, ChatSetup.Outdated -> ChatHintContent(R.string.hc_chat_hint_omp_install, null, ChatHintAction.Install)
        ChatSetup.Installing -> ChatHintContent(R.string.hc_chat_hint_installing, null, null)
        ChatSetup.Installed -> installedHint(R.string.hc_chat_hint_restart, restart)
        is ChatSetup.Failed -> ChatHintContent(null, setup.message, ChatHintAction.NewTab)
    }
}

/**
 * Chat installed: the Restart session action loads it; the by-hand steps ([manual]) stay only once the core
 * refused the restart, under the refusal's own words.
 */
private fun installedHint(@StringRes manual: Int, restart: HintRestart): ChatHintContent = when (restart) {
    HintRestart.Idle -> ChatHintContent(R.string.hc_chat_hint_installed, null, ChatHintAction.Restart)
    HintRestart.Running -> ChatHintContent(R.string.restart_running, null, null)
    is HintRestart.Refused -> ChatHintContent(manual, null, null, note = restartReasonRes(restart.code))
}

/**
 * Why Chat cannot read this herdr-core agent pane, as a compact row over the
 * terminal's top edge: [content]'s text, its one action under it, and Close.
 * Text wraps rather than cuts, so a large font only adds a line.
 */
@Composable
internal fun BoxScope.ChatHint(content: ChatHintContent, onAction: (ChatHintAction) -> Unit, onClose: () -> Unit) {
    val text = content.text?.let { stringResource(it) } ?: content.literal.orEmpty()
    Row(
        Modifier
            .align(Alignment.TopCenter)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .widthIn(max = 460.dp)
            .fillMaxWidth()
            .shadow(1.dp, GroupShape)
            .clip(GroupShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, GroupShape)
            .padding(start = 14.dp, end = 2.dp, top = 2.dp, bottom = 2.dp)
            .testTag("session:chat_hint"),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .padding(top = 12.dp, bottom = if (content.action == null) 12.dp else 0.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            content.note?.let {
                Text(
                    stringResource(it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp).testTag("session:chat_hint_note"),
                )
            }
            content.action?.let { action ->
                TextButton(
                    onClick = { onAction(action) },
                    modifier = Modifier.align(Alignment.End).testTag("session:chat_hint_${action.name.lowercase()}"),
                ) {
                    Text(
                        stringResource(
                            when (action) {
                                ChatHintAction.NewTab -> R.string.hc_chat_hint_setup
                                ChatHintAction.Install -> R.string.hc_chat_hint_install
                                ChatHintAction.Restart -> R.string.restart_session
                                ChatHintAction.RestartWithChat -> R.string.chat_restart_with_chat
                            },
                        ),
                    )
                }
            }
        }
        IconButton(onClick = onClose, modifier = Modifier.testTag("session:chat_hint_close")) {
            Icon(Icons.Default.Close, stringResource(R.string.hc_chat_hint_close))
        }
    }
}

@Composable
private fun CoreCard(icon: androidx.compose.ui.graphics.vector.ImageVector, tone: Color, title: String, body: String, more: @Composable () -> Unit = {}) {
    Column(
        Modifier
            .widthIn(max = 460.dp)
            .fillMaxWidth()
            .shadow(1.dp, GroupShape)
            .clip(GroupShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, GroupShape)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            IconBadge(icon, tone, Modifier.size(40.dp))
            Text(title, style = MaterialTheme.typography.titleMedium)
        }
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        more()
    }
}

