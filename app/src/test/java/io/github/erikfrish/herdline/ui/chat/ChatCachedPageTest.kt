package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.TranscriptBlock
import io.github.erikfrish.herdline.core.TranscriptEntry
import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.core.TranscriptKind
import io.github.erikfrish.herdline.core.TranscriptPage
import io.github.erikfrish.herdline.data.CachedPage
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatCachedPageTest {
    private val omp = TranscriptIdentity("w1:p1", "term_1", 7, "/h/.omp/s/a.jsonl")
    private fun entry(at: Long, text: String) =
        TranscriptEntry(null, null, at * 100, at * 100 + 99, TranscriptKind.Message, "assistant", listOf(TranscriptBlock.Text(text, false)))

    private val saved = TranscriptPage(omp, reset = true, size = 200, start = 0, end = 200, entries = listOf(entry(0, "one"), entry(1, "two")))
    private val cached = CachedPage("boot-1", 0L, saved)
    private val opened = ChatHistory.of(saved)

    @Test
    fun `a live read that continues the saved page merges it, keeping every key`() {
        val next = TranscriptPage(omp, reset = false, size = 300, start = 200, end = 300, entries = listOf(entry(2, "three")))
        val landed = landRead(opened, cached, "boot-1", next)
        assertEquals(listOf(0L, 100L, 200L), landed.entries.map { it.offset })
        // The saved rows keep the keys they were drawn with: nothing fades or moves.
        val before = chatLines(chatItems(opened.entries)).map { it.key }
        val after = chatLines(chatItems(landed.entries)).map { it.key }
        assertEquals(before, after.take(before.size))
    }

    @Test
    fun `a read on a new boot or of another session replaces the saved page`() {
        val fresh = TranscriptPage(omp, reset = true, size = 100, start = 0, end = 100, entries = listOf(entry(0, "new")))
        assertEquals(fresh.entries, landRead(opened, cached, "boot-2", fresh).entries)
        val other = omp.copy(path = "/h/.omp/s/b.jsonl")
        val elsewhere = fresh.copy(identity = other)
        assertEquals(other, landRead(opened, cached, "boot-1", elsewhere).identity)
        assertEquals(fresh.entries, landRead(opened, cached, null, fresh).entries)
    }
}
