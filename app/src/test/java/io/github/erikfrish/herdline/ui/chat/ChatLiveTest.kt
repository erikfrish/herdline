package io.github.erikfrish.herdline.ui.chat

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import io.github.erikfrish.herdline.core.LiveReply
import io.github.erikfrish.herdline.core.LiveToolRun
import io.github.erikfrish.herdline.core.TranscriptBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatLiveTest {
    private fun reply(rev: Long, ts: Long?, text: String, ended: Boolean = false, tool: Boolean = false) = LiveReply(
        rev, ts, ended,
        listOfNotNull(
            TranscriptBlock.Text(text, false),
            if (tool) TranscriptBlock.ToolCall("c1", "read", "{}", null, false) else null,
        ),
    )

    private val user = ChatItem.User("u1:0", "hi", 100)

    /** The history's rows of a finished message [ts] saved as entry [id]. */
    private fun landed(id: String, ts: Long, text: String, tool: Boolean = false) = listOfNotNull(
        ChatItem.Assistant("$id:0", text, false, ts),
        if (tool) ChatItem.Tool("$id:1", TranscriptBlock.ToolCall("c1", "read", "{}", null, false), null, ts) else null,
    )

    @Test
    fun a_reply_grows_in_place_and_the_next_message_ends_the_one_before() {
        var held = heldReplies(emptyList(), reply(1, 7, "He"), now = 10)
        held = heldReplies(held, reply(2, 7, "Hello"), now = 20)
        assertEquals(listOf(HeldReply(reply(2, 7, "Hello"), null)), held)
        held = heldReplies(held, reply(3, 8, "Next"), now = 30)
        assertEquals(listOf(30L, null), held.map { it.endedAt })
        // Its end keeps the time it ended first.
        held = heldReplies(held, reply(4, 8, "Next!", ended = true), now = 40)
        held = heldReplies(held, reply(5, 8, "Next!", ended = true), now = 50)
        assertEquals(40L, held.last().endedAt)
        // The endpoint closed: nothing more comes for any of them.
        assertEquals(listOf(30L, 40L), heldReplies(held, LiveReply(6, null, false, emptyList()), now = 60).map { it.endedAt })
        assertEquals(listOf(8L), prunedReplies(held, now = 30 + LIVE_HOLD_MS).map { it.reply.ts })
    }

    @Test
    fun a_reply_seen_only_once_finished_is_not_drawn() {
        assertEquals(emptyList<HeldReply>(), heldReplies(emptyList(), reply(1, 7, "Done", ended = true), now = 10))
    }

    @Test
    fun the_finished_message_takes_the_live_rows_keys_so_it_replaces_them_in_place_once() {
        val shown = setOf(7L)
        val writing = listOf(HeldReply(reply(2, 7, "Hello", tool = true), null))
        val live = withLiveReplies(listOf(user), writing, shown)
        assertEquals(listOf("u1:0", "live:7:0", "live:7:1"), live.map { it.key })
        assertTrue((live[1] as ChatItem.Assistant).streaming)
        // Ended, the history not read yet: still drawn, now finished.
        val ended = listOf(HeldReply(reply(3, 7, "Hello", ended = true, tool = true), 50))
        assertFalse((withLiveReplies(listOf(user), ended, shown)[1] as ChatItem.Assistant).streaming)
        // The read has it: the same keys, the history's rows, never both.
        val after = withLiveReplies(listOf(user) + landed("e9", 7, "Hello", tool = true), ended, shown)
        assertEquals(listOf("u1:0", "live:7:0", "live:7:1"), after.map { it.key })
        assertEquals(ChatItem.Assistant("live:7:0", "Hello", false, 7), after[1])
        // Long after, the live reply gone, the rows keep those keys.
        assertEquals(after, withLiveReplies(listOf(user) + landed("e9", 7, "Hello", tool = true), emptyList(), shown))
    }

    @Test
    fun at_no_moment_of_the_handoff_the_message_is_missing_or_drawn_twice() {
        val shown = setOf(7L)
        var held = heldReplies(emptyList(), reply(1, 7, "Hel"), now = 0)
        val timeline = mutableListOf<List<ChatItem>>()
        timeline += withLiveReplies(listOf(user), held, shown)
        held = heldReplies(held, reply(2, 7, "Hello", ended = true), now = 100)
        timeline += withLiveReplies(listOf(user), held, shown)
        // The read lands 300 ms later, and the hold runs out after it.
        timeline += withLiveReplies(listOf(user) + landed("e9", 7, "Hello"), held, shown)
        held = prunedReplies(held, now = 100 + LIVE_HOLD_MS)
        timeline += withLiveReplies(listOf(user) + landed("e9", 7, "Hello"), held, shown)
        for (items in timeline) {
            assertEquals(1, items.count { it.key == "live:7:0" })
            assertEquals(items.map { it.key }.distinct(), items.map { it.key })
            assertEquals("u1:0", items.first().key)
        }
    }

    @Test
    fun two_entries_with_one_timestamp_keep_distinct_keys_and_a_message_never_drawn_live_keeps_its_own() {
        val items = listOf(user) + landed("e1", 7, "One") + landed("e2", 7, "Two") + landed("e3", 9, "Three")
        assertEquals(listOf("u1:0", "live:7:0", "e2:0", "e3:0"), withLiveReplies(items, emptyList(), setOf(7L)).map { it.key })
        assertEquals(items, withLiveReplies(items, emptyList(), emptySet()))
    }

    @Test
    fun the_reveal_shows_whole_words_within_the_lag_and_never_splits_a_character() {
        val text = "The quick brown fox jumps over the lazy dog and keeps running"
        var shown = 0
        var frames = 0
        while (shown < text.length) {
            val next = nextReveal(text, shown, 16f)
            assertTrue(next > shown || next == text.length)
            if (next < text.length) assertTrue("cut inside a word at $next", text[next - 1] == ' ')
            shown = next
            frames++
        }
        // All of it within the lag: 200 ms of 16 ms frames.
        assertTrue("took $frames frames", frames * 16 <= REVEAL_LAG_MS + 16)
        val family = "a 👨‍👩‍👧 b 👍🏽 c é"
        for (at in 0 until family.length) {
            val end = nextReveal(family, at, 1f)
            if (end in 1 until family.length) {
                assertFalse(Character.isLowSurrogate(family[end]))
                assertFalse(family[end] == '\u200D' || family[end - 1] == '\u200D')
                assertFalse(family[end] == '\u0301')
            }
        }
    }

    @Test
    fun a_big_backlog_snaps_and_reduced_motion_shows_whole_lines() {
        val big = "x ".repeat(REVEAL_SNAP)
        assertEquals(big.length, nextReveal(big, 0, 16f))
        // The word still being written waits for the rest.
        assertEquals("Hello ".length, nextReveal("Hello wor", 4, 16f))
    }

    @Test
    fun the_open_end_is_healed_for_display_only() {
        assertEquals("a **bold**", healed("a **bold"))
        assertEquals("a `code`", healed("a `code"))
        assertEquals("a ~~gone~~", healed("a ~~gone"))
        assertEquals("an *it*", healed("an *it"))
        assertEquals("see [docs]()", healed("see [docs](https://exa"))
        assertEquals("done\n", healed("done\n-"))
        assertEquals("done\n", healed("done\n## "))
        assertEquals("- item", healed("- item"))
        assertEquals("* item **b**", healed("* item **b"))
        // Inside a fence nothing changes.
        assertEquals("```kotlin\nval a = **b", healed("```kotlin\nval a = **b"))
        assertEquals("all **done**", healed("all **done**"))
        assertEquals("sum \$x+y\$", healed("sum \$x+y"))
        assertEquals("block \$\$a^2\$\$", healed("block \$\$a^2"))
    }

    @Test
    fun reveal_avoids_splitting_markdown_links_and_inline_math_at_120hz() {
        val text = "See [API docs](https://example.com/a/b) and \$x^2 + y^2\$ done"
        val cut = nextReveal(text, 0, 8.3f)
        // Must not cut inside the link URL once past '['.
        assertFalse("cut inside link at $cut: ${text.substring(0, cut)}", cut in (text.indexOf("](") + 1) until text.indexOf(')'))
        val mathCut = nextReveal(text, text.indexOf("and "), 8.3f)
        assertFalse("cut inside math at $mathCut", mathCut in (text.indexOf('$') + 1) until text.lastIndexOf('$'))
    }

    @Test
    fun a_reply_parsed_as_it_grows_is_the_same_blocks_as_parsed_whole() {
        val text = """
            |# Plan
            |
            |First a paragraph with **bold** and `code`
            |that wraps.
            |
            |- one
            |- two
            |  continued
            |
            |```kotlin
            |val a = 1
            |
            |val b = 2
            |```
            |
            || a | b |
            ||---|---|
            || 1 | 2 |
            |
            |> quoted
            |
            |1. last
        """.trimMargin()
        val freeze = MdFreeze()
        val code = SpanStyle()
        val link = TextLinkStyles()
        var at = 0
        while (at < text.length) {
            at = minOf(text.length, at + 7)
            val (blocks, _) = freeze.parse(text.substring(0, at), code, link)
            // The same as parsing it all at once; only the open end is healed.
            assertEquals("at $at", MdFreeze().parse(text.substring(0, at), code, link).first, blocks)
        }
        assertEquals(markdownBlocks(text), freeze.parse(text, code, link).first)
    }

    private fun run(state: LiveToolRun.State, out: String, ms: Long? = null) = LiveToolRun("c1", state, out, ms)

    @Test
    fun a_message_whose_tool_still_runs_is_held_until_the_tool_ends_even_when_first_seen_finished() {
        val ended = reply(1, 7, "Run it", ended = true, tool = true)
        // A reader that joins while the call runs: the message is finished, its call is not.
        var held = heldReplies(emptyList(), ended.copy(tools = listOf(run(LiveToolRun.State.Running, ""))), now = 10)
        assertEquals(listOf<Long?>(null), held.map { it.endedAt })
        held = heldReplies(held, ended.copy(rev = 2, tools = listOf(run(LiveToolRun.State.Running, "line 1"))), now = 20)
        assertEquals(listOf<Long?>(null), held.map { it.endedAt })
        assertEquals(listOf(7L), prunedReplies(held, now = 20 + LIVE_HOLD_MS * 4).map { it.reply.ts })
        // Its hold starts when the call ends.
        held = heldReplies(held, ended.copy(rev = 3, tools = listOf(run(LiveToolRun.State.Done, "line 1\nline 2", 900))), now = 30)
        assertEquals(listOf(30L), held.map { it.endedAt })
        // Ended first, then its calls start: it is held again while they run.
        var later = heldReplies(emptyList(), reply(1, 8, "Go"), now = 0)
        later = heldReplies(later, reply(2, 8, "Go", ended = true, tool = true), now = 5)
        later = heldReplies(later, reply(3, 8, "Go", ended = true, tool = true).copy(tools = listOf(run(LiveToolRun.State.Running, ""))), now = 6)
        assertEquals(listOf<Long?>(null), later.map { it.endedAt })
    }

    @Test
    fun a_tool_s_output_reaches_its_row_alone_and_never_changes_the_list() {
        val one = reply(1, 7, "Run it", ended = true, tool = true)
        val a = listOf(HeldReply(one.copy(tools = listOf(run(LiveToolRun.State.Running, "line 1"))), null))
        val b = listOf(HeldReply(one.copy(rev = 2, tools = listOf(run(LiveToolRun.State.Running, "line 1\nline 2"))), null))
        // The list sees the same shape, so it neither recomposes nor moves...
        assertEquals(liveShape(a), liveShape(b))
        // ...while the row reads the run by its call id, whichever entry holds the call.
        val text = liveTexts(b)[liveToolKey("c1")]
        assertEquals(LiveToolRun("c1", LiveToolRun.State.Running, "line 1\nline 2", null), liveToolRun("c1", text))
        val done = liveTexts(listOf(HeldReply(one.copy(tools = listOf(run(LiveToolRun.State.Error, "boom\n", 5))), 40)))
        assertEquals(LiveToolRun("c1", LiveToolRun.State.Error, "boom\n", null), liveToolRun("c1", done[liveToolKey("c1")]))
        assertEquals(null, liveToolRun("c1", null))
    }

    @Test
    fun the_watch_s_tool_runs_parse_and_a_bad_one_is_left_out() {
        val parsed = LiveReply.parse(
            org.json.JSONObject(
                """{"rev": 4, "ts": 7, "ended": true, "blocks": [], "tools": [
                    {"id": "c1", "state": "running", "out": "line 1"},
                    {"id": "c2", "state": "error", "out": "", "ms": 1200},
                    {"id": "c3", "state": "paused", "out": ""},
                    {"state": "done", "out": ""}
                ]}""",
            ),
        )
        assertEquals(
            listOf(
                LiveToolRun("c1", LiveToolRun.State.Running, "line 1", null),
                LiveToolRun("c2", LiveToolRun.State.Error, "", 1200),
            ),
            parsed.tools,
        )
        assertEquals(emptyList<LiveToolRun>(), LiveReply.parse(org.json.JSONObject("""{"rev": 1, "ts": 7, "blocks": []}""")).tools)
    }

    @Test
    fun a_live_reply_waits_only_while_its_prompt_is_unread() {
        val before = listOf(user) + landed("e1", 5, "Earlier")
        val live = listOf(HeldReply(reply(1, 7, "He"), null))
        assertTrue(awaitsPrompt(before, live))
        assertFalse(awaitsPrompt(before + ChatItem.User("u2:0", "go on", 6), live))
        // Its own finished message landed, or nothing is being written.
        assertFalse(awaitsPrompt(before + landed("e2", 7, "Hello"), live))
        assertFalse(awaitsPrompt(before, emptyList()))
    }
}
