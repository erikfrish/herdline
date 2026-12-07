package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Agent
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.Pane
import io.github.erikfrish.herdline.core.PaneKind
import io.github.erikfrish.herdline.core.ReasonCode
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.TranscriptDetached
import io.github.erikfrish.herdline.core.TranscriptDetachment
import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.core.TranscriptPage
import io.github.erikfrish.herdline.core.TranscriptPending
import io.github.erikfrish.herdline.core.TranscriptRefusal
import io.github.erikfrish.herdline.core.TranscriptRefused
import io.github.erikfrish.herdline.core.UnboundReason
import io.github.erikfrish.herdline.ui.chat.ChatKept
import io.github.erikfrish.herdline.ui.chat.detachedCauseRes
import io.github.erikfrish.herdline.ui.chat.refusalWords
import io.github.erikfrish.herdline.ui.chat.unboundRes
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ChatProbeTest {
    @Test
    fun `only a proved session opens Chat, every other answer keeps Terminal and says why`() {
        assertEquals(ProbeOutcome.Bound, probeOutcome(Result.success(page(probed("a")))))
        assertNull(probeHintRes(ProbeOutcome.Bound))
        for (reason in UnboundReason.entries) {
            val refused = probeOutcome(Result.failure(TranscriptRefused(TranscriptRefusal.Unbound(reason))))
            assertEquals(ProbeOutcome.Refused(reason), refused)
            assertEquals(unboundRes(reason), probeHintRes(refused))
        }
        assertEquals(R.string.chat_probe_fresh, probeHintRes(probeOutcome(Result.failure(TranscriptPending()))))
        assertEquals(R.string.chat_probe_failed, probeHintRes(probeOutcome(Result.failure(IOException("link")))))
        // Another refusal kind proves no session either: Terminal, not a refusal of the wrong kind.
        assertEquals(ProbeOutcome.Failed, probeOutcome(Result.failure(TranscriptRefused(TranscriptRefusal.OutsideHome))))
    }

    @Test
    fun `each unbound reason has its own words, never the general refusal`() {
        val words = UnboundReason.entries.map(::unboundRes)
        assertEquals(words.size, words.toSet().size)
        assertFalse(R.string.chat_refused_general in words)
        for (reason in UnboundReason.entries) {
            assertEquals(unboundRes(reason), refusalWords(TranscriptRefusal.Unbound(reason), "OMP").res)
            assertEquals(unboundRes(reason), detachedCauseRes(TranscriptDetachment.Refused(reason)))
        }
        assertNull(detachedCauseRes(TranscriptDetachment.Rebound))
    }

    @Test
    fun `a bound hookless pane opens Chat only in its boot and while still hookless`() {
        val hookless = view("b1", chat = ReasonCode.HOOKLESS_OMP)
        assertTrue(hooklessOmp(hookless, PANE))
        assertFalse(chatOpens(hookless, PANE, boundBoot = null))
        assertTrue(chatOpens(hookless, PANE, boundBoot = "b1"))
        // A restarted daemon may reuse the pane id.
        assertFalse(chatOpens(view("b2", chat = ReasonCode.HOOKLESS_OMP), PANE, boundBoot = "b1"))
        // Another reason against Chat: the binding says nothing.
        assertFalse(chatOpens(view("b1", chat = ReasonCode.IDENTITY_UNKNOWN), PANE, boundBoot = "b1"))
        // Hooked now: the full Chat path, whatever was bound.
        assertFalse(hooklessOmp(view("b1", chat = null), PANE))
        assertTrue(chatOpens(view("b1", chat = null), PANE, boundBoot = null))
        // Not OMP in the pane any more.
        assertFalse(chatOpens(view("b1", chat = ReasonCode.HOOKLESS_OMP, agent = "codex"), PANE, boundBoot = "b1"))
    }

    @Test
    fun `a desktop panel Chat reads is Chat only, and only while Chat reads it`() {
        // The omp-native mod's OMP: a mod panel with a confirmed instance.
        assertTrue(chatOnly(view("b1", chat = null, kind = PaneKind.Mod), PANE))
        // A panel Chat cannot read, or a terminal pane Chat reads, keeps the choice of views.
        assertFalse(chatOnly(view("b1", chat = ReasonCode.IDENTITY_UNKNOWN, kind = PaneKind.Mod), PANE))
        assertFalse(chatOnly(view("b1", chat = null), PANE))
    }

    @Test
    fun `an omp-native tab whose omp ended keeps its tab and offers no Chat or Terminal choice`() {
        // Two tabs: the desktop shows tab 1's terminal, the phone reads the native tab whose host was killed.
        val ended = ShellView(
            revision = 1, boot = "b1", focusedWorkspace = "w", focusedTab = "t1", focusedPane = "d1", updateAvailable = null,
            workspaces = emptyList(), tabs = emptyList(),
            panes = listOf(
                Pane("d1", "w", "t1", null, null, true),
                Pane(PANE, "w", "t2", null, null, false, kind = PaneKind.Mod, chat = ReasonCode.IDENTITY_UNKNOWN, unsupported = ReasonCode.NATIVE_ENDED),
            ),
            agents = emptyList(),
        )
        // Terminal shows the ended tab's card, never the desktop's pane on another tab.
        assertEquals(PANE, terminalPane(PANE, "d1", ended))
        // A pane read that is not an ended native tab follows the desktop, as before.
        assertEquals("d1", terminalPane("d1", "d1", ended))
        assertEquals("d1", terminalPane(PANE, "d1", view("b1", chat = null, kind = PaneKind.Mod)))
        assertEquals("d1", terminalPane(null, "d1", ended))
        // No toggle on a native tab, ended or live, Chat-readable or not; a terminal pane keeps it.
        assertTrue(nativePane(ended, PANE))
        assertTrue(nativePane(view("b1", chat = null, kind = PaneKind.Mod), PANE))
        assertFalse(nativePane(ended, "d1"))
        assertFalse(nativePane(ended, null))
    }

    @Test
    fun `a native omp on Tern says why in Terminal and is read in Chat whenever Chat can read it`() {
        // What tern/view.rs publishes for an omp drawing its UI as Tern surfaces.
        fun tern(chat: String?) = ShellView.parse(
            """
            {"revision":1,"boot":"b1","focused_pane":"$PANE","workspaces":[],"tabs":[],
             "agents":[{"pane":"$PANE","workspace":"w","tab":"t","name":null,"agent":"omp","title":null,"status":"idle","focused":true}],
             "panes":[{"id":"$PANE","workspace":"w","tab":"t","label":null,"cwd":null,"focused":true,
                       "kind":"mod","chat":${chat?.let { "\"$it\"" } ?: "null"},"unsupported":"mod_panel","interactive":false}]}
            """.trimIndent(),
        )
        val unread = tern(ReasonCode.IDENTITY_UNKNOWN)
        val pane = unread.panes.single()
        assertFalse(pane.takesInput)
        // Chat cannot read it: Terminal is the view, and it shows the card instead of a blank grid.
        assertFalse(chatOnly(unread, PANE))
        assertEquals(ReasonCode.MOD_PANEL, unsupportedShown(pane, chatMode = false))
        assertEquals(R.string.hc_mod_panel_title, unsupportedTitle(ReasonCode.MOD_PANEL))
        assertEquals(R.string.hc_reason_mod_panel, coreReasonRes(ReasonCode.MOD_PANEL))
        // Chat reads it: Chat only, and the reason against the terminal is not shown there.
        val read = tern(null)
        assertTrue(chatOnly(read, PANE))
        assertNull(unsupportedShown(read.panes.single(), chatMode = true))
    }

    @Test
    fun `detached keeps the last confirmed page until a tap identifies anew`() = runBlocking {
        val kept = ChatKept()
        val first = probed("/s/one.jsonl")
        kept.identify({ Result.success(page(first)) }, PANE)
        assertEquals(first, kept.history?.identity)

        kept.readNext({ Result.failure(TranscriptDetached(TranscriptDetachment.Rebound)) }, PANE)
        assertEquals(TranscriptDetachment.Rebound, kept.read.detached)
        assertEquals(first, kept.history?.identity)
        assertNull(kept.read.problem)

        // A tap that still proves nothing: the frozen page stays, with the reason now.
        kept.identify({ Result.failure(TranscriptRefused(TranscriptRefusal.Unbound(UnboundReason.LeaseNotHeld))) }, PANE)
        assertEquals(TranscriptDetachment.Refused(UnboundReason.LeaseNotHeld), kept.read.detached)
        assertEquals(first, kept.history?.identity)

        // A tap that proves another session shows only that one, never merged with the frozen page.
        val second = probed("/s/two.jsonl")
        kept.identify({ request ->
            assertTrue(request.isNull("expect"))
            Result.success(page(second))
        }, PANE)
        assertNull(kept.read.detached)
        assertEquals(second, kept.history?.identity)
        assertNotEquals(first, kept.history?.identity)
    }

    private fun probed(path: String) = TranscriptIdentity(PANE, "t1", 42, path, source = TranscriptIdentity.PROBE_SOURCE, start = 7)

    private fun page(identity: TranscriptIdentity): TranscriptPage = TranscriptPage.parse(
        JSONObject()
            .put("identity", identity.toJson())
            .put("reset", true)
            .put("size", 10)
            .put("start", 0)
            .put("end", 10)
            .put("entries", org.json.JSONArray())
            .toString(),
    )

    private fun view(boot: String, chat: String?, agent: String = "omp", kind: PaneKind = PaneKind.Terminal) = ShellView(
        revision = 1, boot = boot, focusedWorkspace = "w", focusedTab = "t", focusedPane = PANE, updateAvailable = null,
        workspaces = emptyList(), tabs = emptyList(),
        panes = listOf(Pane(PANE, "w", "t", null, null, true, kind = kind, chat = chat)),
        agents = listOf(Agent(PANE, "w", "t", null, agent, null, AgentStatus.Idle, true)),
    )

    private companion object {
        const val PANE = "p1"
    }
}
