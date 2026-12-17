package io.github.erikfrish.herdline.core.hex

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.erikfrish.herdline.core.Connection
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** One speech model of the host's Hex. */
data class HexModel(
    val id: String,
    val name: String,
    val size: String,
    val installed: Boolean,
    val selected: Boolean,
    val languages: Int,
)

/** What the host says about its Hex: whether it is there, and the models it knows. */
data class HexStatus(
    val installed: Boolean,
    val os: String,
    val hasBrew: Boolean,
    val version: String?,
    val selectedModel: String?,
    val models: List<HexModel>,
)

sealed interface HexTranscribeResult {
    data class Ok(val text: String) : HexTranscribeResult
    data object NoSpeech : HexTranscribeResult
    data object NotInstalled : HexTranscribeResult
    data class Failed(val message: String) : HexTranscribeResult
}

private fun JSONObject.failure(): String = optString("message").ifEmpty { optString("code", "failed") }

/** The core's status JSON, or a failure carrying its message. */
fun parseHexStatus(json: String): Result<HexStatus> = runCatching {
    val o = JSONObject(json)
    if (!o.optBoolean("ok")) error(o.failure())
    val list = o.optJSONArray("models")
    val models = (0 until (list?.length() ?: 0)).map { i ->
        val m = list!!.getJSONObject(i)
        HexModel(
            id = m.getString("id"),
            name = m.optString("name", m.getString("id")),
            size = m.optString("size"),
            installed = m.optBoolean("installed"),
            selected = m.optBoolean("selected"),
            languages = m.optInt("languages"),
        )
    }
    HexStatus(
        installed = o.optBoolean("installed"),
        os = o.optString("os", "other"),
        hasBrew = o.optBoolean("has_brew"),
        version = if (o.isNull("version")) null else o.optString("version"),
        selectedModel = if (o.isNull("selected_model")) null else o.optString("selected_model"),
        models = models,
    )
}

fun parseHexTranscribe(json: String): HexTranscribeResult = try {
    val o = JSONObject(json)
    if (o.optBoolean("ok")) {
        HexTranscribeResult.Ok(o.optString("text").trim())
    } else when (o.optString("code")) {
        "no_speech" -> HexTranscribeResult.NoSpeech
        "not_installed" -> HexTranscribeResult.NotInstalled
        else -> HexTranscribeResult.Failed(o.failure())
    }
} catch (e: org.json.JSONException) {
    HexTranscribeResult.Failed(e.message ?: "bad reply")
}

/** The model-id answer of a use/install call, or a failure carrying its message. */
private fun parseHexOk(json: String): Result<Unit> = runCatching {
    val o = JSONObject(json)
    if (!o.optBoolean("ok")) error(o.failure())
}

private fun parseHexInstall(json: String): Result<Unit> = runCatching {
    val o = JSONObject(json)
    if (!o.optBoolean("ok")) error(listOf(o.failure(), o.optString("output")).filter { it.isNotEmpty() }.distinct().joinToString("\n"))
}

const val HEX_SAMPLE_RATE = 16_000
const val HEX_MAX_PCM_BYTES = 9_600_000

/** A standard 44-byte RIFF/WAVE header for 16-bit mono PCM, then [pcm]. */
fun encodeWav(pcm: ByteArray, sampleRate: Int = HEX_SAMPLE_RATE): ByteArray {
    val b = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
    b.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
    b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
    b.putInt(sampleRate).putInt(sampleRate * 2).putShort(2).putShort(16)
    b.put("data".toByteArray()).putInt(pcm.size).put(pcm)
    return b.array()
}

/** Puts [spoken] where the selection is, spaced from adjoining words; the caret ends after it. */
fun insertDictatedText(current: TextFieldValue, spoken: String): TextFieldValue {
    val text = spoken.trim()
    if (text.isEmpty()) return current
    val start = current.selection.min
    val end = current.selection.max
    val s = current.text
    val before = if (start > 0 && !s[start - 1].isWhitespace()) " " else ""
    val after = if (end < s.length && !s[end].isWhitespace()) " " else ""
    val caret = start + before.length + text.length
    return TextFieldValue(s.substring(0, start) + before + text + after + s.substring(end), TextRange(caret))
}

/** Mic loudness of the 16-bit LE PCM in [buf] (first [n] bytes) as 0..1: silence is 0, speech moves visibly. */
fun pcmLevel(buf: ByteArray, n: Int): Float {
    val samples = n / 2
    if (samples == 0) return 0f
    val bb = ByteBuffer.wrap(buf, 0, n).order(ByteOrder.LITTLE_ENDIAN)
    var sum = 0.0
    repeat(samples) { val v = bb.short.toDouble() / 32768.0; sum += v * v }
    val rms = sqrt(sum / samples)
    if (rms <= 0.0) return 0f
    // -50 dB (room noise) .. -6 dB (loud speech) mapped to 0..1.
    return ((20 * log10(rms) + 50) / 44).toFloat().coerceIn(0f, 1f)
}

