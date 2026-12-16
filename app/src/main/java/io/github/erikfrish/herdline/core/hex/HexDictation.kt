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

/** Records the phone's mic as 16 kHz mono PCM, up to five minutes. Permission is the caller's. */
class WavRecorder {
    private val pcm = ByteArrayOutputStream()
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level.asStateFlow()
    private var record: AudioRecord? = null
    private var thread: Thread? = null

    @Volatile private var running = false

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val min = AudioRecord.getMinBufferSize(HEX_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val size = maxOf(min, 4096)
        val r = AudioRecord(MediaRecorder.AudioSource.MIC, HEX_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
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
                if (n <= 0) break
                pcm.write(buf, 0, minOf(n, HEX_MAX_PCM_BYTES - pcm.size()))
                _level.value = rms(buf, n)
            }
        }, "hex-recorder").also { it.start() }
        return true
    }

    /** Ends the recording and answers it as WAV bytes. */
    fun stop(): ByteArray {
        release()
        return encodeWav(pcm.toByteArray())
    }

    fun cancel() = release()

    private fun release() {
        running = false
        thread?.join()
        thread = null
        record?.let {
            runCatching { it.stop() }
            it.release()
        }
        record = null
        _level.value = 0f
    }

    private fun rms(buf: ByteArray, n: Int): Float {
        val samples = n / 2
        if (samples == 0) return 0f
        val bb = ByteBuffer.wrap(buf, 0, n).order(ByteOrder.LITTLE_ENDIAN)
        var sum = 0.0
        repeat(samples) { val v = bb.short.toDouble() / 32768.0; sum += v * v }
        // Speech sits low in the range: a gentle boost keeps the bars lively.
        return (sqrt(sum / samples) * 4.0).toFloat().coerceIn(0f, 1f)
    }
}

enum class HexPhase { Idle, Recording, Transcribing, Error }

data class HexUi(
    val phase: HexPhase = HexPhase.Idle,
    val elapsedSec: Int = 0,
    val error: String? = null,
    val status: HexStatus? = null,
    val loadingStatus: Boolean = false,
    val busyModelId: String? = null,
    val installingHex: Boolean = false,
    val installError: String? = null,
    /** The host answered that Hex is missing: the setup sheet should open. */
    val needsSetup: Boolean = false,
)

private const val ERROR_SHOWN_MS = 3000L
private const val MAX_SECONDS = HEX_MAX_PCM_BYTES / (HEX_SAMPLE_RATE * 2)

/** Records speech on the phone and has the host's Hex turn it into text, handed to [onText]. */
class HexDictationController(
    private val connection: Connection,
    private val onText: (String) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _ui = MutableStateFlow(HexUi())
    val ui: StateFlow<HexUi> = _ui.asStateFlow()
    private var recorder: WavRecorder? = null
    private var timer: Job? = null
    private var work: Job? = null
    private var statusJob: Job? = null

    /** The mic level, 0..1, while recording. */
    val levels: StateFlow<Float> get() = recorder?.level ?: IDLE_LEVEL

    fun startRecording(unavailable: String) {
        if (_ui.value.phase == HexPhase.Recording || _ui.value.phase == HexPhase.Transcribing) return
        val r = WavRecorder()
        if (!r.start()) {
            fail(unavailable)
            return
        }
        recorder = r
        _ui.update { it.copy(phase = HexPhase.Recording, elapsedSec = 0, error = null, needsSetup = false) }
        timer = scope.launch {
            while (true) {
                delay(1000)
                val n = _ui.value.elapsedSec + 1
                _ui.update { it.copy(elapsedSec = n) }
                if (n >= MAX_SECONDS) {
                    stopAndTranscribe()
                    break
                }
            }
        }
        if (_ui.value.status == null) refreshStatus()
    }

    fun stopAndTranscribe() {
        val r = recorder ?: return
        recorder = null
        timer?.cancel()
        _ui.update { it.copy(phase = HexPhase.Transcribing) }
        work = scope.launch {
            val answer = withContext(Dispatchers.IO) { connection.hexTranscribe(r.stop()) }
            when (val result = parseHexTranscribe(answer)) {
                is HexTranscribeResult.Ok ->
                    if (result.text.isEmpty()) fail(null) else {
                        _ui.update { it.copy(phase = HexPhase.Idle) }
                        onText(result.text)
                    }
                HexTranscribeResult.NoSpeech -> fail(null)
                HexTranscribeResult.NotInstalled -> {
                    _ui.update { it.copy(phase = HexPhase.Idle, needsSetup = true) }
                    refreshStatus()
                }
                is HexTranscribeResult.Failed -> fail(result.message)
            }
        }
    }

    /** Shows [message] (null: no speech) briefly in the bar, then returns to Idle. */
    private fun fail(message: String?) {
        _ui.update { it.copy(phase = HexPhase.Error, error = message) }
        work = scope.launch {
            delay(ERROR_SHOWN_MS)
            if (_ui.value.phase == HexPhase.Error) _ui.update { it.copy(phase = HexPhase.Idle, error = null) }
        }
    }

    fun cancel() {
        timer?.cancel()
        work?.cancel()
        recorder?.cancel()
        recorder = null
        _ui.update { it.copy(phase = HexPhase.Idle, error = null) }
    }

    fun setupHandled() = _ui.update { it.copy(needsSetup = false) }

    fun refreshStatus() {
        statusJob?.cancel()
        _ui.update { it.copy(loadingStatus = true) }
        statusJob = scope.launch {
            val status = parseHexStatus(connection.hexStatus())
            _ui.update { it.copy(loadingStatus = false, status = status.getOrNull() ?: it.status, installError = status.exceptionOrNull()?.message ?: it.installError) }
        }
    }

    fun selectModel(model: HexModel) {
        if (_ui.value.busyModelId != null) return
        _ui.update { it.copy(busyModelId = model.id, installError = null) }
        scope.launch {
            val answer = if (model.installed) connection.hexUseModel(model.id) else connection.hexInstallModel(model.id)
            val failure = parseHexOk(answer).exceptionOrNull()
            _ui.update { it.copy(busyModelId = null, installError = failure?.message) }
            refreshStatus()
        }
    }

    fun installHex() {
        if (_ui.value.installingHex) return
        _ui.update { it.copy(installingHex = true, installError = null) }
        scope.launch {
            val failure = parseHexInstall(connection.hexInstall()).exceptionOrNull()
            _ui.update { it.copy(installingHex = false, installError = failure?.message) }
            refreshStatus()
        }
    }

    /** Ends everything for good: the owner is leaving. */
    fun close() {
        cancel()
        scope.cancel()
    }

    private companion object {
        val IDLE_LEVEL: StateFlow<Float> = MutableStateFlow(0f)
    }
}
