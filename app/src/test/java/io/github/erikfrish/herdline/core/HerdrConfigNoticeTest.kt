package io.github.erikfrish.herdline.core

import io.github.erikfrish.herdline.data.HerdrConfigSeen
import io.github.erikfrish.herdline.data.MemoryPrefs
import io.github.erikfrish.herdline.data.Node
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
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

    @Test fun aChangeOutlivesItsConnectionAndIsUndoneWithItsOwnSums() = runBlocking {
        val link = Link()
        val node = Node(name = "n", address = "h", user = "u")
        val c = Connection(node, link)
        c.start("{}")
        link.events.add(changed)
        waitFor { HerdrConfigPending.byNode.value[node.id] != null }
        // A reconnect at start-up replaces the Connection; the untold notice stays for the screen.
        c.close()
        val notice = HerdrConfigPending.byNode.value[node.id] as HerdrConfigNotice.Changed
        assertEquals(listOf("ui.pane_scrollbars"), notice.keys)
        HerdrConfigPending.told(node.id, notice)
        assertEquals(null, HerdrConfigPending.byNode.value[node.id])

        val next = Connection(node, link)
        next.start("{}")
        assertEquals(HerdrConfigUndo.Restored, next.undoHerdrConfig(notice))
        assertEquals(listOf("1 0", "9 30"), link.undos.poll())
        link.answer = """{"result":"changed_since","backup":null}"""
        assertEquals(HerdrConfigUndo.ChangedSince(null), next.undoHerdrConfig(notice))
        // A refused undo names the user's copy from before the change, which it kept.
        link.answer = """{"result":"changed_since","backup":"/home/dev/.config/herdr/config.toml.herdline-backup"}"""
        assertEquals(HerdrConfigUndo.ChangedSince("/home/dev/.config/herdr/config.toml.herdline-backup"), next.undoHerdrConfig(notice))
        next.close()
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

    @Test fun linesAddedOnTheHostTakeBackOnlyTheRequestForThem() {
        val node = "settled-node"
        val settled = HerdrConfigNotice.parse(org.json.JSONObject("""{"type":"herdr_config","change":"settled","id":"settled"}"""))
        assertEquals(HerdrConfigNotice.Settled, settled)
        val needed = HerdrConfigNotice.Needed("needed:5 3", "ui", "pane_scrollbars = false")
        HerdrConfigPending.put(node, needed)
        HerdrConfigPending.put(node, HerdrConfigNotice.Settled)
        assertEquals(null, HerdrConfigPending.byNode.value[node])
        // A change still to tell is not lost to the next connect finding the config settled.
        val change = HerdrConfigNotice.Changed("changed:9 30", listOf("ui.pane_scrollbars"), "1 0", "9 30")
        HerdrConfigPending.put(node, change)
        HerdrConfigPending.put(node, HerdrConfigNotice.Settled)
        assertEquals(change, HerdrConfigPending.byNode.value[node])
        HerdrConfigPending.told(node, change)
    }

    @Test fun aNoticeCountsAsToldOnlyOnceItsShowFinished() = runBlocking {
        val prefs = MemoryPrefs()
        val seen = HerdrConfigSeen(prefs)
        var shows = 0
        // The screen goes or is rebuilt while the snackbar waits or shows: the notice is still to tell.
        val cut = launch { seen.tell("n1", "changed:9 30") { shows++; awaitCancellation() } }
        yield()
        cut.cancelAndJoin()
        assertEquals(1, shows)
        assertEquals("shown once it is seen out", "done", seen.tell("n1", "changed:9 30") { shows++; "done" })
        assertEquals(null, seen.tell("n1", "changed:9 30") { shows++; "again" })
        assertEquals("an app restart keeps what was told", null, HerdrConfigSeen(prefs).tell("n1", "changed:9 30") { shows++; "again" })
        assertEquals(2, shows)
        assertEquals("another host is told on its own", "n2", seen.tell("n2", "changed:9 30") { "n2" })
        assertEquals("a new change is told again", "new", HerdrConfigSeen(prefs).tell("n1", "needed:5 3") { "new" })
    }
}
