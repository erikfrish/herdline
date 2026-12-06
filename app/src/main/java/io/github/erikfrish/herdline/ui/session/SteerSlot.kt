package io.github.erikfrish.herdline.ui.session

import androidx.annotation.StringRes
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.ComposerCheck
import io.github.erikfrish.herdline.core.IngressProbe

/** What the main slot right of the field is: the verb its one tap delivers. */
internal enum class SlotFace { Send, Queue, Steer }

/** Which notice holds the slot's notice row, as far as the slot's face cares. */
internal enum class NoticeRole {
    /** No notice. */
    None,

    /** The working notice where Steer is the slot's verb and nothing queues. */
    Working,

    /** The working notice that carries the labelled Queue action. */
    WorkingQueue,

    /** Any other notice: it outranks the working one. */
    Other,
}

/**
 * The slot's face. [steerRoute] says a Steer route exists (the endpoint's,
 * or the PTY check's steer gate while the agent works); it never follows the
 * text, so the face does not flip while typing. Steer takes the slot only
 * while the working notice is the one shown, or no notice where nothing
 * queues, so wherever Queue is offered it stays one visible tap away: the
 * slot itself, or the working notice's Queue action ([queueReachable]).
 */
internal fun slotFace(steerRoute: Boolean, queueVerb: Boolean, notice: NoticeRole): SlotFace = when {
    steerRoute && notice == NoticeRole.WorkingQueue -> SlotFace.Steer
    steerRoute && !queueVerb && (notice == NoticeRole.None || notice == NoticeRole.Working) -> SlotFace.Steer
    queueVerb -> SlotFace.Queue
    else -> SlotFace.Send
}

/** Queue, where the route offers it, is the slot's face or the shown notice's action. */
internal fun queueReachable(face: SlotFace, queueVerb: Boolean, notice: NoticeRole): Boolean =
    !queueVerb || face == SlotFace.Queue || notice == NoticeRole.WorkingQueue

/**
 * Which verb the slot wears and whether each of its taps may go. [rereading]: the slot waits for
 * one read made in the current state (F1 below); it says so, never stays silently grey.
 */
internal data class SlotGates(val steerRoute: Boolean, val sendEnabled: Boolean, val steerEnabled: Boolean, val rereading: Boolean = false)

/**
 * The slot's gates from the reads in hand. [free]: nothing else holds the
 * draft back (a delivery, its binding, uploads, another pane). [endpoint]:
 * Send goes through the program's endpoint; [steers]: the program takes a
 * steer on that route. [bound]: the draft names its agent instance.
 * [paneSteer]: the pane route's steer gate for this editor ([paneSteerGate];
 * Chat's on the host alone, as its Send is).
 *
 * A live endpoint is OMP's own word on its turn: read working, the slot
 * steers through it; read idle, it is a plain Send, which OMP takes as a
 * new prompt, even while Herdr still reads the pane working (a turn that
 * ended while a background job runs). The pane's steer gate never decides
 * where that endpoint answers.
 *
 * F1: once Herdr reads the pane working ([paneWorking]), a read made before
 * the turn began permits nothing: the pane's check naming another status
 * where no endpoint answers, or a probe reading the session idle that was
 * asked before Herdr's status turned ([probedWorking] false; it is polled,
 * the status is pushed, and the turn re-reads it at once). The slot then
 * wears Steer where the program steers, disabled and [SlotGates.rereading],
 * until a read made in the current state answers. Nothing goes meanwhile,
 * and nothing goes by itself when that read comes.
 */
internal fun slotGates(
    free: Boolean,
    sendGate: ComposerCheck.Gate?,
    check: ComposerCheck?,
    paneWorking: Boolean,
    endpoint: Boolean,
    endpointSteer: Boolean,
    probe: IngressProbe?,
    probedWorking: Boolean,
    bound: Boolean,
    staged: Boolean,
    steers: Boolean,
    paneSteer: ComposerCheck.Gate?,
): SlotGates {
    val live = (probe as? IngressProbe.Live)?.takeIf { endpoint }
    val checkedBefore = live == null && check?.status.let { it != null && it != AgentStatus.Working }
    val probedBefore = live != null && live.state.idle && !probedWorking
    if (paneWorking && (checkedBefore || probedBefore)) {
        // PTY steering is text-only: staged files keep it Send there.
        return SlotGates(steerRoute = steers && (endpoint || !staged), sendEnabled = false, steerEnabled = false, rereading = true)
    }
    // Endpoint steering accepts ready attachments; PTY steering stays text-only.
    val paneSteers = live == null && !staged && paneSteer?.ok == true
    return SlotGates(
        steerRoute = endpointSteer || paneWorking && paneSteers,
        sendEnabled = free && sendGate?.ok == true,
        steerEnabled = free && bound && (endpointSteer || paneSteers),
    )
}

