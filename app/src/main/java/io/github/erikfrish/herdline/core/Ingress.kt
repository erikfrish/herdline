package io.github.erikfrish.herdline.core

import org.json.JSONArray
import io.github.erikfrish.herdline.core.json.jsonReply
import io.github.erikfrish.herdline.core.json.nonEmptyOrNull
import org.json.JSONException
import org.json.JSONObject

/*
 * Chat's direct line to an OMP instance through the `herdline-ingress`
 * extension (host/omp/herdline-ingress.ts, docs/decisions.md). The native
 * core finds the endpoint on the host and speaks its wire; this file reads
 * the core's answers. One rule runs through all of it: only [IngressSend.Absent]
 * (this instance has no endpoint, known before anything was sent) lets the
 * caller fall back to typing into the pane. An endpoint that is there and
 * cannot be used refuses, and once a request may have reached it, doubt is
 * [IngressSend.Uncertain]: nothing is sent again.
 */

/** One entry waiting in OMP's queue; [requestId] is null for one the desktop queued. */
data class IngressQueued(val requestId: String?, val text: String, val queue: String) {
    val steering: Boolean get() = queue == QUEUE_STEERING
}

/**
 * One live child of a `task` call the endpoint's state carries: the
 * `tool_result` `subagents[]` wire shape (bounded 64) plus [parentCallId],
 * the id of the `task` tool call that spawned it. An older extension that
 * sends no `subagents` simply has none; nothing is invented.
 */
data class IngressSubagent(val parentCallId: String?, val child: TranscriptSubagent)

/** One running background job (bash/eval/watcher) reported by OMP's `getAsyncJobSnapshot()`. */
data class IngressJob(
    val id: String,
    val type: String,
    val status: String,
    val label: String,
    val intent: String? = null,
    val caption: String? = null,
    val startTime: Long = 0L,
    val endTime: Long? = null,
)

/** OMP's queue as the extension reports it, and whether the agent is idle. */
data class IngressState(
    val idle: Boolean,
    val queued: List<IngressQueued>,
    val subagents: List<IngressSubagent> = emptyList(),
    val jobs: List<IngressJob> = emptyList(),
)

/** One session this one started, as its program's server lists it (Kilo, OpenCode): its id and title, no state claimed. */
data class IngressChild(val id: String, val title: String)

/** The sessions listed, and [more] when the server holds others beyond them. */
data class IngressChildren(val sessions: List<IngressChild>, val more: Boolean)

/** The open dialogs' snapshot as given, and [more] when the server holds others beyond them (OpenCode, Kilo). */
class IngressDialogs(val dialogs: JSONArray, val more: Boolean)

/** What one send through the endpoint amounts to. */
sealed interface IngressSend {
    /** This instance publishes no endpoint: nothing was sent, and the pane route may be used. */
    data object Absent : IngressSend

    /** OMP holds the request durably: queued, admitted as the prompt, or an earlier send of it was. */
    data class Accepted(val id: String, val outcome: String, val state: IngressState?) : IngressSend

    /**
     * Nothing was queued. [reason] is the extension's or the native core's
     * word; an endpoint that exists and could not be used is
     * [REASON_UNSUPPORTED] or [REASON_UNUSABLE] with the core's [detail].
     */
    data class Refused(val reason: String, val state: IngressState? = null, val detail: String? = null) : IngressSend

    /** The request may have reached OMP and no answer said so: keep the draft, never resend, check [id]. */
    data class Uncertain(val id: String) : IngressSend
}

/** Whether Chat can see this instance's queue, and what it holds. */
sealed interface IngressProbe {
    data object Absent : IngressProbe
    data class Unsupported(val missing: List<String>) : IngressProbe
    data class Unusable(val reason: String) : IngressProbe

    /** [basic] is set when the agent lacks the queue and dialog hooks: only what it lists is offered. */
    data class Live(val state: IngressState, val basic: BasicEndpoint? = null) : IngressProbe
}

