package io.github.erikfrish.herdline.core

import io.github.erikfrish.herdline.core.json.jsonReply
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * The composer's line to one [Connection]: its checks, the paste-and-Enter
 * delivery and the two-step steer. Every call that waits on the host is
 * `suspend` and runs on the connection's IO dispatcher, so no caller needs
 * to pick a thread. Nothing here is ever retried: a call whose fate is
 * unknown is reported uncertain and the text stays with the user.
 */
internal class ComposerChannel(private val c: Connection) {
    /**
     * What the daemon allows the composer to do with [pane] now, against the
     * [viewport] the view drew (null: none yet, which the native core
     * refuses), bound to the draft's [boot] and agent [instance] where it has
     * them; JSON from the native checks.
     */
    fun check(pane: String, viewport: Viewport?, boot: String?, instance: TranscriptIdentity?): ComposerCheck? {
        val session = c.live()
        if (session == 0L) return null
        val seen = viewportJson(c.node.id, c.node.session, boot, pane, instance, viewport).takeIf { it != JSONObject.NULL }
        return try {
            ComposerCheck.parse(c.link.composerCheck(session, pane, seen?.toString()))
        } catch (e: IOException) {
            null
        }
    }

    /**
     * The OMP instance in [pane] now, read on the host: success with null when
     * the pane names no OMP session, failure when it could not be read.
     */
    suspend fun instance(pane: String): Result<TranscriptIdentity?> = withContext(c.io) {
        val session = c.live()
        if (session == 0L) return@withContext Result.failure(notConnected())
        hostCall { JSONObject(c.link.composerInstance(session, pane)).optJSONObject("instance")?.let(TranscriptIdentity::parse) }
    }

    /** Holds [pane] natively until [unlock]: its last delivery was never confirmed. */
    fun hold(nodeId: String, session: String, pane: String) = c.link.composerHold(targetJson(nodeId, session, pane))

    /** The user settled the last delivery to that pane: Send may go there again. */
    fun unlock(nodeId: String, session: String, pane: String) = c.link.composerUnlock(targetJson(nodeId, session, pane))

    /** Ends the steer staged on that pane without Enter; its paste stays in the input box. */
    fun steerCancel(nodeId: String, session: String, pane: String) =
        c.link.composerSteerCancel(targetJson(nodeId, session, pane))

    suspend fun deliver(
        target: Connection.ComposerTarget,
        text: String,
        submit: Boolean,
        viewport: Viewport?,
        attachments: List<Attachment>,
        chat: Boolean,
    ): Connection.Delivery = withContext(c.io) {
        val session = c.liveFor(target) ?: return@withContext Connection.Delivery.Refused(NOT_CONNECTED)
        val request = requestJson(target, text, viewport)
            .put("submit", submit)
            .put("chat", chat)
            .put("attachments", JSONArray(attachments.map { it.toJson() }))
        val outcome = deliveryOutcome { c.link.composerDeliver(session, request.toString()) }
        if (outcome is Connection.Delivery.Queued) c.receipts.track(outcome.receipt) { c.live() == session }
        outcome
    }

    suspend fun steer(target: Connection.ComposerTarget, text: String, viewport: Viewport?, chat: Boolean): Connection.SteerStart =
        withContext(c.io) {
            val session = c.liveFor(target) ?: return@withContext Connection.SteerStart.Refused(NOT_CONNECTED)
            if (target.instance == null) return@withContext Connection.SteerStart.Refused("instance_unknown")
            val outcome = steerStartOutcome { c.link.composerSteer(session, requestJson(target, text, viewport).put("chat", chat).toString()) }
            if (outcome is Connection.SteerStart.Staged) c.receipts.track(outcome.receipt) { c.live() == session }
            outcome
        }

    suspend fun steerEnter(target: Connection.ComposerTarget, pasteReceipt: String, viewport: Viewport?): Connection.SteerEnter =
        withContext(c.io) {
            val session = c.liveFor(target) ?: return@withContext Connection.SteerEnter.Refused(NOT_CONNECTED)
            val seen = targetViewport(target, viewport).takeIf { it != JSONObject.NULL }?.toString()
            val outcome = steerEnterOutcome {
                c.link.composerSteerEnter(session, targetJson(target.nodeId, target.session, target.pane), pasteReceipt, seen)
            }
            if (outcome is Connection.SteerEnter.Queued) c.receipts.track(outcome.receipt) { c.live() == session }
            outcome
        }

