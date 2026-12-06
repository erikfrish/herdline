package io.github.erikfrish.herdline.data

import io.github.erikfrish.herdline.core.ChatAnswerOption
import io.github.erikfrish.herdline.core.ChatFormAnswer
import io.github.erikfrish.herdline.core.ImageSource
import io.github.erikfrish.herdline.core.MarkerKind
import io.github.erikfrish.herdline.core.OmpContext
import io.github.erikfrish.herdline.core.TranscriptBlock
import io.github.erikfrish.herdline.core.TranscriptEntry
import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.core.TranscriptKind
import io.github.erikfrish.herdline.core.TranscriptSteer
import io.github.erikfrish.herdline.core.TranscriptSubagent
import io.github.erikfrish.herdline.core.TranscriptSubagentEnd
import io.github.erikfrish.herdline.core.TranscriptTodoPhase
import io.github.erikfrish.herdline.core.TranscriptTodoTask
import io.github.erikfrish.herdline.core.TranscriptUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PageCacheTest {
    @get:Rule val folder = TemporaryFolder()

    private val identity = TranscriptIdentity("p1", "t1", 42, "/s/a.jsonl")
    private val key = PageKey("node", "main", "p1")
    private var now = 10_000L
    private val scheduled = mutableListOf<Pair<Long, () -> Unit>>()

    private fun cache(dir: File = folder.root, maxBytes: Int = PageCache.MAX_BYTES, maxPanes: Int = PageCache.MAX_PANES) =
        PageCache(dir, maxBytes = maxBytes, maxPanes = maxPanes, clock = { now }, later = { delay, run -> scheduled += delay to run })

    private fun entry(at: Long, text: String = "line $at") =
        TranscriptEntry(null, null, at * 100, at * 100 + 99, TranscriptKind.Message, "assistant", listOf(TranscriptBlock.Text(text, false)))

    private fun PageCache.save(key: PageKey, entries: List<TranscriptEntry>, boot: String = "b1", id: TranscriptIdentity = identity) {
        record(key, boot, id, entries, hasOlder = false)
        runScheduled()
    }

    private fun runScheduled() {
        val due = scheduled.toList()
        scheduled.clear()
        due.forEach { it.second() }
    }

    @Test
    fun `a saved page reads back whole, every block kind included, as a reset page with the same offsets`() {
        val rich = TranscriptEntry(
            "e1", "e0", 0, 500, TranscriptKind.Message, "assistant",
            listOf(
                TranscriptBlock.Text("hi", true),
                TranscriptBlock.Thinking("hmm", false),
                TranscriptBlock.ToolCall("c1", "bash", "{\"cmd\":\"ls\"}", "list", false),
                TranscriptBlock.ToolResult(
                    "c1", "bash", "out", isError = true, images = listOf(TranscriptBlock.Image(2, ImageSource.Inline(10))), truncated = false,
                    exitCode = 2, answers = listOf(ChatFormAnswer("db", "Which?", "pg", listOf(ChatAnswerOption("pg", true)))), timedOut = true,
                    subagents = listOf(TranscriptSubagent("s1", agent = "task", status = "completed", durationMs = 5, requests = 3, exitCode = 0)),
                ),
                TranscriptBlock.Image(1, ImageSource.Blob("a".repeat(64))),
                TranscriptBlock.Image(3, ImageSource.Unreadable),
                TranscriptBlock.Marker(MarkerKind.Done, "", false),
            ),
            timestamp = 7, usage = TranscriptUsage(1, 2, 3, 0.5, 4, 5, 6, 7), stopReason = "stop", steer = TranscriptSteer.Live,
            subagentEnds = listOf(TranscriptSubagentEnd("s1", "completed", 9)), model = "m", provider = "p",
        )
        val todos = listOf(TranscriptTodoPhase("Build", listOf(TranscriptTodoTask("a", "pending"))))
        val c = cache()
        c.record(key, "b1", identity, listOf(rich), hasOlder = true, todos = todos, context = OmpContext(10, 100, 10.0))
        runScheduled()
        val back = cache().load(key)!!
        assertEquals("b1", back.boot)
        assertEquals(listOf(rich), back.page.entries)
        assertTrue(back.page.reset)
        assertTrue(back.page.hasOlder)
        assertEquals(todos, back.page.todos)
        assertEquals(OmpContext(10, 100, 10.0), back.page.context)
        assertEquals(identity, back.page.identity)
    }

    @Test
    fun `only the newest sixty entries are kept, and the page then has older ones`() {
        val c = cache()
        c.save(key, (1L..100L).map { entry(it) })
        val page = c.load(key)!!.page
        assertEquals((41L..100L).map { it * 100 }, page.entries.map { it.offset })
        assertEquals(4100L, page.start)
        assertTrue(page.hasOlder)
    }

    @Test
    fun `a page over the byte bound drops its oldest entries until it fits, and one that never fits is not saved`() {
        val c = cache(maxBytes = 4_000)
        c.save(key, (1L..20L).map { entry(it, "x".repeat(500)) })
        val page = c.load(key)!!.page
        assertTrue(page.entries.size in 1..7)
        assertEquals(2000L, page.entries.last().offset)
        assertTrue(File(folder.root, key.file).length() <= 4_000)
        val other = PageKey("node", "main", "p2")
        c.save(other, listOf(entry(1, "y".repeat(10_000))))
        assertNull(c.load(other))
    }

    @Test
    fun `past the pane bound the least recently used pane goes first`() {
        val c = cache(maxPanes = 2)
        val a = PageKey("n", "s", "a")
        val b = PageKey("n", "s", "b")
        val d = PageKey("n", "s", "d")
        c.save(a, listOf(entry(1)))
        c.save(b, listOf(entry(1)))
        // Reading a marks it used: b is now the oldest.
        assertNotNull(c.load(a))
        c.save(d, listOf(entry(1)))
        assertNotNull(c.load(a))
        assertNull(c.load(b))
        assertNotNull(c.load(d))
        // The order survives a new process.
        cache(maxPanes = 2).save(PageKey("n", "s", "e"), listOf(entry(1)))
        assertNull(cache().load(a))
    }

    @Test
    fun `a page is current only for the same boot and agent session`() {
        val c = cache()
        c.save(key, listOf(entry(1)))
        val cached = c.load(key)!!
        assertTrue(cached.continuedBy("b1", identity.copy(pid = 43, terminalId = "t2")))
        assertFalse(cached.continuedBy("b2", identity))
        assertFalse(cached.continuedBy("b1", identity.copy(path = "/s/new.jsonl")))
        assertFalse(cached.continuedBy("b1", identity.copy(agent = "claude")))
    }

    @Test
    fun `writes for one pane come at most every two seconds, the latest winning`() {
        val c = cache()
        c.save(key, listOf(entry(1)))
        now += 500
        c.record(key, "b1", identity, listOf(entry(1), entry(2)), hasOlder = false)
        c.record(key, "b1", identity, listOf(entry(1), entry(2), entry(3)), hasOlder = false)
        assertEquals(listOf(1_500L), scheduled.map { it.first })
        assertEquals(1, c.load(key)!!.page.entries.size)
        runScheduled()
        assertEquals(3, c.load(key)!!.page.entries.size)
    }

    @Test
    fun `another format version or a broken file reads as none and is removed`() {
        val c = cache()
        c.save(key, listOf(entry(1)))
        val file = File(folder.root, key.file)
        file.writeText(file.readText().replace("\"v\":1", "\"v\":99"))
        assertNull(cache().load(key))
        assertFalse(file.exists())
        file.writeText("{not json")
        assertNull(cache().load(key))
        assertFalse(file.exists())
    }

    @Test
    fun `deleting a host forgets only its pages`() {
        val c = cache()
        val mine = PageKey("gone", "s", "p")
        val kept = PageKey("other", "s", "p")
        c.save(mine, listOf(entry(1)))
        c.save(kept, listOf(entry(1)))
        c.forgetNode("gone")
        assertNull(c.load(mine))
        assertNotNull(c.load(kept))
        c.clear()
        assertNull(c.load(kept))
    }
}