/** What an endpoint on the basic profile (no queue or dialog hooks) lists in its sidecar. */
data class BasicEndpoint(val caps: Set<String>, val ops: Set<String>) {
    /** It steers a running turn only where it says it does. */
    val steers: Boolean get() = "steer_basic" in caps

    /** It stops a turn only where it lists an abort. */
    val stops: Boolean get() = "abort" in ops
}

const val QUEUE_STEERING = "steering"
const val QUEUE_FOLLOW_UP = "followUp"
const val REASON_UNSUPPORTED = "endpoint_unsupported"
const val REASON_UNUSABLE = "endpoint_unusable"

internal fun ingressRequest(op: String, target: Connection.ComposerTarget, id: String): JSONObject = JSONObject()
    .put("op", op)
    .put("node", target.nodeId)
    .put("session", target.session)
    .put("boot", target.boot)
    .put("pane", target.pane)
    .put("agent", target.agent ?: JSONObject.NULL)
    .put("instance", requireNotNull(target.instance).toJson())
    .put("id", id)

/**
 * What an ingress send [call] that was made amounts to. Only a refusal with
 * its reason and a reply that no endpoint is there or usable say nothing
 * left; a call that throws or cannot be read may follow a request that
 * reached the socket, so it is uncertain.
 */
internal fun ingressSendOutcome(id: String, call: () -> String): IngressSend {
    val reply = jsonReply(call) ?: return IngressSend.Uncertain(id)
    val reason = reply.optString("reason")
    return when (reply.optString("endpoint")) {
        // The native core refused before looking for the endpoint.
        "" -> if (reply.optString("outcome") == "refused" && reason.isNotEmpty()) {
            IngressSend.Refused(reason)
        } else {
            IngressSend.Uncertain(id)
        }
        "absent" -> IngressSend.Absent
        "unsupported" -> IngressSend.Refused(REASON_UNSUPPORTED, detail = missing(reply).joinToString(", "))
        "unusable" -> IngressSend.Refused(REASON_UNUSABLE, detail = reason.ifEmpty { null })
        "live" -> liveOutcome(id, reply)
        else -> IngressSend.Uncertain(id)
    }
}

/**
 * What a status check of request [id] says. A check sends nothing, so a
 * check that fails, or an endpoint gone meanwhile, leaves the request as it
 * was: a failure, never a refusal.
 */
internal fun ingressStatusOutcome(id: String, call: () -> String): Result<IngressSend> {
    val reply = jsonReply(call) ?: return Result.failure(unreadable())
    return when (val endpoint = reply.optString("endpoint")) {
        "live" -> Result.success(liveOutcome(id, reply))
        else -> Result.failure(refused("endpoint_${endpoint.ifEmpty { "unknown" }}"))
    }
}

internal fun ingressProbe(call: () -> String): Result<IngressProbe> {
    val reply = jsonReply(call) ?: return Result.failure(unreadable())
    return when (reply.optString("endpoint")) {
        "absent" -> Result.success(IngressProbe.Absent)
        "unsupported" -> Result.success(IngressProbe.Unsupported(missing(reply)))
        "unusable" -> Result.success(IngressProbe.Unusable(reply.optString("reason").ifEmpty { "unknown" }))
        "live" -> parseIngressState(reply.optJSONObject("state"))
            ?.let { Result.success(IngressProbe.Live(it, parseBasic(reply.optJSONObject("basic")))) }
            ?: Result.failure(unreadable())
        else -> Result.failure(unreadable())
    }
}

internal fun ingressWithdrawn(call: () -> String): Result<Boolean> {
    val reply = jsonReply(call) ?: return Result.failure(unreadable())
    if (reply.optString("endpoint") != "live" || !reply.has("withdrawn")) {
        return Result.failure(refused("not_withdrawn"))
    }
    return Result.success(reply.optBoolean("withdrawn"))
}

