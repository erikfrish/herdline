package io.github.erikfrish.herdline.ui.session

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.filled.KeyboardArrowUp
import io.github.erikfrish.herdline.ui.components.AppSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.ui.components.InfoSheet
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.ComposerCheck
import io.github.erikfrish.herdline.core.IngressProbe
import io.github.erikfrish.herdline.core.IngressQueued
import io.github.erikfrish.herdline.core.IngressSend
import io.github.erikfrish.herdline.core.QUEUE_STEERING
import io.github.erikfrish.herdline.core.REASON_UNSUPPORTED
import io.github.erikfrish.herdline.core.REASON_UNUSABLE
import io.github.erikfrish.herdline.core.TranscriptBlock
import io.github.erikfrish.herdline.core.TranscriptEntry
import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.core.TranscriptPage
import io.github.erikfrish.herdline.data.Draft
import io.github.erikfrish.herdline.data.SentRecord
import io.github.erikfrish.herdline.data.SentState

/*
 * Chat's Send through the OMP endpoint (core/Ingress.kt): the pure rules the
 * composer follows, and the pending-queue panel. The endpoint route never
 * types into the pane, so none of this touches the PTY receipt flow; only
 * IngressSend.Absent hands a Send back to it.
 */

/** Marks a sent record whose request went to the endpoint: Check asks OMP, not the pane. */
internal const val INGRESS_RECEIPT = "ingress:"

internal fun ingressReceipt(id: String): String = INGRESS_RECEIPT + id

/** The request id of an endpoint send, or null for a delivery typed into the pane. */
internal fun ingressId(sent: SentRecord?): String? =
    sent?.receipt?.takeIf { it.startsWith(INGRESS_RECEIPT) }?.removePrefix(INGRESS_RECEIPT)?.ifEmpty { null }

/**
 * Whether a delivery asks the endpoint first: Chat's Send and Steer to a
 * draft bound to a known OMP instance. Insert puts text in the box without
 * Enter, which only the pane can do, and Terminal keeps typing.
 */
internal fun endpointRoute(reading: Boolean, instance: TranscriptIdentity?, submit: Boolean, checkedPane: Boolean = false): Boolean =
    reading && submit && instance != null && !checkedPane

/**
 * Whether the pane's program [agent] goes by one of [names]. Herdr names
 * the program as it likes (the daemon's `display_agent`, never a fixed
 * string this build dictates), so every gate here compares them loosely,
 * as `Draft.binding` and `attachOffered` already do.
 * A case-strict compare instead dropped a live endpoint and left Send off
 * after images were staged.
 */
internal fun agentNamed(agent: String?, names: Set<String>): Boolean =
    names.any { agent.equals(it, ignoreCase = true) }

/**
 * The draft's sent record once the endpoint answered [outcome]. A refusal,
 * or no endpoint (the pane route then records its own), gives [before]
 * back: nothing left. Accepted is settled, since OMP holds it durably;
 * uncertain keeps the id, so Check can ask OMP for exactly that request,
 * and where the history ended at the tap ([historyFrom]), so the session
 * file can say it once the process that might hold it is gone.
 */
internal fun sentAfterIngress(outcome: IngressSend, before: SentRecord?, text: String, now: Long, historyFrom: Long? = null): SentRecord? =
    when (outcome) {
        is IngressSend.Accepted -> SentRecord(text, ingressReceipt(outcome.id), true, SentState.Confirmed, now, historyFrom = historyFrom)
        is IngressSend.Uncertain -> SentRecord(text, ingressReceipt(outcome.id), true, SentState.Uncertain, now, historyFrom = historyFrom)
        is IngressSend.Refused, IngressSend.Absent -> before
    }

/** What an endpoint send no answer confirmed comes to once the pane's agent is read again. */
internal enum class UnconfirmedFate {
    /** The instance it went to still runs: only its own record can tell (Check). */
    Alive,

    /** The session file shows it: delivered. */
    Landed,

    /** The process that might have held it is gone and its session never got it: not sent. */
    NotSent,

    /** Nothing reads the pane's agent, or its history could not be read: still unknown. */
    Unknown,
}

/**
 * The fate of [sent], sent to [bound], now that the pane runs [now]. Only the
 * process it went to could still hold it in a queue: while that one runs it stays
 * [UnconfirmedFate.Alive]. Once it is gone, what it took is in its session file or
 * nowhere: the same session resumed is read from where the history ended at the tap
 * ([page], read after [SentRecord.historyFrom]); another session in the pane never
 * had it, so the send is to be made again there.
 */