/** Records the phone's mic as 16 kHz mono PCM, up to five minutes. Permission is the caller's. */
class WavRecorder {
    private val pcm = ByteArrayOutputStream()
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level.asStateFlow()
    private var record: AudioRecord? = null
    private var thread: Thread? = null

    @Volatile private var running = false

    /** The mic stopped delivering audio (a negative [AudioRecord.read]); the recording is incomplete. */
    @Volatile var failed = false
        private set

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val min = AudioRecord.getMinBufferSize(HEX_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val size = maxOf(min, 4096)
        var r = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, HEX_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            r.release()
            r = AudioRecord(MediaRecorder.AudioSource.MIC, HEX_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        }
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            r.release()
            return false
        }
        record = r
        running = true
        r.startRecording()
        thread = Thread({
            val buf = ByteArray(size)
            while (running && pcm.size() < HEX_MAX_PCM_BYTES) {
                val n = r.read(buf, 0, buf.size)
                if (n < 0) {
                    // Stopping from outside also surfaces here; only an unrequested failure counts.
                    if (running) failed = true
                    break
                }
                if (n == 0) continue
                pcm.write(buf, 0, minOf(n, HEX_MAX_PCM_BYTES - pcm.size()))
                _level.value = pcmLevel(buf, n)
            }
        }, "hex-recorder").also { it.start() }
        return true
    }

    /** Ends the recording and answers it as WAV bytes. Joins the reader: call off the main thread. */
    fun stop(): ByteArray {
        running = false
        record?.let { runCatching { it.stop() } }
        thread?.join()
        finishRelease()
        return encodeWav(pcm.toByteArray())
    }

    /** Never blocks the caller: the mic is stopped at once, the rest is released in the background. */
    fun cancel() {
        running = false
        val r = record
        val t = thread
        record = null
        thread = null
        _level.value = 0f
        if (r == null) return
        runCatching { r.stop() }
        Thread({
            t?.join()
            r.release()
        }, "hex-recorder-release").start()
    }

    private fun finishRelease() {
        thread = null
        record?.release()
        record = null
        _level.value = 0f
    }
}

enum class HexPhase { Idle, Checking, Recording, Transcribing, Error }

enum class HexErrorKind { Generic, NoSpeech, MissingHex, PermissionDenied }

data class HexUi(
    val phase: HexPhase = HexPhase.Idle,
    val elapsedSec: Int = 0,
    val level: Float = 0f,
    val error: String? = null,
    val errorKind: HexErrorKind = HexErrorKind.Generic,
    val hasPendingAudio: Boolean = false,
    val status: HexStatus? = null,
    val loadingStatus: Boolean = false,
    val statusError: String? = null,
    val busyModelId: String? = null,
    val installingHex: Boolean = false,
    val installError: String? = null,
    val justInstalled: Boolean = false,
    /** The host answered that Hex is missing: the setup sheet should open. */
    val needsSetup: Boolean = false,
)

private const val MAX_SECONDS = HEX_MAX_PCM_BYTES / (HEX_SAMPLE_RATE * 2)
private const val TICK_MS = 100L

