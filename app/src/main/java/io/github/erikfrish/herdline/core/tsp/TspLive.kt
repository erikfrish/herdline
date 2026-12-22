package io.github.erikfrish.herdline.core.tsp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** omp's editor text and caret as omp changed them (an accepted completion or a desktop edit). */
data class TspPulled(val text: String, val cursor: Int, val initial: Boolean = false)

/** omp's editor took entries of its queue back (its Stop puts waiting steers there): their queue texts, and the editor now. */
data class TspReturned(val entries: List<String>, val text: String, val cursor: Int)

/**
 * The live view of one omp-native pane: polls the native core's TSP link while
 * somebody [hold]s it (a Chat shown for the pane), keeps the latest [view],
 * and writes the client's events. [poll] blocks up to the wait and answers the
 * poll JSON (null: no link), [write] sends one client message, [drop] ends the link.
 */
class TspLive(
    val pane: String,
    private val poll: (pane: String, since: Long, waitMs: Long) -> String?,
    private val write: (pane: String, message: String) -> Boolean,
    private val drop: (pane: String) -> Unit,
) {
    private val _view = MutableStateFlow(TspView.Unavailable)

    /** The latest view; [TspView.available] false until the host answers, and again once nobody holds it. */
    val view: StateFlow<TspView> = _view

    private val _pulled = MutableSharedFlow<TspPulled>(extraBufferCapacity = 4)

    /** omp's own change of the editor text after [select] on a completion, for the field to take over. */
    val pulled: SharedFlow<TspPulled> = _pulled

    private val _returned = MutableSharedFlow<TspReturned>(extraBufferCapacity = 4)

    /** Queue entries omp put back into its own editor, never delivered, for the field to take back. */
    val returned: SharedFlow<TspReturned> = _returned

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val out = Channel<String>(Channel.UNLIMITED)
    private var holders = 0
    private var loop: Job? = null
    private var closing: Job? = null

    // What omp's editor holds as far as this client knows, and the edit that waits out its debounce.
    private var mirrored: String? = null
    private var remoteText: String = ""
    private var pending: Pair<String, Int>? = null
    private var debounce: Job? = null
    private var pullUntil = 0L
    private var localWriteAt = 0L
    // Recent phone-originated texts so a delayed SSH echo of an older keystroke never overwrites newer typing.
    private val recentWrites = ArrayDeque<String>()
    // The texts omp's queue showed in the last view taken.
    private var queuedSeen: List<String> = emptyList()

    /** Keeps the link open until the caller is cancelled; any number of callers share one. */
    suspend fun hold(): Nothing {
        synchronized(this) {
            holders++
            closing?.cancel()
            closing = null
            if (loop?.isActive != true) loop = scope.launch { run() }
        }
        try {
            awaitCancellation()
        } finally {
            synchronized(this) {
                holders--
                // A rotation or a quick return finds the link still there.
                if (holders == 0) closing = scope.launch {
                    delay(CLOSE_DELAY_MS)
                    synchronized(this@TspLive) { if (holders == 0) loop?.cancel() }
                }
            }
        }
    }

    /** Ends the link and everything this view still runs: the connection is closed. */
    fun close() = scope.cancel()

    private suspend fun run() {
        try {
            coroutineScope {
                launch { for (m in out) write(pane, m) }
                var since = 0L
                while (isActive) {
                    val raw = try {
                        // Its own coroutine: a cancelled run does not wait out a blocking poll.
                        scope.async { poll(pane, since, WAIT_MS) }.await()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                    val next = raw?.let { runCatching { TspView.parse(it) }.getOrNull() }
                    if (next == null || !next.available) {
                        _view.value = TspView.Unavailable
                        clearState()
                        since = 0
                        delay(IDLE_MS)
                        continue
                    }
                    if (next.rev != since || !_view.value.available) {
                        since = next.rev
                        take(next)
                        // Frames arrive per token; one look at the newest is enough.
                        delay(FRAME_MS)
                    }
                }
            }
        } finally {
            withContext(NonCancellable) {
                _view.value = TspView.Unavailable
                clearState()
                drop(pane)
            }
        }
    }

    @Synchronized
    private fun clearState() {
        mirrored = null
        remoteText = ""
        pending = null
        debounce?.cancel()
        localWriteAt = 0L
        recentWrites.clear()
        queuedSeen = emptyList()
    }

    @Synchronized
    private fun take(next: TspView) {
        _view.value = next
        val queuedNow = tspQueued(next.dock)
        val left = queuedSeen.filter { it !in queuedNow }
        queuedSeen = queuedNow
        val editor = tspComposer(next.dock).editor ?: return
        val text = editor.str("text").orEmpty()
        remoteText = text
        val cursor = editor.int("cursor") ?: text.length
        val known = mirrored
        val now = System.currentTimeMillis()
        // Entries that left the queue with their text landing in the editor went back, not to the turn.
        val back = left.filter { it.isNotBlank() && it.trim() in text && (known == null || it.trim() !in known) }
        when {
            known == null -> {
                mirrored = text
                if (text.isNotEmpty()) _pulled.tryEmit(TspPulled(text, cursor, initial = true))
            }
            text == known -> Unit
            back.isNotEmpty() -> {
                mirrored = text
                pending = null
                debounce?.cancel()
                _returned.tryEmit(TspReturned(back, text, cursor))
            }
            now < pullUntil -> {
                // omp changed the text itself (a completion took): the field follows.
                pullUntil = 0
                mirrored = text
                pending = null
                debounce?.cancel()
                _pulled.tryEmit(TspPulled(text, cursor))
            }
            pending == null && now >= localWriteAt + LOCAL_ECHO_MS && text !in recentWrites -> {
                // Desktop edited its composer directly: keep the phone's input field in sync.
                mirrored = text
                recentWrites.clear()
                _pulled.tryEmit(TspPulled(text, cursor))
            }
        }
    }

    /** Writes one client message; nothing while there is no link. */
    fun send(message: String) {
        if (_view.value.available) out.trySend(message)
    }

    private fun surface(): String? = _view.value.surface

    fun action(id: String, action: String) = send(TspEvents.action(id, action, surface()))

    fun action(id: String, act: String, value: String) = send(TspEvents.actionValue(id, act, value, surface()))

    /** A tap on a node's click action, as omp's own view reads it: `select`/`activate` pick the node, local ones do nothing, the rest go as actions. */
    fun click(n: TspNode, action: String) {
        when (action) {
            "select" -> send(TspEvents.select(n.id, n.id, surface()))
            "activate" -> send(TspEvents.activate(n.id, n.id, surface()))
            "toggle", "copy", "open" -> Unit
            else -> action(n.id, action)
        }
    }

    fun select(id: String, item: String) = send(TspEvents.select(id, item, surface()))

    fun activate(id: String, item: String) = send(TspEvents.activate(id, item, surface()))

    /** Keys to omp's terminal (Escape closes a sheet). */
    fun keys(data: String) = send(TspEvents.keys(data))

    /** A node's own edit (an ask's own answer), the whole text replaced. */
    fun edit(id: String, oldText: String, text: String, cursor: Int = text.length) =
        send(TspEvents.replace(id, oldText.length, text, cursor, surface()))

    /**
     * Mirrors the field's text into omp's editor, so omp's own completion
     * answers it. Debounced; a change omp has not seen yet is [flush]ed first.
     */
    @Synchronized
    fun mirror(text: String, cursor: Int) {
        if (!_view.value.available) return
        pending = text to cursor
        debounce?.cancel()
        debounce = scope.launch {
            delay(MIRROR_MS)
            flush()
        }
    }

    /** Sends the edit that waits out its debounce now. */
    @Synchronized
    fun flush() {
        val (text, cursor) = pending ?: return
        pending = null
        write(text, cursor)
    }

    /** Empties omp's editor at once: the field's text is being sent another way, or is gone. */
    @Synchronized
    fun clearEditor() {
        debounce?.cancel()
        pending = null
        write("", 0)
    }

    @Synchronized
    private fun write(text: String, cursor: Int) {
        val view = _view.value
        if (!view.available) return
        val editor = tspComposer(view.dock).editor ?: return
        val actual = if (mirrored != null) remoteText else editor.str("text").orEmpty()
        if (text == actual && text == mirrored) {
            return
        }
        mirrored = text
        remoteText = text
        localWriteAt = System.currentTimeMillis()
        recentWrites.addLast(text)
        while (recentWrites.size > RECENT_WRITES_MAX) recentWrites.removeFirst()
        out.trySend(TspEvents.replace(editor.id, actual.length, text, cursor, view.surface))
    }

    /** A tap on a completion item; slash commands activate immediately, `@file` mentions select into the editor. */
    @Synchronized
    fun accept(listId: String, item: String, activate: Boolean = false) {
        flush()
        pullUntil = System.currentTimeMillis() + PULL_MS
        if (activate) activate(listId, item) else select(listId, item)
    }

    /** A tap on omp's composer prediction ghost text: sends Tab and pulls the inserted text into the mobile field. */
    @Synchronized
    fun acceptGhost() {
        flush()
        pullUntil = System.currentTimeMillis() + PULL_MS
        keys("\t")
    }


    private companion object {
        const val WAIT_MS = 25_000L
        const val IDLE_MS = 4_000L
        const val FRAME_MS = 25L
        const val MIRROR_MS = 50L
        const val LOCAL_ECHO_MS = 500L
        const val RECENT_WRITES_MAX = 16
        const val PULL_MS = 3_000L
        const val CLOSE_DELAY_MS = 1_500L
    }
}
