package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.hex.HexPhase
import io.github.erikfrish.herdline.core.hex.insertDictatedText
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.os.SystemClock
import io.github.erikfrish.herdline.core.live.LiveUi
import io.github.erikfrish.herdline.core.live.LiveVoiceController
import io.github.erikfrish.herdline.core.live.parseLiveCommand
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.AttachmentKind
import io.github.erikfrish.herdline.core.ComposerCheck
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.Harness
import io.github.erikfrish.herdline.core.HarnessKey
import io.github.erikfrish.herdline.core.IngressProbe
import io.github.erikfrish.herdline.core.REASON_UNSUPPORTED
import io.github.erikfrish.herdline.core.RenderFrame
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.TranscriptRead
import io.github.erikfrish.herdline.core.Viewport
import io.github.erikfrish.herdline.core.composerTitle
import io.github.erikfrish.herdline.core.isChatAgent
import io.github.erikfrish.herdline.core.paneWhere
import io.github.erikfrish.herdline.core.transcriptRequest
import io.github.erikfrish.herdline.core.tsp.TspView
import io.github.erikfrish.herdline.core.tsp.tspComposer
import io.github.erikfrish.herdline.core.tsp.tspCompletion
import io.github.erikfrish.herdline.core.tsp.tspLayer
import io.github.erikfrish.herdline.core.TranscriptBlock
import io.github.erikfrish.herdline.core.TranscriptKind
import io.github.erikfrish.herdline.ui.chat.tsp.TspKeyStrip
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.data.AttachmentsState
import io.github.erikfrish.herdline.data.Backend
import io.github.erikfrish.herdline.data.Binding
import io.github.erikfrish.herdline.data.ComposerAction
import io.github.erikfrish.herdline.data.Draft
import io.github.erikfrish.herdline.data.DraftKey
import io.github.erikfrish.herdline.data.DraftStore
import io.github.erikfrish.herdline.data.InstanceRead
import io.github.erikfrish.herdline.data.MAX_ATTACHMENTS
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.data.SentState
import io.github.erikfrish.herdline.ui.chat.chatFooterData
import io.github.erikfrish.herdline.ui.chat.tsp.ChatReadOnlyBar
import io.github.erikfrish.herdline.ui.chat.tsp.OmpControlBar
import io.github.erikfrish.herdline.ui.chat.tsp.OmpModelSheet
import io.github.erikfrish.herdline.ui.chat.tsp.TspBarParts
import io.github.erikfrish.herdline.ui.chat.tsp.field
import io.github.erikfrish.herdline.ui.chat.tsp.rememberTspColors
import io.github.erikfrish.herdline.ui.components.ConfirmDialog
import io.github.erikfrish.herdline.ui.components.rememberHaptics
import io.github.erikfrish.herdline.ui.components.InfoSheet
import io.github.erikfrish.herdline.ui.components.ItemRow
import io.github.erikfrish.herdline.ui.components.NoticeAction
import io.github.erikfrish.herdline.ui.places.hostLabels
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch


/**
 * The composer's layout for one destination: reads the [ComposerController]'s state, draws the
 * notice, the band, the larger editor and the dialogs, and hands every tap to the controller.
 * What belongs to the screen (checks, polls while shown, dialogs) stays here; what a send, a
 * steer or an upload does does not.
 */