/** Whether queued entry was steered into the running turn; false when it had left the queue. Anything less fails. */
internal fun ingressPromoted(call: () -> String): Result<Boolean> {
    val reply = jsonReply(call) ?: return Result.failure(unreadable())
    val promoted = reply.opt("promoted")
    if (reply.optString("endpoint") != "live" || promoted !is Boolean) {
        return Result.failure(refused("not_promoted"))
    }
    return Result.success(promoted)
}

internal fun ingressDialogsOutcome(call: () -> String): Result<IngressDialogs> {
    val reply = jsonReply(call) ?: return Result.failure(unreadable())
    val dialogs = reply.optJSONArray("dialogs")
    if (reply.optString("endpoint") != "live" || dialogs == null) {
        return Result.failure(refused("endpoint_${reply.optString("endpoint").ifEmpty { "unknown" }}"))
    }
    return Result.success(IngressDialogs(dialogs, reply.optBoolean("more", false)))
}

/** The sessions [IngressClient.children] listed; anything but a live list fails. */
internal fun ingressChildrenOutcome(call: () -> String): Result<IngressChildren> {
    val reply = jsonReply(call) ?: return Result.failure(unreadable())
    val children = reply.optJSONArray("children")
    if (reply.optString("endpoint") != "live" || children == null) {
        return Result.failure(refused("endpoint_${reply.optString("endpoint").ifEmpty { "unknown" }}"))
    }
    return try {
        val sessions = (0 until children.length()).map { children.getJSONObject(it).let { c -> IngressChild(c.getString("id"), c.getString("title")) } }
        Result.success(IngressChildren(sessions, reply.optBoolean("more", false)))
    } catch (error: JSONException) {
        Result.failure(unreadable(error))
    }
}

/**
 * Whether the program's server is missing: `unusable: needs_server` is
 * true, a live answer false. Any other answer says nothing either way and
 * fails, so the card keeps its claim rather than guess.
 */
internal fun ingressNeedsServerOutcome(call: () -> String): Result<Boolean> {
    val reply = jsonReply(call) ?: return Result.failure(unreadable())
    return when (val endpoint = reply.optString("endpoint")) {
        "live" -> Result.success(false)
        "unusable" -> if (reply.optString("reason") == "needs_server") Result.success(true) else Result.failure(refused("unusable"))
        else -> Result.failure(refused("endpoint_${endpoint.ifEmpty { "unknown" }}"))
    }
}

/** OMP's results for a dialog submit; only these say what became of the answer. */
private val SUBMIT_RESULTS = setOf("submitted", "not_open", "invalid", "kind_mismatch")

/** A question another client answered first: `not_open` with `settled: answered`. */
internal const val DIALOG_ANSWERED_ELSEWHERE = "answered"

internal fun ingressSubmitOutcome(dialogId: String, call: () -> String): Result<String> = dialogOutcome(dialogId, SUBMIT_RESULTS, call)

/** A decline's results: `cancelled`, or `not_open` (answered elsewhere said apart). Anything less is unconfirmed. */
internal fun ingressCancelOutcome(dialogId: String, call: () -> String): Result<String> = dialogOutcome(dialogId, setOf("cancelled", "not_open"), call)

private fun dialogOutcome(dialogId: String, results: Set<String>, call: () -> String): Result<String> {
    val reply = jsonReply(call) ?: return Result.failure(unreadable())
    val result = reply.optString("result")
    if (reply.optString("endpoint") != "live" || reply.optString("dialogId") != dialogId || result !in results) {
        return Result.failure(unreadable())
    }
    if (result == "not_open" && reply.optString("settled") == "answered") return Result.success(DIALOG_ANSWERED_ELSEWHERE)
    return Result.success(result)
}

/** A PTY stop that pressed no key, for [reason] (`control/pty.rs` `Refusal`): nothing reached the pane. */
class StopRefused(val reason: String) : HostException(HostError.Refused(reason))

/**
 * Stop's answer: whether a running turn was stopped. Anything less fails.
 * A PTY stop (`route: pty`) is `stopped` only once the history recorded it;
 * `refused` with its reason fails as [StopRefused], since no key went; an
 * `uncertain` key, or any other answer, fails unconfirmed.
 */
