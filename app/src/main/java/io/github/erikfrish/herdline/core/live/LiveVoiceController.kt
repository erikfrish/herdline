package io.github.erikfrish.herdline.core.live

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.OmpControl
import io.github.erikfrish.herdline.core.OmpLiveState
import io.github.erikfrish.herdline.core.OmpLiveTranscript
import io.github.erikfrish.herdline.core.OmpReply
import io.github.erikfrish.herdline.service.LiveVoiceService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.audio.JavaAudioDeviceModule
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RTCStatsReport
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

/** Where a phone Live session stands. [Idle] shows the ordinary composer; the rest show the voice bar. */
internal enum class LiveStatus { Idle, Connecting, Active, Error }

/** Mic and remote-voice loudness, each 0..1 and already lifted by [boostLevel]. */
internal data class LiveLevels(val input: Float = 0f, val output: Float = 0f)

/** Speech sits low on WebRTC's 0..1 audioLevel scale: lift it once so the waveform moves. */
internal fun boostLevel(raw: Double?): Float = Math.sqrt((raw ?: 0.0) * 5.0).toFloat().coerceIn(0f, 1f)

/** OMP counts as speaking above [SPEAKING_ON], and stops only after [SPEAKING_HOLD_MS] below [SPEAKING_OFF], so pauses between words do not flicker. */
internal const val SPEAKING_ON = 0.10f
internal const val SPEAKING_OFF = 0.05f
internal const val SPEAKING_HOLD_MS = 450L

internal data class SpeakingState(val on: Boolean = false, val quietSince: Long? = null)

internal fun speakingStep(state: SpeakingState, output: Float, nowMs: Long): SpeakingState = when {
    output > SPEAKING_ON -> SpeakingState(true)
    !state.on -> state
    output >= SPEAKING_OFF -> SpeakingState(true)
    else -> {
        val since = state.quietSince ?: nowMs
        if (nowMs - since >= SPEAKING_HOLD_MS) SpeakingState() else SpeakingState(true, since)
    }
}

private val VOICE = Regex("[A-Za-z0-9_-]{1,64}")

/** A voice token as OMP and the host accept it: ASCII letters, digits, `-`, `_`; 1 to 64. */
internal fun isLiveVoice(voice: String): Boolean = VOICE.matches(voice)

/** The one Live session of the process: starting another stops it first. */
internal object ActiveLiveVoice {
    private val current = java.util.concurrent.atomic.AtomicReference<LiveVoiceController?>()

    fun claim(next: LiveVoiceController) {
        val previous = current.getAndSet(next)
        if (previous != null && previous !== next) previous.stop()
    }

    /** True when [controller] was the active one, so it also owns the service and its notification. */
    fun release(controller: LiveVoiceController): Boolean = current.compareAndSet(controller, null)
}

internal enum class AudioRouteKind { Speaker, Earpiece, Bluetooth, Wired, Usb, System }

/** One place the call audio can go; [id] is the Android device id (API 31+) or 1 speaker / 0 system (API 29-30). */
internal data class AudioRoute(val id: Int, val kind: AudioRouteKind, val name: String)

/** The route kind of an [AudioDeviceInfo] type a call can use, or null for the ones it cannot. */
internal fun routeKind(type: Int): AudioRouteKind? = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioRouteKind.Speaker
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> AudioRouteKind.Earpiece
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> AudioRouteKind.Bluetooth
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> AudioRouteKind.Wired
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> AudioRouteKind.Usb
    else -> null
}

/** The route to switch to when a call starts: the speaker, unless a headset is connected or something other than the earpiece is already chosen. */
internal fun defaultRoute(routes: List<AudioRoute>, activeId: Int?): AudioRoute? {
    val active = routes.firstOrNull { it.id == activeId }
    if (active != null && active.kind != AudioRouteKind.Earpiece) return null
    if (routes.any { it.kind == AudioRouteKind.Bluetooth || it.kind == AudioRouteKind.Wired || it.kind == AudioRouteKind.Usb }) return null
    return routes.firstOrNull { it.kind == AudioRouteKind.Speaker }
}

/**
 * What the voice bar draws: the session's [status], OMP's [phase] and last [transcript], the local mute,
 * [speaking] (OMP's voice is audible, even while the mic is muted) and the audio [routes] with their state.
 */
