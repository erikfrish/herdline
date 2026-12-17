package io.github.erikfrish.herdline.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentControlTest {
    private val modelsReply = """{"ok":true,"current":{"provider":"anthropic","id":"opus","name":"Opus","contextWindow":200000,"reasoning":true},
        "thinking":"default","levels":["default","low","high"],
        "items":[{"provider":"anthropic","id":"opus","name":"Opus","contextWindow":200000,"reasoning":true},{"provider":"local","id":"tiny","name":"Tiny"}],"total":2}"""
    private val contextReply = """{"ok":true,"context":{"tokens":40000,"contextWindow":200000,"percent":20.0}}"""
    private val capsReply = """{"ok":true,"caps":["models","context","rewind"]}"""

    private fun control(calls: MutableList<Pair<String, Map<String, Any>>>, answer: (String) -> String?) =
        ServerAgentControl({ op, extra -> calls += op to extra; answer(op) }, CoroutineScope(Dispatchers.Unconfined))

    @Test
    fun `refresh reads the server's models, effort levels, context and caps`() = runBlocking {
        val calls = mutableListOf<Pair<String, Map<String, Any>>>()
        val c = control(calls) {
            when (it) {
                "models" -> modelsReply
                "context" -> contextReply
                "caps" -> capsReply
                else -> """{"ok":true}"""
            }
        }
        c.refresh()
        assertEquals(true, c.supported.value)
        assertEquals(true, c.rewindSupported.value)
        assertEquals(listOf("default", "low", "high"), c.models.value?.levels)
        assertEquals("opus", c.models.value?.current?.id)
        assertEquals(20.0, c.context.value?.percent!!, 0.0)
        assertEquals(listOf("models", "context", "caps"), calls.map { it.first })
        assertNull(c.rewind("msg_2"))
        assertEquals("rewind" to mapOf<String, Any>("entry" to "msg_2"), calls.last())
    }

    @Test
    fun `a pane the line cannot serve stays unsupported and is not asked for context`() = runBlocking {
        val calls = mutableListOf<Pair<String, Map<String, Any>>>()
        val c = control(calls) { """{"ok":false,"reason":"unsupported"}""" }
        c.refresh()
        c.refresh()
        assertEquals(false, c.supported.value)
        assertEquals(listOf("models"), calls.map { it.first })
        // A server that is only not up yet is not a verdict on the pane.
        val waiting = control(mutableListOf()) { """{"ok":false,"reason":"needs_server"}""" }
        waiting.refresh()
        assertNull(waiting.supported.value)
    }

    @Test
    fun `an effort is set through set_thinking and shown at once, a refusal leaves it`() = runBlocking {
        val calls = mutableListOf<Pair<String, Map<String, Any>>>()
        var reply = """{"ok":true,"thinking":"low"}"""
        val c = control(calls) { if (it == "models") modelsReply else if (it == "context") contextReply else if (it == "caps") capsReply else reply }
        c.refresh()
        assertTrue(c.cycleThinking())
        assertEquals("low", c.models.value?.thinking)
        assertEquals("set_thinking" to mapOf<String, Any>("level" to "low"), calls.last())
        reply = """{"ok":false,"reason":"invalid"}"""
        assertFalse(c.setEffort("max"))
        assertEquals("low", c.models.value?.thinking)
    }

    @Test
    fun `a refused pick puts the old model back`() = runBlocking {
        val c = control(mutableListOf()) { if (it == "models") modelsReply else if (it == "context") contextReply else if (it == "caps") capsReply else """{"ok":false,"reason":"uncertain"}""" }
        c.refresh()
        val tiny = c.models.value!!.items.first { it.id == "tiny" }
        val refusal = async(start = CoroutineStart.UNDISPATCHED) { c.rejectedPicks.first() }
        c.pick(tiny)
        assertEquals(tiny, withTimeout(1000) { refusal.await() })
        assertEquals("opus", c.models.value?.current?.id)
        c.close()
    }

    @Test
    fun `a Codex off the shared server says so until it is attached, and is no verdict on the pane`() = runBlocking {
        var reply = """{"ok":false,"reason":"codex_not_attached"}"""
        val c = control(mutableListOf()) { if (it == "models") reply else contextReply }
        c.refresh()
        assertTrue(c.notAttached.value)
        assertNull(c.supported.value)
        reply = modelsReply
        c.refresh()
        assertFalse(c.notAttached.value)
        assertEquals(true, c.supported.value)
        // Any other refusal is not that hint.
        reply = """{"ok":false,"reason":"unavailable"}"""
        c.refresh()
        assertFalse(c.notAttached.value)
    }
}
