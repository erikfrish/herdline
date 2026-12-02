package io.github.erikfrish.herdline.ui.session

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import io.github.erikfrish.herdline.ui.components.glide
import io.github.erikfrish.herdline.ui.components.jelly
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.components.motionSpec
import io.github.erikfrish.herdline.ui.components.rememberTick
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import kotlinx.coroutines.coroutineScope
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.content.res.Configuration
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.shape.RoundedCornerShape
import io.github.erikfrish.herdline.ui.glass.GlassMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.ui.inbox.hostLabels
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.AttachmentKind
import io.github.erikfrish.herdline.core.Harness
import io.github.erikfrish.herdline.core.HarnessKey
import io.github.erikfrish.herdline.core.isChatAgent
import io.github.erikfrish.herdline.core.ComposerCheck
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.IngressProbe
import io.github.erikfrish.herdline.core.IngressQueued
import io.github.erikfrish.herdline.core.IngressSend
import io.github.erikfrish.herdline.core.REASON_UNSUPPORTED
import io.github.erikfrish.herdline.core.REASON_UNUSABLE
import io.github.erikfrish.herdline.core.RenderFrame
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Viewport
import io.github.erikfrish.herdline.core.TranscriptRead
import io.github.erikfrish.herdline.core.transcriptRequest
import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.core.TranscriptPage
import io.github.erikfrish.herdline.data.AttachConsent
import io.github.erikfrish.herdline.data.Backend
import io.github.erikfrish.herdline.data.ComposerAction
import io.github.erikfrish.herdline.data.ComposerMenu
import io.github.erikfrish.herdline.data.Binding
import io.github.erikfrish.herdline.data.Draft
import io.github.erikfrish.herdline.data.DraftKey
import io.github.erikfrish.herdline.data.DraftStore
import io.github.erikfrish.herdline.data.SentRecord
import io.github.erikfrish.herdline.data.SentState
import io.github.erikfrish.herdline.data.InstanceRead
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.ui.components.ConfirmDialog
import io.github.erikfrish.herdline.ui.glass.GlassAlertDialog
import io.github.erikfrish.herdline.ui.chat.ChatColors
import io.github.erikfrish.herdline.ui.chat.ChatType
import io.github.erikfrish.herdline.ui.chat.chatColors
import io.github.erikfrish.herdline.ui.chat.tsp.NoTspView
import io.github.erikfrish.herdline.ui.chat.tsp.OmpControlBar
import io.github.erikfrish.herdline.ui.chat.tsp.OmpModelSheet
import io.github.erikfrish.herdline.ui.chat.replyCost
import io.github.erikfrish.herdline.ui.chat.sessionCost
import io.github.erikfrish.herdline.ui.chat.tsp.TspBarParts
import io.github.erikfrish.herdline.ui.chat.tsp.rememberTspColors
import io.github.erikfrish.herdline.ui.chat.tsp.tspComposer
import io.github.erikfrish.herdline.ui.chat.historyEnd
import io.github.erikfrish.herdline.ui.chat.ptyTurnLanded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateMapOf
import io.github.erikfrish.herdline.core.AttachmentStager
import io.github.erikfrish.herdline.core.Staging
import io.github.erikfrish.herdline.data.AttachmentsState
import io.github.erikfrish.herdline.data.DraftAttachment
import io.github.erikfrish.herdline.data.MAX_ATTACHMENTS
import io.github.erikfrish.herdline.data.attachmentsState
import kotlin.math.ceil
import java.util.UUID

/**
 * A delivery handed to the daemon and not yet settled, with the IDs of the
 * files it carried. [watched] (P1): Chat typed this into an agent's pane to
 * send it, so the read receipt makes it [SentState.InPane], not Sent;
 * [historyFrom] is where that session's history ended before it went, null
 * when unread.
 */
private data class Pending(
    val receipt: String, val text: String, val submit: Boolean, val connection: Connection, val attachments: Set<String> = emptySet(),
    val watched: Boolean = false, val historyFrom: Long? = null, val to: String? = null,
    val submittedText: String? = null, val submittedImages: Int? = null,
)

/**
 * The draft's sent record once `deliver` returned [outcome]: [before] again
 * only when nothing left, so Send stays held until Unlock whenever the text
 * may be in the pane. [to] is the destination's name at the tap (TC-RCPT-3).
 */
internal fun sentAfter(outcome: Connection.Delivery, before: SentRecord?, text: String, submit: Boolean, now: Long, to: String? = null): SentRecord? =
    when (outcome) {
        is Connection.Delivery.Queued -> SentRecord(text, outcome.receipt, submit, SentState.Queued, now, to = to)
        is Connection.Delivery.Refused -> before
        is Connection.Delivery.Uncertain -> SentRecord(text, "", submit, SentState.Uncertain, now, to = to)
    }

/**
 * The record an answered receipt leaves. A watched send (P1) waits
 * [SentState.InPane] for its turn in the history. Any other is only
 * [SentState.Handed]: Herdr answers the receipt with success also when it
 * dropped the write (TC-RCPT), so it is never reported as delivered. [to]
 * is the destination's name captured at the tap.
 */
internal fun answeredRecord(
    text: String, receipt: String, submit: Boolean, watched: Boolean, historyFrom: Long?, now: Long, to: String? = null,
): SentRecord =
    if (watched) {
        SentRecord(text, receipt, submit, SentState.InPane, now, historyFrom = historyFrom, to = to)
    } else {
        SentRecord(text, receipt, submit, SentState.Handed, now, to = to)
    }

/** The editor once the delivery of [sent] is answered: empty, unless the user changed it meanwhile. */
internal fun editorAfterAnswer(editor: String, sent: String): String = if (editor == sent) "" else editor

/**
 * The draft a confirmed receipt for [text] leaves. A watched send (P1) keeps
 * the editor and its files. An unwatched one is [SentState.Handed]: only now
 * does the text leave the editor (Reuse brings it back), and the files in
 * [carried] leave with it; their host copies stay for OMP to read and go
 * with the seven-day sweep.
 */
internal fun answeredDraft(
    draft: Draft, editor: String, text: String, receipt: String, submit: Boolean, watched: Boolean,
    historyFrom: Long?, carried: Set<String>, now: Long, to: String? = null,
): Draft {
    val sent = answeredRecord(text, receipt, submit, watched, historyFrom, now, to)
    if (watched) return draft.copy(sent = sent)
    val kept = editorAfterAnswer(editor, text)
    return draft.copy(
        text = kept, selectionStart = kept.length, selectionEnd = kept.length, sent = sent,
        attachments = draft.attachments.filterNot { it.id in carried },
    )
}

/** How long the notice slot speaks of [sent]: [HANDED_NOTICE_MS] for Handed, [SENT_NOTICE_MS] for a proven Confirmed, else null. */
private fun sentNoticeWindow(sent: SentRecord?): Long? = when (sent?.state) {
    SentState.Handed -> HANDED_NOTICE_MS
    SentState.Confirmed -> SENT_NOTICE_MS
    else -> null
}

/**
 * What is left at [now] of [sent]'s notice window, counted from its stored
 * answer time, so also across a return or a restart; null when [sent] has
 * none. An answer time ahead of [now] (the wall clock stepped back) counts
 * from [now], so the window never outlasts its length (TC-RCPT S1).
 */
internal fun sentNoticeLeft(sent: SentRecord?, now: Long): Long? =
    sentNoticeWindow(sent)?.let { window -> (minOf(sent!!.at, now) + window - now).coerceAtLeast(0) }

/**
 * Returns once [sent]'s notice window is over. It reads [clock] once and
 * waits the rest with [sleep], `delay` on the monotonic clock: a wall clock
 * stepping back meanwhile cannot keep the notice up (TC-RCPT S1).
 */
internal suspend fun awaitSentNoticeEnd(
    sent: SentRecord?,
    clock: () -> Long = System::currentTimeMillis,
    sleep: suspend (Long) -> Unit = { delay(it) },
) {
    sentNoticeLeft(sent, clock())?.let { sleep(it) }
}

/** Reads the bound send's history until its turn lands or the existing watch ends. Never sends input. */
internal suspend fun awaitPtyTurn(
    sent: SentRecord,
    instance: TranscriptIdentity,
    read: suspend (Long) -> TranscriptPage?,
    working: () -> Boolean,
    clock: () -> Long = System::currentTimeMillis,
    sleep: suspend (Long) -> Unit = { delay(it) },
): Boolean {
    val from = sent.historyFrom ?: return false
    var cursor = from
    var until = sent.at + PTY_TURN_WATCH_MS
    do {
        val page = read(cursor)
        if (page != null) {
            if (page.reset || page.identity != instance || page.end < page.start) return false
            if (ptyTurnLanded(page, instance, from, sent.submittedText ?: sent.text, sent.submittedImages ?: 0)) return true
            cursor = maxOf(cursor, page.end)
        }
        sleep(PTY_TURN_POLL_MS)
        val now = clock()
        until = ptyWatchDeadline(until, working(), now, PTY_TURN_WATCH_MS)
    } while (now < until)
    return false
}

/** The native attach::with_files body, before OMP expands image chip markers. */
internal fun ptySubmittedBody(text: String, files: List<io.github.erikfrish.herdline.core.Attachment>): String = buildString {
    append(text)
    files.filter { it.kind == io.github.erikfrish.herdline.core.AttachmentKind.FILE }.forEach { file ->
        if (isNotEmpty() && !last().isWhitespace()) append(' ')
        append("@\"").append(file.path).append('"')
    }
}

/** Whether the slot shows [sent]'s notice and its Reuse: while its window is [live] and [editor] is empty. */
internal fun sentNoticeShown(sent: SentRecord?, editor: String, live: Boolean): Boolean =
    live && editor.isEmpty() && sentNoticeWindow(sent) != null

/**
 * The words of [sent]'s notice: only a proven delivery says Sent. Handed
 * comes only from a Chat Insert or Append: a Chat Send is always watched.
 */
internal fun sentNoticeText(sent: SentRecord): Int =
    if (sent.state == SentState.Handed) R.string.composer_handed_insert else R.string.composer_sent_to

/** Whether [sent]'s notice offers Check before Reuse: a Handed one asks the user to look at the terminal (TC-RCPT N5). */
internal fun sentNoticeChecks(sent: SentRecord): Boolean = sent.state == SentState.Handed

/**
 * The pane [sent]'s notice names: the name captured at the tap, so a closed
 * or renamed pane is still named as it was (TC-RCPT-3); [live] only for a
 * record that never captured it.
 */
internal fun sentNoticeName(sent: SentRecord, live: String): String = sent.to ?: live

/**
 * Runs [call] only once [writeAhead] stored the unconfirmed record on disk.
 * A failed write calls nothing and answers [refused]: nothing was sent.
 * Send, Steer's paste and Steer's Enter all go through it.
 */
internal inline fun <T> afterWriteAhead(writeAhead: () -> Boolean, refused: T, call: () -> T): T =
    if (writeAhead()) call() else refused

/** The refusal of a delivery whose write-ahead record could not be stored. */
internal const val WRITE_AHEAD_FAILED = "write_ahead_failed"

/** Image steering needs a live, working endpoint whose runtime takes a steer (OMP's, Codex's daemon, OpenCode's server); the PTY route is text-only. */
internal fun endpointSteerReady(reading: Boolean, instance: io.github.erikfrish.herdline.core.TranscriptIdentity?, probe: IngressProbe?): Boolean =
    reading && agentNamed(instance?.agent, Harness.steerAgents) && probe is IngressProbe.Live && !probe.state.idle

/**
 * Whether Chat's Send queues behind the running turn: a program whose
 * runtime has that verb, read live and working. The button then says
 * Queue before the tap; Auto never becomes a queue on the host.
 */
internal fun sendQueues(reading: Boolean, instance: io.github.erikfrish.herdline.core.TranscriptIdentity?, probe: IngressProbe?): Boolean =
    reading && agentNamed(instance?.agent, Harness.queueAgents) && probe is IngressProbe.Live && !probe.state.idle

/**
 * The refusal code an endpoint send shows: a route that needs its server,
 * or whose server could not be told apart, in its own words; any other
 * unusable route in the general ones.
 */
internal fun ingressRefusalCode(outcome: IngressSend.Refused): String =
    when (outcome.detail) {
        "needs_server", "server_discovery" -> outcome.detail.takeIf { outcome.reason == REASON_UNUSABLE } ?: outcome.reason
        else -> outcome.reason
    }

/** The generic unsafe-route result describes its link, not a delivery receipt. */
internal data class ComposerRefusal(val code: String, val link: Connection? = null) {
    fun on(current: Connection): String? = code.takeIf { link == null || link === current }

    companion object {
        fun endpoint(outcome: IngressSend.Refused, from: Connection, current: Connection): ComposerRefusal? {
            val code = ingressRefusalCode(outcome)
            return if (code != REASON_UNUSABLE) ComposerRefusal(code) else if (from === current) ComposerRefusal(code, from) else null
        }
    }
}

/**
 * The draft after an edit to [text] with the selection [start]..[end], or
 * null while the draft is frozen: while a delivery is [sending] or awaits
 * its answer, or its record is unsettled. A late IME commit after the tap
 * then changes nothing, so the attempted text stays exactly as it left.
 * A change to the text, not a cursor move, takes in the Unlocked notice.
 */
internal fun editedDraft(draft: Draft, sending: Boolean, text: String, start: Int, end: Int): Draft? =
    if (sending || draft.unsettled) null
    else draft.copy(text = text, selectionStart = start, selectionEnd = end).let { if (text != draft.text) acknowledged(it) else it }

/**
 * The editor with [clip] put in place of its selection, the cursor after it;
 * null while [held] or when there is nothing to paste. The composer's paste
 * only ever edits the local draft: nothing goes to the pane.
 */
internal fun pasteInto(value: TextFieldValue, clip: String, held: Boolean): TextFieldValue? {
    if (held || clip.isEmpty()) return null
    val start = value.selection.min
    val text = value.text.replaceRange(start, value.selection.max, clip)
    return TextFieldValue(text, TextRange(start + clip.length))
}

/**
 * Whether moving a draft onto another pane is refused: its source is busy
 * ([sourceBusy]: sending, awaiting an answer or unsettled), or the target's
 * stored draft is unsettled. Either text may already be in its pane, so
 * neither may be cleared, overwritten or extended.
 */
internal fun moveRefused(sourceBusy: Boolean, target: Draft?): Boolean = sourceBusy || target?.unsettled == true

/** What a draft shown on another pane offers in place of Move here (lab.8.1 audit R5, R6). */
internal enum class MoveHereOffer {
    Offered,
    /** The draft was unlocked and may already be in its own pane: ask first. */
    ConfirmUnlocked,
    /** The viewed pane's own delivery is unconfirmed: say so, offer nothing. */
    TargetHeld,
    /** The source is mid-delivery: nothing to offer for that moment. */
    Hidden,
}

/** [moveRefused] with its reason, and the confirmation unlocked text needs. */
internal fun moveHereOffer(sourceBusy: Boolean, target: Draft?, sourceUnlocked: Boolean): MoveHereOffer = when {
    target?.unsettled == true -> MoveHereOffer.TargetHeld
    moveRefused(sourceBusy, target) -> MoveHereOffer.Hidden
    sourceUnlocked -> MoveHereOffer.ConfirmUnlocked
    else -> MoveHereOffer.Offered
}

/**
 * [draft] released by Unlock: the pane may take a delivery again, the
 * attempted text stays in the editor and the record remembers that the
 * attempt may have landed. Nothing is sent.
 */
internal fun unlocked(draft: Draft): Draft =
    draft.sent?.takeIf { draft.unsettled }?.let { draft.copy(sent = it.copy(state = SentState.Unlocked)) } ?: draft

/**
 * Whether the composer still says an unlocked attempt may be in the pane:
 * until the user edits the text or dismisses it, or the next delivery
 * replaces the record (lab.8.1 QA U-notice).
 */
internal fun unlockedNoticeShown(draft: Draft): Boolean =
    draft.sent?.let { it.state == SentState.Unlocked && !it.acknowledged } == true