internal data class LiveUi(
    val status: LiveStatus = LiveStatus.Idle,
    val phase: String? = null,
    val muted: Boolean = false,
    val speaking: Boolean = false,
    val routes: List<AudioRoute> = emptyList(),
    val activeRouteId: Int? = null,
    val switchingRouteId: Int? = null,
    val routeError: String? = null,
    val transcript: OmpLiveTranscript? = null,
    /** Transcript updates the last host polls brought, oldest first. */
    val transcripts: List<OmpLiveTranscript> = emptyList(),
    /** Counts [LiveVoiceController.start]s, so a new session's turns are not mistaken for the last one's. */
    val sessionEpoch: Int = 0,
    val error: String? = null,
) {
    val showsBar: Boolean get() = status != LiveStatus.Idle
}

/** `/live` or `/live <voice>`: [voice] is null for the default. */
internal data class LiveCommand(val voice: String?)

/** The command a field holds, or null: only `/live` alone or with one voice token (letters, digits, `-`, `_`; at most 64). */
internal fun parseLiveCommand(text: String): LiveCommand? {
    val parts = text.trim().split(Regex("\\s+"))
    if (parts.isEmpty() || parts[0] != "/live" || parts.size > 2) return null
    val voice = parts.getOrNull(1) ?: return LiveCommand(null)
    return if (isLiveVoice(voice)) LiveCommand(voice) else null
}

/** The phone's mic track is on unless the user muted it or OMP itself is [phase] "muted". */
internal fun micEnabled(userMuted: Boolean, phase: String?): Boolean = !userMuted && phase != "muted"

/** Folds OMP's `live_state` into [ui]; an inactive host ends the session, with its error if it gave one. */
internal fun applyHost(ui: LiveUi, host: OmpLiveState): LiveUi = when {
    ui.status == LiveStatus.Idle || ui.status == LiveStatus.Error -> ui
    !host.active -> ui.copy(status = if (host.error != null) LiveStatus.Error else LiveStatus.Idle, error = host.error, phase = null)
    host.phase == "error" -> ui.copy(status = LiveStatus.Error, phase = host.phase, error = host.error ?: "error", transcript = latest(ui, host), transcripts = host.transcripts.ifEmpty { ui.transcripts })
    else -> ui.copy(phase = host.phase, transcript = latest(ui, host), transcripts = host.transcripts.ifEmpty { ui.transcripts })
}

private fun latest(ui: LiveUi, host: OmpLiveState) = host.transcripts.lastOrNull() ?: host.transcript ?: ui.transcript

/**
 * One phone Live session: a WebRTC peer carrying the phone's mic and speaker as Opus audio, whose SDP offer
 * OMP's `live_start` takes to Codex and answers. OMP keeps the tool calls and the sideband; this owns only
 * the audio, its routing and the lifecycle, and always tells OMP `live_stop` when it ends.
 */
internal class LiveVoiceController(context: Context, private val control: () -> OmpControl?) {
    private val app = context.applicationContext
    // One serial lane for every controller: lifecycle steps and a superseded session's teardown never interleave.
    private val scope = CoroutineScope(SupervisorJob() + serial)
    private val audio = app.getSystemService(AudioManager::class.java)

    private val _ui = MutableStateFlow(LiveUi())
    val ui: StateFlow<LiveUi> = _ui

    private val _levels = MutableStateFlow(LiveLevels())
    val levels: StateFlow<LiveLevels> = _levels

    private var onDeviceChanged: AudioManager.OnCommunicationDeviceChangedListener? = null
    private var deviceCallback: AudioDeviceCallback? = null

    private var pc: PeerConnection? = null
    private var channel: DataChannel? = null
    private var source: org.webrtc.AudioSource? = null
    private var track: AudioTrack? = null
    private val jobs = java.util.concurrent.CopyOnWriteArrayList<Job>()
    @Volatile private var session: Job? = null
    private var routeTimeout: Job? = null
    private var routed: Routing? = null

    /** The token naming OMP's session for this phone, set before `live_start` is sent so a stop can always name it. */
    private var host: String? = null

    /** The foreground service start this session owns; a teardown that was superseded never stops a newer one. */
    private var serviceToken = 0


