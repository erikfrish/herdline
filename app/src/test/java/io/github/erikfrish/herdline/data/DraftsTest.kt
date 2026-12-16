package io.github.erikfrish.herdline.data

import io.github.erikfrish.herdline.core.AttachmentKind
import io.github.erikfrish.herdline.core.TranscriptIdentity
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DraftsTest {
    private val written = Draft(text = "fix the build", boot = "boot-1", agent = "omp")
    private val unread = InstanceRead.Unread
    private val alice = TranscriptIdentity("w1:p4", "term_4", 4100, "/h/.omp/agent/sessions/w/a.jsonl")
    private val forAlice = written.copy(instance = alice)

    @Test
    fun aWrittenDraftNeedsConfirmingAfterHerdrRestarts() {
        assertEquals(Binding.Bound, forAlice.binding("boot-1", "omp", InstanceRead.Read(alice)))
        assertEquals(Binding.BootChanged, forAlice.binding("boot-2", "omp", InstanceRead.Read(alice)))
        assertEquals(Binding.Bound, forAlice.rebound("boot-2", "omp", alice).binding("boot-2", "omp", InstanceRead.Read(alice)))
    }

    @Test
    fun reconnectRenewsOnlyTheLinkOfTheSameProvedCoreAgent() {
        val run = "core-node-42+0123456789abcdef0123456789abcdef:13:456"
        val current = "$run-2"
        val instance = alice.copy(source = "herdline-core:omp", start = 123)
        val saved = forAlice.copy(boot = "$run-1", instance = instance)
        val draft = Draft.fromJson(JSONObject(saved.toJson().toString()))
        val same = InstanceRead.Read(instance)
        assertEquals(Binding.InstanceUnknown, draft.binding(current, "omp", unread))
        assertFalse(draft.mayDeliver(draft.binding(current, "omp", same)))
        val renewed = requireNotNull(draft.followed(current, "omp", same))
        assertEquals(saved.copy(boot = current), renewed)
        assertTrue(renewed.mayDeliver(renewed.binding(current, "omp", same)))

        // The same numeric PID and session path do not identify a replacement process.
        val reusedPid = InstanceRead.Read(instance.copy(start = 124))
        assertEquals(Binding.AgentRestarted, draft.binding(current, "omp", reusedPid))
        assertNull(draft.followed(current, "omp", reusedPid))

        val missingBirth = InstanceRead.Read(instance.copy(start = null))
        assertEquals(Binding.InstanceUnknown, draft.binding(current, "omp", missingBirth))
        assertNull(draft.followed(current, "omp", missingBirth))
        // The server PID itself can also be reused after a core restart.
        for (other in listOf("${run.substringBeforeLast(':')}:457-2", "core-node-42-2")) {
            assertEquals(Binding.BootChanged, draft.binding(other, "omp", same))
            assertNull(draft.followed(other, "omp", same))
        }
        assertNull(draft.copy(instance = instance.copy(start = null)).followed(current, "omp", same))
        assertNull(draft.copy(boot = "core-node-42-1").followed(current, "omp", same))

        val queued = draft.copy(sent = SentRecord(draft.text, "r1", true, SentState.Queued, at = 5))
        assertNull(queued.followed(current, "omp", same))
        assertNull(queued.copy(text = "").followed(current, "omp", same))
    }

    @Test
    fun aWrittenDraftNeedsConfirmingWhenAnotherProgramRunsInThePane() {
        assertEquals(Binding.AgentChanged, written.binding("boot-1", null, unread))
        assertEquals(Binding.AgentChanged, written.binding("boot-1", "claude", unread))
        assertEquals(Binding.Bound, forAlice.binding("boot-1", "OMP", InstanceRead.Read(alice)))
    }

    @Test
    fun anEmptyDraftFollowsThePaneAndOfflineWins() {
        assertEquals(Binding.Bound, Draft(boot = "boot-1", agent = "omp").binding("boot-9", null, unread))
        assertEquals(Binding.Offline, written.binding(null, "omp", unread))
    }

    @Test
    fun aDraftGoesOnlyToTheAgentInstanceItWasWrittenFor() {
        assertEquals(Binding.Bound, forAlice.binding("boot-1", "omp", InstanceRead.Read(alice)))
        val newSession = alice.copy(pid = 4200, path = "/h/.omp/agent/sessions/w/b.jsonl")
        assertEquals(Binding.AgentRestarted, forAlice.binding("boot-1", "omp", InstanceRead.Read(newSession)))
        // The same session resumed by another process is another instance too.
        assertEquals(Binding.AgentRestarted, forAlice.binding("boot-1", "omp", InstanceRead.Read(alice.copy(pid = 4200))))
        // Fail closed: nothing goes while the instance cannot be read.
        assertEquals(Binding.InstanceUnknown, forAlice.binding("boot-1", "omp", unread))
        assertEquals(Binding.InstanceUnknown, forAlice.binding("boot-1", "omp", InstanceRead.Read(null)))
        assertFalse(forAlice.mayDeliver(forAlice.binding("boot-1", "omp", unread)))
        // Rebind takes the instance now in the pane.
        val rebound = forAlice.rebound("boot-1", "omp", newSession)
        assertEquals(Binding.Bound, rebound.binding("boot-1", "omp", InstanceRead.Read(newSession)))
    }

    @Test
    fun aDraftWrittenBeforeTheSessionWasReadIsNeverSentToTheSessionReadLater() {
        // Typed while the pane's session was still unread; then a new session starts there.
        val later = alice.copy(pid = 4200, path = "/h/.omp/agent/sessions/w/b.jsonl")
        assertNull(written.followed("boot-1", "omp", InstanceRead.Read(later)))
        assertEquals(Binding.InstanceUnknown, written.binding("boot-1", "omp", InstanceRead.Read(later)))
        assertEquals(Binding.InstanceUnknown, written.binding("boot-1", "omp", unread))
        assertFalse(written.mayDeliver(written.binding("boot-1", "omp", InstanceRead.Read(later))))
        // Only the user's Rebind binds it to the session read now.
        val rebound = written.rebound("boot-1", "omp", later)
        assertTrue(rebound.mayDeliver(rebound.binding("boot-1", "omp", InstanceRead.Read(later))))
        // A plain terminal has no session to read: its draft stays bound.
        val shell = Draft(text = "ls", boot = "boot-1", agent = null)
        assertTrue(shell.mayDeliver(shell.binding("boot-1", null, InstanceRead.Read(null))))
        // An empty draft follows the pane, instance included.
        val empty = Draft(boot = "boot-1", agent = "omp", instance = alice)
        assertEquals(empty.copy(instance = later), empty.followed("boot-1", "omp", InstanceRead.Read(later)))
        assertEquals(Draft(boot = "boot-2", agent = "claude"), empty.followed("boot-2", "claude", unread))
    }

    @Test
    fun aFirstWriteBeforeTheInstanceWasReadIsBoundToTheInstanceReadThen() {
        // A fresh install: the empty draft followed the pane while its instance was unread.
        val typed = Draft(text = "hi", boot = "boot-1", agent = "omp")
        assertEquals(Binding.InstanceUnknown, typed.binding("boot-1", "omp", InstanceRead.Read(alice)))
        val bound = requireNotNull(typed.boundAtFirstWrite("boot-1", "omp", InstanceRead.Read(alice)))
        assertEquals(Binding.Bound, bound.binding("boot-1", "omp", InstanceRead.Read(alice)))
        // Nothing to vouch with, another run or program, a delivery on record, an empty draft: no binding.
        assertNull(typed.boundAtFirstWrite("boot-1", "omp", unread))
        assertNull(typed.boundAtFirstWrite("boot-1", "omp", InstanceRead.Read(null))?.instance)
        assertNull(typed.boundAtFirstWrite("boot-2", "omp", InstanceRead.Read(alice)))
        assertNull(typed.boundAtFirstWrite("boot-1", "claude", InstanceRead.Read(alice)))
        assertNull(typed.copy(sent = SentRecord("hi", "r1", true, SentState.Confirmed, at = 5)).boundAtFirstWrite("boot-1", "omp", InstanceRead.Read(alice)))
        assertNull(Draft(boot = "boot-1", agent = "omp").boundAtFirstWrite("boot-1", "omp", InstanceRead.Read(alice)))
        // A bound draft never changes instance.
        assertNull(forAlice.boundAtFirstWrite("boot-1", "omp", InstanceRead.Read(alice.copy(pid = 1))))
    }

    @Test
    fun aDraftWrittenBeforeHerdrKnewTheSessionBindsToThePanesFirstSession() {
        val typed = Draft(text = "hi", boot = "boot-1", agent = "omp")
        // Herdr names no session yet at the first keystroke: held, waiting for one.
        val waiting = requireNotNull(typed.boundAtFirstWrite("boot-1", "omp", InstanceRead.Read(null)))
        assertEquals(Binding.InstanceUnknown, waiting.binding("boot-1", "omp", InstanceRead.Read(null)))
        assertNull(waiting.followed("boot-1", "omp", InstanceRead.Read(null)))
        assertNull(waiting.followed("boot-1", "omp", unread))
        // Kept across an app restart.
        val back = Draft.fromJson(JSONObject(waiting.toJson().toString()))
        assertEquals(waiting, back)
        // The first session Herdr then names is the one typed to.
        val bound = requireNotNull(back.followed("boot-1", "omp", InstanceRead.Read(alice)))
        assertTrue(bound.mayDeliver(bound.binding("boot-1", "omp", InstanceRead.Read(alice))))
        // Only the first: a later session is a real mismatch and holds it.
        val later = alice.copy(pid = 4200, path = "/h/.omp/agent/sessions/w/b.jsonl")
        assertNull(bound.followed("boot-1", "omp", InstanceRead.Read(later)))
        assertEquals(Binding.AgentRestarted, bound.binding("boot-1", "omp", InstanceRead.Read(later)))
        // Another run or program meanwhile: it never binds on its own.
        for ((run, agent) in listOf("boot-2" to "omp", "boot-1" to "claude")) {
            val dropped = requireNotNull(waiting.followed(run, agent, InstanceRead.Read(alice)))
            assertNull(dropped.instance)
            assertFalse(dropped.mayDeliver(dropped.binding(run, agent, InstanceRead.Read(alice))))
            assertNull(dropped.followed(run, agent, InstanceRead.Read(alice)))
        }
    }

    @Test
    fun aDraftWrittenToANativeHostBeforeItsOmpWroteASessionSendsAndTakesThatOmpsFirstSession() {
        // The core's stand-in for an omp-native host whose OMP has no session yet.
        val host = TranscriptIdentity("p7", "t7", null, "", source = "herdline-core:omp")
        val typed = Draft(text = "hi", boot = "boot-1", agent = "omp")
        val bound = requireNotNull(typed.boundAtFirstWrite("boot-1", "omp", InstanceRead.Read(host)))
        assertTrue(bound.mayDeliver(bound.binding("boot-1", "omp", InstanceRead.Read(host))))
        // The host gone (its link ended): nothing vouches for it.
        assertFalse(bound.mayDeliver(bound.binding("boot-1", "omp", InstanceRead.Read(null))))
        // That OMP's first session, on the same host terminal, is the one typed to.
        val first = TranscriptIdentity("p7", "t7", 4300, "/h/.omp/agent/sessions/w/c.jsonl", source = "herdline-core:omp", start = 9)
        val moved = requireNotNull(bound.followed("boot-1", "omp", InstanceRead.Read(first)))
        assertEquals(first, moved.instance)
        assertTrue(moved.mayDeliver(moved.binding("boot-1", "omp", InstanceRead.Read(first))))
        // Another terminal, another run, or a delivery unsettled: it stays held.
        assertNull(bound.followed("boot-1", "omp", InstanceRead.Read(first.copy(terminalId = "t8"))))
        assertNull(bound.followed("boot-2", "omp", InstanceRead.Read(first)))
        val inFlight = bound.copy(sent = SentRecord("hi", "r1", true, SentState.Queued, at = 5))
        assertNull(inFlight.followed("boot-1", "omp", InstanceRead.Read(first)))
        // A session-named draft never moves to another one this way.
        assertNull(forAlice.followed("boot-1", "omp", InstanceRead.Read(first)))
    }

    @Test
    fun aDraftBoundToANativeHostRebindsSilentlyAfterAnAppRestartToThatHostAndHoldsOnlyForAnotherHost() {
        val run = "core-node-42+0123456789abcdef0123456789abcdef:13:456"
        val current = "$run-2"
        val host = TranscriptIdentity("p7", "t7", null, "", source = "herdline-core:omp")
        // Written to the stand-in, then read back from storage by the restarted app.
        val saved = Draft(text = "hi", boot = "$run-1", agent = "omp", instance = host)
        val draft = Draft.fromJson(JSONObject(saved.toJson().toString()))
        val same = InstanceRead.Read(host)
        // The same host, read again over its new link: no "was restarted", and it renews in place.
        assertEquals(Binding.InstanceUnknown, draft.binding(current, "omp", same))
        val renewed = requireNotNull(draft.followed(current, "omp", same))
        assertEquals(saved.copy(boot = current), renewed)
        assertTrue(renewed.mayDeliver(renewed.binding(current, "omp", same)))
        // Its OMP wrote the session meanwhile: that session, on the same host terminal, takes the draft.
        val first = TranscriptIdentity("p7", "t7", 4300, "/h/.omp/agent/sessions/w/c.jsonl", source = "herdline-core:omp", start = 9)
        assertEquals(Binding.InstanceUnknown, draft.binding(current, "omp", InstanceRead.Read(first)))
        val moved = requireNotNull(draft.followed(current, "omp", InstanceRead.Read(first)))
        assertEquals(saved.copy(boot = current, instance = first), moved)
        assertTrue(moved.mayDeliver(moved.binding(current, "omp", InstanceRead.Read(first))))
        // Another host in the pane (a Restart started a new one): the hold stays.
        val other = InstanceRead.Read(host.copy(terminalId = "t9"))
        assertEquals(Binding.AgentRestarted, draft.binding(current, "omp", other))
        assertNull(draft.followed(current, "omp", other))
        assertNull(draft.followed(current, "omp", InstanceRead.Read(first.copy(terminalId = "t9"))))
        // Another core run: the stand-in vouches for nothing there.
        assertEquals(Binding.BootChanged, draft.binding("core-node-42-2", "omp", same))
        assertNull(draft.followed("core-node-42-2", "omp", same))
    }

    @Test
    fun anUnsettledDeliveryHoldsSendAndInsert() {
        val uncertain = SentRecord("fix the build", "r7", submit = true, SentState.Uncertain, at = 5)
        assertFalse(written.copy(sent = uncertain).mayDeliver(Binding.Bound))
        assertFalse(written.copy(sent = uncertain.copy(state = SentState.Queued)).mayDeliver(Binding.Bound))
        assertTrue(written.copy(sent = uncertain.copy(state = SentState.Confirmed)).mayDeliver(Binding.Bound))
        // Held across a restart: the record reads back as it was.
        val back = Draft.fromJson(JSONObject(written.copy(sent = uncertain).toJson().toString()))
        assertTrue(back.unsettled)
    }

    @Test
    fun theInstanceSurvivesStorage() {
        assertEquals(forAlice, Draft.fromJson(JSONObject(forAlice.toJson().toString())))
        // Drafts stored before instances read back without one.
        assertNull(Draft.fromJson(JSONObject().put("text", "old")).instance)
    }

    @Test
    fun aDeliveryStillQueuedWhenReadBackIsUncertain() {
        val queued = written.copy(sent = SentRecord("fix the build", "r7", submit = true, SentState.Queued, at = 5))
        val back = Draft.fromJson(JSONObject(queued.toJson().toString()))
        assertEquals(SentState.Uncertain, back.sent?.state)
        assertEquals(written.copy(sent = back.sent), back)
    }

    @Test
    fun selectionIsClampedToTheText() {
        val back = Draft.fromJson(JSONObject().put("text", "ab").put("start", 9).put("end", -1))
        assertEquals(2, back.selectionStart)
        assertEquals(0, back.selectionEnd)
    }

    @Test
    fun eachViewedPaneGetsItsOwnDraftAndTheFirstComesBack() {
        // Owner report: text typed for one session followed into another with a "Draft for …" offer.
        val store = DraftStore(MemoryPrefs())
        val p1 = DraftKey("n", "s", "w1:p1")
        store.put(p1, Draft(text = "finish it"))

        val away = composerDestination(bound = p1.pane, viewed = "w2:p1", boundFlying = p1 in store.inFlight.value)
        assertEquals("w2:p1", away)
        assertEquals(null, store.get(DraftKey("n", "s", away!!)))
        // Back on p1: its own draft, untouched.
        assertEquals(p1.pane, composerDestination(bound = away, viewed = p1.pane, boundFlying = false))
        assertEquals("finish it", store.get(p1)?.text)
        // Nothing viewed, as while reconnecting: keep the pane rather than drop it.
        assertEquals("w1:p1", composerDestination(bound = "w1:p1", viewed = null, boundFlying = false))
    }

    @Test
    fun aDeliveryInFlightKeepsTheComposerOnItsPaneUntilItSettles() {
        // QA HB2: the receipt is awaited only in p1's editor; leaving p1 then would drop it.
        val store = DraftStore(MemoryPrefs())
        val p1 = DraftKey("n", "s", "w1:p1")
        store.put(p1, Draft(text = "fix it", sent = SentRecord("fix it", "", submit = true, SentState.Queued, at = 1)))
        store.markInFlight(p1, true)
        val switched = { composerDestination(bound = p1.pane, viewed = "w1:p2", boundFlying = p1 in store.inFlight.value) }

        assertEquals(p1.pane, switched())
        // No answer came: the editor records Uncertain and stops waiting, which lets the composer go.
        store.put(p1, Draft(text = "fix it", sent = SentRecord("fix it", "r1", submit = true, SentState.Uncertain, at = 2)))
        store.markInFlight(p1, false)
        assertEquals("w1:p2", switched())
        assertEquals(emptySet<DraftKey>(), store.inFlight.value)
    }

    @Test
    fun onlyAnUnconfirmedDeliveryOfThisSessionIsHeld() {
        val store = DraftStore(MemoryPrefs())
        fun record(state: SentState) = Draft(text = "fix it", sent = SentRecord("fix it", "", submit = true, state, at = 1))
        SentState.entries.forEach { store.put(DraftKey("n", "s", it.name), record(it)) }
        store.put(DraftKey("n", "s", "none"), Draft(text = "fix it"))
        // The same held state elsewhere is not this session's.
        store.put(DraftKey("n", "other", "w1:p1"), record(SentState.Uncertain))
        store.put(DraftKey("m", "s", "w1:p2"), record(SentState.Queued))

        // In the input box but not in the history (P1) holds the pane too.
        assertEquals(setOf(SentState.Queued.name, SentState.InPane.name, SentState.Uncertain.name), store.held("n", "s"))
    }

    @Test
    fun unlockingPublishesTheHeldDraftChangeWithoutAHostUpdate() {
        val prefs = MemoryPrefs()
        val store = DraftStore(prefs)
        val key = DraftKey("n", "s", "w1:p1")
        val other = DraftKey("n", "other", "w1:p2")
        val queued = Draft(text = "fix it", sent = SentRecord("fix it", "r", true, SentState.Queued, 1))
        store.put(other, queued)
        assertTrue(store.writeAhead(key, queued))
        assertEquals(setOf(key, other), store.unconfirmed.value)

        val restored = DraftStore(prefs)
        assertEquals(setOf(key, other), restored.unconfirmed.value)
        val unlocked = restored.get(key)!!.let { it.copy(sent = it.sent!!.copy(state = SentState.Unlocked)) }
        restored.put(key, unlocked)
        assertEquals(setOf(other), restored.unconfirmed.value)
        assertEquals(emptySet<String>(), restored.held("n", "s"))
        assertEquals("fix it", restored.get(key)?.text)
        assertEquals(SentState.Unlocked, restored.get(key)?.sent?.state)
    }

    @Test
    fun aMovedDraftIsBoundToItsNewPaneAndNeverOverwritesOne() {
        val sent = SentRecord("old", "r1", submit = true, SentState.Confirmed, at = 1)
        val moved = written.copy(selectionStart = 3, selectionEnd = 3).movedOnto(Draft(sent = sent), "boot-2", "claude", now = 9)
        assertEquals(Draft("fix the build", 3, 3, "boot-2", "claude", 9, sent), moved)
        // Onto a chat agent its session is not known yet: held until Rebind.
        assertEquals(Binding.InstanceUnknown, moved?.binding("boot-2", "claude", unread))
        assertNull(written.movedOnto(Draft(text = "theirs"), "boot-1", "omp", now = 9))
    }

    @Test
    fun replacingPutsThisDraftOnThePaneAndKeepsItsReceipt() {
        val sent = SentRecord("old", "r1", submit = true, SentState.Confirmed, at = 1)
        val theirs = Draft(text = "theirs", boot = "boot-1", agent = "omp", sent = sent)
        val moved = written.replacedOnto(theirs, "boot-2", "claude", now = 9)
        assertEquals(Draft("fix the build", 0, 0, "boot-2", "claude", 9, sent), moved)
        assertEquals(Binding.InstanceUnknown, moved.binding("boot-2", "claude", unread))
    }

    @Test
    fun appendingAddsThisDraftAfterTheTargetOwn() {
        val theirs = Draft(text = "theirs", boot = "boot-1", agent = "omp")
        val moved = written.appendedOnto(theirs, "boot-2", "claude", now = 9)
        assertEquals("a\nb", appendText("a", "b"))
        assertEquals("only", appendText("", "only"))
        assertEquals("only", appendText("only", ""))
    }

    @Test
    fun aRestartTheUserAskedForCarriesTheDraftOnlyToTheSameSession() {
        val back = alice.copy(pid = 4200)
        val moved = forAlice.afterRestart("boot-1", "omp", alice, InstanceRead.Read(back).identity)
        assertEquals(Binding.Bound, moved!!.binding("boot-1", "omp", InstanceRead.Read(back)))
        assertEquals(back, moved.instance)
        // Another session file, no read, an unchanged instance or a delivery in flight: the user confirms.
        assertNull(forAlice.afterRestart("boot-1", "omp", alice, alice.copy(pid = 4200, path = "/h/b.jsonl")))
        assertNull(forAlice.afterRestart("boot-1", "omp", alice, null))
        assertNull(forAlice.afterRestart("boot-1", "omp", alice, alice))
        val inFlight = forAlice.copy(sent = SentRecord("fix the build", "r1", true, SentState.Uncertain, 1L))
        assertNull(inFlight.afterRestart("boot-1", "omp", alice, back))
    }

    @Test
    fun aSendNotConfirmedDeliveredOutlivesTheProcessWithItsDraft() {
        // The editor emptied into the bubble; the process dies before any answer.
        val store = DraftStore(MemoryPrefs())
        val key = DraftKey("n", "s", "w1:p1")
        val photo = DraftAttachment("a1", "content://x/1", AttachmentKind.IMAGE, "qa-photo.png", 10)
        val onItsWay = PendingSend("r1", "fix the build", listOf(photo), 7, PendingState.Sending)
        store.put(key, Draft().withPending(onItsWay))
        // Only a pending send left: the draft is kept, not dropped as empty.
        val back = store.get(key)!!
        // Read back after the process went, its answer can never come here: not confirmed.
        assertEquals(listOf(onItsWay.copy(state = PendingState.Unconfirmed)), back.pending)
        // A failed one stays failed; one the history showed leaves.
        assertEquals(PendingState.Failed, back.pendingAt("r1", PendingState.Failed).pending.single().state)
        assertEquals(emptyList<PendingSend>(), back.withoutPending(listOf("r1")).pending)
        store.put(key, back.withoutPending(listOf("r1")))
        assertNull(store.get(key))
    }

    @Test
    fun aDeletedHostsDraftIsNeverWrittenBackByALateSave() {
        val store = DraftStore(MemoryPrefs())
        val gone = DraftKey("gone", "s", "w1:p1")
        val kept = DraftKey("kept", "s", "w1:p1")
        store.put(gone, Draft("typed"))
        store.put(kept, Draft("typed"))
        val scheduled = store.generation(gone)
        store.forgetNode("gone")
        // A controller that outlived the host still saves on release, or writes ahead on a tap.
        store.put(gone, Draft("typed"), scheduled)
        store.put(gone, Draft("typed"))
        assertFalse(store.writeAhead(gone, Draft("typed")))
        assertNull(store.get(gone))
        assertEquals("typed", store.get(kept)?.text)
    }
}
