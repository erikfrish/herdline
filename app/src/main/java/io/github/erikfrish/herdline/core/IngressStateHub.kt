package io.github.erikfrish.herdline.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The one poll of an OMP pane's endpoint state: Chat's turn state, its dialogs' live state and the
 * composer's queue all read from [reading] instead of each opening its own exec channel.
 * It reads only while someone [hold]s it, at the quickest pace any holder asks for.
 */
internal class IngressStateHub(
    private val scope: CoroutineScope,
    private val read: suspend (Connection.ComposerTarget) -> Result<IngressProbe>,
) {
    /** One answer: [probe] is null where the read failed. [seq] numbers the read by when it began. */
    data class Reading(val target: Connection.ComposerTarget, val probe: IngressProbe?, val askedWorking: Boolean, val seq: Long)

    private class Hold(val target: Connection.ComposerTarget, val working: () -> Boolean, val pace: (IngressProbe?, Int) -> Long) {
        var reads = 0
    }

    private val state = MutableStateFlow<Reading?>(null)
    val reading: StateFlow<Reading?> = state

    /** How many reads have begun; a [Reading] whose seq is above the value seen at some moment began after it. */
    @Volatile
    var started = 0L
        private set

    private val lock = Any()
    private val holds = ArrayList<Hold>()
    private var job: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Reads again at once instead of at the next poll. */
    fun refreshNow() {
        wake.trySend(Unit)
    }

    /**
     * Keeps the poll going while this call is suspended; [pace] says how long to wait after the n-th
     * read (given the last probe), [working] is Herdr's status as it stands when a read begins.
     */
    suspend fun hold(target: Connection.ComposerTarget, working: () -> Boolean = { false }, pace: (IngressProbe?, Int) -> Long): Nothing {
        val mine = Hold(target, working, pace)
        synchronized(lock) {
            if (state.value?.target?.instance != target.instance) state.value = null
            holds.add(mine)
            if (job == null) job = scope.launch { poll() } else refreshNow()
        }
        try {
            awaitCancellation()
        } finally {
            synchronized(lock) {
                holds.remove(mine)
                if (holds.isEmpty()) {
                    job?.cancel()
                    job = null
                }
            }
        }
    }

    private suspend fun poll() {
        while (true) {
            val (target, asked) = synchronized(lock) { holds.lastOrNull()?.let { it.target to holds.any { h -> h.working() } } } ?: return
            val seq = ++started
            val probe = read(target).getOrNull()
            state.value = Reading(target, probe, asked, seq)
            val wait = synchronized(lock) { holds.minOfOrNull { it.pace(probe, ++it.reads) } } ?: return
            withTimeoutOrNull(wait) { wake.receive() }
        }
    }
}
