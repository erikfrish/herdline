package io.github.erikfrish.herdline.ui.chat

import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.ChatDialog
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.DIALOG_ANSWERED_ELSEWHERE
import io.github.erikfrish.herdline.core.Harness
import io.github.erikfrish.herdline.core.HarnessKey
import io.github.erikfrish.herdline.core.HarnessRuntime
import io.github.erikfrish.herdline.core.HostError
import io.github.erikfrish.herdline.core.IngressChildren
import io.github.erikfrish.herdline.core.IngressProbe
import io.github.erikfrish.herdline.core.IngressJob
import io.github.erikfrish.herdline.core.MarkerKind
import io.github.erikfrish.herdline.core.IngressSubagent
import io.github.erikfrish.herdline.core.ServerProbe
import io.github.erikfrish.herdline.core.StopRoute
import io.github.erikfrish.herdline.core.TranscriptDetached
import io.github.erikfrish.herdline.core.TranscriptDetachment
import io.github.erikfrish.herdline.core.TranscriptPage
import io.github.erikfrish.herdline.core.TranscriptPending
import io.github.erikfrish.herdline.core.TranscriptRead
import io.github.erikfrish.herdline.core.TranscriptRefusal
import io.github.erikfrish.herdline.core.TranscriptRefused
import io.github.erikfrish.herdline.core.hostError
import io.github.erikfrish.herdline.core.mediaRequest
import io.github.erikfrish.herdline.core.transcriptRequest
import io.github.erikfrish.herdline.core.tsp.TspEvents
import io.github.erikfrish.herdline.core.visibleDialogs
import io.github.erikfrish.herdline.ui.chat.tsp.OmpAskCard
import io.github.erikfrish.herdline.ui.chat.tsp.TspCardView
import io.github.erikfrish.herdline.ui.chat.tsp.JobTiles
import io.github.erikfrish.herdline.ui.chat.tsp.TspNotices
import io.github.erikfrish.herdline.ui.chat.tsp.TspSheets
import io.github.erikfrish.herdline.ui.chat.tsp.rememberTspColors
import io.github.erikfrish.herdline.ui.components.EmphasizedDecelerate
import io.github.erikfrish.herdline.ui.components.exit
import io.github.erikfrish.herdline.ui.components.glide
import io.github.erikfrish.herdline.ui.components.jelly
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.glass.GlassButton
import io.github.erikfrish.herdline.ui.session.Outage
import io.github.erikfrish.herdline.ui.session.controlReason
import io.github.erikfrish.herdline.ui.session.hostErrorRes
import io.github.erikfrish.herdline.ui.session.ompControlMissing
import io.github.erikfrish.herdline.ui.session.outageTime
import io.github.erikfrish.herdline.ui.session.rememberOutage
import io.github.erikfrish.herdline.ui.session.rememberPaneAgentSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * The widest a line of prose grows in landscape and on a tablet: about 80
 * characters of body text. Prose and the user bubble's row take it, so both
 * end on one edge; code, tables and tool output keep the list's full width
 * and scroll sideways. Phones in portrait are narrower than the cap.
 */
internal val ProseMaxWidth = 560.dp

/**
 * The prose width in force: [ProseMaxWidth], or on a wide window the shared
 * Chat column less its gutters, so replies, bubbles and cards end on one edge.
 */
internal val LocalProseMaxWidth = androidx.compose.runtime.staticCompositionLocalOf { ProseMaxWidth }

/** The widest a user bubble grows: 85 % of the column, at most this. */
internal val BubbleMaxWidth = 560.dp

internal val PillHeight = 36.dp

/** Under and over the Latest pill in a [dense][ChatView] list. */
private val DensePillGap = 2.dp

/** The dense pill: one touch target, at the list's end edge. */
internal val CompactPillSize = 48.dp
private val DensePillEnd = 4.dp

/**
 * The OMP agent in [pane] as a conversation, read from the session file
 * Herdr names for that pane. The agent keeps running in its terminal; this
 * only reads. Interactive dialogs are answered in the terminal: a blocked
 * agent shows a card that opens it, never buttons that pretend to answer.
 *
 * What it reads changes only this pane's own [ChatKept], never the mode
 * shown (C9): a pane it cannot read stays in Chat on its own page, loading,
 * empty, a read error with Retry or a typed refusal, and a refresh that
 * fails after a transcript loaded keeps it under the stale strip.
 *
 * [dense] drops the list's own top and bottom padding, for a window that
 * leaves the conversation only a few lines (a landscape phone with the
 * keyboard up, lab.7.3 J2).
 */
@Composable
fun ChatView(
    connection: Connection,
    pane: String,
    accent: Color,
    onTerminal: (() -> Unit)?,
    modifier: Modifier = Modifier,
    tabTitle: String? = null,
    dense: Boolean = false,
    /** The caller's memory for one connection and daemon boot, so each pane read here comes back as it was (CT-1). */
    memory: ChatMemory,
    /** A stacked editable Chat places metadata next to its editor instead. */
    footerByEditor: Boolean = false,
    historyModifier: Modifier = Modifier,
    sessionReady: Boolean = true,
    /** On a wide window the one centered column the transcript lives in; null keeps the full width. */
    columnMax: Dp? = null,
    /** The page first shows more than its loading skeleton: history, an empty session or why it cannot read. */
    onShown: () -> Unit = {},
    /** The search row is open above the list; [onSearchClose] is its Close. */
    searching: Boolean = false,
    onSearchClose: () -> Unit = {},
    /** The attachments menu (images, files, links of the loaded history) is open; [onAttachmentsClose] is its dismissal. */
    attachments: Boolean = false,
    onAttachmentsClose: () -> Unit = {},
) {
    // A reconnect is a new Connection and starts over, as a restarted daemon is a new
    // memory (the caller's is keyed on both). A new OMP instance in the pane resets what it
    // loaded (ChatHistory.merge).
    key(connection, pane, memory) {
        // Wide, prose, bubbles and cards fill the column's gutters, not the phone's 560 dp.
        CompositionLocalProvider(LocalProseMaxWidth provides (columnMax?.minus(32.dp) ?: ProseMaxWidth)) {
            ChatContent(connection, pane, memory.of(pane), accent, onTerminal, modifier, tabTitle, dense, footerByEditor, historyModifier, sessionReady, columnMax, onShown, searching, onSearchClose, attachments, onAttachmentsClose)
        }
    }
}

/**
 * What each pane's Chat loaded and the reader opened, kept while another
 * pane is read. The caller makes one per host and daemon boot, since a
 * restarted daemon may reuse pane ids, and keeps it across reconnects to the
 * same boot; a read's outcome stays in the memory it was made through.
 */
class ChatMemory {
    private val panes = HashMap<String, ChatKept>()
    internal fun of(pane: String): ChatKept = panes.getOrPut(pane) { ChatKept() }

    /** Whether [pane] holds history read through this memory. */
    internal fun holds(pane: String): Boolean = panes[pane]?.history != null

    /**
     * A Chat send to [pane] just left the editor: its bubble shows at once, Sending, and the
     * sender moves it on ([Outgoing.phase]). Null for a send with no text, which shows no bubble.
     */
    internal fun post(pane: String, text: String, files: List<io.github.erikfrish.herdline.data.DraftAttachment> = emptyList(), record: String? = null): Outgoing? {
        if (text.isBlank()) return null
        return Outgoing(++posted, text, System.currentTimeMillis(), files, record).also { of(pane).outbox.add(it) }
    }

    /** [pane]'s bubbles for the [pending] sends its draft keeps and this memory lacks, added in order. */
    internal fun restore(pane: String, pending: List<io.github.erikfrish.herdline.data.PendingSend>): List<Outgoing> {
        val outbox = of(pane).outbox
        return restoredBubbles(outbox, pending) { ++posted }.also { outbox.addAll(0, it) }
    }

    /** The send [out] to [pane] needs no bubble any more (typed into the pane instead, or shown in the agent's queue). */
    internal fun unsend(pane: String, out: Outgoing) {
        panes[pane]?.outbox?.remove(out)
    }

    /** A send to [pane] the agent's queue gave back (withdrawn): its oldest bubble with [text] goes. */
    fun withdrawn(pane: String, text: String) {
        val outbox = panes[pane]?.outbox ?: return
        outbox.indexOfFirst { it.text == text }.takeIf { it >= 0 }?.let(outbox::removeAt)
    }

    private var posted = 0L
}

/**
 * The [ChatMemory] of one host's current daemon boot: a new boot starts a
 * new one, since a restarted daemon may reuse pane ids, and a read's outcome
 * is the memory's it was made through. A null boot (no view yet, or a link
 * that is down or coming back) keeps the current memory.
 */
class ChatMemories {
    private var boot: String? = null
    private var memory = ChatMemory()

    fun at(boot: String?): ChatMemory {
        if (boot != null && boot != this.boot) {
            if (this.boot != null) memory = ChatMemory()
            this.boot = boot
        }
        return memory
    }
}

/** Programs Chat reaches through their own server, whose absence the card names (card §3.4). */
private val SERVER_AGENTS = setOf("opencode", "kilo")

/**
 * The card's runtime row for [pane]: what the native core says of its
 * OpenCode or Kilo server (Connection.ingressNeedsServer). Unknown until it
 * answers and after a failed probe. Asked again whenever the link, the boot,
 * the pane's agent or its instance changes, never polled. When Chat has not
 * read the pane yet, one history read names the instance first. Grok's
 * ambiguous-session refusal, once a read returned it, is said on the card.
 */
@Composable
fun rememberHarnessRuntime(connection: Connection, memory: ChatMemory, pane: String?): HarnessRuntime {
    val view by connection.view.collectAsState()
    val linkLive = connection.state.collectAsState().value is Connection.State.Connected
    val boot = view?.boot
    val agent = pane?.let { view?.agentIn(it) }
    val server = SERVER_AGENTS.any { it.equals(agent?.agent, ignoreCase = true) }
    val identity = pane?.let { memory.of(it).history?.identity }
    val probe by produceState(ServerProbe.Unknown, connection, linkLive, boot, pane, agent, identity) {
        if (pane == null || boot == null || !server || !linkLive) return@produceState
        // Its history landing changes [identity] and asks again with it.
        if (identity == null) {
            memory.of(pane).recheck(connection::transcript, pane)
            return@produceState
        }
        if (identity.agent !in SERVER_AGENTS) return@produceState
        val target = Connection.ComposerTarget(connection.node.id, connection.node.session, boot, pane, identity.agent, identity)
        value = connection.ingressNeedsServer(target)
            .fold({ missing -> if (missing) ServerProbe.Missing else ServerProbe.Present }, { ServerProbe.Unknown })
    }
    // The typed Grok refusals where Chat stands behind no one session (ChatRefusal.ambiguousSession): the card says it too.
    return HarnessRuntime(server = probe, ambiguousSession = ambiguousSession(pane?.let { memory.of(it).read.refusal }))
}

/** Text handed from Chat to the composer; [askIfNonEmpty] prompts Replace vs Append when a draft is already in the field. */
internal data class ChatPrefill(val text: String, val askIfNonEmpty: Boolean = false)

/** One spoken turn with the Live session ([epoch]) it came from. */
internal data class LiveSpeech(val epoch: Int, val transcript: io.github.erikfrish.herdline.core.OmpLiveTranscript) {
    val role get() = transcript.role
    val turn get() = transcript.turn
    val text get() = transcript.text
    val final get() = transcript.final
}

internal class ChatKept {
    var history by mutableStateOf<ChatHistory?>(null)
    /** The saved page Chat opened on (B1), until the first live read replaces or continues it. */
    var cached by mutableStateOf<io.github.erikfrish.herdline.data.CachedPage?>(null)
    /** [cached] still stands after [io.github.erikfrish.herdline.data.PageCache.CACHED_MARK_MS]: the Cached mark shows. */
    var cachedLate by mutableStateOf(false)
    /** The daemon boot Chat reads under now, as the view says; plain, set by the composed Chat. */
    var boot: String? = null
    // Keep the presentation, never the disposed Chat's scope or Stop target.
    private var workingFooter by mutableStateOf<WorkingFooterState?>(null)
    private var attached by mutableStateOf(false)
    private var running = false
    private var liveStop: (() -> Unit)? = null
    val dispatchStop: () -> Unit = { liveStop?.invoke() }

    fun footer(connected: Boolean, status: AgentStatus?): WorkingFooterState? =
        if (attached || (connected && turnRuns(status))) workingFooter else null

    fun publishFooter(footer: WorkingFooterState?, working: Boolean, stop: () -> Unit) {
        attached = true
        running = working
        liveStop = stop.takeIf { footer?.onStop != null }
        workingFooter = footer
    }

