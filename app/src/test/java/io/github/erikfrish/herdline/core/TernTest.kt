package io.github.erikfrish.herdline.core

import io.github.erikfrish.herdline.data.Backend
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.ui.terminal.TerminalReadiness
import io.github.erikfrish.herdline.ui.terminal.terminalReadiness
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TernTest {
    private val view = """
        {"revision":1,"boot":"b","focused_pane":"p1","workspaces":[],"agents":[],
         "tabs":[{"id":"t","workspace":"w","number":1,"label":"","zoomed":false,"focused":true,"status":"idle",
                  "layout":{"split":{"axis":"row","ratio":0.25,"a":{"leaf":"p1"},"b":{"split":{"axis":"column","ratio":0.5,"a":{"leaf":"p2"},"b":{"leaf":"p3"}}}}}},
                 {"id":"u","workspace":"w","number":2,"label":"x","zoomed":false,"focused":false,"status":"idle","layout":null}],
         "panes":[{"id":"p1","workspace":"w","tab":"t","label":null,"cwd":null,"focused":true,"interactive":true,
                   "unsupported":null,"tern":{"program":"zsh","exited":null,"keep_open":false,"cols":80,"rows":24,"active":true,"omp_session_file":"/f.jsonl"}},
                  {"id":"p2","workspace":"w","tab":"t","label":"sh · exit 3","cwd":null,"focused":false,"interactive":false,
                   "unsupported":"terminal_finished","tern":{"program":null,"exited":3,"keep_open":true,"cols":40,"rows":10,"active":false,"omp_session_file":null}}]}
    """.trimIndent()

    @Test
    fun aTernViewKeepsItsSplitTreeAndPaneFacts() {
        val v = ShellView.parse(view)
        val split = v.tabs[0].layout as Layout.Split
        assertTrue(split.horizontal)
        assertEquals(0.25, split.ratio, 0.0)
        assertEquals(Layout.Leaf("p1"), split.a)
        assertFalse((split.b as Layout.Split).horizontal)
        assertNull(v.tabs[1].layout)
        val (live, ended) = v.panes
        assertEquals("/f.jsonl", live.tern?.ompSessionFile)
        assertEquals(3, ended.tern?.exited)
        assertTrue(ended.tern?.keepOpen == true)
        assertTrue(live.takesInput && !ended.takesInput)
        // An empty tab label is named by its pane, never blank.
        assertTrue(v.tabTitle("t").isNotBlank())
    }

    @Test
    fun aLiveTernPaneTakesTypingOnceDrawnAndAnEndedOneShowsItsCard() {
        val (live, ended) = ShellView.parse(view).panes
        assertEquals(TerminalReadiness.Ready, terminalReadiness(live, connected = true, framed = true))
        assertEquals(TerminalReadiness.Ended, terminalReadiness(ended, connected = true, framed = true))
        assertEquals(TerminalReadiness.Waiting, terminalReadiness(live, connected = true, framed = false))
    }

    @Test
    fun ternOffersWhatItsMapNamesAndRefusesTheRest() {
        val caps = Capabilities.parse(JSONObject("""{"pane.focus":null,"tab.create":null,"pane.rename":"unsupported_backend"}"""), Backend.Tern)
        assertNull(caps.reason("pane.focus"))
        assertNull(caps.reason("tab.create"))
        assertEquals(ReasonCode.UNSUPPORTED_BACKEND, caps.reason("pane.rename"))
        assertEquals(ReasonCode.UNSUPPORTED_BACKEND, caps.reason("workspace.rename"))
    }

    @Test
    fun openCodeHasNoTerminalViewUnlessItsMapSaysSo() {
        val caps = Capabilities.parse(JSONObject("""{"chat.send":null}"""), Backend.OpenCode)
        assertNull(caps.reason("chat.send"))
        assertFalse(caps.supports("terminal.view"))
    }

    @Test
    fun anOpenCodeNodeIsSavedAsOpenCodeAndNeedsNoSessionName() {
        val base = """{"id":"n","name":"","address":"h","user":"u""""
        assertEquals(Backend.OpenCode, Node.fromJson(JSONObject("""$base,"backend":"opencode"}""")).backend)
        assertTrue(Node.validSession(Backend.OpenCode, ""))
    }

    @Test
    fun aTernNodeIsSavedAsTernAndNeedsNoSessionName() {
        val base = """{"id":"n","name":"","address":"h","user":"u""""
        assertEquals(Backend.Tern, Node.fromJson(JSONObject("""$base,"backend":"tern"}""")).backend)
        assertTrue(Node.validSession(Backend.Tern, ""))
        assertFalse(Node.validSession(Backend.Herdr, ""))
    }

    private class Link : FakeNativeLink() {
        val events = LinkedBlockingQueue<String>()
        val requests = ArrayList<String>()
        val visible = ArrayList<Boolean>()
        override fun nextEvent(session: Long, timeoutMs: Int): String? = events.poll(20, TimeUnit.MILLISECONDS)
        override fun request(session: Long, method: String, paramsJson: String): String {
            requests.add(method)
            return "r"
        }
        override fun setVisible(session: Long, visible: Boolean) { this.visible.add(visible) }
    }

    @Test
    fun ternMissingEndsTheLinkAndAnUnofferedChangeIsRefusedWithoutBeingSent() = runBlocking {
        val link = Link()
        val c = Connection(Node(name = "n", address = "h", user = "u", backendKey = "tern"), link)
        c.start("{}")
        link.events.add(
            """{"type":"connected","server_version":"0.9","backend":"tern","capabilities":{"pane.focus":null,"tab.create":null,"workspace.rename":"unsupported_backend"}}""",
        )
        val deadline = System.currentTimeMillis() + 5_000
        while (c.state.value !is Connection.State.Connected && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertEquals(Backend.Tern, (c.state.value as Connection.State.Connected).backend)
        assertEquals(
            RequestReply.Refused(ReasonCode.UNSUPPORTED_BACKEND),
            c.awaitRequest("workspace.rename", JSONObject(), 1_000),
        )
        assertTrue(link.requests.isEmpty())
        c.setVisible(true)
        assertEquals(listOf(true), link.visible)
        link.events.add("""{"type":"tern_missing"}""")
        while (c.state.value !is Connection.State.TernMissing && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertEquals(Connection.State.TernMissing, c.state.value)
        c.close()
    }

    @Test
    fun ternNamesAreShortPlacesAndAnEndedCommandIsCutNeverItsExit() {
        fun pane(label: String) = Pane(
            "p", "w", "t", label, null, false,
            tern = TernPane(null, null, false, 80, 24, false, null),
        )
        assertEquals("…/work", ternLabel(pane("/tmp/herdline-lab/tern-lab/work")))
        assertEquals("make", ternLabel(pane("make")))
        val ended = ternLabel(pane("sh -c 'echo a very long command line here; exit 3' · exit 3"))!!
        assertTrue(ended, ended.endsWith("… · exit 3"))
        assertTrue(ended.length < 40)
        assertEquals("ls · exit 0", ternLabel(pane("ls · exit 0")))
        assertNull(ternLabel(Pane("p", "w", "t", "/a/b", null, false)))
    }
}
