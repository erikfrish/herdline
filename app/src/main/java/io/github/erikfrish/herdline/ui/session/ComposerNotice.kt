package io.github.erikfrish.herdline.ui.session

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.HostError
import io.github.erikfrish.herdline.core.hostError
import io.github.erikfrish.herdline.core.IngressProbe
import io.github.erikfrish.herdline.core.REASON_UNSUPPORTED
import io.github.erikfrish.herdline.data.Binding
import io.github.erikfrish.herdline.data.SentRecord
import io.github.erikfrish.herdline.data.SentState
import io.github.erikfrish.herdline.ui.components.NOTICE_LINES
import io.github.erikfrish.herdline.ui.components.NoticeAction

/**
 * Everything [composerNotice] decides by, already reduced to plain values:
 * the draft, the delivery under way, the pane's checks and the screen's
 * route. No strings and no actions: those belong to the layout.
 */
internal data class NoticeFacts(
    val binding: Binding,
    /** The field or its files hold something: only then is a notice about the draft's fate worth the slot. */
    val holdsDraft: Boolean,
    val unsettled: Boolean,
    val pending: Boolean,
    val steer: SteerPhase,
    val sent: SentRecord?,
    /** The record is an endpoint send: it carries OMP's request id Check asks for. */
    val sentHasIngressId: Boolean,
    /** An unreadable instance that has held long enough to be said. */
    val steadyUnknown: Boolean,
    /** The draft is for a pane other than the one viewed. */
    val mismatched: Boolean,
    val targetGone: Boolean,
    val unlockedShown: Boolean,
    /** The reason Send is refused with: a tap's refusal, else the settled precheck. */
    val blocked: String?,
    val refused: Boolean,
    val reading: Boolean,
    /** Herdr's focus is on a pane other than the draft's. */
    val desktopElsewhere: Boolean,
    val steerRoute: Boolean,
    val queueVerb: Boolean,
    val attachReady: Boolean,
    /** The compact queue panel already explains an unsupported endpoint. */
    val panelUnsupported: Boolean,
    val remoteDraftConfirmed: Boolean,
    /** The sent notice is up and Chat does not already show the message as its bubble. */
    val sentShown: Boolean,
    /** An idle OMP whose hook predates Send's endpoint, restartable from here. */
    val olderHook: Boolean = false,
    val restart: RestartPhase = RestartPhase.Idle,
)

/** A session restart this composer asked for. */
internal sealed interface RestartPhase {
    data object Idle : RestartPhase
    data object Running : RestartPhase

    /** The core's reason code, or `failed` when no reason came back. */
    data class Refused(val code: String) : RestartPhase
}

/**
 * Whether the quiet restart line is offered in ordinary Chat on OMP or Pi: one whose endpoint
 * lacks the hooks or has none at all (Tern reads an OMP started without Herdline's hook: a
 * restart loads it), idle, or working where the pane gives no Steer either ([steerRoute] false),
 * so the line, not a pane-size offer, says why nothing goes (the layout drops the action while it
 * works: a restart would end the turn); or one whose hook stayed on the session OMP rolled out
 * of (hooks before that fix never followed it). Never for an omp-native host standing in for an
 * OMP that has no session yet ([hostStandIn]): the host takes its prompts, no endpoint needed.
 */
internal fun olderHookOffer(reading: Boolean, agent: String?, probe: IngressProbe?, status: AgentStatus?, steerRoute: Boolean, hostStandIn: Boolean = false): Boolean =
    reading && !hostStandIn && (agent.equals("omp", ignoreCase = true) || agent.equals("pi", ignoreCase = true)) && when (probe) {
        is IngressProbe.Unsupported, IngressProbe.Absent ->
            status == AgentStatus.Idle || status == AgentStatus.Done || status == AgentStatus.Working && !steerRoute
        is IngressProbe.Unusable -> probe.reason == SESSION_MOVED
        else -> false
    }