/**
 * How long the composer waits before reading the endpoint again; Herdr's status turning reads it at once.
 * OMP's last read says its turn runs while Herdr reads the pane [pane] idle or done: our Stop, or the turn's
 * end, reached Herdr first and OMP's answer is the one about to turn (it reads idle ~0.3 s after a Stop
 * that Herdr shows at 0.1 s). That read decides the slot (Steer while it runs), so it is read again soon,
 * for at most [PROBE_SETTLE_READS] reads ([reads]: those made since Herdr's status last turned), never at
 * the instance poll's pace that left Steer up ~3 s after the Stop.
 */
internal fun probePollMs(probe: IngressProbe?, pane: AgentStatus?, reads: Int): Long =
    if (reads <= PROBE_SETTLE_READS && (probe as? IngressProbe.Live)?.state?.idle == false &&
        (pane == AgentStatus.Idle || pane == AgentStatus.Done)
    ) PROBE_SETTLE_MS else INSTANCE_POLL_MS

internal const val PROBE_SETTLE_MS = 250L
internal const val PROBE_SETTLE_READS = 12

/** The pane's steer gate for this editor: Chat's on the host alone, Terminal's with the phone's draw. */
internal fun paneSteerGate(check: ComposerCheck?, chat: Boolean): ComposerCheck.Gate? = if (chat) check?.chatSteer else check?.steer

/**
 * Why a working pane has no Steer, in its route's own refusal: null where Steer is the slot's
 * verb, or the gate names only the turn itself (never a reason Steer is missing while it works).
 */
internal fun workingSteerRefusal(paneSteer: ComposerCheck.Gate?, steerRoute: Boolean): String? =
    paneSteer?.reason?.takeIf { !steerRoute && it !in setOf("agent_working", "agent_idle") }

/** A [hold]'s words for the slot's [face]: the verb shown is the verb named. */
@StringRes
internal fun holdRes(hold: SendHold, face: SlotFace): Int = when (hold) {
    SendHold.Unsettled -> R.string.reason_unsettled
    SendHold.Checking -> when (face) {
        SlotFace.Send -> R.string.composer_checking
        SlotFace.Queue -> R.string.composer_checking_queue
        SlotFace.Steer -> R.string.composer_checking_steer
    }
    SendHold.CheckingResizing -> when (face) {
        SlotFace.Send -> R.string.composer_checking_resizing
        SlotFace.Queue -> R.string.composer_checking_resizing_queue
        SlotFace.Steer -> R.string.composer_checking_resizing_steer
    }
}

/**
 * A current, positive read that the pane's input box holds text: this
 * pane's check saw its box as a draft, or one of its gates refuses for that
 * very reason (the native core says remote_draft only from a box it read
 * non-empty). A tap's earlier refusal alone is no such read, and without
 * one nothing advises clearing the box in Terminal.
 */
internal fun remoteDraftConfirmed(check: ComposerCheck?): Boolean =
    check != null &&
        (check.editor == "draft" || listOf(check.send, check.chatSend, check.insert, check.steer).any { it.reason == REMOTE_DRAFT })

/** The notice a steer that stopped without Enter leaves, by [reason]. */
internal enum class SteerLeft {
    /** The pane never showed the paste in time: what its box holds is unknown. */
    NotShown,

    /** The steer outlived its link or run. */
    Expired,

    /** Any other stop before Enter. */
    Left,
}

internal fun steerLeft(reason: String): SteerLeft = when (reason) {
    "steer_not_shown" -> SteerLeft.NotShown
    "steer_expired" -> SteerLeft.Expired
    else -> SteerLeft.Left
}

internal const val REMOTE_DRAFT = "remote_draft"
