/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline.core

import io.github.erikfrish.herdline.data.Backend
import io.github.erikfrish.herdline.data.Node
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.IOException

/**
 * One attached daemon. A reader thread drains the native event queue and
 * publishes the latest frame and shell view as state; the UI renders whatever
 * is current, so it never falls behind the daemon. Every call that waits on
 * the host is `suspend` and switches to [io] itself.
 */
class Connection internal constructor(
    val node: Node,
    internal val link: NativeLink,
    /** Where the calls that wait on the host run, so no caller has to pick a thread. */
    internal val io: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(node: Node) : this(node, NativeLink.Real)

    sealed interface State {
        data object Connecting : State
        /**
         * [backend] is the one the native core attached to; [capabilities]
         * say which actions it performs, and why not the others.
         */
        data class Connected(
            val serverVersion: String,
            val backend: Backend = Backend.Herdr,
            val capabilities: Capabilities = Capabilities.HERDR,
        ) : State
        /** [byUser]: the user disconnected ([close]), so this is no loss; [reason] is free native or server text. */
        data class Disconnected(val reason: String, val byUser: Boolean = false) : State {
            companion object {
                /** The [reason] when nothing named one: it says no more than the state itself. */
                const val UNNAMED = "Disconnected"

                /** herdr-core refuses the node's hc session name. */
                const val INVALID_SESSION = "invalid_session"

                /** herdr-core or Tern restarted behind the link: its terminal ids may name other terminals now. */
                const val CORE_RESTARTED = "core_restarted"

                /** Tern has no session daemon running on the host. */
                const val TERN_NOT_RUNNING = "tern_not_running"

                /** OpenCode has no server running on the host. */
                const val OPENCODE_NOT_RUNNING = "opencode_not_running"

                /** T3 Code has no server running on the host. */
                const val T3CODE_NOT_RUNNING = "t3code_not_running"

                /** Orca has no server running on the host. */
                const val ORCA_NOT_RUNNING = "orca_not_running"
            }
        }
        /** [host] is `address:port` of the hop whose key is not trusted, [hop] its place in the route. */
        data class UntrustedHostKey(val hop: Int, val host: String, val fingerprint: String, val changed: Boolean) : State
        /** Hop number [hop] of the route, [host] as `address:port`, refused its key or password. */
        data class AuthRejected(val hop: Int, val host: String) : State
        /** Hop number [hop], [host] as `address:port`, asks for a second factor (a verification code) the app cannot give. */
        data class SecondFactor(val hop: Int, val host: String) : State
        /**
         * Hop number [hop], [host] as `address:port`, asks the person [prompts] (a verification code) while
         * signing in: answer with [Connection.answerAuthPrompt].
         */
        data class AuthPrompt(
            val hop: Int,
            val host: String,
            val name: String,
            val instructions: String,
            val prompts: List<Prompt>,
        ) : State
        /** The route could not be built, such as a password left unanswered. */
        data class Failed(val reason: String) : State
        /** The host closed the bridge before any Herdr answered: none is installed, or none works. */
        data object HerdrMissing : State
        /** No herdr-core answered on the host. The user installs it there; the app never does. */
        data object CoreMissing : State
        /** The host has no `tern` command. The user installs it there; the app never does. */
        data object TernMissing : State
        /** The host has no `opencode` command. The user installs it there; the app never does. */
        data object OpenCodeMissing : State
        /** Herdr is being installed or updated on the host, at the user's request. */
        data object SettingUp : State
        /** Installing or updating Herdr failed; [output] is the end of what the host printed. */
        data class SetupFailed(val exitStatus: Int?, val output: String) : State
        /**
         * Herdr on the host and this app cannot work together; updating one
         * fixes it, not retrying. [daemonOutdated] says which: the host's
         * Herdr when true, else this app. [minVersion] is the oldest Herdr
         * this app accepts.
         */
        data class Incompatible(val daemonOutdated: Boolean, val serverVersion: String?, val minVersion: String) : State {
            companion object {
                fun parse(event: JSONObject) = Incompatible(
                    daemonOutdated = event.optString("outdated") != "app",
                    serverVersion = event.optString("server_version").takeUnless { event.isNull("server_version") || it.isBlank() },
                    minVersion = event.optString("min_version"),
                )
            }
        }
    }

    sealed interface Event {
        data class Notification(val title: String, val body: String?, val attention: Boolean, val pane: String?) : Event
        data class Clipboard(val text: String) : Event
        data class Problem(val message: String) : Event
        data object Bell : Event
        /** herdr-core restarted: phone-local focus and reading state name terminals that may be gone. */
        data object CoreRestarted : Event
    }

    /** A composer destination: exactly one pane of one Herdr boot on this node. */
    data class ComposerTarget(
        val nodeId: String,
        val session: String,
        val boot: String,
        val pane: String,
        val agent: String?,
        /** The agent instance the draft was written for; null for a terminal or an older draft. */
        val instance: TranscriptIdentity? = null,
    )

    sealed interface Delivery {
        /** Handed to the daemon link; [receipt] settles it as a [DeliveryUpdate]. */
        data class Queued(val receipt: String) : Delivery
        data class Refused(val reason: String) : Delivery

        /** The call was made and no proof that nothing left came back: the text may be in the pane. Nothing is resent; the user unlocks. */
        data class Uncertain(val reason: String) : Delivery
    }

    /** The first step of a steer. */
    sealed interface SteerStart {
        /** The paste is queued alone; [receipt] settles it as a [DeliveryUpdate]. No Enter yet. */
        data class Staged(val receipt: String) : SteerStart
        data class Refused(val reason: String) : SteerStart

        /** The call failed or the core cannot tell whether the paste left: nothing is known, nothing is resent. */
        data class Uncertain(val reason: String) : SteerStart
    }

    /** The Enter step of a staged steer. */
    sealed interface SteerEnter {
        /** One Enter is queued; [receipt] settles it as a [DeliveryUpdate]. The steer is over. */
        data class Queued(val receipt: String) : SteerEnter

        /** Nothing was sent and the steer stays staged: ask again on a later frame. */
        data class Waiting(val reason: String) : SteerEnter

        /** The steer ended without Enter; its paste stays in the pane's input box. */
        data class Refused(val reason: String) : SteerEnter

        /** The call failed or the core cannot tell whether Enter left: the user checks the pane. */
        data class Uncertain(val reason: String) : SteerEnter
    }

    sealed interface DeliveryUpdate {
        val receipt: String

        /** Herdr answered a request queued behind the input, so it read the input. */
        data class Confirmed(override val receipt: String) : DeliveryUpdate

        /** The link ended or refused before that answer: the input may or may not have arrived. */
        data class Uncertain(override val receipt: String) : DeliveryUpdate
    }

    /** Exactly the IDs `tab.create` answered with, for one fresh tab. */
    data class CreatedTab(val boot: String, val tab: String, val pane: String, val terminal: String) {
        val isEmpty: Boolean get() = boot.isEmpty() || tab.isEmpty() || pane.isEmpty() || terminal.isEmpty()

        fun toJson(): JSONObject = JSONObject().put("boot", boot).put("tab", tab).put("pane", pane).put("terminal", terminal)
    }

    private val _state = MutableStateFlow<State>(State.Connecting)
    val state: StateFlow<State> = _state
    private val _view = MutableStateFlow<ShellView?>(null)
    val view: StateFlow<ShellView?> = _view
    private val _frame = MutableStateFlow<RenderFrame?>(null)
    val frame: StateFlow<RenderFrame?> = _frame

    /** Whether an activity shows this app ([showFrames]); frames are parsed and published only then. */
    private var framesShown = true
    /** The newest frame that came while nothing showed: parsed once the app shows again. */
    private var heldFrame: ByteArray? = null
    /** Orders [frameIn] and [showFrames], so a held frame never lands over a newer one. */
    private val frames = Any()

    /**
     * Whether the app is on screen. Off screen the terminal's frames are taken from the core (so it never
     * queues them) but neither parsed nor published, so a busy pane costs no CPU and no recomposition in the
     * background; the newest one is published when the app shows again.
     */
    fun showFrames(shown: Boolean) {
        synchronized(frames) {
            framesShown = shown
            val held = heldFrame.takeIf { shown } ?: return
            heldFrame = null
            RenderFrame.parse(held)?.let { _frame.value = it }
        }
    }

    private fun frameIn(bytes: ByteArray) {
        synchronized(frames) {
            if (!framesShown) {
                heldFrame = bytes
                return
            }
            RenderFrame.parse(bytes)?.let { _frame.value = it }
        }
    }

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 32)
    val events: SharedFlow<Event> = _events
    private val _deliveries = MutableSharedFlow<DeliveryUpdate>(extraBufferCapacity = 16)
    val deliveries: SharedFlow<DeliveryUpdate> = _deliveries
    /** Hex dictation on this host: each call answers the core's JSON, or an unavailable error when not connected. */
    private suspend fun hex(call: (Long) -> String): String = withContext(io) {
        val session = live().takeIf { it != 0L } ?: return@withContext HEX_UNAVAILABLE
        try {
            call(session)
        } catch (e: IOException) {
            HEX_UNAVAILABLE
        }
    }
    suspend fun probeBackends(): String = withContext(io) {
        val session = live().takeIf { it != 0L } ?: return@withContext """{"backends":[]}"""
        try {
            link.probeBackends(session)
        } catch (_: IOException) {
            """{"backends":[]}"""
        }
    }
    suspend fun hexStatus(): String = hex { link.hexStatus(it) }
    suspend fun hexUseModel(model: String): String = hex { link.hexUseModel(it, model) }
    suspend fun hexInstallModel(model: String): String = hex { link.hexInstallModel(it, model) }
    suspend fun hexInstall(): String = hex { link.hexInstall(it) }
    suspend fun hexTranscribe(wav: ByteArray): String = hex { link.hexTranscribe(it, wav) }

    /** Put back the config [notice] reported changed, then have Herdr reload it. */
    suspend fun undoHerdrConfig(notice: HerdrConfigNotice.Changed): HerdrConfigUndo = withContext(io) {
        val session = live().takeIf { it != 0L } ?: return@withContext HerdrConfigUndo.Failed
        try {
            HerdrConfigUndo.parse(link.undoHerdrConfig(session, notice.before, notice.after))
        } catch (e: IOException) {
            HerdrConfigUndo.Failed
        }
    }
    // Deliveries awaiting their receipt's answer.
    internal val receipts = DeliveryReceipts(_deliveries) { _events.tryEmit(Event.Problem(it)) }
    private val composer = ComposerChannel(this)
    private val ingress = IngressClient(this)
    private val panes = PaneServices(this)

    // Replies one `awaitRequest` waits for.
    private val replies = PendingReplies()

    @Volatile
    private var id = 0L

    @Volatile
    private var closed = false

    /** Orders [start]'s publication of a session against [close]. */
    private val lifecycle = Any()

    /** The grid the view wants; re-sent once the daemon's boot is known. */
    @Volatile
    private var grid: IntArray? = null

    val isOpen: Boolean get() = !closed && _state.value.let { it is State.Connecting || it is State.Connected }

    /** Whether the user disconnected; a closed connection is not a lost one. */
    val isClosed: Boolean get() = closed

    /**
     * [configJson] is the route document; it holds secrets and is not kept.
     * A connection is single-use: once closed, starting it does nothing.
     */
    fun start(configJson: String) {
        if (closed) return
        // A saved backend this app does not know is never attached as another one.
        if (node.backend == null) {
            _state.value = State.Disconnected(ReasonCode.UNSUPPORTED_BACKEND)
            return
        }
        _state.value = State.Connecting
        val session = try {
            link.connect(configJson)
        } catch (e: IOException) {
            if (!closed) _state.value = State.Disconnected(e.message ?: "Could not connect")
            return
        }
        synchronized(lifecycle) {
            // Closed while connecting: nobody owns this session, so end it at once.
            if (closed) {
                link.disconnect(session)
                return
            }
            id = session
        }
        Thread({ pump(session) }, "herdline-events").apply { isDaemon = true }.start()
    }

    /** One line the host asks while signing in; [echo] false means the answer is typed hidden. */
    data class Prompt(val prompt: String, val echo: Boolean)

    /**
     * Answers the pending [State.AuthPrompt], one answer per prompt, or cancels it with null (the sign-in
     * then ends as [State.SecondFactor]). The answers are passed on and never kept.
     */
    fun answerAuthPrompt(answers: List<String>?) {
        val session = id
        if (closed || session == 0L || _state.value !is State.AuthPrompt) return
        val json = answers?.let { org.json.JSONArray(it).toString() }
        if (answers != null) _state.value = State.Connecting
        try {
            link.answerAuthPrompt(session, json)
        } catch (e: IOException) {
            // The pump reports the link's end.
        }
    }

    fun fail(reason: String) {
        if (!closed) _state.value = State.Failed(reason)
    }

    fun settingUp() {
        if (!closed) _state.value = State.SettingUp
    }

    fun setupFailed(outcome: HerdrSetup) {
        if (!closed) _state.value = State.SetupFailed(outcome.exitStatus, outcome.output)
    }

    private fun pump(session: Long) {
        while (!closed && id == session) {
            val json = try {
                link.nextEvent(session, 500)
            } catch (e: IOException) {
                // A native failure (a panic turned into IOException) ends this link, never the app.
                if (!closed && id == session) {
                    _state.value = State.Disconnected(e.message?.takeIf { it.isNotBlank() } ?: State.Disconnected.UNNAMED)
                    finish(session)
                }
                return
            } ?: continue
            // One unreadable event is that event's loss, never the link's.
            val done = try {
                handle(session, json)
            } catch (e: Exception) {
                _events.tryEmit(Event.Problem("Unreadable event: ${e.message}"))
                false
            }
            if (done) return
        }
    }

    /** Applies one native event; true when the link has ended and the pump must stop. */
    private fun handle(session: Long, json: String): Boolean {
        val event = JSONObject(json)
        when (event.optString("type")) {
            "frame" -> link.takeFrame(session)?.let(::frameIn)
            "snapshot" -> link.takeView(session)?.let {
                val first = _view.value == null
                _view.value = ShellView.parse(it)
                // A resize before the first snapshot had no boot to carry.
                if (first) grid?.let { g -> link.resize(session, g[0], g[1], g[2], g[3]) }
            }
            "connected" -> {
                val backend = if (event.isNull("backend")) Backend.Herdr else Backend.fromKey(event.optString("backend"))
                if (backend == null) {
                    _state.value = State.Disconnected(ReasonCode.UNSUPPORTED_BACKEND)
                    finish(session)
                    return true
                }
                _state.value = State.Connected(
                    event.optString("server_version"),
                    backend,
                    Capabilities.parse(event.optJSONObject("capabilities"), backend),
                )
            }
            "core_restarted" -> _events.tryEmit(Event.CoreRestarted)
            "notification" -> _events.tryEmit(
                Event.Notification(
                    event.optString("title"),
                    event.optString("body").takeUnless { event.isNull("body") },
                    event.optBoolean("attention"),
                    event.optString("pane").takeUnless { event.isNull("pane") },
                ),
            )
            "clipboard" -> _events.tryEmit(Event.Clipboard(event.optString("text")))
            "bell" -> _events.tryEmit(Event.Bell)
            "herdr_config" -> HerdrConfigNotice.parse(event)?.let { HerdrConfigPending.put(node.id, it) }
            "response" -> {
                val requestId = event.optString("request_id")
                val envelope = event.optJSONObject("response")
                // No readable answer is neither a refusal nor a success: its waiter learns the outcome is unknown.
                val replied = if (envelope != null) RequestReply.Answered(envelope) else RequestReply.Uncertain
                if (!answer(requestId, replied)) {
                    // Nobody awaits it: a refused or failed action must still be seen, never taken for done.
                    val refused = if (envelope != null) refusal(envelope) else BAD_REPLY
                    receipts.settle(requestId, confirmed = refused == null, reason = refused)
                }
            }
            "rejected" -> if (event.isNull("request_id")) {
                _events.tryEmit(Event.Problem(event.optString("reason")))
            } else {
                val requestId = event.optString("request_id")
                answer(requestId, RequestReply.Refused(event.optString("reason")))
                receipts.settle(requestId, confirmed = false, reason = event.optString("reason"))
            }
            "version_mismatch" -> _state.value = State.Incompatible.parse(event)
            "herdr_missing" -> {
                _state.value = State.HerdrMissing
                finish(session)
                return true
            }
            "core_missing" -> {
                _state.value = State.CoreMissing
                finish(session)
                return true
            }
            "tern_missing" -> {
                _state.value = State.TernMissing
                finish(session)
                return true
            }
            "opencode_missing" -> {
                _state.value = State.OpenCodeMissing
                finish(session)
                return true
            }
            "auth_rejected" -> {
                _state.value = State.AuthRejected(event.optInt("hop"), event.optString("host"))
                finish(session)
                return true
            }
            "second_factor" -> {
                _state.value = State.SecondFactor(event.optInt("hop"), event.optString("host"))
                finish(session)
                return true
            }
            "auth_prompt" -> {
                val asked = event.optJSONArray("prompts")
                _state.value = State.AuthPrompt(
                    event.optInt("hop"),
                    event.optString("host"),
                    event.optString("name"),
                    event.optString("instructions"),
                    List(asked?.length() ?: 0) { i ->
                        asked!!.getJSONObject(i).let { Prompt(it.optString("prompt"), it.optBoolean("echo")) }
                    },
                )
            }
            "host_key" -> {
                _state.value = State.UntrustedHostKey(
                    event.optInt("hop"),
                    event.optString("host"),
                    event.optString("fingerprint"),
                    event.optBoolean("changed"),
                )
                finish(session)
                return true
            }
            "disconnected", "closed" -> {
                val reason = event.optString("reason")
                if (reason == State.Disconnected.CORE_RESTARTED) _events.tryEmit(Event.CoreRestarted)
                if (_state.value !is State.Incompatible) {
                    // The daemon's own "closed" can follow a close(); it stays the user's disconnect.
                    _state.value = State.Disconnected(reason.ifBlank { State.Disconnected.UNNAMED }, byUser = closed)
                }
                finish(session)
                return true
            }
        }
        return false
    }

    private fun finish(session: Long) {
        link.disconnect(session)
        if (id == session) id = 0
        settleUncertain()
    }

    /** Every delivery still waiting for its receipt, and every awaited request, can no longer get an answer. */
    private fun settleUncertain() {
        receipts.settleUncertain()
        replies.failAll(RequestReply.Uncertain)
    }

    /** Hands the reply to its waiter when there is one; false when nobody awaits it. */
    private fun answer(requestId: String, reply: RequestReply?): Boolean =
        reply != null && replies.settle(requestId, reply)

    /**
     * Awaits the one answer to [method] as sent on this link, at most for
     * [timeoutMs]. Registers after the send and checks first for the reply
     * that raced ahead of it: one request, one answer, never resent, never
     * replayed. Cancellation removes the waiter and rethrows. A dying link
     * settles its waiters as refused instead of letting a timeout lie.
     */
    internal suspend fun awaitRequest(
        method: String,
        params: JSONObject,
        timeoutMs: Long,
    ): RequestReply {
        val session = live()
        if (session == 0L) return RequestReply.Refused("not_connected")
        off(method)?.let { return RequestReply.Refused(it) }
        val requestId = try {
            link.request(session, method, params.toString())
        } catch (e: IOException) {
            // The call threw at the write: nothing is known to have left.
            return RequestReply.Refused(e.message ?: "${method}_failed")
        }
        val waiter = CompletableDeferred<RequestReply>()
        val raced = replies.register(requestId, waiter)
        if (live() != session) waiter.complete(RequestReply.Uncertain)
        try {
            return raced ?: withTimeoutOrNull(timeoutMs) { waiter.await() } ?: RequestReply.Uncertain
        } finally {
            replies.remove(requestId)
        }
    }

    /** The ID input and requests go to, or 0 when not connected. */
    internal fun live(): Long = if (closed) 0 else id

    /** The live session when [target] names this node and its session, else null. */
    internal fun liveFor(target: ComposerTarget): Long? =
        live().takeIf { it != 0L && target.nodeId == node.id && target.session == node.session }

    /** The native session to stage attachments on, or 0 when there is none. */
    internal fun link(): Long = live()

    /**
     * Has a connected link prove itself alive within seconds: a link that
     * died silently (a network change, a tunnel that dropped it) ends as a
     * disconnect instead of looking connected until SSH gives up on it.
     */
    fun checkLiveness() {
        val session = live()
        if (session != 0L && _state.value is State.Connected) link.checkLiveness(session)
    }

    fun close() {
        val session = synchronized(lifecycle) {
            closed = true
            id.also { id = 0 }
        }
        runs.clear()
        if (session != 0L) link.disconnect(session)
        settleUncertain()
        panes.close()
        if (_state.value is State.Connecting || _state.value is State.Connected) {
            _state.value = State.Disconnected(State.Disconnected.UNNAMED, byUser = true)
        }
    }

    /**
     * Whether input may go to [pane] (null: the focused one) now. A herdr-core
     * pane takes it only while this phone holds interactive control, and with
     * no view or no such pane nothing is sent (fails closed); Herdr, as ever,
     * leaves that to the daemon. The native core refuses stale input as well.
     */
    private fun takesInput(pane: String?): Boolean {
        val open = node.backend == Backend.Herdr
        val view = _view.value ?: return open
        val id = pane ?: view.focusedPane ?: return open
        return view.panes.firstOrNull { it.id == id }?.takesInput ?: open
    }

    fun key(pane: String?, keyCode: Int, metaState: Int, unicode: Int, repeat: Boolean): Boolean =
        takesInput(pane) && live().let { it != 0L && link.key(it, pane, keyCode, metaState, unicode, repeat) }

    fun chord(pane: String?, codepoint: Int, metaState: Int) {
        if (!takesInput(pane)) return
        live().takeIf { it != 0L }?.let { link.chord(it, pane, codepoint, metaState) }
    }

    /** Typed [text] for [pane]; false when it was not sent (no input there, no link, or the core refused it). */
    fun text(pane: String?, text: String): Boolean {
        if (!takesInput(pane)) return false
        val session = live().takeIf { it != 0L } ?: return false
        return link.text(session, pane, text)
    }

    /** One bracketed paste of [text], no Enter; only while [pane] takes input. False when it was not sent. */
    fun paste(pane: String?, text: String): Boolean {
        if (!takesInput(pane)) return false
        val session = live().takeIf { it != 0L } ?: return false
        return link.paste(session, pane, text)
    }

    /** The visible core terminal, or null when leaving it or the foreground. */
    internal fun showCoreTerminal(pane: String?) =
        request("terminal.interact", JSONObject().put("pane", pane ?: JSONObject.NULL))

    fun touch(pane: String, kind: Int, column: Int, row: Int, lines: Int = 1) {
        live().takeIf { it != 0L }?.let { link.touch(it, pane, kind, column, row, lines) }
    }

    /** Whether a terminal view is on screen: a Tern link reads screens from the host only meanwhile. */
    fun setVisible(visible: Boolean) {
        live().takeIf { it != 0L }?.let { link.setVisible(it, visible) }
    }

    fun resize(cols: Int, rows: Int, cellWidth: Int, cellHeight: Int) {
        grid = intArrayOf(cols, rows, cellWidth, cellHeight)
        live().takeIf { it != 0L }?.let { link.resize(it, cols, rows, cellWidth, cellHeight) }
    }

    fun setTheme(themeJson: String) {
        live().takeIf { it != 0L }?.let { link.setTheme(it, themeJson) }
    }

    fun selectionText(startColumn: Int, startRow: Int, endColumn: Int, endRow: Int): String =
        live().takeIf { it != 0L }?.let { link.selectionText(it, startColumn, startRow, endColumn, endRow) } ?: ""

    /** Invokes a Herdr endpoint method; failures and refusals surface as [Event.Problem]. */
    fun request(method: String, params: JSONObject) {
        val session = live()
        if (session == 0L) return
        off(method)?.let {
            _events.tryEmit(Event.Problem(it))
            return
        }
        try {
            link.request(session, method, params.toString())
        } catch (e: IOException) {
            _events.tryEmit(Event.Problem(e.message ?: "$method failed"))
        }
    }

    /**
     * Why the connected backend does not perform request [method], or null: never sent just to be refused.
     */
    private fun off(method: String): String? {
        val connected = _state.value as? State.Connected ?: return null
        return connected.capabilities.takeIf { method in Action.REQUESTS }?.reason(method)
    }

    /**
     * What the daemon allows the composer to do with [pane] now, against the
     * [viewport] the view drew (null: none yet, which the native core
     * refuses), bound to the draft's [boot] and agent [instance] where it has
     * them; JSON from the native checks.
     */
    fun composerCheck(pane: String, viewport: Viewport?, boot: String? = null, instance: TranscriptIdentity? = null): ComposerCheck? =
        composer.check(pane, viewport, boot, instance)

    /**
     * The OMP instance in [pane] now, read on the host: success with null when
     * the pane names no OMP session, failure when it could not be read.
     */
    suspend fun composerInstance(pane: String): Result<TranscriptIdentity?> = composer.instance(pane)

    /** Holds [pane] natively until [unlock]: its last delivery was never confirmed. */
    fun hold(nodeId: String, session: String, pane: String) = composer.hold(nodeId, session, pane)

    /** The user settled the last delivery to that pane: Send may go there again. */
    fun unlock(nodeId: String, session: String, pane: String) = composer.unlock(nodeId, session, pane)

    /** Ends the steer staged on that pane without Enter; its paste stays in the input box. */
    fun steerCancel(nodeId: String, session: String, pane: String) = composer.steerCancel(nodeId, session, pane)

    /**
     * One read of a pane's agent transcript; [request] and the answer are
     * JSON (see `transcript.rs`).
     */
    suspend fun transcript(request: JSONObject): Result<TranscriptPage> = withContext(io) {
        val session = live()
        if (session == 0L) return@withContext Result.failure(notConnected())
        hostCall { TranscriptPage.parse(link.transcript(session, request.toString())) }
    }

    /**
     * Waits up to [waitMs] for the session file [request]'s instance reads
     * from to change after revision [since] (`watch.rs`): the push Chat reads
     * on. A lost link is a failure.
     */
    suspend fun transcriptWatch(request: JSONObject, since: Long, waitMs: Long): Result<TranscriptWatch> = withContext(io) {
        val session = live()
        if (session == 0L) return@withContext Result.failure(notConnected())
        hostCall { TranscriptWatch.parse(link.transcriptWatch(session, request.toString(), since, waitMs)) }
    }

    /**
     * One image of a pane's transcript ([mediaRequest]). A refusal is a
     * success; a lost link or a bad reply is a failure.
     */
    suspend fun media(request: JSONObject): Result<MediaAnswer> = withContext(io) {
        val session = live()
        if (session == 0L) return@withContext Result.failure(notConnected())
        hostCall { MediaAnswer.parse(link.transcript(session, request.toString())) }
    }

    /** The commands Chat's Run started on this link and has not put away. */
    val runs = ShellRuns(this)

    /** The files of a host folder for `@` completion, kept 30 s per folder. */
    val hostFiles = HostFiles(read = { cwd ->
        withContext(io) {
            val session = live().takeIf { it != 0L } ?: return@withContext null
            try {
                link.hostFiles(session, JSONObject().put("cwd", cwd).toString())
            } catch (e: IOException) {
                null
            }
        }
    })

    /** The live omp-native view of [pane] (TSP); see [PaneServices.tsp]. */
    fun tsp(pane: String) = panes.tsp(pane)

    /** The controls of an ordinary OMP in [pane] (model, thinking, context, commands); one object per pane. */
    fun control(pane: String): OmpControl = panes.control(pane)

    /** The model controls of an OpenCode or Kilo in [pane] (model, effort, context); one object per pane. */
    fun serverControl(pane: String): ServerAgentControl = panes.serverControl(pane)

    /** The shared endpoint-state poll of [pane]; see [PaneServices.ingressHub]. */
    internal fun ingressHub(pane: String) = panes.ingressHub(pane)

    /** Points [pane]'s controls at the OMP instance Chat reads there; null where it has no controllable one. */

    fun bindControl(pane: String, target: ComposerTarget?) = panes.bindControl(pane, target)

    /**
     * Hands [text] to exactly [target]'s pane as one bracketed paste, and with
     * [submit] one Enter after it. Never retried: a lost link reports
     * [DeliveryUpdate.Uncertain] and the text stays with the user. Only a
     * check before the call (no link, another node or session) or the native
     * core's own refusal means nothing left; anything else once the call was
     * made is [Delivery.Uncertain] (see [deliveryOutcome]). The native side
     * refuses while the pane's last delivery is unsettled, and compares
     * [target]'s agent instance on the host. [viewport] is what the view drew
     * at the tap: the core refuses unless the target's input box or cursor
     * row lies wholly inside it. [attachments] must all be staged for
     * [target]; each image goes ahead of the text as its own paste, each
     * file is mentioned after the text (docs/attachments.md). They are never
     * resent either.
     */
    suspend fun deliver(
        target: ComposerTarget,
        text: String,
        submit: Boolean,
        viewport: Viewport?,
        attachments: List<Attachment> = emptyList(),
        chat: Boolean = false,
    ): Delivery = composer.deliver(target, text, submit, viewport, attachments, chat)

    /**
     * A steer's first step: [text] to exactly [target]'s pane and agent
     * instance as one paste, alone; Enter waits for [steerEnter]. Never
     * retried. Gated on [viewport] as [deliver] is; from [chat] on the
     * host's checks alone, as Chat's Send is.
     */
    suspend fun steer(target: ComposerTarget, text: String, viewport: Viewport?, chat: Boolean): SteerStart =
        composer.steer(target, text, viewport, chat)

    /**
     * The one Enter of the steer staged on [target] whose paste receipt
     * [pasteReceipt] was confirmed. With no live link nothing is asked and it
     * is refused; a call that fails midway is uncertain, since Enter may have
     * left. [viewport] is what the view drew when Enter was asked, gated as
     * [deliver] is.
     */
    suspend fun steerEnter(target: ComposerTarget, pasteReceipt: String, viewport: Viewport?): SteerEnter =
        composer.steerEnter(target, pasteReceipt, viewport)

    /**
     * Hands [text] and [attachments] to exactly [target]'s instance through
     * its endpoint, as request [id]; [deliverAs] is `auto` (an idle agent's
     * turn starts; a working OMP is steered, a working OpenCode refuses it),
     * `steer`, or `queue` (after the running turn, where the runtime has it). Only
     * [IngressSend.Absent] lets the caller use [deliver] instead: it is
     * answered when the instance publishes no endpoint, before anything is
     * sent. Never retried.
     */
    suspend fun ingressSend(
        target: ComposerTarget,
        id: String,
        text: String,
        attachments: List<Attachment>,
        deliverAs: String,
    ): IngressSend = ingress.send(target, id, text, attachments, deliverAs)

    /**
     * Runs slash command [name] with [args] on exactly [target]'s instance through OMP's own submit
     * path. Only [CommandRun.Unsupported] lets the caller type it into the pane instead, as a command.
     */
    suspend fun ingressCommand(target: ComposerTarget, name: String, args: String): CommandRun = ingress.command(target, name, args)

    /** What OMP recorded for request [id]; asks without sending anything. */
    suspend fun ingressStatus(target: ComposerTarget, id: String): Result<IngressSend> = ingress.status(target, id)

    /** Whether [target]'s instance has an endpoint, and its queue. */
    suspend fun ingressState(target: ComposerTarget): Result<IngressProbe> = ingress.state(target)

    /** Takes queued entry [requestId] back out of OMP's queue; false when it had left it. */
    suspend fun ingressWithdraw(target: ComposerTarget, requestId: String): Result<Boolean> = ingress.withdraw(target, requestId)

    /** Steers queued follow-up [requestId] into the running turn; false when it had left the queue. */
    suspend fun ingressPromote(target: ComposerTarget, requestId: String): Result<Boolean> = ingress.promote(target, requestId)

    /**
     * The open dialogs on exactly [target]'s instance, its snapshot as given
     * (`{dialogId, kind, source, html?, form?, title?, options?, createdAt}`
     * each), and whether the server holds more than it shows.
     */
    suspend fun ingressDialogs(target: ComposerTarget): Result<IngressDialogs> = ingress.dialogs(target)

    /** The sessions exactly [target]'s session started, as its server lists them; it changes nothing. */
    suspend fun ingressChildren(target: ComposerTarget): Result<IngressChildren> = ingress.children(target)

    /** Whether [target]'s program runs without its server, for the card's runtime row (card §3.4). */
    suspend fun ingressNeedsServer(target: ComposerTarget): Result<Boolean> = ingress.needsServer(target)

    /**
     * The user's [answer] to the one dialog [dialogId] on [target]'s
     * instance, as OMP takes it for that kind (a form's is `{data: …}`).
     * OMP's result comes back as it said it: `submitted`, `not_open`,
     * `invalid` or `kind_mismatch`. Anything less is a failure, never taken
     * for submitted.
     */
    suspend fun ingressSubmitDialog(target: ComposerTarget, dialogId: String, answer: JSONObject): Result<String> =
        ingress.submitDialog(target, dialogId, answer)

    /**
     * Decline the one question [dialogId] on [target]'s instance (OpenCode's
     * form, Kilo's question). `cancelled` or `not_open`, or
     * [DIALOG_ANSWERED_ELSEWHERE]; anything less fails.
     */
    suspend fun ingressCancelDialog(target: ComposerTarget, dialogId: String): Result<String> = ingress.cancelDialog(target, dialogId)

    /**
     * Stop the turn running on exactly [target]'s instance: through the
     * agent's own server (OpenCode, Kilo), else with one key in its pane
     * ([StopRoute.Pty]). True when one was stopped, false when the server
     * found none running; an unconfirmed key fails.
     */
    suspend fun ingressAbort(target: ComposerTarget): Result<Boolean> = ingress.abort(target)

    // Herdr's own verbs, as its other clients use them.
    fun focusWorkspace(id: String) = request("workspace.focus", JSONObject().put("workspace_id", id))
    fun focusTab(id: String) = request("tab.focus", JSONObject().put("tab_id", id))
    fun focusPane(id: String) = request("pane.focus", JSONObject().put("pane_id", id))
    fun closeTab(id: String) = request("tab.close", JSONObject().put("tab_id", id))
    fun unarchiveTab(id: String) = request("tab.unarchive", JSONObject().put("tab_id", id))
    fun forkTab(id: String) = request("tab.fork", JSONObject().put("tab_id", id))
    fun deleteTab(id: String) = request("tab.delete", JSONObject().put("tab_id", id))
    fun renameTab(id: String, label: String) = request("tab.rename", JSONObject().put("tab_id", id).put("label", label))
    fun split(pane: String, direction: String) =
        request("pane.split", JSONObject().put("target_pane_id", pane).put("direction", direction).put("focus", true))
    fun closePane(id: String) = request("pane.close", JSONObject().put("pane_id", id))
    fun toggleZoom(id: String) = request("pane.zoom", JSONObject().put("pane_id", id).put("mode", "toggle"))
    fun renameWorkspace(id: String, label: String) =
        request("workspace.rename", JSONObject().put("workspace_id", id).put("label", label))
    fun colorWorkspace(id: String, color: String) =
        request("workspace.color", JSONObject().put("workspace_id", id).put("color", color))
    fun closeWorkspace(id: String) = request("workspace.close", JSONObject().put("workspace_id", id))
}