/** herdr-core's discovery reason for a sidecar naming another session file than the pane's. */
internal const val SESSION_MOVED = "session_file"

/** The one notice the slot above the field shows. Words, actions and styling are the layout's. */
internal sealed interface ComposerNotice {
    /** Held while offline: the unconfirmed delivery stays said (R8). */
    data class Offline(val held: Boolean) : ComposerNotice
    data object Pending : ComposerNotice

    /** Steer's own progress keeps the slot; [notShown] when the pane has not shown the paste yet. */
    data class SteerWorking(val notShown: Boolean) : ComposerNotice

    /** No Enter went: the paste may sit in the pane's input box. */
    data class SteerLeft(val kind: io.github.erikfrish.herdline.ui.session.SteerLeft) : ComposerNotice

    /** Sent through the endpoint: Check asks OMP for its record of the id. */
    data object IngressUncertain : ComposerNotice

    /** P1: in the pane's input box (a steer: in OMP's queue), not yet in the session's history. */
    data object InPane : ComposerNotice
    data object Uncertain : ComposerNotice
    data object BootChanged : ComposerNotice
    data object AgentChanged : ComposerNotice
    data object AgentRestarted : ComposerNotice
    data object InstanceUnknown : ComposerNotice
    data object PaneGone : ComposerNotice

    /** The "Draft for …" strip: a held draft for another pane. */
    data object DraftFor : ComposerNotice

    /** Released by Unlock: the first attempt may have landed. */
    data object Unlocked : ComposerNotice

    /** CT-1 S6: the pane read here isn't on the desktop, so the check can't see its terminal. */
    data object TargetUnchecked : ComposerNotice

    /** Steer has the slot, Queue this notice's labelled action. */
    data object WorkingQueue : ComposerNotice

    /** Why Send is off, by the refusal code. */
    data class Blocked(val code: String) : ComposerNotice

    /** Files still uploading or failed. */
    data object AttachHeld : ComposerNotice
    data object Sent : ComposerNotice

    /** The older hook's one quiet line, with its Restart session action. */
    data object OlderHook : ComposerNotice
    data object RestartRunning : ComposerNotice
    data class RestartRefused(val code: String) : ComposerNotice
}

/**
 * Which single notice the slot shows, highest priority first; null for none.
 * The order is the contract: a safety notice about an unconfirmed delivery
 * outranks Send's own refusals (QA S-6a), a refusal or held files outrank
 * the Queue offer, and the sent confirmation comes last.
 */
internal fun composerNotice(f: NoticeFacts): ComposerNotice? = when {
    f.binding == Binding.Offline && f.holdsDraft -> ComposerNotice.Offline(held = f.unsettled)
    f.pending -> ComposerNotice.Pending
    f.restart == RestartPhase.Running -> ComposerNotice.RestartRunning
    f.steer.active -> ComposerNotice.SteerWorking(notShown = (f.steer as? SteerPhase.Entering)?.waiting == "steer_not_shown")
    f.steer is SteerPhase.Left -> ComposerNotice.SteerLeft(steerLeft(f.steer.reason))
    f.sent?.state == SentState.Uncertain && f.sentHasIngressId -> ComposerNotice.IngressUncertain
    f.sent?.state == SentState.InPane -> ComposerNotice.InPane
    f.sent?.state == SentState.Uncertain -> ComposerNotice.Uncertain
    f.binding == Binding.BootChanged -> ComposerNotice.BootChanged
    f.binding == Binding.AgentChanged -> ComposerNotice.AgentChanged
    f.binding == Binding.AgentRestarted -> ComposerNotice.AgentRestarted
    f.binding == Binding.InstanceUnknown && f.steadyUnknown -> ComposerNotice.InstanceUnknown
    f.mismatched && f.targetGone -> ComposerNotice.PaneGone
    f.mismatched -> ComposerNotice.DraftFor
    f.unlockedShown -> ComposerNotice.Unlocked
    f.restart is RestartPhase.Refused -> ComposerNotice.RestartRefused(f.restart.code)
    f.olderHook -> ComposerNotice.OlderHook
    f.blocked == "not_visible" && f.reading && f.desktopElsewhere -> ComposerNotice.TargetUnchecked
    f.steerRoute && f.queueVerb && !f.refused && f.attachReady -> ComposerNotice.WorkingQueue
    f.blocked != null -> when (f.blocked) {
        // The compact panel already explains this refusal and opens its full hook diagnostic.
        REASON_UNSUPPORTED -> if (f.panelUnsupported) null else ComposerNotice.Blocked(f.blocked)
        // Advice to clear the box needs a current read of text in it.
        REMOTE_DRAFT -> if (f.remoteDraftConfirmed) ComposerNotice.Blocked(f.blocked) else null
        else -> ComposerNotice.Blocked(f.blocked)
    }
    !f.attachReady -> ComposerNotice.AttachHeld
    f.sentShown -> ComposerNotice.Sent
    else -> null
}