    fun detachFooter() {
        liveStop = null
        attached = false
        workingFooter = if (running) workingFooter?.copy(stopping = false, problem = null) else null
    }
    /** The link as this pane's Chat saw it: a run on screen when it went says Reconnecting (B4). */
    var link by mutableStateOf(LinkWatch())
    /** The composer holds text, so its one button is Steer and Stop moves to the working line. */
    var draftTyped by mutableStateOf(false)
    /** Chat sends the history doesn't show yet, oldest first. */
    val outbox = mutableStateListOf<Outgoing>()

    /** Typed while the send before it still holds the draft; the composer puts it into the field after. */
    var typedNext by mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(""))
    /** Live voice spoken turns for this pane, shown inline in the chat feed like OMP's TUI. */
    val liveLines = mutableStateListOf<LiveSpeech>()

    /** Turns are keyed by (epoch, role, turn): a later Live session never overwrites an earlier one's. */
    fun recordLive(epoch: Int, t: io.github.erikfrish.herdline.core.OmpLiveTranscript) {
        if (t.text.isBlank()) return
        val line = LiveSpeech(epoch, t)
        val at = liveLines.indexOfLast { it.epoch == epoch && it.role == t.role && it.turn == t.turn }
        if (at >= 0) {
            liveLines[at] = line
        } else {
            liveLines.add(line)
            if (liveLines.size > 60) liveLines.removeAt(0)
        }
    }
    /** History rows of user messages that replaced a pale bubble: drawn in place, never faded in a second time. Plain, not state. */
    val handedOff = HashMap<String, Long>()
    /** Rows whose Copy line is on screen: true once it was there, false while it waits for its turn to end. Plain, not state. */
    val copyShown = HashMap<String, Boolean>()
    /** Timestamps of the messages Chat drew live: their history rows keep the live rows' keys (withLiveReplies). Plain, not state. */
    val liveShown = HashSet<Long>()
    /** The text of each live reply row being written (liveTexts), read by that row alone. */
    val liveText = mutableStateMapOf<String, String>()
    /** Text a message's Quote, Edit, or Rewind hands the composer; it takes it once and clears it. */
    var prefill by mutableStateOf<ChatPrefill?>(null)
    val read = ChatReadState()
    val expanded = mutableStateMapOf<String, Boolean>()
    var seen by mutableStateOf<ReadBoundary?>(null)
    // Made on the first image row: a pane that shows none never builds its caches.
    val media by lazy { ChatMedia() }
    private val rechecking = Mutex()
    // The poll's reads and the re-checks', one at a time per link ([transcript] names it: a bound
    // `connection::transcript` is equal for one connection): a slow read never lands over a newer answer,
    // and one stuck on a link that went never holds up the next link's reads, nor lands after them (B4).
    private var readLink: Any? = null
    private var reading = Mutex()
    private var epoch = 0L

    private fun lockFor(link: Any): Pair<Mutex, Long> = synchronized(this) {
        if (link != readLink) {
            readLink = link
            reading = Mutex()
            epoch++
        }
        reading to epoch
    }

    private fun current(at: Long): Boolean = synchronized(this) { at == epoch }

    /**
     * One read of [pane]'s next page through [transcript]
     * ([Connection.transcript]), the poll's and a re-check's alike; it
     * records how it went. A read a newer link overtook is dropped.
     */
    suspend fun readNext(transcript: suspend (JSONObject) -> Result<TranscriptPage>, pane: String): Boolean {
        val (lock, at) = lockFor(transcript)
        return lock.withLock { readNextLocked(transcript, pane, at) }
    }

    private suspend fun readNextLocked(transcript: suspend (JSONObject) -> Result<TranscriptPage>, pane: String, at: Long): Boolean {
        // A saved page from another daemon boot names nothing the host knows now: read the newest page afresh.
        val known = history?.takeUnless { cached.let { it != null && (boot == null || it.boot != boot) } }
        val after = known?.let { TranscriptRead.After(it.end) } ?: TranscriptRead.Tail
        val page = transcript(transcriptRequest(pane, known?.identity, after))
        if (!current(at)) return true
        page.onSuccess { read ->
            // Merged into whatever is current now: a load of older entries may have finished meanwhile.
            history = landRead(history, cached, boot, read)
            cached = null
            this.read.succeeded()
        }.onFailure { error ->
            if (error is TranscriptPending) {
                history = null
                cached = null
                expanded.clear()
            }
            read.failed(error)
        }
        return page.isSuccess || read.pending
    }

    /**
     * One read of [pane]'s newest page that names no session (`expect`
     * null), so the host identifies the pane's session afresh: the Chat tap
     * on a hookless OMP, and a tap on Detached. A page replaces what was
     * shown, never merged, so no entry of another session joins the frozen
     * one; a failure keeps the frozen page and its Detached.
     */
    suspend fun identify(transcript: suspend (JSONObject) -> Result<TranscriptPage>, pane: String): Result<TranscriptPage> {
        val (lock, _) = lockFor(transcript)
        return lock.withLock { identifyLocked(transcript, pane) }
    }

    // Each identify that bound the pane afresh, whoever asked for it (a tap, the hint's Restart).
    private val identified = Channel<Unit>(Channel.CONFLATED)

    /**
     * While Detached: wait for a tap on it ([tap]; true, the caller identifies the pane), or for an
     * identify made elsewhere that bound the pane again, as after a restart (false: nothing to do).
     */
    suspend fun awaitIdentify(tap: ReceiveChannel<Unit>): Boolean {
        identified.tryReceive()
        if (read.detached == null) return false
        return select {
            tap.onReceive { true }
            identified.onReceive { false }
        }
    }

    private suspend fun identifyLocked(transcript: suspend (JSONObject) -> Result<TranscriptPage>, pane: String): Result<TranscriptPage> {
        read.identifying = true
        try {
            val page = transcript(transcriptRequest(pane, null, TranscriptRead.Tail))
            page.onSuccess { got ->
                if (history?.identity != got.identity) expanded.clear()
                history = ChatHistory.of(got)
                cached = null
                read.succeeded()
                identified.trySend(Unit)
            }.onFailure { error ->
                val refusal = (error as? TranscriptRefused)?.refusal
                when {
                    read.detached == null -> read.failed(error)
                    // Still no session proved: the reason it gives now.
                    refusal is TranscriptRefusal.Unbound -> read.detached = TranscriptDetachment.Refused(refusal.reason)
                    error is TranscriptDetached -> read.detached = error.detachment
                }
            }
            return page
        } finally {
            read.identifying = false
        }
    }

    /**
     * One read while Chat is not composed to poll (F-OBS1); null when one is
     * already in flight, so repeated asks never stack reads.
     */
    suspend fun recheck(transcript: suspend (JSONObject) -> Result<TranscriptPage>, pane: String): Boolean? {
        if (!rechecking.tryLock()) return null
        try {
            return readNext(transcript, pane)
        } finally {
            rechecking.unlock()
        }
    }
}

/**
 * [history] with the live page [read] taken in. While it is the [cached] page Chat opened on, a read
 * under another daemon boot or of another session replaces it (never shown as current); one that
 * continues it merges, the same entry offsets keeping the same item keys. A boot not known yet
 * proves nothing, so it replaces too.
 */
internal fun landRead(history: ChatHistory?, cached: io.github.erikfrish.herdline.data.CachedPage?, boot: String?, read: TranscriptPage): ChatHistory =
    if (cached != null && (boot == null || !cached.continuedBy(boot, read.identity))) ChatHistory.of(read)
    else history?.merge(read, appended = true) ?: ChatHistory.of(read)

/**
 * How this pane's last reads went, kept with its history rather than
 * remembered, so leaving Chat for Terminal and coming back keeps the strip
 * (or its dismissal) until a good read ends it (HH-2).
 */
internal class ChatReadState {
    var problem by mutableStateOf<HostError?>(null)
    /** Set with [problem] when the core refused the session by type; it never clears by itself. */
    var refusal by mutableStateOf<TranscriptRefusal?>(null)
    var pending by mutableStateOf(false)
    /**
     * Set when a read-only binding stopped holding: what is shown stays, as
     * the last confirmed page, and nothing is read until a tap identifies
     * the pane again ([ChatKept.identify]).
     */
    var detached by mutableStateOf<TranscriptDetachment?>(null)
    /** A read without `expect` is in flight. */
    var identifying by mutableStateOf(false)
    /** The failed refresh the cached history shows under. */
    val outage = mutableStateOf(Outage())

    fun succeeded() {
        problem = null
        refusal = null
        pending = false
        detached = null
    }

    fun failed(error: Throwable) {
        // Not a failed refresh: the page shown is the last confirmed one, and says so.
        if (error is TranscriptDetached) {
            detached = error.detachment
            return
        }
        pending = error is TranscriptPending
        problem = if (pending) null else error.hostError
        refusal = lastingRefusal(error)
    }
}

/**
 * The refusal [error] carries when no retry ends it: any typed refusal, the
 * same kind on every poll. Null is a transient failure (I/O, a timeout, an
 * untyped core error), which the next poll may end.
 */
internal fun lastingRefusal(error: Throwable): TranscriptRefusal? = (error as? TranscriptRefused)?.refusal

/**
 * Whether Chat has nothing to show and says so: nothing [loaded], its last
 * read [failed], and that read was this Chat's own ([readHere]). A failure
 * kept in the pane's memory from before is no report on the pane now: Chat
 * opened again reads first, and only then says so.
 */
internal fun chatUnavailable(loaded: Boolean, failed: Boolean, readHere: Boolean, live: Boolean = true): Boolean =
    live && !loaded && failed && readHere

