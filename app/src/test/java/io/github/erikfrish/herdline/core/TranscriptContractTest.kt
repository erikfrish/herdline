package io.github.erikfrish.herdline.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Reads the answers the Rust core wrote to `contracts/fixtures/transcript/`
 * (`transcript/contract_tests.rs`): a renamed or dropped field there fails here.
 */
class TranscriptContractTest {
    private fun fixture(name: String): String {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "contracts/fixtures/transcript/$name.json") }
            .first { it.isFile }
        return file.readText()
    }

    private fun refusal(name: String): TranscriptRefusal =
        try {
            TranscriptPage.parse(fixture(name))
            fail("$name parsed as a page")
            error("unreachable")
        } catch (e: TranscriptRefused) {
            e.refusal
        }

    @Test
    fun claudes_context_rides_the_page_and_an_absent_one_stays_null() {
        val json = org.json.JSONObject(fixture("page"))
        assertNull(TranscriptPage.parse(json.toString()).context)
        json.put("context", org.json.JSONObject("""{"tokens":40000,"contextWindow":200000,"percent":20.0,"model":"claude-opus-4"}"""))
        assertEquals(OmpContext(40000, 200000, 20.0), TranscriptPage.parse(json.toString()).context)
    }

    @Test
    fun a_page_keeps_every_field_the_app_reads() {
        val page = TranscriptPage.parse(fixture("page"))
        assertEquals(TranscriptIdentity("w1:p1", "term_1", 4242, "/home/u/.omp/agent/sessions/-work/s.jsonl", start = 918273), page.identity)
        assertTrue(page.reset)
        assertFalse(page.hasOlder)
        assertEquals(listOf(0L, 100L, 400L, 700L), page.entries.map { it.offset })
        assertEquals(listOf(100L, 400L, 700L, 800L), page.entries.map { it.end })

        val (user, assistant, result, compaction) = page.entries
        assertEquals(TranscriptSteer.Steering, user.steer)
        assertEquals(listOf(TranscriptBlock.Text("fix the parser", false)), user.blocks)
        assertEquals(TranscriptKind.Compaction, compaction.kind)

        assertEquals("opus", assistant.model)
        assertEquals("anthropic", assistant.provider)
        assertEquals("toolUse", assistant.stopReason)
        assertEquals(TranscriptUsage(1200, 340, 1540, 0.0123, 800, 64, 5400, 420), assistant.usage)
        assertEquals(
            listOf(
                TranscriptBlock.Thinking("look at the lexer first", false),
                TranscriptBlock.Text("Reading it now.", true),
                TranscriptBlock.ToolCall("call-1", "bash", "{\"command\":\"cargo test\"}", "Running the tests", false),
                TranscriptBlock.Image(3, ImageSource.Inline(2048)),
                TranscriptBlock.Marker(MarkerKind.StoppedByYou, "", false),
            ),
            assistant.blocks,
        )

        val tool = result.blocks[0] as TranscriptBlock.ToolResult
        assertEquals("3 passed", tool.text)
        assertEquals(0L, tool.exitCode)
        assertEquals(2, tool.images.size)
        assertEquals(1, tool.answers.size)
        assertEquals("Core", tool.answers[0].answer)
        assertEquals(
            TranscriptSubagent("Parser", "Parser", "scout", "running", "read the lexer", "reading", "so far", null, 1500, 3, null),
            tool.subagents.single(),
        )
        assertEquals(TranscriptBlock.Marker(MarkerKind.ToDo, "ship it", false), result.blocks[1])
        assertEquals(listOf(TranscriptSubagentEnd("Parser", "completed", 2600)), result.subagentEnds)

        assertEquals(
            listOf(TranscriptTodoPhase("Parser", listOf(TranscriptTodoTask("lex", "completed"), TranscriptTodoTask("parse", "in_progress")))),
            page.todos,
        )
    }

    @Test
    fun each_refusal_reads_as_its_kind() {
        assertEquals(TranscriptRefusal.UnsupportedFormat("managed_session_journal"), refusal("refused-unsupported-format"))
        assertEquals(TranscriptRefusal.OutsideHome, refusal("refused-outside-home"))
        assertEquals(TranscriptRefusal.UnsupportedVersion("codex", 3, 2), refusal("refused-unsupported-version"))
        assertEquals(TranscriptRefusal.Unbound(UnboundReason.LeaseNotHeld), refusal("refused-unbound"))
    }

    @Test
    fun pending_and_detached_reads_stop_the_page() {
        try {
            TranscriptPage.parse(fixture("pending"))
            fail("pending parsed as a page")
        } catch (_: TranscriptPending) {
        }
        for ((name, expected) in listOf(
            "detached-refused" to TranscriptDetachment.Refused(UnboundReason.NoOmp),
            "detached-rebound" to TranscriptDetachment.Rebound,
        )) {
            try {
                TranscriptPage.parse(fixture(name))
                fail("$name parsed as a page")
            } catch (e: TranscriptDetached) {
                assertEquals(name, expected, e.detachment)
            }
        }
        assertNotNull(fixture("page"))
    }
}
