package io.github.erikfrish.herdline.ui.session

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AttachmentKind
import io.github.erikfrish.herdline.core.AttachmentStager
import io.github.erikfrish.herdline.core.CommandRun
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.Harness
import io.github.erikfrish.herdline.core.IngressProbe
import io.github.erikfrish.herdline.core.IngressStateHub
import io.github.erikfrish.herdline.core.HostError
import io.github.erikfrish.herdline.core.hostError
import io.github.erikfrish.herdline.core.restartAgent
import io.github.erikfrish.herdline.core.IngressQueued
import io.github.erikfrish.herdline.core.IngressSend
import io.github.erikfrish.herdline.core.REASON_UNSUPPORTED
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Staging
import io.github.erikfrish.herdline.core.TranscriptRead
import io.github.erikfrish.herdline.core.Viewport
import io.github.erikfrish.herdline.core.composerTitle
import io.github.erikfrish.herdline.core.transcriptRequest
import io.github.erikfrish.herdline.core.tsp.TspReturned
import io.github.erikfrish.herdline.data.AttachConsent
import io.github.erikfrish.herdline.data.AttachmentsState
import io.github.erikfrish.herdline.data.Binding
import io.github.erikfrish.herdline.data.Draft
import io.github.erikfrish.herdline.data.DraftAttachment
import io.github.erikfrish.herdline.data.DraftKey
import io.github.erikfrish.herdline.data.DraftStore
import io.github.erikfrish.herdline.data.InstanceRead
import io.github.erikfrish.herdline.data.PendingSend
import io.github.erikfrish.herdline.data.appendText
import io.github.erikfrish.herdline.data.shifted
import io.github.erikfrish.herdline.data.withdrawnOffset
import io.github.erikfrish.herdline.data.withdrawnText
import io.github.erikfrish.herdline.data.PendingState
import io.github.erikfrish.herdline.data.SentRecord
import io.github.erikfrish.herdline.data.SentState
import io.github.erikfrish.herdline.data.attachmentsState
import io.github.erikfrish.herdline.core.isChatAgent
import io.github.erikfrish.herdline.ui.chat.ChatMemory
import io.github.erikfrish.herdline.ui.chat.Outgoing
import io.github.erikfrish.herdline.ui.chat.OutgoingPhase
import io.github.erikfrish.herdline.ui.chat.historyEnd
import io.github.erikfrish.herdline.ui.components.Haptic
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Keep the same newest-first list while browsing, even if another turn arrives. */
internal class PromptHistory(private val draft: TextFieldValue, private val prompts: List<String>, private val index: Int = -1) {
    val browsing: Boolean get() = index >= 0
    val value: TextFieldValue = if (browsing) prompts[index].let { TextFieldValue(it, TextRange(it.length)) } else draft

    fun move(older: Boolean): PromptHistory? {
        val next = if (older) index + 1 else index - 1
        if (next < -1 || next >= prompts.size) return null
        return PromptHistory(draft, prompts, next)
    }
}

/**
 * What the screen currently shows, handed to the [ComposerController] by
 * every composition. The controller never reads composition state itself:
 * everything a tap needs from the screen is in here.
 */
internal class ComposerInputs(
    val sessionReady: Boolean,
    /** True in Chat, where the composer reads [viewed] instead of Herdr's focus. */
    val reading: Boolean,
    val viewed: String?,
    val view: ShellView?,
    val viewport: Viewport?,
    /** The check's daemon run and agent for this pane, null until a check was made. */
    val boot: String?,
    val agent: String?,
    val instance: InstanceRead,
    /** Chat's memory, which shows a send at once as its bubble; null in Terminal. */
    val outbox: ChatMemory?,
    /** Empties omp's own editor, which mirrors the field, before a delivery. */
    val clearTspEditor: () -> Unit,
    val onDeliveryStart: () -> Unit,
    val captureViewport: () -> Viewport?,
    val onRetarget: (String) -> Unit,
    /** Plays the feel of a delivery's answer ([Haptic.Sent], [Haptic.Failed]); the tap has its own tick. */
    val cue: (Haptic) -> Unit = {},
) {
    companion object {
        /** Before the first composition: nothing may go. */
        val None = ComposerInputs(
            sessionReady = false, reading = false, viewed = null, view = null, viewport = null, boot = null, agent = null,
            instance = InstanceRead.Unread, outbox = null, clearTspEditor = {}, onDeliveryStart = {}, captureViewport = { null },
            onRetarget = {},
        )
    }
}

/**
 * The send, steer and attachment state machine of one destination's draft
 * (the part of the composer that is not layout). It owns its own scope, so
 * a delivery's outcome is recorded even when the user has left Chat: the
 * controller outlives its composable until nothing it started is waiting
 * for an answer any more, then persists the draft and releases itself.
 *
 * Handlers run on the main thread. State is Compose snapshot state, read by
 * the composable and written only here.
 */