/** [draft] with the Unlocked notice taken in; nothing else changes and nothing is sent. */
internal fun acknowledged(draft: Draft): Draft =
    draft.sent?.takeIf { unlockedNoticeShown(draft) }?.let { draft.copy(sent = it.copy(acknowledged = true)) } ?: draft

/** What [moveDraft] did. */
internal sealed interface MoveOutcome {
    /** Refused before any write: the source or the target is held. */
    data object Refused : MoveOutcome

    /** The target holds text of its own: the user picks Replace or Append. */
    data object Conflict : MoveOutcome

    /** Nothing to move onto a pane with text: nothing changes. */
    data object Unchanged : MoveOutcome

    /** Nothing to move onto an empty pane: only the composer follows. */
    data object Followed : MoveOutcome

    /** Written onto the target; [source] is the source's stored, emptied draft. */
    data class Moved(val source: Draft) : MoveOutcome
}

/**
 * Moves [source], the draft of [from], onto [to] as [resolution] says, bound
 * to that pane as it is now ([current], [currentAgent]). A held source
 * ([sourceBusy] or unsettled) or a held target is refused before anything
 * is written; otherwise the target is written first, then the source is
 * emptied, so the text is never only in memory.
 */
internal fun moveDraft(
    store: DraftStore,
    from: DraftKey,
    source: Draft,
    sourceBusy: Boolean,
    to: DraftKey,
    current: String?,
    currentAgent: String?,
    resolution: MoveResolution,
    now: Long,
): MoveOutcome {
    val target = store.get(to)
    if (moveRefused(sourceBusy || source.unsettled, target)) return MoveOutcome.Refused
    if (resolution == MoveResolution.Ask && !source.blank && target?.blank == false) {
        return MoveOutcome.Conflict
    }
    val moved = when (resolution) {
        MoveResolution.Replace -> source.replacedOnto(target, current, currentAgent, now)
        MoveResolution.Append -> source.appendedOnto(target, current, currentAgent, now)
        MoveResolution.Ask -> source.movedOnto(target, current, currentAgent, now) ?: return MoveOutcome.Unchanged
    }
    if (source.blank && resolution == MoveResolution.Ask) return MoveOutcome.Followed
    store.put(to, moved)
    // The source's stored draft is emptied only after it was moved.
    val emptied = source.copy(text = "", selectionStart = 0, selectionEnd = 0, updatedAt = now, attachments = emptyList())
    store.put(from, emptied)
    return MoveOutcome.Moved(emptied)
}

/** Refusal of a move while the source or the target delivery is unsettled. */
internal const val MOVE_UNSETTLED = "move_unsettled"

/** Refusal of a move onto a pane whose own last delivery is unsettled. */
internal const val MOVE_TARGET_HELD = "move_target_held"

/**
 * The composer's vertical budget, in dp. A landscape phone with the keyboard
 * up leaves the session about 150 dp, and the regular composer took 126 of
 * them (L1, lab.7.3 J2). There the field holds one line and scrolls inside,
 * the paddings shrink, and a notice shares the field's top line with the
 * To-line (the notice first, never cut for it) while its actions sit in the
 * band beside Send. So a notice costs no height, also at a large font scale
 * (lab.8 J2 at 1.3). Every tap target stays 48 dp; nothing hides: the
 * notice, the To-line, Send, and the + menu with its Insert route.
 */
internal data class ComposerFit(
    val compact: Boolean,
    /** Lines the inline field grows to before it scrolls inside. */
    val maxLines: Int,
    /** Above and below the whole composer. */
    val outer: Int,
    /** Below the band's contents. */
    val band: Int,
    val bandMin: Int,
    val bandMax: Int,
    /** Above and below the field's text, inside the band. */
    val field: Int,
    /**
     * Whether the field's text row sits on the + and Send axis: the first
     * line while empty or one line, the last line of several (UR2 (b)). Else
     * the To-line and the text row are centred as a pair in the field.
     */
    val onAxis: Boolean,
    /** Whether a notice is its own block above the band; false when it is in the field's top line. */
    val noticeBlock: Boolean,
    /** Between the notice slot and the band. */
    val noticeGap: Int,
    /** Line height of the in-field To-line, in sp. */
    val toLine: Int,
    /** Whether the notice block pads its top and bottom; the side column's spends that height on its text. */
    val noticePadded: Boolean = true,
    /** Above the band's contents. */
    val bandTop: Int = band,
    /**
     * Whether attachments show as chips with their consent line above the
     * band (Regular); else the To-line counts them and the larger editor
     * shows the chips, so they cost this fit no height.
     */
    val chips: Boolean = false,
) {
    /**
     * The composer's height for a draft of [lines] lines, with or without a
     * notice, holding [attachments] files, at [fontScale]. An empty field is
     * as tall as a one-line draft: its To-line slot is reserved, so the first
     * keystroke moves nothing (UR2). The field's text is 24 sp a line; the dp
     * paddings and 48 dp targets do not scale. Attachments add their row
     * once, whatever their number or progress.
     */
    fun heightDp(lines: Int, notice: Boolean, fontScale: Float = 1f, attachments: Int = 0): Int {
        val rows = (toLine + FIELD_LINE * lines.coerceIn(1, maxLines)) * fontScale
        val band = (bandTop + band + 2 * field + rows + axisGap(fontScale)).coerceIn(bandMin.toFloat(), bandMax.toFloat())
        val block = if (notice && noticeBlock) noticeBlockDp(fontScale) + noticeGap else 0f
        val files = if (attachments > 0 && chips) attachmentsRowDp(fontScale) else 0f
        // Rounded up, but not past a float's last-bit error (40 × 1.3f).
        return ceil(2 * outer + block + files + band - 0.001f).toInt()
    }

    /**
     * Below the text row when [onAxis], in dp: what puts the row's centre on
     * Send's, half Send's 48 dp less half the 24 sp line.
     */
    fun axisGap(fontScale: Float): Float =
        if (onAxis) (SEND_TARGET / 2f - FIELD_LINE / 2f * fontScale).coerceAtLeast(0f) else 0f

    /**
     * [NoticeRow] at its tallest: [noticeLines] of text stacked over its
     * 48 dp actions, as the too-short notice is when it offers a hint.
     */
    private fun noticeBlockDp(fontScale: Float): Float {
        val stack = noticeLines(fontScale) * NOTICE_LINE * fontScale + NOTICE_GAP + NOTICE_ACTION
        return if (noticePadded) NOTICE_PAD_TOP + stack + NOTICE_PAD_UNDER_ACTIONS else stack
    }

    /**
     * Lines an unpadded notice's text is cut to at [fontScale]: [NOTICE_LINES],
     * or one above font scale 1.3, where two would push the side column's
     * band out of its 150 dp (J2 D-S1). The larger editor shows it whole.
     */
    fun noticeLines(fontScale: Float): Int = if (!noticePadded && fontScale > SIDE_TWO_LINE_SCALE) 1 else NOTICE_LINES

    companion object {
        /** The field's line height in sp: bodyLarge's, which the field is drawn in. */
        internal const val FIELD_LINE = 24
        private const val SEND_TARGET = 48

        /**
         * Portrait and the keyboard-down landscape: the text on the + and Send
         * axis, the To-line directly above it, 4 dp to the band's top (UR2 (b),
         * design 4bced42): the band is max(64, 36 + 28·fs) dp for one line.
         */
        val Regular = ComposerFit(compact = false, maxLines = 5, outer = 8, band = 8, bandMin = 64, bandMax = 152, field = 0, onAxis = true, noticeBlock = true, noticeGap = 4, toLine = 16, bandTop = 4, chips = true)
        val Compact = ComposerFit(compact = true, maxLines = 1, outer = 2, band = 0, bandMin = 48, bandMax = 80, field = 0, onAxis = false, noticeBlock = false, noticeGap = 0, toLine = 16)

        /**
         * J2 ruling S: landscape with the keyboard up, the composer in a side
         * column beside the session, as wide as the caller makes it and about
         * 150 dp tall. Compact's band and one-line field; the column is too
         * narrow for the notice's actions beside Send but tall enough for an
         * unpadded notice block above the band, its text capped at
         * [noticeLines] (the larger editor shows it whole).
         */
        val Side = Compact.copy(noticeBlock = true, noticePadded = false)
    }
}

// The regular notice block's layout ([NoticeRow]), shared with its budget in
// [ComposerFit], in dp: padding, bodySmall's line height, the gap above the
// action row, and an action's layout height. A Material button lays out
// 48 dp around its 40 dp container, so its own 4 dp above and below make
// every visible gap 8 dp. A notice is one sentence, at most two lines on a
// phone, also at font scale 1.3.
private const val NOTICE_PAD_TOP = 8
private const val NOTICE_PAD_SIDE = 12
private const val NOTICE_PAD_UNDER_ACTIONS = 4
private const val NOTICE_LINE = 16
private const val NOTICE_LINES = 2
private const val NOTICE_GAP = 4
private const val NOTICE_ACTION = 48

/** The largest font scale at which the side column's notice keeps two lines (J2 D-S1). */
private const val SIDE_TWO_LINE_SCALE = 1.3f

/** Below this height a landscape screen is a phone's (Material's compact height class). */
private const val COMPACT_HEIGHT_DP = 480

/**
 * The narrowest width [ComposerFit.Side] lays out in: the session's 280 dp
 * minimum column less a 48 dp navigation bar inset. The band keeps the +,
 * a field of about five bodyLarge characters and Send; the notice's two
 * actions sit side by side at Material's 58 dp minimum. Wider only widens
 * the field.
 */
internal const val SIDE_MIN_WIDTH_DP = 232

/**
 * [Side][ComposerFit.Side] when the caller lays the composer out in the side
 * column; else [Compact][ComposerFit.Compact] only on a landscape phone while
 * the keyboard shows.
 */
internal fun composerFit(landscape: Boolean, imeVisible: Boolean, screenHeightDp: Int, side: Boolean = false): ComposerFit = when {
    side -> ComposerFit.Side
    typingCompact(landscape, imeVisible, screenHeightDp) -> ComposerFit.Compact
    else -> ComposerFit.Regular
}

/** The regular fitted Working notice reserves space only for an OMP pane route. */
internal fun ComposerFit.reservesWorkingNotice(fittedChat: Boolean, agent: String?, probe: IngressProbe?, checkedPane: Boolean): Boolean =
    fittedChat && this == ComposerFit.Regular && agent.equals("omp", ignoreCase = true) && confirmedPaneRoute(probe, checkedPane)

/**
 * A landscape phone while the keyboard shows: the window's current height
 * ([Configuration.screenHeightDp], so a split-screen or freeform window counts
 * by its own size) is under [COMPACT_HEIGHT_DP].
 */
private fun typingCompact(landscape: Boolean, imeVisible: Boolean, windowHeightDp: Int): Boolean =
    landscape && imeVisible && windowHeightDp < COMPACT_HEIGHT_DP

/**
 * The extra-keys panel's rows: one where [composerFit] is compact, since two
 * rows there leave a single grid row and the prompt off screen (QF-6); else
 * the panel's two. The one row keeps every key in saved order, the first
 * ones leading, and scrolls sideways if they do not fit.
 */
internal fun extraKeyRowCount(landscape: Boolean, imeVisible: Boolean, windowHeightDp: Int): Int =
    if (typingCompact(landscape, imeVisible, windowHeightDp)) 1 else 2

/** What the "pane too short for Send" notice may offer besides its reason and row count. */
internal enum class ShortPaneOffer { Zoom, HideKeyboard, Portrait }

/**
 * The offers on the too-short notice. Zoom (shared) only while the target's
 * tab is known to be unzoomed: it is optional and may not reach 12 rows, so
 * the notice keeps its reason either way. Hiding the keyboard or rotating to
 * portrait only where the caller's row estimate says that reaches Send.
 */
internal fun shortPaneOffers(
    tabZoomed: Boolean?,
    landscape: Boolean,
    imeVisible: Boolean,
    hideKeyboardReachesSend: Boolean,
    portraitReachesSend: Boolean,
): List<ShortPaneOffer> = listOfNotNull(
    ShortPaneOffer.Zoom.takeIf { tabZoomed == false },
    ShortPaneOffer.HideKeyboard.takeIf { imeVisible && hideKeyboardReachesSend },
    ShortPaneOffer.Portrait.takeIf { landscape && portraitReachesSend },
)

/**
 * Why Insert is off, the first gate that holds it; null exactly while it is
 * on. Only the local gates and the native check's own refusal, never a probe
 * of its own: the + menu names the reason instead of Insert's help.
 */
internal sealed interface InsertBlock {
    /** A Send, Insert or Steer is on its way. */
    data object Sending : InsertBlock
    /** The last delivery is not confirmed (R1). */
    data object Held : InsertBlock
    /** A queued request is being withdrawn back into the draft. */
    data object Withdrawing : InsertBlock
    data class Unbound(val binding: Binding) : InsertBlock
    /** Nothing written and nothing attached. */
    data object Empty : InsertBlock
    data object Uploading : InsertBlock
    /** A file failed, or isn't uploaded for this target. */
    data object FilesNotReady : InsertBlock
    /** No native check of the pane yet. */
    data object Unchecked : InsertBlock
    /** The desktop isn't on this tab, so the box can't be read (TC-RCPT-4). */
    data object OffDesktop : InsertBlock
    /** The native check refused Insert for [reason], a refusal code. */
    data class Refused(val reason: String?) : InsertBlock
}

internal fun insertBlock(
    sending: Boolean,
    withdrawing: Boolean,
    draft: Draft,
    binding: Binding,
    attachments: AttachmentsState,
    insert: ComposerCheck.Gate?,
    desktopElsewhere: Boolean,
): InsertBlock? = when {
    sending -> InsertBlock.Sending
    draft.unsettled -> InsertBlock.Held
    withdrawing -> InsertBlock.Withdrawing
    binding != Binding.Bound -> InsertBlock.Unbound(binding)
    draft.blank -> InsertBlock.Empty
    attachments == AttachmentsState.Uploading -> InsertBlock.Uploading
    attachments != AttachmentsState.None && attachments != AttachmentsState.Ready -> InsertBlock.FilesNotReady
    insert == null -> InsertBlock.Unchecked
    insert.ok -> null
    desktopElsewhere && insert.reason == "not_visible" -> InsertBlock.OffDesktop
    else -> InsertBlock.Refused(insert.reason)
}

/** [block]'s words for the + menu's Insert item. */
@StringRes
internal fun insertBlockRes(block: InsertBlock): Int = when (block) {
    InsertBlock.Sending -> R.string.composer_sending
    InsertBlock.Held -> R.string.composer_locked_reason
    InsertBlock.Withdrawing -> R.string.composer_insert_withdrawing
    is InsertBlock.Unbound -> when (block.binding) {
        Binding.Offline, Binding.Bound -> R.string.reason_not_connected
        Binding.BootChanged -> R.string.reason_boot_changed
        Binding.AgentChanged -> R.string.reason_agent_changed
        Binding.AgentRestarted -> R.string.reason_agent_restarted
        Binding.InstanceUnknown -> R.string.reason_instance_unknown
    }
    InsertBlock.Empty -> R.string.reason_empty_text
    InsertBlock.Uploading -> R.string.composer_insert_uploading
    InsertBlock.FilesNotReady -> R.string.composer_insert_files_not_ready
    InsertBlock.Unchecked -> R.string.composer_insert_unchecked
    InsertBlock.OffDesktop -> R.string.composer_insert_off_desktop
    is InsertBlock.Refused -> if (block.reason == "takes_size") R.string.hc_reason_takes_size else reasonRes(block.reason ?: "")
}

/**
 * Which precheck refusal the notice slot shows, fed every recomposition with
 * the current refusal code (null when Send may go) and a monotonic clock.
 * The precheck runs on every frame and can refuse, or change its code, for a
 * single frame while the screen redraws, so:
 *
 * - "agent_working" shows at once: ordinary Send never reaches a working
 *   agent, and the user must read why right away (lab.8.1 decision A);
 * - any other change shows once it held for [settleMs];
 * - a refusal that keeps changing code still shows its latest code once Send
 *   has been refused for [settleMs];
 * - otherwise the shown reason stays, so a flapping code never flickers.
 */
