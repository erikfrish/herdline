package io.github.erikfrish.herdline.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
    private fun JSONObject.str(key: String) = if (has(key) && !isNull(key)) optString(key) else null
    private fun JSONObject.long(key: String) = if (has(key) && !isNull(key)) optDouble(key).takeIf { !it.isNaN() }?.toLong() else null
    private fun JSONObject.dbl(key: String) = if (has(key) && !isNull(key)) optDouble(key).takeIf { !it.isNaN() } else null

    private fun <T> reply(text: String?, read: (JSONObject) -> T): OmpReply<T> {
        val json = try { JSONObject(text ?: return OmpReply.Refused("no_answer")) } catch (e: org.json.JSONException) { return OmpReply.Refused("bad_answer") }
        if (json.optBoolean("ok") != true) return OmpReply.Refused(json.str("reason") ?: "refused")
        return try { OmpReply.Ok(read(json)) } catch (e: org.json.JSONException) { OmpReply.Refused("bad_answer") }
    }

    private fun model(o: JSONObject): OmpModel {
        val cost = o.optJSONObject("cost")
        return OmpModel(
            provider = o.getString("provider"),
            id = o.getString("id"),
            name = o.str("name") ?: o.getString("id"),
            contextWindow = o.long("contextWindow"),
            reasoning = o.optBoolean("reasoning"),
            costIn = cost?.dbl("input"),
            costOut = cost?.dbl("output"),
        )
    }

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    fun commands(text: String?): OmpReply<List<OmpCommand>> = reply(text) { j ->
        j.getJSONArray("commands").objects().mapNotNull { o ->
            val name = o.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            OmpCommand(name, o.str("description").orEmpty(), o.str("source").orEmpty(), o.str("args"))
        }
    }

    fun models(text: String?): OmpReply<OmpModels> = reply(text) { j ->
        OmpModels(
            current = j.optJSONObject("current")?.let(::model),
            thinking = j.str("thinking"),
            levels = j.getJSONArray("levels").let { a -> (0 until a.length()).map { a.getString(it) } },
            items = j.getJSONArray("items").objects().map(::model),
            total = j.long("total")?.toInt(),
        )
    }

    fun context(text: String?): OmpReply<OmpContext?> = reply(text) { j ->
        j.optJSONObject("context")?.let { OmpContext(it.long("tokens"), it.long("contextWindow"), it.dbl("percent")) }
    }

    fun thinking(text: String?): OmpReply<String?> = reply(text) { it.str("thinking") }

    fun ok(text: String?): OmpReply<Unit> = reply(text) { }
}

/** The level after [current] in [levels], wrapping; the first when [current] is unknown. Null when there are none. */
fun nextLevel(levels: List<String>, current: String?): String? =
    if (levels.isEmpty()) null else levels[(levels.indexOf(current) + 1) % levels.size]

/**
 * An ordinary OMP's controls for one pane (model, thinking, context, slash commands) over
 * the ingress control line. [send] makes one blocking call (`op`, extra fields) and answers
 * the raw reply, or null where nothing can be sent. A pane the line says `tsp` or `unsupported`
 * for stays [supported] false until [reset].
 */
class OmpControl(private val send: (op: String, extra: Map<String, String>) -> String?) {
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

    /** What the field holds now, for the slash list over it. */
    val typed = MutableStateFlow("")

    /** Text a tap on the slash list puts into the field. */
    val inserts = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 1)

    fun reset() {
        _supported.value = null
        _models.value = null
        _context.value = null
        _commands.value = emptyList()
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
    suspend fun refresh(commands: Boolean = false) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (_supported.value == false) return@withLock
            take(OmpControlJson.models(send("models", emptyMap()))) { _models.value = it }
            if (_supported.value != true) return@withLock
            take(OmpControlJson.context(send("context", emptyMap()))) { _context.value = it }
            if (commands) take(OmpControlJson.commands(send("commands", emptyMap()))) { _commands.value = it }
        }
    }

    suspend fun setModel(model: OmpModel): Boolean {
        val done = withContext(Dispatchers.IO) {
            lock.withLock { OmpControlJson.ok(send("set_model", mapOf("provider" to model.provider, "model" to model.id))) is OmpReply.Ok }
        }
        if (done) refresh()
        return done
    }

    /** Moves the thinking level one step along the model's levels. */
    suspend fun cycleThinking(): Boolean {
        val now = _models.value ?: return false
        val level = nextLevel(now.levels, now.thinking) ?: return false
        return withContext(Dispatchers.IO) {
            lock.withLock {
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
}