internal fun ingressAbortOutcome(call: () -> String): Result<Boolean> {
    val reply = jsonReply(call) ?: return Result.failure(unreadable())
    if (reply.optString("route") == "pty") {
        val reason = reply.optString("reason")
        return when (val outcome = reply.optString("outcome")) {
            "stopped" -> Result.success(true)
            "refused" if reason.isNotEmpty() -> Result.failure(StopRefused(reason))
            else -> Result.failure(refused("unconfirmed"))
        }
    }
    val aborted = reply.opt("aborted")
    if (reply.optString("endpoint") != "live" || aborted !is Boolean) {
        return Result.failure(refused("endpoint_${reply.optString("endpoint").ifEmpty { "unknown" }}"))
    }
    return Result.success(aborted)
}

private fun liveOutcome(id: String, reply: JSONObject): IngressSend {
    val state = parseIngressState(reply.optJSONObject("state"))
    val reason = reply.optString("reason")
    return when (val outcome = reply.optString("outcome")) {
        "accepted", "admitted", "replayed" -> IngressSend.Accepted(id, outcome, state)
        "refused" -> if (reason.isEmpty()) IngressSend.Uncertain(id) else IngressSend.Refused(reason, state)
        else -> IngressSend.Uncertain(id)
    }
}

internal fun parseIngressState(json: JSONObject?): IngressState? {
    json ?: return null
    if (!json.has("idle")) return null
    val queued = json.optJSONArray("queued") ?: JSONArray()
    val subagents = json.optJSONArray("subagents")
    val jobs = json.optJSONArray("jobs")
    return IngressState(
        idle = json.optBoolean("idle"),
        queued = (0 until queued.length()).mapNotNull { at ->
            val entry = queued.optJSONObject(at) ?: return@mapNotNull null
            val queue = entry.optString("queue").takeIf { it == QUEUE_STEERING || it == QUEUE_FOLLOW_UP }
                ?: return@mapNotNull null
            IngressQueued(
                requestId = entry.nonEmptyOrNull("requestId"),
                text = entry.optString("text"),
                queue = queue,
            )
        },
        subagents = (0 until (subagents?.length() ?: 0).coerceAtMost(MAX_SUBAGENTS)).mapNotNull { at ->
            val entry = subagents?.optJSONObject(at) ?: return@mapNotNull null
            val child = TranscriptSubagent.parse(entry) ?: return@mapNotNull null
            IngressSubagent(entry.optString("parentCallId").takeIf { it.isNotBlank() }, child)
        },
        jobs = (0 until (jobs?.length() ?: 0).coerceAtMost(32)).mapNotNull { at ->
            val entry = jobs?.optJSONObject(at) ?: return@mapNotNull null
            val id = entry.nonEmptyOrNull("id") ?: return@mapNotNull null
            val type = entry.nonEmptyOrNull("type") ?: return@mapNotNull null
            val status = entry.nonEmptyOrNull("status") ?: return@mapNotNull null
            val start = entry.optLong("startTime", -1L).takeIf { it >= 0L } ?: return@mapNotNull null
            IngressJob(
                id = id,
                type = type,
                status = status,
                label = entry.optString("label"),
                intent = entry.nonEmptyOrNull("intent"),
                caption = entry.nonEmptyOrNull("caption"),
                startTime = start,
                endTime = entry.optLong("endTime", -1L).takeIf { it >= 0L },
            )
        },
    )
}

private fun parseBasic(json: JSONObject?): BasicEndpoint? {
    json ?: return null
    fun names(key: String): Set<String> {
        val array = json.optJSONArray(key) ?: return emptySet()
        return (0 until array.length()).mapNotNullTo(linkedSetOf()) { array.optString(it).ifEmpty { null } }
    }
    return BasicEndpoint(names("caps"), names("ops"))
}

private fun missing(reply: JSONObject): List<String> {
    val missing = reply.optJSONArray("missing") ?: return emptyList()
    return (0 until missing.length()).mapNotNull { missing.optString(it).ifEmpty { null } }
}