    private fun targetJson(nodeId: String, session: String, pane: String) =
        JSONObject().put("node", nodeId).put("session", session).put("pane", pane).toString()

    /**
     * The [Connection.ComposerTarget]'s JSON for the native core, with its
     * agent instance, [text] and the [viewport] captured at the tap.
     */
    private fun requestJson(target: Connection.ComposerTarget, text: String, viewport: Viewport?) = JSONObject()
        .put("node", target.nodeId)
        .put("session", target.session)
        .put("boot", target.boot)
        .put("pane", target.pane)
        .put("agent", target.agent ?: JSONObject.NULL)
        .put("instance", target.instance?.toJson() ?: JSONObject.NULL)
        .put("text", text)
        .put("viewport", targetViewport(target, viewport))

    private fun targetViewport(target: Connection.ComposerTarget, viewport: Viewport?) =
        viewportJson(target.nodeId, target.session, target.boot, target.pane, target.instance, viewport)
}

/** The refusal code of a call made with no live link to its node. */
internal const val NOT_CONNECTED = "not_connected"

/** The reason of a delivery whose fate the app cannot know, as the native core names it. */
private const val UNCONFIRMED = "unconfirmed"

/**
 * What a `composerDeliver` [call] that was made amounts to. Only the native
 * core's own refusal, which it gives before any input is sent, says nothing
 * left. A call that throws, a reply that cannot be read, a queued reply with
 * no receipt and any other outcome may follow a queued paste: all are
 * uncertain, whatever the link's state is by now.
 */
internal fun deliveryOutcome(call: () -> String): Connection.Delivery {
    val reply = jsonReply(call) ?: return Connection.Delivery.Uncertain(UNCONFIRMED)
    val receipt = reply.optString("receipt")
    val reason = reply.optString("reason")
    return when (reply.optString("outcome")) {
        "queued" -> if (receipt.isEmpty()) Connection.Delivery.Uncertain(UNCONFIRMED) else Connection.Delivery.Queued(receipt)
        "refused" -> if (reason.isEmpty()) Connection.Delivery.Uncertain(UNCONFIRMED) else Connection.Delivery.Refused(reason)
        else -> Connection.Delivery.Uncertain(reason.ifEmpty { UNCONFIRMED })
    }
}

/**
 * What a `composerSteer` [call] that was made amounts to, by the rule of
 * [deliveryOutcome]: only a refusal with its reason says the paste did not
 * leave, and only a staged reply with a receipt is staged. Anything else may
 * follow a paste that left, so it is uncertain and nothing is resent.
 */
internal fun steerStartOutcome(call: () -> String): Connection.SteerStart {
    val reply = jsonReply(call) ?: return Connection.SteerStart.Uncertain(UNCONFIRMED)
    val receipt = reply.optString("receipt")
    val reason = reply.optString("reason")
    return when (reply.optString("outcome")) {
        "staged" -> if (receipt.isEmpty()) Connection.SteerStart.Uncertain(UNCONFIRMED) else Connection.SteerStart.Staged(receipt)
        "refused" -> if (reason.isEmpty()) Connection.SteerStart.Uncertain(UNCONFIRMED) else Connection.SteerStart.Refused(reason)
        else -> Connection.SteerStart.Uncertain(reason.ifEmpty { UNCONFIRMED })
    }
}

/**
 * What a `composerSteerEnter` [call] that was made amounts to. Waiting and
 * refused say Enter did not leave and need their reason; queued needs its
 * receipt. Anything else may follow an Enter that left: uncertain.
 */
internal fun steerEnterOutcome(call: () -> String): Connection.SteerEnter {
    val reply = jsonReply(call) ?: return Connection.SteerEnter.Uncertain(UNCONFIRMED)
    val receipt = reply.optString("receipt")
    val reason = reply.optString("reason")
    return when (reply.optString("outcome")) {
        "queued" -> if (receipt.isEmpty()) Connection.SteerEnter.Uncertain(UNCONFIRMED) else Connection.SteerEnter.Queued(receipt)
        "waiting" -> if (reason.isEmpty()) Connection.SteerEnter.Uncertain(UNCONFIRMED) else Connection.SteerEnter.Waiting(reason)
        "refused" -> if (reason.isEmpty()) Connection.SteerEnter.Uncertain(UNCONFIRMED) else Connection.SteerEnter.Refused(reason)
        else -> Connection.SteerEnter.Uncertain(reason.ifEmpty { UNCONFIRMED })
    }
}