/**
 * Why an answered [envelope] is not a success, or null when it carries no
 * error. herdr-core's refusals (`{"error":{"kind":"unsupported","reason":code}}`,
 * kind `conflict` / `uncertain`) give the [ReasonCode] or the kind; any other
 * error, Herdr's JSON-RPC ones included, is a failure carrying its message,
 * kind and code as sent, or [REQUEST_FAILED] when it says nothing.
 */
internal fun refusal(envelope: JSONObject): String? {
    if (!envelope.has("error") || envelope.isNull("error")) return null
    val error = envelope.optJSONObject("error") ?: return envelope.optString("error").ifBlank { REQUEST_FAILED }
    return when (val kind = error.optString("kind")) {
        "unsupported" -> error.optString("reason").ifEmpty { ReasonCode.UNSUPPORTED_BACKEND }
        "conflict", "uncertain" -> kind
        else -> {
            val tags = listOfNotNull(
                kind.takeIf { it.isNotEmpty() }?.let { "kind=$it" },
                error.takeUnless { it.isNull("code") }?.opt("code")?.let { "code=$it" },
            ).joinToString(", ")
            val message = error.optString("message").takeIf { it.isNotBlank() }
            when {
                message != null && tags.isNotEmpty() -> "$message ($tags)"
                message != null -> message
                tags.isNotEmpty() -> "$REQUEST_FAILED ($tags)"
                else -> REQUEST_FAILED
            }
        }
    }
}