@Composable
private fun ChatContent(
    connection: Connection,
    pane: String,
    kept: ChatKept,
    accent: Color,
    onTerminal: (() -> Unit)?,
    modifier: Modifier,
    tabTitle: String?,
    dense: Boolean,
    footerByEditor: Boolean,
    historyModifier: Modifier,
    sessionReady: Boolean,
    columnMax: Dp?,
    onShown: () -> Unit,
    searching: Boolean,
    onSearchClose: () -> Unit,
    attachments: Boolean,
    onAttachmentsClose: () -> Unit,
) {
    var history by kept::history
    // Instant open (B1): a pane with nothing read yet starts from its saved page on the first frame.
    val pages = (LocalContext.current.applicationContext as io.github.erikfrish.herdline.HerdlineApp).pages
    val pageKey = remember(connection, pane) { io.github.erikfrish.herdline.data.PageKey(connection.node.id, connection.node.session, pane) }
    remember(kept) {
        if (kept.history == null) pages.load(pageKey)?.let {
            kept.cached = it
            kept.history = ChatHistory.of(it.page)
        }
    }
    // The Cached mark only once the live read is late, never as a flash on every open.
    LaunchedEffect(kept, kept.cached) {
        kept.cachedLate = false
        if (kept.cached == null) return@LaunchedEffect
        delay(io.github.erikfrish.herdline.data.PageCache.CACHED_MARK_MS)
        kept.cachedLate = kept.cached != null
    }
    var problem by kept.read::problem
    val refusal by kept.read::refusal
    var loadingOlder by remember { mutableStateOf(false) }
    // The item at the top of the screen when older ones were requested, and how far it was scrolled.
    var anchor by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val expanded = kept.expanded
    // Laid out at the end from the first frame, as a chat app opens: the list clamps the index to its last
    // item and fills up from there. Pinning waits on a first layout, which drew the top of the page (Load
    // older and the oldest rows) for a frame before it jumped to the end on a cold start's saved page.
    val list = rememberLazyListState(initialFirstVisibleItemIndex = OPEN_AT_END)
    val scope = rememberCoroutineScope()
    val gallery = remember(pane, history?.identity) { ChatGallery() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Retry cuts the wait before the next read short.
    val wake = remember { Channel<Unit>(Channel.CONFLATED) }
    // A change the host pushed also reads the dialogs and the asks at once (their own loops).
    val dialogWake = remember { Channel<Unit>(Channel.CONFLATED) }
    val askWake = remember { Channel<Unit>(Channel.CONFLATED) }
    // A taken Stop reads the program's turn state at once, not on its next poll.
    val stateWake = remember { Channel<Unit>(Channel.CONFLATED) }
    // The host watches the session file shown: polls are only a fallback then.
    var push by remember { mutableStateOf(false) }
    val colors = chatColors(accent)
    // What the agent does now: the live view's agent in this pane, never the last poll's answer,
    // and the agent's own server where it has one, for exactly the instance shown.
    val connected = connection.state.collectAsState().value is Connection.State.Connected
    val linkLive = sessionReady && connected
    val view by connection.view.collectAsState()
    kept.boot = view?.boot
    // Each page a live read brought is saved for the next open; the saved page itself is not saved again.
    LaunchedEffect(kept.history, kept.cached, view?.boot) {
        val boot = view?.boot ?: return@LaunchedEffect
        val shown = kept.history ?: return@LaunchedEffect
        if (kept.cached != null) return@LaunchedEffect
        pages.record(pageKey, boot, shown.identity, shown.entries, shown.hasOlder, shown.todos, shown.context)
    }
    var serverRunning by remember { mutableStateOf<Pair<io.github.erikfrish.herdline.core.TranscriptIdentity, Boolean>?>(null) }
    // The sessions the program's own server says this one started, for exactly the instance shown.
    var serverChildren by remember { mutableStateOf<Pair<io.github.erikfrish.herdline.core.TranscriptIdentity, IngressChildren>?>(null) }
    // A Stop the host took: once the program reads idle, Herdr's status still reading the wait is stale (afterStop).
    var stopTaken by remember(pane) { mutableStateOf(false) }
    // The dialogs a Stop closed (an approval denied): never drawn again, until a read no longer lists them.
    val stopClosed = remember(pane) { mutableStateMapOf<String, Unit>() }
    val herdrStatus = view?.agentIn(pane)?.status
    LaunchedEffect(herdrStatus) { if (herdrStatus != AgentStatus.Blocked && herdrStatus != AgentStatus.Working) stopTaken = false }
    // An omp-native pane's own live UI (model picker, completion, asks); nothing of Chat changes where the pane has none.
    val agent = rememberPaneAgentSession(connection, pane)
    val tsp = agent.tsp
    val tspView = agent.tspView
    // The host's own status word runs the turn on an omp-native pane: no ingress poll (as ingress.rs host_idle).
    val tspRunning = tspView.takeIf { it.available }?.status?.split(':')?.any { it == "state=working" || it == "state=blocked" }
    val serverRun = tspRunning ?: serverRunning?.takeIf { it.first == history?.identity }?.second
    val status = afterStop(chatStatus(linkLive, pane, view?.agentIn(pane), serverRun), stopTaken, serverRun)
    val busy by rememberUpdatedState(status == AgentStatus.Working || status == AgentStatus.Blocked)
    // B4: what this pane's Chat saw of the link, so its loss says Reconnecting. The link alone, never a session
    // that is not ready for another reason (a pane being read anew, a stopped agent): those are no outage.
    androidx.compose.runtime.SideEffect {
        kept.link = kept.link.observe(connected, if (linkLive) status else kept.link.liveStatus ?: status, System.currentTimeMillis())
    }
    val reconnecting = kept.link.reconnecting
    val tspColors = rememberTspColors(accent)
    val tspCards = tspView.cards
    val jobs = if (linkLive && tspView.open && !dense) tspView.jobs else emptyList()
    LaunchedEffect(tsp, linkLive) {
        if (linkLive) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { tsp.hold() }
    }
    // An ordinary OMP's controls (model, thinking, context, slash commands) over its ingress control line.
    val control = agent.control
    val controlTarget = remember(connection, view?.boot, history?.identity, pane) {
        val boot = view?.boot
        val identity = history?.identity
        if (boot == null || identity == null || identity.agent !in ENDPOINT_AGENTS || identity.readOnlyProbe) null
        else Connection.ComposerTarget(connection.node.id, connection.node.session, boot, pane, identity.agent, identity)
    }
    // An OpenCode or Kilo has the same bar from its own server: model, effort, context (no slash commands).
    val serverControl = agent.server
    val serverTarget = remember(connection, view?.boot, history?.identity, pane) {
        val boot = view?.boot
        val identity = history?.identity
        if (boot == null || identity == null || identity.agent !in SERVER_CONTROL_AGENTS || identity.readOnlyProbe) null
        else Connection.ComposerTarget(connection.node.id, connection.node.session, boot, pane, identity.agent, identity)
    }
    LaunchedEffect(control, serverControl, controlTarget, serverTarget, linkLive, tspView.available) {
        control.reset()
        serverControl.reset()
        val target = (controlTarget ?: serverTarget).takeIf { !tspView.available }
        connection.bindControl(pane, target)
        if (target == null || !linkLive) return@LaunchedEffect
        val server = controlTarget == null
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (server) serverControl.refresh(commands = true) else control.refresh(commands = true)
            while (true) {
                delay(CONTROL_REFRESH_MS)
                if (server) serverControl.refresh() else control.refresh()
            }
        }
    }
    // The asks a blocked ordinary OMP waits on, answered over the same control line; read only while it is blocked.
    val controlSupported = agent.controlSupported
    val askDialogs by control.dialogs.collectAsState()
    val asksSupported by control.asksSupported.collectAsState()
    val blockedNow = status == AgentStatus.Blocked
    LaunchedEffect(control, linkLive, blockedNow, controlSupported) {
        if (!blockedNow || !linkLive || controlSupported != true) {
            control.clearDialogs()
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                control.refreshDialogs()
                withTimeoutOrNull(ASK_POLL_MS) { askWake.receive() }
            }
        }
    }
    // A turn that just ended moved the context and the cost.
    var wasBusy by remember { mutableStateOf(false) }
    LaunchedEffect(busy) {
        if (wasBusy && !busy) {
            if (serverTarget != null) serverControl.refresh() else control.refresh()
        }
        wasBusy = busy
    }
    // The agent changed state: what it wrote with it is read now, never on the next poll.
    var lastStatus by remember { mutableStateOf(status) }
    LaunchedEffect(status) {
        if (status != lastStatus) {
            wake.trySend(Unit)
            dialogWake.trySend(Unit)
            askWake.trySend(Unit)
        }
        lastStatus = status
    }
    // Tern / omp-native TSP surface updates arrive over the live daemon stream: wake transcript
    // refresh immediately instead of waiting for the fallback poll timer.
    var lastTspPulse by remember(pane) { mutableStateOf<Triple<String?, Int, Int>?>(null) }
    val tspPulse = if (tspView.available) Triple(tspView.status, tspView.cards.size, tspView.jobs.size) else null
    LaunchedEffect(tspPulse) {
        if (tspPulse != null && lastTspPulse != null && tspPulse != lastTspPulse) {
            delay(200L)
            wake.trySend(Unit)
        }
        lastTspPulse = tspPulse
    }
    // The working clock counts from the run's start, held for the whole run (runStart), across
    // OMP's retries of a failed attempt in it ([runTurn]: the turn the clock belongs to).
    var runSince by remember(pane) { mutableStateOf<Long?>(null) }
    var runTurn by remember(pane) { mutableStateOf<String?>(null) }
    var sawIdle by remember(pane) { mutableStateOf(false) }

    // Whether this Chat has read the pane itself yet: until then a failure kept from an earlier one
    // (another pane read, or Chat closed meanwhile) says nothing about the pane now.
    var readHere by remember { mutableStateOf(false) }

    // A tap on Detached: one read that identifies the pane's session afresh.
    val identifyTap = remember { Channel<Unit>(Channel.CONFLATED) }
    // B5: back from the background, the rows the first read brings land at once, never fading in over the screen
    // that stood while away (the cross-fade of the old frame into the new one).
    var returning by remember { mutableStateOf(false) }
    val resumed = remember { booleanArrayOf(false) }
    // A new link (a reconnect) starts its own loop at once: its first read is immediate, whatever the old link still waits on.
    LaunchedEffect(linkLive, connection) {
        if (!linkLive) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // The first read over a saved page lands at once too: what it brings replaces or continues the
            // page in place, never fading and gliding in over the rows the saved page already shows.
            returning = resumed[0] || kept.cached != null
            resumed[0] = true
            while (true) {
                // Detached: the last confirmed page stays and nothing is read until a tap, or until the pane
                // was identified afresh elsewhere (the hint's Restart rebinds it to the process it started).
                if (kept.read.detached != null) {
                    if (kept.awaitIdentify(identifyTap)) kept.identify(connection::transcript, pane)
                    continue
                }
                val ok = kept.readNext(connection::transcript, pane)
                readHere = true
                if (returning) {
                    // The rows it brought are composed in this frame; later ones fade in as ever.
                    androidx.compose.runtime.withFrameNanos { }
                    returning = false
                }
                withTimeoutOrNull(readInterval(ok, push, busy)) { wake.receive() }
            }
        }
    }
    // The host's watch of the file shown: each change reads it at once. It also brings the reply being written.
    val watched = history?.identity
    // What the watch said of the replies being written; the list sees only their shape (liveShape), each row its text.
    val liveFull = remember(pane, watched) { arrayOf<List<HeldReply>>(emptyList()) }
    var liveHeld by remember(pane, watched) { mutableStateOf<List<HeldReply>>(emptyList()) }
    fun hold(next: List<HeldReply>) {
        liveFull[0] = next
        val texts = liveTexts(next)
        kept.liveText.keys.retainAll(texts.keys)
        texts.forEach { (key, text) -> if (kept.liveText[key] != text) kept.liveText[key] = text }
        val shape = liveShape(next)
        if (shape != liveHeld) liveHeld = shape
    }
    // A finger on the list: plain, read by the reveal each frame, so a touch recomposes nothing.
    val finger = remember { booleanArrayOf(false) }
    val revealSnap = remember { { finger[0] } }
    LaunchedEffect(linkLive, watched, connection) {
        push = false
        if (!linkLive || watched == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                followTranscript(
                    watch = { since -> connection.transcriptWatch(transcriptRequest(pane, watched, TranscriptRead.Tail), since, WATCH_WAIT_MS) },
                    pushed = {
                        push = it
                        // Nothing tells more of a reply now: what is drawn of it waits for the history only so long.
                        if (!it) hold(endedReplies(liveFull[0], System.currentTimeMillis()))
                    },
                    changed = {
                        wake.trySend(Unit)
                        dialogWake.trySend(Unit)
                        askWake.trySend(Unit)
                    },
                    live = { hold(heldReplies(liveFull[0], it, System.currentTimeMillis())) },
                )
            } finally {
                push = false
                hold(endedReplies(liveFull[0], System.currentTimeMillis()))
            }
        }
    }
    // A reply that ended and that no read showed leaves after its hold.
    LaunchedEffect(liveHeld) {
        val first = liveHeld.mapNotNull { it.endedAt }.minOrNull() ?: return@LaunchedEffect
        delay((first + LIVE_HOLD_MS - System.currentTimeMillis()).coerceAtLeast(0))
        hold(prunedReplies(liveFull[0], System.currentTimeMillis()))
    }

    val shown = history
    // A refresh that fails after a transcript loaded. A lost link is the session's strip, not this one.
    val outage by rememberOutage(if (shown == null) null else problem == null, state = kept.read.outage)
    val persistedItems = remember(shown?.entries) { shown?.let { chatItems(it.entries) }.orEmpty() }
    // A saved page is no account of the run now: its run clock waits for the first live read.
    val fromCache = kept.cached != null
    LaunchedEffect(status, persistedItems, fromCache) {
        if (fromCache) return@LaunchedEffect
        when (status) {
            AgentStatus.Idle, AgentStatus.Done -> sawIdle = true
            AgentStatus.Unknown -> sawIdle = false
            else -> Unit
        }
        val (since, turn) = runClock(runSince, runTurn, status, sawIdle, persistedItems, System.currentTimeMillis())
        runSince = since
        runTurn = turn
    }
    val identity = shown?.identity
    val footer = remember(shown?.entries) { chatFooterData(shown?.entries.orEmpty()) }
    val images = remember(identity) {
        identity?.let { id -> ChatImages(kept.media, id) { connection.media(mediaRequest(pane, id, it)) } }
    }
    // OpenCode, Kilo, and Codex ask through their own server: for OpenCode poll regardless of
    // status because a form/permission can stay open on an idle or running session; for Kilo/Codex
    // poll when blocked.
    val serverAgent = identity?.agent == "opencode" || identity?.agent == "kilo" || identity?.agent == "codex"
    val asked = status == AgentStatus.Blocked || identity?.agent == "opencode"
    // An OMP read only through the host's probe has no control endpoint: no dialogs to answer, no Stop.
    val readOnlyProbe = identity?.readOnlyProbe == true
    // Claude Code's hook is polled all the time, not only while blocked: every read tells the hook the phone is attached,
    // and without that it leaves the prompt to Claude's own terminal.
    val claudeAgent = identity?.agent == "claude"
    val dialogTarget = remember(connection, view?.boot, identity, pane, serverAgent && asked, tspView.available) {
        val boot = view?.boot
        val reads = identity?.agent in ENDPOINT_AGENTS && !readOnlyProbe || serverAgent && asked || claudeAgent && !readOnlyProbe
        if (boot == null || identity == null || !reads || tspView.available) null else Connection.ComposerTarget(connection.node.id, connection.node.session, boot, pane, identity.agent, identity)
    }
    // Stop goes where the program's Harness row says: its server, or one key in its pane.
    val stopTarget = remember(connection, view?.boot, identity, pane) {
        val boot = view?.boot
        if (boot == null || identity == null || readOnlyProbe || Harness.of(identity.agent).stop == StopRoute.None) null else Connection.ComposerTarget(connection.node.id, connection.node.session, boot, pane, identity.agent, identity)
    }
    // The turn as the program itself reads it: OpenCode's server (GET /api/session/active), and
    // OMP's own endpoint, whose idle stands against Herdr's "working" that a background job keeps
    // up after the turn ended. A read that fails or isn't Live says nothing: the pane's status stands.
    val stateTarget = remember(connection, view?.boot, identity, pane, tspView.available) {
        val boot = view?.boot
        if (boot == null || identity == null || tspView.available || !turnFromProgram(identity.agent, readOnlyProbe)) null else Connection.ComposerTarget(connection.node.id, connection.node.session, boot, pane, identity.agent, identity)
    }
    LaunchedEffect(stateTarget, linkLive) {
        serverRunning = null
        serverChildren = null
        val target = stateTarget ?: return@LaunchedEffect
        val instance = target.instance ?: return@LaunchedEffect
        if (!linkLive) return@LaunchedEffect
        val hub = connection.ingressHub(target.pane)
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // The pane's one shared endpoint poll; a taken Stop reads it at once.
            launch { hub.hold(target) { _, _ -> if (busy) BUSY_POLL_MS else IDLE_POLL_MS } }
            launch {
                while (true) {
                    stateWake.receive()
                    hub.refreshNow()
                }
            }
            launch {
                hub.reading.collect { r ->
                    if (r != null && r.target.instance == instance) {
                        serverRunning = (r.probe as? IngressProbe.Live)?.let { instance to !it.state.idle }
                    }
                }
            }
            // Only a program's own server (OpenCode, Kilo) lists a session's children; a failed read shows none, never an old list.
            if (Harness.of(target.agent.orEmpty()).stop == StopRoute.Server) {
                while (true) {
                    serverChildren = connection.ingressChildren(target).getOrNull()?.let { instance to it }
                    delay(if (busy) BUSY_POLL_MS else IDLE_POLL_MS)
                }
            }
        }
    }
    // Kept per pane, not per target: a re-read identity mid-call must not drop the tap's answer.
    var stopping by remember(pane) { mutableStateOf(false) }
    // Why the last Stop did nothing: a refusal's code (no key went), [STOP_NONE_RUNNING] or [STOP_UNCONFIRMED].
    var stopProblem by remember(pane) { mutableStateOf<String?>(null) }
    val runningNow by rememberUpdatedState(turnRuns(status))
    fun stop() {
        val target = stopTarget ?: return
        // One call at a time: a second tap while the first runs does nothing (Stop is greyed, "Stopping…").
        if (!linkLive || stopping) return
        stopping = true
        stopProblem = null
        scope.launch {
            var taken = false
            try {
                val result = stopOutcome(STOP_ANSWER_MS, { connection.ingressAbort(target) }) { stopProblem = it }
                if (result.getOrNull() == true) {
                    taken = true
                    stopTaken = true
                    // Taken: the transcript, the dialogs, the asks and the turn's state are read now.
                    wake.trySend(Unit)
                    dialogWake.trySend(Unit)
                    askWake.trySend(Unit)
                    // "Stopping…" holds until the turn ends (a waiting dialog closes first), or says it did not;
                    // each check asks the program's own state again rather than wait for a poll.
                    if (!stopSettles(STOP_SETTLE_MS) { stateWake.trySend(Unit); runningNow }) {
                        stopProblem = STOP_UNCONFIRMED
                        // The turn still runs, so whatever it waits on is open still: show it again.
                        stopClosed.clear()
                    }
                }
            } finally {
                // Not taken: the dialogs it would have closed are still open, so they show again.
                if (!taken) stopClosed.clear()
                stopping = false
            }
        }
    }
    val latestStop by rememberUpdatedState({ stop() })
    val footerStop = remember(pane) { { latestStop() } }
    // Herdr's status leaves Working a moment before the history read shows the reply: the row stays
    // over the history it was shown with until a newer read lands (or a short while passes), so
    // nothing blinks out between the two.
    // A turn waiting on the user's answer still runs: its row, clock and Stop stay (turnRuns).
    // A stop line the history shows after the run began ends the row at once, though Herdr may still read Working.
    val runBase = remember(pane) { RunBase() }
    // A saved page says nothing of the run now: its last rows are no run to show as working (a stale Working
    // with an old clock under Cached), so the run's row waits for the first live read.
    if (!turnRuns(status) || history == null || fromCache) runBase.on = false
    else if (!runBase.on) {
        runBase.on = true
        runBase.key = persistedItems.lastOrNull()?.key
    }
    val working = turnRuns(status) && !fromCache && !runStopped(persistedItems, runBase.key)
    val runActivity = if (status == AgentStatus.Blocked) stringResource(R.string.chat_waiting_answer) else workingOn(persistedItems)
    var workedOver by remember(pane) { mutableStateOf<List<ChatItem>?>(null) }
    var workedSince by remember(pane) { mutableStateOf<Long?>(null) }
    if (working) {
        androidx.compose.runtime.SideEffect {
            workedOver = persistedItems
            workedSince = runSince
        }
    }
    var trailOver by remember(pane) { mutableStateOf(false) }
    val trailing = workingTrails(status, workedOver, persistedItems, trailOver)
    LaunchedEffect(working, persistedItems) {
        if (working) {
            trailOver = false
            return@LaunchedEffect
        }
        delay(WORKING_TRAIL_MS)
        trailOver = true
    }
    // A failed attempt OMP may still retry says nothing yet: the line waits until the run has ended
    // and stayed so a moment (a retry's back-off can read idle), then says how it ended.
    val tailFailure = (persistedItems.lastOrNull() as? ChatItem.Marker)?.takeIf { it.kind == MarkerKind.Failed }?.key
    var settledFailure by remember(pane) { mutableStateOf<String?>(null) }
    LaunchedEffect(tailFailure, working) {
        if (tailFailure == null || working) return@LaunchedEffect
        delay(FAILURE_SETTLE_MS)
        settledFailure = tailFailure
    }
    // Only a run this Chat saw at work: a session opened on an old failure shows it at once.
    val holdFailure = workedOver != null && failureHeld(tailFailure, working, settledFailure)
    // A failure held while OMP may retry keeps the run's row, as the retry's back-off is still the run.
    // The reply landed: the line says Done a moment, its clock frozen, then folds away (S1).
    var doneAt by remember(pane) { mutableStateOf<Long?>(null) }
    // The reply landing (S1): the run's row was on screen, and the run ended on a new reply.
    var land by remember(pane) { mutableStateOf(ReplyLanding()) }
    // A run just over keeps its line until landStep has closed it: a frame without it would drop the list and lift it back.
    val footerWorking = if (footerByEditor && !dense && (working || trailing || holdFailure || doneAt != null || land.runFrom != null)) WorkingFooterState(
        // The trailing row offers no Stop: the turn already ended.
        if (working && stopTarget != null && linkLive) kept.dispatchStop else null,
        if (working) stopping else false, if (working) stopProblem else null,
        if (stopTarget == null) controlReason(identity?.agent, HarnessKey.Stop, R.string.control_stop_unavailable) else null,
        activity = runActivity,
        // The run's start, never the newest message: a steer or a send not read yet never moves it.
        since = if (working) runSince else workedSince,
        waiting = working && status == AgentStatus.Blocked,
        ended = doneAt.takeUnless { working || trailing || holdFailure },
    ) else null
    androidx.compose.runtime.SideEffect { kept.publishFooter(footerWorking, working, footerStop) }
    androidx.compose.runtime.DisposableEffect(kept) {
        onDispose { kept.detachFooter() }
    }
    // The endpoint's live children, folded into the task calls that spawned them.
    var liveSubagents by remember(dialogTarget) { mutableStateOf<List<IngressSubagent>>(emptyList()) }
    var liveJobs by remember(dialogTarget) { mutableStateOf<List<IngressJob>>(emptyList()) }
    val loaded = history != null
    val promptless = remember(persistedItems, liveHeld) { awaitsPrompt(persistedItems, liveHeld) }
    var promptWaited by remember(pane) { mutableStateOf(false) }
    LaunchedEffect(promptless) {
        promptWaited = false
        if (!promptless) return@LaunchedEffect
        delay(PROMPT_WAIT_MS)
        promptWaited = true
    }
    val drawLive = loaded && (!promptless || promptWaited)
    val items = remember(persistedItems, liveSubagents, holdFailure, liveHeld, drawLive) {
        val persisted = withLiveSubagents(if (holdFailure) persistedItems.dropLast(1) else persistedItems, liveSubagents)
        // The reply being written goes after the history, once there is one to put it under.
        if (drawLive) liveHeld.forEach { held -> held.reply.ts?.let(kept.liveShown::add) }
        withLiveReplies(persisted, if (drawLive) liveHeld else emptyList(), kept.liveShown)
    }
    var inspectedSubagentId by remember(identity) { mutableStateOf<String?>(null) }
    val openSubagent: (String) -> Unit = { inspectedSubagentId = it }
    inspectedSubagentId?.let { id ->
        val inspection = remember(items, id) { resolveSubagent(items, id) }
        if (inspection == null) SideEffect { inspectedSubagentId = null }
        else SubagentOverlay(inspection, colors, openSubagent) { inspectedSubagentId = null }
    }
    val aliveKids = remember(items) { activitySubagents(items) }
    val activityChildren = remember(aliveKids, dense, searching) { if (dense || searching) emptySet() else aliveKids.filter { it.status != SubagentStatus.Completed }.mapTo(HashSet()) { it.id } }
    var dialogs by remember(dialogTarget) { mutableStateOf<List<ChatDialog>>(emptyList()) }
    var dialogProblem by remember(dialogTarget) { mutableStateOf<HostError?>(null) }
    // The server holds more open dialogs than the snapshot shows: said, never passed off as all of them.
    var dialogsMore by remember(dialogTarget) { mutableStateOf(false) }
    var submittingDialog by remember(dialogTarget) { mutableStateOf<String?>(null) }
    val haptics = io.github.erikfrish.herdline.ui.components.rememberHaptics()
    val uncertainDialogs = remember(dialogTarget) { mutableStateMapOf<String, Boolean>() }
    val currentDialogTarget by rememberUpdatedState(dialogTarget)
    val dialogErrors = remember(dialogTarget) { mutableStateMapOf<String, String>() }
    // Questions this phone answered or declined, shown as they ended; never resent.
    val settledDialogs = remember(dialogTarget) { mutableStateMapOf<String, Pair<ChatDialog, DialogSettled>>() }
    // A Stop tap closes the dialogs open then (the host denies an approval before it aborts): they leave at once,
    // and a read that raced the host's close and still lists one never brings it back (stopClosed).
    LaunchedEffect(stopping) {
        if (!stopping || dialogs.isEmpty()) return@LaunchedEffect
        dialogs.forEach { stopClosed[it.id] = Unit }
        dialogs = emptyList()
    }
    // The endpoint's last read for an OMP pane: without a usable one, the questionnaire says why (ompControlMissing).
    var ompProbe by remember(dialogTarget) { mutableStateOf<IngressProbe?>(null) }
    // Whether the first dialogs read has answered (failed or not): until then the blocked row stays quiet.
    var dialogsRead by remember(dialogTarget) { mutableStateOf(false) }
    // How long it has been blocked with no card: the blocked row's warning waits on settled facts (blockedAnswer).
    var blockedWaitedMs by remember { mutableLongStateOf(0L) }
    val anyAsk = askDialogs.isNotEmpty() || dialogs.isNotEmpty()
    LaunchedEffect(blockedNow, anyAsk) {
        blockedWaitedMs = 0
        if (!blockedNow || anyAsk) return@LaunchedEffect
        delay(ASK_GRACE_MS)
        blockedWaitedMs = ASK_GRACE_MS
        delay(ASK_SETTLE_CAP_MS - ASK_GRACE_MS)
        blockedWaitedMs = ASK_SETTLE_CAP_MS
    }
    LaunchedEffect(dialogTarget, linkLive) {
        val target = dialogTarget ?: return@LaunchedEffect
        if (!linkLive) return@LaunchedEffect
        val omp = target.agent.equals("omp", ignoreCase = true)
        val hub = connection.ingressHub(target.pane)
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // The live state names each child under the tool call that spawned it; only OMP's endpoint has one.
            // It is the pane's shared poll, not a read of this loop's own.
            if (omp || target.agent == "opencode") {
                if (omp) launch { hub.hold(target) { _, _ -> if (push && !busy) PUSH_FALLBACK_MS else BUSY_POLL_MS } }
                launch {
                    hub.reading.collect { r ->
                        val probe = r?.takeIf { it.target.instance == target.instance }?.probe ?: return@collect
                        if (omp) ompProbe = probe
                        val live = (probe as? IngressProbe.Live)?.state
                        if (omp) liveSubagents = live?.subagents.orEmpty()
                        liveJobs = live?.jobs.orEmpty()
                    }
                }
            }
            while (true) {
                val result = connection.ingressDialogs(target)
                dialogsRead = true
                result.onSuccess { snapshot ->
                    try {
                        val array = snapshot.dialogs
                        val listed = visibleDialogs((0 until array.length()).map { ChatDialog.parse(array.getJSONObject(it)) })
                        stopClosed.keys.retainAll(listed.mapTo(HashSet()) { it.id })
                        dialogs = listed.filterNot { it.id in settledDialogs || it.id in stopClosed }
                        dialogsMore = snapshot.more
                        dialogProblem = null
                    } catch (error: IllegalArgumentException) {
                        dialogs = emptyList()
                        dialogProblem = HostError.Unreadable
                    } catch (error: org.json.JSONException) {
                        dialogs = emptyList()
                        dialogProblem = HostError.Unreadable
                    }
                }.onFailure { error ->
                    // Keep the user's answers while a read fails; actions remain disabled below.
                    dialogProblem = error.hostError
                }
                // A push or a taken Stop also reads the live state at once.
                withTimeoutOrNull(if (push && !busy) PUSH_FALLBACK_MS else BUSY_POLL_MS) { dialogWake.receive() }?.let { if (omp) hub.refreshNow() }
            }
        }
    }
    // An OMP seen before it published its endpoint reads as unsupported, and the controls stop asking. Once the
    // endpoint answers they are read once more; keyed to that alone, so a real "unsupported" is not asked in a loop.
    val endpointLive = ompProbe is IngressProbe.Live
    LaunchedEffect(control, dialogTarget, endpointLive) {
        if (!endpointLive) return@LaunchedEffect
        // The asks keep their own "unsupported", which can outlive a model read that worked.
        control.recheckAsks()
        if (control.supported.first { it != null } == false) {
            control.reset()
            control.refresh(commands = true)
        }
    }
    fun settle(dialog: ChatDialog, outcome: DialogSettled) {
        settledDialogs[dialog.id] = dialog to outcome
        dialogs = dialogs.filterNot { it.id == dialog.id }
        uncertainDialogs.remove(dialog.id)
        dialogErrors.remove(dialog.id)
    }
    fun submitDialog(dialog: ChatDialog, answer: org.json.JSONObject, summary: String) {
        val target = dialogTarget ?: return
        if (!linkLive || dialogProblem != null || submittingDialog != null || uncertainDialogs[dialog.id] == true || !dialog.submittable || dialogs.none { it.id == dialog.id }) return
        submittingDialog = dialog.id
        dialogErrors.remove(dialog.id)
        scope.launch {
            try {
                val result = connection.ingressSubmitDialog(target, dialog.id, answer)
                if (currentDialogTarget != target) return@launch
                val code = result.getOrNull()
                dialogCue(code)?.let(haptics::play)
                when {
                    // An approval reads "Approved"/"Denied" only now, once the host confirmed it took the answer.
                    code == "submitted" && approvalPrompt(dialog) != null -> {
                        settle(dialog, approvalSettled(approvalPrompt(dialog)!!, answer))
                        // The transcript's own tool row takes over: the confirmation lingers a moment, then leaves.
                        launch {
                            delay(APPROVAL_SETTLED_MS)
                            // A read that still lists it never brings it back.
                            stopClosed[dialog.id] = Unit
                            settledDialogs.remove(dialog.id)
                        }
                    }
                    // A question the host can decline shows how it ended; OMP's own forms settle in the transcript.
                    dialog.cancellable && code == "submitted" -> settle(dialog, DialogSettled.Answered(summary))
                    dialog.cancellable && code == FORM_NOT_OPEN -> settle(dialog, DialogSettled.NoLongerAsked)
                    dialog.cancellable && code == DIALOG_ANSWERED_ELSEWHERE -> settle(dialog, DialogSettled.AnsweredElsewhere)
                    code == "submitted" -> {
                        dialogs = dialogs.filterNot { it.id == dialog.id }
                        uncertainDialogs.remove(dialog.id)
                    }
                    else -> {
                        if (code == null) uncertainDialogs[dialog.id] = true
                        dialogErrors[dialog.id] = if (code == DIALOG_ANSWERED_ELSEWHERE) FORM_NOT_OPEN else code ?: FORM_UNCONFIRMED
                    }
                }
                if (code == "submitted") wake.trySend(Unit)
            } finally {
                submittingDialog = null
            }
        }
    }
    fun cancelDialog(dialog: ChatDialog) {
        val target = dialogTarget ?: return
        if (!linkLive || dialogProblem != null || submittingDialog != null || uncertainDialogs[dialog.id] == true || !dialog.cancellable || dialogs.none { it.id == dialog.id }) return
        submittingDialog = dialog.id
        dialogErrors.remove(dialog.id)
        scope.launch {
            try {
                val result = connection.ingressCancelDialog(target, dialog.id)
                if (currentDialogTarget != target) return@launch
                val code = result.getOrNull()
                dialogCue(code)?.let(haptics::play)
                when (code) {
                    "cancelled" -> settle(dialog, DialogSettled.Declined).also { wake.trySend(Unit) }
                    FORM_NOT_OPEN -> settle(dialog, DialogSettled.NoLongerAsked)
                    DIALOG_ANSWERED_ELSEWHERE -> settle(dialog, DialogSettled.AnsweredElsewhere)
                    else -> {
                        // The decline may have reached the host: never retried as if it had not.
                        uncertainDialogs[dialog.id] = true
                        dialogErrors[dialog.id] = "unconfirmed"
                    }
                }
            } finally {
                submittingDialog = null
            }
        }
    }
    val asking = if (status == AgentStatus.Blocked) pendingTool(items) else null
    // The call the agent is blocked on stands alone, so the waiting row below reads it in place.
    val lines = remember(items, asking) { chatLines(items, asking) }
    // Runs a reply ended, drawn as the "Worked" fold, each with that reply.
    val runs = remember(lines) { lines.completedRuns() }
    val replies = remember(lines) { turnReplies(lines) }
    val metricLines = remember(lines, shown?.entries) { shown?.let { replyMetricLines(lines, it.entries) }.orEmpty() }
    val metricDetails = remember(lines, shown?.entries) { shown?.let { replyMetricLines(lines, it.entries, full = true) }.orEmpty() }
    // The newest finished reply carries the model and cost in its quiet line (no strip above the editor).
    val lastReply = remember(lines, replies) { lines.lastOrNull { it.key in replies }?.key }
    val runShown = working || trailing || holdFailure
    // A run the user or the agent stopped lands nothing: its partial reply is no "Done".
    val landReply = lastReply.takeUnless { runStopped(persistedItems, null) }
    val onScreen = io.github.erikfrish.herdline.ui.components.LocalShown.current
    LaunchedEffect(runShown, landReply) {
        val step = landStep(
            land, runShown, landReply, android.os.SystemClock.uptimeMillis(),
            touching = finger[0], onScreen = onScreen && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
        )
        // With the landing itself, so no frame between Working and Done shows neither.
        if (step.state.landedAt != null && step.state.landedAt != land.landedAt) doneAt = System.currentTimeMillis()
        land = step.state
        if (step.cue) haptics.tick()
    }
    LaunchedEffect(land.landedAt) {
        if (land.landedAt == null) return@LaunchedEffect
        delay(DONE_HOLD_MS)
        doneAt = null
    }
    val titled = remember(lines) { lines.titledKey }
    val unavailable = chatUnavailable(shown != null, problem != null, readHere, live = linkLive)
    val refused = refusal.takeIf { unavailable }
    // Rows above the first line: Load older, then the new-session divider (R1).
    val header = (if (shown?.hasOlder == true) 1 else 0) + (if (shown?.newSession == true) 1 else 0)

    fun readingPosition() = list.layoutInfo.readingPosition(lines, header)

    // [keepPlace]: older rows going in above hold the reader's place; a load made for a reader at the end does not.
    fun loadOlder(keepPlace: Boolean = true) {
        val known = history ?: return
        if (!linkLive || loadingOlder || !known.hasOlder) return
        loadingOlder = true
        if (keepPlace) anchor = readingPosition()
        scope.launch {
            connection.transcript(transcriptRequest(pane, known.identity, TranscriptRead.Before(known.start)))
                .onSuccess { page -> history = history?.merge(page, appended = false) ?: ChatHistory.of(page) }
                .onFailure {
                    anchor = null
                    if (it is TranscriptDetached) kept.read.detached = it.detachment else problem = it.hostError
                }
            loadingOlder = false
        }
    }

    val olderVisible by remember(list) {
        derivedStateOf { list.layoutInfo.visibleItemsInfo.any { it.key == "older" } }
    }
    LaunchedEffect(olderVisible, shown?.start, shown?.hasOlder, linkLive, loadingOlder, problem) {
        if (olderVisible && shown?.hasOlder == true && linkLive && !loadingOlder && problem == null) {
            delay(2_000L)
            loadOlder()
        }
    }

    // Follows new messages while the reader is at the bottom. Only the reader's own drag, and the fling
    // after it, decides: settled within FollowBand of the end it follows, else not until they return.
    // Layout is not intent: a rotation, a recreated screen, the keyboard or the composer re-pin instead
    // (followStep). Saved, so a reader who scrolled up stays there across a recreation (J2b).
    var follow by rememberSaveable { mutableStateOf(true) }
    // The newest item the reader has seen at the bottom; anything after it is "new" for the Latest pill.
    var seen by kept::seen
    var origin by remember(kept) { mutableStateOf<Pair<String, Int>?>(null) }
    fun beginJump() {
        if (origin == null) origin = readingPosition()
        follow = false
    }
    val band = with(LocalDensity.current) { FollowBand.roundToPx() }
    // A run held open because it was seen live folds when the next user turn arrives, only while
    // the reader follows the end (releasedRuns): nothing above a reader who scrolled up changes.
    val newestUserItem = remember(items) { items.lastOrNull { it is ChatItem.User } as ChatItem.User? }
    val userItems = remember(items) { items.filterIsInstance<ChatItem.User>() }
    val newestUser = newestUserItem?.key
    var seenUser by remember { mutableStateOf(newestUser) }
    LaunchedEffect(newestUser) {
        val held = expanded.keys.filter { it.startsWith("held:") }.mapTo(HashSet()) { it.removePrefix("held:") }
        releasedRuns(lines, held, follow, seenUser, newestUser).forEach { expanded.remove("held:$it") }
        seenUser = newestUser
    }
    val outbox = kept.outbox
    val motion = motionAllowed()
    // Quote and Edit hand their text to the composer under this Chat; none where it has none.
    val prefill: ((String) -> Unit)? = if (footerByEditor) ({ text -> kept.prefill = ChatPrefill(text) }) else null
    val activeControl = if (controlTarget != null) control else if (serverTarget != null) serverControl else null
    val rewindSupported by (activeControl?.rewindSupported ?: remember { kotlinx.coroutines.flow.MutableStateFlow(false) }).collectAsState()
    var rewindTarget by remember(pane, history?.identity) { mutableStateOf<ChatItem.User?>(null) }
    var rewinding by remember(pane, history?.identity) { mutableStateOf(false) }
    var rewindError by remember(pane, history?.identity) { mutableStateOf<String?>(null) }
    // Each Chat send shows at once, pale, until the history has it; only a read history can settle it.
    LaunchedEffect(newestUser, outbox.size, shown != null) {
        if (shown != null) settleOutbox(outbox, newestUser, System.currentTimeMillis(), newestUserItem?.text, newestUserItem?.timestamp, userItems)
    }
    // The sends the history shows now leave the list in that very frame, never drawn twice, and the newest's row in
    // the history takes its place without fading in: the bubble only firms up.
    val earlier = if (shown != null) landedEarlier(outbox, userItems) else emptyList()
    val unlanded = if (earlier.isEmpty()) outbox else outbox.filter { out -> earlier.none { it === out } }
    val landing = if (shown != null) landedSend(unlanded, newestUser, newestUserItem?.text, newestUserItem?.timestamp) else null
    if (landing != null) newestUser?.let { kept.handedOff.putIfAbsent(it, android.os.SystemClock.uptimeMillis()) }
    val drawnOutbox = if (landing == null) unlanded else unlanded.filter { it !== landing }
    // The user's own send brings the end into view, as any chat does.
    var outboxSeen by remember(pane) { mutableStateOf(outbox.size) }
    // A bubble that leaves (Edit or Dismiss on a failed send) shortens the list at its end: the history above must not
    // glide down into the space it left while the editor grows, so for that frame nothing animates its place,
    // and a following list is held on its very end (below).
    val outboxCount = remember(pane) { intArrayOf(outbox.size) }
    val bubbleLeft = outbox.size < outboxCount[0]
    // The keyboard already moves the list frame by frame: a row gliding on its own would trail behind it and overshoot.
    val imeMoving = imeMoving()
    // A new send's place opens frame by frame (sentIn), and the rows above ride on it: a glide of their own would trail.
    val opening = drawnOutbox.lastOrNull()?.let { System.currentTimeMillis() - it.at < OUTGOING_RISE_MS } == true
    SideEffect { outboxCount[0] = outbox.size }
    LaunchedEffect(outbox.size) {
        val before = outboxSeen
        outboxSeen = outbox.size
        if (outbox.size < before && follow) {
            androidx.compose.runtime.withFrameNanos { }
            if (follow && !list.isScrollInProgress) list.scrollToEnd()
        }
        if (outbox.size > before) {
            val glideFromHistory = motion && !follow
            origin = null
            follow = true
            // The bubble is laid out on the next frame; then the end includes it.
            androidx.compose.runtime.withFrameNanos { }
            if (glideFromHistory) list.glideTo((list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
            // A bubble taller than the list still ends at its own end.
            list.scrollToEnd()
        }
    }

    // A reopened chat shows the latest question and its answer, not a window of tool calls ending in "Load
    // older": pages are read until they are in. Each start is tried once, so a failed or empty read never loops.
    val autoTried = remember(pane, shown?.identity) { HashSet<Long>() }
    val wantsOlder = remember(persistedItems, working, shown?.hasOlder) {
        needsOlderForLatestTurn(persistedItems, working, shown?.hasOlder == true)
    }
    LaunchedEffect(pane, shown?.identity, wantsOlder, shown?.start, loadingOlder, linkLive, fromCache) {
        if (fromCache) return@LaunchedEffect
        val known = history ?: return@LaunchedEffect
        if (!wantsOlder || loadingOlder || !linkLive || !autoTried.add(known.start)) return@LaunchedEffect
        loadOlder(keepPlace = !follow)
    }

    // To the very end, also when the last item is taller than the list. A scroll of the reader's
    // own outranks it and wins; then their scroll decides.
    suspend fun pinToEnd() {
        try {
            list.scrollToEnd()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
        }
    }

    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(list, band, keyboard) {
        var dragged = false
        var draggedScroll = false
        launch {
            list.interactionSource.interactions.collect {
                when (it) {
                    is DragInteraction.Start -> dragged = true
                    // A drag that ended without moving the list decides nothing.
                    is DragInteraction.Stop, is DragInteraction.Cancel -> if (!draggedScroll) dragged = false
                }
            }
        }
        // One collector, so a settled drag is decided before any re-pin could undo it. A drag that has
        // not started scrolling yet counts as scrolling: nothing pins under the reader's finger.
        var previousHeight = list.layoutInfo.viewportSize.height
        snapshotFlow { list.isScrollInProgress to list.layoutInfo }.collect { (scrolling, layout) ->
            val grew = layout.viewportSize.height > previousHeight
            previousHeight = layout.viewportSize.height
            if (scrolling && dragged) {
                // Only the reader's first scroll hides IME; follow/restore never clear focus or the draft.
                if (!draggedScroll) keyboard?.hide()
                draggedScroll = true
            }
            val settled = !scrolling && draggedScroll
            val step = followStep(follow, scrolling || dragged && !draggedScroll, settled, atBand = layout.atEnd(band), atEnd = layout.atEnd(0))
            if (settled) {
                dragged = false
                draggedScroll = false
            }
            follow = step.follow
            if (step.pin) {
                // Snap to the new end on IME dismissal. For small overflows during opening,
                // move just the visible tail instead of repositioning the whole last item.
                val past = layout.pastEnd()
                if (!grew && past > 0 && layout.visibleItemsInfo.lastOrNull()?.index == layout.totalItemsCount - 1) {
                    list.scrollBy(past.toFloat())
                } else {
                    pinToEnd()
                }
            }
        }
    }
    val writing = working || trailing || (items.lastOrNull() as? ChatItem.Assistant)?.streaming == true
    val pendingReply = writing || status == AgentStatus.Blocked || holdFailure
    LaunchedEffect(items.lastOrNull()?.key, follow, pendingReply) {
        if (follow) {
            origin = null
            seen = items.lastOrNull()?.let { ReadBoundary(it.key, pendingReply) }
        }
    }
    LaunchedEffect(lines, status, tspCards.size, kept.liveLines.size, kept.liveLines.lastOrNull()?.text) {
        val kept = anchor
        if (kept != null) {
            // Older messages went in above: the one being read stays where it was on screen.
            val at = lines.indexOfItem(kept.first)
            if (at >= 0) {
                list.scrollToItem(at + header)
                list.scrollBy(-kept.second.toFloat())
            }
            anchor = null
        } else if (follow) {
            pinToEnd()
        }
    }
    val fresh = remember(items, seen, follow, pendingReply) {
        if (follow) 0 else unreadReplies(items, seen, pendingReply)
    }
    val pill = shown != null && !follow && fresh > 0
    // Scrolled up with nothing new: a bare arrow back to the newest message, as Tern offers.
    val away = shown != null && !follow && fresh == 0

    // Debuggable builds: Chat's slow frames in logcat (HerdlineJank), to measure a streaming reply on a device.
    ChatJankLog("chat")
    // The terminal stays laid out underneath so its pane keeps its size; touches stop here.
    Column(modifier.fillMaxSize().background(colors.bg).pointerInput(Unit) {}.testTag("chat")) {
        if (tspView.available) TspSheets(tspView, tsp, tspColors)
        val since = outage.since
        // R-F1c: the cause More opened, held outside the strip so a good read never
        // closes it or changes its words; keyed to the pane and agent, so a switch
        // never shows one pane's cause over another's.
        var moreCause by rememberSaveable(pane, identity?.agent) { mutableStateOf<String?>(null) }
        // R-F1b: fixed lines for both kinds, so the list never jumps; no close, since
        // cached history must stay marked; it leaves at once on a good read (no motion).
        if (shown != null && linkLive && outage.shown && since != null) {
            val lasting = refusal
            val cause = if (lasting != null) {
                LocalContext.current.refusalText(lasting, view?.agentIn(pane)?.displayName ?: identity?.agent.orEmpty())
            } else {
                stringResource(R.string.chat_not_refreshed)
            }
            StaleStrip(
                savedAt = outageTime(since),
                cause = cause,
                shortCause = stringResource(if (lasting != null) R.string.chat_strip_cannot_read else R.string.chat_strip_not_refreshed),
                lasting = lasting != null,
                dense = dense,
                onRetry = { wake.trySend(Unit) },
                onTerminal = onTerminal,
                onMore = { moreCause = cause },
            )
        }
        if (images != null && gallery.opened != null) {
            ChatGalleryViewer(gallery, persistedItems, images, colors, shown?.hasOlder == true, loadingOlder, shown?.start, ::loadOlder)
        }
        if (attachments) {
            val found = remember(persistedItems) { chatAttachments(persistedItems) }
            ChatAttachmentsSheet(
                found, images, colors, shown?.hasOlder == true, loadingOlder, ::loadOlder,
                onOpenImage = { onAttachmentsClose(); gallery.open(it) },
                onDismiss = onAttachmentsClose,
            )
        }
        moreCause?.let { words -> StaleCauseSheet(words, onDismiss = { moreCause = null }) }
        rewindTarget?.let { target ->
            val preview = target.text.trim().lineSequence().firstOrNull()?.take(120).orEmpty()
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { if (!rewinding) { rewindTarget = null; rewindError = null } },
                title = { Text(stringResource(R.string.chat_rewind_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.chat_rewind_body))
                        if (preview.isNotEmpty()) {
                            Text(
                                "“$preview”",
                                style = ChatType.meta.copy(color = colors.muted),
                                maxLines = 2,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                        }
                        rewindError?.let { err ->
                            Text(err, style = ChatType.meta.copy(color = colors.err), modifier = Modifier.testTag("chat:rewind_error"))
                        }
                    }
                },
                confirmButton = {
                    val failedBusy = stringResource(R.string.chat_rewind_failed_busy)
                    val failedGeneric = stringResource(R.string.chat_rewind_failed)
                    androidx.compose.material3.TextButton(
                        enabled = !rewinding,
                        modifier = Modifier.testTag("chat:rewind_confirm"),
                        onClick = {
                            val entryId = target.entryId ?: return@TextButton
                            val ctl = activeControl ?: return@TextButton
                            rewinding = true
                            rewindError = null
                            scope.launch {
                                val reason = ctl.rewind(entryId)
                                rewinding = false
                                if (reason == null) {
                                    rewindTarget = null
                                    if (footerByEditor && target.text.isNotBlank()) kept.prefill = ChatPrefill(target.text, askIfNonEmpty = true)
                                    kept.identify(connection::transcript, pane)
                                    wake.trySend(Unit)
                                    ctl.refresh()
                                } else {
                                    rewindError = if (reason == "agent_working") failedBusy else failedGeneric
                                }
                            }
                        },
                    ) { Text(stringResource(if (rewinding) R.string.chat_rewinding else R.string.chat_rewind_confirm)) }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(
                        enabled = !rewinding,
                        onClick = { rewindTarget = null; rewindError = null },
                    ) { Text(stringResource(android.R.string.cancel)) }
                },
            )
        }
        // The read-only binding ended: the page below is the last confirmed one, and a tap identifies anew.
        kept.read.detached?.takeIf { linkLive }?.let { detachment ->
            DetachedStrip(detachment, kept.read.identifying, dense) { identifyTap.trySend(Unit) }
        }
        if (searching) {
            var query by rememberSaveable(pane) { mutableStateOf("") }
            var at by remember { mutableIntStateOf(Int.MAX_VALUE) }
            val matches = remember(lines, query) { findChatMatches(lines, query) }
            val pos = at.coerceIn(0, (matches.size - 1).coerceAtLeast(0))

            // Keyed to the query and the chosen match, not the matches, so a reply streaming in never pulls the list.
            LaunchedEffect(query, pos) {
                matches.getOrNull(pos)?.let {
                    // A jump the reader asked for: new events must not pull the view back to the end.
                    beginJump()
                    revealMatch(lines[it], query, expanded)
                    if (motion) list.animateScrollToItem(header + it) else list.scrollToItem(header + it)
                }
            }
            ChatSearchBar(
                query = query,
                onQuery = { query = it; at = Int.MAX_VALUE },
                position = if (matches.isEmpty()) 0 else pos + 1,
                total = matches.size,
                onPrevious = { at = if (pos == 0) matches.lastIndex else pos - 1 },
                onNext = { at = if (pos == matches.lastIndex) 0 else pos + 1 },
                onClose = { query = ""; onSearchClose() },
            )
        }
        Box(Modifier.fillMaxWidth().weight(1f).then(historyModifier)) {
            // Loading, empty, unreadable and the history fade into one another instead of cutting.
            val phase = when {
                !linkLive && shown == null -> ChatPhase.Nothing
                // A send before the agent's first session file exists: its bubble shows at once, in an
                // otherwise empty list, until the history has it.
                shown == null && outbox.isNotEmpty() && (unavailable.not() || kept.read.pending) -> ChatPhase.List
                kept.liveLines.isNotEmpty() -> ChatPhase.List
                jobs.isNotEmpty() || liveJobs.isNotEmpty() -> ChatPhase.List
                linkLive && kept.read.pending -> ChatPhase.Empty
                unavailable -> ChatPhase.Unavailable
                shown == null -> ChatPhase.Loading
                // An empty session says so in the middle of the page; older history, if any, is still one tap away.
                // A new session in the pane keeps its divider above even while it is empty (R1).
                items.isEmpty() && outbox.isEmpty() && kept.liveLines.isEmpty() && !shown.hasOlder && !shown.newSession && status != AgentStatus.Working && status != AgentStatus.Blocked -> ChatPhase.Empty
                else -> ChatPhase.List
            }
            val shownNow by rememberUpdatedState(onShown)
            LaunchedEffect(phase) { if (phase != ChatPhase.Loading && phase != ChatPhase.Nothing) shownNow() }
            CompositionLocalProvider(LocalOpenSubagent provides openSubagent) {
            androidx.compose.animation.Crossfade(phase, animationSpec = tween(if (motion) 220 else 0), label = "chatPhase") { p ->
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            // Beside the column's own 16 dp gutters, a wide pane's spare width goes to both sides alike.
            val gutter = columnMax?.let { ((maxWidth - it) / 2).coerceAtLeast(0.dp) + 16.dp } ?: 16.dp
            when (p) {
                ChatPhase.Nothing -> Unit
                ChatPhase.Empty -> EmptyChat(colors, Modifier.align(Alignment.Center))
                ChatPhase.Unavailable -> Column(
                    Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val context = LocalContext.current
                    // Never the core's raw message: for a session with no file yet it reads as a missing integration.
                    val said = refused?.let { context.refusalText(it, view?.agentIn(pane)?.displayName ?: identity?.agent.orEmpty()) }
                    Text(said ?: stringResource(R.string.chat_read_failed), style = ChatType.body.copy(color = colors.muted), textAlign = TextAlign.Center, modifier = Modifier.testTag("chat:unavailable"))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (refused == null) {
                            GlassButton(stringResource(R.string.outage_retry), onClick = { wake.trySend(Unit) }, primary = true, accent = accent, modifier = Modifier.testTag("chat:retry"))
                        }
                        if (onTerminal != null) {
                            GlassButton(stringResource(R.string.chat_open_terminal), onClick = onTerminal, accent = accent)
                        }
                    }
                }
                ChatPhase.Loading -> ChatSkeleton(colors, motion, Modifier.align(Alignment.BottomCenter))
                ChatPhase.List -> run {
                    val focus = androidx.compose.ui.platform.LocalFocusManager.current
                    val focusInList = remember { booleanArrayOf(false) }
                    LazyColumn(
                    state = list,
                    // A selection lives while its message has focus. A tap nothing else took drops it, wherever in the
                    // list it lands; focus outside the list (the composer) stays, and the keyboard with it.
                    modifier = Modifier.keepsEnd(list) { follow }.fillMaxSize().testTag("chat:list").onFocusChanged { focusInList[0] = it.hasFocus }.pointerInput(focus) {
                        awaitEachGesture {
                            awaitFirstDown()
                            if (waitForUpOrCancellation() != null && focusInList[0]) focus.clearFocus()
                        }
                    }.pointerInput(Unit) {
                        // A finger on the list shows a reply's pending text at once (revealed), until it lifts.
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                finger[0] = event.changes.any { it.pressed }
                            }
                        }
                    },
                    verticalArrangement = Arrangement.Bottom,
                    // The Latest pill floats over the bottom padding, never over the last item.
                    contentPadding = PaddingValues(
                        start = gutter,
                        end = gutter,
                        top = if (dense) 0.dp else 8.dp,
                        bottom = when {
                            pill && dense -> CompactPillSize + DensePillGap * 2
                            pill -> 56.dp
                            dense -> 2.dp
                            // A question card open: 8 dp between it and the composer.
                            footerByEditor && (askDialogs.isNotEmpty() || dialogs.isNotEmpty()) -> 8.dp
                            footerByEditor && kept.liveLines.isNotEmpty() -> 12.dp
                            footerByEditor && footerWorking != null -> 14.dp
                            footerByEditor -> 8.dp
                            else -> 12.dp
                        },
                    ),
                ) {
                    // Older history loads only from the top of the list, never from a control over the newest messages.
                    if (shown?.hasOlder == true) {
                        item(key = "older") { Box(if (motion) Modifier.animateItem(placementSpec = if (imeMoving) null else glide(), fadeInSpec = null, fadeOutSpec = null) else Modifier) { LoadOlder(loadingOlder, colors) { loadOlder() } } }
                    }
                    // The pane's agent moved to another session: only that session is below (R1, C-2).
                    if (shown?.newSession == true) {
                        item(key = "new_session") { Box(if (motion) Modifier.animateItem(placementSpec = if (imeMoving) null else glide(), fadeInSpec = null, fadeOutSpec = null) else Modifier) { NewSessionDivider(colors) } }
                    }
                    items(lines, key = { it.key }) { line ->
                        CompositionLocalProvider(LocalChatImages provides images, LocalChatGallery provides gallery, LocalLiveText provides kept.liveText, LocalRevealSnap provides revealSnap, LocalActivityChildren provides activityChildren) {
                            // A new line fades in and the rest glide up to make room; nothing moves with motion off. The
                            // user's own message that replaced its pale bubble is already there: it does not fade in again.
                            Column((if (motion) Modifier.animateItem(fadeInSpec = if (returning || line.key in kept.handedOff) null else tween(220, easing = EmphasizedDecelerate), placementSpec = if (returning || bubbleLeft || imeMoving || opening) null else glide(), fadeOutSpec = null) else Modifier).padding(top = line.gap.dp()).shedStatus(kept.handedOff[line.key])) {
                                when (line) {
                                    is ChatLine.Single -> {
                                        if (line.labelled) AgentLabel(colors, tabTitle.takeIf { line.key == titled }, identity?.agent ?: view?.agentIn(pane)?.agent.orEmpty())
                                        val user = line.item as? ChatItem.User
                                        val onRewind: (() -> Unit)? = when {
                                            user == null || !linkLive || turnRuns(status) -> null
                                            rewindSupported && !user.entryId.isNullOrBlank() -> ({ rewindError = null; rewindTarget = user })
                                            tspView.available -> ({ tsp.keys(TspEvents.ESCAPE + TspEvents.ESCAPE) })
                                            else -> null
                                        }
                                        val assistant = line.item is ChatItem.Assistant
                                        val quote = prefill.takeIf { sessionReady && assistant }
                                        ReplyQuoteScope(quote) {
                                            ChatRow(
                                                line.item, colors, expanded, dense,
                                                onPrefill = if (assistant) quote else prefill.takeIf { line.item.key == newestUser && status != AgentStatus.Working && status != AgentStatus.Blocked },
                                                agent = if (assistant) identity?.agent ?: view?.agentIn(pane)?.agent else null,
                                                model = if (assistant) ({
                                                    // Resolve the block's source entry only while its card is open.
                                                    val base = line.item.key.substringBeforeLast(':')
                                                    shown?.entries?.lastOrNull { (it.id ?: "@${it.offset}") == base }?.model
                                                }) else null,
                                                metrics = if (assistant) metricLines[line.key] else null,
                                                details = if (assistant) metricDetails[line.key] else null,
                                                onRewind = onRewind,
                                            )
                                        }
                                    }
                                    is ChatLine.ToolGroup -> {
                                        if (line.labelled) AgentLabel(colors, tabTitle.takeIf { line.key == titled }, identity?.agent ?: view?.agentIn(pane)?.agent.orEmpty())
                                        ToolGroupRow(line, colors, expanded, runs[line.key], dense)
                                    }
                                }
                                // A finished turn ends on Copy, its reply as written; the turn still being written or waiting on an answer has none yet,
                                // and the short window over the keyboard ([dense]) keeps its rows for the reply itself.
                                // It comes as the working line over the composer goes, so the two trade places and the reply does not bounce.
                                // Once there it stays: the next turn starts before its message is read, and the reply above is still a finished one.
                                val copyReady = line.key != lines.last().key || kept.copyShown[line.key] == true ||
                                    // The reply can come before the status says Working: one still being written is not finished either.
                                    (status != AgentStatus.Working && status != AgentStatus.Blocked && footerWorking == null && !land.landing(landReply) &&
                                        (line as? ChatLine.Single)?.item.let { (it as? ChatItem.Assistant)?.streaming != true })
                                if (!copyReady && line.key in replies) kept.copyShown[line.key] = false
                                replies[line.key]?.takeIf { !dense && copyReady }?.let { reply ->
                                    // The reply landing now eases its row in, so the end the list follows moves frame by frame, never 48 dp at once.
                                    val fresh = motion && line.key == lastReply && (land.landing(line.key) || kept.copyShown[line.key] == false)
                                    SideEffect { kept.copyShown[line.key] = true }
                                    val entering = remember { androidx.compose.animation.core.MutableTransitionState(!fresh).apply { targetState = true } }
                                    androidx.compose.animation.AnimatedVisibility(
                                        entering,
                                        enter = androidx.compose.animation.expandVertically(glide(), expandFrom = Alignment.Top) + androidx.compose.animation.fadeIn(tween(200, easing = EmphasizedDecelerate)),
                                    ) {
                                        // Under an editor the status line carries model and cost; read-only Chat has none, so the reply does.
                                        CopyReply(reply, colors, footer.takeIf { line.key == lastReply && !footerByEditor }, onQuote = prefill, metrics = metricLines[line.key], details = metricDetails[line.key])
                                    }
                                }
                            }
                        }
                    }
                    items(drawnOutbox, key = { "out:" + it.id }) { out ->
                        val shift = if (motion) Modifier.animateItem(fadeInSpec = tween(120, easing = EmphasizedDecelerate), placementSpec = if (bubbleLeft || imeMoving || opening) null else glide(), fadeOutSpec = null) else Modifier
                        // A new send slides out of the composer and pushes the history up with it (S5); one already in the list when Chat opens stays put.
                        val rise = Modifier.sentIn(fresh = System.currentTimeMillis() - out.at < OUTGOING_RISE_MS)
                        OutgoingBubble(out, colors, dense, shift.then(rise).padding(top = ChatSpace.turn))
                    }
                    items(kept.liveLines, key = { "live:${it.epoch}:${it.role}:${it.turn}" }) { speech ->
                        SpokenTurn(speech, Modifier.padding(top = 6.dp))
                    }
                    // A Stop on its way takes the waiting card with it: drawn again only if the Stop did nothing.
                    (if (!stopping && tspCards.isEmpty() && askDialogs.isEmpty()) dialogs else emptyList()).forEach { dialog ->
                        item(key = "dialog:" + dialog.id) {
                            RisingGap {
                                ChatFormCard(
                                    dialog, colors,
                                    submitting = submittingDialog == dialog.id || uncertainDialogs[dialog.id] == true,
                                    submitError = dialogErrors[dialog.id],
                                    onSubmit = { answer, summary -> submitDialog(dialog, answer, summary) },
                                    onCancel = if (dialog.cancellable) ({ cancelDialog(dialog) }) else null,
                                    blocked = if (!linkLive) stringResource(R.string.form_blocked_offline) else dialogProblem?.let { stringResource(hostErrorRes(it)) },
                                    onTerminal = onTerminal,
                                )
                            }
                        }
                    }
                    if (dialogsMore) {
                        item(key = "dialogs:more") { LiveGap { DialogsMoreRow(colors) } }
                    }
                    settledDialogs.values.forEach { (dialog, outcome) ->
                        item(key = "dialog:" + dialog.id) {
                            RisingGap { ChatFormCard(dialog, colors, submitting = false, submitError = null, onSubmit = { _, _ -> }, settled = outcome) }
                        }
                    }
                    // omp-native's own live cards (an ask), answered through the host's own protocol.
                    if (!stopping) tspCards.forEach { card ->
                        item(key = "tsp:" + card.id) { RisingGap { TspCardView(card, tspColors, tsp, tspView.focus) } }
                    }
                    if (!stopping) askDialogs.forEach { ask ->
                        item(key = "ask:" + ask.id) { RisingGap { OmpAskCard(ask, control, tspColors) } }
                    }
                    val children = serverChildren?.takeIf { it.first == identity }?.second
                    if (children != null && children.sessions.isNotEmpty()) {
                        item(key = "children") { LiveGap { ChildrenRow(children, colors) } }
                    }
                    val failure = (items.lastOrNull() as? ChatItem.Tool)?.takeIf { it.failed }
                    val noControl = ompControlMissing(identity?.agent, ompProbe)
                    val blockedRow = blockedAnswer(
                        // A Stop on its way answers the wait: no row asks for an answer meanwhile.
                        blocked = status == AgentStatus.Blocked && !stopping,
                        shown = dialogs.isNotEmpty() || tspCards.isNotEmpty() || askDialogs.isNotEmpty(),
                        readOnlyProbe = readOnlyProbe,
                        dialogsPending = dialogTarget != null && !dialogsRead,
                        controlBound = controlTarget != null && !tspView.available,
                        controlSupported = controlSupported,
                        asksSupported = asksSupported,
                        noControl = noControl,
                        waitedMs = blockedWaitedMs,
                    )
                    when {
                        blockedRow == BlockedAnswer.Pending -> Unit
                        blockedRow == BlockedAnswer.NeedsTerminal -> item(key = "blocked") {
                            // An OMP with no control endpoint: why Chat can't answer, never the raw read failure.
                            val answerReason = when {
                                // Read through the probe: shown to read only, chosen in the terminal.
                                readOnlyProbe -> stringResource(R.string.chat_blocked_question)
                                noControl -> stringResource(R.string.omp_no_control)
                                else -> controlReason(identity?.agent, HarnessKey.Questions, R.string.control_answer_unavailable)
                            }
                            // An OMP without the dialog hooks: the row already says to answer in the terminal, and the
                            // code's own words are about Send, which works there.
                            val noDialogHooks = (dialogProblem as? HostError.Refused)?.code == io.github.erikfrish.herdline.core.REASON_UNSUPPORTED
                            LiveGap { NeedsInputRow(asking, colors, onTerminal, dialogProblem.takeUnless { noControl || readOnlyProbe || noDialogHooks }?.let { stringResource(hostErrorRes(it)) }, answerReason) }
                        }
                        // B4: while the link is down Chat says so in this one calm line, until it is back.
                        reconnecting != null && !footerByEditor -> item(key = "reconnecting") {
                            LiveGap { ReconnectingStrip(reconnecting, kept.link.running, colors) }
                        }
                        working && !footerByEditor -> item(key = "working") {
                            Box((if (motion) Modifier.animateItem(fadeInSpec = tween(200, easing = EmphasizedDecelerate), placementSpec = if (imeMoving) null else glide(), fadeOutSpec = tween(150)) else Modifier).padding(top = ChatSpace.tool)) {
                                WorkingRow(
                                    runActivity, colors,
                                    onStop = if (stopTarget != null && linkLive) ({ stop() }) else null,
                                    stopping = stopping, stopProblem = stopProblem, waiting = status == AgentStatus.Blocked,
                                    // Text only, where Stop is not offered: why (§3.5).
                                    stopReason = when {
                                        stopTarget != null && linkLive -> null
                                        // The boot is not read yet: whether Stop is offered is not settled, so no reason either.
                                        view?.boot == null -> null
                                        !linkLive -> identity?.agent?.let {
                                            stringResource(R.string.control_cant_check, it, stringResource(R.string.harness_cant_check_offline))
                                        }
                                        else -> controlReason(identity?.agent, HarnessKey.Stop, R.string.control_stop_unavailable)
                                    },
                                )
                            }
                        }
                        // Herdr has no agent error state; a turn that ended on a failed tool is the error chat can see.
                        failure != null -> item(key = "error") { LiveGap { ErrorRow(failure, colors, onTerminal) } }
                        else -> Unit
                    }
                    // The last items of the transcript, as omp ends on them: they scroll away with the chat, never float over it.
                    val hasJobs = jobs.isNotEmpty() || liveJobs.isNotEmpty()
                    if (!dense && hasActivity(shown?.todos, aliveKids, hasJobs)) {
                        item(key = "activity") { LiveGap {
                            ChatActivity(
                                shown?.todos,
                                aliveKids,
                                colors,
                                extra = when {
                                    jobs.isNotEmpty() -> ({ JobTiles(jobs, tspColors) })
                                    liveJobs.isNotEmpty() -> ({ IngressJobsLine(liveJobs, colors) })
                                    else -> null
                                },
                            )
                        } }
                    }
                } }
            }
            }
            }
            }
            if (phase == ChatPhase.List && !dense && lines.size >= 8) {
                ReadingMap(lines, list, colors, Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(36.dp), header) { index ->
                    beginJump()
                    scope.launch { list.scrollToItem(header + index) }
                }
            }
            if (phase == ChatPhase.List && !dense && list.canScrollForward) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(18.dp)
                        .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, colors.bg.copy(alpha = 0.85f)))),
                )
            }
            if (tspView.available) TspNotices(tspView, Modifier.align(Alignment.BottomCenter))
            // The saved page, still standing once the live read is late: a quiet mark over the list, never a
            // row in it, so the page does not move when it goes.
            androidx.compose.animation.AnimatedVisibility(
                kept.cachedLate && shown != null,
                Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 12.dp),
                enter = androidx.compose.animation.fadeIn(tween(if (motion) 200 else 0)),
                exit = androidx.compose.animation.fadeOut(tween(if (motion) 150 else 0)),
                label = "cachedMark",
            ) {
                Text(
                    stringResource(R.string.chat_footer_cached),
                    style = ChatType.meta.copy(color = colors.muted),
                    maxLines = 1,
                    modifier = Modifier.clip(androidx.compose.foundation.shape.CircleShape).background(colors.surf)
                        .padding(horizontal = 10.dp, vertical = 2.dp).testTag("chat:cached"),
                )
            }
            val back = origin
            val returnIndex = remember(lines, back) { back?.let { lines.indexOfItem(it.first) } ?: -1 }
            val canReturn = !follow && back != null && returnIndex >= 0
            if (canReturn && back != null) {
                androidx.compose.material3.FilledTonalButton(
                    colors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(
                        containerColor = colors.surf, contentColor = colors.text,
                    ),
                    onClick = {
                        origin = null
                        if (searching) onSearchClose()
                        scope.launch { list.scrollToItem(header + returnIndex, -back.second) }
                    },
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 12.dp).testTag("chat:return"),
                ) { Text(stringResource(R.string.chat_return_reading)) }
            }
            // The arrow or the pill as last shown, so it leaves where and as it stood.
            val floating = pill || away
            var lastAway by remember { mutableStateOf(away) }
            var lastFresh by remember { mutableStateOf(fresh) }
            if (floating) {
                lastAway = away
                lastFresh = fresh
            }
            // Dense: the reader is mid-list, so no padding keeps the lines read clear of a centred pill.
            // It moves to the end gutter instead, where it covers at most a long line's trailing end.
            val place = when {
                lastAway -> Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 12.dp)
                dense || canReturn -> Modifier.align(Alignment.BottomEnd).padding(end = DensePillEnd, bottom = DensePillGap)
                else -> Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)
            }
            val jump = {
                follow = true
                scope.launch {
                    val last = (list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                    if (motion) list.glideTo(last) else list.scrollToItem(last)
                }
                Unit
            }
            // D3: pops in on Jelly, leaves quickly; the bare arrow grows into the counted pill rather than swapping.
            androidx.compose.animation.AnimatedVisibility(
                floating,
                place,
                enter = if (motion) androidx.compose.animation.scaleIn(jelly(), 0.8f) + androidx.compose.animation.fadeIn(tween(120)) else androidx.compose.animation.EnterTransition.None,
                exit = if (motion) androidx.compose.animation.scaleOut(exit(), 0.9f) + androidx.compose.animation.fadeOut(tween(100)) else androidx.compose.animation.ExitTransition.None,
                label = "latestPill",
            ) {
                androidx.compose.animation.AnimatedContent(
                    !lastAway,
                    contentAlignment = Alignment.Center,
                    transitionSpec = {
                        if (motion) {
                            (androidx.compose.animation.fadeIn(tween(120)) togetherWith androidx.compose.animation.fadeOut(tween(100)))
                                .using(androidx.compose.animation.SizeTransform(clip = false) { _, _ -> glide() })
                        } else androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
                    },
                    label = "latestMorph",
                ) { counted ->
                    if (counted) LatestPill(lastFresh, colors, Modifier, compact = dense || canReturn, onClick = jump) else JumpToLatest(colors, Modifier, writing, onClick = jump)

                }
            }
        }
    }
}

