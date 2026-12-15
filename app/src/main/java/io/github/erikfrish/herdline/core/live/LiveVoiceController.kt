package io.github.erikfrish.herdline.core.live

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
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
import kotlin.coroutines.resume

/** Where a phone Live session stands. [Idle] shows the ordinary composer; the rest show the voice bar. */
internal enum class LiveStatus { Idle, Connecting, Active, Error }

/** What the voice bar draws: the session's [status], OMP's [phase] and last [transcript], and the local toggles. */
internal data class LiveUi(
    val status: LiveStatus = LiveStatus.Idle,
    val phase: String? = null,
    val muted: Boolean = false,
    val speaker: Boolean = true,
    val transcript: OmpLiveTranscript? = null,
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
    return if (voice.length <= 64 && voice.all { it.isLetterOrDigit() || it == '-' || it == '_' }) LiveCommand(voice) else null
}

/** The phone's mic track is on unless the user muted it or OMP itself is [phase] "muted". */
internal fun micEnabled(userMuted: Boolean, phase: String?): Boolean = !userMuted && phase != "muted"

/** Folds OMP's `live_state` into [ui]; an inactive host ends the session, with its error if it gave one. */
internal fun applyHost(ui: LiveUi, host: OmpLiveState): LiveUi = when {
    ui.status == LiveStatus.Idle || ui.status == LiveStatus.Error -> ui
    !host.active -> ui.copy(status = if (host.error != null) LiveStatus.Error else LiveStatus.Idle, error = host.error, phase = null)
    host.phase == "error" -> ui.copy(status = LiveStatus.Error, phase = host.phase, error = host.error ?: "error", transcript = host.transcript ?: ui.transcript)
    else -> ui.copy(phase = host.phase, transcript = host.transcript ?: ui.transcript)
}

/**
 * One phone Live session: a WebRTC peer carrying the phone's mic and speaker as Opus audio, whose SDP offer
 * OMP's `live_start` takes to Codex and answers. OMP keeps the tool calls and the sideband; this owns only
 * the audio, its routing and the lifecycle, and always tells OMP `live_stop` when it ends.
 */
