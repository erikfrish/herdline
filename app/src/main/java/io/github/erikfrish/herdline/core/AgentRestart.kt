package io.github.erikfrish.herdline.core

import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Quits the OMP or Pi in [pane] and starts it again with its own command line, so it loads the
 * current Herdline hook. The core refuses unless the agent is OMP or Pi, idle or done, started from
 * a shell; a refusal fails as [HostError.Refused] with its reason code (`not_omp`, `busy`,
 * `unknown_command`, `launcher_started`, `did_not_exit`, `did_not_start`, `session_unknown`, `editor_not_empty`).
 * Waits on the host for up to about 30 seconds, off the caller's thread.
 */
suspend fun Connection.restartAgent(pane: String): Result<Boolean> = withContext(io) {
    val session = link()
    if (session == 0L) return@withContext Result.failure(notConnected())
    hostCall { link.restartAgent(session, pane) }.fold({ parseRestartReply(it) }, { Result.failure(it) })
}

/** Success holds whether the agent came back on a new session, its old one never written (`fresh`). */
internal fun parseRestartReply(reply: String): Result<Boolean> = hostCall {
    val json = JSONObject(reply)
    when (json.optString("outcome")) {
        "ok" -> json.optBoolean("fresh")
        "refused" -> throw refused(json.optString("reason").ifEmpty { "unreadable" })
        else -> throw unreadable()
    }
}
