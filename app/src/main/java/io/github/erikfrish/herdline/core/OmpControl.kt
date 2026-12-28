package io.github.erikfrish.herdline.core

import io.github.erikfrish.herdline.core.json.doubleOrNull
import io.github.erikfrish.herdline.core.json.objects
import io.github.erikfrish.herdline.core.json.stringOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** One slash command the OMP extension offers (a skill, a prompt, an extension command). */
data class OmpCommand(val name: String, val description: String, val source: String, val args: String?)

data class OmpModel(
    val provider: String,
    val id: String,
    val name: String,
    val contextWindow: Long?,
    val reasoning: Boolean,
    /** Price per million tokens in and out, null where unknown. */
    val costIn: Double?,
    val costOut: Double?,
    /** What OMP knows beyond the basics; absent from an older host. */
    val intelligence: Int? = null,
    /** Tokens per second, approximate. */
    val speed: Double? = null,
    val maxOutput: Long? = null,
    val vision: Boolean = false,
) {
    val key: String get() = "$provider/$id"
}

data class OmpModels(val current: OmpModel?, val thinking: String?, val levels: List<String>, val items: List<OmpModel>, val total: Int?)

data class OmpContext(val tokens: Long?, val contextWindow: Long?, val percent: Double?)

data class OmpLiveTranscript(val role: String, val text: String, val turn: Int, val final: Boolean)

/** [transcripts] are those after the `since` asked for, oldest first; [seq] is the host's latest transcript number. */
data class OmpLiveState(
    val active: Boolean,
    val phase: String?,
    val voice: String?,
    val transcript: OmpLiveTranscript?,
    val error: String?,
    val transcripts: List<OmpLiveTranscript> = emptyList(),
    val seq: Long = 0,
)

data class OmpLiveStart(val sdpAnswer: String, val voice: String?, val token: String?)

/** The control line's answers: `{ok:true,…}` or `{ok:false,reason}`. */
sealed interface OmpReply<out T> {
    data class Ok<T>(val value: T) : OmpReply<T>
    data class Refused(val reason: String, val detail: String? = null) : OmpReply<Nothing>
}

object OmpControlJson {
    private fun JSONObject.long(key: String) = doubleOrNull(key)?.toLong()

    internal fun <T> reply(text: String?, read: (JSONObject) -> T): OmpReply<T> {
        val json = try { JSONObject(text ?: return OmpReply.Refused("no_answer")) } catch (e: org.json.JSONException) { return OmpReply.Refused("bad_answer") }
        if (json.optBoolean("ok") != true) return OmpReply.Refused(json.stringOrNull("reason") ?: "refused", json.stringOrNull("detail"))
        return try { OmpReply.Ok(read(json)) } catch (e: org.json.JSONException) { OmpReply.Refused("bad_answer") }
    }

    private fun model(o: JSONObject): OmpModel {
        val cost = o.optJSONObject("cost")
        return OmpModel(
            provider = o.getString("provider"),
            id = o.getString("id"),
            name = o.stringOrNull("name") ?: o.getString("id"),
            contextWindow = o.long("contextWindow"),
            reasoning = o.optBoolean("reasoning"),
            costIn = cost?.doubleOrNull("input"),
            costOut = cost?.doubleOrNull("output"),
            intelligence = o.doubleOrNull("intelligence")?.toInt(),
            speed = o.doubleOrNull("speed"),
            maxOutput = o.long("maxOutput"),
            vision = o.optJSONArray("input")?.let { a -> (0 until a.length()).any { a.optString(it) == "image" } } ?: o.optBoolean("vision"),
        )
    }

    fun commands(text: String?): OmpReply<List<OmpCommand>> = reply(text) { j ->
        j.getJSONArray("commands").objects().mapNotNull { o ->
            val name = o.stringOrNull("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            OmpCommand(name, o.stringOrNull("description").orEmpty(), o.stringOrNull("source").orEmpty(), o.stringOrNull("args"))
        }
    }

    fun models(text: String?): OmpReply<OmpModels> = reply(text) { j ->
        OmpModels(
            current = j.optJSONObject("current")?.let(::model),
            thinking = j.stringOrNull("thinking"),
            levels = j.getJSONArray("levels").let { a -> (0 until a.length()).map { a.getString(it) } },
            items = j.getJSONArray("items").objects().map(::model),
            total = j.long("total")?.toInt(),
        )
    }

    fun context(text: String?): OmpReply<OmpContext?> = reply(text) { j ->
        j.optJSONObject("context")?.let { OmpContext(it.long("tokens"), it.long("contextWindow"), it.doubleOrNull("percent")) }
    }

    fun thinking(text: String?): OmpReply<String?> = reply(text) { it.stringOrNull("thinking") }

    fun ok(text: String?): OmpReply<Unit> = reply(text) { }

    fun liveStart(text: String?): OmpReply<OmpLiveStart> = reply(text) { j ->
        OmpLiveStart(j.getString("sdpAnswer"), j.stringOrNull("voice"), j.stringOrNull("token"))
    }

    private fun transcript(it: JSONObject) = OmpLiveTranscript(it.getString("role"), it.getString("text"), it.optInt("turn"), it.optBoolean("final"))

    fun liveState(text: String?): OmpReply<OmpLiveState> = reply(text) { j ->
        val l = j.getJSONObject("live")
        OmpLiveState(
            active = l.optBoolean("active"),
            phase = l.stringOrNull("phase"),
            voice = l.stringOrNull("voice"),
            transcript = l.optJSONObject("transcript")?.let(::transcript),
            error = l.stringOrNull("error"),
            transcripts = l.optJSONArray("transcripts")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::transcript) } }.orEmpty(),
            seq = l.optLong("seq"),
        )
    }

    /** The control caps the extension lists now. */
    fun caps(text: String?): OmpReply<Set<String>> = reply(text) { j ->
        j.getJSONArray("caps").let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotEmpty) }.toSet() }
    }
}

