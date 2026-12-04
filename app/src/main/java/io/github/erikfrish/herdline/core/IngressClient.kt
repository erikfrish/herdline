package io.github.erikfrish.herdline.core

import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Chat's calls to one [Connection]'s OMP instances through their ingress
 * endpoint (see Ingress.kt for what each answer means). Each is `suspend`
 * and waits on the host on the connection's IO dispatcher. A request that
 * may have reached the endpoint is never repeated.
 */
internal class IngressClient(private val c: Connection) {
    /**
     * One ingress call [op] on exactly [target]'s instance, as request [id],
     * with the fields [extra] adds: [outcome] reads what the host answers.
     * [down] is the answer when there is no live link to that node and
     * instance, before anything is asked.
     */
    private suspend fun <T> call(
        target: Connection.ComposerTarget,
        op: String,
        down: T,
        id: String = UUID.randomUUID().toString(),
        extra: JSONObject.() -> Unit = {},
        control: Boolean = false,
        outcome: (call: () -> String) -> T,
    ): T = withContext(c.io) {
        val session = c.liveFor(target)?.takeIf { target.instance != null } ?: return@withContext down
        val request = ingressRequest(op, target, id).apply(extra).toString()
        // The control line, for the ops that need no send hook; the ingress line otherwise.
        outcome { if (control) c.link.ompControl(session, request) else c.link.ingress(session, request) }
    }

    private suspend fun <T> read(
        target: Connection.ComposerTarget,
        op: String,
        id: String = UUID.randomUUID().toString(),
        extra: JSONObject.() -> Unit = {},
        outcome: (call: () -> String) -> Result<T>,
    ): Result<T> = call(target, op, Result.failure(notConnected()), id, extra, outcome = outcome)

    /**
     * Hands [text] and [attachments] to [target]'s instance as request [id];
     * [deliverAs] is `auto`, `steer` or `queue`. Only [IngressSend.Absent]
     * lets the caller use the pane route instead: it is answered when the
     * instance publishes no endpoint, before anything is sent.
     */
    suspend fun send(
        target: Connection.ComposerTarget,
        id: String,
        text: String,
        attachments: List<Attachment>,
        deliverAs: String,
    ): IngressSend {
        if (c.liveFor(target) == null) return IngressSend.Refused(NOT_CONNECTED)
        // Without the instance there is no endpoint to name.
        if (target.instance == null) return IngressSend.Absent
        return call(target, "send", IngressSend.Refused(NOT_CONNECTED), id, {
            put("text", text)
            put("attachments", JSONArray(attachments.map { it.toJson() }))
            put("deliverAs", deliverAs)
        }) { ingressSendOutcome(id, it) }
    }

    suspend fun status(target: Connection.ComposerTarget, id: String): Result<IngressSend> =
        read(target, "status", id) { ingressStatusOutcome(id, it) }

    suspend fun state(target: Connection.ComposerTarget): Result<IngressProbe> {
        if (target.instance == null) return Result.success(IngressProbe.Absent)
        // A status query for an id never sent records nothing and answers the queue.
        return read(target, "state", outcome = ::ingressProbe)
    }

    suspend fun withdraw(target: Connection.ComposerTarget, requestId: String): Result<Boolean> =
        read(target, "withdraw", requestId, outcome = ::ingressWithdrawn)

    suspend fun promote(target: Connection.ComposerTarget, requestId: String): Result<Boolean> =
        read(target, "promote", requestId, outcome = ::ingressPromoted)

    suspend fun dialogs(target: Connection.ComposerTarget): Result<IngressDialogs> =
        read(target, "dialogs", outcome = ::ingressDialogsOutcome)

    suspend fun children(target: Connection.ComposerTarget): Result<IngressChildren> =
        read(target, "children", outcome = ::ingressChildrenOutcome)

    /** Asks the dialogs read, the one op both OpenCode and Kilo take to their server; it changes nothing. */
    suspend fun needsServer(target: Connection.ComposerTarget): Result<Boolean> =
        read(target, "dialogs", outcome = ::ingressNeedsServerOutcome)

    suspend fun submitDialog(target: Connection.ComposerTarget, dialogId: String, answer: JSONObject): Result<String> =
        read(target, "dialog_submit", extra = {
            put("dialogId", dialogId)
            put("answer", answer)
        }) { ingressSubmitOutcome(dialogId, it) }

    suspend fun cancelDialog(target: Connection.ComposerTarget, dialogId: String): Result<String> =
        read(target, "dialog_cancel", extra = { put("dialogId", dialogId) }) { ingressCancelOutcome(dialogId, it) }

    /**
     * Runs slash command [name] with [args] on [target]'s instance through the control line, as request
     * [id]; the one call here that [CommandRun.Unsupported] lets the pane route replace. Never retried.
     */
    suspend fun command(target: Connection.ComposerTarget, name: String, args: String, id: String = UUID.randomUUID().toString()): CommandRun {
        if (target.instance == null) return CommandRun.Unsupported
        return call(target, "run_command", CommandRun.Refused(NOT_CONNECTED), id, {
            put("name", name)
            if (args.isNotEmpty()) put("args", args)
        }, control = true, outcome = ::commandOutcome)
    }

    suspend fun abort(target: Connection.ComposerTarget): Result<Boolean> =
        read(target, "abort", outcome = ::ingressAbortOutcome)
}
