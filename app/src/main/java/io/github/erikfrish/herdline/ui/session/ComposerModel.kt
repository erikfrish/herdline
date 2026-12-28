package io.github.erikfrish.herdline.ui.session

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.content.res.Configuration
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Send
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AttachmentKind
import io.github.erikfrish.herdline.core.ComposerCheck
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.Harness
import io.github.erikfrish.herdline.core.IngressProbe
import io.github.erikfrish.herdline.core.IngressSend
import io.github.erikfrish.herdline.core.REASON_UNUSABLE
import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.core.TranscriptPage
import io.github.erikfrish.herdline.data.AttachmentsState
import io.github.erikfrish.herdline.data.Binding
import io.github.erikfrish.herdline.data.Draft
import io.github.erikfrish.herdline.data.DraftKey
import io.github.erikfrish.herdline.data.DraftStore
import io.github.erikfrish.herdline.data.SentRecord
import io.github.erikfrish.herdline.data.SentState
import io.github.erikfrish.herdline.ui.chat.ptyTurnLanded
import io.github.erikfrish.herdline.ui.chat.tsp.field
import io.github.erikfrish.herdline.ui.components.NOTICE_ACTION
import io.github.erikfrish.herdline.ui.components.NOTICE_GAP
import io.github.erikfrish.herdline.ui.components.NOTICE_LINE
import io.github.erikfrish.herdline.ui.components.NOTICE_LINES
import io.github.erikfrish.herdline.ui.components.NOTICE_PAD_TOP
import io.github.erikfrish.herdline.ui.components.NOTICE_PAD_UNDER_ACTIONS
import io.github.erikfrish.herdline.ui.components.Haptic
import kotlin.math.ceil
import kotlinx.coroutines.async
import kotlinx.coroutines.delay

/**
 * A delivery handed to the daemon and not yet settled, with the IDs of the
 * files it carried. [watched] (P1): Chat typed this into an agent's pane to
 * send it, so the read receipt makes it [SentState.InPane], not Sent;
 * [historyFrom] is where that session's history ended before it went, null
 * when unread.
 */
internal data class Pending(
    val receipt: String, val text: String, val submit: Boolean, val connection: Connection, val attachments: Set<String> = emptySet(),
    val watched: Boolean = false, val historyFrom: Long? = null, val to: String? = null,
    val submittedText: String? = null, val submittedImages: Int? = null,
    /** A slash command typed into the pane: settled on the receipt, so its record is Sent, not Handed. */
    val command: Boolean = false,
    val submittedHashes: List<String?> = emptyList(),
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
            if (ptyTurnLanded(page, instance, from, sent.submittedText ?: sent.text, sent.submittedImages ?: 0, sent.submittedHashes)) return true
            cursor = maxOf(cursor, page.end)
        }
        sleep(PTY_TURN_POLL_MS)
        val now = clock()
        until = ptyWatchDeadline(until, working(), now, PTY_TURN_WATCH_MS)
    } while (now < until)
    return false
}