private const val CONTROL_REFRESH_MS = 20_000L

/** Where a new list starts: past any end, which the list clamps to its last item. */
private const val OPEN_AT_END = Int.MAX_VALUE / 2

/**
 * Where a jump to [last] first snaps to, from [first] with [visible] items on screen: two items short of the
 * end when it is more than two screens away (D4), so the glide that follows is a short one; null when it is near.
 */
internal fun farJumpStart(first: Int, visible: Int, last: Int): Int? =
    (last - 2).takeIf { last - first > 2 * visible.coerceAtLeast(1) && it > first }

/** Glides to [last]; a far end snaps near it first ([farJumpStart]) rather than scrolling every item between. */
private suspend fun LazyListState.glideTo(last: Int) {
    farJumpStart(firstVisibleItemIndex, layoutInfo.visibleItemsInfo.size, last)?.let { scrollToItem(it) }
    animateScrollToItem(last)
}

private const val ASK_POLL_MS = 2_000L

/** Agents running Herdline's own hook, whose endpoint carries models, thinking, context and dialogs. */
private val ENDPOINT_AGENTS = setOf("omp", "pi")

/** Agents whose own server answers models, effort and context (opencode_ctl.py, codex_ctl.py). */
private val SERVER_CONTROL_AGENTS = setOf("opencode", "kilo", "codex")