internal class PrecheckHold(private val settleMs: Long) {
    private var shown: String? = null
    private var current: String? = null
    private var currentSince = 0L
    private var refusedSince: Long? = null

    fun observe(code: String?, now: Long): String? {
        if (code != current || currentSince == 0L) {
            current = code
            currentSince = now
        }
        refusedSince = if (code == null) null else refusedSince ?: now
        val refusedFor = refusedSince?.let { now - it } ?: 0L
        shown = when {
            code == AGENT_WORKING -> code
            now - currentSince >= settleMs -> code
            code != null && shown == null && refusedFor >= settleMs -> code
            else -> shown
        }
        return shown
    }

    companion object {
        const val AGENT_WORKING = "agent_working"
    }
}

/** What the notice slot says for a disabled Send that no other notice explains. */
internal enum class SendHold { Checking, CheckingResizing, Unsettled }

/** The send check's reasons for a grid still changing size: Herdr's, or the pane's own. */
private val RESIZING_REASONS = setOf("resizing", "editor_resizing")

/** Whether the send check's current [reason] (null: Send may go) is a resize. */
private fun resizingReason(reason: String?): Boolean = reason in RESIZING_REASONS

/**
 * Called only when the slot is otherwise empty: a draft with text whose
 * Send is off then still names why. Null when Send is on or there is
 * nothing to send. Every other state that turns Send off has its own
 * notice; what is left is a tap or a reason still settling ([Checking],
 * or [CheckingResizing] while the send check's current reason is a resize,
 * which [PrecheckHold] has not shown yet), or a delivery the editor holds
 * no answer for ([Unsettled]).
 */
internal fun silentSendHold(sendEnabled: Boolean, hasText: Boolean, sending: Boolean, unsettled: Boolean, resizing: Boolean): SendHold? {
    val checking = if (resizing) SendHold.CheckingResizing else SendHold.Checking
    return when {
        sendEnabled || !hasText -> null
        sending -> checking
        unsettled -> SendHold.Unsettled
        else -> checking
    }
}

/**
 * The app's own multiline editor for one explicit pane. Typing, dictation
 * and autocorrect happen in a real Android text field; text leaves only on
 * Insert without Enter (one bracketed paste, no Enter), Send (paste, then
 * one Enter), or, while OMP works, Steer (the paste alone, then one Enter
 * once the pane shows it; see [SteerPhase]), each checked against the
 * pane's current state by the native core. One notice block above the
 * field names why nothing may go, one state at a time, with its actions as
 * 48 dp buttons.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Composer(
    connection: Connection,
    pane: String?,
    view: ShellView?,
    frame: RenderFrame?,
    accent: Color,
    onRetarget: (String) -> Unit,
    onHasText: (Boolean) -> Unit,
    onFieldFocus: (Boolean) -> Unit,
    onTerminalKeyboard: () -> Unit,
    onOpenTerminal: () -> Unit,
    /** The "Fit to this phone" tap on [String], the pane the draft is for. */
    onFitPane: (String) -> Unit,
    onZoom: () -> Unit,
    modifier: Modifier = Modifier,
    /** True only where the caller's row estimate says hiding the keyboard gives the pane 12 rows. */
    hideKeyboardReachesSend: Boolean = false,
    /** True only where the caller's row estimate says portrait gives the pane 12 rows. */
    portraitReachesSend: Boolean = false,
    /**
     * True while the caller lays the composer out in the landscape + keyboard
     * side column (J2 ruling S), at whatever width it gives: [ComposerFit.Side].
     */
    side: Boolean = false,
    /** True while the shown draft's delivery is unsettled or its Unlocked notice is up (K12), false once it clears. */
    onReceiptNotice: (Boolean) -> Unit = {},
    /**
     * Called synchronously on the main thread when a Send, Insert, Append,
     * Steer or Steer Enter is about to be recorded and asked of the core,
     * before its Queued record and before any admission. It may be refused
     * afterwards; the caller must treat it as "may deliver", never as sent.
     */
    onDeliveryStart: () -> Unit = {},
    /**
     * HG-VIS: what the terminal view last drew (`TerminalView.viewport()`,
     * kept as state from `onViewport`), for the checks before a tap. Null
     * before the first frame: the native core then refuses every delivery.
     */
    viewport: Viewport?,
    /**
     * Reads `TerminalView.viewport()` now. Called synchronously on the main
     * thread right after [onDeliveryStart] and at each steer Enter; what it
     * returns goes with that call, and null is refused natively.
     */
    captureViewport: () -> Viewport?,
    /**
     * The shown draft's file count, on every change and 0 when its editor
     * leaves, for the caller's height forecast ([ComposerFit.heightDp]'s
     * `attachments`). [onHasText] merges files with text; this does not.
     */
    onAttachments: (Int) -> Unit = {},
    /**
     * CT-1: in Chat, the pane read here, which the composer treats as viewed
     * in place of Herdr's focus; null in Terminal. Send's checks are the same either way.
     */
    reading: String? = null,
    /** The draft's "Open" action: in Chat it reads that pane here, in Terminal it focuses it. */
    onOpenPane: (String) -> Unit = { connection.focusPane(it) },
    /** The one labelled move of Herdr's shared focus to [reading] (CT-1 S6). */
    onShowShared: (String) -> Unit = { connection.focusPane(it) },
    /** Read-only metadata below notices and attachments, immediately above the input band. */
    beforeInput: (@Composable () -> Unit)? = null,
    fittedChat: Boolean = false,
    presentation: ShellView? = view,
    sessionReady: Boolean = true,
    /** Chat's memory: a send from Chat shows there at once as its bubble. Null in Terminal. */
    outbox: io.github.erikfrish.herdline.ui.chat.ChatMemory? = null,
) {
    val context = LocalContext.current
    val store = remember { DraftStore.get(context) }
    // The + menu's entries in the order Settings › Layout › Controls saved.
    val menuIds = (context.applicationContext as? HerdlineApp)?.settings?.settings?.collectAsState()?.value?.composerMenu
    val menuItems = remember(menuIds) { ComposerMenu.actions(menuIds ?: ComposerMenu.DEFAULT) }
    val node = connection.node
    // Herdr's shared focus, and what this screen shows: the pane read here in Chat (CT-1).
    val desktop = frame?.panes?.firstOrNull { it.focused }?.id ?: view?.focusedPane
    val viewed = reading ?: desktop
    // L1: the same composables either way, so the field keeps its focus,
    // keyboard and draft while the fit changes with rotation or the IME.
    val configuration = LocalConfiguration.current
    val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val imeVisible = WindowInsets.isImeVisible
    val fit = composerFit(landscape = landscape, imeVisible = imeVisible, screenHeightDp = configuration.screenHeightDp, side = side)
    val offers = { tabZoomed: Boolean? ->
        shortPaneOffers(tabZoomed, landscape, imeVisible, hideKeyboardReachesSend, portraitReachesSend)
    }
    Column(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f))
            .padding(start = 12.dp, end = 12.dp, top = if (beforeInput == null) fit.outer.dp else 0.dp, bottom = fit.outer.dp)
            .testTag("composer"),
    ) {
        if (pane == null) {
            Text(
                stringResource(R.string.composer_no_pane),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.heightIn(min = 48.dp),
            )
        } else {
            // One editor per destination: switching panes swaps the whole state.
            androidx.compose.runtime.key(node.id, node.session, pane) {
                Editor(
                    store = store,
                    key = DraftKey(node.id, node.session, pane),
                    connection = connection,
                    viewed = viewed,
                    desktop = desktop,
                    reading = reading != null,
                    outbox = outbox,
                    onOpenPane = onOpenPane,
                    onShowShared = onShowShared,
                    view = view,
                    frame = frame,
                    presentation = presentation,
                    sessionReady = sessionReady,
                    accent = accent,
                    menuItems = menuItems,
                    fit = fit,
                    offers = offers,
                    onRetarget = onRetarget,
                    onHasText = onHasText,
                    onAttachments = onAttachments,
                    onFieldFocus = onFieldFocus,
                    onTerminalKeyboard = onTerminalKeyboard,
                    onOpenTerminal = onOpenTerminal,
                    onFitPane = onFitPane,
                    onZoom = onZoom,
                    onReceiptNotice = onReceiptNotice,
                    onDeliveryStart = onDeliveryStart,
                    viewport = viewport,
                    captureViewport = captureViewport,
                    imeVisible = imeVisible,
                    beforeInput = beforeInput,
                    fittedChat = fittedChat,
                )
            }
        }
    }
    // Leaving the composer never leaves the terminal holding a stale grid.
    DisposableEffect(Unit) { onDispose { onFieldFocus(false) } }
}

private val NoControlSupport: kotlinx.coroutines.flow.StateFlow<Boolean?> = kotlinx.coroutines.flow.MutableStateFlow(null)
private val NoControlModels: kotlinx.coroutines.flow.StateFlow<io.github.erikfrish.herdline.core.OmpModels?> = kotlinx.coroutines.flow.MutableStateFlow(null)