/** Mirror attach::pastes, leaving old images-first submissions in their original form. */
internal fun ptySubmittedBody(text: String, files: List<io.github.erikfrish.herdline.core.Attachment>): String = buildString {
    var from = 0
    if (files.any { it.at != null }) {
        files.filter { it.kind == io.github.erikfrish.herdline.core.AttachmentKind.IMAGE }
            .sortedBy { it.at ?: 0 }.forEachIndexed { index, image ->
                val at = (image.at ?: 0).coerceIn(from, text.length)
                append(text, from, at)
                append("[Image #").append(index + 1).append(']')
                from = at
            }
    }
    val tail = length
    append(text, from, text.length)
    files.filter { it.kind == io.github.erikfrish.herdline.core.AttachmentKind.FILE }.forEach { file ->
        if (length > tail && !last().isWhitespace()) append(' ')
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
    reading && agentNamed(instance?.agent, Harness.steerAgents) && probe is IngressProbe.Live && !probe.state.idle &&
        (probe.basic?.steers ?: true)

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

/**
 * The feel of an endpoint send's answer: [Haptic.Sent] once the agent took it, [Haptic.Failed] when it was
 * refused, nothing for doubt (its notice offers Check) nor for a send [typed] into the pane instead, whose
 * own delivery answers for it.
 */
internal fun ingressCue(outcome: IngressSend, typed: Boolean): Haptic? = when {
    typed -> null
    outcome is IngressSend.Accepted -> Haptic.Sent
    outcome is IngressSend.Refused -> Haptic.Failed
    else -> null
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
 * A [detached] delivery already took its text out of the editor (Chat's
 * endpoint send, whose bubble holds it): the field is free meanwhile.
 * A change to the text, not a cursor move, takes in the Unlocked notice.
 */
internal fun editedDraft(draft: Draft, sending: Boolean, text: String, start: Int, end: Int, detached: Boolean = false): Draft? =
    if (!detached && (sending || draft.unsettled)) null
    else draft.copy(text = text, selectionStart = start, selectionEnd = end).let { if (text != draft.text) acknowledged(it) else it }

/**
 * Whether [next], arriving [sinceClearMs] after a send emptied the field of
 * [sent], is the keyboard committing the word it still held rather than the
 * user typing: then the field stays empty. Only within [LATE_COMMIT_MS], and
 * only for the sent text's own ending.
 */
internal fun lateCommit(sent: String, next: String, sinceClearMs: Long): Boolean =
    sinceClearMs in 0..LATE_COMMIT_MS && next.isNotBlank() && sent.trimEnd().endsWith(next.trim())

internal const val LATE_COMMIT_MS = 400L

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

/** Picked files dropped: the draft was held by a delivery in flight. */
internal const val PICKS_WHILE_BUSY = "picks_while_busy"

/** Picked files over the draft's limit, not added. */
internal const val PICKS_OVER_LIMIT = "picks_over_limit"

/** What a pick of [picked] files does to a draft holding [held]: how many it adds, and the refusal it says (null: none). */
internal data class PickOutcome(val added: Int, val refusal: String?)

/** A [busy] draft (a delivery holds it) takes none; else as many as fit under [MAX_ATTACHMENTS], and the rest are said. */
internal fun pickOutcome(picked: Int, held: Int, busy: Boolean): PickOutcome {
    val room = (io.github.erikfrish.herdline.data.MAX_ATTACHMENTS - held).coerceAtLeast(0)
    return when {
        busy -> PickOutcome(0, PICKS_WHILE_BUSY)
        picked > room -> PickOutcome(room, PICKS_OVER_LIMIT)
        else -> PickOutcome(picked, null)
    }
}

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
    /**
     * Fixed slots in every state (Regular): row 1 the field, row 2 the + and the chips on the left and the
     * one primary action on the right, and a notice as a line in the band above them, so a notice is
     * never its own card and [noticeBlock] does not apply. The compact and side fits keep their one row.
     */
    val twoRow: Boolean = false,
) {
    /**
     * The composer's height for a draft of [lines] lines, with or without a
     * notice, holding [attachments] files, at [fontScale]. An empty field is
     * as tall as a one-line draft: its To-line slot is reserved, so the first
     * keystroke moves nothing (UR2). The field's text is 24 sp a line; the dp
     * paddings and 48 dp targets do not scale. Attachments add their row
     * once, whatever their number or progress. A [twoRow] band adds its 48 dp
     * action row, and a 48 dp notice line while a notice shows.
     */
    fun heightDp(lines: Int, notice: Boolean, fontScale: Float = 1f, attachments: Int = 0): Int {
        val rows = (toLine + FIELD_LINE * lines.coerceIn(1, maxLines)) * fontScale
        val fieldRow = if (twoRow) maxOf(rows + 2 * field, ROW_TARGET.toFloat()) else rows + 2 * field
        val below = if (twoRow) ROW_TARGET.toFloat() else 0f
        val line = if (twoRow && notice) ROW_TARGET.toFloat() else 0f
        val band = (bandTop + band + fieldRow + axisGap(fontScale) + below + line).coerceIn(bandMin.toFloat(), bandMax.toFloat())
        val block = if (notice && noticeBlock && !twoRow) noticeBlockDp(fontScale) + noticeGap else 0f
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

        /** Every row of the two-row band that holds a control, and the notice line: Material's 48 dp target. */
        internal const val ROW_TARGET = 48

        /**
         * Portrait and the keyboard-down landscape: two rows in every state. Row 1 the field (its To-line
         * above the text where the pane is named), row 2 the + and the chips left, the primary action right,
         * 4 dp to the band's top. A notice is a 48 dp line above the field inside the band.
         */
        val Regular = ComposerFit(compact = false, maxLines = 5, outer = 8, band = 8, bandMin = 100, bandMax = 260, field = 0, onAxis = false, noticeBlock = true, noticeGap = 4, toLine = 16, bandTop = 4, chips = true, twoRow = true)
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
 * The refusal code a delivery under [binding] meets before anything is sent: the same rule a fresh
 * Send follows (a replaced agent, a daemon restart, an unread instance); null where it is bound.
 */
internal fun bindingRefusal(binding: Binding): String? = when (binding) {
    Binding.Bound -> null
    Binding.Offline -> "not_connected"
    Binding.BootChanged -> "boot_changed"
    Binding.AgentChanged -> "agent_changed"
    Binding.AgentRestarted -> "agent_restarted"
    Binding.InstanceUnknown -> "instance_unknown"
}

/** What a Retry tap does once the pane's agent was read anew. */
internal enum class RetryRoute {
    /** Bound to the instance the pane runs: it goes. */
    Send,

    /** The same session, resumed by a new process: bound to it without a question, then it goes. */
    Rebind,

    /** Another session runs in the pane: one action binds to it and sends, in the same tap. */
    AskNewSession,

    /** Nothing it could go to now: the reason is said, nothing goes. */
    Refuse,
}

/**
 * The route of a Retry under [binding], for a draft written for [bound] while the pane now runs
 * [now]: a restart or resume of that very chat (same agent, same session file) is no question.
 */
internal fun retryRoute(binding: Binding, bound: io.github.erikfrish.herdline.core.TranscriptIdentity?, now: io.github.erikfrish.herdline.core.TranscriptIdentity?): RetryRoute = when {
    binding == Binding.Bound -> RetryRoute.Send
    binding != Binding.AgentRestarted || now == null -> RetryRoute.Refuse
    bound != null && bound.agent.equals(now.agent, ignoreCase = true) && bound.path == now.path -> RetryRoute.Rebind
    else -> RetryRoute.AskNewSession
}

/**
 * This draft's pending send [id] once its answer took [step]: gone once the agent took it (Sent, or
 * shown in its queue) or it went into the pane instead; kept as failed, or as unconfirmed, until the
 * history shows it or the user takes it back.
 */
internal fun io.github.erikfrish.herdline.data.Draft.pendingAfter(id: String, step: BubbleStep): io.github.erikfrish.herdline.data.Draft = when (step) {
    BubbleStep.Sent, BubbleStep.Queued, BubbleStep.TypeIn -> withoutPending(listOf(id))
    BubbleStep.Failed, BubbleStep.FailedNoRetry -> pendingAt(id, io.github.erikfrish.herdline.data.PendingState.Failed)
    BubbleStep.Doubt -> pendingAt(id, io.github.erikfrish.herdline.data.PendingState.Unconfirmed)
}

/**
 * [call]'s answer, or [late] once [deadlineMs] passed with none. [call] runs in this scope, not the
 * caller's, so the caller goes on at the deadline; an answer after it is dropped.
 */
internal suspend fun <T> kotlinx.coroutines.CoroutineScope.answeredWithin(deadlineMs: Long, late: T, call: suspend () -> T): T {
    val answer = async { call() }
    return kotlinx.coroutines.withTimeoutOrNull(deadlineMs) { answer.await() } ?: late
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
internal fun resizingReason(reason: String?): Boolean = reason in RESIZING_REASONS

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
/** What Move here does when the target pane already holds a draft. */
internal enum class MoveResolution { Ask, Replace, Append }

private const val SENT_NOTICE_MS = 8_000L
/** How long a [SentState.Handed] notice offers Reuse, from the stored answer (TC-RCPT). */
private const val HANDED_NOTICE_MS = 60_000L
internal const val PRECHECK_SETTLE_MS = 700L
internal const val INSTANCE_POLL_MS = 5_000L
internal const val INSTANCE_SETTLE_MS = 1_500L

/** How long a send typed into the pane looks sent before its unconfirmed text shows in the field, held. */
internal const val TYPED_QUIET_MS = 8_000L
/** How long an endpoint send may go unanswered before it is uncertain (Check asks OMP); never longer. */
internal const val SEND_DEADLINE_MS = 15_000L
/** How long an InPane send (P1) is watched for its turn in the history, from the receipt. */
private const val PTY_TURN_WATCH_MS = 20_000L
private const val PTY_TURN_POLL_MS = 1_000L

/** Answers kept while their delivery is still returning from the native core. */
internal const val EARLY_ANSWERS = 8

/** How often an Enter waiting on the pane checks its window when no frame comes. */
internal const val STEER_TICK_MS = 100L
