package io.github.erikfrish.herdline.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * What Chat's model controls need of any agent that has them: the models and the current one, the
 * effort levels and the current one, the context in use, and the changes. OMP answers them over its
 * ingress control line, OpenCode and Kilo through their own server (see [ServerAgentControl]); the
 * composer's model chip, the picker and the meter draw from this alone.
 */
interface AgentControl {
    /** Null until the first answer; false for a pane with no such controls. */
    val supported: StateFlow<Boolean?>

    /** The models, the current one, and the effort [OmpModels.levels] with the current [OmpModels.thinking]. */
    val models: StateFlow<OmpModels?>

    /** The tokens in use and the window they fill, from the agent's own numbers. */
    val context: StateFlow<OmpContext?>

    /** Reads the models and the context again. */
    suspend fun refresh(commands: Boolean = false)

    /** Picks [model]; a refusal puts the old one back. */
    fun pick(model: OmpModel)

    /** Sets the effort to one of the current model's [OmpModels.levels]; true when the agent took it. */
    suspend fun setEffort(level: String): Boolean

    /** Moves the effort one step along the levels; false when there is none to move to or it was refused. */
    suspend fun cycleThinking(): Boolean

    /** Whether this session advertises the `rewind` control op (false until verified). */
    val rewindSupported: StateFlow<Boolean>

    /** Rewinds the session to just before the user message [entryId]; null on success, else the refusal reason. */
    suspend fun rewind(entryId: String): String?

    fun reset()

    fun close()
}

/**
 * The part of an [AgentControl] every agent shares: one call per op over [send] (`op`, extra fields),
 * waiting on the host off the caller's thread, answering the raw reply or null where nothing can be sent.
 * A pane the line says `tsp` or `unsupported` for stays [supported] false until [reset].
 */
abstract class ModelControl(
    protected val send: suspend (op: String, extra: Map<String, Any>) -> String?,
    // Follow-ups outlive the sheet that started them.
    protected val scope: CoroutineScope,
) : AgentControl {
    protected val _supported = MutableStateFlow<Boolean?>(null)
    protected val _models = MutableStateFlow<OmpModels?>(null)
    protected val _context = MutableStateFlow<OmpContext?>(null)
    protected val lock = Mutex()
    internal val rejectedPicks = kotlinx.coroutines.flow.MutableSharedFlow<OmpModel>(extraBufferCapacity = 1)

    protected val _commands = MutableStateFlow<List<OmpCommand>>(emptyList())
    val commands: StateFlow<List<OmpCommand>> = _commands

    protected val _rewindSupported = MutableStateFlow(false)
    override val rewindSupported: StateFlow<Boolean> = _rewindSupported

    override val supported: StateFlow<Boolean?> = _supported
    override val models: StateFlow<OmpModels?> = _models
    override val context: StateFlow<OmpContext?> = _context

    /** Ends the follow-ups still running: the connection is closed. */
    override fun close() = scope.cancel()

    override fun reset() {
        _supported.value = null
        _models.value = null
        _context.value = null
        _commands.value = emptyList()
        _rewindSupported.value = false
    }

    override suspend fun rewind(entryId: String): String? = lock.withLock {
        when (val r = OmpControlJson.ok(send("rewind", mapOf("entry" to entryId)))) {
            is OmpReply.Ok -> null
            is OmpReply.Refused -> r.reason
        }
    }

    protected fun <T> take(reply: OmpReply<T>, use: (T) -> Unit) {
        when (reply) {
            is OmpReply.Ok -> {
                _supported.value = true
                use(reply.value)
            }
            is OmpReply.Refused -> if (reply.reason == "tsp" || reply.reason == "unsupported") _supported.value = false
        }
    }

    /**
     * Picks [model]: the chip shows it at once, `set_model` follows, and the list is read again right after
     * and once more shortly later, in case the agent's current lags. A refusal puts the old model back.
     * Runs on its own scope, so closing the sheet does not cut it short.
     */
    override fun pick(model: OmpModel) {
        val before = _models.value
        _models.value = before?.copy(current = model)
        scope.launch {
            val done = lock.withLock { OmpControlJson.ok(send("set_model", mapOf("provider" to model.provider, "model" to model.id))) is OmpReply.Ok }
            if (!done) {
                if (_models.value?.current == model) {
                    _models.value = _models.value?.copy(current = before?.current)
                    rejectedPicks.tryEmit(model)
                }
                return@launch
            }
            refresh()
            delay(600)
            refresh()
        }
    }

    override suspend fun setEffort(level: String): Boolean = lock.withLock {
        when (val r = OmpControlJson.thinking(send("set_thinking", mapOf("level" to level)))) {
            is OmpReply.Ok -> {
                _models.value = _models.value?.copy(thinking = r.value ?: level)
                true
            }
            is OmpReply.Refused -> false
        }
    }

    override suspend fun cycleThinking(): Boolean {
        val now = _models.value ?: return false
        val level = nextLevel(now.levels, now.thinking) ?: return false
        return setEffort(level)
    }
}

/** The native core's reason for a Codex that is not on the shared app-server (`codex_not_attached`). */
private const val NOT_ATTACHED = "codex_not_attached"

/**
 * OpenCode's, Kilo's and a shared-server Codex's model controls for one pane, over the control script of their own
 * server (`models`, `set_model`, `set_thinking`, `context`). Their asks and permissions are ordinary Chat
 * dialogs, so there is nothing of OMP's slash commands or ask line here. The effort is the model's
 * variant; its first level, `default`, is none. Kilo keeps a pick on the host and sends it with the
 * next prompt, which the chip already shows.
 */
class ServerAgentControl(
    send: suspend (op: String, extra: Map<String, Any>) -> String?,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : ModelControl(send, scope) {
    private val _notAttached = MutableStateFlow(false)
    private var capsRead = false

    /**
     * A Codex whose TUI is not attached to the shared app-server (started by hand, not `codex --remote`):
     * nothing here reaches it, and Chat says once that Herdline's New tab starts one that is controllable.
     */
    val notAttached: StateFlow<Boolean> = _notAttached

    override fun reset() {
        super.reset()
        _notAttached.value = false
        capsRead = false
    }

    override suspend fun refresh(commands: Boolean) {
        lock.withLock {
            if (_supported.value == false) return@withLock
            val models = OmpControlJson.models(send("models", emptyMap()))
            _notAttached.value = models is OmpReply.Refused && models.reason == NOT_ATTACHED
            take(models) { _models.value = it }
            if (_supported.value != true) return@withLock
            take(OmpControlJson.context(send("context", emptyMap()))) { _context.value = it }
            if (!capsRead) {
                val caps = OmpControlJson.caps(send("caps", emptyMap()))
                if (caps is OmpReply.Ok) {
                    capsRead = true
                    _rewindSupported.value = "rewind" in caps.value
                }
            }
            if (commands) {
                val cmdReply = OmpControlJson.commands(send("commands", emptyMap()))
                if (cmdReply is OmpReply.Ok) _commands.value = cmdReply.value
            }
        }
    }
}
