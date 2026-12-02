package io.github.erikfrish.herdline.ui.chat.tsp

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

    private fun view(rev: Int, text: String) =
        JSONObject().put("rev", rev).put("available", true).put("open", true).put("surface", "s:1").put("dock", dockWithEditor(text)).toString()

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
    fun ompsOwnTextChangeIsLeftAloneWhenNoCompletionWasTaken() = runBlocking {
        val link = Link()
        link.answers.add(view(1, ""))
        val live = TspLive("p2", link::poll, { _, m -> link.written.add(JSONObject(m)); true }, { })
        val job = launch { live.hold() }
        withTimeout(5_000) { live.view.first { it.available } }
        var pulled = false
        val watcher = launch { live.pulled.first(); pulled = true }
        link.answers.add(view(2, "typed at the desk"))
        delay(500)
        assertFalse(pulled)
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
