package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.REASON_UNSUPPORTED
import io.github.erikfrish.herdline.data.Binding
import io.github.erikfrish.herdline.data.SentRecord
import io.github.erikfrish.herdline.data.SentState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComposerNoticeTest {
    private val quiet = NoticeFacts(
        binding = Binding.Bound, holdsDraft = true, unsettled = false, pending = false, steer = SteerPhase.Idle,
        sent = null, sentHasIngressId = false, steadyUnknown = false, mismatched = false, targetGone = false,
        unlockedShown = false, blocked = null, refused = false, reading = true, desktopElsewhere = false,
        steerRoute = false, queueVerb = false, attachReady = true, panelUnsupported = false,
        remoteDraftConfirmed = false, sentShown = false,
    )

    private fun record(state: SentState) = SentRecord("hi", "r1", true, state, 0L)

    @Test
    fun `nothing to say is no notice`() {
        assertNull(composerNotice(quiet))
    }

    @Test
    fun `an offline held delivery outranks everything below it`() {
        val all = quiet.copy(
            binding = Binding.Offline, unsettled = true, pending = true, sent = record(SentState.Uncertain), blocked = "agent_working",
            mismatched = true, unlockedShown = true, sentShown = true,
        )
        assertEquals(ComposerNotice.Offline(held = true), composerNotice(all))
        // An empty draft has nothing to hold: offline is not said.
        assertNull(composerNotice(quiet.copy(binding = Binding.Offline, holdsDraft = false)))
    }

    @Test
    fun `an offline draft is never said to be checked`() {
        // Offline with text: the strip carries the outage, and no "Checking the pane" may stand in for it.
        assertEquals(false, silentHoldAllowed(composerNotice(quiet.copy(binding = Binding.Offline))))
        assertEquals(true, silentHoldAllowed(composerNotice(quiet)))
        assertEquals(true, silentHoldAllowed(composerNotice(quiet.copy(blocked = "agent_working"))))
    }

    @Test
    fun `delivery steps outrank the record of the last one`() {
        val uncertain = quiet.copy(sent = record(SentState.Uncertain), sentHasIngressId = true, blocked = "agent_working")
        assertEquals(ComposerNotice.IngressUncertain, composerNotice(uncertain))
        assertEquals(ComposerNotice.Pending, composerNotice(uncertain.copy(pending = true)))
        val steering = uncertain.copy(steer = SteerPhase.Pasting("r", SteerEpoch(Unit, null)))
        assertEquals(ComposerNotice.SteerWorking(notShown = false), composerNotice(steering))
        assertEquals(ComposerNotice.SteerWorking(notShown = false), composerNotice(steering.copy(pending = false)))
        val left = uncertain.copy(steer = SteerPhase.Left("steer_expired"))
        assertEquals(ComposerNotice.SteerLeft(SteerLeft.Expired), composerNotice(left))
    }

    @Test
    fun `the unconfirmed record outranks a changed binding, a held tab and send refusals`() {
        val noisy = quiet.copy(binding = Binding.BootChanged, mismatched = true, blocked = "agent_working", unlockedShown = true)
        assertEquals(ComposerNotice.InPane, composerNotice(noisy.copy(sent = record(SentState.InPane))))
        assertEquals(ComposerNotice.Uncertain, composerNotice(noisy.copy(sent = record(SentState.Uncertain))))
        assertEquals(ComposerNotice.BootChanged, composerNotice(noisy))
        assertEquals(ComposerNotice.AgentChanged, composerNotice(noisy.copy(binding = Binding.AgentChanged)))
        assertEquals(ComposerNotice.AgentRestarted, composerNotice(noisy.copy(binding = Binding.AgentRestarted)))
    }

    @Test
    fun `an unreadable instance is said only once it has held`() {
        val unknown = quiet.copy(binding = Binding.InstanceUnknown, blocked = "agent_working")
        assertEquals(ComposerNotice.Blocked("agent_working"), composerNotice(unknown))
        assertEquals(ComposerNotice.InstanceUnknown, composerNotice(unknown.copy(steadyUnknown = true)))
    }

    @Test
    fun `a draft for another pane outranks Unlocked, which outranks Send's refusals`() {
        val facts = quiet.copy(mismatched = true, unlockedShown = true, blocked = "agent_working")
        assertEquals(ComposerNotice.DraftFor, composerNotice(facts))
        assertEquals(ComposerNotice.PaneGone, composerNotice(facts.copy(targetGone = true)))
        assertEquals(ComposerNotice.Unlocked, composerNotice(facts.copy(mismatched = false)))
        assertEquals(ComposerNotice.Blocked("agent_working"), composerNotice(facts.copy(mismatched = false, unlockedShown = false)))
    }

    @Test
    fun `Queue is offered unless a refusal or held files outrank it`() {
        val working = quiet.copy(steerRoute = true, queueVerb = true, blocked = "agent_working")
        assertEquals(ComposerNotice.WorkingQueue, composerNotice(working))
        assertEquals(ComposerNotice.Blocked("agent_working"), composerNotice(working.copy(refused = true)))
        assertEquals(ComposerNotice.AttachHeld, composerNotice(working.copy(attachReady = false, blocked = null)))
    }

    @Test
    fun `an unseen target names the Show action only in Chat with the desktop elsewhere`() {
        val facts = quiet.copy(blocked = "not_visible", desktopElsewhere = true)
        assertEquals(ComposerNotice.TargetUnchecked, composerNotice(facts))
        assertEquals(ComposerNotice.Blocked("not_visible"), composerNotice(facts.copy(reading = false)))
        assertEquals(ComposerNotice.Blocked("not_visible"), composerNotice(facts.copy(desktopElsewhere = false)))
    }

    @Test
    fun `reasons the compact panel or a missing read already cover leave the slot empty`() {
        assertNull(composerNotice(quiet.copy(blocked = REASON_UNSUPPORTED, panelUnsupported = true, sentShown = true)))
        assertEquals(ComposerNotice.Blocked(REASON_UNSUPPORTED), composerNotice(quiet.copy(blocked = REASON_UNSUPPORTED)))
        // A refusal that outranks the sent notice also hides it, even when nothing is said.
        assertNull(composerNotice(quiet.copy(blocked = REMOTE_DRAFT, sentShown = true)))
        assertEquals(ComposerNotice.Blocked(REMOTE_DRAFT), composerNotice(quiet.copy(blocked = REMOTE_DRAFT, remoteDraftConfirmed = true)))
    }

    @Test
    fun `the sent confirmation is last`() {
        assertEquals(ComposerNotice.Sent, composerNotice(quiet.copy(sentShown = true)))
        assertEquals(ComposerNotice.AttachHeld, composerNotice(quiet.copy(sentShown = true, attachReady = false)))
    }
}
