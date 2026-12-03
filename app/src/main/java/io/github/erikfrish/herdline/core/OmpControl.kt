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
) {
    val key: String get() = "$provider/$id"
}

data class OmpModels(val current: OmpModel?, val thinking: String?, val levels: List<String>, val items: List<OmpModel>, val total: Int?)

data class OmpContext(val tokens: Long?, val contextWindow: Long?, val percent: Double?)

/** The control line's answers: `{ok:true,…}` or `{ok:false,reason}`. */
sealed interface OmpReply<out T> {
    data class Ok<T>(val value: T) : OmpReply<T>
    data class Refused(val reason: String) : OmpReply<Nothing>
}

object OmpControlJson {
    private fun JSONObject.long(key: String) = doubleOrNull(key)?.toLong()

    internal fun <T> reply(text: String?, read: (JSONObject) -> T): OmpReply<T> {
        val json = try { JSONObject(text ?: return OmpReply.Refused("no_answer")) } catch (e: org.json.JSONException) { return OmpReply.Refused("bad_answer") }
        if (json.optBoolean("ok") != true) return OmpReply.Refused(json.stringOrNull("reason") ?: "refused")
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
    private val send: suspend (op: String, extra: Map<String, Any>) -> String?,
    // Follow-ups outlive the sheet that started them.
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val _supported = MutableStateFlow<Boolean?>(null)
    private val _models = MutableStateFlow<OmpModels?>(null)
    private val _context = MutableStateFlow<OmpContext?>(null)
    private val _commands = MutableStateFlow<List<OmpCommand>>(emptyList())
    private val lock = Mutex()

    /** Null until the first answer; false for a pane with no control line. */
    val supported: StateFlow<Boolean?> = _supported
    val models: StateFlow<OmpModels?> = _models
    val context: StateFlow<OmpContext?> = _context
    val commands: StateFlow<List<OmpCommand>> = _commands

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

    /** Ends the follow-ups still running: the connection is closed. */
    fun close() = scope.cancel()

    fun reset() {
        _supported.value = null
        _models.value = null
        _context.value = null
        _commands.value = emptyList()
        _dialogs.value = emptyList()
        _asks.value = null
        _askCancel.value = false
        capsRead = false
    }

    fun clearDialogs() {
        _dialogs.value = emptyList()
    }

    /** Reads the waiting dialogs; a control line without the ask ops says so once and stops being asked. */
    suspend fun refreshDialogs() {
        lock.withLock {
            if (_asks.value == false) return@withLock
            when (val r = OmpAsk.dialogs(send("dialogs", emptyMap()))) {
                is OmpReply.Ok -> {
                    _asks.value = true
                    _dialogs.value = r.value
                    if (!capsRead) {
                        val caps = OmpControlJson.caps(send("caps", emptyMap()))
                        if (caps is OmpReply.Ok) {
                            capsRead = true
                            _askCancel.value = "ask_cancel" in caps.value
                        }
                    }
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

    private fun <T> take(reply: OmpReply<T>, use: (T) -> Unit) {
        when (reply) {
            is OmpReply.Ok -> {
                _supported.value = true
                use(reply.value)
            }
            is OmpReply.Refused -> if (reply.reason == "tsp" || reply.reason == "unsupported") _supported.value = false
        }
    }

    /** Reads the models and the context (and the commands when [commands]). Skips a pane known to have no line. */
    suspend fun refresh(commands: Boolean = false) {
        lock.withLock {
            if (_supported.value == false) return@withLock
            take(OmpControlJson.models(send("models", emptyMap()))) { _models.value = it }
            if (_supported.value != true) return@withLock
            take(OmpControlJson.context(send("context", emptyMap()))) { _context.value = it }
            if (commands) take(OmpControlJson.commands(send("commands", emptyMap()))) { _commands.value = it }
        }
    }

    /**
     * Picks [model]: the chip shows it at once, `set_model` follows, and the list is read again right after
     * and once more shortly later, in case OMP's current lags. A refusal puts the old model back.
     * Runs on its own scope, so closing the sheet does not cut it short.
     */
    fun pick(model: OmpModel) {
        val before = _models.value
        _models.value = before?.copy(current = model)
        scope.launch {
            val done = lock.withLock { OmpControlJson.ok(send("set_model", mapOf("provider" to model.provider, "model" to model.id))) is OmpReply.Ok }
            if (!done) {
                if (_models.value?.current == model) _models.value = _models.value?.copy(current = before?.current)
                return@launch
            }
            refresh()
            delay(600)
            refresh()
        }
    }

    /** Moves the thinking level one step along the model's levels. */
    suspend fun cycleThinking(): Boolean {
        val now = _models.value ?: return false
        val level = nextLevel(now.levels, now.thinking) ?: return false
        return lock.withLock {
            when (val r = OmpControlJson.thinking(send("set_thinking", mapOf("level" to level)))) {
                is OmpReply.Ok -> {
                    _models.value = _models.value?.copy(thinking = r.value ?: level)
                    true
                }
                is OmpReply.Refused -> false
            }
        }
    }
}