    /** Bumped by every start and stop; a callback from an older session finds it changed and does nothing. */
    @Volatile private var generation = 0
    private var lostJob: Job? = null

    private class Routing(val mode: Int, val speaker: Boolean, val focus: AudioFocusRequest?)

    fun start(voice: String?) {
        if (voice != null && !isLiveVoice(voice)) return deny("bad_request")
        var accepted = false
        _ui.update {
            accepted = it.status == LiveStatus.Idle || it.status == LiveStatus.Error
            if (accepted) LiveUi(status = LiveStatus.Connecting, sessionEpoch = it.sessionEpoch + 1) else it
        }
        if (!accepted) return
        ActiveLiveVoice.claim(this)
        val gen = ++generation
        serviceToken = try {
            LiveVoiceService.start(app, onStop = { stop() }, onError = { message -> scope.launch { if (gen == generation) failNow(message) } })
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException, SecurityException: no service, no session.
            generation++
            ActiveLiveVoice.release(this)
            _ui.update { LiveUi(status = LiveStatus.Error, error = e.message ?: e.javaClass.simpleName, sessionEpoch = it.sessionEpoch) }
            return
        }
        val earlier = teardown
        session = scope.launch {
            try {
                earlier?.join()
                coroutineContext.ensureActive()
                connect(gen, voice)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (gen == generation) failNow(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private suspend fun connect(gen: Int, voice: String?) {
        val ctl = control() ?: error("omp_unreachable")
        route()
        coroutineContext.ensureActive()
        val factory = factory(app)
        val gathered = CompletableDeferred<Unit>()
        val ice = listOf(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())
        val connection = factory.createPeerConnection(
            PeerConnection.RTCConfiguration(ice).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            },
            object : PeerConnection.Observer {
                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
                    if (state == PeerConnection.IceGatheringState.COMPLETE) gathered.complete(Unit)
                }
                override fun onConnectionChange(state: PeerConnection.PeerConnectionState) = connectionChanged(gen, state)
                override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
                override fun onIceConnectionChange(p0: PeerConnection.IceConnectionState?) {}
                override fun onIceConnectionReceivingChange(p0: Boolean) {}
                override fun onIceCandidate(p0: org.webrtc.IceCandidate?) {}
                override fun onIceCandidatesRemoved(p0: Array<out org.webrtc.IceCandidate>?) {}
                override fun onAddStream(p0: org.webrtc.MediaStream?) {}
                override fun onRemoveStream(p0: org.webrtc.MediaStream?) {}
                override fun onDataChannel(p0: DataChannel?) {}
                override fun onRenegotiationNeeded() {}
            },
        ) ?: error("no peer connection")
        pc = connection
        coroutineContext.ensureActive()
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
        }
        val audioSource = factory.createAudioSource(constraints)
        source = audioSource
        val local = factory.createAudioTrack("herdline-mic", audioSource)
        track = local
        connection.addTrack(local, listOf("herdline-live"))
        // OMP requires the oai-events channel in the offer, created before it.
        channel = connection.createDataChannel("oai-events", DataChannel.Init())

        val offer = sdp { connection.createOffer(it, MediaConstraints()) }
        coroutineContext.ensureActive()
        sdp { connection.setLocalDescription(it, offer) }
        coroutineContext.ensureActive()
        withTimeoutOrNull(ICE_WAIT_MS) { gathered.await() }
        coroutineContext.ensureActive()
        val sdpOffer = connection.localDescription?.description ?: offer.description

        // Named before the request leaves, so even a cancelled start is stopped by token, never tokenlessly.
        val token = java.util.UUID.randomUUID().toString()
        host = token
        when (val r = ctl.liveStart(sdpOffer, voice, token)) {
            is OmpReply.Ok -> {
                coroutineContext.ensureActive()
                sdp { connection.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, r.value.sdpAnswer)) }
            }
            is OmpReply.Refused -> {
                // Only skip liveStop when OMP definitely did not start a session for us.
                if (r.reason in setOf("already_active", "unsupported", "bad_request", "live_failed", "instance_changed")) host = null
                throw IllegalStateException(r.detail?.takeIf { it.isNotBlank() } ?: r.reason)
            }
        }
        coroutineContext.ensureActive()
        _ui.update { it.copy(status = LiveStatus.Active) }
        applyMic()
        jobs += scope.launch { pollHost(gen) }
        jobs += scope.launch { pollLevels(gen) }
    }

    private fun connectionChanged(gen: Int, state: PeerConnection.PeerConnectionState) {
        // Never touch the PeerConnection synchronously from its own JNI observer callback.
        scope.launch {
            if (gen != generation || pc == null) return@launch
            when (state) {
                PeerConnection.PeerConnectionState.CONNECTED -> lostJob?.cancel()
                PeerConnection.PeerConnectionState.DISCONNECTED -> {
                    lostJob?.cancel()
                    lostJob = launch {
                        delay(DISCONNECT_GRACE_MS)
                        if (gen == generation && pc != null) failNow("disconnected")
                    }
                }
                PeerConnection.PeerConnectionState.FAILED, PeerConnection.PeerConnectionState.CLOSED ->
                    failNow("connection ${state.name.lowercase()}")
                else -> {}
            }
        }
    }

    private suspend fun pollHost(gen: Int) {
        var since = 0L
        var failures = 0
        while (true) {
            delay(HOST_POLL_MS)
            if (gen != generation) return
            val r = control()?.liveState(since)
            if (gen != generation) return
            if (r !is OmpReply.Ok) {
                if (++failures >= HOST_FAILURES_MAX) failNow("omp_unreachable")
                if (failures >= HOST_FAILURES_MAX) return
                continue
            }
            failures = 0
            since = maxOf(since, r.value.seq)
            val next = _ui.updateAndGet { applyHost(it, r.value) }
            applyMic()
            if (next.status != LiveStatus.Active) {
                val ended = takeHost()
                release(serviceToken)
                // Still live on OMP's side (phase "error"): end it there too.
                if (r.value.active) endHost(ended)
                return
            }
        }
    }

    private suspend fun pollLevels(gen: Int) {
        var speaking = SpeakingState()
        while (true) {
            delay(LEVEL_MS)
            if (gen != generation) return
            val connection = pc ?: return
            val levels = suspendCancellableCoroutine { k ->
                val asked = runCatching { connection.getStats { report -> if (k.isActive) k.resume(readLevels(report)) } }
                if (asked.isFailure && k.isActive) k.resume(LiveLevels())
            }
            if (gen != generation) return
            _levels.value = levels
            speaking = speakingStep(speaking, levels.output, android.os.SystemClock.elapsedRealtime())
            _ui.update { if (it.speaking == speaking.on) it else it.copy(speaking = speaking.on) }
        }
    }

    /** `media-source` is the phone's mic, `inbound-rtp` OMP's voice. */
    private fun readLevels(report: RTCStatsReport): LiveLevels {
        var input = 0.0
        var output = 0.0
        for (s in report.statsMap.values) {
            val raw = (s.members["audioLevel"] as? Number)?.toDouble() ?: continue
            when (s.type) {
                "media-source" -> input = maxOf(input, raw)
                "inbound-rtp" -> output = maxOf(output, raw)
            }
        }
        return LiveLevels(boostLevel(input), boostLevel(output))
    }

    fun toggleMute() = setMuted(!_ui.value.muted)

    fun setMuted(muted: Boolean) {
        _ui.update { it.copy(muted = muted) }
        scope.launch { applyMic() }
    }

    private fun applyMic() {
        val ui = _ui.value
        track?.setEnabled(micEnabled(ui.muted, ui.phase))
    }

    /** The user ended the session (End, notification Stop, or leaving the pane). */
    fun stop() {
        generation++
        val running = session
        running?.cancel()
        jobs.forEach { it.cancel() }
        _ui.update { LiveUi(sessionEpoch = it.sessionEpoch) }
        val tokenAtStop = serviceToken
        // Behind a cancelled connect, so what it had built is released exactly once.
        teardown = scope.launch {
            running?.join()
            val ended = takeHost()
            release(tokenAtStop)
            endHost(ended)
        }
    }

    /** Shows [message] in the error bar without starting anything. */
    fun deny(message: String) {
        _ui.update { LiveUi(status = LiveStatus.Error, error = message, sessionEpoch = it.sessionEpoch) }
    }

    /** Dismisses an error bar back to the ordinary composer. */
    fun dismiss() {
        _ui.update { if (it.status == LiveStatus.Error) LiveUi(sessionEpoch = it.sessionEpoch) else it }
    }

    /** Dismisses the audio route error once its sheet is closed. */
    fun clearRouteError() {
        _ui.update { it.copy(routeError = null) }
    }

    private fun failNow(message: String) {
        val ended = takeHost()
        release(serviceToken)
        _ui.update { it.copy(status = LiveStatus.Error, error = message, phase = null, speaking = false) }
        endHost(ended)
    }

    private fun takeHost(): String? = host.also { host = null }

    /** OMP always leaves live mode, even when this scope is gone; with the token, never another session's. */
    private fun endHost(ended: String?) {
        ended ?: return
        // Resolved now, not at construction: a reconnect replaces the connection's control.
        val ctl = control() ?: return
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch(NonCancellable) { ctl.liveStop(ended) }
    }

    private fun release(service: Int) {
        val connection = pc
        pc = null
        val dc = channel
        channel = null
        val local = track
        track = null
        val audioSource = source
        source = null
        lostJob?.cancel()
        lostJob = null
        routeTimeout?.cancel()
        routeTimeout = null
        jobs.forEach { it.cancel() }
        jobs.clear()
        // Native objects go in dependency order: the mic stops, then the channel and the peer, then what they used.
        runCatching { local?.setEnabled(false) }
        runCatching { dc?.close() }
        runCatching { dc?.dispose() }
        runCatching { connection?.close() }
        runCatching { connection?.dispose() }
        runCatching { local?.dispose() }
        runCatching { audioSource?.dispose() }
        _levels.value = LiveLevels()
        unroute()
        // A session that took over from this one owns the service now: its token differs, so this stop is a no-op.
        if (ActiveLiveVoice.release(this)) LiveVoiceService.stop(app, service)
    }

    private suspend fun sdp(call: (SdpObserver) -> Unit): SessionDescription = suspendCancellableCoroutine { k ->
        call(object : SdpObserver {
            override fun onCreateSuccess(d: SessionDescription) { if (k.isActive) k.resume(d) }
            override fun onSetSuccess() { if (k.isActive) k.resume(SessionDescription(SessionDescription.Type.OFFER, "")) }
            override fun onCreateFailure(e: String?) { if (k.isActive) k.resumeWith(Result.failure(IllegalStateException(e ?: "sdp"))) }
            override fun onSetFailure(e: String?) { if (k.isActive) k.resumeWith(Result.failure(IllegalStateException(e ?: "sdp"))) }
        })
    }

    private fun route() {
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            .setOnAudioFocusChangeListener { change ->
                // Another app took the audio: stop sending the mic until the user unmutes.
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) setMuted(true)
            }
            .build()
        routed = Routing(audio.mode, audio.isSpeakerphoneOn, focus)
        audio.requestAudioFocus(focus)
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val changed = AudioManager.OnCommunicationDeviceChangedListener { refreshRoutes() }
            val callback = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refreshRoutes()
                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refreshRoutes()
            }
            onDeviceChanged = changed
            deviceCallback = callback
            audio.addOnCommunicationDeviceChangedListener(app.mainExecutor, changed)
            audio.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
            refreshRoutes()
            val ui = _ui.value
            defaultRoute(ui.routes, ui.activeRouteId)?.let { selectRoute(it.id) }
        } else {
            // Before API 31 Android exposes only the speakerphone switch, so the routes are just that.
            @Suppress("DEPRECATION")
            audio.isSpeakerphoneOn = true
            _ui.update {
                it.copy(
                    routes = listOf(
                        AudioRoute(LEGACY_SPEAKER, AudioRouteKind.Speaker, app.getString(R.string.live_route_speaker)),
                        AudioRoute(LEGACY_SYSTEM, AudioRouteKind.System, app.getString(R.string.live_route_system)),
                    ),
                    activeRouteId = LEGACY_SPEAKER,
                )
            }
        }
    }

    /** Reads the devices a call can use and the one in use; a confirmed switch ends its spinner. */
    private fun refreshRoutes() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val routes = audio.availableCommunicationDevices
            .mapNotNull { d -> routeKind(d.type)?.let { AudioRoute(d.id, it, routeName(it, d)) } }
            .distinctBy { it.id }
        val active = audio.communicationDevice?.id
        _ui.update {
            val switching = it.switchingRouteId?.takeIf { id -> id != active && routes.any { r -> r.id == id } }
            it.copy(routes = routes, activeRouteId = active, switchingRouteId = switching)
        }
    }

    private fun routeName(kind: AudioRouteKind, device: AudioDeviceInfo): String {
        val product = device.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        return when (kind) {
            AudioRouteKind.Speaker -> app.getString(R.string.live_route_speaker)
            AudioRouteKind.Earpiece -> app.getString(R.string.live_route_earpiece)
            AudioRouteKind.Bluetooth -> product ?: app.getString(R.string.live_route_bluetooth)
            AudioRouteKind.Wired -> product ?: app.getString(R.string.live_route_wired)
            AudioRouteKind.Usb -> product ?: app.getString(R.string.live_route_usb)
            AudioRouteKind.System -> app.getString(R.string.live_route_system)
        }
    }

    /** Sends the call audio to route [id]; the bar shows it as switching until Android confirms or [ROUTE_SWITCH_MS] pass. A later pick replaces a pending one. */
    fun selectRoute(id: Int) {
        scope.launch {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                @Suppress("DEPRECATION")
                audio.isSpeakerphoneOn = id == LEGACY_SPEAKER
                _ui.update { it.copy(activeRouteId = id, routeError = null) }
                return@launch
            }
            routeTimeout?.cancel()
            val device = audio.availableCommunicationDevices.firstOrNull { it.id == id }
            _ui.update { it.copy(switchingRouteId = id, routeError = null) }
            if (device == null || !audio.setCommunicationDevice(device)) {
                _ui.update { it.copy(switchingRouteId = null, routeError = app.getString(R.string.live_audio_failed)) }
                return@launch
            }
            if (audio.communicationDevice?.id == id) refreshRoutes()
            routeTimeout = launch {
                delay(ROUTE_SWITCH_MS)
                refreshRoutes()
                _ui.update { if (it.switchingRouteId == id) it.copy(switchingRouteId = null, routeError = app.getString(R.string.live_audio_failed)) else it }
            }
        }
    }

    private fun unroute() {
        val saved = routed ?: return
        routed = null
        // Each step alone: one failure must never leave the phone in MODE_IN_COMMUNICATION.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            onDeviceChanged?.let { runCatching { audio.removeOnCommunicationDeviceChangedListener(it) } }
            deviceCallback?.let { runCatching { audio.unregisterAudioDeviceCallback(it) } }
            onDeviceChanged = null
            deviceCallback = null
            runCatching { audio.clearCommunicationDevice() }
        } else {
            @Suppress("DEPRECATION")
            runCatching { audio.isSpeakerphoneOn = saved.speaker }
        }
        runCatching { audio.mode = saved.mode }
        saved.focus?.let { runCatching { audio.abandonAudioFocusRequest(it) } }
    }

    private companion object {
        const val ICE_WAIT_MS = 1500L
        const val HOST_POLL_MS = 1200L
        const val LEVEL_MS = 70L
        const val LEGACY_SPEAKER = 1
        const val LEGACY_SYSTEM = 0
        const val DISCONNECT_GRACE_MS = 6000L
        const val ROUTE_SWITCH_MS = 4000L
        const val HOST_FAILURES_MAX = 5

        val serial = Dispatchers.Default.limitedParallelism(1)

        /** The latest stop's teardown, of any controller: a new start's connect waits for it, so it never races what it releases. */
        @Volatile var teardown: Job? = null

        @Volatile private var factory: PeerConnectionFactory? = null

        fun factory(context: Context): PeerConnectionFactory = factory ?: synchronized(this) {
            factory ?: run {
                PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
                val module = JavaAudioDeviceModule.builder(context)
                    .setUseHardwareAcousticEchoCanceler(android.media.audiofx.AcousticEchoCanceler.isAvailable())
                    .setUseHardwareNoiseSuppressor(android.media.audiofx.NoiseSuppressor.isAvailable())
                    .createAudioDeviceModule()
                PeerConnectionFactory.builder().setAudioDeviceModule(module).createPeerConnectionFactory().also {
                    // The factory holds its own reference to the module.
                    module.release()
                    factory = it
                }
            }
        }
    }
}
