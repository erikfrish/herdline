package io.github.erikfrish.herdline.core

import io.github.erikfrish.herdline.data.HerdrConfigSeen
import io.github.erikfrish.herdline.data.MemoryPrefs
import io.github.erikfrish.herdline.data.Node
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The config notice: read from the core, told once per change per host, undone with the sums it carried. */
class HerdrConfigNoticeTest {
    private val changed = """{"type":"herdr_config","change":"changed","id":"changed:9 30",""" +
        """"keys":["ui.pane_scrollbars"],"before":"1 0","after":"9 30"}"""

    private class Link : FakeNativeLink() {
        val events = LinkedBlockingQueue<String>()
        val undos = LinkedBlockingQueue<List<String>>()
        var answer = """{"result":"restored"}"""
        override fun nextEvent(session: Long, timeoutMs: Int): String? = events.poll(20, TimeUnit.MILLISECONDS)
        override fun undoHerdrConfig(session: Long, before: String, after: String): String {
            undos.add(listOf(before, after))
            return answer
        }
    }

    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 2_000
        while (!condition()) {
            check(System.currentTimeMillis() < until) { "timed out" }
            Thread.sleep(5)
        }
    }

    @Test fun aChangeIsHeldForALateScreenAndUndoneWithItsOwnSums() = runBlocking {
        val link = Link()
        val c = Connection(Node(name = "n", address = "h", user = "u"), link)
        c.start("{}")
        link.events.add(changed)
        waitFor { c.herdrConfig.value != null }
        val notice = c.herdrConfig.value as HerdrConfigNotice.Changed
        assertEquals(listOf("ui.pane_scrollbars"), notice.keys)

        assertEquals(HerdrConfigUndo.Restored, c.undoHerdrConfig(notice))
        assertEquals(listOf("1 0", "9 30"), link.undos.poll())
        link.answer = """{"result":"changed_since"}"""
        assertEquals(HerdrConfigUndo.ChangedSince, c.undoHerdrConfig(notice))
        c.close()
    }

    @Test fun neededLinesKeepTheirSection() {
        val needed = HerdrConfigNotice.parse(
            org.json.JSONObject("""{"type":"herdr_config","change":"needed","id":"needed:5 3","section":"ui","lines":"pane_scrollbars = false"}"""),
        )
        assertEquals(HerdrConfigNotice.Needed("needed:5 3", "ui", "pane_scrollbars = false"), needed)
        val top = HerdrConfigNotice.parse(
            org.json.JSONObject("""{"type":"herdr_config","change":"needed","id":"needed:0 0","section":null,"lines":"[ui]\npane_scrollbars = false"}"""),
        ) as HerdrConfigNotice.Needed
        assertEquals(null, top.section)
    }

    @Test fun eachChangeIsToldOncePerHostEvenAcrossRestarts() {
        val prefs = MemoryPrefs()
        val seen = HerdrConfigSeen(prefs)
        assertTrue(seen.firstTime("n1", "changed:9 30"))
        assertFalse("the next connect reports nothing new", seen.firstTime("n1", "changed:9 30"))
        assertTrue("another host is told on its own", seen.firstTime("n2", "changed:9 30"))
        assertFalse("an app restart keeps what was told", HerdrConfigSeen(prefs).firstTime("n1", "changed:9 30"))
        assertTrue("a new change is told again", HerdrConfigSeen(prefs).firstTime("n1", "needed:5 3"))
    }
}