internal class ComposerController(
    val key: DraftKey,
    private val store: DraftStore,
    private val context: Context,
    connection: Connection,
    dispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val onClosed: (ComposerController) -> Unit = {},
) {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + dispatcher)

    /** What the composition showed last: see [ComposerInputs]. */
    var inputs: ComposerInputs = ComposerInputs.None

    var connection by mutableStateOf(connection)
        private set
    private var stager = AttachmentStager(connection, context.contentResolver)
    val consent = AttachConsent.get(context)

    var draft by mutableStateOf(store.get(key) ?: Draft())
        private set

    // The one field: the larger editor shows the same state, never a copy.
    var value by mutableStateOf(TextFieldValue(draft.text, TextRange(draft.selectionStart, draft.selectionEnd)))
        private set
    var pending by mutableStateOf<Pending?>(null)
        private set

    // Between the tap and the native answer, which may read the host first.
    var sending by mutableStateOf(false)
        private set

    // A Chat endpoint send whose text left the editor with the tap: its bubble speaks for it, and the field is
    // the user's again meanwhile. A Send or Steer tapped before it answers goes right after it is accepted.
    var flight by mutableStateOf<String?>(null)
        private set
    private var afterFlight: (() -> Unit)? = null

    /** The editor is free while the delivery under way already left it ([flight]). */
    val detached: Boolean get() = flight != null

    // What the last send took out of the field, and when: the keyboard's late commit of its word is not typing.
    private var clearedText = ""
    private var clearedAt = Long.MIN_VALUE

    // Deliveries Send started here: each one flicks its icon, a refused tap none.
    var sends by mutableIntStateOf(0)
        private set
    private var refusalNotice by mutableStateOf<ComposerRefusal?>(null)

    /** The refusal code the notice slot says, unless it belongs to an older link. */
    val refusal: String? get() = refusalNotice?.on(connection)

    /** A refused act: its notice, and [Haptic.Failed]. */
    private fun refuse(notice: ComposerRefusal) {
        refusalNotice = notice
        inputs.cue(Haptic.Failed)
    }

    // A steer: its phase, the text it took and the record that text replaced.
    var steer by mutableStateOf<SteerPhase>(SteerPhase.Idle)
        private set
    private var steerText by mutableStateOf("")
    /**
     * The bubble of the send typed into the pane, while Chat shows it. The editor keeps that text until the history
     * has it, but shows none of it ([ComposerEditor]): the user sees it once, in the chat.
     */
    var typedBubble by mutableStateOf<Outgoing?>(null)
        private set

    /** The steer's bubble in Chat, until the history shows it; gone again if the pane did not take it. */
    private var steerBubble: Outgoing? = null
    private var steerBefore by mutableStateOf<SentRecord?>(null)
    private var steerTarget by mutableStateOf<Connection.ComposerTarget?>(null)

    // Where the bound session's history ended before the steer's paste.
    private var steerFrom by mutableStateOf<Long?>(null)

    // Chat's OMP endpoint for the draft's instance: the last probe, a Check under way or come back
    // empty, and a withdraw.
    var probeRead by mutableStateOf<ProbeRead?>(null)
        private set

    // The shared poll's read count when a send, Withdraw or Steer made its own read, or began one: a poll
    // begun before then answers for an older queue and is dropped, never laid over the fresh one.
    private var probeFloor = 0L
    var checking by mutableStateOf(false)
        private set

    // A session restart under way, or the reason the last one was refused.
    var restart by mutableStateOf<RestartPhase>(RestartPhase.Idle)
        private set
    // The last restart showed another would fail the same way (see restartGivesUp): no more offers.
    var restartGaveUp by mutableStateOf(false)
        private set
    var checkUnknown by mutableStateOf(false)
        private set
    var withdrawing by mutableStateOf<String?>(null)
        private set
    var withdrawNote by mutableStateOf<Int?>(null)
        private set

    // Move here onto a pane that already holds text asks which draft survives.
    var moveConflict by mutableStateOf<String?>(null)

    // UR3: the uploads under way, by attachment ID, and how far each got.
    // They belong to this destination: leaving it cancels them, and what
    // was picked reads back as not uploaded, to upload only on a tap.
    val uploads = mutableStateMapOf<String, Job>()
    val progress = mutableStateMapOf<String, Float?>()

    // Answers that came before their delivery returned from the native core.
    private val early = LinkedHashMap<String, Connection.DeliveryUpdate>()

    // QA HB2: the receipt and the steer steps are awaited here only, so the
    // composer stays on this pane until they settle (DraftStore.releasesComposer).
    val waiting: Boolean get() = sending || pending != null || steer.active

    /** A withdraw on its way holds the draft too: its request comes back into it. */
    val draftBusy: Boolean get() = waiting || draft.unsettled || withdrawing != null

    val binding: Binding get() = draft.binding(inputs.boot, inputs.agent, inputs.instance)
    val readInstance get() = (inputs.instance as? InstanceRead.Read)?.identity
    val holdsDraft: Boolean get() = value.text.isNotBlank() || draft.attachments.isNotEmpty()
    val probe: IngressProbe? get() = probeFor(probeRead, draft.instance)

    /** The probe in hand was asked while Herdr already read the pane working ([ProbeRead.askedWorking]). */
    val probeAskedWorking: Boolean get() = probe != null && probeRead?.askedWorking == true

    // An OMP whose endpoint lacks the control hooks is typed into under the native pane checks,
    // as one with no endpoint at all is: no choice to make, the same safety either way.
    val checkedPane: Boolean get() = draft.agent.equals("omp", ignoreCase = true) && probe is IngressProbe.Unsupported
    val endpointSteer: Boolean get() = endpointSteerReady(inputs.reading, draft.instance, probe)
    val queueVerb: Boolean get() = sendQueues(inputs.reading, draft.instance, probe)
    val steerEpoch: SteerEpoch get() = SteerEpoch(connection, inputs.boot)
    val attachState: AttachmentsState get() = attachmentsState(draft.attachments, uploads.keys.toSet(), composerTarget())

    private var persistJob: Job? = null
    private var collector: Job? = null
    private var collecting: Connection? = null
    private var watch: Job? = null
    private var holders = 0
    private var closed = false

    init {
        // The delivery answers, the in-flight mark, the hold of an unconfirmed pane and the steer's
        // window run here, not in the composition: they go on after the user left Chat.
        collect(connection)
        scope.launch { snapshotFlow { waiting }.collect { store.markInFlight(key, it) } }
        scope.launch {
            snapshotFlow { draft.sent?.state }.collect { state ->
                // The last delivery was never confirmed: the native core holds the pane
                // too, also after the app restarted, until the user unlocks it. Text
                // that is only in the pane's input box (P1) is held the same way.
                if (state == SentState.Uncertain || state == SentState.InPane) this@ComposerController.connection.hold(key.nodeId, key.session, key.pane)
            }
        }
        scope.launch {
            snapshotFlow { steer is SteerPhase.Entering }.collectLatest { entering ->
                // Enter is asked again on each new frame while the pane catches up,
                // and the window closes even when no frame comes.
                while (entering) {
                    delay(STEER_TICK_MS)
                    steerOn(SteerEvent.Tick(SystemClock.uptimeMillis()))
                }
            }
        }
        persist()
    }

    // ---- the draft ----

    private fun putDraft(next: Draft) {
        if (next.text != draft.text) history = null
        if (next.sent?.receipt != draft.sent?.receipt) checkUnknown = false
        if (next.text != markedText) {
            blocks = emptyList()
            markedText = next.text
        }
        // An image's place never lies past the text it sits in, whichever path wrote the text.
        draft = if (next.attachments.any { (it.at ?: 0) > next.text.length }) {
            next.copy(attachments = next.attachments.map { a -> if ((a.at ?: 0) > next.text.length) a.copy(at = next.text.length) else a })
        } else next
        persist()
    }

    fun save(update: Draft) {
        putDraft(update.copy(updatedAt = System.currentTimeMillis()))
    }

    // Persist a little after typing stops, and always on leaving. Each save takes the
    // destination's generation when it is scheduled: one overtaken by a write-ahead
    // record is dropped instead (lab.8.1 L1).
    private fun persist() {
        val generation = store.generation(key)
        persistJob?.cancel()
        persistJob = scope.launch {
            delay(300)
            store.put(key, draft, generation)
        }
    }

    /** Stores the draft now, without waiting out the debounce: the app is going to the background and may be killed there. */
    fun flush() {
        persistJob?.cancel()
        store.put(key, draft)
    }

    /**
     * The long pastes in the field, as the agent's editor keeps them: drawn as one label each while
     * [PasteBlock.collapsed], the text under them whole and what is sent. Not stored: a draft read back
     * shows its text open.
     */
    var blocks by mutableStateOf<List<PasteBlock>>(emptyList())
        private set
    private var markedText = draft.text

    /** Collapses or expands one pasted block; the text is never touched. */
    fun toggleBlock(id: Int) {
        blocks = blocks.map { if (it.id == id) it.copy(collapsed = !it.collapsed) else it }
    }

    /** Images sit where they were attached in the text only on a route that pastes them there. */
    val inlineImages: Boolean get() = inlineImages(connection.node.backend, draft.agent ?: inputs.agent)

    fun write(text: String, cursor: Int = text.length) {
        blocks = emptyList()
        value = TextFieldValue(text, TextRange(cursor))
        save(draft.copy(text = text, selectionStart = cursor, selectionEnd = cursor))
    }

    private var history: PromptHistory? = null

    fun browseHistory(older: Boolean, prompts: () -> List<String>) {
        val current = history ?: if (older) PromptHistory(value, prompts()) else return
        val next = current.move(older) ?: return
        // A deliberate recall right after Send isn't a late keyboard commit.
        applyEdit(next.value)
        if (value == next.value) history = next.takeIf { it.browsing }
    }

    // Every edit, typed, IME-committed or pasted, goes through here and reads
    // the state when it arrives: a frozen draft ignores it (lab.8.1 M1).
    fun edit(next: TextFieldValue) {
        if (value.text.isEmpty() && lateCommit(clearedText, next.text, SystemClock.uptimeMillis() - clearedAt)) return
        applyEdit(next)
    }

    private fun applyEdit(next: TextFieldValue) {
        if (!inputs.sessionReady) return
        // The first text of an empty draft binds it to the instance in the pane now, not to what
        // the pane showed when the draft last followed it (still unread on a fresh install).
        val from = draft.takeIf { it.blank }?.let { it.followed(inputs.boot, inputs.agent, inputs.instance) ?: it } ?: draft
        val edited = editedDraft(from, waiting, next.text, next.selection.start, next.selection.end, detached) ?: return
        // The edit moves what is placed in the text with it: images and pasted blocks.
        val span = if (blocks.isEmpty() && edited.attachments.isEmpty() && next.text.length - value.text.length <= 10) null
            else editSpan(value.text, next.text, value.selection.min, value.selection.max)
        val placed = if (span == null) edited else edited.copy(attachments = edited.attachments.movedBy(span))
        if (span != null) {
            blocks = blocks.edited(span, next.text)
        } else if (next.selection.collapsed) {
            blocks.firstOrNull { it.collapsed && next.selection.start > it.start && next.selection.start < it.end }?.let { toggleBlock(it.id) }
        }
        markedText = next.text
        value = next
        refusalNotice = null
        // An ended steer's notice goes with the user's next edit.
        steer = SteerPhase.Idle
        save(placed)
        if (from.blank && !edited.blank && edited.instance == null && isChatAgent(edited.agent)) bindToPaneNow()
    }

    /** Reads the pane's instance right away, not at the next poll, for a draft just written from empty. */
    private fun bindToPaneNow() {
        val pane = key.pane
        scope.launch {
            val read = connection.composerInstance(pane).getOrNull() ?: return@launch
            draft.boundAtFirstWrite(inputs.boot, inputs.agent, InstanceRead.Read(read))?.let(::save)
        }
    }

    /**
     * Shared [text] and [files] added after the draft as if typed and picked, the cursor kept where it was unless it
     * stood at the end. False when the draft is held by a delivery or the session is not ready: nothing changes then.
     * With [files] an empty draft binds to [target], the agent the user picked, not to what the pane reads as now.
     */
    fun receive(text: String, files: List<DraftAttachment> = emptyList(), target: Connection.ComposerTarget? = null): Boolean {
        if (files.isNotEmpty() && (!inputs.sessionReady || draftBusy)) return false
        val first = draft.blank
        if (text.isNotEmpty()) {
            val joined = appendText(value.text, text)
            val atEnd = value.selection.start == value.text.length && value.selection.end == value.text.length
            val selection = if (atEnd) TextRange(joined.length) else value.selection
            edit(TextFieldValue(joined, selection))
            if (value.text != joined) return false
        }
        if (files.isEmpty()) return true
        val from = if (first && target != null) draft.rebound(target.boot, target.agent, target.instance) else draft
        save(from.copy(attachments = from.attachments + files.sharedAt(value.text.length, inlineImages)))
        flush()
        return true
    }

    /** The user declined the upload: shared files stay in the draft, not uploaded, until a tap or Remove. */
    fun holdSharedFiles() {
        if (draft.attachments.any { it.awaitsUpload }) save(draft.copy(attachments = draft.attachments.map { it.copy(awaitsUpload = false) }))
    }

    /** Reuse: the sent text back into the field. */
    fun reuse(text: String) {
        value = TextFieldValue(text, TextRange(text.length))
        save(draft.copy(text = text, selectionStart = text.length, selectionEnd = text.length))
    }

    fun rebind() {
        save(draft.rebound(inputs.boot, inputs.agent, readInstance))
    }

    fun acknowledge() {
        save(acknowledged(draft))
    }

    /**
     * Releases the pane only: the attempted text stays in the
     * editor, the record keeps that it may have landed, and the
     * next delivery is the user's own tap.
     */
    fun unlock() {
        connection.unlock(key.nodeId, key.session, key.pane)
        pending = null
        steer = SteerPhase.Idle
        save(unlocked(draft))
    }

    /** An empty draft follows the pane. A written one never changes instance; after a proved reconnect
     * it can renew only the link, and only once the host reads that very instance again. */
    fun follow() {
        if (!waiting) draft.followed(inputs.boot, inputs.agent, inputs.instance)?.let(::save)
    }

    /** What the queue's settle made of the draft: its text may come back into the field. */
    fun settleQueue(settled: Draft) {
        if (settled.text != draft.text) value = TextFieldValue(settled.text, TextRange(settled.text.length))
        save(settled)
    }

    /**
     * The history shows [sent]'s turn: the record is Confirmed, its text and files leave the
     * editor and the pane is released. False when the draft's record has moved on meanwhile.
     */
    fun landed(sent: SentRecord): Boolean {
        if (draft.sent != sent) return false
        write(if (value.text == sent.text) "" else value.text)
        // The draft is held since the tap, so the files it holds are the ones sent.
        save(draft.copy(sent = sent.copy(state = SentState.Confirmed, at = System.currentTimeMillis()), attachments = emptyList()))
        connection.unlock(key.nodeId, key.session, key.pane)
        return true
    }

    /**
     * A message's Quote, Edit, or Rewind in Chat lands here; nothing is sent. False while the
     * composer cannot take text yet: the words wait, never dropped. A held draft refuses in words.
     * When [replace] is true, [words] replaces the current field text; otherwise it appends after a blank line.
     */
    fun prefill(words: String, replace: Boolean = false): Boolean {
        if (!inputs.sessionReady) return false
        if (!detached && (waiting || draft.unsettled)) {
            refuse(ComposerRefusal("unsettled"))
            return true
        }
        val text = if (replace || value.text.isBlank()) words else value.text.trimEnd() + "\n\n" + words
        edit(TextFieldValue(text, TextRange(text.length)))
        return true
    }

    // ---- the link ----

    /** Exactly this pane, agent and instance, as the draft was bound to them. */
    fun composerTarget(): Connection.ComposerTarget? =
        if (!inputs.sessionReady || connection.state.value !is Connection.State.Connected) null else Connection.ComposerTarget(
            nodeId = key.nodeId,
            session = key.session,
            boot = draft.boot ?: inputs.boot ?: return null,
            pane = key.pane,
            agent = draft.agent,
            instance = draft.instance,
        )

    /** The composition's connection: a reconnect replaces it, and no answer can come any more for an earlier one. */
    fun bind(link: Connection) {
        if (link !== connection) {
            connection = link
            stager = AttachmentStager(link, context.contentResolver)
        }
        pending?.let { p ->
            if (p.connection !== link) {
                pending = null
                save(draft.copy(sent = SentRecord(p.text, p.receipt, p.submit, SentState.Uncertain, System.currentTimeMillis(), to = p.to)))
            }
        }
        if (collector == null || link !== collecting) collect(link)
    }

    private fun collect(link: Connection) {
        collector?.cancel()
        collecting = link
        collector = scope.launch {
            link.deliveries.collect { update ->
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
    }

    private fun settle(p: Pending, update: Connection.DeliveryUpdate) {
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
                val matched = next.copy(
                    sent = next.sent?.copy(
                        submittedText = p.submittedText, submittedImages = p.submittedImages, submittedHashes = p.submittedHashes,
                        state = if (p.command) SentState.Confirmed else next.sent.state,
                    ),
                )
                if (!p.watched) value = TextFieldValue(next.text, TextRange(next.text.length))
                save(matched)
            }
            is Connection.DeliveryUpdate.Uncertain -> save(
                draft.copy(sent = SentRecord(p.text, p.receipt, p.submit, SentState.Uncertain, System.currentTimeMillis(), to = p.to)),
            )
        }
    }

    // ---- the steer ----

    /** Moves the steer on by [event], records its outcome, and runs the one call it asks for. */
    fun steerOn(event: SteerEvent) {
        val was = steer
        val step = was.on(event)
        if (step.phase == was && step.effect == SteerEffect.None) return
        steer = step.phase
        if (step.phase is SteerPhase.Refused || step.phase is SteerPhase.Left || step.phase == SteerPhase.Uncertain) {
            steerBubble?.let { inputs.outbox?.unsend(key.pane, it) }
            steerBubble = null
            typedBubble = null
        }
        val now = System.currentTimeMillis()
        when (val phase = step.phase) {
            is SteerPhase.Pasting, is SteerPhase.Entered -> if (phase != was) {
                save(draft.copy(sent = SentRecord(steerText, phase.awaiting ?: "", true, SentState.Queued, now)))
            }
            SteerPhase.Sent -> {
                // The Enter's receipt is the pane's, not the agent's: the editor
                // keeps the text until the history shows the steer (P1 watch).
                save(draft.copy(sent = steerEntered(steerText, was.awaiting ?: "", steerFrom, now)))
                if (was != SteerPhase.Sent) inputs.cue(Haptic.Sent)
            }
            SteerPhase.Uncertain -> save(draft.copy(sent = SentRecord(steerText, was.awaiting ?: "", true, SentState.Uncertain, now)))
            is SteerPhase.Refused -> {
                save(draft.copy(sent = steerBefore))
                refuse(ComposerRefusal(phase.reason))
            }
            // The paste sits in the pane's box, settled; the draft stays here.
            is SteerPhase.Left -> save(draft.copy(sent = steerBefore))
            else -> {}
        }
        when (step.effect) {
            SteerEffect.AskEnter -> {
                val paste = (step.phase as? SteerPhase.Entering)?.paste ?: return
                val target = steerTarget ?: return
                if (holders == 0) {
                    // Nobody draws the pane any more, so there is no viewport to check an Enter
                    // against: none goes, and the window closes as for a pane that never showed it.
                    steerOn(SteerEvent.EnterAnswer(Connection.SteerEnter.Waiting(DETACHED_WAITING), SystemClock.uptimeMillis()))
                    return
                }
                val via = connection
                // On disk before Enter may go: a restart after it reads back
                // unconfirmed, never enters again and never re-arms Send.
                inputs.onDeliveryStart()
                val seen = inputs.captureViewport()
                save(draft.copy(sent = SentRecord(steerText, paste, true, SentState.Queued, System.currentTimeMillis())))
                val ahead = draft
                scope.launch {
                    val outcome = afterWriteAhead({ withContext(Dispatchers.IO) { store.writeAhead(key, ahead) } }, Connection.SteerEnter.Refused(WRITE_AHEAD_FAILED)) {
                        via.steerEnter(target, paste, seen)
                    }
                    steerOn(SteerEvent.EnterAnswer(outcome, SystemClock.uptimeMillis()))
                    // Its Enter may have been answered before this call returned.
                    if (outcome is Connection.SteerEnter.Queued) {
                        early.remove(outcome.receipt)?.let { steerOn(SteerEvent.Answer(it, SystemClock.uptimeMillis())) }
                    }
                }
            }
            SteerEffect.Cancel -> connection.steerCancel(key.nodeId, key.session, key.pane)
            SteerEffect.None -> {}
        }
    }

    /** A new frame: the pane may show the steered text now. */
    fun onFrame() = steerOn(SteerEvent.Frame(SystemClock.uptimeMillis()))

    /** The link or daemon run changed under a steer. */
    fun onEpoch() = steerOn(SteerEvent.Epoch(steerEpoch))

    // ---- delivery ----

    /**
     * Writes to [to] instead: the text moves there unless that pane has a
     * draft of its own, which the user is then asked about. Nothing is sent.
     */
    fun moveHere(to: String, resolution: MoveResolution = MoveResolution.Ask) {
        if (!inputs.sessionReady) return
        val there = connection.composerCheck(to, inputs.viewport)
        val moving = draft.copy(text = value.text, selectionStart = value.selection.start, selectionEnd = value.selection.end)
        val outcome = moveDraft(
            store, key, moving, waiting, key.copy(pane = to),
            there?.boot, there?.agent, resolution, System.currentTimeMillis(),
        )
        when (outcome) {
            MoveOutcome.Refused -> {
                moveConflict = null
                // Name the held side: this tab's own delivery, or the draft's (lab.8.1 N3).
                refuse(ComposerRefusal(if (store.get(key.copy(pane = to))?.unsettled == true) MOVE_TARGET_HELD else MOVE_UNSETTLED))
            }
            MoveOutcome.Conflict -> moveConflict = to
            MoveOutcome.Unchanged -> {}
            MoveOutcome.Followed -> inputs.onRetarget(to)
            is MoveOutcome.Moved -> {
                value = TextFieldValue("")
                putDraft(outcome.source)
                inputs.onRetarget(to)
            }
        }
    }

    /**
     * Sends the draft, or the failed send [again], through Chat's OMP endpoint as [deliverAs]. Only an
     * instance that publishes no endpoint, known before anything left, runs [typeIn] instead (with the text
     * back in the editor); every other answer stands, and doubt is uncertain.
     *
     * In Chat the text and files leave the editor with the tap: the bubble shows them Sending, and the
     * field is the user's again at once ([flight]). The answer moves the bubble on: Sent, or Failed with
     * Retry and Edit. Only doubt brings the text back into an empty editor, held there as before, so
     * Check and Unlock still speak for exactly the text that may have landed.
     */
    private fun endpointSend(deliverAs: String, typeIn: (Outgoing?) -> Unit, again: Outgoing? = null) {
        // A closed controller's scope runs nothing: a bubble posted here would say "Sending…" for ever.
        if (closed) return
        val target = composerTarget() ?: return
        val instance = target.instance ?: return
        val files = again?.files ?: draft.attachments
        val staged = positioned(files, inlineImages)
        val carried = files.map { it.id }.toSet()
        val text = again?.text ?: value.text
        val before = draft.sent
        val via = connection
        val id = UUID.randomUUID().toString()
        val now = inputs
        refusalNotice = null
        sending = true
        now.onDeliveryStart()
        val outbox = now.outbox?.takeIf { now.reading }
        // Sent again (after Unlock, say): the new request takes the old bubble's place, never a ghost beside it.
        val replaced = if (again == null) outbox?.of(key.pane)?.outbox?.let { io.github.erikfrish.herdline.ui.chat.replacedBy(it, text) }.orEmpty() else emptyList()
        replaced.forEach { outbox?.unsend(key.pane, it) }
        val gone = replaced.mapNotNull { it.record }
        val queues = deliverAs == "steer" || deliverAs == "queue"
        // Every send answers the tap with its bubble, one that will wait in the agent's queue too.
        val posted = outbox?.post(key.pane, text, files, record = id)?.also { it.session = instance.path }
        val detach = (posted != null || (queues && now.reading)) && again == null
        // The bubble (or the queue strip) holds the send now: the editor empties at once and stays the user's.
        val left = if (detach) {
            value = TextFieldValue("")
            clearedText = text
            clearedAt = SystemClock.uptimeMillis()
            draft.copy(text = "", selectionStart = 0, selectionEnd = 0, attachments = draft.attachments.filterNot { it.id in carried }, queued = draft.queued - gone.toSet()).withoutPending(gone)
        } else draft.copy(queued = draft.queued - gone.toSet()).withoutPending(gone)
        if (detach) flight = id
        if (queues && now.reading) {
            val current = (probeRead?.probe as? IngressProbe.Live)
            if (current != null) {
                val entry = IngressQueued(id, text, if (deliverAs == "steer") "steering" else "followUp")
                bumpProbe()
                probeRead = ProbeRead(instance, IngressProbe.Live(current.state.copy(queued = current.state.queued + entry), current.basic))
            }
        }
        // As for the pane route: on disk before the request may leave, so a
        // restart before the answer reads back unconfirmed, with the id Check asks for.
        // The text and files this request carries are kept by its id with it: a
        // withdrawal restores exactly them, never the queue's display text (QA m43 C3).
        val historyEnd = outbox?.of(key.pane)?.history?.end
        val record = SentRecord(text, ingressReceipt(id), true, SentState.Queued, System.currentTimeMillis(), historyFrom = historyEnd)
        // Its bubble is kept with the draft until it is confirmed delivered: a reconnect, a restart
        // or a dead process shows it again (syncPending), never loses it.
        val queuedNow = left.copy(sent = record).queuedWith(id, text, files, after = historyEnd)
        save(if (posted != null) queuedNow.withPending(PendingSend(id, text, files, posted.at, PendingState.Sending, session = instance.path)) else queuedNow)
        // On disk the text stays in the editor until the answer: a restart before it reads back held there, as before the tap.
        val ahead = if (detach) draft.copy(text = text, selectionStart = text.length, selectionEnd = text.length, attachments = draft.attachments + files) else draft
        scope.launch {
            val outcome = afterWriteAhead({ withContext(Dispatchers.IO) { store.writeAhead(key, ahead) } }, IngressSend.Refused(WRITE_AHEAD_FAILED)) {
                // Never an endless "Sending…": past the deadline the request may still have gone, so it
                // is uncertain, with its id for Check; a late answer changes nothing it said.
                scope.answeredWithin(SEND_DEADLINE_MS, IngressSend.Uncertain(id)) { via.ingressSend(target, id, text, staged, deliverAs) }
            }
            val sent = sentAfterIngress(outcome, before, text, System.currentTimeMillis(), historyFrom = historyEnd)
            if (outcome is IngressSend.Accepted) {
                // OMP holds it: the text and its files leave the editor. Nothing
                // was typed into the pane, so the terminal is not brought up.
                if (posted == null) write(if (value.text == text) "" else value.text)
                // Its record, by request id, was written ahead (PHOTO-STEER-W). A steer
                // the server lists nowhere waits by this record and the server's word only.
                val kept = draft.copy(sent = sent, attachments = draft.attachments.filterNot { it.id in carried })
                save(if (deliverAs == "steer" && agentNamed(instance.agent, Harness.unlistedSteerAgents)) kept.waitingSteer(id, instance.path) else kept)
                outcome.state?.let { bumpProbe(); probeRead = ProbeRead(instance, IngressProbe.Live(it, (probe as? IngressProbe.Live)?.basic)) }
            } else {
                // Refused: nothing is queued, so nothing can be withdrawn. Uncertain keeps its record.
                if (queues) {
                    val current = (probeRead?.probe as? IngressProbe.Live)
                    if (current != null) {
                        val cleaned = current.state.queued.filterNot { it.requestId == id }
                        if (cleaned.size != current.state.queued.size) {
                            bumpProbe()
                            probeRead = ProbeRead(instance, IngressProbe.Live(current.state.copy(queued = cleaned), current.basic))
                        }
                    }
                    // With no bubble to keep them, the refused files go back, after anything typed meanwhile.
                    if (posted == null && detach && !restore(text, files)) takeBackInto(text, files)
                }
                save(draft.copy(sent = sent, queued = if (outcome is IngressSend.Refused) draft.queued - id else draft.queued))
            }
            sending = false
            flight = null
            val next = afterFlight
            afterFlight = null
            // An OMP whose hooks lack Send refuses before anything left: typed into the
            // pane as one with no endpoint is, even when the tap raced the first probe.
            val typed = outcome == IngressSend.Absent ||
                outcome is IngressSend.Refused && outcome.reason == REASON_UNSUPPORTED && agentNamed(target.agent, setOf("omp"))
            // Waiting in the agent's queue, its bubble says so; the strip over the composer holds Withdraw.
            val queuedHere = (outcome as? IngressSend.Accepted)?.state?.queued?.any { it.requestId == id } == true
            val step = if (posted != null) bubbleAfter(outcome, typed, editorFree = !holdsDraft, queuedHere) else null
            if (posted != null) when (step) {
                BubbleStep.Sent -> posted.phase = OutgoingPhase.Sent
                BubbleStep.Queued -> posted.phase = OutgoingPhase.Queued
                BubbleStep.Failed -> failedBubble(posted, canRetry = true)
                // The pane route takes the bubble over, once the text is back in the editor.
                BubbleStep.TypeIn -> restore(text, files)
                BubbleStep.FailedNoRetry -> failedBubble(posted, canRetry = false)
                // Back where Check and Unlock speak for it, held; the bubble waits for the history, not confirmed.
                BubbleStep.Doubt -> {
                    restore(text, files)
                    posted.phase = OutgoingPhase.Unconfirmed
                    posted.onDiscard = { discard(posted) }
                }
                null -> {}
            }
            if (step != null) save(draft.pendingAfter(id, step))
            ingressCue(outcome, typed)?.let(now.cue)
            when {
                // The fallback types the *current* editor. A refused queue entry may now be
                // appended to newer input; that combined draft was never approved for delivery.
                typed -> if (step != BubbleStep.FailedNoRetry) {
                    if (value.text == text && draft.attachments == files) typeIn(posted)
                    // It did not go that way either: the text is in the editor, and no bubble says it left.
                    if (posted != null && posted !== typedBubble) outbox?.unsend(key.pane, posted)
                }
                outcome is IngressSend.Refused -> ComposerRefusal.endpoint(outcome, via, connection)?.let { refusalNotice = it }
                // A tap made while this one was on its way goes now, in the order it was made.
                outcome is IngressSend.Accepted -> next?.invoke()
                else -> {}
            }
        }
    }

    /**
     * Puts [text] and [files] back into the editor when it is still empty, as before the tap; false when the
     * user wrote something meanwhile, which is never overwritten.
     */
    private fun restore(text: String, files: List<DraftAttachment>): Boolean {
        if (holdsDraft) return false
        value = TextFieldValue(text, TextRange(text.length))
        putDraft(draft.copy(text = text, selectionStart = text.length, selectionEnd = text.length, attachments = files, updatedAt = System.currentTimeMillis()))
        return true
    }

    /** [text] and [files] after what the editor holds now, as a withdrawn send comes back. */
    private fun takeBackInto(text: String, files: List<DraftAttachment>) {
        val merged = withdrawnText(value.text, text)
        val offset = withdrawnOffset(value.text, text)
        value = TextFieldValue(merged, TextRange(merged.length))
        putDraft(draft.copy(text = merged, selectionStart = merged.length, selectionEnd = merged.length, attachments = (draft.attachments + files.shifted(offset)).distinctBy { it.id }, updatedAt = System.currentTimeMillis()))
    }

    /** [out] was refused: its bubble stays, offering Retry (where the endpoint can take it again), Edit and Dismiss. */
    private fun failedBubble(out: Outgoing, canRetry: Boolean) {
        out.failed(retry = if (canRetry) ({ retry(out) }) else null, edit = { takeBack(out) }, dismiss = { discard(out) })
    }

    /**
     * Retry on a failed bubble: the same text and files, through the endpoint again, whatever the editor holds.
     * It goes as a fresh Send would ([retryRoute]): a new process of the same session takes it without a
     * question; another session in the pane waits for the one tap that binds to it and sends
     * ([retryHeld], [sendToNewSession]); anything else refuses in words, the bubble keeping Retry and Edit.
     */
    fun retry(out: Outgoing) {
        if (waiting || withdrawing != null || draft.unsettled) return
        when (retryRoute(binding, draft.instance, readInstance)) {
            RetryRoute.Send -> {}
            RetryRoute.Rebind -> rebind()
            // The bubble already said "Send to the new session": its one tap binds there and sends.
            RetryRoute.AskNewSession -> if (out.toNewSession) rebind() else {
                retryHeld = out
                return
            }
            RetryRoute.Refuse -> {
                bindingRefusal(binding)?.let { refuse(ComposerRefusal(it)) }
                return
            }
        }
        retryHeld = null
        if (!endpointRoute(inputs.reading, draft.instance, submit = true, checkedPane = checkedPane)) return takeBack(out)
        inputs.outbox?.unsend(key.pane, out)
        endpointSend(if (queueVerb) "queue" else "auto", { typeIn(submit = true, bubble = it) }, again = out)
    }

    /**
     * Whether each failed bubble's Retry would go to another session now: it then says "Send to the new
     * session". Its own session decides, not only the composer's binding, which may already follow the new one.
     */
    fun markRetryRoutes() {
        val memory = inputs.outbox?.takeIf { inputs.reading } ?: return
        val asks = retryRoute(binding, draft.instance, readInstance) == RetryRoute.AskNewSession
        val now = readInstance?.path
        memory.of(key.pane).outbox.forEach {
            if (it.phase == OutgoingPhase.Failed) it.toNewSession = asks || io.github.erikfrish.herdline.ui.chat.retriesToNewSession(it, now)
        }
    }

    /**
     * Discard on a send no answer confirmed: its bubble goes and nothing is sent. Where the draft is held
     * for that very send, the hold goes too: the pane is released and the copy of the text the editor
     * holds for it leaves, so the composer is free for the next message.
     */
    fun discard(out: Outgoing) {
        if (retryHeld === out) retryHeld = null
        inputs.outbox?.unsend(key.pane, out)
        val id = out.record ?: return
        val held = draft.sent?.takeIf { it.state == SentState.Uncertain && ingressId(it) == id }
        if (held == null) return save(draft.withoutPending(listOf(id)))
        connection.unlock(key.nodeId, key.session, key.pane)
        checkUnknown = false
        save(releasedFor(id, out.text, out.files.map { it.id }.toSet()).withoutPending(listOf(id)))
    }

    /** The draft once the send [id] no longer holds it: no record, out of the queue, and the editor's copy of [text] gone. */
    private fun releasedFor(id: String, text: String, files: Set<String>): Draft {
        val left = if (value.text == text) "" else value.text
        if (left != value.text) value = TextFieldValue(left, TextRange(left.length))
        return draft.copy(
            sent = null,
            text = left,
            selectionStart = left.length,
            selectionEnd = left.length,
            attachments = if (left.isEmpty()) draft.attachments.filterNot { it.id in files } else draft.attachments,
            queued = draft.queued - id,
        )
    }

    private var settling = false

    /**
     * A send no answer confirmed, once the process it went to is gone ([unconfirmedFate]): the session
     * file says whether it landed; if not, it was not sent, and its bubble offers Retry (or Send to the
     * new session) at once. Nothing changes while that process still runs or nothing can be read.
     */
    fun settleUnconfirmed() {
        val sent = draft.sent?.takeIf { it.state == SentState.Uncertain } ?: return
        val id = ingressId(sent) ?: return
        val bound = draft.instance ?: return
        val now = readInstance ?: return
        if (now == bound || settling) return
        val from = sent.historyFrom
        val via = connection
        settling = true
        scope.launch {
            val page = if (now.path == bound.path && from != null) {
                scope.answeredWithin(SEND_DEADLINE_MS, null) { via.transcript(transcriptRequest(key.pane, now, TranscriptRead.After(from))).getOrNull() }
            } else null
            settling = false
            // Unlocked, discarded or replaced meanwhile: that stands.
            if (draft.sent != sent) return@launch
            when (unconfirmedFate(sent, bound, now, page)) {
                UnconfirmedFate.Landed -> landed(sent)
                UnconfirmedFate.NotSent -> notSent(sent, id)
                UnconfirmedFate.Unknown -> checkUnknown = true
                UnconfirmedFate.Alive -> {}
            }
        }
    }

    /** [sent] never reached an agent: the hold goes, and its bubble (if Chat shows one) says Not sent with Retry. */
    private fun notSent(sent: SentRecord, id: String) {
        connection.unlock(key.nodeId, key.session, key.pane)
        checkUnknown = false
        val carried = draft.pending.firstOrNull { it.id == id }
        if (carried == null) {
            // No bubble holds it: the text stays in the editor, free to send again.
            save(draft.copy(sent = null, queued = draft.queued - id))
            return
        }
        save(releasedFor(id, sent.text, carried.files.map { it.id }.toSet()).pendingAt(id, PendingState.Failed))
        val memory = inputs.outbox?.takeIf { inputs.reading } ?: return
        memory.of(key.pane).outbox.firstOrNull { it.record == id }?.let { failedBubble(it, canRetry = true) }
        markRetryRoutes()
    }

    /** A Retry held because another session runs in the pane now ([RetryRoute.AskNewSession]). */
    var retryHeld by mutableStateOf<Outgoing?>(null)
        private set

    /** The held Retry's one tap: bound to the session the pane runs now, and sent there. */
    fun sendToNewSession() {
        val out = retryHeld ?: return
        rebind()
        retry(out)
    }

    // The Chat memory this editor last showed the draft's pending sends in: a new one (a reconnect,
    // a new daemon boot, a restart) gets them all back, and a new controller takes over the bubbles.
    private var pendingShownIn: ChatMemory? = null

    /**
     * The draft's sends not yet confirmed delivered and Chat's bubbles, kept as one: a memory made
     * anew shows every one again ([ChatMemory.restore]); in the same memory, a bubble gone (the
     * history showed it, or the user took it back or let it go) leaves the draft too.
     *
     * Chat's memory outlives this controller (it closes once Chat is left with nothing on its way), so
     * on its first sync it takes over every bubble of the draft's: Retry, Edit and Discard then act
     * here, never in a closed controller whose sends could not start (QA 0.6.190 N3a).
     */
    fun syncPending() {
        val memory = inputs.outbox?.takeIf { inputs.reading } ?: return
        if (pendingShownIn !== memory) {
            pendingShownIn = memory
            memory.restore(key.pane, draft.pending)
            io.github.erikfrish.herdline.ui.chat.takeOverBubbles(
                memory.of(key.pane).outbox,
                mine = draft.pending.map { it.id }.toSet() - setOfNotNull(flight),
                failed = { failedBubble(it, canRetry = true) },
                unconfirmed = { out -> out.onDiscard = { discard(out) } },
            )
            markRetryRoutes()
            return
        }
        // A send under way posts its bubble and records it in one step: nothing to settle meanwhile.
        if (flight != null) return
        val gone = io.github.erikfrish.herdline.ui.chat.settledPending(memory.of(key.pane).outbox, draft.pending)
        if (gone.isNotEmpty()) save(draft.withoutPending(gone))
    }

    /** Edit on a failed bubble: its text and files back into the editor, after anything typed since. */
    fun takeBack(out: Outgoing) {
        if (retryHeld === out) retryHeld = null
        if (waiting || draft.unsettled) return
        val text = withdrawnText(value.text, out.text)
        val offset = withdrawnOffset(value.text, out.text)
        value = TextFieldValue(text, TextRange(text.length))
        save(draft.copy(text = text, selectionStart = text.length, selectionEnd = text.length, attachments = (draft.attachments + out.files.shifted(offset)).distinctBy { it.id }))
        inputs.outbox?.unsend(key.pane, out)
    }

    /** Whether the field holds a slash command that Send runs as one. */
    fun holdsCommand(): Boolean = slashNow() != null

    /** The slash command the field holds, when Chat's composer sends it as one (see [slashRun]); else null. */
    private fun slashNow(): SlashRun? {
        if (!inputs.reading || draft.instance == null || !commandAgent(draft.agent)) return null
        val listed = if (draft.agent.equals("opencode", ignoreCase = true)) {
            connection.serverControl(key.pane).commands.value
        } else {
            connection.control(key.pane).commands.value
        }
        val builtins = if (draft.agent.equals("opencode", ignoreCase = true)) emptyList<String>() else io.github.erikfrish.herdline.core.Contracts.OMP_BUILTINS
        return slashRun(value.text, listed, builtins)
    }

    /**
     * Sends the command [run] through OMP's own submit path ([OmpControl] `run_command`), which settles on its
     * answer, never on a user message in the history: the text leaves the editor once OMP took it, and a
     * session-changing command (`/new`, `/resume`, `/fork`) leaves an empty draft that follows the pane's new
     * session. An endpoint that cannot run commands (an older extension) gets it typed into the pane, as a command.
     */
    private fun commandSend(run: SlashRun) {
        if (draft.attachments.isNotEmpty()) return refuseCommand("command_attachments")
        if (run.multiline) return refuseCommand("bad_args")
        val target = composerTarget() ?: return
        val text = value.text
        val via = connection
        refusalNotice = null
        sending = true
        inputs.onDeliveryStart()
        scope.launch {
            val outcome = via.ingressCommand(target, run.name, run.args)
            sending = false
            when (outcome) {
                CommandRun.Ran -> {
                    write(if (value.text == text) "" else value.text)
                    save(draft.copy(sent = commandRan(text, System.currentTimeMillis())))
                    inputs.cue(Haptic.Sent)
                }
                CommandRun.Unsupported -> typeIn(submit = true, command = true)
                is CommandRun.Refused -> refuse(ComposerRefusal(outcome.reason))
                // Never run twice on a guess, and nothing is held: the text stays for the user to decide.
                CommandRun.Uncertain -> refusalNotice = ComposerRefusal("command_uncertain")
            }
        }
    }

    private fun refuseCommand(code: String) {
        refuse(ComposerRefusal(code))
    }

    /**
     * The draft typed into the pane, with Enter when [submit]: Terminal, Insert, and Chat with no endpoint.
     * A [command] is typed as one: the pane settles it on the receipt alone, as the command contract says;
     * it makes no message bubble and waits for no user entry in the history.
     */
    private fun typeIn(submit: Boolean, command: Boolean = false, bubble: Outgoing? = null) {
        // The buttons say the same; this holds against a tap that raced them.
        if (!mayStart()) return
        // Every file uploaded for exactly this target, or nothing goes.
        if (!attachReady()) return
        val staged = positioned(draft.attachments, inlineImages)
        val target = composerTarget() ?: return
        val text = value.text
        val before = draft.sent
        val via = connection
        val now = inputs
        // TC-RCPT-3: the name the composer shows now, kept for the notices about this delivery.
        val to = now.view?.composerTitle(key.pane)
        val reading = now.reading
        refusalNotice = null
        sending = true
        now.onDeliveryStart()
        val outbox = now.outbox
        val posted = outbox?.takeIf { reading && submit && !command }?.let { bubble ?: it.post(key.pane, text) }
        typedBubble = posted
        val seen = now.captureViewport()
        // Recorded before the text may leave, and on disk before the call:
        // should the app stop before the answer, it reads back as unconfirmed.
        save(draft.copy(sent = SentRecord(text, "", submit, SentState.Queued, System.currentTimeMillis(), to = to)))
        val ahead = draft
        scope.launch {
            // P1: where Chat sends by typing into an agent's pane, where that
            // session's history ends before the text goes; only a turn after
            // it can be this send.
            val watched = reading && submit && target.instance != null && !command
            val historyFrom = target.instance?.takeIf { watched }?.let { instance ->
                via.transcript(transcriptRequest(key.pane, instance, TranscriptRead.Tail))
                    .getOrNull().let { historyEnd(it, instance) }
            }
            val images = staged.filter { it.kind == AttachmentKind.IMAGE }.sortedBy { it.at ?: 0 }
            val hashes = if (!watched || images.isEmpty() || !target.agent.equals("omp", ignoreCase = true)) emptyList() else withContext(Dispatchers.IO) {
                images.map { image -> ahead.attachments.firstOrNull { it.staged?.path == image.path }?.let { recordedHash(context.contentResolver, it) } }
            }
            val outcome = afterWriteAhead({ withContext(Dispatchers.IO) { store.writeAhead(key, ahead) } }, Connection.Delivery.Refused(WRITE_AHEAD_FAILED)) {
                via.deliver(target, text, submit, seen, staged, chat = reading)
            }
            // Stored before anything re-enables: an uncertain record holds the
            // band, + Insert and the editor until Unlock, also after a restart.
            // Only a refusal, where nothing left, gives the earlier record back.
            save(draft.copy(sent = sentAfter(outcome, before, text, submit, System.currentTimeMillis(), to)))
            sending = false
            when (outcome) {
                is Connection.Delivery.Queued -> {
                    now.cue(Haptic.Sent)
                    val p = Pending(outcome.receipt, text, submit, via, draft.attachments.map { it.id }.toSet(), watched, historyFrom, to,
                        submittedText = ptySubmittedBody(text, staged), submittedImages = images.size, command = command, submittedHashes = hashes)
                    val answered = early.remove(outcome.receipt)
                    when {
                        answered != null -> settle(p, answered)
                        // Reconnected while it went: its answer cannot come.
                        connection !== via -> settle(p, Connection.DeliveryUpdate.Uncertain(outcome.receipt))
                        else -> pending = p
                    }
                }
                is Connection.Delivery.Refused -> {
                    typedBubble = null
                    posted?.let { outbox.unsend(key.pane, it) }
                    refuse(ComposerRefusal(outcome.reason))
                }
                // Never "not sent": the Uncertain notice offers Check and Unlock.
                is Connection.Delivery.Uncertain -> {}
            }
        }
    }

    private fun attachReady(): Boolean = attachState.let { it == AttachmentsState.None || it == AttachmentsState.Ready }

    /** A tap decides by the draft and the instance as they are when it lands. */
    private fun mayStart(): Boolean =
        !(waiting || withdrawing != null || !draft.mayDeliver(binding))

    /**
     * Chat's previous send is still on its way, already out of the editor: a tap now goes the moment
     * that one is accepted, with what the editor holds then, never alongside it. True when it was kept.
     */
    private fun deferred(tap: () -> Unit): Boolean {
        if (!detached) return false
        if (holdsDraft) afterFlight = tap
        return true
    }

    /** Insert (no Enter) or Send (Enter): through the endpoint in Chat, else typed into the pane. */
    fun deliver(submit: Boolean) {
        if (submit && deferred { deliver(submit = true) }) return
        if (!mayStart()) return
        if (!attachReady()) return
        // omp's own editor holds the mirrored text: emptied first, so the delivery does not double it.
        inputs.clearTspEditor()
        val command = if (submit) slashNow() else null
        if (command != null) {
            commandSend(command)
        } else if (endpointRoute(inputs.reading, draft.instance, submit, checkedPane)) {
            // The verb the button showed: Queue while a queueing runtime works.
            endpointSend(if (queueVerb) "queue" else "auto", { typeIn(submit, bubble = it) })
        } else {
            typeIn(submit)
        }
    }

    /** Send: a delivery with Enter, counted when the tap started one or was kept for after the one on its way. */
    fun send() = counted { deliver(submit = true) }

    private fun counted(tap: () -> Unit) {
        history = null
        if (detached) {
            val kept = afterFlight
            tap()
            if (afterFlight != null && afterFlight !== kept) sends++
            return
        }
        val was = sending || steer.active
        tap()
        sends = sendsAfterTap(sends, was, sending || steer.active)
    }

    /**
     * The pane's steer: the paste alone first, then one Enter once its
     * receipt is confirmed and the pane shows it.
     */
    private fun pasteSteer(bubble: Outgoing? = null) {
        if (draft.attachments.isNotEmpty()) {
            refuse(ComposerRefusal("attachment_steer"))
            return
        }
        if (!mayStart()) return
        val target = composerTarget() ?: return
        val text = value.text
        val via = connection
        refusalNotice = null
        steerText = text
        steerBefore = draft.sent
        steerTarget = target
        steerFrom = null
        steerBubble = inputs.outbox?.takeIf { inputs.reading }?.let { bubble ?: it.post(key.pane, text) }
        typedBubble = steerBubble
        inputs.onDeliveryStart()
        val seen = inputs.captureViewport()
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
                via.transcript(transcriptRequest(key.pane, instance, TranscriptRead.Tail))
                    .getOrNull().let { historyEnd(it, instance) }
            }
            val outcome = afterWriteAhead({ withContext(Dispatchers.IO) { store.writeAhead(key, ahead) } }, Connection.SteerStart.Refused(WRITE_AHEAD_FAILED)) {
                via.steer(target, text, seen, chat = inputs.reading)
            }
            steerOn(SteerEvent.Started(outcome, steerEpoch))
            if (outcome is Connection.SteerStart.Staged) {
                early.remove(outcome.receipt)?.let { steerOn(SteerEvent.Answer(it, SystemClock.uptimeMillis())) }
            }
        }
    }

    /**
     * Steer: in Chat through the endpoint as an explicit steer, else
     * [pasteSteer]. Its own tap only; Send never becomes it.
     */
    private fun steerStart() {
        if (deferred(::steerStart)) return
        val viewed = inputs.viewed
        if (draftBusy || !draft.mayDeliver(binding) || (holdsDraft && viewed != null && viewed != key.pane)) return
        inputs.clearTspEditor()
        // A command is not a steer: it runs, as a Send of it would.
        slashNow()?.let { return commandSend(it) }
        if (endpointRoute(inputs.reading, draft.instance, submit = true, checkedPane = checkedPane)) {
            if (!attachReady()) return
            if (draft.attachments.isNotEmpty() && !endpointSteer) return
            endpointSend("steer", ::pasteSteer)
        } else {
            pasteSteer()
        }
    }

    /** The slot's Steer: one tap, one steer; it flicks as Send does. */
    fun steerTap() = counted(::steerStart)

    /**
     * Check on an uncertain endpoint send: OMP's own durable record for its
     * id. It sends nothing; only a stored accept or refusal settles the
     * draft, and anything else leaves it held as it was. Once the process it
     * went to is gone, its session file answers instead ([settleUnconfirmed]).
     */
    fun ingressCheck(background: Boolean = false) {
        if (checking) return
        val sent = draft.sent ?: return
        val id = ingressId(sent) ?: return
        val now = readInstance
        if (sent.state == SentState.Uncertain && now != null && draft.instance != null && now != draft.instance) return settleUnconfirmed()
        val target = composerTarget()?.takeIf { it.instance != null } ?: return
        val instance = target.instance ?: return
        val via = connection
        checking = true
        if (!background) checkUnknown = false
        scope.launch {
            val read = scope.answeredWithin(SEND_DEADLINE_MS, null) { via.ingressStatus(target, id) }
            var found = read?.let(::ingressChecked) ?: IngressCheck.Unknown
            // If ingress has no record (e.g. Tern/TSP or rotated sidecar), verify directly against the session transcript.
            val from = sent.historyFrom
            if (found == IngressCheck.Unknown && from != null) {
                val page = scope.answeredWithin(SEND_DEADLINE_MS, null) {
                    via.transcript(transcriptRequest(key.pane, instance, TranscriptRead.After(from))).getOrNull()
                }
                if (page != null && io.github.erikfrish.herdline.ui.chat.ptyTurnLanded(page, instance, from, sent.text)) {
                    found = IngressCheck.Accepted
                }
            }
            checking = false
            // Unlocked or replaced while the host was asked: that stands.
            if (draft.sent != sent) return@launch
            when (found) {
                IngressCheck.Accepted -> {
                    landed(sent)
                    inputs.cue(Haptic.Sent)
                }
                is IngressCheck.Refused -> {
                    save(draft.copy(sent = null))
                    via.unlock(key.nodeId, key.session, key.pane)
                    refuse(ComposerRefusal(found.reason))
                }
                IngressCheck.Unknown -> if (!background) checkUnknown = true
            }
        }
    }

    /**
     * Quits this pane's OMP and resumes it with the current hook, then reads its endpoint again so
     * Send goes through it. The core decides whether the agent may be restarted; its reason is kept.
     */
    fun restartSession() {
        if (restart == RestartPhase.Running) return
        val target = composerTarget() ?: return
        val instance = target.instance ?: return
        val via = connection
        restart = RestartPhase.Running
        bumpProbe()
        scope.launch {
            val done = via.restartAgent(target.pane)
            bumpProbe()
            if (done.isSuccess) {
                probeRead = null
                restart = RestartPhase.Idle
                // The user asked for this restart and the same session came back (or a new one, the old never
                // written): the draft follows it.
                val resumed = via.composerInstance(target.pane).getOrNull()
                draft.afterRestart(inputs.boot, inputs.agent, instance, resumed, fresh = done.getOrDefault(false))?.let(::save)
                // Herdr's status is not read here: a later poll of the editor's answers for it.
                connection.ingressHub(target.pane).refreshNow()
            } else {
                val code = restartReason(done.exceptionOrNull())
                if (restartGivesUp(code)) restartGaveUp = true
                if (code == "hook_not_loaded" || code == "hook_unsupported") {
                    // The agent came back on its session all the same: the draft follows it, so the reason shows.
                    val resumed = via.composerInstance(target.pane).getOrNull()
                    draft.afterRestart(inputs.boot, inputs.agent, instance, resumed, fresh = false)?.let(::save)
                }
                restart = RestartPhase.Refused(code)
            }
        }
    }

    fun dismissRestart() {
        if (restart is RestartPhase.Refused) restart = RestartPhase.Idle
    }

    /**
     * The shared poll's [reading] answers, unless a read of the controller's own came after it began.
     * Its askedWorking is Herdr's status when it was asked, kept with the read.
     */
    fun onReading(reading: IngressStateHub.Reading, instance: io.github.erikfrish.herdline.core.TranscriptIdentity) {
        if (reading.seq > probeFloor && withdrawing == null) probeRead = reading.probe?.let { ProbeRead(instance, it, askedWorking = reading.askedWorking) }
        leftQueue()
    }

    /** Bubbles the agent's queue lists no more: it took them up, and the history shows them next. */
    private fun leftQueue() {
        val listed = (probe as? IngressProbe.Live)?.state?.queued?.mapNotNullTo(HashSet()) { it.requestId } ?: return
        inputs.outbox?.takeIf { inputs.reading }?.of(key.pane)?.outbox?.forEach {
            if (it.phase == OutgoingPhase.Queued && it.record !in listed) {
                it.takenAt = System.currentTimeMillis()
                it.phase = OutgoingPhase.Sent
            }
        }
    }

    private fun bumpProbe() {
        probeFloor = connection.ingressHub(key.pane).started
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
        bumpProbe()
        scope.launch {
            val done = via.ingressWithdraw(target, requestId)
            val fresh = via.ingressState(target)
            withdrawing = null
            bumpProbe()
            probeRead = fresh.getOrNull()?.let { ProbeRead(instance, it) }
            withdrawNote = done.fold({ if (it) null else R.string.ingress_withdraw_gone }, { R.string.ingress_withdraw_failed })
            // Withdrawn is taken back, not lost: its text and files into the
            // editor, after anything typed while the withdraw was on its way.
            // Send and Steer stayed off meanwhile (draftBusy). A withdraw with no
            // answer is remembered: a later "not waiting" may mean it took it.
            val answer = done.getOrNull()
            // A request this draft has no record of (sent before 10064) has no known text:
            // nothing is guessed from the queue, and the user is told.
            val withdrawnText = draft.queued[requestId]?.text
            if (answer == true && withdrawnText == null) withdrawNote = R.string.ingress_withdraw_text_unknown
            // Taken back from the queue, so its pale bubble in Chat goes with it.
            if (answer == true && withdrawnText != null) inputs.outbox?.withdrawn(key.pane, withdrawnText)
            val back = draft.afterWithdraw(requestId, answer, value.text)
            if (answer == true || (requestId in draft.queued && requestId !in back.queued)) {
                value = TextFieldValue(back.text, TextRange(back.text.length))
            }
            save(back)
        }
    }

    /**
     * omp put entries of its queue back into its own editor ([back]; its Stop does that with the
     * steers still waiting): those this draft sent were never delivered, so their Sent bubbles go
     * and the field takes them back with their files, once, reading as omp's editor does. Nothing
     * is sent again. False when none of them is a send of this draft.
     */
    fun returnedToEditor(back: TspReturned): Boolean {
        val (next, texts) = draft.returnedToEditor(back.entries, back.text, value.text) ?: return false
        texts.forEach { inputs.outbox?.withdrawn(key.pane, it) }
        val at = if (next.text == back.text) back.cursor.coerceIn(0, next.text.length) else next.text.length
        value = TextFieldValue(next.text, TextRange(at))
        save(next.copy(selectionStart = at, selectionEnd = at))
        return true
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
        bumpProbe()
        scope.launch {
            val done = via.ingressPromote(target, requestId)
            val fresh = via.ingressState(target)
            withdrawing = null
            bumpProbe()
            probeRead = fresh.getOrNull()?.let { ProbeRead(instance, it) }
            withdrawNote = done.fold({ if (it) null else R.string.ingress_promote_gone }, { R.string.ingress_promote_failed })
        }
    }

    // ---- attachments ----

    private fun withAttachment(id: String, change: (DraftAttachment) -> DraftAttachment) {
        save(draft.copy(attachments = draft.attachments.map { if (it.id == id) change(it) else it }))
    }

    /**
     * Uploads attachment [id] for the draft's target as it is now, replacing
     * an earlier copy. Only on the user's pick or tap; never again on its own.
     */
    fun upload(id: String) {
        val a = draft.attachments.firstOrNull { it.id == id } ?: return
        val target = composerTarget() ?: return
        val busyNow = waiting || draft.unsettled
        if (id in uploads || binding != Binding.Bound || !attachOffered(busyNow, target, 0, 1) || !consent.granted(connection.node)) return
        val stager = stager
        a.staged?.let { old -> scope.launch { stager.discard(old) } }
        withAttachment(id) { it.copy(staged = null, failure = null, awaitsUpload = false) }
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
        val stager = stager
        a.staged?.let { staged -> scope.launch { stager.discard(staged) } }
    }

    /** The user's pick: added to the draft, read and uploaded off the main thread. */
    fun attach(uris: List<Uri>, at: Int = value.selection.min, input: android.view.inputmethod.InputContentInfo? = null) {
        if (uris.isEmpty()) return
        val before = value.text
        val cursor = at.coerceIn(0, before.length)
        scope.launch {
            val room = pickOutcome(uris.size, draft.attachments.size, busy = false).added
            val picked = withContext(Dispatchers.IO) { uris.take(room).map { pickedAttachment(context.contentResolver, it) } }
            val outcome = pickOutcome(uris.size, draft.attachments.size, busy = waiting || draft.unsettled)
            outcome.refusal?.let { refuse(ComposerRefusal(it)) }
            if (outcome.added == 0) return@launch
            // Pasted or picked at the caret: an image keeps its place in the text where the route pastes it there.
            val place = if (!inlineImages) null else editSpan(before, value.text, cursor, cursor)?.let { remapAt(cursor, it) } ?: cursor
            val placed = picked.take(outcome.added).map { if (it.kind == AttachmentKind.IMAGE) it.copy(at = place) else it }
            save(draft.copy(attachments = draft.attachments + placed))
            placed.forEach { upload(it.id) }
            if (input != null) placed.forEach { uploads[it.id]?.join() }
        }.invokeOnCompletion { input?.releasePermission() }
    }

    // ---- lifetime ----

    /** A composition holds this controller from now on; see [ComposerHandle]. */
    internal fun hold() {
        holders++
        watch?.cancel()
        watch = null
    }

    /**
     * A composition let go. The draft is stored and the uploads cancelled; the controller itself
     * goes on while a delivery or steer it started still waits for its answer, then closes.
     */
    internal fun release() {
        if (--holders > 0) return
        uploads.values.forEach { it.cancel() }
        store.put(key, draft)
        // A restart under way is awaited here too: its end rebinds the draft.
        val busy = { waiting || restart == RestartPhase.Running }
        if (!busy()) {
            close()
            return
        }
        watch = scope.launch {
            val settled = withTimeoutOrNull(DETACHED_GRACE_MS) { snapshotFlow { busy() }.first { !it } }
            if (settled == null) expire()
            store.put(key, draft)
            close()
        }
    }

    /** The answer did not come while nobody looked: the link is as good as lost, the delivery uncertain. */
    private fun expire() {
        pending?.let { p ->
            pending = null
            save(draft.copy(sent = SentRecord(p.text, p.receipt, p.submit, SentState.Uncertain, System.currentTimeMillis(), to = p.to)))
        }
        if (steer.active) steerOn(SteerEvent.Epoch(SteerEpoch(Unit, null)))
    }

    private fun close() {
        if (closed) return
        closed = true
        store.markInFlight(key, false)
        job.cancel()
        onClosed(this)
    }

    companion object {
        /** How long a controller nobody looks at waits for its answers before it calls them lost. */
        internal const val DETACHED_GRACE_MS = 120_000L
        internal const val DETACHED_WAITING = "detached"
    }
}

/** The live controllers by destination: a send's outcome is awaited here, not by whichever screen showed it. */
internal object ComposerControllers {
    private val live = HashMap<DraftKey, ComposerController>()

    /** The controller a composition holds for [key] now, none when no composer shows it. */
    fun of(key: DraftKey): ComposerController? = live[key]

    /** The controller for [key], made if none lives; the caller [release][ComposerController.release]s it. */
    fun acquire(key: DraftKey, store: DraftStore, context: Context, connection: Connection): ComposerController {
        val controller = live.getOrPut(key) {
            ComposerController(key, store, context.applicationContext, connection, onClosed = { live.remove(it.key, it) })
        }
        controller.hold()
        return controller
    }
}

/** Ties a [ComposerController]'s holding to the composition that remembers it. */
internal class ComposerHandle(val controller: ComposerController) : RememberObserver {
    private var released = false
    override fun onRemembered() {}
    override fun onForgotten() = drop()
    override fun onAbandoned() = drop()
    private fun drop() {
        if (released) return
        released = true
        controller.release()
    }
}