/** How long the Working row may stay after the turn ended while no newer history read has landed. */
private const val WORKING_TRAIL_MS = 1_500L

/** A send this young when first drawn rises from the composer; an older one is already in place. */
private const val OUTGOING_RISE_MS = 1_000L

/** The history's last key when the run shown began ([runStopped]); plain, read and written in composition. */
private class RunBase {
    var on = false
    var key: String? = null
}

/**
 * Whether the run shown has ended on the history's own line: a stop line other than [base] (the
 * history's last key when the run began) is last, while Herdr's status may still read Working.
 * A failed attempt is not an end here: OMP may retry it ([failureHeld] holds that one).
 */
internal fun runStopped(items: List<ChatItem>, base: String?): Boolean {
    val last = items.lastOrNull() as? ChatItem.Marker ?: return false
    return last.key != base && (last.kind == MarkerKind.Stopped || last.kind == MarkerKind.StoppedByYou)
}

/** How long a run that ended on a failed attempt must stay ended before its failure line shows. */
private const val FAILURE_SETTLE_MS = 3_000L

/**
 * Whether the history's last line, the failed attempt [tailFailure], waits unshown: while the turn
 * still runs ([running]: OMP may retry it), and until that very failure has [settled].
 */
internal fun failureHeld(tailFailure: String?, running: Boolean, settled: String?): Boolean =
    tailFailure != null && (running || settled != tailFailure)

