package io.github.erikfrish.herdline.service

import io.github.erikfrish.herdline.core.ChatDialog
import io.github.erikfrish.herdline.data.LockDetail
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShadeAnswersTest {
    private fun approval(wire: Int? = 1) = ChatDialog.parse(
        JSONObject(
            """{"dialogId":"a1","kind":"approve","submittable":true,"title":"Allow tool: bash",
               "message":"Allow tool: bash\nrm -rf build","options":["once","session","deny"]${if (wire == null) "" else ",\"approvalWire\":$wire"}}""",
        ),
    )

    private fun question(options: List<String>, multi: Boolean = false, extraField: Boolean = false): ChatDialog {
        val choice = """{"kind":"choice","name":"db","label":[{"text":"Database"}],"required":true,"multi":$multi,
            "options":[${options.joinToString(",") { """{"value":"${it.lowercase()}","label":[{"text":"$it"}]}""" }}]}"""
        val text = """{"kind":"text","name":"note","type":"text","required":false}"""
        val fields = if (extraField) "$choice,$text" else choice
        return ChatDialog.parse(
            JSONObject("""{"dialogId":"q1","kind":"form","submittable":true,"title":"Pick","form":{"sections":[],"fields":[$fields],"hidden":[["mode","private"]]}}"""),
        )
    }

    private val texts = object : ShadeTexts {
        override fun approved(tool: String?) = "Approved" + (tool?.let { " · $it" } ?: "")
        override fun denied(tool: String?) = "Denied" + (tool?.let { " · $it" } ?: "")
        override fun answered(label: String?) = "Answered" + (label?.let { " · $it" } ?: "")
        override fun answeredElsewhere() = "Already answered"
    }

    @Test
    fun `an approval offers Deny and an Approve that needs unlock, sending what the card sends`() {
        val q = shadeQuestion(listOf(approval())) as ShadeQuestion.Approval
        assertEquals("bash", q.tool)
        assertTrue("rm -rf build" in q.prompt)
        val actions = shadeActions(q, "Deny", "Approve", showsWords = false)
        assertEquals(listOf(ACTION_DENY to false, ACTION_APPROVE to true), actions.map { it.id to it.unlock })
        assertEquals("once", shadeAnswer(q, ACTION_APPROVE)!!.get("approval"))
        assertEquals("deny", shadeAnswer(q, ACTION_DENY)!!.get("approval"))
        assertNull(shadeAnswer(q, "option:0"))
    }

    @Test
    fun `an approval the agent cannot take from Herdline only opens the app`() {
        assertTrue(shadeQuestion(listOf(approval(wire = null))) is ShadeQuestion.Open)
    }

    @Test
    fun `a single choice of up to three options gets one button each, answered as the form submits`() {
        val q = shadeQuestion(listOf(question(listOf("Postgres", "SQLite")))) as ShadeQuestion.Choice
        val actions = shadeActions(q, "Deny", "Approve", showsWords = true)
        assertEquals(listOf("Postgres", "SQLite"), actions.map { it.label })
        assertTrue(actions.all { it.unlock })
        val data = shadeAnswer(q, actions[1].id)!!.getJSONObject("data")
        assertEquals("sqlite", data.get("db"))
        assertEquals("private", data.get("mode"))
        // Locked below Full, the agent's option words stay off the lock screen.
        assertTrue(shadeActions(q, "Deny", "Approve", showsWords = false).isEmpty())
    }

    @Test
    fun `more options, a multi choice or a second field open the app at the question`() {
        assertTrue(shadeQuestion(listOf(question(listOf("A", "B", "C", "D")))) is ShadeQuestion.Open)
        assertTrue(shadeQuestion(listOf(question(listOf("A", "B"), multi = true))) is ShadeQuestion.Open)
        assertTrue(shadeQuestion(listOf(question(listOf("A", "B"), extraField = true))) is ShadeQuestion.Open)
        assertTrue(shadeQuestion(listOf(question(listOf("A very long option label that won't fit", "B")))) is ShadeQuestion.Open)
        assertNull(shadeQuestion(emptyList()))
    }

    @Test
    fun `only a submitted answer reads as taken, and names the tool only under Full`() {
        val q = shadeQuestion(listOf(approval())) as ShadeQuestion.Approval
        assertEquals(ShadeResult.Done("Approved · bash"), shadeResult(q, ACTION_APPROVE, "submitted", LockDetail.Full, texts))
        assertEquals(ShadeResult.Done("Denied"), shadeResult(q, ACTION_DENY, "submitted", LockDetail.NamesOnly, texts))
        assertEquals(ShadeResult.Done("Already answered"), shadeResult(q, ACTION_APPROVE, "answered", LockDetail.Full, texts))
        assertEquals(ShadeResult.Refused, shadeResult(q, ACTION_APPROVE, "invalid", LockDetail.Full, texts))
        assertEquals(ShadeResult.Refused, shadeResult(q, ACTION_APPROVE, null, LockDetail.Full, texts))
        val c = shadeQuestion(listOf(question(listOf("Postgres", "SQLite")))) as ShadeQuestion.Choice
        assertEquals(ShadeResult.Done("Answered · SQLite"), shadeResult(c, "option:1", "submitted", LockDetail.Full, texts))
    }
}