internal fun unconfirmedFate(sent: SentRecord, bound: TranscriptIdentity?, now: TranscriptIdentity?, page: TranscriptPage?): UnconfirmedFate {
    if (bound == null || now == null) return UnconfirmedFate.Unknown
    if (now == bound) return UnconfirmedFate.Alive
    if (now.path != bound.path) return UnconfirmedFate.NotSent
    val from = sent.historyFrom ?: return UnconfirmedFate.Unknown
    if (page == null || page.reset || page.identity != now || page.start > from) return UnconfirmedFate.Unknown
    return when {
        io.github.erikfrish.herdline.ui.chat.ptyTurnLanded(page, now, from, sent.text) -> UnconfirmedFate.Landed
        // Only a read to the file's end can say it is not there.
        page.end < page.size -> UnconfirmedFate.Unknown
        else -> UnconfirmedFate.NotSent
    }
}

/** What a Chat send's bubble, and the editor it left, do once the endpoint answered (see [bubbleAfter]). */
internal enum class BubbleStep {
    /** The agent took it: the bubble says Sent until the history shows it. */
    Sent,

    /** It waits in the agent's queue, which shows it with Withdraw: no bubble says it twice. */
    Unsend,

    /** Refused, nothing left: the bubble stays with Retry and Edit. */
    Failed,

    /** No endpoint after all: the text goes back into the empty editor and is typed into the pane from there. */
    TypeIn,

    /** No endpoint, but the user wrote meanwhile: the bubble stays failed with Edit only (Retry would ask the same endpoint). */
    FailedNoRetry,

    /** Doubt: the text goes back into an empty editor, held for Check and Unlock; the bubble waits for the history. */
    Doubt,
}

/**
 * The step for a Chat send's [outcome]: [typed] when it goes to the pane instead (no endpoint),
 * [editorFree] when the editor it left is still empty, [queuedHere] when the agent's queue lists it.
 */
internal fun bubbleAfter(outcome: IngressSend, typed: Boolean, editorFree: Boolean, queuedHere: Boolean): BubbleStep = when {
    outcome is IngressSend.Accepted -> if (queuedHere) BubbleStep.Unsend else BubbleStep.Sent
    typed -> if (editorFree) BubbleStep.TypeIn else BubbleStep.FailedNoRetry
    outcome is IngressSend.Refused -> BubbleStep.Failed
    else -> BubbleStep.Doubt
}

/** What Check on an uncertain endpoint send learned from OMP's own record. */
internal sealed interface IngressCheck {
    data object Accepted : IngressCheck
    data class Refused(val reason: String) : IngressCheck

    /** No record, a pending one, or no answer: still possibly queued, so nothing changes. */
    data object Unknown : IngressCheck
}

internal fun ingressChecked(result: Result<IngressSend>): IngressCheck =
    when (val found = result.getOrNull()) {
        is IngressSend.Accepted -> IngressCheck.Accepted
        is IngressSend.Refused -> IngressCheck.Refused(found.reason)
        is IngressSend.Uncertain, IngressSend.Absent, null -> IngressCheck.Unknown
    }

/**
 * A probe of the endpoint, and the instance it was taken for. [askedWorking]: Herdr already read
 * the pane working when this read was asked, so its idle is OMP's own answer in this state, not a
 * read from before the turn (an OMP whose turn ended while a background job keeps Herdr's status
 * working reads idle, and takes a new prompt).
 */
internal data class ProbeRead(val instance: TranscriptIdentity, val probe: IngressProbe, val askedWorking: Boolean = false)

/** [read]'s probe only while the draft is still bound to the instance it described. */
internal fun probeFor(read: ProbeRead?, instance: TranscriptIdentity?): IngressProbe? =
    read?.takeIf { instance != null && it.instance == instance }?.probe

/** A proved pane route: absence, or an explicit choice for this unsupported endpoint. */
internal fun confirmedPaneRoute(probe: IngressProbe?, checkedPane: Boolean): Boolean =
    probe == IngressProbe.Absent || (checkedPane && probe is IngressProbe.Unsupported)

/**
 * A pane route is selected explicitly for this stock OMP instance, never as a send-error fallback.
 * [endpointExpected]: Chat's draft is bound to an instance of a program with an endpoint; until its
 * first probe answers, Send goes on the endpoint's own answer instead of waiting for the probe (or
 * the pane's check, which does not speak for the endpoint): only a real refusal holds it.
 */