/**
 * Whether the Working row stays although [status] no longer reads Working: the turn ended, and
 * the history in hand is still the very read [workedOver] the row last showed over, which does
 * not end on the turn's reply or stop line yet, and the short trail has not run out ([expired]).
 */
internal fun workingTrails(status: AgentStatus?, workedOver: List<ChatItem>?, items: List<ChatItem>, expired: Boolean): Boolean =
    (status == AgentStatus.Idle || status == AgentStatus.Done) && !expired && workedOver != null && workedOver === items &&
        items.lastOrNull().let { it !is ChatItem.Assistant && it !is ChatItem.Marker }

/**
 * Whether a turn runs at [status]: working, or waiting on the user's answer to an approval or a
 * question. Both keep the working row and its Stop, so a wait is never a dead end in Chat.
 */
internal fun turnRuns(status: AgentStatus?): Boolean = status == AgentStatus.Working || status == AgentStatus.Blocked

/** Whether the program's own endpoint says when its turn runs ([chatStatus]'s `running`): servers, and OMP's ingress. */
internal fun turnFromProgram(agent: String?, readOnlyProbe: Boolean): Boolean =
    agent == "opencode" || agent == "kilo" || agent == "codex" || agent == "omp" && !readOnlyProbe

/**
 * The run clock and the turn it belongs to, as [runStart] keeps it, except across OMP's retries:
 * a turn whose last attempt failed may read ended during the retry's back-off, and its clock
 * [kept] then waits for the retry instead of starting over. A new prompt is a new turn (its own
 * clock); a steer is not.
 */
