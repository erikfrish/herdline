package io.github.erikfrish.herdline.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** One [command] Chat runs for the agent in [pane], in a terminal of its own on the host. [title] names it. */
class ShellRun internal constructor(val pane: String, val command: String, val title: String) {
    internal val shown = MutableStateFlow(RunOutput(0, "", midLine = false, ended = false, exit = null))
    val output: StateFlow<RunOutput> = shown

    /** The core's id; 0 until the host opened a terminal for it. Guarded by this. */
    internal var id = 0L

    /** Stopped, or put away, before the host answered. Guarded by this. */
    internal var stopped = false
}

/** What a run shows at revision [rev]. [midLine]: the cursor stands after text, as at a prompt. */
data class RunOutput(
    val rev: Long,
    val text: String,
    val midLine: Boolean,
    val ended: Boolean,
    val exit: Int?,
    val styles: List<AnsiSpan> = emptyList(),
) {
    companion object {
        fun parse(json: String): RunOutput = JSONObject(json).run {
            val (text, styles) = ansiText(getString("text"))
            RunOutput(
                getLong("rev"), text, getBoolean("mid_line"), getBoolean("ended"),
                // A status is a u32 on the wire.
                if (isNull("exit")) null else getLong("exit").toInt(),
                styles,
            )
        }
    }
}

/** A quiet command's output is asked for again this often; a poll no one waits for any more ends by then. */
private const val POLL_MS = 5_000L

/** The runs of one [connection]. They end with its link; what they printed stays until it is put away. */
class ShellRuns internal constructor(private val connection: Connection) {
    private val scope = CoroutineScope(SupervisorJob() + connection.io)
    private val _held = MutableStateFlow<List<ShellRun>>(emptyList())
    val held: StateFlow<List<ShellRun>> = _held

    /** Runs [command]; it is [held] at once, before the host answers, and gone again if the host takes none. */
    suspend fun start(pane: String, command: String, title: String, cwd: String?, cols: Int): Result<Unit> {
        val run = ShellRun(pane, command, title)
        _held.getAndUpdate { held -> held.filterNot { it.replacedBy(run) } + run }.filter { it.replacedBy(run) }.forEach(::release)
        return withContext(connection.io) {
            val session = connection.live()
            val request = JSONObject().put("command", command).put("cwd", cwd ?: JSONObject.NULL).put("cols", cols)
            val started = if (session == 0L) Result.failure(notConnected()) else hostCall { connection.link.runStart(session, request.toString()) }
            started.onFailure { _held.update { it - run } }.map { id ->
                synchronized(run) {
                    run.id = id
                    if (run.stopped) connection.link.runStop(id)
                }
                // Put away meanwhile: nobody is left to close it.
                if (run in _held.value) {
                    scope.launch { follow(run) }
                    Unit
                } else release(run)
            }
        }
    }

    private fun ShellRun.replacedBy(next: ShellRun) = pane == next.pane && command == next.command

    private suspend fun follow(run: ShellRun) {
        while (!run.shown.value.ended) {
            // The core forgot the run: nothing more will come.
            run.shown.value = hostCall { RunOutput.parse(connection.link.runPoll(run.id, run.shown.value.rev, POLL_MS)) }
                .getOrElse { run.shown.value.copy(ended = true) }
        }
    }

    /** Enters [line] in [run]'s terminal. */
    suspend fun enter(run: ShellRun, line: String): Result<Unit> = withContext(connection.io) {
        hostCall { connection.link.runInput(run.id, line + "\n") }
    }

    fun stop(run: ShellRun) = synchronized(run) {
        run.stopped = true
        if (run.id != 0L) connection.link.runStop(run.id)
    }

    /** Ends [run] if it still runs, and forgets what it printed. */
    fun close(run: ShellRun) {
        _held.update { it - run }
        release(run)
    }

    private fun release(run: ShellRun) = synchronized(run) {
        run.stopped = true
        if (run.id != 0L) connection.link.runClose(run.id)
    }

    internal fun clear() {
        scope.cancel()
        _held.getAndUpdate { emptyList() }.forEach(::release)
    }
}