internal fun composerSendGate(reading: Boolean, probe: IngressProbe?, pane: ComposerCheck.Gate?, checkedPane: Boolean = false, endpointExpected: Boolean = false): ComposerCheck.Gate? {
    if (!reading || checkedPane && probe is IngressProbe.Unsupported) return pane
    return when (probe) {
        is IngressProbe.Live -> ENDPOINT_READY
        is IngressProbe.Unsupported -> ENDPOINT_UNSUPPORTED
        is IngressProbe.Unusable -> when (probe.reason) {
            "needs_server" -> ENDPOINT_NEEDS_SERVER
            "server_discovery" -> ENDPOINT_SERVER_DISCOVERY
            else -> ENDPOINT_UNUSABLE
        }
        null -> if (endpointExpected && !checkedPane) ENDPOINT_READY else pane
        IngressProbe.Absent -> pane
    }
}

private val ENDPOINT_READY = ComposerCheck.Gate(true, null)
private val ENDPOINT_UNSUPPORTED = ComposerCheck.Gate(false, REASON_UNSUPPORTED)
private val ENDPOINT_UNUSABLE = ComposerCheck.Gate(false, REASON_UNUSABLE)
private val ENDPOINT_NEEDS_SERVER = ComposerCheck.Gate(false, "needs_server")
private val ENDPOINT_SERVER_DISCOVERY = ComposerCheck.Gate(false, "server_discovery")

/** What the queue panel shows. */
internal sealed interface QueuePanel {
    data object Hidden : QueuePanel
    data class Unsupported(val missing: String) : QueuePanel
    data class Unusable(val reason: String) : QueuePanel
    data class Queue(val entries: List<IngressQueued>) : QueuePanel
}

/**
 * The panel for [probe]. An instance without an endpoint shows nothing:
 * Chat then types into the pane as before. One that has the extension and
 * cannot use it says so, in different words for missing OMP hooks than for
 * an endpoint that failed its checks.
 */
internal fun queuePanel(probe: IngressProbe?): QueuePanel = when (probe) {
    null, IngressProbe.Absent -> QueuePanel.Hidden
    is IngressProbe.Unsupported -> QueuePanel.Unsupported(probe.missing.joinToString(", "))
    is IngressProbe.Unusable -> QueuePanel.Unusable(probe.reason)
    is IngressProbe.Live -> if (probe.state.queued.isEmpty()) QueuePanel.Hidden else QueuePanel.Queue(probe.state.queued)
}

/**
 * [panel] without the sends of [draft] the session's [history] already shows: a user message
 * with the send's very text past where the history ended as it left ([QueuedSend.after]). The
 * endpoint lists a steer until it saw that message end, and is read only every few seconds;
 * the history says it arrived first, so the queue no longer shows it over the reply.
 */
internal fun withoutDelivered(panel: QueuePanel, draft: Draft, history: List<TranscriptEntry>?): QueuePanel {
    if (panel !is QueuePanel.Queue || history.isNullOrEmpty()) return panel
    val left = panel.entries.filterNot { entry ->
        val sent = entry.requestId?.let(draft.queued::get) ?: return@filterNot false
        val after = sent.after ?: return@filterNot false
        val text = sent.text?.trim()?.takeIf { it.isNotEmpty() } ?: return@filterNot false
        history.any { it.role == "user" && it.offset >= after && it.blocks.filterIsInstance<TranscriptBlock.Text>().joinToString("\n") { b -> b.text }.trim() == text }
    }
    return if (left.isEmpty()) QueuePanel.Hidden else if (left.size == panel.entries.size) panel else QueuePanel.Queue(left)
}

/**
 * Whether an OMP pane's endpoint-only controls (an image Steer, a Chat
 * questionnaire answer) are unavailable because [probe] read no usable
 * control endpoint: none published, or one on an OMP without the control
 * hooks no public release offers yet (docs/decisions.md). Where it holds,
 * the missing control says so rather than vanish without a reason.
 */
internal fun ompControlMissing(agent: String?, probe: IngressProbe?): Boolean =
    agent.equals("omp", ignoreCase = true) && (probe == IngressProbe.Absent || probe is IngressProbe.Unsupported)

/**
 * Whether the composer's notice of [cause] says what [panel] says: one unusable endpoint, named
 * by a Send refused for it or by Send's precheck. A server the session does not run, or one that
 * can't be told apart, is that same cause only by name; any other failed check is the general
 * [REASON_UNUSABLE], whatever the check was.
 */
internal fun sameCause(panel: QueuePanel, cause: String?): Boolean =
    panel is QueuePanel.Unusable && cause != null &&
        if (panel.reason in SERVER_CAUSES) cause == panel.reason else cause == REASON_UNUSABLE

/**
 * The code the composer's notice says of Send's block: a refused Send's [refusal], else Send's
 * [precheck] with no Send at all; null while the slot [shown] says something else first.
 */