/** Records speech on the phone and has the host's Hex turn it into text, handed to [onText]. */
class HexDictationController(
    private val connection: Connection,
    private val onText: (String) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _ui = MutableStateFlow(HexUi())
    val ui: StateFlow<HexUi> = _ui.asStateFlow()
    private var recorder: WavRecorder? = null
    private val silentLevel = MutableStateFlow(0f).asStateFlow()
    val levels: StateFlow<Float> get() = recorder?.level ?: silentLevel
    private var timer: Job? = null
    private var work: Job? = null
    private var statusJob: Job? = null
    private var pendingWav: ByteArray? = null

    fun start() {
        val phase = _ui.value.phase
        if (phase == HexPhase.Checking || phase == HexPhase.Recording || phase == HexPhase.Transcribing) return
        pendingWav = null
        _ui.update { it.copy(phase = HexPhase.Checking, error = null, hasPendingAudio = false, needsSetup = false, level = 0f, elapsedSec = 0) }
        work = scope.launch {
            if (_ui.value.status?.installed != true) {
                val st = withContext(Dispatchers.IO) { parseHexStatus(connection.hexStatus()) }.getOrElse { e ->
                    _ui.update { it.copy(phase = HexPhase.Error, errorKind = HexErrorKind.Generic, error = e.message, statusError = e.message) }
                    return@launch
                }
                _ui.update { it.copy(status = st, statusError = null) }
                if (!st.installed) {
                    _ui.update { it.copy(phase = HexPhase.Idle, needsSetup = true) }
                    return@launch
                }
            }
            record()
        }
    }

    private fun record() {
        val r = WavRecorder()
        if (!r.start()) {
            _ui.update { it.copy(phase = HexPhase.Error, errorKind = HexErrorKind.Generic, error = "Microphone unavailable") }
            return
        }
        recorder = r
        _ui.update { it.copy(phase = HexPhase.Recording, elapsedSec = 0, level = 0f) }
        timer = scope.launch {
            var ms = 0L
            var lastSec = 0
            while (true) {
                delay(TICK_MS)
                ms += TICK_MS
                val sec = (ms / 1000).toInt()
                if (sec != lastSec) {
                    lastSec = sec
                    _ui.update { it.copy(elapsedSec = sec) }
                }
                if (sec >= MAX_SECONDS) {
                    finish()
                    break
                }
            }
        }
    }

    fun finish() {
        val r = recorder ?: return
        recorder = null
        timer?.cancel()
        _ui.update { it.copy(phase = HexPhase.Transcribing, level = 0f) }
        work = scope.launch {
            val wav = withContext(Dispatchers.IO) { r.stop() }
            if (r.failed) {
                pendingWav = null
                _ui.update { it.copy(phase = HexPhase.Error, errorKind = HexErrorKind.Generic, error = "Microphone stopped", hasPendingAudio = false) }
                return@launch
            }
            pendingWav = wav
            _ui.update { it.copy(hasPendingAudio = true) }
            transcribe(wav)
        }
    }

    private suspend fun transcribe(wav: ByteArray) {
        val answer = withContext(Dispatchers.IO) { connection.hexTranscribe(wav) }
        when (val result = parseHexTranscribe(answer)) {
            is HexTranscribeResult.Ok ->
                if (result.text.isEmpty()) noSpeech() else {
                    pendingWav = null
                    _ui.update { it.copy(phase = HexPhase.Idle, hasPendingAudio = false, error = null) }
                    onText(result.text)
                }
            HexTranscribeResult.NoSpeech -> noSpeech()
            HexTranscribeResult.NotInstalled -> {
                _ui.update { it.copy(phase = HexPhase.Error, errorKind = HexErrorKind.MissingHex, error = null, needsSetup = true, hasPendingAudio = true) }
                refreshStatus()
            }
            is HexTranscribeResult.Failed ->
                _ui.update { it.copy(phase = HexPhase.Error, errorKind = HexErrorKind.Generic, error = result.message, hasPendingAudio = true) }
        }
    }

    private fun noSpeech() {
        pendingWav = null
        _ui.update { it.copy(phase = HexPhase.Error, errorKind = HexErrorKind.NoSpeech, error = null, hasPendingAudio = false) }
    }

    /** Re-sends the kept recording; with none, records anew. */
    fun retry() {
        val wav = pendingWav ?: return start()
        timer?.cancel()
        work?.cancel()
        _ui.update { it.copy(phase = HexPhase.Transcribing, error = null, needsSetup = false) }
        work = scope.launch { transcribe(wav) }
    }

    fun cancel() {
        timer?.cancel()
        work?.cancel()
        recorder?.cancel()
        recorder = null
        pendingWav = null
        _ui.update { it.copy(phase = HexPhase.Idle, error = null, level = 0f, elapsedSec = 0, hasPendingAudio = false) }
    }

    fun clearError() = cancel()

    fun onPermissionDenied() {
        _ui.update { it.copy(phase = HexPhase.Error, errorKind = HexErrorKind.PermissionDenied, error = null) }
    }

    fun onBackground() {
        val phase = _ui.value.phase
        if (phase == HexPhase.Recording || phase == HexPhase.Checking) cancel()
    }

    fun consumeSetup() = _ui.update { it.copy(needsSetup = false) }

    fun refreshStatus() {
        statusJob?.cancel()
        _ui.update { it.copy(loadingStatus = true, statusError = null) }
        statusJob = scope.launch {
            val status = withContext(Dispatchers.IO) { parseHexStatus(connection.hexStatus()) }
            _ui.update {
                it.copy(
                    loadingStatus = false,
                    status = status.getOrNull() ?: it.status,
                    statusError = status.exceptionOrNull()?.message,
                )
            }
        }
    }

    fun selectModel(id: String) {
        val ui = _ui.value
        if (ui.busyModelId != null) return
        val installed = ui.status?.models?.firstOrNull { it.id == id }?.installed == true
        _ui.update { it.copy(busyModelId = id, installError = null) }
        scope.launch {
            val answer = withContext(Dispatchers.IO) { if (installed) connection.hexUseModel(id) else connection.hexInstallModel(id) }
            val failure = parseHexOk(answer).exceptionOrNull()
            _ui.update { it.copy(busyModelId = null, installError = failure?.message) }
            refreshStatus()
        }
    }

    fun installHex() {
        if (_ui.value.installingHex) return
        _ui.update { it.copy(installingHex = true, installError = null, justInstalled = false) }
        scope.launch {
            val failure = withContext(Dispatchers.IO) { parseHexInstall(connection.hexInstall()) }.exceptionOrNull()
            _ui.update { it.copy(installingHex = false, installError = failure?.message) }
            statusJob?.cancel()
            val status = withContext(Dispatchers.IO) { parseHexStatus(connection.hexStatus()) }
            _ui.update {
                val st = status.getOrNull() ?: it.status
                it.copy(
                    status = st,
                    statusError = status.exceptionOrNull()?.message,
                    justInstalled = failure == null && st?.installed == true,
                )
            }
        }
    }

    /** Ends everything for good: the owner is leaving. */
    fun close() {
        cancel()
        statusJob?.cancel()
        scope.cancel()
    }
}
