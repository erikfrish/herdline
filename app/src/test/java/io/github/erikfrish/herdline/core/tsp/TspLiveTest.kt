package io.github.erikfrish.herdline.core.tsp

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The client over a fake link: what it writes for the field and what it takes back from omp's editor. */
class TspLiveTest {
    private fun dockWithEditor(text: String): JSONObject {
        val dock = JSONObject(javaClass.getResource("/tsp/dock.json")!!.readText())
        fun walk(n: JSONObject) {
            if (n.optString("k") == "editor") n.getJSONObject("p").put("text", text).put("cursor", text.length)
            n.optJSONArray("c")?.let { for (i in 0 until it.length()) walk(it.getJSONObject(i)) }
        }
        walk(dock)
        return dock
    }

    // omp's queue under its composer, as omp 19.4.4 draws a waiting steer.
    private fun queue(vararg texts: String) = JSONObject().put("id", "dock/4").put("k", "col").put("p", JSONObject().put("role", "omp.queue"))
        .put("c", org.json.JSONArray(texts.mapIndexed { i, t ->
            JSONObject().put("id", "dock/4/Steering%2F$i").put("k", "row").put("p", JSONObject().put("role", "omp.queue.item").put("title", "Steering"))
                .put("c", org.json.JSONArray(listOf(
                    JSONObject().put("id", "dock/4/Steering%2F$i/icon").put("k", "icon").put("p", JSONObject().put("name", "send")),
                    JSONObject().put("id", "dock/4/Steering%2F$i/text").put("k", "text").put("p", JSONObject().put("text", t)),
                    JSONObject().put("id", "dock/4/Steering%2F$i/edit").put("k", "row").put("c", org.json.JSONArray().put(JSONObject().put("id", "dock/4/Steering%2F$i/edit/1").put("k", "text").put("p", JSONObject().put("text", "Edit")))),
                )))
        }))

    private fun view(rev: Int, text: String, vararg queued: String) =
        JSONObject().put("rev", rev).put("available", true).put("open", true).put("surface", "s:1")
            .put("dock", dockWithEditor(text).also { if (queued.isNotEmpty()) it.getJSONArray("c").put(queue(*queued)) }).toString()

    private class Link {
        val answers = LinkedBlockingQueue<String>()
        val written = CopyOnWriteArrayList<JSONObject>()
        @Volatile var last: String = """{"rev":0,"available":false}"""
        var dropped = false

        fun poll(@Suppress("UNUSED_PARAMETER") pane: String, since: Long, @Suppress("UNUSED_PARAMETER") wait: Long): String {
            answers.poll(200, TimeUnit.MILLISECONDS)?.let { last = it }
            return last
        }

        fun events(kind: String) = written.map { it.getJSONObject("ev") }.filter { it.getString("ev") == kind }
    }

    private suspend fun until(what: String, check: () -> Boolean) {
        withTimeout(5_000) { while (!check()) delay(10) }
    }

    @Test
    fun fieldIsMirroredIntoOmpsEditorAndCompletionIsTakenBack() = runBlocking {
        val link = Link()
        link.answers.add(view(1, ""))
        val live = TspLive("p1", link::poll, { _, m -> link.written.add(JSONObject(m)); true }, { link.dropped = true })
        val job = launch { live.hold() }
        withTimeout(5_000) { live.view.first { it.available } }

        live.mirror("/mo", 3)
        until("first edit") { link.events("edit").size == 1 }
        link.events("edit")[0].let {
            assertEquals("dock/composer/0/line/input", it.getString("id"))
            assertEquals("/mo", it.getString("text"))
            assertEquals(0, it.getInt("len"))
            assertEquals("s:1", it.getString("sf"))
        }

        // typing on replaces the whole text; omp's copy is what the last edit left
        live.mirror("/mod", 4)
        until("second edit") { link.events("edit").size == 2 }
        assertEquals(3, link.events("edit")[1].getInt("len"))

        // a tap on a completion item: nothing pending is lost, then the select goes
        live.mirror("/mode", 5)
        live.accept("dock/composer/0/^complete/0/list", "dock/composer/0/^complete/0/list/model")
        until("select") { link.events("select").size == 1 }
        assertEquals(3, link.events("edit").size)
        assertEquals("dock/composer/0/^complete/0/list/model", link.events("select")[0].getString("item"))

        // omp applied it to its own editor: the field takes the text over
        val pulled = launch { assertEquals(TspPulled("/model ", 7), live.pulled.first()) }
        delay(100)
        link.answers.add(view(2, "/model "))
        withTimeout(5_000) { pulled.join() }

        // our send path takes the text: omp's editor is emptied first, once
        live.clearEditor()
        until("clear") { link.events("edit").size == 4 }
        link.events("edit")[3].let {
            assertEquals("", it.getString("text"))
            assertEquals(7, it.getInt("len"))
        }
        live.clearEditor()
        delay(150)
        assertEquals(4, link.events("edit").size)
        job.cancel()
    }