@Composable
internal fun Editor(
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
) {
    val context = LocalContext.current
    // The state machine outlives this composable while a delivery waits for its answer.
    val controller = remember(key) { ComposerHandle(ComposerControllers.acquire(key, store, context, connection)) }.controller
    val draft = controller.draft
    val value = controller.value
    val pending = controller.pending
    val steer = controller.steer
    val refusal = controller.refusal
    var menu by remember { mutableStateOf(false) }
    var editorOpen by remember { mutableStateOf(false) }
    // Move here for unlocked text asks first: it may already be in its pane.
    var moveAsk by remember { mutableStateOf<String?>(null) }
    // Unlock asks first: the held text may already be in the pane.
    var unlockAsk by remember(key) { mutableStateOf(false) }
    var restartAsk by remember(key) { mutableStateOf(false) }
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
    // Leaving the app may end the process before the typing debounce fires: store the draft now.
    DisposableEffect(lifecycle, controller) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) controller.flush() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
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
                val read = connection.composerInstance(key.pane)
                instanceNow = read.fold({ InstanceRead.Read(it) }, { InstanceRead.Unread })
                delay(INSTANCE_POLL_MS)
            }
        }
    }

    // The pane's own agent UI, only where Chat reads it.
    val agent = viewed?.takeIf { reading }?.let { rememberPaneAgentSession(connection, it) }
    val tspLive = agent?.tsp
    val tspView = agent?.tspView ?: TspView.Unavailable
    val tspOn = agent?.controls is AgentControls.Tsp
    val control = agent?.control
    val controlOn = agent?.controls is AgentControls.Control
    // The model bar and picker: OMP's control line or an OpenCode/Kilo server, both an AgentControl.
    val barControl = agent?.barControl
    val barModels = agent?.barModels
    var modelSheet by remember(key) { mutableStateOf(false) }

    // What a tap decides by is what is drawn now.
    val haptics = rememberHaptics()
    controller.inputs = ComposerInputs(
        sessionReady = sessionReady,
        reading = reading,
        viewed = viewed,
        view = view,
        viewport = viewport,
        boot = boot,
        agent = agentNow,
        instance = instanceNow,
        outbox = outbox,
        clearTspEditor = { tspLive?.takeIf { tspOn }?.clearEditor() },
        onDeliveryStart = onDeliveryStart,
        captureViewport = captureViewport,
        onRetarget = onRetarget,
        cue = haptics::play,
    )
    SideEffect { controller.bind(connection) }
    val binding = controller.binding
    // A tap decides by the draft and the instance as they are when it lands: the value above is the
    // one drawn, and a tap can land before the composition that follows a fresh instance read.
    val readInstance = controller.readInstance
    val waiting = controller.waiting

    // Files hold the composer on this pane as text does (composerDestination).
    val holdsDraft = controller.holdsDraft
    LaunchedEffect(holdsDraft) { onHasText(holdsDraft) }
    val files = draft.attachments.size
    LaunchedEffect(files) { onAttachments(files) }
    val latestOnAttachments by rememberUpdatedState(onAttachments)
    DisposableEffect(Unit) { onDispose { latestOnAttachments(0) } }

    // An omp-native pane's own live composer (model chip, cost, completion): its editor mirrors this field
    // once the field's text changes, and takes over what omp's completion changed.
    var tspSeen by remember(key) { mutableStateOf<Pair<String, Int>?>(null) }
    LaunchedEffect(tspOn, value.text, value.selection.end) {
        val live = tspLive
        if (!tspOn || live == null) {
            tspSeen = null
            return@LaunchedEffect
        }
        val before = tspSeen
        val now = value.text to value.selection.end
        tspSeen = now
        if ((before != null && before != now) || (before == null && value.text.isNotEmpty())) {
            live.mirror(value.text, value.selection.end)
        }
    }
    LaunchedEffect(control, controlOn, value.text, value.selection.end) {
        control?.field()?.typed?.value = if (controlOn) value.text else ""
        control?.field()?.cursor?.value = value.selection.end
    }
    LaunchedEffect(control) {
        control?.field()?.edits?.collect { edit ->
            val before = controller.value.text
            val from = edit.start.coerceIn(0, before.length)
            val next = TextFieldValue(before.replaceRange(from, edit.end.coerceIn(from, before.length), edit.text), TextRange(from + edit.text.length))
            controller.edit(next)
            // A keyboard still holding the typed word may put it back: say it once more.
            delay(120)
            if (controller.value.text == before) controller.edit(next)
        }
    }
    LaunchedEffect(control) {
        control?.field()?.inserts?.collect {
            val next = TextFieldValue(it, TextRange(it.length))
            controller.edit(next)
            // A keyboard still holding the typed word may put it back without the space: say it once more.
            delay(120)
            if (controller.value.text == it.trimEnd()) controller.edit(next)
        }
    }
    LaunchedEffect(tspLive) {
        tspLive?.pulled?.collect {
            // On initial attach, pull desktop's draft only when the phone's own editor is empty.
            if (it.initial && controller.value.text.isNotEmpty()) return@collect
            val caret = it.cursor.coerceIn(0, it.text.length)
            if (it.text == controller.value.text) {
                tspSeen = it.text to caret
                return@collect
            }
            tspSeen = it.text to caret
            controller.edit(TextFieldValue(it.text, TextRange(caret)))
        }
    }
    // omp's Stop put steers still waiting back into its editor: they were never delivered, so their
    // bubbles go and the field takes the text back once, as omp's editor holds it.
    LaunchedEffect(tspLive) {
        tspLive?.returned?.collect { back ->
            val before = tspSeen
            tspSeen = back.text to back.cursor.coerceIn(0, back.text.length)
            if (!controller.returnedToEditor(back)) tspSeen = before
        }
    }

    // A message's Quote, Edit, or Rewind in Chat lands here; nothing is sent.
    val chatKept = outbox?.takeIf { reading }?.of(key.pane)
    val asked = chatKept?.prefill
    // Rewind into a non-empty input box asks whether to replace the draft or append to it.
    var prefillConflict by remember(key) { mutableStateOf<String?>(null) }
    // Bumped by each prefill: the field takes focus and the keyboard comes up, ready to type.
    var focusAsk by remember { mutableIntStateOf(0) }
    LaunchedEffect(asked, sessionReady) {
        val req = asked ?: return@LaunchedEffect
        if (!sessionReady) return@LaunchedEffect
        if (req.askIfNonEmpty && controller.value.text.isNotBlank() && controller.value.text.trim() != req.text.trim()) {
            chatKept.prefill = null
            prefillConflict = req.text
        } else if (controller.prefill(req.text, replace = req.askIfNonEmpty)) {
            chatKept.prefill = null
            focusAsk++
        }
    }

    LaunchedEffect(boot, agentNow, instanceNow, draft.blank, draft.unsettled, waiting) { controller.follow() }

    // J2 F: the receipt check and the K12 notices read the pane's bottom rows,
    // so the caller shows the full terminal while one is up.
    val receiptNotice = draft.unsettled || unlockedNoticeShown(draft)
    val liveReceiptNotice by rememberUpdatedState(onReceiptNotice)
    DisposableEffect(receiptNotice) {
        liveReceiptNotice(receiptNotice)
        onDispose { liveReceiptNotice(false) }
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
        val held = controller.draft
        val instance = held.instance
        if (from == null || instance == null) {
            inPaneWatched = true
            return@LaunchedEffect
        }
        val via = connection
        val submitted = if (sent.submittedImages == null && held.attachments.isNotEmpty()) {
            sent.copy(
                submittedText = ptySubmittedBody(sent.text, positioned(held.attachments, controller.inlineImages)),
                submittedImages = held.attachments.count { it.kind == AttachmentKind.IMAGE },
            )
        } else sent
        val landed = awaitPtyTurn(
            submitted, instance,
            read = { offset -> via.transcript(transcriptRequest(key.pane, instance, TranscriptRead.After(offset))).getOrNull() },
            working = { paneWorking },
        )
        if (landed) {
            controller.landed(sent)
            return@LaunchedEffect
        }
        inPaneWatched = true
    }

    // The steer's link and the pane's frames: its Enter is asked again on each new frame while the pane catches up.
    LaunchedEffect(controller.steerEpoch) { controller.onEpoch() }
    LaunchedEffect(frame) { controller.onFrame() }
    // The draft's unconfirmed sends and Chat's bubbles stay one: shown again in a new memory, gone from the
    // draft once their bubble went (the history showed it, or the user took it back or let it go).
    val pendingBubbles = outbox?.takeIf { reading }?.of(key.pane)?.outbox
    LaunchedEffect(outbox, pendingBubbles?.size) { controller.syncPending() }
    // The pane's agent read anew: a send held unconfirmed settles once the process it went to is gone,
    // and each failed bubble's Retry says whether it would go to another session.
    LaunchedEffect(readInstance, binding, pendingBubbles?.size) {
        controller.settleUnconfirmed()
        controller.markRetryRoutes()
    }
    // Background verification for uncertain endpoint sends: polls ingress + transcript with backoff
    // so delivery settles automatically without requiring a manual Check tap.
    val uncertainIngress = draft.sent?.takeIf { it.state == SentState.Uncertain && ingressId(it) != null }
    LaunchedEffect(key, uncertainIngress, connection, binding) {
        if (uncertainIngress == null || binding != Binding.Bound) return@LaunchedEffect
        val waits = longArrayOf(1_500L, 2_500L, 4_000L, 6_000L, 10_000L)
        var step = 0
        while (controller.draft.sent == uncertainIngress) {
            controller.ingressCheck(background = true)
            delay(waits[step.coerceAtMost(waits.lastIndex)])
            step++
        }
    }
    val keyboard = LocalSoftwareKeyboardController.current

    // In Chat the endpoint and its queue are read at the instance poll's
    // pace, also while nothing is queued: a steer queued at the desktop must
    // show here too. A failed read shows nothing rather than an old queue.
    // Read again at once when Herdr's status turns: until then the slot
    // holds on the earlier read (slotGates), so the wait is one read, not a poll;
    // a read of a turn Herdr already reads over is asked again soon (probePollMs).
    val probeTarget = controller.composerTarget()?.takeIf { reading && !tspView.available && it.instance != null && agentNamed(it.agent, Harness.endpointAgents) }
    val paneStatus = view?.agentIn(key.pane)?.status
    val statusNow by rememberUpdatedState(paneStatus)
    LaunchedEffect(probeTarget, connection) {
        val target = probeTarget ?: return@LaunchedEffect
        target.instance ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            connection.ingressHub(target.pane).hold(target, working = { paneWorking }) { probe, reads -> probePollMs(probe, statusNow, reads) }
        }
    }
    // Herdr's status turned: read at once, not at the next poll.
    LaunchedEffect(paneStatus) { if (probeTarget != null) connection.ingressHub(key.pane).refreshNow() }
    LaunchedEffect(probeTarget, connection) {
        val instance = probeTarget?.instance ?: return@LaunchedEffect
        connection.ingressHub(key.pane).reading.collect { r ->
            if (r != null && r.target.instance == instance) controller.onReading(r, instance)
        }
    }
    val probe = controller.probe
    val checkedPane = controller.checkedPane
    // Kilo lists no waiting steer: its own steers leave the record once the
    // server reads the session idle, the only answer that says so. A send
    // whose withdraw got no answer comes back into the editor once its chip
    // goes without a retry; not while a withdraw is on its way, which answers itself.
    val unlistedSteers = agentNamed(draft.agent, Harness.unlistedSteerAgents)
    val withdrawing = controller.withdrawing
    LaunchedEffect(probe, unlistedSteers, withdrawing) {
        if (withdrawing != null) return@LaunchedEffect
        val held = controller.draft
        val settled = queueSettled(probe, held, unlistedSteers, held.instance?.path, controller.value.text) ?: return@LaunchedEffect
        controller.settleQueue(settled)
    }
    val endpointSteer = controller.endpointSteer
    val queueVerb = controller.queueVerb

    val attachState = controller.attachState
    val attachBlocked = attachBlock(
        binding = binding,
        sending = waiting,
        unsettled = draft.unsettled,
        target = controller.composerTarget(),
        count = draft.attachments.size,
        max = MAX_ATTACHMENTS,
    )
    // Nothing goes to a host before the user agreed for that
    // host. The question comes before the picker, so a Cancel picks and
    // uploads nothing; the action it held runs only on Copy.
    val consent = controller.consent
    var consentAsk by remember(key) { mutableStateOf<Pair<Node, () -> Unit>?>(null) }

    fun withConsent(action: () -> Unit) {
        val node = connection.node
        if (consent.granted(node)) action() else consentAsk = node to action
    }

    // Images shared into this draft from another app upload as a pick does, once its own agent can take files.
    val awaitingUpload = draft.attachments.filter { it.awaitsUpload }.map { it.id }
    LaunchedEffect(awaitingUpload, attachBlocked, connection) {
        if (awaitingUpload.isEmpty() || attachBlocked != null && attachBlocked != AttachBlock.Full) return@LaunchedEffect
        withConsent { awaitingUpload.forEach(controller::upload) }
    }

    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_ATTACHMENTS)) { controller.attach(it) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { controller.attach(it) }

    // The draft's target title, for the placeholder, the field's hint and the notices: its tab, as the header says it.
    // The displayed destination can outlive its transport, but never grants it permission. Worked out once per
    // view, not per keystroke: across every tab of a big session it costs more than the keystroke itself (F-B9).
    val titleWhere = remember(presentation, key.pane) { presentation?.paneWhere(key.pane) ?: "" }
    val draftTitle = remember(presentation, key.pane) { presentation?.composerTitle(key.pane) ?: "" }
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
        composerSendGate(reading, probe, if (reading) check?.chatSend else check?.send, checkedPane,
            endpointExpected = tspView.available || draft.instance != null && agentNamed(draft.agent, Harness.endpointAgents))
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
    val busy = controller.draftBusy
    // A Chat send already out of the editor (its bubble holds it) leaves the field the user's: typing
    // goes on and the keyboard stays, and a Send meanwhile goes right after it (ComposerController.flight).
    val detached = controller.detached
    // A send typed into the pane keeps its text here until the history has it. Its bubble shows it meanwhile, so the
    // field looks sent: empty, open, the keyboard up. Only when nothing confirms it for a while does the held text show.
    val typedBubble = controller.typedBubble
    var typedFresh by remember(typedBubble) { mutableStateOf(typedBubble != null) }
    LaunchedEffect(typedBubble) {
        delay(((typedBubble?.at ?: return@LaunchedEffect) + TYPED_QUIET_MS - System.currentTimeMillis()).coerceAtLeast(0))
        typedFresh = false
    }
    val leaving = typedFresh && chatKept != null && (controller.waiting || draft.sent?.state == SentState.InPane) && draft.sent?.text == value.text
    // What is typed meanwhile waits here and joins the field once it is the user's again.
    LaunchedEffect(leaving, busy, chatKept, sessionReady) {
        val next = chatKept?.typedNext?.takeIf { it.text.isNotEmpty() } ?: return@LaunchedEffect
        if (leaving || busy || !sessionReady) return@LaunchedEffect
        val text = io.github.erikfrish.herdline.data.withdrawnText(controller.value.text, next.text)
        controller.edit(if (controller.value.text.isEmpty()) next else TextFieldValue(text, TextRange(text.length)))
        chatKept.typedNext = TextFieldValue("")
    }
    val fieldHeld = busy && !detached && !leaving
    // The field locks while a delivery runs; unlocking a focused field shows the keyboard again.
    // A Send with the keyboard down drops focus first, so the keyboard stays down once it settles.
    val focusManager = LocalFocusManager.current
    LaunchedEffect(fieldHeld) { if (fieldHeld && !imeVisible) focusManager.clearFocus() }
    // Files hold the draft back until each is uploaded for this very target.
    val attachReady = attachState == AttachmentsState.None || attachState == AttachmentsState.Ready
    // Why Insert is off, named in the + menu; the desktop is never moved for it (TC-RCPT-4).
    val coreNeedsControl = connection.node.backend == io.github.erikfrish.herdline.data.Backend.HerdrCore &&
        view?.panes?.firstOrNull { it.id == key.pane }?.interactive != true
    val insertBlocked = if (coreNeedsControl && binding == Binding.Bound && !draft.blank && !draft.unsettled) {
        InsertBlock.Refused("takes_size")
    } else insertBlock(
        sending = waiting,
        withdrawing = withdrawing != null,
        draft = draft,
        binding = binding,
        attachments = attachState,
        insert = check?.insert,
        desktopElsewhere = reading && desktop != key.pane,
    )
    val insertEnabled = insertBlocked == null
    val endpoint = endpointRoute(reading, draft.instance, submit = true, checkedPane = checkedPane)
    // The pane's steer gate where the pane route steers: a live endpoint answers for OMP itself,
    // and herdr-core types only on a pane this phone holds.
    val paneSteer = when {
        endpoint && probe is IngressProbe.Live -> null
        coreNeedsControl -> ComposerCheck.Gate(false, "takes_size")
        else -> paneSteerGate(check, reading)
    }
    val gates = slotGates(
        free = (!busy && draft.mayDeliver(binding) || detached && binding == Binding.Bound && holdsDraft) && attachReady && !mismatched,
        sendGate = sendGate,
        check = check,
        paneWorking = paneWorking,
        endpoint = endpoint,
        endpointSteer = endpointSteer,
        probe = probe,
        probedWorking = controller.probeAskedWorking,
        bound = draft.instance != null,
        staged = draft.attachments.isNotEmpty(),
        // The endpoint's steer where the program has one; the pane's paste is OMP's alone.
        steers = if (endpoint) agentNamed(draft.agent, Harness.steerAgents) else check?.program == "omp",
        paneSteer = paneSteer,
    )
    val sendEnabled = gates.sendEnabled
    val steerEnabled = gates.steerEnabled
    // Whether Steer is the working agent's verb here, from the route alone:
    // never from the text, so the slot's face does not flip while typing.
    val steerRoute = gates.steerRoute
    // Why Steer is off with text in the field, in Steer's own words: a disabled slot is never silent.
    val steerHold = silentSendHold(steerEnabled, holdsDraft, controller.sending, draft.unsettled, resizingReason(paneSteer?.takeIf { !it.ok }?.reason))
    val rebind = NoticeAction(stringResource(R.string.composer_rebind)) { controller.rebind() }
    // Move here: offered where moveHere would go through; for unlocked text,
    // which may already be in its pane, only after a confirmation (R5); onto a
    // held tab, refused in words, not by a missing button (R6).
    val sourceUnlocked = draft.sent?.state == SentState.Unlocked
    // Only another pane's draft is read, from disk, once per pane shown, never on each keystroke (F-B9);
    // the move itself reads it again when tapped.
    val moveTarget = viewed?.takeIf { it != key.pane }
    val targetDraft = remember(moveTarget, busy) { moveTarget?.let { store.get(key.copy(pane = it)) } }
    val moveOffer = moveHereOffer(busy, targetDraft, sourceUnlocked)
    val moveHereAction = when (moveOffer) {
        MoveHereOffer.Offered -> NoticeAction(stringResource(R.string.composer_move_here), tag = "composer:move_here") {
            viewed?.let { controller.moveHere(it) }
        }
        MoveHereOffer.ConfirmUnlocked -> NoticeAction(stringResource(R.string.composer_move_here), tag = "composer:move_here") {
            moveAsk = viewed
        }
        MoveHereOffer.TargetHeld, MoveHereOffer.Hidden -> null
    }
    val checkDescription = stringResource(R.string.composer_check_description)
    val unlock = NoticeAction(stringResource(R.string.composer_unlock)) { unlockAsk = true }
    val checkAction = NoticeAction(stringResource(R.string.composer_check), description = checkDescription, onClick = onOpenTerminal)
    val openTerminal = NoticeAction(stringResource(R.string.composer_open_terminal), onClick = onOpenTerminal)
    val insertNoEnter = NoticeAction(stringResource(R.string.composer_insert_no_enter), tag = "composer:insert_no_enter") { controller.deliver(submit = false) }.takeIf { insertEnabled }

    // A steer the history already shows leaves the queue at once, not at the endpoint's next read.
    val panel = if (checkedPane) QueuePanel.Hidden else if (unlistedSteers) unlistedQueuePanel(probe, draft, draft.instance?.path) else
        withoutDelivered(queuePanel(probe), draft, outbox?.takeIf { reading }?.of(key.pane)?.history?.entries)
    // Which single notice the slot shows, highest priority first (composerNotice).
    val model = composerNotice(
        NoticeFacts(
            binding = binding,
            holdsDraft = holdsDraft,
            unsettled = draft.unsettled,
            pending = pending != null,
            steer = steer,
            sent = draft.sent,
            sentHasIngressId = ingressId(draft.sent) != null,
            steadyUnknown = steadyUnknown,
            mismatched = mismatched,
            targetGone = targetGone,
            unlockedShown = unlockedNoticeShown(draft),
            blocked = blocked,
            refused = refusal != null,
            reading = reading,
            desktopElsewhere = desktop != key.pane,
            steerRoute = steerRoute,
            queueVerb = queueVerb,
            attachReady = attachReady,
            panelUnsupported = panel is QueuePanel.Unsupported,
            remoteDraftConfirmed = remoteDraftConfirmed(check),
            // Chat shows a confirmed message as its own bubble: no notice repeats it.
            sentShown = sentNoticeShown(draft.sent, value.text, noticeLive) && !(reading && draft.sent?.state == SentState.Confirmed),
            olderHook = !controller.restartGaveUp && olderHookOffer(reading, draft.agent, probe, view?.agentIn(key.pane)?.status, steerRoute, draft.instance?.hostStandIn == true),
            restart = controller.restart,
        ),
    )
    // While it leaves, its bubble says so and nothing else does.
    val quiet = leaving && (model == ComposerNotice.Pending || model is ComposerNotice.SteerWorking || model == ComposerNotice.InPane)
    val primary: Notice? = if (quiet) null else when (model) {
        null -> null
        // The session's offline strip already says the host is unreachable: one notice, not two.
        is ComposerNotice.Offline -> Notice(
            stringResource(if (model.held) R.string.composer_offline_held else R.string.composer_offline),
            warning = model.held,
        )
        ComposerNotice.Pending -> Notice(stringResource(R.string.composer_pending), warning = false)
        is ComposerNotice.SteerWorking -> Notice(
            stringResource(if (model.notShown) R.string.steer_not_shown else R.string.steer_pending),
            warning = false,
            // Steer's own progress keeps it in the slot.
            role = NoticeRole.Working,
        )
        is ComposerNotice.SteerLeft -> when (model.kind) {
            // Only the paste's confirmation is missing: what the box holds is unknown.
            SteerLeft.NotShown -> Notice(stringResource(R.string.steer_left_not_shown), openTerminal)
            SteerLeft.Expired -> Notice(stringResource(R.string.steer_expired), openTerminal)
            SteerLeft.Left -> Notice(stringResource(R.string.steer_left), openTerminal)
        }
        ComposerNotice.IngressUncertain -> Notice(
            stringResource(R.string.ingress_uncertain),
            unlock,
        )
        // Never confirmed by itself, so the way out stands beside the sentence, not in the + menu.
        ComposerNotice.InPane -> if (unprovableImages(draft.sent, draft.agent)) {
            Notice(stringResource(R.string.composer_images_unproven), unlock, checkAction, warning = inPaneWatched)
        } else Notice(
            stringResource(inPaneNotice(draft.sent)),
            checkAction,
            unlock,
            warning = inPaneWatched,
        )
        // Asks first: the text may already be in the pane (lab.8.1 U).
        ComposerNotice.Uncertain -> Notice(stringResource(R.string.composer_uncertain), checkAction, unlock)
        ComposerNotice.BootChanged -> Notice(stringResource(R.string.composer_restarted, draftTitle), rebind)
        ComposerNotice.AgentChanged -> Notice(
            stringResource(R.string.composer_agent_changed, check?.agent ?: stringResource(R.string.composer_plain_terminal), draft.agent ?: stringResource(R.string.composer_plain_terminal)),
            rebind,
        )
        // A Retry held for another session in the pane: one tap binds to it and sends.
        ComposerNotice.AgentRestarted -> Notice(
            stringResource(if (controller.retryHeld != null) R.string.composer_new_session else R.string.composer_agent_restarted, check?.agent ?: draft.agent ?: ""),
            controller.retryHeld?.let {
                NoticeAction(stringResource(R.string.composer_send_new_session), tag = "composer:send_new_session", primary = true) { controller.sendToNewSession() }
            } ?: rebind,
        )
        // Written before this pane's session was read; Rebind binds it to the one read now.
        ComposerNotice.InstanceUnknown -> Notice(
            stringResource(R.string.composer_instance_unknown),
            rebind.takeIf { draft.instance == null && readInstance != null },
        )
        // Onto a held tab the move is refused in words, not by a missing button (R6).
        ComposerNotice.PaneGone -> Notice(
            stringResource(if (moveOffer == MoveHereOffer.TargetHeld) R.string.composer_pane_gone_target_held else R.string.composer_pane_gone),
            moveHereAction,
        )
        ComposerNotice.DraftFor -> Notice(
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
        ComposerNotice.Unlocked -> Notice(
            stringResource(R.string.composer_unlocked),
            checkAction,
            NoticeAction(stringResource(R.string.composer_dismiss), tag = "composer:unlocked_dismiss") { controller.acknowledge() },
        )
        // CT-1 S6: the pane read here isn't on the desktop, so the check
        // can't see its terminal. Insert keeps its own check; only the
        // labelled Show moves the desktop, and nothing is resent.
        ComposerNotice.TargetUnchecked -> Notice(
            stringResource(R.string.reason_target_unchecked, draftTitle),
            insertNoEnter,
            NoticeAction(stringResource(R.string.focus_reading_shared, draftTitle), tag = "composer:show_shared") { onShowShared(key.pane) },
        )
        is ComposerNotice.Blocked -> when (val code = model.code) {
            // The compact panel already explains this refusal and opens its full hook diagnostic.
            REASON_UNSUPPORTED -> Notice(reasonText(code), cause = code)
            // Insert goes only where its own check passes; Send stays disabled.
            "agent_working" -> {
                // Steer, where the route has it, is the slot's own face.
                // Staged images on an OMP pane need a usable control endpoint: that is why there is
                // no Steer, ahead of any other reason. Else, where there is no Steer, the reason the
                // card gives for it (§3.5), else the plain one.
                val noControl = draft.attachments.isNotEmpty() && ompControlMissing(draft.agent, probe)
                // Where the pane route has no Steer now, its own refusal says why, in one line.
                val steerRefusal = workingSteerRefusal(paneSteer, steerRoute)
                val working = when {
                    noControl -> stringResource(R.string.omp_no_control)
                    steerRefusal == "takes_size" -> stringResource(R.string.hc_reason_takes_size)
                    steerRefusal != null -> stringResource(reasonRes(steerRefusal))
                    else -> controlReason(draft.agent, HarnessKey.SteerQueue, R.string.control_steer_unavailable)
                        ?: stringResource(R.string.reason_agent_working)
                }
                val steering = stringResource(if (endpointSteer) R.string.steer_help_endpoint else R.string.steer_help_short)
                Notice(
                    text = if (!steerRoute) working else steerHold?.let { stringResource(holdRes(it, SlotFace.Steer)) } ?: steering,
                    first = insertNoEnter,
                    role = if (steerRoute) NoticeRole.Working else NoticeRole.Other,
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
                Notice(reasonText(code), hide)
            }
            REMOTE_DRAFT -> Notice(
                stringResource(if (insertEnabled) R.string.composer_remote_draft else R.string.composer_remote_draft_no_append),
                // The one action here that delivers the draft: filled.
                NoticeAction(stringResource(R.string.composer_append), tag = "composer:append", primary = true) { controller.deliver(submit = false) }.takeIf { insertEnabled },
                NoticeAction(
                    stringResource(R.string.composer_clear_in_terminal),
                    description = stringResource(R.string.composer_clear_in_terminal_description),
                    onClick = onOpenTerminal,
                ),
            )
            // UR4: each unreadable-box cause says what was measured. Only rows
            // measured under the box, or OMP's measured question (UR4b), send
            // the user to Terminal. Insert, Steer's start and the precheck all
            // refuse before anything is written, so the words say "Nothing
            // sent"; a refused steer Enter is SteerPhase.Left, never this.
            "editor_list_below", "editor_dialog_open" -> Notice(
                reasonText(code),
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
                    reasonText(code),
                    NoticeAction(
                        stringResource(if (moves) R.string.composer_fit_pane_moves else R.string.composer_fit_pane),
                        tag = "composer:fit_pane",
                        description = stringResource(if (moves) R.string.composer_fit_pane_moves_spoken else R.string.composer_fit_pane_spoken, draftTitle),
                    ) { onFitPane(key.pane) },
                )
            }
            "popup_open", "not_visible", "scrolled" -> Notice(reasonText(code), openTerminal)
            else -> Notice(stringResource(causeRes(code, panel), (panel as? QueuePanel.Unusable)?.reason.orEmpty()), cause = code)
        }
        // Working, a restart would end the turn: the same line says when, without the action.
        ComposerNotice.OlderHook -> if (paneWorking) {
            Notice(stringResource(R.string.restart_older_hook_working), warning = false)
        } else Notice(
            stringResource(R.string.restart_older_hook),
            NoticeAction(stringResource(R.string.restart_confirm_action), tag = "composer:restart_session") { restartAsk = true },
            warning = false,
        )
        ComposerNotice.RestartRunning -> Notice(stringResource(R.string.restart_running), warning = false)
        is ComposerNotice.RestartRefused -> Notice(
            stringResource(restartReasonRes(model.code)),
            NoticeAction(stringResource(R.string.composer_dismiss), tag = "composer:restart_dismiss") { controller.dismissRestart() },
        )
        ComposerNotice.AttachHeld -> Notice(stringResource(R.string.attachment_held), warning = attachState != AttachmentsState.Uploading)
        ComposerNotice.Sent -> draft.sent?.let { sent ->
            val reuse = NoticeAction(stringResource(R.string.composer_reuse)) { controller.reuse(sent.text) }
            Notice(
                stringResource(sentNoticeText(sent), sentNoticeName(sent, draftTitle)),
                if (sentNoticeChecks(sent)) checkAction else reuse,
                reuse.takeIf { sentNoticeChecks(sent) },
                warning = false,
            )
        }
    }
    // The slot's verb: Steer while no outranking notice is shown.
    val face = slotFace(steerRoute, queueVerb, primary?.role ?: NoticeRole.None)
    val slotEnabled = if (face == SlotFace.Steer) steerEnabled else sendEnabled
    val slotGate = if (face == SlotFace.Steer) paneSteer else check?.send
    val notice = primary ?: when (val hold = silentSendHold(slotEnabled, holdsDraft, controller.sending, draft.unsettled, resizingReason(slotGate?.takeIf { !it.ok }?.reason)).takeUnless {
        leaving || !silentHoldAllowed(model) || reading && !mismatched && panel is QueuePanel.Unsupported
    }) {
        // Never a silent dead slot: while a reason settles, or the tap is
        // being checked, the slot says so in its own verb (lab.8 Chat
        // report), and names a resize the check sees right now (10018 RZ-text).
        null -> null
        SendHold.Unsettled -> Notice(stringResource(holdRes(hold, face)), role = if (face == SlotFace.Steer) NoticeRole.Working else NoticeRole.Other)
        else -> {
            // "Checking" only while something is really being checked: a send in flight, or a pane read that gave
            // no answer yet. A gate that already answered no says why in one line; with no reason at all the slot
            // stays quiet rather than claim a check that is not running.
            val refused = slotGate?.takeIf { !it.ok }?.reason?.takeIf { it.isNotEmpty() && !resizingReason(it) }
            when {
                controller.sending || gates.rereading || slotGate == null || resizingReason(slotGate.reason) ->
                    Notice(stringResource(holdRes(hold, face)), warning = false, role = if (face == SlotFace.Steer) NoticeRole.Working else NoticeRole.Other)
                refused == "pane_sized_elsewhere" -> {
                    // The Steer gate alone can refuse for the size (no primary notice names it): offer the same Fit.
                    val moves = reading && desktop != key.pane
                    Notice(
                        stringResource(reasonRes(refused)),
                        NoticeAction(
                            stringResource(if (moves) R.string.composer_fit_pane_moves else R.string.composer_fit_pane),
                            tag = "composer:fit_pane",
                            description = stringResource(if (moves) R.string.composer_fit_pane_moves_spoken else R.string.composer_fit_pane_spoken, draftTitle),
                        ) { onFitPane(key.pane) },
                        warning = false,
                        role = if (face == SlotFace.Steer) NoticeRole.Working else NoticeRole.Other,
                    )
                }
                refused != null -> Notice(stringResource(reasonRes(refused)), warning = false, role = if (face == SlotFace.Steer) NoticeRole.Working else NoticeRole.Other)
                else -> null
            }
        }
    }
    val slotHint = if (face == SlotFace.Steer) {
        stringResource(R.string.steer_route, draftTitle)
    } else {
        stringResource(R.string.chat_send_route, draftTitle).takeIf { reading }
    }
    // Phone Live voice: only on an OMP whose extension offers it; /live then starts it here, not on the host's mic.
    val liveSupported = reading && control != null && controlOn && control.liveSupported.collectAsState().value == true
    // The control is resolved when each call is made: a reconnect replaces the connection's control, and a stop must still reach the host.
    // Keyed by node + pane (not control), so a transient reconnect never tears down an active Live voice call.
    val latestControl by rememberUpdatedState(control)
    val live = remember(connection.node.id, key.pane, control != null) {
        if (control == null) null else {
            val app = context.applicationContext as? HerdlineApp
            val nodeId = connection.node.id
            val pane = key.pane
            LiveVoiceController(context.applicationContext) { app?.connection(nodeId)?.control(pane) ?: latestControl }
        }
    }
    val liveUi = live?.ui?.collectAsState()?.value ?: LiveUi()
    DisposableEffect(live) { onDispose { live?.stop() } }
    LaunchedEffect(liveUi.transcript, liveUi.transcripts, liveUi.sessionEpoch, chatKept) {
        val kept = chatKept ?: return@LaunchedEffect
        liveUi.transcripts.forEach { kept.recordLive(liveUi.sessionEpoch, it) }
        liveUi.transcript?.let { kept.recordLive(liveUi.sessionEpoch, it) }
    }
    var liveVoice by remember { mutableStateOf<String?>(null) }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            keyboard?.hide()
            live?.start(liveVoice)
        } else live?.deny(context.getString(R.string.live_permission_denied))
    }
    fun startLive(voice: String?) {
        liveVoice = voice
        if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            keyboard?.hide()
            live?.start(voice)
        } else {
            askMic.launch(android.Manifest.permission.RECORD_AUDIO)
        }
    }
    // Hex dictation: the phone records and the host's Hex transcribes; the session screen owns the recording and routes the text.
    // The composer is one target among the open form fields: the caret here takes it unless the user picked another.
    val hex = LocalHexSession.current
    val insertSpoken: (String) -> Unit = { spoken -> controller.edit(insertDictatedText(controller.value, spoken)) }
    rememberHexFieldTarget(HEX_COMPOSER_TARGET, stringResource(R.string.hex_target_chat), insertSpoken)
    val sendTap: () -> Unit = if (face == SlotFace.Steer) controller::steerTap else controller::send
    val slotTap: () -> Unit = {
        val command = if (liveSupported) parseLiveCommand(value.text) else null
        if (command != null) {
            controller.edit(TextFieldValue(""))
            startLive(command.voice)
        } else {
            sendTap()
        }
    }

    // U6-WRONG-TAB: the panel speaks of the draft's pane (its probe, queue and
    // withdraw); while the draft is for a pane other than the one read, it
    // would read as this tab's state, so only the slot's Draft for notice
    // speaks. The probe keeps running for queueSettled.
    if (reading && !mismatched) {
        // An unusable endpoint the notice names is said there, once: the panel's line of the same cause goes.
        // A steer lifts out of this block into its bubble: the block eases in and out, the last queue held while it leaves.
        val shownPanel = besideNotice(panel, noticeCause(refusal, steadyPrecheck, notice?.cause))
        var lastPanel by remember(key) { mutableStateOf(shownPanel) }
        if (shownPanel != QueuePanel.Hidden) lastPanel = shownPanel
        val queueMotion = motionAllowed()
        androidx.compose.animation.AnimatedVisibility(
            shownPanel != QueuePanel.Hidden || controller.withdrawNote != null || withdrawing != null,
            enter = androidx.compose.animation.expandVertically(io.github.erikfrish.herdline.ui.chat.tsp.finite(queueMotion, io.github.erikfrish.herdline.ui.components.glide()), expandFrom = androidx.compose.ui.Alignment.Top) +
                androidx.compose.animation.slideInVertically(io.github.erikfrish.herdline.ui.chat.tsp.finite(queueMotion, io.github.erikfrish.herdline.ui.components.glide())) { it / 2 } +
                androidx.compose.animation.fadeIn(io.github.erikfrish.herdline.ui.chat.tsp.finite(queueMotion, androidx.compose.animation.core.tween(160))),
            exit = androidx.compose.animation.shrinkVertically(io.github.erikfrish.herdline.ui.chat.tsp.finite(queueMotion, androidx.compose.animation.core.tween(160)), shrinkTowards = androidx.compose.ui.Alignment.Top) +
                androidx.compose.animation.slideOutVertically(io.github.erikfrish.herdline.ui.chat.tsp.finite(queueMotion, androidx.compose.animation.core.tween(160))) { -it / 2 } +
                androidx.compose.animation.fadeOut(io.github.erikfrish.herdline.ui.chat.tsp.finite(queueMotion, androidx.compose.animation.core.tween(120))),
        ) {
            IngressQueuePanel(
                if (shownPanel != QueuePanel.Hidden) shownPanel else lastPanel,
                withdrawing,
                controller.withdrawNote,
                controller::withdraw.takeIf { withdrawOffered(probe) },
                onPromote = if (agentNamed(draft.agent, Harness.queueAgents)) controller::promote else null,
            )
        }
    }

    // Compact (J2): the notice is the field's top line (ComposerBand); its
    // actions sit in the band. Side: its own unpadded block above the band.
    // The regular fit has no block: its notice is the band's own line.
    if (fit.noticeBlock && !fit.twoRow) {
        notice?.let {
            val modifier = Modifier.fillMaxWidth().padding(bottom = fit.noticeGap.dp).testTag("composer:notice")
            NoticeRow(it, accent, modifier, padded = fit.noticePadded, lines = fit.noticeLines(LocalDensity.current.fontScale))
        }
    }

    val numbers = remember(draft.attachments, controller.inlineImages) { imageNumbers(draft.attachments, controller.inlineImages) }
    val inlineFiles = if (controller.inlineImages) draft.attachments else emptyList()
    val pasteImages: PasteImages? = if (fieldHeld || !sessionReady) null else { uris, input ->
        if (attachBlocked != null) {
            android.widget.Toast.makeText(context, when (attachBlocked) {
                AttachBlock.Full -> context.getString(R.string.attach_full, MAX_ATTACHMENTS)
                AttachBlock.Rebind -> context.getString(R.string.attach_confirm_pane)
                else -> context.getString(R.string.attach_needs_agent)
            }, android.widget.Toast.LENGTH_SHORT).show()
        } else {
            if (!consent.granted(connection.node)) editorOpen = false
            val at = controller.value.selection.min
            withConsent {
                try {
                    input?.requestPermission()
                    controller.attach(uris, at, input)
                } catch (_: SecurityException) {
                    android.widget.Toast.makeText(context, R.string.attachment_reason_unreadable, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    val chips: @Composable (Modifier) -> Unit = { modifier ->
        AttachmentChips(
            attachments = draft.attachments,
            numbers = numbers,
            progress = controller.progress,
            target = controller.composerTarget(),
            host = connection.node.title,
            enabled = !busy,
            onRemove = { controller.removeAttachment(it.id) },
            onRetry = { withConsent { controller.upload(it.id) } },
            modifier = modifier,
            deliveryFailed = refusal != null,
        )
    }
    // Compact and Side have no room for the chip row (J2): the To-line
    // counts the files and the larger editor shows their chips (§2.6).
    val embeddedFiles = reading && fit.chips && fit.twoRow && !(liveUi.showsBar && live != null)
    if (fit.chips && !embeddedFiles) chips(Modifier)
    // Suggestions above the field get a bounded height so the editor and bar rows stay visible with IME up.
    if (beforeInput != null) {
        val maxH = with(LocalDensity.current) { (260.dp / fontScale.coerceAtLeast(1f)).roundToPx() }
        androidx.compose.ui.layout.Layout(content = { beforeInput() }) { measurables, constraints ->
            val cap = if (constraints.hasBoundedHeight) minOf(constraints.maxHeight, maxH) else maxH
            val placeables = measurables.map { it.measure(constraints.copy(minHeight = 0, maxHeight = cap)) }
            val h = placeables.sumOf { it.height }
            layout(constraints.maxWidth, h) { var y = 0; placeables.forEach { it.placeRelative(0, y); y += it.height } }
        }
    }

    // The To-line names the node first, qualified as Inbox and Tabs do when two share a name (W10152).
    val toHost = hostLabels((context.applicationContext as? HerdlineApp)?.connections?.collectAsState()?.value?.values?.map { it.node }.orEmpty())[connection.node.id]
        ?: connection.node.title
    if (modelSheet && barControl != null) OmpModelSheet(barControl, rememberTspColors(accent)) { modelSheet = false }
    // The working line offers Stop when text or files occupy the send slot.
    SideEffect { chatKept?.draftTyped = holdsDraft }
    // Chat on an omp-native pane: a compact key row over the keyboard while a prediction or completion waits or the keyboard is up.
    val tspGhost = if (tspOn) tspComposer(tspView.dock).ghost?.takeIf { value.text.isEmpty() } else null
    val tspList = if (tspOn) tspCompletion(tspLayer(tspView.layer).completion)?.takeIf { it.items.isNotEmpty() } else null
    fun browse(older: Boolean) = controller.browseHistory(older) { sentPrompts(chatKept?.history?.entries) }
    val workingFooter = chatKept?.footer(sessionReady && state is Connection.State.Connected, paneStatus)
    val onStopRun = workingFooter?.takeIf { !it.stopping }?.onStop
    if (tspLive != null) {
        TspKeyStrip(
            visible = tspOn && reading && (tspGhost != null || tspList != null || imeVisible),
            motion = motionAllowed(),
            c = rememberTspColors(accent),
            onEsc = { if (tspList == null && onStopRun != null) onStopRun() else tspLive.keys("\u001b") },
            onTab = { tspAccept(tspLive, tspGhost, tspList) },
            onLeft = {
                if (tspList != null) tspLive.keys("\u001b[D")
                else {
                    val pos = (value.selection.start - 1).coerceAtLeast(0)
                    controller.edit(value.copy(selection = TextRange(pos)))
                }
            },
            onRight = {
                if (tspGhost != null || tspList != null) tspAccept(tspLive, tspGhost, tspList)
                else {
                    val pos = (value.selection.end + 1).coerceAtMost(value.text.length)
                    controller.edit(value.copy(selection = TextRange(pos)))
                }
            },
            onUp = {
                if (tspList != null) tspLive.keys("\u001b[A") else browse(older = true)
            },
            onDown = {
                if (tspList != null) tspLive.keys("\u001b[B") else browse(older = false)
            },
        )
    }
    androidx.compose.animation.Crossfade(
        targetState = liveUi.showsBar && live != null,
        animationSpec = androidx.compose.animation.core.tween(if (motionAllowed()) 180 else 0),
        label = "liveBar",
    ) { liveShown ->
    if (liveShown && live != null) {
        LiveVoiceBar(
            ui = liveUi,
            levelsFlow = live.levels,
            accent = accent,
            onMute = live::toggleMute,
            onSetMuted = live::setMuted,
            onSelectRoute = live::selectRoute,
            onClearRouteError = live::clearRouteError,
            onEnd = { live.stop() },
            onRetry = { startLive(liveVoice) },
            modifier = Modifier.padding(top = 12.dp),
        )
    } else androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth()) {
        val hexUi = hex?.ui?.value
        if (hex != null && hexUi != null && hexUi.phase != HexPhase.Idle) {
            HexDictationBar(
                ui = hexUi,
                levelsFlow = { hex.controller.levels },
                accent = accent,
                onCancel = hex.controller::cancel,
                onDone = hex.controller::finish,
                onRetry = hex.controller::retry,
                onModels = { hex.sheet = true },
                onDismissError = hex.controller::clearError,
                targets = hex.registry.targets,
                selectedTargetId = hex.selectedTargetId,
                onSelectTarget = hex::selectTarget,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        ComposerBand(
        onStartLive = if (liveSupported) ({ startLive(null) }) else null,
        onDictate = if (sessionReady && hex != null) ({ hex.dictateInto(HEX_COMPOSER_TARGET) }) else null,
        onHexModels = if (sessionReady && hex != null) ({ hex.sheet = true }) else null,
        transformation = if (leaving) androidx.compose.ui.text.input.VisualTransformation.None else pasteVisuals(inlineFiles, numbers, controller.blocks, accent),
        pasteImages = pasteImages,
        blocks = controller.blocks,
        onToggleBlock = controller::toggleBlock,
        value = if (leaving) chatKept.typedNext else value,
        onValueChange = if (leaving) ({ next ->
            // The keyboard may still commit the last word of what was sent.
            val since = System.currentTimeMillis() - (typedBubble?.at ?: 0)
            if (chatKept.typedNext.text.isNotEmpty() || !lateCommit(value.text, next.text, since)) chatKept.typedNext = next
        }) else controller::edit,
        accent = accent,
        title = draftTitle,
        destinationMismatch = mismatched,
        view = presentation,
        toHost = toHost,
        toPane = if (mismatched) key.pane else viewed,
        sendHint = slotHint,
        agentStatus = check?.status,
        contextFraction = contextHairlineFraction((barControl ?: control)?.context?.collectAsState()?.value),
        readOnly = fieldHeld || !sessionReady,
        fieldCanFocus = sessionReady,
        menu = menu,
        // Chat talks to the agent: the terminal-only keys stay in Terminal.
        menuItems = if (reading) menuItems - setOf(ComposerAction.Insert, ComposerAction.TerminalKeyboard) else menuItems,
        fit = fit,
        attachmentsLine = if (fit.chips) {
            null
        } else {
            attachmentsLine(draft.attachments, controller.uploads.keys.toSet(), controller.composerTarget())?.let { attachmentsLineText(it) }
        },
        noticeActions = if (fit.noticeBlock) emptyList() else listOfNotNull(notice?.first, notice?.second),
        inlineNotice = notice?.text?.takeIf { !fit.noticeBlock },
        onMenu = { menu = it },
        insertEnabled = insertEnabled,
        insertReason = insertBlocked?.let { stringResource(insertBlockRes(it)) },
        sendEnabled = slotEnabled,
        face = face,
        onInsert = { controller.deliver(submit = false) },
        onSend = slotTap,
        // Beside Steer, Queue stays one tap away; a command only runs, so it gets no second verb.
        onQueue = controller::send.takeIf { face == SlotFace.Steer && queueVerb && !controller.holdsCommand() },
        queueEnabled = sendEnabled,
        sends = controller.sends,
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
        locked = draft.unsettled && !waiting && !leaving,
        onUnlock = { unlockAsk = true },
        inFlight = waiting && !detached && !leaving,
        namesPane = !reading,
        attachments = if (embeddedFiles && draft.attachments.isNotEmpty() && !leaving) chips else null,
        hasAttachments = files > 0 && !leaving,
        // While Chat's agent works, the empty slot is its Stop; typing turns it back into Send or Steer.
        // A Stop on its way keeps the slot, which turns its ring until the answer and then plays it.
        onStop = workingFooter?.onStop,
        stopping = workingFooter?.stopping == true,
        stopProblem = workingFooter?.problem,
        focusAsk = focusAsk,
        noticeLine = noticeLine(notice).takeIf { fit.twoRow },
        fieldHint = fieldHint(
            // Only a lost link says "offline": a session still entering (not ready) has no check either.
            offline = binding == Binding.Offline && state !is Connection.State.Connected,
            working = face != SlotFace.Send || workingFooter?.stopping == false,
            queues = face == SlotFace.Queue,
            asking = check?.status == AgentStatus.Blocked,
        ),
        ghost = tspGhost,
        cardOpen = reading && control?.dialogs?.collectAsState()?.value?.isNotEmpty() == true,
        tspBar = when {
            tspOn && tspLive != null -> {
                { TspBarParts(tspComposer(tspView.dock), tspLive, rememberTspColors(accent)) }
            }
            // The model and context chips stay in their slots in every state, an open ask included.
            barControl != null -> {
                {
                    val scope = rememberCoroutineScope()
                    OmpControlBar(barControl, barModels, chatKept?.history?.entries, rememberTspColors(accent), onModel = { modelSheet = true })
                }
            }
            // Any other agent in Chat: the model its last reply recorded and the session's cost, read-only.
            !tspOn && barControl == null && chatKept?.history?.entries?.let { chatFooterData(it).model } != null -> {
                { ChatReadOnlyBar(chatKept?.history?.entries, chatKept?.history?.context, rememberTspColors(accent)) }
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
    }
    }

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
            onDismiss = {
                consentAsk = null
                // Refused for this host: images shared to it stay on the phone and are not asked about again.
                controller.holdSharedFiles()
            },
            destructive = false,
        )
    }

    if (restartAsk) {
        ConfirmDialog(
            title = stringResource(R.string.restart_session),
            // Chat read the session as not written yet: the agent comes back on a new one, not with history.
            text = stringResource(restartConfirmRes(fresh = outbox?.of(key.pane)?.read?.pending == true)),
            confirm = stringResource(R.string.restart_confirm_action),
            onConfirm = {
                restartAsk = false
                controller.restartSession()
            },
            onDismiss = { restartAsk = false },
            destructive = false,
        )
    }

    if (unlockAsk) {
        ConfirmDialog(
            title = stringResource(R.string.composer_unlock),
            text = stringResource(R.string.composer_unlock_warning),
            confirm = stringResource(R.string.composer_unlock),
            onConfirm = {
                unlockAsk = false
                controller.unlock()
            },
            onDismiss = { unlockAsk = false },
            destructive = false,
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
                controller.moveHere(to)
            },
            onDismiss = { moveAsk = null },
            destructive = false,
        )
    }

    if (editorOpen) {
        LargerEditor(
            value = value,
            transformation = pasteVisuals(inlineFiles, numbers, emptyList(), accent),
            pasteImages = pasteImages,
            onValueChange = controller::edit,
            accent = accent,
            title = draftTitle,
            agentStatus = check?.status,
            view = presentation,
            toHost = toHost,
            toPane = if (mismatched) key.pane else viewed,
            sendHint = slotHint,
            readOnly = fieldHeld || !sessionReady,
            fieldCanFocus = sessionReady,
            sendEnabled = slotEnabled,
            face = face,
            insertEnabled = insertEnabled,
            onInsert = { controller.deliver(submit = false) },
            onSend = {
                slotTap()
                editorOpen = false
            },
            sends = controller.sends,
            onFieldFocus = onFieldFocus,
            onDismiss = { editorOpen = false },
            locked = draft.unsettled && !waiting,
            inFlight = waiting && !detached,
            notice = notice,
            chips = chips,
        )
    }

    prefillConflict?.let { incoming ->
        InfoSheet(
            title = stringResource(R.string.composer_rewind_draft_title),
            onDismiss = { prefillConflict = null },
        ) {
            Text(stringResource(R.string.composer_rewind_draft_body))
            ItemRow(
                title = stringResource(R.string.composer_replace),
                onClick = {
                    prefillConflict = null
                    if (controller.prefill(incoming, replace = true)) focusAsk++
                },
            )
            ItemRow(
                title = stringResource(R.string.composer_append),
                onClick = {
                    prefillConflict = null
                    if (controller.prefill(incoming, replace = false)) focusAsk++
                },
            )
        }
    }

    // A held source or target refuses the move: the dialog's Replace and
    // Append are never offered onto text that may already be in its pane.
    controller.moveConflict?.takeIf { !moveRefused(busy, store.get(key.copy(pane = it))) }?.let { to ->
        val toTitle = view?.composerTitle(to) ?: to
        InfoSheet(
            title = stringResource(R.string.composer_has_draft, toTitle),
            onDismiss = { controller.moveConflict = null },
        ) {
            Text(stringResource(R.string.composer_has_draft_body))
            ItemRow(
                title = stringResource(R.string.composer_replace),
                onClick = {
                    controller.moveConflict = null
                    controller.moveHere(to, MoveResolution.Replace)
                },
            )
            ItemRow(
                title = stringResource(R.string.composer_append),
                onClick = {
                    controller.moveConflict = null
                    controller.moveHere(to, MoveResolution.Append)
                },
            )
        }
    }
}

/** Tab / right arrow: the prediction the empty field shows, else the open completion's selected (or first) item, else a plain Tab. */
private fun tspAccept(live: io.github.erikfrish.herdline.core.tsp.TspLive, ghost: String?, list: io.github.erikfrish.herdline.core.tsp.TspCompletion?) = when {
    ghost != null -> live.acceptGhost()
    list != null -> live.accept(list.listId, list.selected ?: list.items.first().id)
    else -> live.keys("\t")
}

/** The user's sent prompts in [entries], newest first, each once in a row. */
private fun sentPrompts(entries: List<io.github.erikfrish.herdline.core.TranscriptEntry>?): List<String> =
    entries.orEmpty().asReversed().mapNotNull { e ->
        if (e.kind != TranscriptKind.Message || e.role != "user") null
        else e.blocks.filterIsInstance<TranscriptBlock.Text>().joinToString("\n") { it.text }.takeIf { it.isNotBlank() }
    }.fold(mutableListOf<String>()) { acc, t -> if (acc.lastOrNull() != t) acc.add(t); acc }
