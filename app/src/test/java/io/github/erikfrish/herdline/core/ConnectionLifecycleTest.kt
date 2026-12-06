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
    private class FakeLink : FakeNativeLink() {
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
        // The collector appends on another thread: read the list under its lock.
        withTimeout(5_000) { while (synchronized(got) { got.none { it is Connection.Event.Bell } }) delay(5) }
        assertEquals(3, synchronized(got) { got.count { it is Connection.Event.Problem } })
        collector.cancel()
        c.close()
    }

    @Test fun aNativeFailureInTheEventPumpEndsTheLinkNotTheApp() {
        val link = object : FakeNativeLink() {
            val disconnected = LinkedBlockingQueue<Long>()
            override fun nextEvent(session: Long, timeoutMs: Int): String? = throw java.io.IOException("native call panicked")
            override fun disconnect(session: Long) { disconnected.add(session) }
        }
        val uncaught = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught.set(e) }
        try {
            val c = Connection(node, link)
            c.start("{}")
            assertEquals(7L, link.disconnected.poll(2, TimeUnit.SECONDS))
            assertEquals(Connection.State.Disconnected("native call panicked"), c.state.value)
            assertFalse(c.isClosed)
            assertEquals(null, uncaught.get())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
    }

    @Test fun typedTextOrAPasteTheCoreRefusesIsReportedAsNotSent() {
        var takes = false
        val link = object : FakeNativeLink() {
            override fun nextEvent(session: Long, timeoutMs: Int): String? { Thread.sleep(20); return null }
            override fun text(session: Long, pane: String?, text: String) = takes
            override fun paste(session: Long, pane: String?, text: String) = takes
        }
        val c = Connection(node, link)
        // No session yet: nothing can be sent.
        assertFalse(c.paste(null, "make"))
        c.start("{}")
        assertFalse(c.text(null, "ls"))
        assertFalse(c.paste(null, "rm -rf build/tmp"))
        takes = true
        assertTrue(c.text(null, "ls"))
        assertTrue(c.paste(null, "rm -rf build/tmp"))
        c.close()
        assertFalse(c.paste(null, "make"))
    }
}