/**
 * Whether the slot may still say Send is being checked when [model] drew
 * nothing. Offline it may not: nothing is checked while the host is out of
 * reach, and the outage strip that took the Offline notice already says so.
 */
internal fun silentHoldAllowed(model: ComposerNotice?): Boolean = model !is ComposerNotice.Offline

/**
 * One notice in the single slot above the field: one sentence, ≤2 actions.
 * [warning] is false for a confirmation or a step in progress, which says
 * nothing is wrong. [cause] is the refusal code a plain reason notice says.
 */
internal data class Notice(
    val text: String,
    val first: NoticeAction? = null,
    val second: NoticeAction? = null,
    val warning: Boolean = true,
    val cause: String? = null,
    /** Which notice this is, as far as the slot's face cares ([slotFace]). */
    val role: NoticeRole = NoticeRole.Other,
)

@Composable
internal fun NoticeRow(notice: Notice, accent: Color, modifier: Modifier = Modifier, padded: Boolean = true, lines: Int = NOTICE_LINES) =
    io.github.erikfrish.herdline.ui.components.NoticeRow(notice.text, listOfNotNull(notice.first, notice.second), notice.warning, accent, modifier, padded, lines)

/** The code a failed restart says: the core's own reason, else `failed`. */
internal fun restartReason(error: Throwable?): String =
    (error?.hostError as? HostError.Refused)?.code ?: "failed"

/** The words for a restart's [code]; unknown codes read as the general failure. */
internal fun restartReasonRes(code: String): Int = when (code) {
    "not_omp" -> R.string.restart_reason_not_omp
    "busy" -> R.string.restart_reason_busy
    "unknown_command" -> R.string.restart_reason_unknown_command
    "launcher_started" -> R.string.restart_reason_launcher_started
    "did_not_exit" -> R.string.restart_reason_did_not_exit
    "did_not_start" -> R.string.restart_reason_did_not_start
    "session_unknown" -> R.string.restart_reason_session_unknown
    "editor_not_empty" -> R.string.restart_reason_editor_not_empty
    "hook_not_staged" -> R.string.restart_reason_hook_not_staged
    "hook_not_loaded" -> R.string.restart_reason_hook_not_loaded
    "hook_unsupported" -> R.string.restart_reason_hook_unsupported
    "env_unrepeatable" -> R.string.restart_reason_env_unrepeatable
    "agent_exited" -> R.string.restart_reason_agent_exited
    else -> R.string.restart_reason_failed
}

/**
 * Whether a restart refused for [code] would only fail the same way again: the hook could not be staged,
 * the agent came back without its endpoint, or its environment cannot be kept. The restart offer is then
 * not made again for the pane.
 */
internal fun restartGivesUp(code: String): Boolean =
    code == "hook_not_staged" || code == "hook_not_loaded" || code == "hook_unsupported" || code == "env_unrepeatable"