internal fun runClock(kept: Long?, keptTurn: String?, status: AgentStatus, sawIdle: Boolean, items: List<ChatItem>, now: Long): Pair<Long?, String?> {
    val turn = items.lastOrNull { it is ChatItem.User && it.steer == null }?.key
    val sameTurn = kept != null && keptTurn == turn
    if (!turnRuns(status)) {
        val retrying = items.takeLastWhile { !(it is ChatItem.User && it.steer == null) }
            .any { it is ChatItem.Marker && it.kind == MarkerKind.Failed }
        return if (retrying && sameTurn) kept to keptTurn else null to null
    }
    return runStart(kept?.takeIf { sameTurn || keptTurn == null }, status, sawIdle, items, now) to turn
}

/** One spoken turn of a phone Live session: the user's on the right, OMP's on the left; italic until it settles. */
@Composable
private fun SpokenTurn(speech: LiveSpeech, modifier: Modifier = Modifier) {
    val scheme = androidx.compose.material3.MaterialTheme.colorScheme
    val mine = speech.role == "user"
    val ink = if (mine) scheme.onPrimaryContainer else scheme.onSurface
    Box(modifier.fillMaxWidth().testTag("chat:live_turn"), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        androidx.compose.material3.Surface(
            Modifier.fillMaxWidth(0.85f),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            color = if (mine) scheme.primaryContainer else scheme.surfaceContainerLow,
            contentColor = ink,
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    androidx.compose.material3.Icon(
                        if (mine) io.github.erikfrish.herdline.ui.session.MicGlyph else io.github.erikfrish.herdline.ui.session.VoiceWaveGlyph,
                        null,
                        Modifier.size(16.dp),
                        tint = if (mine) ink else scheme.tertiary,
                    )
                    Text(
                        stringResource(if (mine) R.string.live_speaker_you else R.string.live_speaker_omp),
                        style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                        color = ink,
                    )
                    if (!speech.final) Box(Modifier.size(6.dp).background(if (mine) ink else scheme.tertiary, androidx.compose.foundation.shape.CircleShape))
                }
                Spacer(Modifier.height(4.dp))
                Text(speech.text, style = ChatType.body.copy(fontStyle = if (speech.final) androidx.compose.ui.text.font.FontStyle.Normal else androidx.compose.ui.text.font.FontStyle.Italic), color = ink)
            }
        }
    }
}