internal fun noticeCause(refusal: String?, precheck: String?, shown: String?): String? =
    (refusal ?: precheck)?.takeIf { it == shown }

/** [panel] beside the composer's notice of [cause]: one cause is said once, in the notice. */
internal fun besideNotice(panel: QueuePanel, cause: String?): QueuePanel =
    if (sameCause(panel, cause)) QueuePanel.Hidden else panel

/**
 * The notice's words for [cause] beside [panel], the more specific of the two: for a missing or
 * untrusted server Send's own, which also say nothing was sent; for any other unusable endpoint
 * the panel's, which name the check that failed (its reason, the format argument).
 */
@StringRes
internal fun causeRes(cause: String, panel: QueuePanel): Int =
    if (cause == REASON_UNUSABLE && panel is QueuePanel.Unusable && sameCause(panel, cause)) unusableRes(panel.reason) else reasonRes(cause)

/** The unusable-endpoint causes both the panel and the notice name in their own words. */
private val SERVER_CAUSES = setOf("needs_server", "server_discovery")

/**
 * The panel for a program whose server lists no waiting steer (Kilo): [probe]'s own, except that
 * while it reads session [session] at work, the steers this app recorded as waiting there show,
 * by the text each carried. Nothing else is guessed: an idle read shows none, since nothing
 * waits behind no turn (kilo prompt-queue.ts:86-107, 273-286), and [queueSettled] then drops them.
 */
internal fun unlistedQueuePanel(probe: IngressProbe?, draft: Draft, session: String?): QueuePanel {
    if (probe !is IngressProbe.Live || probe.state.idle || session == null) return queuePanel(probe)
    val waiting = draft.waitingSteers(session).map { (id, send) -> IngressQueued(id, send.text.orEmpty(), QUEUE_STEERING) }
    return if (waiting.isEmpty()) QueuePanel.Hidden else QueuePanel.Queue(waiting)
}

/**
 * [draft] after [probe]'s read, else null when nothing changes; [editor] is the text typed now.
 * A send whose withdraw got no answer ([io.github.erikfrish.herdline.data.QueuedSend.withdrawDoubt])
 * and whose chip goes without a retry may have been taken back by that withdraw: its text and
 * files come back after [editor], unsent. Losing them is worse than a duplicate. Its chip goes
 * when the server's listed queue no longer holds it, or, where the server lists none ([unlisted],
 * Kilo), when session [session] reads idle, which also ends every other steer recorded there.
 */
internal fun queueSettled(probe: IngressProbe?, draft: Draft, unlisted: Boolean, session: String?, editor: String): Draft? {
    if (probe !is IngressProbe.Live) return null
    val gone = if (unlisted) {
        if (!probe.state.idle || session == null) return null
        draft.waitingSteers(session).map { it.first }
    } else {
        val listed = probe.state.queued.mapNotNullTo(HashSet()) { it.requestId }
        draft.queued.keys.filter { it !in listed }
    }
    val doubted = gone.filter { draft.queued[it]?.withdrawDoubt == true }
    val restored = doubted.fold(draft.copy(text = editor)) { d, id -> d.withdrawn(id, d.text) }
    val settled = (if (doubted.isEmpty()) draft else restored).steersLeft(gone)
    return settled.takeIf { it != draft }
}

/**
 * Only a request this app sent carries an id OMP can withdraw; one queued
 * at the desktop is withdrawn there. One withdraw at a time.
 */
internal fun withdrawEnabled(entry: IngressQueued, withdrawing: String?): Boolean =
    entry.requestId != null && withdrawing == null

/**
 * Whether [probe]'s endpoint can take a queued send back: one on the basic
 * profile lists the steers it sent, but OMP gives it no withdraw.
 */
internal fun withdrawOffered(probe: IngressProbe?): Boolean = (probe as? IngressProbe.Live)?.basic == null

/**
 * Whether a withdraw may start: the request comes back into the editor, so
 * the editor must be empty, with nothing on its way. Otherwise it is
 * refused before the queue is touched, and the request stays queued.
 */
internal fun withdrawRestorable(editor: String, busy: Boolean): Boolean = editor.isEmpty() && !busy

/**
 * The words for an unusable endpoint: a server the session needs and does
 * not run, one whose registration could not be trusted (two registrations
 * for one process, or a directory or file with loose permissions, as
 * herdr-core's discovery reports them), a host without socat, each in its
 * own terms; any other check that failed in the general ones.
 */
@StringRes
internal fun unusableRes(reason: String): Int = when (reason) {
    "needs_server" -> R.string.ingress_needs_server
    "server_discovery", "many", "dir", "sidecar" -> R.string.ingress_server_discovery
    "socat" -> R.string.ingress_socat
    else -> R.string.ingress_unusable
}