@Composable
private fun Editor(
    store: DraftStore,
    key: DraftKey,
    connection: Connection,
    viewed: String?,
    /** Herdr's shared focus; differs from [viewed] only in Chat ([reading]). */
    desktop: String?,
    reading: Boolean,
    /** Chat's memory, which shows a send at once as its bubble; null in Terminal. */
    outbox: io.github.erikfrish.herdline.ui.chat.ChatMemory?,
    onOpenPane: (String) -> Unit,
    onShowShared: (String) -> Unit,
    view: ShellView?,
    frame: RenderFrame?,
    presentation: ShellView?,
    sessionReady: Boolean,
    accent: Color,
    menuItems: List<ComposerAction>,
    fit: ComposerFit,
    offers: (tabZoomed: Boolean?) -> List<ShortPaneOffer>,
    onRetarget: (String) -> Unit,
    onHasText: (Boolean) -> Unit,
    onAttachments: (Int) -> Unit,
    onFieldFocus: (Boolean) -> Unit,
    onTerminalKeyboard: () -> Unit,
    onOpenTerminal: () -> Unit,
    onFitPane: (String) -> Unit,
    onZoom: () -> Unit,
    onReceiptNotice: (Boolean) -> Unit,
    onDeliveryStart: () -> Unit,
    viewport: Viewport?,
    captureViewport: () -> Viewport?,
    imeVisible: Boolean,
    beforeInput: (@Composable () -> Unit)?,
    fittedChat: Boolean,
) {
    val context = LocalContext.current
    var draft by remember(key) { mutableStateOf(store.get(key) ?: Draft()) }
    // The one field: the larger editor shows the same state, never a copy.
    var value by remember(key) {
        mutableStateOf(TextFieldValue(draft.text, TextRange(draft.selectionStart, draft.selectionEnd)))
    }
    var pending by remember(key) { mutableStateOf<Pending?>(null) }
    // Between the tap and the native answer, which may read the host first.
    var sending by remember(key) { mutableStateOf(false) }
    // Deliveries Send started here: each one flicks its icon, a refused tap none.
    var sends by remember(key) { mutableIntStateOf(0) }
    var refusalNotice by remember(key) { mutableStateOf<ComposerRefusal?>(null) }
    val refusal = refusalNotice?.on(connection)
    // A steer: its phase, the text it took and the record that text replaced.
    var steer by remember(key) { mutableStateOf<SteerPhase>(SteerPhase.Idle) }
    var steerText by remember(key) { mutableStateOf("") }
    var steerBefore by remember(key) { mutableStateOf<SentRecord?>(null) }
    var steerTarget by remember(key) { mutableStateOf<Connection.ComposerTarget?>(null) }
    // Where the bound session's history ended before the steer's paste.
    var steerFrom by remember(key) { mutableStateOf<Long?>(null) }
    // QA HB2: the receipt and the steer steps are awaited here only, so the
    // composer stays on this pane until they settle (DraftStore.releasesComposer).
    val waiting = sending || pending != null || steer.active
    DisposableEffect(key, waiting) {
        store.markInFlight(key, waiting)
        onDispose { store.markInFlight(key, false) }
    }
    var menu by remember { mutableStateOf(false) }
    var editorOpen by remember { mutableStateOf(false) }
    // Move here onto a pane that already holds text asks which draft survives.
    var moveConflict by remember { mutableStateOf<String?>(null) }
    // Move here for unlocked text asks first: it may already be in its pane.
    var moveAsk by remember { mutableStateOf<String?>(null) }
    // Unlock asks first: the held text may already be in the pane.
    var unlockAsk by remember(key) { mutableStateOf(false) }
    // Chat's OMP endpoint for the draft's instance (ChatIngress.kt): the
    // last probe, a Check under way or come back empty, and a withdraw.
    var probeRead by remember(key, connection) { mutableStateOf<ProbeRead?>(null) }
    // Bumped by every read a send, Withdraw or Steer makes itself, and when one starts: a poll
    // begun before then answers for an older queue and is dropped, never laid over the fresh one.
    var probeEpoch by remember(key, connection) { mutableIntStateOf(0) }
    var checking by remember(key) { mutableStateOf(false) }
    var checkUnknown by remember(key, draft.sent?.receipt) { mutableStateOf(false) }
    var withdrawing by remember(key) { mutableStateOf<String?>(null) }
    var withdrawNote by remember(key) { mutableStateOf<Int?>(null) }
    val state = connection.state.value
    val check: ComposerCheck? = remember(connection, sessionReady, view, frame, state, key.pane, viewport, draft.boot, draft.instance) {
        if (sessionReady && state is Connection.State.Connected) connection.composerCheck(key.pane, viewport, draft.boot, draft.instance) else null
    }
    val boot = check?.boot
    val agentNow = check?.agent
    // Which OMP process and session run in the pane: only the host knows, so
    // it is read there, again on any change Herdr reports for the agent and
    // every few seconds while the composer shows.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var instanceNow by remember(key, connection, boot) { mutableStateOf<InstanceRead>(InstanceRead.Unread) }
    val stateSeq = view?.agentIn(key.pane)?.stateSeq
    LaunchedEffect(key, connection, boot, agentNow, stateSeq) {
        if (boot == null) return@LaunchedEffect
        if (!isChatAgent(agentNow)) {
            instanceNow = InstanceRead.Read(null)
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val read = withContext(Dispatchers.IO) { connection.composerInstance(key.pane) }
                instanceNow = read.fold({ InstanceRead.Read(it) }, { InstanceRead.Unread })
                delay(INSTANCE_POLL_MS)
            }
        }
    }
    val binding = draft.binding(boot, agentNow, instanceNow)
    // A tap decides by the draft and the instance as they are when it lands (the delivery
    // functions read them again): the value above is the one drawn, and a tap can land before
    // the composition that follows a fresh instance read; read then, a bound draft was dropped.
    val readInstance = (instanceNow as? InstanceRead.Read)?.identity

    fun save(update: Draft) {
        draft = update.copy(updatedAt = System.currentTimeMillis())
    }

    // Persist a little after typing stops, and always on leaving. Leaving
    // reads the state itself: a move empties it in the same tap.
    // Each save takes the destination's generation when it is scheduled: one
    // overtaken by a write-ahead record is dropped instead (lab.8.1 L1).
    LaunchedEffect(key, draft) {
        val generation = store.generation(key)
        delay(300)
        store.put(key, draft, generation)
    }
    DisposableEffect(key) { onDispose { store.put(key, draft) } }
    val hasText = value.text.isNotBlank()
    // Files hold the composer on this pane as text does (composerDestination).
    val holdsDraft = hasText || draft.attachments.isNotEmpty()
    LaunchedEffect(holdsDraft) { onHasText(holdsDraft) }
    val files = draft.attachments.size
    LaunchedEffect(files) { onAttachments(files) }
    val latestOnAttachments by rememberUpdatedState(onAttachments)
    DisposableEffect(Unit) { onDispose { latestOnAttachments(0) } }

    val tspLive = remember(connection, viewed, reading) { if (reading && viewed != null) connection.tsp(viewed) else null }
    val tspView by (tspLive?.view ?: NoTspView).collectAsState()
    val tspOn = tspLive != null && tspView.available
    // An ordinary OMP with a control line: the same bar, from its own model list.
    val control = remember(connection, viewed, reading) { if (reading && viewed != null) connection.control(viewed) else null }
    val controlSupported by (control?.supported ?: NoControlSupport).collectAsState()
    val controlModels by (control?.models ?: NoControlModels).collectAsState()
    val controlOn = control != null && controlSupported == true && !tspOn
    var modelSheet by remember(key) { mutableStateOf(false) }

    fun write(text: String, cursor: Int = text.length) {
        value = TextFieldValue(text, TextRange(cursor))
        save(draft.copy(text = text, selectionStart = cursor, selectionEnd = cursor))
    }

    // Every edit, typed, IME-committed or pasted, goes through here and reads
    // the state when it arrives: a frozen draft ignores it (lab.8.1 M1).
    fun edit(next: TextFieldValue) {
        if (!sessionReady) return
        val edited = editedDraft(draft, sending || pending != null || steer.active, next.text, next.selection.start, next.selection.end)
            ?: return
        value = next
        refusalNotice = null
        // An ended steer's notice goes with the user's next edit.
        steer = SteerPhase.Idle
        save(edited)
    }

    // An omp-native pane's own live composer (model chip, cost, completion): its editor mirrors this field
    // once the field's text changes, and takes over what omp's completion changed.
    var tspSeen by remember(key) { mutableStateOf<String?>(null) }
    LaunchedEffect(tspOn, value.text, value.selection.end) {
        val live = tspLive
        if (!tspOn || live == null) {
            tspSeen = null
            return@LaunchedEffect
        }
        val before = tspSeen
        tspSeen = value.text
        if (before != null && before != value.text) live.mirror(value.text, value.selection.end)
    }
    LaunchedEffect(control, controlOn, value.text) { control?.typed?.value = if (controlOn) value.text else "" }
    LaunchedEffect(control) {
        control?.inserts?.collect {
            val next = TextFieldValue(it, TextRange(it.length))
            edit(next)
            // A keyboard still holding the typed word may put it back without the space: say it once more.
            delay(120)
            if (value.text == it.trimEnd()) edit(next)
        }
    }
    LaunchedEffect(tspLive) {
        tspLive?.pulled?.collect {
            tspSeen = it.text
            edit(TextFieldValue(it.text, TextRange(it.cursor.coerceIn(0, it.text.length))))
        }
    }

    // A message's Quote or Edit in Chat lands here, after whatever is typed; nothing is sent.
    val chatKept = outbox?.takeIf { reading }?.of(key.pane)
    val asked = chatKept?.prefill
    // Bumped by each prefill: the field takes focus and the keyboard comes up, ready to type.
    var focusAsk by remember { mutableIntStateOf(0) }
    LaunchedEffect(asked) {
        val words = asked ?: return@LaunchedEffect
        chatKept.prefill = null
        val text = if (value.text.isBlank()) words else value.text.trimEnd() + "\n\n" + words
        edit(TextFieldValue(text, TextRange(text.length)))
        focusAsk++
    }

    /**
     * Writes to [to] instead: the text moves there unless that pane has a
     * draft of its own, which the user is then asked about. Nothing is sent.
     */
    fun moveHere(to: String, resolution: MoveResolution = MoveResolution.Ask) {
        if (!sessionReady) return
        val there = connection.composerCheck(to, viewport)
        val moving = draft.copy(text = value.text, selectionStart = value.selection.start, selectionEnd = value.selection.end)
        val outcome = moveDraft(
            store, key, moving, sending || pending != null || steer.active, key.copy(pane = to),
            there?.boot, there?.agent, resolution, System.currentTimeMillis(),
        )
        when (outcome) {
            MoveOutcome.Refused -> {
                moveConflict = null
                // Name the held side: this tab's own delivery, or the draft's (lab.8.1 N3).
                refusalNotice = ComposerRefusal(if (store.get(key.copy(pane = to))?.unsettled == true) MOVE_TARGET_HELD else MOVE_UNSETTLED)
            }
            MoveOutcome.Conflict -> moveConflict = to
            MoveOutcome.Unchanged -> {}
            MoveOutcome.Followed -> onRetarget(to)
            is MoveOutcome.Moved -> {
                value = TextFieldValue("")
                draft = outcome.source
                onRetarget(to)
            }
        }
    }

    // An empty draft follows the pane. A written one never changes instance; after a proved reconnect
    // it can renew only the link, and only once the host reads that very instance again.
    LaunchedEffect(boot, agentNow, instanceNow, draft.blank, draft.unsettled, waiting) {
        if (!waiting) draft.followed(boot, agentNow, instanceNow)?.let(::save)
    }

    // The last delivery was never confirmed: the native core holds the pane
    // too, also after the app restarted, until the user unlocks it. Text
    // that is only in the pane's input box (P1) is held the same way.
    LaunchedEffect(key, draft.sent?.state) {
        val state = draft.sent?.state
        if (state == SentState.Uncertain || state == SentState.InPane) connection.hold(key.nodeId, key.session, key.pane)
    }

    // J2 F: the receipt check and the K12 notices read the pane's bottom rows,
    // so the caller shows the full terminal while one is up.
    val receiptNotice = draft.unsettled || unlockedNoticeShown(draft)
    val liveReceiptNotice by rememberUpdatedState(onReceiptNotice)
    DisposableEffect(receiptNotice) {
        liveReceiptNotice(receiptNotice)
        onDispose { liveReceiptNotice(false) }
    }

    fun settle(p: Pending, update: Connection.DeliveryUpdate) {
        when (update) {
            is Connection.DeliveryUpdate.Confirmed -> {
                // P1: for a watched send the read receipt proves only that the
                // text reached the pane's input box, not that the agent took it.
                // The editor keeps it and the pane stays held until the history
                // shows it.
                val next = answeredDraft(
                    draft, value.text, p.text, p.receipt, p.submit, p.watched, p.historyFrom, p.attachments,
                    System.currentTimeMillis(), p.to,
                )
                val matched = next.copy(sent = next.sent?.copy(submittedText = p.submittedText, submittedImages = p.submittedImages))
                if (!p.watched) value = TextFieldValue(next.text, TextRange(next.text.length))
                save(matched)
            }
            is Connection.DeliveryUpdate.Uncertain -> save(
                draft.copy(sent = SentRecord(p.text, p.receipt, p.submit, SentState.Uncertain, System.currentTimeMillis(), to = p.to)),
            )
        }
    }

    // P1: text in the pane's input box becomes Sent only once the bound
    // session's history holds that very turn after the stored baseline. The
    // baseline is stored with the record, so a return or a relaunch looks
    // again (once, past the deadline). Nothing is ever typed again.
    val inPane = draft.sent?.takeIf { it.state == SentState.InPane }
    var inPaneWatched by remember(key, inPane) { mutableStateOf(false) }
    // OMP may persist even a first Send only after the working turn finishes.
    val paneWorking by rememberUpdatedState(view?.agentIn(key.pane)?.status == AgentStatus.Working)
    LaunchedEffect(key, inPane, connection) {
        val sent = inPane ?: return@LaunchedEffect
        val from = sent.historyFrom
        val instance = draft.instance
        if (from == null || instance == null) {
            inPaneWatched = true
            return@LaunchedEffect
        }
        val via = connection
        val submitted = if (sent.submittedImages == null && draft.attachments.isNotEmpty()) {
            sent.copy(
                submittedText = ptySubmittedBody(sent.text, draft.attachments.mapNotNull { it.staged }),
                submittedImages = draft.attachments.count { it.kind == io.github.erikfrish.herdline.core.AttachmentKind.IMAGE },
            )
        } else sent
        val landed = awaitPtyTurn(
            submitted, instance,
            read = { offset -> withContext(Dispatchers.IO) { via.transcript(transcriptRequest(key.pane, instance, TranscriptRead.After(offset))) }.getOrNull() },
            working = { paneWorking },
        )
        if (landed) {
            if (draft.sent != sent) return@LaunchedEffect
            write(if (value.text == sent.text) "" else value.text)
            // The draft is held since the tap, so the files it holds are the ones sent.
            save(draft.copy(sent = sent.copy(state = SentState.Confirmed, at = System.currentTimeMillis()), attachments = emptyList()))
            via.unlock(key.nodeId, key.session, key.pane)
            return@LaunchedEffect
        }
        inPaneWatched = true
    }

    // Answers that came before their delivery returned from the native core.
    val early = remember(key) { LinkedHashMap<String, Connection.DeliveryUpdate>() }
    val liveConnection by rememberUpdatedState(connection)
    val steerEpoch = SteerEpoch(connection, boot)
    val liveEpoch by rememberUpdatedState(steerEpoch)
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current

    /** Exactly this pane, agent and instance, as the draft was bound to them. */
    fun composerTarget(): Connection.ComposerTarget? = if (!sessionReady || connection.state.value !is Connection.State.Connected) null else Connection.ComposerTarget(
        nodeId = key.nodeId,
        session = key.session,
        boot = draft.boot ?: boot ?: return null,
        pane = key.pane,
        agent = draft.agent,
        instance = draft.instance,
    )

    // In Chat the endpoint and its queue are read at the instance poll's
    // pace, also while nothing is queued: a steer queued at the desktop must
    // show here too. A failed read shows nothing rather than an old queue.
    // Read again at once when Herdr's status turns: until then the slot
    // holds on the earlier read (slotGates), so the wait is one read, not a poll.
    val probeTarget = composerTarget()?.takeIf { reading && it.instance != null && agentNamed(it.agent, Harness.endpointAgents) }
    LaunchedEffect(probeTarget, connection, paneWorking) {
        val target = probeTarget ?: return@LaunchedEffect
        val instance = target.instance ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val epoch = probeEpoch
                val read = withContext(Dispatchers.IO) { connection.ingressState(target) }
                if (epoch == probeEpoch && withdrawing == null) probeRead = read.getOrNull()?.let { ProbeRead(instance, it) }
                delay(INSTANCE_POLL_MS)
            }
        }
    }
    val probe = probeFor(probeRead, draft.instance)
    // An OMP whose endpoint lacks the control hooks is typed into under the native pane checks,
    // as one with no endpoint at all is: no choice to make, the same safety either way.
    val checkedPane = draft.agent.equals("omp", ignoreCase = true) && probe is IngressProbe.Unsupported
    // Kilo lists no waiting steer: its own steers leave the record once the
    // server reads the session idle, the only answer that says so. A send
    // whose withdraw got no answer comes back into the editor once its chip
    // goes without a retry; not while a withdraw is on its way, which answers itself.
    val unlistedSteers = agentNamed(draft.agent, Harness.unlistedSteerAgents)
    LaunchedEffect(probe, unlistedSteers, withdrawing) {
        if (withdrawing != null) return@LaunchedEffect
        val settled = queueSettled(probe, draft, unlistedSteers, draft.instance?.path, value.text) ?: return@LaunchedEffect
        if (settled.text != draft.text) value = TextFieldValue(settled.text, TextRange(settled.text.length))
        save(settled)
    }
    val endpointSteer = endpointSteerReady(reading, draft.instance, probe)
    val queueVerb = sendQueues(reading, draft.instance, probe)

    // UR3: the uploads under way, by attachment ID, and how far each got.
    // They belong to this destination: leaving it cancels them, and what
    // was picked reads back as not uploaded, to upload only on a tap.
    val stager = remember(connection) { AttachmentStager(connection, context.contentResolver) }
    val uploads = remember(key) { mutableStateMapOf<String, Job>() }
    val progress = remember(key) { mutableStateMapOf<String, Float?>() }
    DisposableEffect(key) { onDispose { uploads.values.forEach { it.cancel() } } }
    // A withdraw on its way holds the draft too: its request comes back into it.
    val draftBusy = sending || pending != null || steer.active || draft.unsettled || withdrawing != null
    val attachState = attachmentsState(draft.attachments, uploads.keys.toSet(), composerTarget())
    // Nothing goes to a host before the user agreed for that
    // host. The question comes before the picker, so a Cancel picks and
    // uploads nothing; the action it held runs only on Copy.
    val consent = remember { AttachConsent.get(context) }
    var consentAsk by remember(key) { mutableStateOf<Pair<Node, () -> Unit>?>(null) }

    fun withConsent(action: () -> Unit) {
        val node = connection.node
        if (consent.granted(node)) action() else consentAsk = node to action
    }

    fun withAttachment(id: String, change: (DraftAttachment) -> DraftAttachment) {
        save(draft.copy(attachments = draft.attachments.map { if (it.id == id) change(it) else it }))
    }

    /**
     * Uploads attachment [id] for the draft's target as it is now, replacing
     * an earlier copy. Only on the user's pick or tap; never again on its own.
     */
    fun upload(id: String) {
        val a = draft.attachments.firstOrNull { it.id == id } ?: return
        val target = composerTarget() ?: return
        val busyNow = sending || pending != null || steer.active || draft.unsettled
        if (id in uploads || binding != Binding.Bound || !attachOffered(busyNow, target, 0, 1) || !consent.granted(connection.node)) return
        a.staged?.let { old -> scope.launch { stager.discard(old) } }
        withAttachment(id) { it.copy(staged = null, failure = null) }
        progress[id] = null
        uploads[id] = scope.launch {
            val result = try {
                stager.stage(Uri.parse(a.uri), target) { sent, total ->
                    scope.launch { if (id in progress) progress[id] = uploadFraction(sent, total) }
                }
            } catch (e: SecurityException) {
                Staging.Refused("unreadable")
            } finally {
                uploads.remove(id)
                progress.remove(id)
            }
            val kept = draft.attachments.any { it.id == id }
            when (result) {
                is Staging.Staged -> if (kept) withAttachment(id) { it.copy(staged = result.attachment) } else stager.discard(result.attachment)
                is Staging.Refused -> if (kept) withAttachment(id) { it.copy(failure = result.reason) }
            }
        }
    }

    /** Remove: cancels its upload, takes it out of the draft and off the host. */
    fun removeAttachment(id: String) {
        if (draftBusy) return
        uploads.remove(id)?.cancel()
        progress.remove(id)
        val a = draft.attachments.firstOrNull { it.id == id } ?: return
        save(draft.copy(attachments = draft.attachments.filterNot { it.id == id }))
        a.staged?.let { staged -> scope.launch { stager.discard(staged) } }
    }

    /** The user's pick: added to the draft, read and uploaded off the main thread. */
    fun attach(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val room = (MAX_ATTACHMENTS - draft.attachments.size).coerceAtLeast(0)
            val picked = withContext(Dispatchers.IO) { uris.take(room).map { pickedAttachment(context.contentResolver, it) } }
            if (picked.isEmpty() || sending || pending != null || steer.active || draft.unsettled) return@launch
            save(draft.copy(attachments = draft.attachments + picked))
            picked.forEach { upload(it.id) }
        }
    }

    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_ATTACHMENTS)) { attach(it) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { attach(it) }
    val attachBlocked = attachBlock(
        binding = binding,
        sending = sending || pending != null || steer.active,
        unsettled = draft.unsettled,
        target = composerTarget(),
        count = draft.attachments.size,
        max = MAX_ATTACHMENTS,
    )

    /** Moves the steer on by [event], records its outcome, and runs the one call it asks for. */
    fun steerOn(event: SteerEvent) {
        val was = steer
        val step = was.on(event)
        if (step.phase == was && step.effect == SteerEffect.None) return
        steer = step.phase
        val now = System.currentTimeMillis()
        when (val phase = step.phase) {
            is SteerPhase.Pasting, is SteerPhase.Entered -> if (phase != was) {
                save(draft.copy(sent = SentRecord(steerText, phase.awaiting ?: "", true, SentState.Queued, now)))
            }
            SteerPhase.Sent -> {
                // The Enter's receipt is the pane's, not the agent's: the editor
                // keeps the text until the history shows the steer (P1 watch).
                save(draft.copy(sent = steerEntered(steerText, was.awaiting ?: "", steerFrom, now)))
            }
            SteerPhase.Uncertain -> save(draft.copy(sent = SentRecord(steerText, was.awaiting ?: "", true, SentState.Uncertain, now)))
            is SteerPhase.Refused -> {
                save(draft.copy(sent = steerBefore))
                refusalNotice = ComposerRefusal(phase.reason)
            }
            // The paste sits in the pane's box, settled; the draft stays here.
            is SteerPhase.Left -> save(draft.copy(sent = steerBefore))
            else -> {}
        }
        when (step.effect) {
            SteerEffect.AskEnter -> {
                val paste = (step.phase as? SteerPhase.Entering)?.paste ?: return
                val target = steerTarget ?: return
                val via = liveConnection
                // On disk before Enter may go: a restart after it reads back
                // unconfirmed, never enters again and never re-arms Send.
                onDeliveryStart()
                val seen = captureViewport()
                save(draft.copy(sent = SentRecord(steerText, paste, true, SentState.Queued, System.currentTimeMillis())))
                val ahead = draft
                scope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        afterWriteAhead({ store.writeAhead(key, ahead) }, Connection.SteerEnter.Refused(WRITE_AHEAD_FAILED)) {
                            via.steerEnter(target, paste, seen)
                        }
                    }
                    steerOn(SteerEvent.EnterAnswer(outcome, SystemClock.uptimeMillis()))
                    // Its Enter may have been answered before this call returned.
                    if (outcome is Connection.SteerEnter.Queued) {
                        early.remove(outcome.receipt)?.let { steerOn(SteerEvent.Answer(it, SystemClock.uptimeMillis())) }
                    }
                }
            }
            SteerEffect.Cancel -> liveConnection.steerCancel(key.nodeId, key.session, key.pane)
            SteerEffect.None -> {}
        }
    }

    LaunchedEffect(steerEpoch) { steerOn(SteerEvent.Epoch(steerEpoch)) }
    // Enter is asked again on each new frame while the pane catches up...
    LaunchedEffect(frame) { steerOn(SteerEvent.Frame(SystemClock.uptimeMillis())) }
    // ...and the window closes even when no frame comes.
    val entering = steer is SteerPhase.Entering
    LaunchedEffect(entering) {
        while (entering) {
            delay(STEER_TICK_MS)
            steerOn(SteerEvent.Tick(SystemClock.uptimeMillis()))
        }
    }

    // A reconnect replaces the connection: an answer can no longer come.
    LaunchedEffect(connection) {
        pending?.let { p ->
            if (p.connection !== connection) {
                pending = null
                save(draft.copy(sent = SentRecord(p.text, p.receipt, p.submit, SentState.Uncertain, System.currentTimeMillis(), to = p.to)))
            }
        }
        connection.deliveries.collect { update ->
            if (update.receipt == steer.awaiting) {
                steerOn(SteerEvent.Answer(update, SystemClock.uptimeMillis()))
                return@collect
            }
            val p = pending
            if (p == null || update.receipt != p.receipt) {
                early[update.receipt] = update
                if (early.size > EARLY_ANSWERS) early.remove(early.keys.first())
                return@collect
            }
            pending = null
            settle(p, update)
        }
    }

    /**
     * Sends the draft through Chat's OMP endpoint as [deliverAs]. Only an
     * instance that publishes no endpoint, known before anything left, runs
     * [typeIn] instead; every other answer stands, and doubt is uncertain.
     */
    fun endpointSend(deliverAs: String, typeIn: () -> Unit) {
        val target = composerTarget() ?: return
        val instance = target.instance ?: return
        val staged = draft.attachments.mapNotNull { it.staged }
        val carried = draft.attachments.map { it.id }.toSet()
        val text = value.text
        val before = draft.sent
        val via = connection
        val id = UUID.randomUUID().toString()
        refusalNotice = null
        sending = true
        onDeliveryStart()
        // Chat shows the message at once; a refusal, where nothing left, takes it back.
        val posted = outbox?.takeIf { reading }?.post(key.pane, text)
        // As for the pane route: on disk before the request may leave, so a
        // restart before the answer reads back unconfirmed, with the id Check asks for.
        // The text and files this request carries are kept by its id with it: a
        // withdrawal restores exactly them, never the queue's display text (QA m43 C3).
        save(draft.copy(sent = SentRecord(text, ingressReceipt(id), true, SentState.Queued, System.currentTimeMillis())).queuedWith(id, text, draft.attachments))
        val ahead = draft
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                afterWriteAhead({ store.writeAhead(key, ahead) }, IngressSend.Refused(WRITE_AHEAD_FAILED)) {
                    via.ingressSend(target, id, text, staged, deliverAs)
                }
            }
            val sent = sentAfterIngress(outcome, before, text, System.currentTimeMillis())
            if (outcome is IngressSend.Accepted) {
                // OMP holds it: the text and its files leave the editor. Nothing
                // was typed into the pane, so the terminal is not brought up.
                write(if (value.text == text) "" else value.text)
                // Its record, by request id, was written ahead (PHOTO-STEER-W). A steer
                // the server lists nowhere waits by this record and the server's word only.
                val kept = draft.copy(sent = sent, attachments = draft.attachments.filterNot { it.id in carried })
                save(if (deliverAs == "steer" && agentNamed(instance.agent, Harness.unlistedSteerAgents)) kept.waitingSteer(id, instance.path) else kept)
                outcome.state?.let { probeEpoch++; probeRead = ProbeRead(instance, IngressProbe.Live(it)) }
            } else {
                // Refused: nothing is queued, so nothing can be withdrawn. Uncertain keeps its record.
                save(draft.copy(sent = sent, queued = if (outcome is IngressSend.Refused) draft.queued - id else draft.queued))
            }
            sending = false
            // An OMP whose hooks lack Send refuses before anything left: typed into the
            // pane as one with no endpoint is, even when the tap raced the first probe.
            val typed = outcome == IngressSend.Absent ||
                outcome is IngressSend.Refused && outcome.reason == REASON_UNSUPPORTED && agentNamed(target.agent, setOf("omp"))
            if (outcome is IngressSend.Refused || outcome == IngressSend.Absent) posted?.let { outbox?.unsend(key.pane, it) }
            when {
                typed -> typeIn()
                outcome is IngressSend.Refused -> ComposerRefusal.endpoint(outcome, via, liveConnection)?.let { refusalNotice = it }
                else -> {}
            }
        }
    }

    /** The draft typed into the pane, with Enter when [submit]: Terminal, Insert, and Chat with no endpoint. */
    fun typeIn(submit: Boolean) {
        // The buttons say the same; this holds against a tap that raced them.
        if (sending || pending != null || steer.active || withdrawing != null || !draft.mayDeliver(draft.binding(boot, agentNow, instanceNow))) return
        // Every file uploaded for exactly this target, or nothing goes.
        if (attachState != AttachmentsState.None && attachState != AttachmentsState.Ready) return
        val staged = draft.attachments.mapNotNull { it.staged }
        val target = composerTarget() ?: return
        val text = value.text
        val before = draft.sent
        val via = connection
        // TC-RCPT-3: the name the composer shows now, kept for the notices about this delivery.
        val to = view?.composerTitle(key.pane)
        refusalNotice = null
        sending = true
        onDeliveryStart()
        val posted = outbox?.takeIf { reading && submit }?.post(key.pane, text)
        val seen = captureViewport()
        // Recorded before the text may leave, and on disk before the call:
        // should the app stop before the answer, it reads back as unconfirmed.
        save(draft.copy(sent = SentRecord(text, "", submit, SentState.Queued, System.currentTimeMillis(), to = to)))
        val ahead = draft
        scope.launch {
            // P1: where Chat sends by typing into an agent's pane, where that
            // session's history ends before the text goes; only a turn after
            // it can be this send.
            val watched = reading && submit && target.instance != null
            val historyFrom = target.instance?.takeIf { watched }?.let { instance ->
                withContext(Dispatchers.IO) { via.transcript(transcriptRequest(key.pane, instance, TranscriptRead.Tail)) }
                    .getOrNull().let { historyEnd(it, instance) }
            }
            val outcome = withContext(Dispatchers.IO) {
                afterWriteAhead({ store.writeAhead(key, ahead) }, Connection.Delivery.Refused(WRITE_AHEAD_FAILED)) {
                    via.deliver(target, text, submit, seen, staged, chat = reading)
                }
            }
            // Stored before anything re-enables: an uncertain record holds the
            // band, + Insert and the editor until Unlock, also after a restart.
            // Only a refusal, where nothing left, gives the earlier record back.
            save(draft.copy(sent = sentAfter(outcome, before, text, submit, System.currentTimeMillis(), to)))
            sending = false
            when (outcome) {
                is Connection.Delivery.Queued -> {
                    val p = Pending(outcome.receipt, text, submit, via, draft.attachments.map { it.id }.toSet(), watched, historyFrom, to,
                        submittedText = ptySubmittedBody(text, staged), submittedImages = staged.count { it.kind == io.github.erikfrish.herdline.core.AttachmentKind.IMAGE })
                    val answered = early.remove(outcome.receipt)
                    when {
                        answered != null -> settle(p, answered)
                        // Reconnected while it went: its answer cannot come.
                        liveConnection !== via -> settle(p, Connection.DeliveryUpdate.Uncertain(outcome.receipt))
                        else -> pending = p
                    }
                }
                is Connection.Delivery.Refused -> {
                    posted?.let { outbox?.unsend(key.pane, it) }
                    refusalNotice = ComposerRefusal(outcome.reason)
                }
                // Never "not sent": the Uncertain notice offers Check and Unlock.
                is Connection.Delivery.Uncertain -> {}
            }
        }
    }

    fun deliver(submit: Boolean) {
        if (sending || pending != null || steer.active || withdrawing != null || !draft.mayDeliver(draft.binding(boot, agentNow, instanceNow))) return
        if (attachState != AttachmentsState.None && attachState != AttachmentsState.Ready) return
        // omp's own editor holds the mirrored text: emptied first, so the delivery does not double it.
        tspLive?.takeIf { tspOn }?.clearEditor()
        if (endpointRoute(reading, draft.instance, submit, checkedPane)) {
            // The verb the button showed: Queue while a queueing runtime works.
            endpointSend(if (queueVerb) "queue" else "auto") { typeIn(submit) }
        } else {
            typeIn(submit)
        }
    }

    /** Send: a delivery with Enter, counted when the tap started one. */
    fun send() {
        val was = sending
        deliver(submit = true)
        sends = sendsAfterTap(sends, was, sending)
    }

    /**
     * The pane's steer: the paste alone first, then one Enter once its
     * receipt is confirmed and the pane shows it.
     */
    fun pasteSteer() {
        if (draft.attachments.isNotEmpty()) {
            refusalNotice = ComposerRefusal("attachment_steer")
            return
        }
        if (sending || pending != null || steer.active || withdrawing != null || !draft.mayDeliver(draft.binding(boot, agentNow, instanceNow))) return
        val target = composerTarget() ?: return
        val text = value.text
        val via = connection
        refusalNotice = null
        steerText = text
        steerBefore = draft.sent
        steerTarget = target
        steerFrom = null
        onDeliveryStart()
        val seen = captureViewport()
        steerOn(SteerEvent.Tap(steerEpoch))
        // As for Send: on disk before the paste may leave, so an editor gone
        // before the answer reads back unconfirmed. A failed write is a
        // refusal: nothing is pasted and the earlier record comes back.
        save(draft.copy(sent = SentRecord(text, "", true, SentState.Queued, System.currentTimeMillis())))
        val ahead = draft
        scope.launch {
            // As for a Chat PTY send (P1): only a user entry after this end of
            // the bound session's history can be this steer.
            steerFrom = target.instance?.let { instance ->
                withContext(Dispatchers.IO) { via.transcript(transcriptRequest(key.pane, instance, TranscriptRead.Tail)) }
                    .getOrNull().let { historyEnd(it, instance) }
            }
            val outcome = withContext(Dispatchers.IO) {
                afterWriteAhead({ store.writeAhead(key, ahead) }, Connection.SteerStart.Refused(WRITE_AHEAD_FAILED)) {
                    via.steer(target, text, seen)
                }
            }
            steerOn(SteerEvent.Started(outcome, liveEpoch))
            if (outcome is Connection.SteerStart.Staged) {
                early.remove(outcome.receipt)?.let { steerOn(SteerEvent.Answer(it, SystemClock.uptimeMillis())) }
            }
        }
    }

    /**
     * Steer: in Chat through the endpoint as an explicit steer, else
     * [pasteSteer]. Its own tap only; Send never becomes it.
     */
    fun steerStart() {
        if (draftBusy || !draft.mayDeliver(draft.binding(boot, agentNow, instanceNow)) || (holdsDraft && viewed != null && viewed != key.pane)) return
        tspLive?.takeIf { tspOn }?.clearEditor()
        if (endpointRoute(reading, draft.instance, submit = true, checkedPane = checkedPane)) {
            if (attachState != AttachmentsState.None && attachState != AttachmentsState.Ready) return
            if (draft.attachments.isNotEmpty() && !endpointSteer) return
            endpointSend("steer", ::pasteSteer)
        } else {
            pasteSteer()
        }
    }

    /** The slot's Steer: one tap, one steer; it flicks as Send does. */
    fun steerTap() {
        val was = sending || steer.active
        steerStart()
        sends = sendsAfterTap(sends, was, sending || steer.active)
    }

    /**
     * Check on an uncertain endpoint send: OMP's own durable record for its
     * id. It sends nothing; only a stored accept or refusal settles the
     * draft, and anything else leaves it held as it was.
     */
    fun ingressCheck() {
        val sent = draft.sent ?: return
        val id = ingressId(sent) ?: return
        val target = composerTarget()?.takeIf { it.instance != null } ?: return
        val via = connection
        checking = true
        checkUnknown = false
        scope.launch {
            val found = ingressChecked(withContext(Dispatchers.IO) { via.ingressStatus(target, id) })
            checking = false
            // Unlocked or replaced while the host was asked: that stands.
            if (draft.sent != sent) return@launch
            when (found) {
                IngressCheck.Accepted -> {
                    write(if (value.text == sent.text) "" else value.text)
                    // The draft was frozen since the tap, so the files it holds are the ones sent.
                    save(draft.copy(sent = sent.copy(state = SentState.Confirmed, at = System.currentTimeMillis()), attachments = emptyList()))
                    via.unlock(key.nodeId, key.session, key.pane)
                }
                is IngressCheck.Refused -> {
                    save(draft.copy(sent = null))
                    via.unlock(key.nodeId, key.session, key.pane)
                    refusalNotice = ComposerRefusal(found.reason)
                }
                IngressCheck.Unknown -> checkUnknown = true
            }
        }
    }

    /**
     * Takes [entry] back out of OMP's queue, then reads the queue again.
     * Refused before the call when the editor could not take it back.
     */
    fun withdraw(entry: IngressQueued) {
        val requestId = entry.requestId ?: return
        if (!withdrawRestorable(value.text, draftBusy)) {
            withdrawNote = R.string.ingress_withdraw_editor
            return
        }
        val target = composerTarget() ?: return
        val instance = target.instance ?: return
        val via = connection
        withdrawing = requestId
        withdrawNote = null
        probeEpoch++
        scope.launch {
            val done = withContext(Dispatchers.IO) { via.ingressWithdraw(target, requestId) }
            val fresh = withContext(Dispatchers.IO) { via.ingressState(target) }
            withdrawing = null
            probeEpoch++
            probeRead = fresh.getOrNull()?.let { ProbeRead(instance, it) }
            withdrawNote = done.fold({ if (it) null else R.string.ingress_withdraw_gone }, { R.string.ingress_withdraw_failed })
            // Withdrawn is taken back, not lost: its text and files into the
            // editor, after anything typed while the withdraw was on its way.
            // Send and Steer stayed off meanwhile (draftBusy). A withdraw with no
            // answer is remembered: a later "not waiting" may mean it took it.
            val answer = done.getOrNull()
            // A request this draft has no record of (sent before 10064) has no known text:
            // nothing is guessed from the queue, and the user is told.
            if (answer == true && draft.queued[requestId]?.text == null) withdrawNote = R.string.ingress_withdraw_text_unknown
            val back = draft.afterWithdraw(requestId, answer, value.text)
            if (answer == true || (requestId in draft.queued && requestId !in back.queued)) {
                value = TextFieldValue(back.text, TextRange(back.text.length))
            }
            save(back)
        }
    }

    /**
     * Steers queued follow-up [entry] into the running turn, then reads the
     * queue again. Only the runtime's answer moves it; a failure says so.
     */
    fun promote(entry: IngressQueued) {
        val requestId = entry.requestId ?: return
        val target = composerTarget() ?: return
        val instance = target.instance ?: return
        val via = connection
        withdrawing = requestId
        withdrawNote = null
        probeEpoch++
        scope.launch {
            val done = withContext(Dispatchers.IO) { via.ingressPromote(target, requestId) }
            val fresh = withContext(Dispatchers.IO) { via.ingressState(target) }
            withdrawing = null
            probeEpoch++
            probeRead = fresh.getOrNull()?.let { ProbeRead(instance, it) }
            withdrawNote = done.fold({ if (it) null else R.string.ingress_promote_gone }, { R.string.ingress_promote_failed })
        }
    }

    // The draft's target title, for the placeholder, the field's hint and the notices: its tab, as the header says it.
    // The displayed destination can outlive its transport, but never grants it permission.
    val titleWhere = presentation?.paneWhere(key.pane) ?: ""
    val draftTitle = presentation?.composerTitle(key.pane) ?: ""
    // The "Draft for …" strip names the destination in Herdr's own terms
    // ("workspace › tab"), never the agent's task title, which changes as
    // the agent works (lab.3 D2).
    val draftPath = titleWhere.takeIf { it.isNotEmpty() } ?: draftTitle
    // §9: a non-empty draft keeps its pane while the user views another.
    val mismatched = holdsDraft && viewed != null && viewed != key.pane && pending == null && !steer.active
    val targetGone = holdsDraft && check?.paneExists == false
    // The sent notice is a moment, not a state: it shows for a while after
    // the receipt, timed from the stored record, so also across a return or
    // a restart; then the slot is free again, whatever the wall clock does.
    val noticeSent = draft.sent
    var noticeLive by remember(noticeSent) { mutableStateOf((sentNoticeLeft(noticeSent, System.currentTimeMillis()) ?: 0L) > 0L) }
    LaunchedEffect(noticeSent) {
        awaitSentNoticeEnd(noticeSent)
        noticeLive = false
    }

    // Why Send is off before it is tapped: a disabled button cannot be
    // tapped to learn the reason, so the precheck's reason shows as the
    // same notice a refusal would, held steady by PrecheckHold.
    // Core images need ingress; neither confirmed pane route can send them.
    val coreImageFallback = connection.node.backend == Backend.HerdrCore &&
        confirmedPaneRoute(probe, checkedPane) && draft.attachments.any { it.kind == AttachmentKind.IMAGE }
    val sendGate = if (coreImageFallback) ComposerCheck.Gate(false, "core_image_needs_ingress") else
        composerSendGate(reading, probe, if (reading) check?.chatSend else check?.send, checkedPane)
    val precheck = sendGate?.takeIf { !it.ok && holdsDraft && binding == Binding.Bound && pending == null && !steer.active }?.reason
    val precheckHold = remember(key) { PrecheckHold(PRECHECK_SETTLE_MS) }
    // Re-reads the hold once a code may have settled, with no new frame.
    var settleTick by remember(key) { mutableStateOf(0) }
    LaunchedEffect(precheck) {
        delay(PRECHECK_SETTLE_MS)
        settleTick++
    }
    val steadyPrecheck = remember(precheck, settleTick) { precheckHold.observe(precheck, SystemClock.uptimeMillis()) }
    val blocked = refusal ?: steadyPrecheck
    // An unreadable instance at first open is usually just the first read
    // still on its way: shown only once it holds, while nothing may go anyway.
    var steadyUnknown by remember(key) { mutableStateOf(false) }
    LaunchedEffect(binding == Binding.InstanceUnknown) {
        steadyUnknown = false
        if (binding == Binding.InstanceUnknown) {
            delay(INSTANCE_SETTLE_MS)
            steadyUnknown = true
        }
    }
    // The one gate both buttons, the + menu and the larger editor share.
    val busy = draftBusy
    // The field locks while a delivery runs; unlocking a focused field shows the keyboard again.
    // A Send with the keyboard down drops focus first, so the keyboard stays down once it settles.
    val focusManager = LocalFocusManager.current
    LaunchedEffect(busy) { if (busy && !imeVisible) focusManager.clearFocus() }
    // Files hold the draft back until each is uploaded for this very target.
    val attachReady = attachState == AttachmentsState.None || attachState == AttachmentsState.Ready
    // Why Insert is off, named in the + menu; the desktop is never moved for it (TC-RCPT-4).
    val coreNeedsControl = connection.node.backend == io.github.erikfrish.herdline.data.Backend.HerdrCore &&
        view?.panes?.firstOrNull { it.id == key.pane }?.interactive != true
    val insertBlocked = if (coreNeedsControl && binding == Binding.Bound && !draft.blank && !draft.unsettled) {
        InsertBlock.Refused("takes_size")
    } else insertBlock(
        sending = sending || pending != null || steer.active,
        withdrawing = withdrawing != null,
        draft = draft,
        binding = binding,
        attachments = attachState,
        insert = check?.insert,
        desktopElsewhere = reading && desktop != key.pane,
    )
    val insertEnabled = insertBlocked == null
    val endpoint = endpointRoute(reading, draft.instance, submit = true, checkedPane = checkedPane)
    val gates = slotGates(
        free = !busy && draft.mayDeliver(binding) && attachReady && !mismatched,
        sendGate = sendGate,
        check = check,
        paneWorking = paneWorking,
        endpoint = endpoint,
        endpointSteer = endpointSteer,
        probe = probe,
        bound = draft.instance != null,
        staged = draft.attachments.isNotEmpty(),
        // The endpoint's steer where the program has one; the pane's paste is OMP's alone.
        steers = if (endpoint) agentNamed(draft.agent, Harness.steerAgents) else check?.program == "omp",
    )
    val sendEnabled = gates.sendEnabled
    val steerEnabled = gates.steerEnabled
    // Whether Steer is the working agent's verb here, from the route alone:
    // never from the text, so the slot's face does not flip while typing.
    val steerRoute = gates.steerRoute
    // Why Steer is off with text in the field, in Steer's own words: a disabled slot is never silent.
    val steerHold = silentSendHold(steerEnabled, holdsDraft, sending, draft.unsettled, resizingReason(check?.steer?.takeIf { !it.ok }?.reason))
    val rebind = NoticeAction(stringResource(R.string.composer_rebind)) {
        save(draft.rebound(boot, check?.agent, readInstance))
    }
    // Move here: offered where moveHere would go through; for unlocked text,
    // which may already be in its pane, only after a confirmation (R5); onto a
    // held tab, refused in words, not by a missing button (R6).
    val sourceUnlocked = draft.sent?.state == SentState.Unlocked
    val moveOffer = moveHereOffer(busy, viewed?.let { store.get(key.copy(pane = it)) }, sourceUnlocked)
    val moveHereAction = when (moveOffer) {
        MoveHereOffer.Offered -> NoticeAction(stringResource(R.string.composer_move_here), tag = "composer:move_here") {
            viewed?.let(::moveHere)
        }
        MoveHereOffer.ConfirmUnlocked -> NoticeAction(stringResource(R.string.composer_move_here), tag = "composer:move_here") {
            moveAsk = viewed
        }
        MoveHereOffer.TargetHeld, MoveHereOffer.Hidden -> null
    }
    val checkDescription = stringResource(R.string.composer_check_description)
    // The agent's own input box already holds text (lab.3 D9), seen by the
    // current check of this pane. Append inserts this draft after it, without
    // Enter; replacing it means clearing it in Terminal first, since no remote
    // clear exists that could not also reach an empty OMP prompt (where
    // Ctrl+C arms exit). Append is an Insert, so it shows only while Insert is
    // enabled; without it the notice names only the clear (TC-RCPT-5). Without
    // a current read of text in the box, nothing advises a clear.
    val remoteDraft = Notice(
        stringResource(if (insertEnabled) R.string.composer_remote_draft else R.string.composer_remote_draft_no_append),
        // The one action here that delivers the draft: filled.
        NoticeAction(stringResource(R.string.composer_append), tag = "composer:append", primary = true) { deliver(submit = false) }.takeIf { insertEnabled },
        NoticeAction(
            stringResource(R.string.composer_clear_in_terminal),
            description = stringResource(R.string.composer_clear_in_terminal_description),
            onClick = onOpenTerminal,
        ),
    ).takeIf { remoteDraftConfirmed(check) }

    val panel = if (checkedPane) QueuePanel.Hidden else if (unlistedSteers) unlistedQueuePanel(probe, draft, draft.instance?.path) else queuePanel(probe)
    // Which single notice the slot shows, highest priority first.
    val primary = when {
        // Held while offline: the unconfirmed delivery stays said (R8).
        binding == Binding.Offline && holdsDraft -> Notice(
            stringResource(if (draft.unsettled) R.string.composer_offline_held else R.string.composer_offline),
        )
        pending != null -> Notice(stringResource(R.string.composer_pending), warning = false)
        steer.active -> Notice(
            stringResource(
                if ((steer as? SteerPhase.Entering)?.waiting == "steer_not_shown") R.string.steer_not_shown else R.string.steer_pending,
            ),
            warning = false,
            // Steer's own progress keeps it in the slot.
            role = NoticeRole.Working,
        )
        // No Enter went: the paste may sit in the pane's input box.
        steer is SteerPhase.Left -> when (steerLeft((steer as SteerPhase.Left).reason)) {
            // Only the paste's confirmation is missing: what the box holds is unknown.
            SteerLeft.NotShown -> Notice(
                stringResource(R.string.steer_left_not_shown),
                NoticeAction(stringResource(R.string.composer_open_terminal), onClick = onOpenTerminal),
            )
            SteerLeft.Expired -> Notice(
                stringResource(R.string.steer_expired),
                NoticeAction(stringResource(R.string.composer_open_terminal), onClick = onOpenTerminal),
            )
            SteerLeft.Left -> Notice(
                stringResource(R.string.steer_left),
                NoticeAction(stringResource(R.string.composer_open_terminal), onClick = onOpenTerminal),
            )
        }
        // Sent through the endpoint: Check asks OMP for its record of the id.
        draft.sent?.state == SentState.Uncertain && ingressId(draft.sent) != null -> Notice(
            stringResource(if (checkUnknown) R.string.ingress_check_unknown else R.string.ingress_uncertain),
            NoticeAction(stringResource(R.string.composer_check), tag = "composer:ingress_check", description = stringResource(R.string.ingress_check_description)) {
                ingressCheck()
            }.takeIf { !checking },
            NoticeAction(stringResource(R.string.composer_unlock)) { unlockAsk = true },
        )
        // P1: in the pane's input box (a steer: in OMP's queue), not yet in the session's history.
        draft.sent?.state == SentState.InPane -> Notice(
            stringResource(inPaneNotice(draft.sent)),
            NoticeAction(stringResource(R.string.composer_check), description = checkDescription, onClick = onOpenTerminal),
            NoticeAction(stringResource(R.string.composer_unlock)) { unlockAsk = true },
            warning = inPaneWatched,
        )
        draft.sent?.state == SentState.Uncertain -> Notice(
            stringResource(R.string.composer_uncertain),
            NoticeAction(stringResource(R.string.composer_check), description = checkDescription, onClick = onOpenTerminal),
            // Asks first: the text may already be in the pane (lab.8.1 U).
            NoticeAction(stringResource(R.string.composer_unlock)) { unlockAsk = true },
        )
        binding == Binding.BootChanged -> Notice(stringResource(R.string.composer_restarted, draftTitle), rebind)
        binding == Binding.AgentChanged -> Notice(
            stringResource(R.string.composer_agent_changed, check?.agent ?: stringResource(R.string.composer_plain_terminal), draft.agent ?: stringResource(R.string.composer_plain_terminal)),
            rebind,
        )
        binding == Binding.AgentRestarted -> Notice(
            stringResource(R.string.composer_agent_restarted, check?.agent ?: draft.agent ?: ""),
            rebind,
        )
        // Written before this pane's session was read; Rebind binds it to the one read now.
        binding == Binding.InstanceUnknown && steadyUnknown -> Notice(
            stringResource(R.string.composer_instance_unknown),
            rebind.takeIf { draft.instance == null && readInstance != null },
        )
        // Onto a held tab the move is refused in words, not by a missing button (R6).
        mismatched && targetGone -> Notice(
            stringResource(if (moveOffer == MoveHereOffer.TargetHeld) R.string.composer_pane_gone_target_held else R.string.composer_pane_gone),
            moveHereAction,
        )
        mismatched -> Notice(
            stringResource(
                when {
                    moveOffer == MoveHereOffer.TargetHeld -> R.string.composer_draft_for_target_held
                    sourceUnlocked -> R.string.composer_draft_for_unlocked
                    else -> R.string.composer_draft_for
                },
                draftPath,
            ),
            NoticeAction(stringResource(R.string.composer_open_pane), tag = "composer:open_pane") { onOpenPane(key.pane) },
            moveHereAction,
        )
        // Released by Unlock: free to edit and send, but the first attempt
        // may have landed. Said until the user edits or dismisses it, or the
        // next delivery; it never sends anything. A safety notice, so it
        // wins over Send's own refusals (QA S-6a); Insert stays in the + menu.
        unlockedNoticeShown(draft) -> Notice(
            stringResource(R.string.composer_unlocked),
            NoticeAction(stringResource(R.string.composer_check), description = checkDescription, onClick = onOpenTerminal),
            NoticeAction(stringResource(R.string.composer_dismiss), tag = "composer:unlocked_dismiss") { save(acknowledged(draft)) },
        )
        // CT-1 S6: the pane read here isn't on the desktop, so the check
        // can't see its terminal. Insert keeps its own check; only the
        // labelled Show moves the desktop, and nothing is resent.
        blocked == "not_visible" && reading && desktop != key.pane -> Notice(
            stringResource(R.string.reason_target_unchecked, draftTitle),
            NoticeAction(stringResource(R.string.composer_insert_no_enter), tag = "composer:insert_no_enter") { deliver(submit = false) }.takeIf { insertEnabled },
            NoticeAction(stringResource(R.string.focus_reading_shared, draftTitle), tag = "composer:show_shared") { onShowShared(key.pane) },
        )
        // Steer has the slot, Queue this notice's labelled action: whichever
        // the route allows stays one visible tap away. A refusal or held
        // files outrank it; a held Steer says why here, in its words.
        steerRoute && queueVerb && refusal == null && attachReady -> Notice(
            steerHold?.let { stringResource(holdRes(it, SlotFace.Steer)) } ?: stringResource(R.string.steer_working_queue),
            NoticeAction(
                stringResource(R.string.composer_queue),
                tag = "composer:queue_action",
                enabled = sendEnabled,
            ) { send() },
            warning = false,
            role = NoticeRole.WorkingQueue,
        )
        blocked != null -> when (val code = blocked) {
            // The compact panel already explains this refusal and opens its full hook diagnostic.
            REASON_UNSUPPORTED -> if (panel is QueuePanel.Unsupported) null else Notice(reasonText(code ?: ""), cause = code)
            // Insert goes only where its own check passes; Send stays disabled.
            "agent_working" -> {
                val insert = NoticeAction(stringResource(R.string.composer_insert_no_enter), tag = "composer:insert_no_enter") { deliver(submit = false) }.takeIf { insertEnabled }
                // Steer, where the route has it, is the slot's own face.
                // Staged images on an OMP pane need a usable control endpoint: that is why there is
                // no Steer, ahead of any other reason. Else, where there is no Steer, the reason the
                // card gives for it (§3.5), else the plain one.
                val noControl = draft.attachments.isNotEmpty() && ompControlMissing(draft.agent, probe)
                val working = if (noControl) stringResource(R.string.omp_no_control) else
                    controlReason(draft.agent, HarnessKey.SteerQueue, R.string.control_steer_unavailable)
                        ?: stringResource(R.string.reason_agent_working)
                val steering = stringResource(if (endpointSteer) R.string.steer_help_endpoint else R.string.steer_help_short)
                Notice(
                    text = if (!steerRoute) working else steerHold?.let { stringResource(holdRes(it, SlotFace.Steer)) } ?: steering,
                    first = insert,
                    role = if (steerRoute) NoticeRole.Working else NoticeRole.Other,
                    fittedWorkingTexts = if (fit.reservesWorkingNotice(fittedChat, draft.agent, probe, checkedPane)) listOf(
                        working, steering, stringResource(R.string.composer_checking_steer),
                        stringResource(R.string.composer_checking_resizing_steer), stringResource(R.string.reason_unsettled),
                    ) else emptyList(),
                )
            }
            // The reason with the pane's actual rows; the offers are optional
            // and none of them lowers the 12-row rule (parent decision, lab.8).
            "too_short" -> {
                val tabZoomed = view?.panes?.firstOrNull { it.id == key.pane }
                    ?.let { p -> view?.tabs?.firstOrNull { it.id == p.tab } }?.zoomed
                val offered = offers(tabZoomed)
                val reason = shortPaneText(frame, key.pane)
                val actions = offered.mapNotNull { offer ->
                    when (offer) {
                        ShortPaneOffer.Zoom -> NoticeAction(stringResource(R.string.zoom_shared), tag = "composer:zoom", onClick = onZoom)
                        // The same field and draft stay; only the keyboard goes.
                        ShortPaneOffer.HideKeyboard -> NoticeAction(stringResource(R.string.composer_hide_keyboard), tag = "composer:hide_keyboard") {
                            keyboard?.hide()
                        }
                        ShortPaneOffer.Portrait -> null
                    }
                }
                Notice(
                    if (ShortPaneOffer.Portrait in offered) stringResource(R.string.composer_portrait_reaches_send, reason) else reason,
                    actions.getOrNull(0),
                    actions.getOrNull(1),
                )
            }
            // HG-VIS: the phone doesn't draw all of the target's box (OMP) or
            // its cursor row (any other pane). The draft stays as it is; only
            // the user shows more, never the app on its own.
            "editor_hidden", "target_not_visible" -> {
                val hide = NoticeAction(stringResource(R.string.composer_hide_keyboard), tag = "composer:hide_keyboard") {
                    keyboard?.hide()
                }.takeIf { imeVisible }
                Notice(reasonText(code ?: ""), hide)
            }
            // Advice to clear the box needs a current read of text in it.
            REMOTE_DRAFT -> remoteDraft
            // UR4: each unreadable-box cause says what was measured. Only rows
            // measured under the box, or OMP's measured question (UR4b), send
            // the user to Terminal. Insert, Steer's start and the precheck all
            // refuse before anything is written, so the words say "Nothing
            // sent"; a refused steer Enter is SteerPhase.Left, never this.
            "editor_list_below", "editor_dialog_open" -> Notice(
                reasonText(code ?: ""),
                NoticeAction(stringResource(R.string.composer_open_terminal), tag = "composer:open_terminal", onClick = onOpenTerminal),
            )
            // RZ-u-2: Herdr lays the pane out for whichever client last typed
            // into or focused it; focusing it here gives it this phone's size,
            // and the checks then read the real box again. Only on a tap; in
            // Chat on a pane the desktop isn't on, the words say it moves the
            // desktop too (CT-1 §6, case M), and it is the notice's one move.
            "pane_sized_elsewhere" -> {
                val moves = reading && desktop != key.pane
                Notice(
                    reasonText(code ?: "") + " " + stringResource(if (moves) R.string.fit_pane_moves_desktop else R.string.fit_pane_crops_desktop),
                    NoticeAction(
                        stringResource(if (moves) R.string.composer_fit_pane_moves else R.string.composer_fit_pane),
                        tag = "composer:fit_pane",
                        description = stringResource(if (moves) R.string.composer_fit_pane_moves_spoken else R.string.composer_fit_pane_spoken, draftTitle),
                    ) { onFitPane(key.pane) },
                )
            }
            "popup_open", "not_visible", "scrolled" -> Notice(
                reasonText(code ?: ""),
                NoticeAction(stringResource(R.string.composer_open_terminal), onClick = onOpenTerminal),
            )
            else -> Notice(stringResource(causeRes(code ?: "", panel), (panel as? QueuePanel.Unusable)?.reason.orEmpty()), cause = code)
        }
        !attachReady -> Notice(stringResource(R.string.attachment_held), warning = attachState != AttachmentsState.Uploading)
        // Chat shows a confirmed message as its own bubble: no notice repeats it.
        sentNoticeShown(draft.sent, value.text, noticeLive) && !(reading && draft.sent?.state == SentState.Confirmed) -> draft.sent?.let { sent ->
            val reuse = NoticeAction(stringResource(R.string.composer_reuse)) {
                val text = sent.text
                value = TextFieldValue(text, TextRange(text.length))
                save(draft.copy(text = text, selectionStart = text.length, selectionEnd = text.length))
            }
            Notice(
                stringResource(sentNoticeText(sent), sentNoticeName(sent, draftTitle)),
                if (sentNoticeChecks(sent)) NoticeAction(stringResource(R.string.composer_check), description = checkDescription, onClick = onOpenTerminal) else reuse,
                reuse.takeIf { sentNoticeChecks(sent) },
                warning = false,
            )
        }
        else -> null
    }
    // The slot's verb: Steer only where the shown notice leaves Queue in reach.
    val face = slotFace(steerRoute, queueVerb, primary?.role ?: NoticeRole.None)
    val slotEnabled = if (face == SlotFace.Steer) steerEnabled else sendEnabled
    val slotGate = if (face == SlotFace.Steer) check?.steer else check?.send
    val notice = primary ?: when (val hold = silentSendHold(slotEnabled, holdsDraft, sending, draft.unsettled, resizingReason(slotGate?.takeIf { !it.ok }?.reason)).takeUnless {
        reading && !mismatched && panel is QueuePanel.Unsupported
    }) {
        // Never a silent dead slot: while a reason settles, or the tap is
        // being checked, the slot says so in its own verb (lab.8 Chat
        // report), and names a resize the check sees right now (10018 RZ-text).
        null -> null
        SendHold.Unsettled -> Notice(stringResource(holdRes(hold, face)), role = if (face == SlotFace.Steer) NoticeRole.Working else NoticeRole.Other)
        else -> Notice(stringResource(holdRes(hold, face)), warning = false, role = if (face == SlotFace.Steer) NoticeRole.Working else NoticeRole.Other)
    }
    val slotHint = if (face == SlotFace.Steer) {
        stringResource(R.string.steer_route, draftTitle)
    } else {
        stringResource(R.string.chat_send_route, draftTitle).takeIf { reading }
    }
    val slotTap: () -> Unit = if (face == SlotFace.Steer) ::steerTap else ::send

    // U6-WRONG-TAB: the panel speaks of the draft's pane (its probe, queue and
    // withdraw); while the draft is for a pane other than the one read, it
    // would read as this tab's state, so only the slot's Draft for notice
    // speaks. The probe keeps running for queueSettled.
    if (reading && !mismatched) {
        // An unusable endpoint the notice names is said there, once: the panel's line of the same cause goes.
        IngressQueuePanel(
            besideNotice(panel, noticeCause(refusal, steadyPrecheck, notice?.cause)),
            withdrawing,
            withdrawNote,
            ::withdraw,
            onPromote = if (agentNamed(draft.agent, Harness.queueAgents)) ::promote else null,
        )
    }

    // Compact (J2): the notice is the field's top line (ComposerBand); its
    // actions sit in the band. Side: its own unpadded block above the band.
    if (fit.noticeBlock) {
        notice?.let {
            val modifier = Modifier.fillMaxWidth().padding(bottom = fit.noticeGap.dp).testTag("composer:notice")
            if (it.fittedWorkingTexts.isNotEmpty()) {
                FittedWorkingNotice(it.text, it.fittedWorkingTexts, it.first, accent, modifier)
            } else {
                NoticeRow(it, accent, modifier, padded = fit.noticePadded, lines = fit.noticeLines(LocalDensity.current.fontScale))
            }
        }
    }

    val chips: @Composable (Modifier) -> Unit = { modifier ->
        AttachmentChips(
            attachments = draft.attachments,
            progress = progress,
            target = composerTarget(),
            host = connection.node.title,
            enabled = !busy,
            onRemove = { removeAttachment(it.id) },
            onRetry = { withConsent { upload(it.id) } },
            modifier = modifier,
        )
    }
    // Compact and Side have no room for the chip row (J2): the To-line
    // counts the files and the larger editor shows their chips (§2.6).
    if (fit.chips) chips(Modifier)
    beforeInput?.invoke()
    // The To-line names the node first, qualified as Inbox and Tabs do when two share a name (W10152).
    val toHost = hostLabels((context.applicationContext as? HerdlineApp)?.connections?.collectAsState()?.value?.values?.map { it.node }.orEmpty())[connection.node.id]
        ?: connection.node.title
    if (modelSheet && controlOn && control != null) OmpModelSheet(control, rememberTspColors(accent)) { modelSheet = false }
    ComposerBand(
        value = value,
        onValueChange = ::edit,
        accent = accent,
        title = draftTitle,
        destinationMismatch = mismatched,
        view = presentation,
        toHost = toHost,
        toPane = if (mismatched) key.pane else viewed,
        sendHint = slotHint,
        agentStatus = check?.status,
        readOnly = busy || !sessionReady,
        fieldCanFocus = sessionReady,
        menu = menu,
        // Chat talks to the agent: the terminal-only keys stay in Terminal.
        menuItems = if (reading) menuItems - setOf(ComposerAction.Insert, ComposerAction.TerminalKeyboard) else menuItems,
        fit = fit,
        attachmentsLine = if (fit.chips) {
            null
        } else {
            attachmentsLine(draft.attachments, uploads.keys.toSet(), composerTarget())?.let { attachmentsLineText(it) }
        },
        noticeActions = if (fit.noticeBlock) emptyList() else listOfNotNull(notice?.first, notice?.second),
        inlineNotice = notice?.text?.takeIf { !fit.noticeBlock },
        onMenu = { menu = it },
        insertEnabled = insertEnabled,
        insertReason = insertBlocked?.let { stringResource(insertBlockRes(it)) },
        sendEnabled = slotEnabled,
        face = face,
        onInsert = { deliver(submit = false) },
        onSend = slotTap,
        sends = sends,
        onTerminalKeyboard = {
            menu = false
            onTerminalKeyboard()
        },
        onLargerEditor = {
            menu = false
            editorOpen = true
        },
        onFieldFocus = onFieldFocus,
        // In flight the draft is sending, not locked (QA HB2-w); held once it stays unconfirmed.
        locked = draft.unsettled && !waiting,
        inFlight = waiting,
        namesPane = !reading,
        // While Chat's agent works, the empty slot is its Stop; typing turns it back into Send or Steer.
        onStop = outbox?.takeIf { reading }?.of(key.pane)?.workingFooter?.takeIf { !it.stopping }?.onStop,
        focusAsk = focusAsk,
        tspBar = when {
            tspOn && tspLive != null -> {
                { TspBarParts(tspComposer(tspView.dock), tspLive, rememberTspColors(accent)) }
            }
            controlOn && control != null -> {
                {
                    val cost = remember(chatKept?.history?.entries) { chatKept?.history?.entries?.let { sessionCost(it) }?.takeIf { it > 0 }?.let { replyCost(it) } }
                    val scope = rememberCoroutineScope()
                    OmpControlBar(controlModels, cost, rememberTspColors(accent), onModel = { modelSheet = true }, onEffort = { scope.launch { control.cycleThinking() } })
                }
            }
            else -> null
        },
        onAttachImage = { menu = false; withConsent { pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) } },
        onAttachFile = { menu = false; withConsent { pickFiles.launch(arrayOf("*/*")) } },
        attachReason = when (attachBlocked) {
            null -> null
            AttachBlock.NotConnected -> stringResource(R.string.attach_not_connected)
            AttachBlock.Held -> stringResource(R.string.composer_locked_reason)
            AttachBlock.Sending -> stringResource(R.string.composer_sending)
            AttachBlock.Rebind -> stringResource(R.string.attach_confirm_pane)
            AttachBlock.NeedsAgent -> controlReason(draft.agent, HarnessKey.Media, R.string.control_attach_unavailable)
                ?: stringResource(R.string.attach_needs_agent)
            AttachBlock.Full -> stringResource(R.string.attach_full, MAX_ATTACHMENTS)
        },
    )

    consentAsk?.let { (node, action) ->
        ConfirmDialog(
            title = stringResource(R.string.attach_consent_title, node.title),
            text = stringResource(R.string.attach_consent_body, node.title),
            confirm = stringResource(R.string.attach_consent_ok, node.title),
            onConfirm = {
                consentAsk = null
                consent.grant(node)
                // The host may have changed under the dialog: then the action asks again.
                withConsent(action)
            },
            onDismiss = { consentAsk = null },
        )
    }

    if (unlockAsk) {
        ConfirmDialog(
            title = stringResource(R.string.composer_unlock),
            text = stringResource(R.string.composer_unlock_warning),
            confirm = stringResource(R.string.composer_unlock),
            onConfirm = {
                unlockAsk = false
                // Releases the pane only: the attempted text stays in the
                // editor, the record keeps that it may have landed, and the
                // next delivery is the user's own tap.
                connection.unlock(key.nodeId, key.session, key.pane)
                pending = null
                steer = SteerPhase.Idle
                save(unlocked(draft))
            },
            onDismiss = { unlockAsk = false },
        )
    }

    // Unlocked text may already be in its own pane: moving it here asks first (R5).
    moveAsk?.let { to ->
        ConfirmDialog(
            title = stringResource(R.string.composer_move_here),
            text = stringResource(R.string.composer_move_unlocked_warning, draftPath),
            confirm = stringResource(R.string.composer_move_here),
            onConfirm = {
                moveAsk = null
                moveHere(to)
            },
            onDismiss = { moveAsk = null },
        )
    }

    if (editorOpen) {
        LargerEditor(
            value = value,
            onValueChange = ::edit,
            accent = accent,
            title = draftTitle,
            agentStatus = check?.status,
            view = presentation,
            toHost = toHost,
            toPane = if (mismatched) key.pane else viewed,
            sendHint = slotHint,
            readOnly = busy || !sessionReady,
            fieldCanFocus = sessionReady,
            sendEnabled = slotEnabled,
            face = face,
            insertEnabled = insertEnabled,
            onInsert = { deliver(submit = false) },
            onSend = slotTap,
            sends = sends,
            onFieldFocus = onFieldFocus,
            onDismiss = { editorOpen = false },
            locked = draft.unsettled && !waiting,
            inFlight = waiting,
            notice = notice,
            chips = chips,
        )
    }

    // A held source or target refuses the move: the dialog's Replace and
    // Append are never offered onto text that may already be in its pane.
    moveConflict?.takeIf { !moveRefused(busy, store.get(key.copy(pane = it))) }?.let { to ->
        val toTitle = view?.composerTitle(to) ?: to
        AlertDialog(
            onDismissRequest = { moveConflict = null },
            title = { Text(stringResource(R.string.composer_has_draft, toTitle)) },
            text = { Text(stringResource(R.string.composer_has_draft_body)) },
            confirmButton = {
                TextButton(onClick = {
                    moveConflict = null
                    moveHere(to, MoveResolution.Replace)
                }) { Text(stringResource(R.string.composer_replace)) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        moveConflict = null
                        moveHere(to, MoveResolution.Append)
                    }) { Text(stringResource(R.string.composer_append)) }
                    TextButton(onClick = { moveConflict = null }) {
                        Text(stringResource(R.string.composer_cancel))
                    }
                }
            },
        )
    }
}

