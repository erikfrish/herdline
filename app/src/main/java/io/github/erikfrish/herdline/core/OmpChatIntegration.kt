package io.github.erikfrish.herdline.core

import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/**
 * The Chat integration in OMP's own extension discovery on the host, from
 * [Native.ompChatIntegration]. [path] is the folder the host uses, when it
 * got that far; [message] is the host's exact error, set only for [State.Error].
 */
data class OmpChatIntegration(
    val state: State,
    val path: String?,
    val files: List<String>,
    val message: String?,
) {
    enum class State { Absent, Installed, Outdated, Error }

    /** What the user asked the host for. */
    enum class Action(val wire: String) { Status("status"), Install("install"), Uninstall("uninstall") }

    companion object {
        fun parse(json: String): OmpChatIntegration = JSONObject(json).let { reply ->
            val state = when (val word = reply.getString("state")) {
                "absent" -> State.Absent
                "installed" -> State.Installed
                "outdated" -> State.Outdated
                "error", "disabled" -> State.Error
                else -> throw JSONException("unknown state $word")
            }
            val files = reply.optJSONArray("files")
            OmpChatIntegration(
                state = state,
                path = if (reply.isNull("path")) null else reply.getString("path"),
                files = files?.let { array -> List(array.length()) { array.getString(it) } }.orEmpty(),
                message = if (reply.isNull("message")) null else reply.getString("message"),
            )
        }
    }
}

/**
 * Runs [action] on the connected host. Status is a read; install and
 * uninstall run only because the user asked. A running OMP is not changed:
 * it loads the integration at its next start. Waits on the host off the
 * caller's thread. A failure to reach the host is a [Result.failure],
 * never taken for [OmpChatIntegration.State.Absent]. With [pi] it is the
 * integration in Pi's own extension discovery (`~/.pi/agent/extensions`).
 */
suspend fun Connection.ompChatIntegration(action: OmpChatIntegration.Action, pi: Boolean = false): Result<OmpChatIntegration> = withContext(io) {
    val session = link()
    if (session == 0L) return@withContext Result.failure(notConnected())
    hostCall { OmpChatIntegration.parse(link.ompChatIntegration(session, if (pi) "pi:${action.wire}" else action.wire)) }
}

/**
 * The Claude Code hook on the host that answers Claude's permission prompts and questions from the
 * phone (`~/.claude`), as [Connection.ompChatIntegration] does for OMP: the same reply shape. Status is a
 * read; install and uninstall run only because the user asked. Never taken for absent on a failure.
 */
suspend fun Connection.claudeChatIntegration(action: OmpChatIntegration.Action): Result<OmpChatIntegration> = withContext(io) {
    val session = link()
    if (session == 0L) return@withContext Result.failure(notConnected())
    hostCall { OmpChatIntegration.parse(link.claudeChatIntegration(session, action.wire)) }
}

/**
 * Herdline's Gemini launcher and session hook on the host, which bind a Gemini pane to its session for Chat:
 * same reply shape and rules as [Connection.claudeChatIntegration]. A Gemini already running loads them at its next start.
 */
suspend fun Connection.geminiChatIntegration(action: OmpChatIntegration.Action): Result<OmpChatIntegration> = withContext(io) {
    val session = link()
    if (session == 0L) return@withContext Result.failure(notConnected())
    hostCall { OmpChatIntegration.parse(link.geminiChatIntegration(session, action.wire)) }
}
