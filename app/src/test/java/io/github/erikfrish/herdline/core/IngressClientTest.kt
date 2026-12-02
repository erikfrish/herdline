package io.github.erikfrish.herdline.core

import io.github.erikfrish.herdline.data.Node
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class IngressClientTest {
    private class Link(var reply: String = """{"endpoint":"live","withdrawn":true}""") : FakeNativeLink() {
        val sent = LinkedBlockingQueue<JSONObject>()
        override fun ingress(session: Long, requestJson: String): String {
            sent.add(JSONObject(requestJson))
            return reply
        }
        override fun nextEvent(session: Long, timeoutMs: Int): String? {
            Thread.sleep(10)
            return null
        }
    }

    private val node = Node(name = "n", address = "h", user = "u")
    private val instance = TranscriptIdentity("p1", "t1", null, "/f")

    private fun target(withInstance: Boolean = true) =
        Connection.ComposerTarget(node.id, node.session, "b1", "p1", "omp", instance.takeIf { withInstance })

    private fun live(link: Link): Connection = Connection(node, link, Dispatchers.Unconfined).also {
        it.start("{}")
    }

    @Test fun oneCallPutsOpTargetAndExtrasOnTheWire() = runBlocking {
        val link = Link("""{"endpoint":"live","result":"cancelled","dialogId":"d1"}""")
        val c = live(link)
        val result = c.ingressCancelDialog(target(), "d1")
        assertEquals("cancelled", result.getOrNull())
        val request = link.sent.poll(2, TimeUnit.SECONDS)!!
        assertEquals("dialog_cancel", request.getString("op"))
        assertEquals("d1", request.getString("dialogId"))
        assertEquals("p1", request.getString("pane"))
        assertEquals(node.id, request.getString("node"))
        c.close()
    }

    @Test fun withdrawUsesTheRequestIdAsTheCallId() = runBlocking {
        val link = Link()
        val c = live(link)
        assertEquals(true, c.ingressWithdraw(target(), "req-9").getOrNull())
        assertEquals("req-9", link.sent.poll(2, TimeUnit.SECONDS)!!.getString("id"))
        c.close()
    }

    @Test fun noLinkAsksNothingAndFailsAsNotConnected() = runBlocking {
        val link = Link()
        val c = Connection(node, link, Dispatchers.Unconfined)
        val failure = c.ingressAbort(target()).exceptionOrNull()
        assertEquals(HostError.NotConnected, failure?.hostError)
        assertEquals(IngressSend.Refused("not_connected"), c.ingressSend(target(), "i", "t", emptyList(), "auto"))
        assertTrue(link.sent.isEmpty())
    }

    @Test fun anotherNodesTargetIsNeverAsked() = runBlocking {
        val link = Link()
        val c = live(link)
        val other = target().copy(nodeId = "elsewhere")
        assertEquals(HostError.NotConnected, c.ingressState(other).exceptionOrNull()?.hostError)
        assertTrue(link.sent.isEmpty())
        c.close()
    }

    @Test fun withoutAnInstanceThereIsNoEndpointToName() = runBlocking {
        val link = Link()
        val c = live(link)
        assertEquals(IngressSend.Absent, c.ingressSend(target(false), "i", "t", emptyList(), "auto"))
        assertEquals(IngressProbe.Absent, c.ingressState(target(false)).getOrNull())
        assertEquals(HostError.NotConnected, c.ingressAbort(target(false)).exceptionOrNull()?.hostError)
        assertTrue(link.sent.isEmpty())
        c.close()
    }
}
