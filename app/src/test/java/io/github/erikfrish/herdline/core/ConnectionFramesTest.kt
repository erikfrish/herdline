package io.github.erikfrish.herdline.core

import io.github.erikfrish.herdline.data.Node
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Off screen a busy pane's frames cost nothing: taken from the core, held, and shown once the app is. */
class ConnectionFramesTest {
    private val bytes = checkNotNull(javaClass.classLoader?.getResourceAsStream("frame-v1.bin")).readBytes()

    private inner class FrameLink : FakeNativeLink() {
        val events = LinkedBlockingQueue<String>()
        val taken = AtomicInteger()
        override fun nextEvent(session: Long, timeoutMs: Int): String? = events.poll(20, TimeUnit.MILLISECONDS)
        override fun takeFrame(session: Long): ByteArray {
            taken.incrementAndGet()
            return bytes
        }
    }

    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 2_000
        while (!condition()) {
            check(System.currentTimeMillis() < until) { "timed out" }
            Thread.sleep(5)
        }
    }

    @Test fun framesWhileTheAppIsHiddenAreTakenButPublishedOnlyWhenItShows() {
        val link = FrameLink()
        val c = Connection(Node(name = "n", address = "h", user = "u"), link)
        c.showFrames(false)
        c.start("{}")
        repeat(3) { link.events.add("""{"type":"frame"}""") }
        // The core's mailbox is emptied, so nothing queues there, yet nothing is drawn.
        waitFor { link.taken.get() == 3 }
        Thread.sleep(50)
        assertNull(c.frame.value)
        // Shown again: the newest frame is there at once, without waiting for the next one.
        c.showFrames(true)
        assertNotNull(c.frame.value)
        assertEquals(3, link.taken.get())
        c.close()
    }
}

