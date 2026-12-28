package io.github.erikfrish.herdline.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.erikfrish.herdline.data.DraftAttachment
import io.github.erikfrish.herdline.data.PendingSend
import io.github.erikfrish.herdline.data.PendingState

/** Where a Chat send stands, as its bubble says it. */
internal enum class OutgoingPhase {
    /** Left the editor with the tap; the host has not answered yet. */
    Sending,

    /** The agent took it; the history doesn't show it yet. */
    Sent,

    /** The agent holds it in its queue until the step under way ends. */
    Queued,

    /** No answer said whether it was taken: no spinner; the composer's Check asks OMP. */
    Unconfirmed,

    /** Refused, so nothing left: the bubble keeps the text for Retry or Edit. */
    Failed,
}

/**
 * A message sent from Chat, shown at once as a pale bubble until the
 * session's history has it. [files] are the attachments it carried, so a
 * failed send can go again, or back into the editor, exactly as it was.
 * [record]: its [io.github.erikfrish.herdline.data.PendingSend] in the draft, which keeps it
 * across reconnects and restarts until it is confirmed delivered.
 */
internal class Outgoing(val id: Long, val text: String, val at: Long, val files: List<DraftAttachment> = emptyList(), val record: String? = null) {
    /** The newest user message the history held when Chat first saw this send; null until then. */
    var baseline by mutableStateOf<String?>(null)
    /** Chat has seen the history at least once since the send. */
    var anchored by mutableStateOf(false)
    var phase by mutableStateOf(OutgoingPhase.Sending)

    /** When the agent took it up: since the tap, or since it left the agent's queue. */
    var takenAt by mutableStateOf(at)
    /** A failed send going again as it was; null where it cannot from here. */
    var onRetry by mutableStateOf<(() -> Unit)?>(null)
    /** A failed send back into the editor, after anything typed since. */
    var onEdit by mutableStateOf<(() -> Unit)?>(null)
    /** A failed send the user lets go: its bubble goes, nothing is sent and nothing returns to the editor. */
    var onDismiss by mutableStateOf<(() -> Unit)?>(null)
    /** An unconfirmed send the user lets go: its bubble goes, nothing is sent. */
    var onDiscard by mutableStateOf<(() -> Unit)?>(null)
    /** The agent session (its session file) it was written for; null where none was bound. */
    var session by mutableStateOf<String?>(null)
    /** Its Retry would go to another session than [session]: the button then says so. */
    var toNewSession by mutableStateOf(false)

    /** The host refused it: the bubble stays, with what the user can do about it. */
    fun failed(retry: (() -> Unit)?, edit: (() -> Unit)?, dismiss: (() -> Unit)? = null) {
        onRetry = retry
        onEdit = edit
        onDismiss = dismiss
        phase = OutgoingPhase.Failed
    }
}

/** How long a sent bubble waits before it says it isn't in the history yet. */
internal const val OUTGOING_DOUBT_MS = 20_000L

/**
 * A bubble the agent took ([OutgoingPhase.Sent]) and the history never matched goes; the composer's
 * own notice still speaks for the send. One not confirmed delivered stays until the history shows it
 * or the user takes it back or discards it.
 */
internal const val OUTGOING_KEPT_MS = 120_000L

/**
 * The send in [outbox] the history's newest user message [newestUser]
 * ([newestText], written at [newestAt]) is, if any: what [settleOutbox]
 * takes out next. Pure, so Chat can leave it out of the list in the very
 * frame the history shows the message, never drawing it twice.
 */
internal fun landedSend(outbox: List<Outgoing>, newestUser: String?, newestText: String? = null, newestAt: Long? = null): Outgoing? {
    val waiting = outbox.filter { it.phase != OutgoingPhase.Failed }
    val first = waiting.firstOrNull() ?: return null
    // A send first seen when the history already ends on it: the history was unread, or not yet on disk, until after it landed.
    if (!first.anchored) {
        return first.takeIf { newestText != null && it.text.trim() == newestText.trim() && (newestAt ?: Long.MAX_VALUE) >= it.at - OUTGOING_KEPT_MS }
    }
    if (first.baseline == newestUser) return null
    // The new user message is the send with its text, wherever it waits; else the oldest, unless the agent still queues that one.
    return newestText?.trim()?.let { text -> waiting.firstOrNull { it.anchored && it.baseline != newestUser && it.text.trim() == text } } ?: first.takeIf { it.phase != OutgoingPhase.Queued }
}

/**
 * Settles [outbox] against the history's newest user message [newestUser]
 * at [now]: each send anchors to the newest user message when first seen,
 * and a newer one appearing takes the send [landedSend] names, after the
 * sends [landedEarlier] finds among [users] went. Failed sends never land;
 * only a send the agent took ever expires, so none not confirmed delivered
 * goes by itself.
 */