/** The level after [current] in [levels], wrapping; the first when [current] is unknown. Null when there are none. */
fun nextLevel(levels: List<String>, current: String?): String? =
    if (levels.isEmpty()) null else levels[(levels.indexOf(current) + 1) % levels.size]

/**
 * An ordinary OMP's controls for one pane (model, thinking, context, slash commands) over
 * the ingress control line. [send] makes one call (`op`, extra fields), waiting on the host off the caller's thread,
 * and answers the raw reply, or null where nothing can be sent. A pane the line says `tsp` or `unsupported`
 * for stays [supported] false until [reset].
 */
class OmpControl(
    send: suspend (op: String, extra: Map<String, Any>) -> String?,
    // Follow-ups outlive the sheet that started them.
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : ModelControl(send, scope) {

    private val _dialogs = MutableStateFlow<List<AskDialog>>(emptyList())
    private val _asks = MutableStateFlow<Boolean?>(null)

    /** The `ask` dialogs waiting for an answer, as the last read found them. */
    val dialogs: StateFlow<List<AskDialog>> = _dialogs

    /** Whether the extension answers asks at all: null until asked once. */
    val asksSupported: StateFlow<Boolean?> = _asks

    private val _askCancel = MutableStateFlow(false)

    /** Whether the extension can close an ask as Esc does (its `ask_cancel` cap). */
    val canCancelAsk: StateFlow<Boolean> = _askCancel
    private var capsRead = false
    private val _liveSupported = MutableStateFlow<Boolean?>(null)

    /** Whether this OMP can start Live voice (its `live_start` cap): null until caps are read. */
    val liveSupported: StateFlow<Boolean?> = _liveSupported

    /** Reads the caps once; a failed read leaves everything as it was. */
    private suspend fun readCaps() {
        if (capsRead) return
        val caps = OmpControlJson.caps(send("caps", emptyMap()))
        if (caps is OmpReply.Ok) {
            capsRead = true
            _askCancel.value = "ask_cancel" in caps.value
            _liveSupported.value = "live_start" in caps.value
            _rewindSupported.value = "rewind" in caps.value
        }
    }

    /** Starts Live voice with the phone's SDP offer. Not under [lock]: signaling is slow and must not block the other calls. */
    suspend fun liveStart(sdpOffer: String, voice: String? = null, token: String? = null): OmpReply<OmpLiveStart> =
        OmpControlJson.liveStart(send("live_start", buildMap { put("sdpOffer", sdpOffer); if (voice != null) put("voice", voice); if (token != null) put("token", token) }))

    /** Ends Live; with [token] only the session that token names, so a late stop never kills a newer one. */
    suspend fun liveStop(token: String? = null): OmpReply<Unit> =
        OmpControlJson.ok(send("live_stop", if (token != null) mapOf("token" to token) else emptyMap()))

    suspend fun liveState(since: Long? = null): OmpReply<OmpLiveState> =
        OmpControlJson.liveState(send("live_state", if (since != null) mapOf("since" to since) else emptyMap()))

    override fun reset() {
        super.reset()
        _dialogs.value = emptyList()
        _asks.value = null
        _askCancel.value = false
        _liveSupported.value = null
        capsRead = false
    }

    fun clearDialogs() {
        _dialogs.value = emptyList()
    }

    /**
     * Lets the asks be read again after an "unsupported" that may only have meant the endpoint was not up yet. Waits
     * out a read under way, whose late refusal would otherwise stick.
     */
    suspend fun recheckAsks() = lock.withLock {
        if (_asks.value == false) _asks.value = null
    }

    /** Reads the waiting dialogs; a control line without the ask ops says so once and stops being asked. */
    suspend fun refreshDialogs() {
        lock.withLock {
            if (_asks.value == false) return@withLock
            when (val r = OmpAsk.dialogs(send("dialogs", emptyMap()))) {
                is OmpReply.Ok -> {
                    _asks.value = true
                    _dialogs.value = r.value
                    readCaps()
                }
                is OmpReply.Refused -> if (r.reason == "unsupported") {
                    _asks.value = false
                    _dialogs.value = emptyList()
                }
            }
        }
    }

    /** Answers [dialog]; null when OMP took it, else the refusal's reason (`gone`, `bad_answer`, `uncertain`, …). */
    suspend fun answer(dialog: String, answers: JSONArray): String? {
        val r = lock.withLock { OmpControlJson.ok(send("answer", mapOf("dialog" to dialog, "answers" to answers))) }
        return if (r is OmpReply.Refused) r.reason else null
    }

    /** Closes [dialog] as Esc does in the terminal; null when OMP took it, else the refusal's reason. */
    suspend fun cancelAsk(dialog: String): String? {
        val r = lock.withLock { OmpControlJson.ok(send("cancel", mapOf("dialog" to dialog))) }
        return if (r is OmpReply.Refused) r.reason else null
    }

    /** Reads the models and the context (and the commands when [commands]). Skips a pane known to have no line. */
    override suspend fun refresh(commands: Boolean) {
        lock.withLock {
            if (_supported.value == false) return@withLock
            take(OmpControlJson.models(send("models", emptyMap()))) { _models.value = it }
            if (_supported.value != true) return@withLock
            take(OmpControlJson.context(send("context", emptyMap()))) { _context.value = it }
            readCaps()
            if (commands) take(OmpControlJson.commands(send("commands", emptyMap()))) { _commands.value = it }
        }
    }
}
