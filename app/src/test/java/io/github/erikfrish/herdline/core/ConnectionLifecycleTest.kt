package io.github.erikfrish.herdline.core

import io.github.erikfrish.herdline.data.Node
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionLifecycleTest {
    private class FakeLink : NativeLink {
        val events = LinkedBlockingQueue<String>()
        val connects = AtomicInteger()
        val polls = AtomicInteger()
        val disconnected = LinkedBlockingQueue<Long>()
        var onConnect: () -> Unit = {}

        override fun connect(configJson: String): Long {
            connects.incrementAndGet()
            onConnect()
            return 7
        }
        override fun nextEvent(session: Long, timeoutMs: Int): String? {
            polls.incrementAndGet()
            return events.poll(20, TimeUnit.MILLISECONDS)
        }
        var frameFails = false
        override fun takeFrame(session: Long): ByteArray? =
            if (frameFails) throw IllegalStateException("bad frame") else null
        override fun takeView(session: Long): String? = "[]"
        override fun resize(session: Long, cols: Int, rows: Int, cellWidth: Int, cellHeight: Int) {}
        override fun disconnect(session: Long) { disconnected.add(session) }
    }

    private val node = Node(name = "n", address = "h", user = "u")

    @Test fun closeBeforeStartNeverConnectsOrPumps() {
        val link = FakeLink()
        val c = Connection(node, link)
        c.close()
        c.start("{}")
        c.fail("late")
        c.settingUp()
        assertEquals(0, link.connects.get())
        assertEquals(0, link.polls.get())
        assertFalse(c.state.value is Connection.State.Failed)
        assertFalse(c.state.value is Connection.State.SettingUp)
        assertTrue(c.isClosed)
    }

    @Test fun aSessionOpenedAfterCloseIsEndedAtOnceAndNotPumped() {
        val link = FakeLink()
        val c = Connection(node, link)
        link.onConnect = { c.close() }
        c.start("{}")
        assertEquals(7L, link.disconnected.poll(2, TimeUnit.SECONDS))
        Thread.sleep(100)
        assertEquals(0, link.polls.get())
        assertTrue(c.isClosed)
    }

    @Test fun aMalformedEventIsReportedAndThePumpKeepsGoing() = runBlocking {
        val link = FakeLink()
        val c = Connection(node, link)
        val got = java.util.Collections.synchronizedList(ArrayList<Connection.Event>())
        val collector = launch(Dispatchers.Default, start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { c.events.collect { got.add(it) } }
        c.start("{}")
        link.events.add("""{"type":"snapshot"}""") // view that ShellView.parse cannot read
        link.events.add("not json")
        link.frameFails = true
        link.events.add("""{"type":"frame"}""") // parser failure that is not a JSONException
        link.events.add("""{"type":"bell"}""")
        withTimeout(5_000) { while (got.none { it is Connection.Event.Bell }) delay(5) }
        assertEquals(3, got.count { it is Connection.Event.Problem })
        collector.cancel()
        c.close()
    }
}