    @Test
    fun desktopEditsInOmpsEditorSyncDirectlyToPhone() = runBlocking {
        val link = Link()
        link.answers.add(view(1, ""))
        val live = TspLive("p2", link::poll, { _, m -> link.written.add(JSONObject(m)); true }, { })
        val job = launch { live.hold() }
        withTimeout(5_000) { live.view.first { it.available } }
        val pulled = launch { assertEquals(TspPulled("typed at the desk", 17), live.pulled.first()) }
        delay(100)
        link.answers.add(view(2, "typed at the desk"))
        withTimeout(5_000) { pulled.join() }
        // Mirroring the synced text back from the phone writes nothing redundant to desktop.
        live.mirror("typed at the desk", 17)
        delay(150)
        assertTrue(link.events("edit").isEmpty())
        job.cancel()
    }

    @Test
    fun initialDesktopDraftIsPulledOnAttach() = runBlocking {
        val link = Link()
        link.answers.add(view(1, "already typed"))
        val live = TspLive("p2b", link::poll, { _, m -> link.written.add(JSONObject(m)); true }, { })
        val pulled = launch { assertEquals(TspPulled("already typed", 13, initial = true), live.pulled.first()) }
        val job = launch { live.hold() }
        withTimeout(5_000) { pulled.join() }
        job.cancel()
    }

    @Test
    fun delayedEchoOfOlderPhoneEditNeverUndoesNewerTyping() = runBlocking {
        val link = Link()
        link.answers.add(view(1, ""))
        val live = TspLive("p2c", link::poll, { _, m -> link.written.add(JSONObject(m)); true }, { })
        val job = launch { live.hold() }
        withTimeout(5_000) { live.view.first { it.available } }

        live.mirror("ab", 2)
        until("first write") { link.events("edit").size == 1 }
        live.mirror("abc", 3)
        until("second write") { link.events("edit").size == 2 }

        var pulled = false
        val watcher = launch { live.pulled.first(); pulled = true }
        delay(600)
        // Stale echo of "ab" arrives after LOCAL_ECHO_MS: must not revert "abc".
        link.answers.add(view(2, "ab"))
        delay(200)
        assertFalse(pulled)
        watcher.cancel()
        job.cancel()
    }

    @Test
    fun aSteerOmpsStopPutBackIntoItsEditorIsGivenBackOnceAndNothingIsWritten() = runBlocking {
        val link = Link()
        link.answers.add(view(1, "", "native stop"))
        val live = TspLive("p4", link::poll, { _, m -> link.written.add(JSONObject(m)); true }, { })
        val job = launch { live.hold() }
        withTimeout(5_000) { live.view.first { it.available } }
        assertEquals(listOf("native stop"), tspQueued(live.view.value.dock))
        val got = CopyOnWriteArrayList<TspReturned>()
        val watcher = launch { live.returned.collect { got += it } }
        delay(100)
        // Stop: the queue empties and omp's editor holds the steer.
        link.answers.add(view(2, "native stop"))
        until("returned") { got.size == 1 }
        assertEquals(TspReturned(listOf("native stop"), "native stop", 11), got[0])
        link.answers.add(view(3, "native stop"))
        delay(400)
        assertEquals(1, got.size)
        // omp's editor already holds it: the field taking it over writes nothing back.
        live.mirror("native stop", 11)
        delay(300)
        assertTrue(link.events("edit").isEmpty())
        watcher.cancel()
        job.cancel()
    }

    @Test
    fun aSteerTheTurnTookGivesNothingBack() = runBlocking {
        val link = Link()
        link.answers.add(view(1, "", "go on"))
        val live = TspLive("p5", link::poll, { _, m -> link.written.add(JSONObject(m)); true }, { })
        val job = launch { live.hold() }
        withTimeout(5_000) { live.view.first { it.available } }
        var returned = false
        val watcher = launch { live.returned.first(); returned = true }
        delay(100)
        link.answers.add(view(2, ""))
        delay(500)
        assertFalse(returned)
        watcher.cancel()
        job.cancel()
    }

    @Test
    fun noLinkMeansNothingIsWritten() = runBlocking {
        val link = Link()
        val live = TspLive("p3", link::poll, { _, m -> link.written.add(JSONObject(m)); true }, { })
        live.mirror("hi", 2)
        live.action("x", "status.model")
        delay(300)
        assertTrue(link.written.isEmpty())
        assertFalse(live.view.value.available)
    }
}
