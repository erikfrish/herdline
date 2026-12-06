package io.github.erikfrish.herdline.service

import io.github.erikfrish.herdline.core.TranscriptBlock
import io.github.erikfrish.herdline.core.TranscriptEntry
import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.core.TranscriptKind
import io.github.erikfrish.herdline.core.TranscriptPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a Finished notification says its agent did: the first line of its newest reply that says anything. */
class ReplyLineTest {
    private val omp = TranscriptIdentity("w1:p1", "term_1", 7, "/h/.omp/s/a.jsonl")

    private fun entry(role: String, vararg blocks: TranscriptBlock, kind: TranscriptKind = TranscriptKind.Message) =
        TranscriptEntry(null, null, 0, 1, kind, role, blocks.toList())

    private fun page(vararg entries: TranscriptEntry) = TranscriptPage(omp, reset = true, size = 1, start = 0, end = 1, entries = entries.toList())

    @Test
    fun theNewestReplyWithWordsSpeaksAndToolCallsThinkingAndTheUserNeverDo() {
        val line = replyLine(
            page(
                entry("assistant", TranscriptBlock.Text("Old reply", false)),
                entry("assistant", TranscriptBlock.Thinking("thinking aloud", false), TranscriptBlock.Text("\n\n  Fixed the build.  \nDetails follow", false)),
                // After the reply: a tool-only turn, a blank text and the user's own message say nothing.
                entry("assistant", TranscriptBlock.ToolCall("c1", "bash", "{}", null, false)),
                entry("assistant", TranscriptBlock.Text("   \n", false)),
                entry("user", TranscriptBlock.Text("thanks", false)),
            ),
        )
        assertEquals("Fixed the build.", line)
    }

    @Test
    fun aLongLineIsCutAndAPageWithNoReplySaysNothing() {
        val long = "x".repeat(300)
        assertEquals(120, replyLine(page(entry("assistant", TranscriptBlock.Text(long, false))))?.length)
        assertNull(replyLine(page(entry("user", TranscriptBlock.Text("hello", false)))))
        assertNull(replyLine(page()))
    }
}
