package io.github.erikfrish.herdline.core

import io.github.erikfrish.herdline.core.tsp.TspLive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

/**
 * The per-pane services of one [Connection]: its omp-native views (TSP) and
 * its ordinary OMPs' controls, each one object per pane for the connection's
 * lifetime. [close] ends the work they keep running on scopes of their own.
 */
internal class PaneServices(private val c: Connection) {
    private val tsps = HashMap<String, TspLive>()
    private val controls = HashMap<String, OmpControl>()
    private val serverControls = HashMap<String, ServerAgentControl>()
    private val hubs = HashMap<String, IngressStateHub>()
    private val hubScope = CoroutineScope(SupervisorJob() + c.io)
    private val controlTargets = HashMap<String, Connection.ComposerTarget?>()

    /**
     * The live omp-native view of [pane] (TSP). Always the same object for a pane;
     * its link is open only while a Chat [holds][TspLive.hold] it.
     */
    fun tsp(pane: String): TspLive = synchronized(tsps) {
        tsps.getOrPut(pane) {
            TspLive(
                pane,
                poll = { p, since, waitMs -> c.live().takeIf { it != 0L }?.let { c.link.tspPoll(it, p, since, waitMs) } },
                write = { p, message -> c.live().takeIf { it != 0L }?.let { c.link.tspSend(it, p, message) } ?: false },
                drop = { p -> c.live().takeIf { it != 0L }?.let { c.link.tspClose(it, p) } },
            )
        }
    }

    /** The controls of an ordinary OMP in [pane] (model, thinking, context, commands); one object per pane. */
    fun control(pane: String): OmpControl = synchronized(controls) {
        controls.getOrPut(pane) { OmpControl(send = { op, extra -> controlCall(pane, op, extra) }) }
    }

    /** The model controls of an OpenCode or Kilo in [pane] (model, effort, context); one object per pane. */
    fun serverControl(pane: String): ServerAgentControl = synchronized(serverControls) {
        serverControls.getOrPut(pane) { ServerAgentControl(send = { op, extra -> controlCall(pane, op, extra) }) }
    }

    /** The one endpoint-state poll of [pane]; one object per pane. */
    fun ingressHub(pane: String): IngressStateHub = synchronized(hubs) {
        hubs.getOrPut(pane) { IngressStateHub(hubScope) { c.ingressState(it) } }
    }

    /** Points [pane]'s controls at the OMP instance Chat reads there; null where it has no controllable one. */
    fun bindControl(pane: String, target: Connection.ComposerTarget?) {
        synchronized(controlTargets) { controlTargets[pane] = target }
    }

    private suspend fun controlCall(pane: String, op: String, extra: Map<String, Any>): String? = withContext(c.io) {
        val target = synchronized(controlTargets) { controlTargets[pane] } ?: return@withContext null
        val session = c.liveFor(target)?.takeIf { target.instance != null } ?: return@withContext null
        val request = ingressRequest(op, target, UUID.randomUUID().toString())
        extra.forEach { (k, v) -> request.put(k, v) }
        try {
            c.link.ompControl(session, request.toString())
        } catch (e: IOException) {
            null
        }
    }

    fun close() {
        hubScope.cancel()
        synchronized(tsps) { tsps.values.forEach(TspLive::close) }
        synchronized(controls) { controls.values.forEach(OmpControl::close) }
        synchronized(serverControls) { serverControls.values.forEach(ServerAgentControl::close) }
    }
}