/**
 * OMP's queue for the instance Chat reads, its own block above the
 * composer's notice. The persisted "Steering" label on a sent message is
 * history; this is what is waiting now.
 */
@Composable
internal fun IngressQueuePanel(
    panel: QueuePanel,
    withdrawing: String?,
    @StringRes note: Int?,
    /** Takes a queued send back into the editor; null where the endpoint has no withdraw. */
    onWithdraw: ((IngressQueued) -> Unit)?,
    /** Steers a queued follow-up into the running turn; null where the runtime has no such verb. */
    onPromote: ((IngressQueued) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val error = MaterialTheme.colorScheme.error
    val noteText: @Composable () -> Unit = {
        when {
            note != null -> Text(stringResource(note), style = MaterialTheme.typography.bodySmall, color = error, modifier = Modifier.testTag("ingress:note"))
            // A Withdraw or Steer under way: greyed buttons alone would read as a tap that did nothing.
            withdrawing != null -> Text(stringResource(R.string.ingress_queue_asking), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("ingress:asking"))
        }
    }
    when (panel) {
        QueuePanel.Hidden -> Column(modifier) { noteText() }
        is QueuePanel.Unsupported -> UnsupportedEndpoint(panel.missing, modifier)
        // The composer's restart line says this one quietly.
        is QueuePanel.Unusable -> if (panel.reason == SESSION_MOVED) Column(modifier) { noteText() } else Text(
            stringResource(unusableRes(panel.reason), panel.reason),
            style = MaterialTheme.typography.bodySmall,
            color = error,
            modifier = modifier.padding(bottom = 4.dp).testTag("ingress:unusable"),
        )
        is QueuePanel.Queue -> {
            var open by remember { mutableStateOf(false) }
            Column(modifier.fillMaxWidth().padding(bottom = 4.dp).testTag("ingress:queue")) {
                // One compact bar however many wait: the list lives in the sheet, never crowding the chat.
                val first = panel.entries.first().text.ifEmpty { stringResource(R.string.ingress_queue_no_text) }
                val openLabel = stringResource(R.string.ingress_queue_open, panel.entries.size)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable(onClickLabel = openLabel) { open = true }
                        .testTag("ingress:queue_bar"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.ingress_queue_bar, panel.entries.size), style = MaterialTheme.typography.labelMedium)
                    Text(
                        first,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Default.KeyboardArrowUp, null)
                }
                noteText()
            }
            if (open) {
                AppSheet(stringResource(R.string.ingress_queue_title), onDismiss = { open = false }, closeTag = "ingress:queue_close") {
                    Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp)) {
                        panel.entries.forEach { entry ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        stringResource(if (entry.steering) R.string.ingress_promote else R.string.ingress_queue_kind_queue),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                    Text(
                                        entry.text.ifEmpty { stringResource(R.string.ingress_queue_no_text) },
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (entry.requestId == null) {
                                    Text(stringResource(R.string.ingress_queue_desktop), style = MaterialTheme.typography.labelSmall)
                                } else {
                                    if (onPromote != null && !entry.steering) {
                                        TextButton(
                                            onClick = { onPromote(entry) },
                                            enabled = withdrawEnabled(entry, withdrawing),
                                            modifier = Modifier.heightIn(min = 48.dp).testTag("ingress:promote"),
                                        ) { Text(stringResource(R.string.ingress_promote)) }
                                    }
                                    if (onWithdraw != null) {
                                        TextButton(
                                            onClick = { onWithdraw(entry) },
                                            enabled = withdrawEnabled(entry, withdrawing),
                                            modifier = Modifier.heightIn(min = 48.dp).testTag("ingress:withdraw"),
                                        ) { Text(stringResource(R.string.ingress_withdraw)) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The refusal stays visible; the unbounded host diagnostic belongs in a scrollable dialog. */
@Composable
private fun UnsupportedEndpoint(missing: String, modifier: Modifier) {
    var details by remember(missing) { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().padding(bottom = 4.dp).testTag("ingress:unsupported"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.ingress_unsupported_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = { details = true },
            modifier = Modifier.heightIn(min = 48.dp).testTag("ingress:details"),
        ) { Text(stringResource(R.string.ingress_details)) }
    }
    if (details) {
        InfoSheet(
            stringResource(R.string.ingress_details_title),
            onDismiss = { details = false },
            closeTag = "ingress:details_close",
        ) {
            Text(
                stringResource(R.string.ingress_unsupported, missing),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("ingress:diagnostic"),
            )
        }
    }
}
