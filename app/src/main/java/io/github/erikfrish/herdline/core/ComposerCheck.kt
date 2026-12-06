package io.github.erikfrish.herdline.core

import io.github.erikfrish.herdline.core.json.stringOrNull
import org.json.JSONObject

/**
 * What the daemon state allows the composer to do with one pane, from the
 * native checks (`composer.rs`), recomputed on every frame and snapshot.
 */
data class ComposerCheck(
    val boot: String?,
    val paneExists: Boolean,
    val visible: Boolean,
    /** The program Herdr recognised in the pane; null for a plain terminal. */
    val agent: String?,
    val status: AgentStatus?,
    /** "omp", "terminal", or "other_agent". */
    val program: String,
    /** "empty", "draft", "unrecognized", or "not_applicable". */
    val editor: String,
    val insert: Gate,
    val send: Gate,
    /** Steer's paste gate; only while it is ok does the Steer action show. */
    val steer: Gate,
    /** Host editor admission for Chat, not the hidden Terminal viewport. */
    val chatSend: Gate = send,
    /** Steer's paste gate for Chat: the host checks alone, as [chatSend]. */
    val chatSteer: Gate = steer,
) {
    data class Gate(val ok: Boolean, val reason: String?)

    companion object {
        fun parse(json: String): ComposerCheck {
            val o = JSONObject(json)
            fun gate(key: String) = o.optJSONObject(key)?.let {
                Gate(it.optBoolean("ok"), it.stringOrNull("reason"))
            } ?: Gate(false, "not_connected")
            return ComposerCheck(
                boot = o.stringOrNull("boot"),
                paneExists = o.optBoolean("pane_exists"),
                visible = o.optBoolean("visible"),
                agent = o.stringOrNull("agent"),
                status = o.stringOrNull("status")?.let { AgentStatus.parse(it) },
                program = o.optString("program"),
                editor = o.optString("editor"),
                insert = gate("insert"),
                send = gate("send"),
                steer = gate("steer"),
                chatSend = gate("chat_send"),
                chatSteer = gate("chat_steer"),
            )
        }
    }
}
