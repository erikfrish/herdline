package io.github.erikfrish.herdline.ui.session

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
)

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
    val fittedWorkingTexts: List<String> = emptyList(),
)

@Composable
internal fun NoticeRow(notice: Notice, accent: Color, modifier: Modifier = Modifier, padded: Boolean = true, lines: Int = NOTICE_LINES) =
    io.github.erikfrish.herdline.ui.components.NoticeRow(notice.text, listOfNotNull(notice.first, notice.second), notice.warning, accent, modifier, padded, lines)
