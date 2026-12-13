package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.ChatDialog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatApprovalTest {
    private fun approval(options: String, grants: String = "", submittable: Boolean = true, wire: Int? = 1) = ChatDialog.parse(
        JSONObject(
            """{"dialogId":"a1","kind":"approve","source":"ui","submittable":$submittable,
               "title":"Allow tool: bash\nCommand: rm -rf build","message":"Allow tool: bash\nCommand:\nrm -rf build\nls",
               "options":$options${if (grants.isEmpty()) "" else ",\"grants\":$grants"}${if (wire == null) "" else ",\"approvalWire\":$wire"}}""",
        ),
    )

    @Test
    fun `an approval offers OMP's own answers, each sent as OMP takes it`() {
        val prompt = approvalPrompt(approval("""["once","session","deny"]"""))!!
        assertEquals("Allow tool: bash", prompt.title)
        assertEquals("Command:\nrm -rf build\nls", prompt.details)
        assertEquals(listOf(ApprovalChoice.Once, ApprovalChoice.Session, ApprovalChoice.Deny), prompt.choices)
        assertEquals(listOf("once", "session", "deny"), prompt.choices.map { approvalAnswer(it).get("approval") })
        assertFalse(prompt.onceBesideGrants)
        assertTrue(prompt.answerable)
    }

    @Test
    fun `an agent that loaded an older Chat integration gets no answer it would refuse`() {
        // Its snapshot has no approvalWire: that copy hands `{approval}` to OMP as it came, and OMP refuses it.
        val prompt = approvalPrompt(approval("""["once","deny"]""", wire = null))!!
        assertFalse(prompt.answerable)
        assertEquals("Allow tool: bash", prompt.title)
    }

    @Test
    fun `without a session answer offered there is no session button, and grants come in OMP's order`() {
        val grants = """[{"scope":"folder","label":"Approve Directory: ~/src","alwaysLabel":"Always Approve Directory: ~/src"},
                         {"scope":"target","label":"Approve File","alwaysLabel":"Always Approve File"}]"""
        val prompt = approvalPrompt(approval("""["once","deny"]""", grants))!!
        val folder = ApprovalGrant("folder", "Approve Directory: ~/src", "Always Approve Directory: ~/src")
        val file = ApprovalGrant("target", "Approve File", "Always Approve File")
        assertEquals(
            listOf(
                ApprovalChoice.Once,
                ApprovalChoice.Grant(folder, always = false), ApprovalChoice.Grant(file, always = false),
                ApprovalChoice.Grant(folder, always = true), ApprovalChoice.Grant(file, always = true),
                ApprovalChoice.Deny,
            ),
            prompt.choices,
        )
        val always = approvalAnswer(ApprovalChoice.Grant(folder, always = true)).getJSONObject("approval")
        assertEquals("folder", always.getString("grant"))
        assertTrue(always.getBoolean("always"))
        assertTrue(prompt.onceBesideGrants)
    }

    @Test
    fun `a snapshot Chat cannot answer truthfully shows no approval buttons`() {
        assertNull(approvalPrompt(approval("""["once","deny"]""", submittable = false)))
        assertNull(approvalPrompt(approval("""["session","deny"]""")))
        assertNull(approvalPrompt(approval("""["once"]""")))
        val form = ChatDialog.parse(JSONObject("""{"dialogId":"f","kind":"formDialog","submittable":true,"options":["once","deny"]}"""))
        assertNull(approvalPrompt(form))
    }

    @Test
    fun `a tap shows pending at once, never a result, and a refusal brings the choices back with its reason`() {
        assertEquals(ApprovalFace.Choosing(null), approvalFace(null, null))
        assertEquals(ApprovalFace.Pending(ApprovalChoice.Deny), approvalFace(ApprovalChoice.Deny, null))
        assertEquals(ApprovalFace.Choosing("invalid"), approvalFace(ApprovalChoice.Once, "invalid"))
        assertEquals(ApprovalFace.Choosing("not_open"), approvalFace(ApprovalChoice.Session, "not_open"))
        assertEquals(ApprovalFace.Choosing(FORM_UNCONFIRMED), approvalFace(ApprovalChoice.Once, FORM_UNCONFIRMED))
    }

    @Test
    fun `only the host's confirmation turns an answer into Approved or Denied`() {
        val prompt = ApprovalPrompt("Allow tool: bash", "", listOf(ApprovalChoice.Once, ApprovalChoice.Deny), answerable = true)
        assertTrue(approvalSettled(prompt, approvalAnswer(ApprovalChoice.Once)).approved)
        assertTrue(approvalSettled(prompt, approvalAnswer(ApprovalChoice.Session)).approved)
        val grant = ApprovalChoice.Grant(ApprovalGrant("folder", "f", "F"), always = true)
        assertTrue(approvalSettled(prompt, approvalAnswer(grant)).approved)
        val denied = approvalSettled(prompt, approvalAnswer(ApprovalChoice.Deny))
        assertFalse(denied.approved)
        assertEquals("Allow tool: bash", denied.title)
    }

    @Test
    fun `a long command starts folded to its head`() {
        val short = "Command:\nls"
        assertFalse(approvalFolds(short))
        val long = (1..20).joinToString("\n") { "line $it" }
        assertTrue(approvalFolds(long))
        val head = approvalHead(long)
        assertTrue(head.startsWith("line 1\n"))
        assertFalse("line 9" in head)
        assertTrue(approvalFolds("x".repeat(APPROVAL_FOLD_CHARS + 1)))
    }

    @Test
    fun `a turn waiting on an answer still runs, so Chat keeps its Stop`() {
        assertTrue(turnRuns(AgentStatus.Working))
        assertTrue(turnRuns(AgentStatus.Blocked))
        assertFalse(turnRuns(AgentStatus.Idle))
        assertFalse(turnRuns(AgentStatus.Done))
        assertFalse(turnRuns(null))
    }
}