/** An error that names nothing of its own. */
internal const val REQUEST_FAILED = "request_failed"

/** An answer with neither a readable error nor a result: never taken for a success. */
internal const val BAD_REPLY = "bad_reply"

/** The answer when Hex dictation has no live session. */
internal const val HEX_UNAVAILABLE = "{\"ok\":false,\"code\":\"unavailable\",\"message\":\"Not connected\"}"

/** Replies kept for an `awaitRequest` that has not registered yet; same bound. */
private const val EARLY_REPLIES = 32

internal sealed interface RequestReply {
    data class Answered(val envelope: JSONObject) : RequestReply
    data class Refused(val reason: String) : RequestReply
    data object Uncertain : RequestReply
}

/** Answers can race Native.request returning its id; the bounded early cache closes that gap. */
internal class PendingReplies {
    private val waiting = HashMap<String, CompletableDeferred<RequestReply>>()
    private val early = LinkedHashMap<String, RequestReply>()

    @Synchronized
    fun register(id: String, waiter: CompletableDeferred<RequestReply>): RequestReply? =
        early.remove(id) ?: null.also { waiting[id] = waiter }

    @Synchronized
    fun settle(id: String, reply: RequestReply): Boolean {
        val waiter = waiting.remove(id)
        if (waiter != null) waiter.complete(reply) else {
            early[id] = reply
            if (early.size > EARLY_REPLIES) early.remove(early.keys.first())
        }
        return waiter != null
    }

    @Synchronized
    fun remove(id: String) { waiting.remove(id); early.remove(id) }

    @Synchronized
    fun failAll(reply: RequestReply) {
        waiting.values.forEach { it.complete(reply) }
        waiting.clear()
        early.clear()
    }
}