internal class LiveVoiceController(context: Context, private val control: OmpControl) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val audio = app.getSystemService(AudioManager::class.java)

    private val _ui = MutableStateFlow(LiveUi())
    val ui: StateFlow<LiveUi> = _ui

    /** 0..1 loudest of the mic and the remote voice, for the bars. */
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level

    private var pc: PeerConnection? = null
    private var source: org.webrtc.AudioSource? = null
    private var track: AudioTrack? = null
    private var jobs = mutableListOf<Job>()
    private var session: Job? = null
    private var routed: Routing? = null
    private var hostStarted = false

    private class Routing(val mode: Int, val speaker: Boolean, val focus: AudioFocusRequest?)

    fun start(voice: String?) {
        if (_ui.value.status != LiveStatus.Idle && _ui.value.status != LiveStatus.Error) return
        _ui.value = LiveUi(status = LiveStatus.Connecting, speaker = _ui.value.speaker)
        LiveVoiceService.onStop = { stop() }
        LiveVoiceService.start(app)
        session = scope.launch {
            try {
                connect(voice)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                fail(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private suspend fun connect(voice: String?) {
        route()
        val factory = factory(app)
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
                override fun onConnectionChange(state: PeerConnection.PeerConnectionState) = connectionChanged(state)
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
        connection.createDataChannel("oai-events", DataChannel.Init())

        val offer = sdp { connection.createOffer(it, MediaConstraints()) }
        sdp { connection.setLocalDescription(it, offer) }
        withTimeoutOrNull(ICE_WAIT_MS) { gathered.await() }
        val sdpOffer = connection.localDescription?.description ?: offer.description

        hostStarted = true
        when (val r = control.liveStart(sdpOffer, voice)) {
            is OmpReply.Ok -> sdp { connection.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, r.value.sdpAnswer)) }
            is OmpReply.Refused -> {
                // Only a start OMP accepted is OMP's to stop; "already_active" belongs to another session.
                hostStarted = false
                throw IllegalStateException(r.detail?.takeIf { it.isNotBlank() } ?: r.reason)
            }
        }
        _ui.update { it.copy(status = LiveStatus.Active) }
        applyMic()
        jobs += scope.launch { pollHost() }
        jobs += scope.launch { pollLevels() }
    }

    private var gathered = CompletableDeferred<Unit>()
    private var lostJob: Job? = null

    private fun connectionChanged(state: PeerConnection.PeerConnectionState) {
        when (state) {
            PeerConnection.PeerConnectionState.CONNECTED -> lostJob?.cancel()
            PeerConnection.PeerConnectionState.DISCONNECTED -> {
                lostJob?.cancel()
                lostJob = scope.launch {
                    delay(DISCONNECT_GRACE_MS)
                    fail("disconnected")
                }
            }
            PeerConnection.PeerConnectionState.FAILED, PeerConnection.PeerConnectionState.CLOSED -> fail("connection ${state.name.lowercase()}")
            else -> {}
        }
    }

    private suspend fun pollHost() {
        while (true) {
            delay(HOST_POLL_MS)
            val r = control.liveState()
            if (r !is OmpReply.Ok) continue
            val next = applyHost(_ui.value, r.value)
            _ui.value = next
            applyMic()
            if (next.status != LiveStatus.Active) {
                hostStarted = false
                release()
                return
            }
        }
    }

    private suspend fun pollLevels() {
        while (true) {
            delay(LEVEL_MS)
            val connection = pc ?: return
            val level = suspendCancellableCoroutine { k ->
                connection.getStats { report -> if (k.isActive) k.resume(loudest(report)) }
            }
            _level.value = level
        }
    }

    private fun loudest(report: RTCStatsReport): Float {
        var top = 0.0
        for (s in report.statsMap.values) {
            if (s.type == "media-source" || s.type == "inbound-rtp") (s.members["audioLevel"] as? Number)?.let { top = maxOf(top, it.toDouble()) }
        }
        // Speech sits low on the 0..1 scale: lift it so the bars move.
        return Math.sqrt(top).toFloat().coerceIn(0f, 1f)
    }

    fun toggleMute() {
        _ui.update { it.copy(muted = !it.muted) }
        applyMic()
    }

    private fun applyMic() {
        val ui = _ui.value
        track?.setEnabled(micEnabled(ui.muted, ui.phase))
    }

    fun toggleSpeaker() {
        val speaker = !_ui.value.speaker
        _ui.update { it.copy(speaker = speaker) }
        if (routed != null) setSpeaker(speaker)
    }

    /** The user ended the session (End, notification Stop, or leaving the pane). */
    fun stop() {
        val had = hostStarted
        session?.cancel()
        hostStarted = false
        release()
        _ui.value = LiveUi(speaker = _ui.value.speaker)
        if (had) endHost()
    }

    /** Shows [message] in the error bar without starting anything. */
    fun deny(message: String) {
        _ui.value = LiveUi(status = LiveStatus.Error, error = message, speaker = _ui.value.speaker)
    }

    /** Dismisses an error bar back to the ordinary composer. */
    fun dismiss() {
        if (_ui.value.status == LiveStatus.Error) _ui.value = LiveUi(speaker = _ui.value.speaker)
    }

    private fun fail(message: String) {
        val had = hostStarted
        hostStarted = false
        release()
        _ui.update { it.copy(status = LiveStatus.Error, error = message, phase = null) }
        if (had) endHost()
    }

    /** OMP always leaves live mode, even when this scope is gone. */
    private fun endHost() {
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch(NonCancellable) { control.liveStop() }
    }

    private fun release() {
        lostJob?.cancel()
        jobs.forEach { it.cancel() }
        jobs.clear()
        runCatching { track?.setEnabled(false) }
        runCatching { track?.dispose() }
        track = null
        runCatching { source?.dispose() }
        source = null
        runCatching { pc?.close() }
        pc = null
        gathered = CompletableDeferred()
        _level.value = 0f
        unroute()
        LiveVoiceService.onStop = null
        LiveVoiceService.stop(app)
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
            ).build()
        routed = Routing(audio.mode, audio.isSpeakerphoneOn, focus)
        audio.requestAudioFocus(focus)
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        setSpeaker(_ui.value.speaker)
    }

    private fun setSpeaker(speaker: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val devices = audio.availableCommunicationDevices
            val want = if (speaker) listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
            else listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
            val device = want.firstNotNullOfOrNull { type -> devices.firstOrNull { it.type == type } }
            if (device != null) audio.setCommunicationDevice(device)
        } else {
            @Suppress("DEPRECATION")
            audio.isSpeakerphoneOn = speaker
        }
    }

    private fun unroute() {
        val saved = routed ?: return
        routed = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) audio.clearCommunicationDevice() else audio.isSpeakerphoneOn = saved.speaker
        audio.mode = saved.mode
        saved.focus?.let { audio.abandonAudioFocusRequest(it) }
    }

    private companion object {
        const val ICE_WAIT_MS = 1500L
        const val HOST_POLL_MS = 1200L
        const val LEVEL_MS = 120L
        const val DISCONNECT_GRACE_MS = 6000L

        @Volatile private var factory: PeerConnectionFactory? = null

        fun factory(context: Context): PeerConnectionFactory = factory ?: synchronized(this) {
            factory ?: run {
                PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
                val module = JavaAudioDeviceModule.builder(context)
                    .setUseHardwareAcousticEchoCanceler(android.media.audiofx.AcousticEchoCanceler.isAvailable())
                    .setUseHardwareNoiseSuppressor(android.media.audiofx.NoiseSuppressor.isAvailable())
                    .createAudioDeviceModule()
                PeerConnectionFactory.builder().setAudioDeviceModule(module).createPeerConnectionFactory().also { factory = it }
            }
        }
    }
}