/** What Move here does when the target pane already holds a draft. */
internal enum class MoveResolution { Ask, Replace, Append }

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
    /** Deliveries Send has started: the face flicks as it grows. */
    sends: Int = 0,
    destinationMismatch: Boolean,
    onTerminalKeyboard: () -> Unit,
    onLargerEditor: () -> Unit,
    onFieldFocus: (Boolean) -> Unit,
    /** The draft is held (unsettled): read-only, and shown so (R1). */
    locked: Boolean,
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
    /** Stop the running turn: shown in the slot while the field is empty; null where no turn runs or none can stop. */
    onStop: (() -> Unit)? = null,
    /** Each increase focuses the field and shows the keyboard (a message's Quote or Edit). */
    focusAsk: Int = 0,
    /** omp-native's bar (model, rate, cost) for the band's bottom row; Send moves into it. Null: the band is one row. */
    tspBar: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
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
    // nothing is typed, Stop in its place. The two faces swap with a quick scale and fade.
    val tick = rememberTick()
    val motion = motionAllowed()
    val sendSlot: @Composable () -> Unit = {
        AnimatedContent(
            targetState = onStop != null && !hasText,
            transitionSpec = {
                if (motion) (scaleIn(glide(), initialScale = 0.6f) + fadeIn(tween(120))) togetherWith (scaleOut(tween(100), targetScale = 0.6f) + fadeOut(tween(100)))
                else fadeIn(tween(0)) togetherWith fadeOut(tween(0))
            },
            label = "sendOrStop",
        ) { stops ->
            if (stops) {
                StopButton(accent) { tick(); onStop?.invoke() }
            } else Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .widthIn(min = 48.dp)
                    // The accessibility node must say what the visuals say: a
                    // greyed Send is disabled even though the tap target stays
                    // clickable so the precheck notice explains the refusal
                    // (lab.3 D5).
                    .semantics { if (!sendEnabled) disabled() }
                    .clickable(enabled = sendEnabled, onClickLabel = sendHint, role = Role.Button) { tick(); onSend() }
                    .testTag("composer:send"),
                contentAlignment = Alignment.Center,
            ) {
                SendFace(sendEnabled, accent, face, sends)
            }
        }
    }
    val bandModifier = Modifier
        .fillMaxWidth()
        .heightIn(min = fit.bandMin.dp, max = if (tspBar == null) fit.bandMax.dp else androidx.compose.ui.unit.Dp.Infinity)
        .clip(shape)
        // A held draft's field is read-only and looks it (R1).
        .background(if (locked) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
        .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f), shape)
        .padding(start = 4.dp, end = 4.dp, top = fit.bandTop.dp, bottom = fit.band.dp)
    val fieldRow: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
        Box {
            Box(
                Modifier
                    .size(48.dp)
                    .clickable(role = Role.Button, onClick = { onMenu(true) })
                    .testTag("composer:plus"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.Add, stringResource(R.string.composer_menu), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            GlassMenu(expanded = menu, onDismissRequest = { onMenu(false) }) {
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
                                pasteInto(value, clipboardText(context), readOnly)?.let(onValueChange)
                            },
                        )
                    }
                }
            }
        }
        // The field's inner width, which the To-line is fitted to by display columns (U1-1).
        var fieldPx by remember { mutableIntStateOf(0) }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            readOnly = readOnly,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(accent),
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
                .onFieldFocus(onFieldFocus)
                .fieldState(locked, inFlight, lockedDescription, sendingDescription, hint)
                .onSizeChanged { fieldPx = it.width }
                .testTag("composer:field"),
            decorationBox = { inner ->
                // Two rows in every state (UR2, design 528f5b8 and 4bced42): the
                // To-line slot, then the placeholder or the typed text. Regular
                // holds the text row on the + and Send axis, so extra lines
                // and spare height go above; Compact centres the pair.
                val toLineDp = with(LocalDensity.current) { fit.toLine.sp.toDp() }
                val textRowDp = with(LocalDensity.current) { ComposerFit.FIELD_LINE.sp.toDp() }
                val axisGap = fit.axisGap(LocalDensity.current.fontScale).dp
                val expand = lines >= 2 && !fit.compact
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
                        Row(
                            Modifier
                                .height(toLineDp)
                                .padding(end = if (expand) EXPAND_TARGET.dp else 0.dp)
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
                        Box(Modifier.heightIn(min = textRowDp).testTag("composer:text_row")) {
                            if (!hasText) {
                                // While the To-line names the pane, the placeholder doesn't
                                // repeat it; the field's spoken hint always does.
                                val rowBlank = !(to || lockLine) && inlineNotice == null
                                Text(
                                    if (rowBlank) hint else stringResource(R.string.composer_message_empty),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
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
        noticeActions.forEach { a ->
            TextButton(
                onClick = a.onClick,
                enabled = a.enabled,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .then(a.tag?.let { Modifier.testTag(it) } ?: Modifier),
            ) { Text(a.label, maxLines = 1) }
        }
        if (tspBar == null) sendSlot()
    }
    // omp-native's own composer bar sits in the band's bottom row, left of Send; others keep the one row.
    if (tspBar == null) {
        Row(bandModifier, verticalAlignment = Alignment.Bottom, content = fieldRow)
    } else {
        Column(bandModifier) {
            // The field gives way first: weighted children are measured after the fixed bar row.
            Row(Modifier.fillMaxWidth().weight(1f, fill = false), verticalAlignment = Alignment.Bottom, content = fieldRow)
            // A fixed height and a fixed Send: the keyboard never shrinks this row.
            Row(
                Modifier.fillMaxWidth().height(48.dp).padding(start = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
            ) {
                tspBar()
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { sendSlot() }
            }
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
 * One notice in the single slot above the field: one sentence, ≤2 actions.
 * [warning] is false for a confirmation or a step in progress, which says
 * nothing is wrong. [cause] is the refusal code a plain reason notice says.
 */
private data class Notice(
    val text: String,
    val first: NoticeAction? = null,
    val second: NoticeAction? = null,
    val warning: Boolean = true,
    val cause: String? = null,
    /** Which notice this is, as far as the slot's face cares ([slotFace]). */
    val role: NoticeRole = NoticeRole.Other,
    val fittedWorkingTexts: List<String> = emptyList(),
)

/**
 * [primary] marks the action that delivers the draft (filled); the rest are
 * outlined. [description] replaces [label] for TalkBack when the label alone
 * would not say where the action leads. A disabled action stays shown.
 */
internal data class NoticeAction(
    val label: String,
    val tag: String? = null,
    val primary: Boolean = false,
    val description: String? = null,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/**
 * The regular notice block: its text, then its actions inline at the end
 * while the text fits one line beside them, or on their own row once it wraps.
 * A [Notice.warning] notice sits on the warning background; the rest keep the
 * same layout without it, so the budget is the same either way. Un[padded]
 * (the side column's [ComposerFit.Side]) it is always stacked, its text at
 * most [lines] (the larger editor shows it whole), and its actions
 * share the column's width, however narrow, each still 48 dp tall.
 */
@Composable
private fun NoticeRow(notice: Notice, accent: Color, modifier: Modifier = Modifier, padded: Boolean = true, lines: Int = NOTICE_LINES) {
    val colors = chatColors(accent)
    val actions = listOfNotNull(notice.first, notice.second)
    // Once the text wrapped beside the actions it stays stacked, so the layout never flips back and forth.
    var wrapped by remember(notice.text) { mutableStateOf(false) }
    val text = @Composable { textModifier: Modifier ->
        Text(
            notice.text,
            style = MaterialTheme.typography.bodySmall,
            color = if (notice.warning) colors.blocked else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (padded) Int.MAX_VALUE else lines,
            overflow = if (padded) TextOverflow.Clip else TextOverflow.Ellipsis,
            modifier = textModifier,
            onTextLayout = { if (!wrapped && actions.isNotEmpty() && it.lineCount > 1) wrapped = true },
        )
    }
    // A confirmation or a step in progress keeps the neutral style; the
    // warning block is only for why nothing may go.
    val block = (if (notice.warning) modifier.background(colors.warnBg, MaterialTheme.shapes.medium) else modifier)
        .padding(
            start = NOTICE_PAD_SIDE.dp,
            end = NOTICE_PAD_SIDE.dp,
            top = if (padded) NOTICE_PAD_TOP.dp else 0.dp,
            bottom = if (!padded) 0.dp else if (actions.isEmpty()) NOTICE_PAD_TOP.dp else NOTICE_PAD_UNDER_ACTIONS.dp,
        )
    if (wrapped || !padded) {
        Column(block, verticalArrangement = Arrangement.spacedBy(NOTICE_GAP.dp)) {
            text(Modifier)
            if (actions.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    actions.forEach { NoticeButton(it, colors, if (padded) Modifier else Modifier.weight(1f, fill = false)) }
                }
            }
        }
    } else {
        Row(block, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            text(Modifier.weight(1f))
            actions.forEach { NoticeButton(it, colors) }
        }
    }
}

/** Fit follows this actual layout. A frame losing Insert/Steer must not give the history extra rows. */
@Composable
internal fun FittedWorkingNotice(text: String, alternatives: List<String>, insert: NoticeAction?, accent: Color, modifier: Modifier = Modifier) {
    val colors = chatColors(accent)
    val style = MaterialTheme.typography.bodySmall
    val measurer = rememberTextMeasurer()
    val insertLabel = stringResource(R.string.composer_insert_no_enter)
    val buttonPadding = ButtonDefaults.ContentPadding
    val touchHeight = LocalMinimumInteractiveComponentSize.current
    BoxWithConstraints(
        modifier.background(colors.warnBg, MaterialTheme.shapes.medium)
            .padding(start = NOTICE_PAD_SIDE.dp, end = NOTICE_PAD_SIDE.dp, top = NOTICE_PAD_TOP.dp, bottom = NOTICE_PAD_UNDER_ACTIONS.dp),
    ) {
        val density = LocalDensity.current
        val width = Constraints(maxWidth = constraints.maxWidth)
        val textHeight = with(density) { alternatives.maxOf { measurer.measure(it, style, constraints = width).size.height }.toDp() }
        val labelHeight = with(density) { measurer.measure(insertLabel, ChatType.button, maxLines = 1).size.height.toDp() }
        val actionHeight = maxOf(NOTICE_ACTION.dp, touchHeight, labelHeight + buttonPadding.calculateTopPadding() + buttonPadding.calculateBottomPadding())
        Column(verticalArrangement = Arrangement.spacedBy(NOTICE_GAP.dp)) {
            Text(text, Modifier.heightIn(min = textHeight), color = colors.blocked, style = style)
            // Space only: no invisible button or stale action for TalkBack or taps.
            if (insert == null) Spacer(Modifier.height(actionHeight))
            else NoticeButton(insert, colors, Modifier.heightIn(min = actionHeight))
        }
    }
}

/**
 * One notice action: a Material button, 40 dp drawn in its 48 dp target;
 * filled when it delivers the draft, outlined otherwise, both in the
 * accent's text-safe variant. Its label ellipsizes when [modifier] narrows it.
 */
@Composable
private fun NoticeButton(action: NoticeAction, colors: ChatColors, modifier: Modifier = Modifier) {
    val target = modifier
        .then(action.tag?.let { Modifier.testTag(it) } ?: Modifier)
        .then(action.description?.let { d -> Modifier.semantics { contentDescription = d } } ?: Modifier)
    val label = @Composable { Text(action.label, style = ChatType.button, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    if (action.primary) {
        // accentText, not the raw accent: under white the NodeColors are
        // 2.9–3.3:1 (Teal 3.24), while their accentText (55% towards black in
        // light, white in dark) is over 10:1 under white or near-black ink.
        val dark = colors.bg.luminance() < 0.5f
        Button(
            onClick = action.onClick,
            enabled = action.enabled,
            modifier = target,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentText,
                contentColor = if (dark) Color(0xFF10151C) else Color.White,
            ),
        ) { label() }
    } else {
        OutlinedButton(
            onClick = action.onClick,
            enabled = action.enabled,
            modifier = target,
            // The raw accent is under 3:1 on the light warning block (Teal 2.85).
            border = BorderStroke(1.dp, colors.accentText),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.accentText),
        ) { label() }
    }
}

/**
 * The larger editor: an explicit full-height level over the session. Back or
 * ✕ returns with the draft intact; the field is the same state, never a copy.
 */
@Composable
private fun LargerEditor(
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
                    .navigationBarsPadding()
                    .imePadding(),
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
                BasicTextField(
                    value = value,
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
                        .onFieldFocus(onFieldFocus)
                        .fieldState(locked, inFlight, lockedDescription, sendingDescription, hint)
                        .testTag("composer:field"),
                )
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
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                            .testTag("composer:insert"),
                    ) {
                        Text(
                            stringResource(R.string.composer_insert_no_enter),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (insertEnabled) accent else MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA),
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
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .clickable(enabled = enabled, onClickLabel = hint, role = Role.Button, onClick = onSend)
            .testTag("composer:send"),
        contentAlignment = Alignment.Center,
    ) {
        SendFace(enabled, accent, face, sends)
    }
}

/** Stop the running turn: a filled round slot with a square, where Send sits. */
@Composable
private fun StopButton(accent: Color, onStop: () -> Unit) {
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .clickable(onClickLabel = stringResource(R.string.chat_stop), role = Role.Button, onClick = onStop)
            .testTag("composer:stop"),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(40.dp).background(accent, CircleShape), contentAlignment = Alignment.Center) {
            Box(Modifier.size(13.dp).background(Color.White, RoundedCornerShape(3.dp)))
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
private fun SendFace(enabled: Boolean, accent: Color, face: SlotFace, sends: Int) {
    val allowed = motionAllowed()
    val onSurface = MaterialTheme.colorScheme.onSurface
    val steers = face == SlotFace.Steer
    val fillTarget = when {
        steers && enabled -> accent.copy(alpha = 0.16f)
        steers -> Color.Transparent
        enabled -> accent
        else -> onSurface.copy(alpha = 0.08f)
    }
    // Steer's ink is onSurface: the accent over its own 16% tint falls under
    // 4.5:1 in several themes, and the border carries the accent instead.
    val inkTarget = when {
        steers && enabled -> onSurface
        steers -> onSurface.copy(alpha = 0.38f)
        enabled -> Color.White
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val fill by animateColorAsState(fillTarget, motionSpec(allowed, glide()), label = "sendFill")
    val ink by animateColorAsState(inkTarget, motionSpec(allowed, glide()), label = "sendInk")
    val edge by animateColorAsState(if (enabled) accent else onSurface.copy(alpha = 0.12f), motionSpec(allowed, glide()), label = "steerEdge")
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
    val popped = Modifier.graphicsLayer {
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
        // Send's own 40 dp circle with Steer's mark: a word made the button wider and squeezed the field.
        SlotFace.Steer -> Box(
            popped
                .size(40.dp)
                .background(fill, CircleShape)
                .border(1.5.dp, edge, CircleShape)
                .testTag("composer:steer"),
            contentAlignment = Alignment.Center,
        ) {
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
private fun paneRows(frame: RenderFrame?, pane: String): Int? =
    frame?.panes?.firstOrNull { it.id == pane }?.rect?.height

/** "Pane is N rows on Herdr: Send needs 12", or the version without N. */
@Composable
private fun shortPaneText(frame: RenderFrame?, pane: String): String =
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
private fun reasonText(reason: String): String = stringResource(reasonRes(reason))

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
        "unsupported_type" -> R.string.reason_unsupported_type
        "empty" -> R.string.reason_empty
        "dropped" -> R.string.reason_dropped
        REASON_UNSUPPORTED -> R.string.reason_endpoint_unsupported
        REASON_UNUSABLE -> R.string.reason_endpoint_unusable
        else -> if (reason.startsWith("editor_")) R.string.reason_editor_unrecognized else R.string.reason_unknown
    }

/** The clipboard's text, read locally for the composer's own paste. */
private fun clipboardText(context: Context): String {
    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip ?: return ""
    return (0 until clip.itemCount).joinToString("") { clip.getItemAt(it).coerceToText(context) }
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

private const val SENT_NOTICE_MS = 8_000L
/** How long a [SentState.Handed] notice offers Reuse, from the stored answer (TC-RCPT). */
private const val HANDED_NOTICE_MS = 60_000L
private const val PRECHECK_SETTLE_MS = 700L
private const val INSTANCE_POLL_MS = 5_000L
private const val INSTANCE_SETTLE_MS = 1_500L
/** How long an InPane send (P1) is watched for its turn in the history, from the receipt. */
private const val PTY_TURN_WATCH_MS = 20_000L
private const val PTY_TURN_POLL_MS = 1_000L

/** Answers kept while their delivery is still returning from the native core. */
private const val EARLY_ANSWERS = 8

/** How often an Enter waiting on the pane checks its window when no frame comes. */
private const val STEER_TICK_MS = 100L
