package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.BasicEndpoint
import io.github.erikfrish.herdline.core.ComposerCheck
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.core.Harness
import io.github.erikfrish.herdline.core.IngressProbe
import io.github.erikfrish.herdline.core.IngressQueued
import io.github.erikfrish.herdline.core.IngressSend
import io.github.erikfrish.herdline.core.IngressState
import io.github.erikfrish.herdline.core.QUEUE_FOLLOW_UP
import io.github.erikfrish.herdline.core.QUEUE_STEERING
import io.github.erikfrish.herdline.core.REASON_UNSUPPORTED
import io.github.erikfrish.herdline.core.REASON_UNUSABLE
import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.data.SentRecord
import io.github.erikfrish.herdline.data.SentState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class IngressRouteTest {
    private val instance = TranscriptIdentity("p1", "t1", 4242, "/home/u/.omp/sessions/a.jsonl")
    private val before = SentRecord("earlier", "r0", true, SentState.Confirmed, 1)

    @Test
    fun onlyChatSendAndSteerToAKnownInstanceAskTheEndpoint() {
        assertTrue(endpointRoute(reading = true, instance = instance, submit = true))
        // Insert types into the box without Enter: only the pane can.
        assertFalse(endpointRoute(reading = true, instance = instance, submit = false))
        assertFalse(endpointRoute(reading = false, instance = instance, submit = true))
        assertFalse(endpointRoute(reading = true, instance = null, submit = true))
        assertFalse(endpointRoute(reading = true, instance = instance, submit = true, checkedPane = true))
    }

    @Test
    fun aProgramHerdrNamesInAnyCaseStillTakesItsEndpointRoutes() {
        // Herdr reports the program's own casing (its display name first):
        // a case-strict compare dropped the live endpoint and left Send off
        // after images were staged.
        for (agent in listOf("omp", "OMP", "Omp")) {
            assertTrue(agent, agentNamed(agent, Harness.endpointAgents))
            assertFalse(agent, agentNamed(agent, Harness.queueAgents))
        }
        // OpenCode's inbox is its running server's own; only it queues on Send.
        assertTrue(agentNamed("OpenCode", Harness.endpointAgents))
        assertTrue(agentNamed("OpenCode", Harness.queueAgents))
        // Codex's queue is its shared app-server's own (thread/queue).
        assertTrue(agentNamed("CODEX", Harness.endpointAgents))
        assertTrue(agentNamed("codex", Harness.queueAgents))
        assertFalse(agentNamed("claude", Harness.endpointAgents))
        assertFalse(agentNamed(null, Harness.endpointAgents))
        assertFalse(agentNamed(null, Harness.queueAgents))
    }

    @Test
    fun sendSaysQueueOnlyWhileAQueueingRuntimeIsReadWorking() {
        val opencode = instance.copy(agent = "opencode")
        val working = IngressProbe.Live(IngressState(idle = false, queued = emptyList()))
        val idle = IngressProbe.Live(IngressState(idle = true, queued = emptyList()))
        assertTrue(sendQueues(reading = true, instance = opencode, probe = working))
        // Idle starts a turn: Send stays Send.
        assertFalse(sendQueues(reading = true, instance = opencode, probe = idle))
        // No live read, no verb change.
        assertFalse(sendQueues(reading = true, instance = opencode, probe = null))
        assertFalse(sendQueues(reading = true, instance = opencode, probe = IngressProbe.Unusable("needs_server")))
        assertFalse(sendQueues(reading = false, instance = opencode, probe = working))
        // Codex queues on its shared server too; a runtime without a queue verb never shows it.
        assertTrue(sendQueues(reading = true, instance = instance.copy(agent = "codex"), probe = working))
        assertFalse(sendQueues(reading = true, instance = instance, probe = working))
    }

    @Test
    fun aBasicOmpEndpointSteersOnlyWorkingAndOnlyWhereItListsSteerBasic() {
        val steers = BasicEndpoint(setOf("send_basic", "steer_basic", "commands"), emptySet())
        val sendOnly = BasicEndpoint(setOf("send_basic"), emptySet())
        val working = IngressState(idle = false, queued = emptyList())
        val idle = IngressState(idle = true, queued = emptyList())
        // Working with steer_basic: Steer is offered, and Send does not queue.
        assertTrue(endpointSteerReady(true, instance, IngressProbe.Live(working, steers)))
        assertFalse(sendQueues(true, instance, IngressProbe.Live(working, steers)))
        // Idle sends; no steer_basic means no Steer, however it works.
        assertFalse(endpointSteerReady(true, instance, IngressProbe.Live(idle, steers)))
        assertFalse(endpointSteerReady(true, instance, IngressProbe.Live(working, sendOnly)))
        // Nothing waiting, no list; a steer it sent is listed, but cannot be withdrawn there.
        assertEquals(QueuePanel.Hidden, queuePanel(IngressProbe.Live(working, steers)))
        val steered = IngressProbe.Live(working.copy(queued = listOf(IngressQueued("r1", "fix it", QUEUE_STEERING))), steers)
        assertEquals(QueuePanel.Queue(steered.state.queued), queuePanel(steered))
        assertFalse(withdrawOffered(steered))
        assertTrue(withdrawOffered(IngressProbe.Live(working.copy(queued = steered.state.queued))))
        // The slot wears Steer, enabled, on the endpoint route; idle it wears Send.
        val gates = slotGates(
            free = true, sendGate = ComposerCheck.Gate(true, null), check = null, paneWorking = true,
            endpoint = true, endpointSteer = true, probe = IngressProbe.Live(working, steers), bound = true, staged = false, steers = true,
        )
        assertTrue(gates.steerRoute)
        assertTrue(gates.steerEnabled)
        val noSteer = slotGates(
            free = true, sendGate = ComposerCheck.Gate(true, null), check = null, paneWorking = true,
            endpoint = true, endpointSteer = false, probe = IngressProbe.Live(working, sendOnly), bound = true, staged = false, steers = true,
        )
        assertFalse(noSteer.steerRoute)
        assertFalse(noSteer.steerEnabled)
    }

    @Test
    fun aMissingOrUntrustedServerIsRefusedInItsOwnWords() {
        assertEquals("needs_server", ingressRefusalCode(IngressSend.Refused(REASON_UNUSABLE, detail = "needs_server")))
        assertEquals("server_discovery", ingressRefusalCode(IngressSend.Refused(REASON_UNUSABLE, detail = "server_discovery")))
        assertEquals(REASON_UNUSABLE, ingressRefusalCode(IngressSend.Refused(REASON_UNUSABLE, detail = "stale")))
        assertEquals(REASON_UNSUPPORTED, ingressRefusalCode(IngressSend.Refused(REASON_UNSUPPORTED, detail = "needs_server")))
        assertEquals(R.string.reason_needs_server, reasonRes("needs_server"))
        assertEquals(R.string.ingress_needs_server, unusableRes("needs_server"))
        assertEquals(R.string.ingress_server_discovery, unusableRes("server_discovery"))
        // Discovery's own codes for an untrusted registration read as the untrusted server.
        for (reason in listOf("many", "dir", "sidecar")) assertEquals(reason, R.string.ingress_server_discovery, unusableRes(reason))
        assertEquals(R.string.ingress_socat, unusableRes("socat"))
        assertEquals(R.string.ingress_unusable, unusableRes("stale"))
    }

    @Test
    fun aKnownEndpointRefusalOverridesThePaneButAbsenceKeepsItsSafeFallback() {
        val allowed = ComposerCheck.Gate(true, null)
        val refused = ComposerCheck.Gate(false, "agent_working")
        val unsupported = IngressProbe.Unsupported(listOf("getOpenDialogs"))
        assertEquals(ComposerCheck.Gate(false, REASON_UNSUPPORTED), composerSendGate(true, unsupported, allowed))
        assertEquals(ComposerCheck.Gate(false, REASON_UNSUPPORTED), composerSendGate(true, unsupported, null))
        // An explicitly selected alternative uses the same native pane refusal, never permission alone.
        assertEquals(allowed, composerSendGate(true, unsupported, allowed, checkedPane = true))
        assertEquals(refused, composerSendGate(true, unsupported, refused, checkedPane = true))
        assertNull(composerSendGate(true, unsupported, null, checkedPane = true))
        assertEquals(ComposerCheck.Gate(false, REASON_UNUSABLE), composerSendGate(true, IngressProbe.Unusable("stale"), allowed, checkedPane = true))
        for (reason in listOf("needs_server", "server_discovery", "stale")) {
            val code = if (reason == "stale") REASON_UNUSABLE else reason
            assertEquals(ComposerCheck.Gate(false, code), composerSendGate(true, IngressProbe.Unusable(reason), allowed))
        }
        assertEquals(ComposerCheck.Gate(true, null), composerSendGate(true, IngressProbe.Live(IngressState(true, emptyList())), refused))
        assertEquals(allowed, composerSendGate(true, IngressProbe.Absent, allowed))
        assertEquals(refused, composerSendGate(true, IngressProbe.Absent, refused))
        assertNull(composerSendGate(true, null, null))
        assertEquals(allowed, composerSendGate(false, unsupported, allowed))
    }

    @Test
    fun fittedWorkingNoticeReservesSpaceWhenBoundChatFallsBackToThePane() {
        val pane = ComposerCheck.Gate(false, "agent_working")
        val unsupported = IngressProbe.Unsupported(listOf("getOpenDialogs"))
        val live = IngressProbe.Live(IngressState(false, emptyList()))
        val unusable = IngressProbe.Unusable("stale")
        val regular = ComposerFit.Regular

        // Bound Chat's absent endpoint still gets the first attempt at delivery.
        assertTrue(endpointRoute(reading = true, instance = instance, submit = true))
        assertEquals(pane, composerSendGate(true, IngressProbe.Absent, pane))
        assertTrue(regular.reservesWorkingNotice(true, instance.agent, IngressProbe.Absent, checkedPane = false))
        assertTrue(regular.reservesWorkingNotice(true, instance.agent, unsupported, checkedPane = true))

        for (probe in listOf(null, unsupported, live, unusable)) {
            assertFalse("Unconfirmed pane route: $probe", regular.reservesWorkingNotice(true, instance.agent, probe, checkedPane = false))
        }
        for (probe in listOf(null, live, unusable)) {
            assertFalse("Stale checked-pane choice: $probe", regular.reservesWorkingNotice(true, instance.agent, probe, checkedPane = true))
        }
        assertFalse(regular.reservesWorkingNotice(false, instance.agent, IngressProbe.Absent, checkedPane = false))
    }

    /**
     * The endpoint's words Chat shows above the field: the queue panel's status line, then the
     * composer's notice of a refused Send's code [refusal] or Send's [precheck]. [slot] is the cause
     * the notice says, null under a notice of something else (offline, a pending send, …).
     */
    private fun shown(probe: IngressProbe, refusal: String? = null, precheck: String? = null, slot: String? = refusal ?: precheck): List<Int> {
        val panel = queuePanel(probe)
        return listOfNotNull(
            (besideNotice(panel, noticeCause(refusal, precheck, slot)) as? QueuePanel.Unusable)?.let { unusableRes(it.reason) },
            slot?.let { causeRes(it, panel) },
        )
    }

    @Test
    fun aSendRefusedForAMissingServerSaysItOnceInTheSendTimeWords() {
        // QA m123 (Kilo, server killed): the panel's status and the refused Send's notice stacked.
        for (cause in listOf("needs_server", "server_discovery")) {
            val probe = IngressProbe.Unusable(cause)
            val refused = ingressRefusalCode(IngressSend.Refused(REASON_UNUSABLE, detail = cause))
            assertEquals(cause, listOf(reasonRes(cause)), shown(probe, refusal = refused))
            // No notice of it: the panel's status stays as it was.
            assertEquals(cause, listOf(unusableRes(cause)), shown(probe))
            // A notice of something else covers the refusal: the panel's status still says it.
            assertEquals(cause, listOf(unusableRes(cause)), shown(probe, refusal = refused, slot = null))
        }
        // Another cause behind the panel keeps it: the refusal names something else.
        assertEquals(
            listOf(R.string.ingress_unusable, R.string.reason_needs_server),
            shown(IngressProbe.Unusable("stale"), refusal = "needs_server"),
        )
    }

    @Test
    fun sendsPrecheckForAMissingServerSaysItOnceWithNoSend() {
        // OpenCode --standalone: the box check refuses the PTY route before any Send, and the precheck names the server.
        for (cause in listOf("needs_server", "server_discovery")) {
            val probe = IngressProbe.Unusable(cause)
            val precheck = composerSendGate(true, IngressProbe.Unusable(cause), ComposerCheck.Gate(false, "unsupported_program"))?.reason
            assertEquals(cause, listOf(reasonRes(cause)), shown(probe, precheck = precheck))
        }
    }

    @Test
    fun aSendRefusedForAnyOtherUnusableEndpointSaysItOnceNamingTheFailedCheck() {
        val refused = ingressRefusalCode(IngressSend.Refused(REASON_UNUSABLE, detail = "stale"))
        // The panel's words name the check ("stale"); Send's general ones do not.
        assertEquals(listOf(R.string.ingress_unusable), shown(IngressProbe.Unusable("stale"), refusal = refused))
        // A server cause behind the panel is not this one: both stay, each its own.
        assertEquals(
            listOf(R.string.ingress_needs_server, R.string.reason_endpoint_unusable),
            shown(IngressProbe.Unusable("needs_server"), refusal = refused),
        )
        // Without the panel's line, Send's own general words.
        assertEquals(listOf(R.string.reason_endpoint_unusable), shown(IngressProbe.Absent, refusal = refused))
    }

    @Test
    fun aLateUnsafeEndpointRefusalCannotReplaceTheNewLinksReadiness() {
        val node = Node(name = "qa", address = "localhost", user = "qa")
        val old = Connection(node)
        val fresh = Connection(node)
        val refused = IngressSend.Refused(REASON_UNUSABLE, detail = "discovery")
        val priorNotice = requireNotNull(ComposerRefusal.endpoint(refused, old, old))
        assertEquals(REASON_UNUSABLE, priorNotice.on(old))
        assertNull(priorNotice.on(fresh))
        assertNull(ComposerRefusal.endpoint(refused, old, fresh))
        val live = IngressProbe.Live(IngressState(idle = true, queued = emptyList()))
        assertTrue(composerSendGate(true, live, null)?.ok == true)
        assertEquals("not_visible", ComposerRefusal("not_visible").on(fresh))
        assertEquals(before, sentAfterIngress(refused, before, "draft", 9))
        val unresolved = sentAfterIngress(IngressSend.Uncertain("id-cut"), before, "draft", 10)
        assertEquals(SentState.Uncertain, unresolved?.state)
        assertEquals("id-cut", ingressId(unresolved))
    }

    @Test
    fun acceptedSettlesUncertainHoldsAndNothingSentGivesTheEarlierRecordBack() {
        val accepted = sentAfterIngress(IngressSend.Accepted("id-1", "accepted", null), before, "hi", 9)
        assertEquals(SentState.Confirmed, accepted?.state)
        assertEquals("id-1", ingressId(accepted))

        val uncertain = sentAfterIngress(IngressSend.Uncertain("id-2"), before, "hi", 9)
        assertEquals(SentState.Uncertain, uncertain?.state)
        // Check must be able to ask OMP for exactly this request.
        assertEquals("id-2", ingressId(uncertain))

        assertEquals(before, sentAfterIngress(IngressSend.Refused("dialog_open"), before, "hi", 9))
        assertEquals(before, sentAfterIngress(IngressSend.Absent, before, "hi", 9))
    }

    @Test
    fun aDeliveryTypedIntoThePaneHasNoEndpointId() {
        assertNull(ingressId(SentRecord("x", "receipt-7", true, SentState.Uncertain, 1)))
        assertNull(ingressId(SentRecord("x", "", true, SentState.Uncertain, 1)))
        assertNull(ingressId(SentRecord("x", INGRESS_RECEIPT, true, SentState.Uncertain, 1)))
    }

    @Test
    fun checkSettlesOnlyOnOmpsStoredRecord() {
        assertEquals(IngressCheck.Accepted, ingressChecked(Result.success(IngressSend.Accepted("i", "replayed", null))))
        assertEquals(IngressCheck.Refused("too_large"), ingressChecked(Result.success(IngressSend.Refused("too_large"))))
        // A pending record, no record, or no answer leave the draft held.
        assertEquals(IngressCheck.Unknown, ingressChecked(Result.success(IngressSend.Uncertain("i"))))
        assertEquals(IngressCheck.Unknown, ingressChecked(Result.failure(IOException("endpoint absent"))))
    }

    @Test
    fun aProbeForAnotherInstanceIsNotShown() {
        val live = IngressProbe.Live(IngressState(idle = true, queued = emptyList()))
        val read = ProbeRead(instance, live)
        assertEquals(live, probeFor(read, instance))
        assertNull(probeFor(read, instance.copy(pid = 4243)))
        assertNull(probeFor(read, null))
    }

    @Test
    fun anOmpPaneWithoutAUsableControlEndpointSaysSoAndNoOtherPaneOrReadDoes() {
        assertTrue(ompControlMissing("omp", IngressProbe.Absent))
        assertTrue(ompControlMissing("OMP", IngressProbe.Unsupported(listOf("getOpenDialogs"))))
        // No read yet, a live endpoint, or a broken one each say something else (or nothing yet).
        assertFalse(ompControlMissing("omp", null))
        assertFalse(ompControlMissing("omp", IngressProbe.Live(IngressState(idle = false, queued = emptyList()))))
        assertFalse(ompControlMissing("omp", IngressProbe.Unusable("stale")))
        assertFalse(ompControlMissing("codex", IngressProbe.Absent))
    }

    @Test
    fun theQueuePanelSaysUnsupportedApartFromUnusableAndHidesWhenNothingWaits() {
        assertEquals(QueuePanel.Hidden, queuePanel(null))
        assertEquals(QueuePanel.Hidden, queuePanel(IngressProbe.Absent))
        assertEquals(QueuePanel.Hidden, queuePanel(IngressProbe.Live(IngressState(idle = false, queued = emptyList()))))
        assertEquals(
            QueuePanel.Unsupported("queue, dialog"),
            queuePanel(IngressProbe.Unsupported(listOf("queue", "dialog"))),
        )
        assertEquals(QueuePanel.Unusable("socat"), queuePanel(IngressProbe.Unusable("socat")))
        val queued = listOf(IngressQueued("id-1", "fix it", QUEUE_STEERING), IngressQueued(null, "typed at the desk", QUEUE_FOLLOW_UP))
        assertEquals(QueuePanel.Queue(queued), queuePanel(IngressProbe.Live(IngressState(idle = false, queued = queued))))
    }

    @Test
    fun onlyThisAppsRequestsAreWithdrawnHereOneAtATime() {
        val ours = IngressQueued("id-1", "a", QUEUE_STEERING)
        assertTrue(withdrawEnabled(ours, withdrawing = null))
        assertFalse(withdrawEnabled(ours, withdrawing = "id-9"))
        assertFalse(withdrawEnabled(IngressQueued(null, "desktop", QUEUE_STEERING), withdrawing = null))
    }

    @Test
    fun aWithdrawStartsOnlyWhenItsRequestCanComeBack() {
        assertTrue(withdrawRestorable("", busy = false))
        // Typed text or a send on its way: refused before the queue is touched.
        assertFalse(withdrawRestorable("draft", busy = false))
        assertFalse(withdrawRestorable("", busy = true))
    }

    @Test
    fun endpointRefusalsSayWhatOmpRefusedNotTheNeutralWords() {
        for (code in listOf("dialog_open", "collab", "unsupported_type", "empty", "dropped", REASON_UNSUPPORTED, REASON_UNUSABLE)) {
            assertNotEquals(code, R.string.reason_unknown, reasonRes(code))
        }
        // Missing hooks and a broken endpoint are different words.
        assertNotEquals(reasonRes(REASON_UNSUPPORTED), reasonRes(REASON_UNUSABLE))
    }
}
