package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.LiveReply
import io.github.erikfrish.herdline.core.TranscriptSteer
import io.github.erikfrish.herdline.core.TranscriptWatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ChatPushTest {
    /** Plays [answers] to the follower, then stops it; what it asked and did, in order. */
    private fun follow(answers: List<Result<TranscriptWatch>>): List<String> {
        val log = mutableListOf<String>()
        val queue = ArrayDeque(answers)
        try {
            runBlocking {
                followTranscript(
                    watch = { since ->
                        log += "watch $since"
                        queue.removeFirstOrNull() ?: throw CancellationException("done")
                    },
                    pushed = { log += "push $it" },
                    changed = { log += "read" },
                    live = { log += "live ${it.rev} ${it.ts}" },
                    retry = { log += "retry" },
                )
            }
        } catch (_: CancellationException) {
        }
        return log
    }

    private fun answer(rev: Long, push: Boolean) = Result.success(TranscriptWatch(rev, push))

    @Test
    fun a_reply_being_written_comes_on_the_watch_reads_nothing_and_moves_the_next_wait_past_it() {
        fun live(rev: Long, ts: Long) = LiveReply(rev, ts, false, emptyList())
        assertEquals(
            listOf(
                "watch 0", "push true", "read",
                // The reply grew: no page read, and the wait goes on after its revision.
                "watch 4", "push true", "live 5 7",
                "watch 5", "push true", "live 6 7",
                // The file changed after it: a read; an older reply revision is not passed on again.
                "watch 6", "push true", "read",
                "watch 8",
            ),
            follow(
                listOf(
                    answer(4, true),
                    Result.success(TranscriptWatch(4, true, live(5, 7))),
                    Result.success(TranscriptWatch(4, true, live(6, 7))),
                    Result.success(TranscriptWatch(8, true, live(6, 7))),
                ),
            ),
        )
    }

    @Test
    fun each_pushed_change_reads_once_at_once_and_the_next_wait_starts_from_it() {
        assertEquals(
            listOf(
                "watch 0", "push true", "read",
                "watch 4", "push true", "read",
                // The wait ended with nothing new: no read, asked again at once.
                "watch 9", "push true",
                "watch 9",
            ),
            follow(listOf(answer(4, true), answer(9, true), answer(9, true))),
        )
    }

    @Test
    fun without_push_chat_polls_and_asks_the_watch_again_only_after_the_retry() {
        assertEquals(
            listOf(
                "watch 0", "push false", "retry",
                // A lost link is a failure: no push, no read, the same wait later.
                "watch 0", "push false", "retry",
                // It holds again: its first word is a change, which reads what came meanwhile.
                "watch 0", "push true", "read",
                "watch 12",
            ),
            follow(listOf(answer(0, false), Result.failure(IOException("link")), answer(12, true))),
        )
    }

    @Test
    fun a_change_said_as_the_link_ended_is_still_read() {
        assertEquals(
            listOf("watch 0", "push false", "read", "retry", "watch 3"),
            follow(listOf(answer(3, false))),
        )
    }

    @Test
    fun polls_are_only_a_fallback_while_the_host_pushes() {
        assertEquals(PUSH_FALLBACK_MS, readInterval(ok = true, push = true, busy = true))
        assertEquals(BUSY_POLL_MS, readInterval(ok = true, push = false, busy = true))
        assertEquals(IDLE_POLL_MS, readInterval(ok = true, push = false, busy = false))
        assertEquals(ERROR_POLL_MS, readInterval(ok = false, push = true, busy = true))
    }

    private val turn = ChatItem.User("u1", "first", timestamp = 1_000)
    private val steer = ChatItem.User("u2", "steer", timestamp = 5_000, steer = TranscriptSteer.Steering)

    @Test
    fun the_clock_of_a_run_chat_saw_begin_starts_then_not_at_the_last_turn_read() {
        // A plain send: the history still ends on the previous turn's message.
        val start = runStart(null, AgentStatus.Working, sawIdle = true, items = listOf(turn), now = 90_000)
        assertEquals(90_000L, start)
        // Its own message is read later; a steer lands; a question blocks it: the start holds.
        val later = listOf(turn, ChatItem.User("u3", "next", timestamp = 89_500), steer)
        assertEquals(start, runStart(start, AgentStatus.Working, true, later, 120_000))
        assertEquals(start, runStart(start, AgentStatus.Blocked, true, later, 130_000))
        assertNull(runStart(start, AgentStatus.Idle, true, later, 140_000))
    }

    @Test
    fun a_run_already_going_when_chat_opened_counts_from_its_newest_message_that_is_no_steer() {
        assertNull(runStart(null, AgentStatus.Working, sawIdle = false, items = emptyList(), now = 9_000))
        assertEquals(1_000L, runStart(null, AgentStatus.Working, false, listOf(turn, steer), 9_000))
        // A host clock ahead of the phone's never shows a negative time.
        assertEquals(500L, runStart(null, AgentStatus.Working, false, listOf(turn), 500))
        assertNull(runStart(1_000, AgentStatus.Unknown, false, listOf(turn), 9_000))
    }

    @Test
    fun the_link_going_says_reconnecting_from_then_until_it_is_back() {
        val running = LinkWatch().observe(true, AgentStatus.Working, 1_000)
        assertNull(running.reconnecting)
        // Down: the status read now is Unknown, the run shown before it is what counts; the clock starts at the loss.
        val down = running.observe(false, AgentStatus.Unknown, 5_000)
        assertEquals(5_000L, down.reconnecting)
        assertTrue(down.running)
        assertEquals(5_000L, down.observe(false, AgentStatus.Unknown, 19_000).reconnecting)
        // Back: gone at once.
        assertNull(down.observe(true, AgentStatus.Working, 20_000).reconnecting)
    }

    @Test
    fun an_idle_pane_says_reconnecting_without_a_run_and_a_first_connect_is_no_loss() {
        val idle = LinkWatch().observe(true, AgentStatus.Idle, 0).observe(false, AgentStatus.Unknown, 5)
        assertEquals(5L, idle.reconnecting)
        assertFalse(idle.running)
        assertNull(LinkWatch().observe(false, AgentStatus.Unknown, 5).reconnecting)
        // Blocked on a question counts as a run.
        assertTrue(LinkWatch().observe(true, AgentStatus.Blocked, 0).observe(false, AgentStatus.Unknown, 5).running)
    }
}