internal fun settleOutbox(
    outbox: MutableList<Outgoing>,
    newestUser: String?,
    now: Long,
    newestText: String? = null,
    newestAt: Long? = null,
    users: List<ChatItem.User> = emptyList(),
) {
    outbox.removeAll { it.phase == OutgoingPhase.Sent && now - it.takenAt > OUTGOING_KEPT_MS }
    val earlier = landedEarlier(outbox, users)
    outbox.removeAll { out -> earlier.any { it === out } }
    val landed = landedSend(outbox, newestUser, newestText, newestAt)
    val moved = landed != null && landed.anchored
    val waiting = outbox.filter { it.phase != OutgoingPhase.Failed }
    waiting.filterNot { it.anchored }.forEach { it.baseline = newestUser; it.anchored = true }
    if (landed == null) return
    outbox.remove(landed)
    if (moved) waiting.forEach { it.baseline = newestUser }
}

/**
 * The sends in [outbox] the history shows below its newest user message: [users] are its user
 * messages oldest first, and each send matches by text, once, one that came after its baseline
 * (any, for a send anchored before the history held one; for one not seen against a history yet,
 * one written no earlier than [landedSend] allows). One read can bring several turns at once (an
 * omp-native session is written only once its first turn ended), and [landedSend], which looks
 * only at the newest, would leave the earlier ones waiting for ever.
 */
internal fun landedEarlier(outbox: List<Outgoing>, users: List<ChatItem.User>): List<Outgoing> {
    if (users.size < 2) return emptyList()
    val below = users.subList(0, users.size - 1)
    val used = HashSet<Int>()
    return outbox.filter { send ->
        if (send.phase == OutgoingPhase.Failed) return@filter false
        val from = when {
            !send.anchored -> 0
            send.baseline == null -> 0
            else -> below.indexOfFirst { it.key == send.baseline }.takeIf { it >= 0 }?.plus(1) ?: return@filter false
        }
        val text = send.text.trim()
        val at = (from until below.size).firstOrNull { i ->
            val user = below[i]
            i !in used && user.text.trim() == text && (send.anchored || (user.timestamp ?: Long.MAX_VALUE) >= send.at - OUTGOING_KEPT_MS)
        } ?: return@filter false
        used += at
        true
    }
}

/**
 * The bubbles [pending] sends need that [outbox] lacks, in their phase: a memory made anew (a
 * reconnect, a restart) shows every send the draft keeps as not confirmed delivered.
 */
internal fun restoredBubbles(outbox: List<Outgoing>, pending: List<PendingSend>, nextId: () -> Long): List<Outgoing> =
    pending.filter { send -> outbox.none { it.record == send.id } }.map { send ->
        Outgoing(nextId(), send.text, send.at, send.files, send.id).apply {
            phase = if (send.state == PendingState.Failed) OutgoingPhase.Failed else OutgoingPhase.Unconfirmed
            session = send.session
        }
    }

/** The ids of [pending] sends whose bubble [outbox] no longer holds: the history showed them, or they were taken back. */
internal fun settledPending(outbox: List<Outgoing>, pending: List<PendingSend>): List<String> =
    pending.filter { send -> outbox.none { it.record == send.id } }.map { it.id }

/**
 * Whether [out]'s Retry goes to another session than it was written for: the pane runs [now], whatever
 * the composer is bound to meanwhile (it may already follow the new session). Unknown either way: no.
 */
internal fun retriesToNewSession(out: Outgoing, now: String?): Boolean =
    out.phase == OutgoingPhase.Failed && out.session != null && now != null && out.session != now

/**
 * The bubbles a fresh send of [text] takes the place of: the same text no answer confirmed, or refused.
 * The user sends it again (after Unlock, say), so it is one message: the new request replaces them,
 * never a ghost of the first beside it.
 */
internal fun replacedBy(outbox: List<Outgoing>, text: String): List<Outgoing> =
    outbox.filter { (it.phase == OutgoingPhase.Unconfirmed || it.phase == OutgoingPhase.Failed) && it.text == text }

/**
 * A controller taking over the bubbles of its draft's [mine] sends: each gets this controller's
 * actions ([failed] for a refused one, [unconfirmed] for one no answer confirmed), replacing any
 * a closed controller left. A send still Sending has nobody left to answer it: not confirmed.
 */
internal fun takeOverBubbles(outbox: List<Outgoing>, mine: Set<String>, failed: (Outgoing) -> Unit, unconfirmed: (Outgoing) -> Unit) {
    outbox.filter { it.record in mine }.forEach { out ->
        when (out.phase) {
            OutgoingPhase.Failed -> failed(out)
            OutgoingPhase.Sending, OutgoingPhase.Unconfirmed -> {
                out.phase = OutgoingPhase.Unconfirmed
                unconfirmed(out)
            }
            OutgoingPhase.Sent, OutgoingPhase.Queued -> {}
        }
    }
}
