package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.LiveReply
import io.github.erikfrish.herdline.core.TranscriptWatch
import kotlinx.coroutines.delay

/** How long one watch call waits on the host before it asks again. */
internal const val WATCH_WAIT_MS = 25_000L

/** While the host watches the file, Chat still rereads this often: a change no event told is late by at most this. */
internal const val PUSH_FALLBACK_MS = 10_000L

/** A watch that does not hold (no link, an agent no file tells, the host refused) is asked again after this. */
internal const val WATCH_RETRY_MS = 10_000L

/**
 * Follows the host's watch of the session file Chat shows (`watch.rs`):
 * every new revision calls [changed] at once, so Chat reads the new lines
 * then and not on its next poll. The first answer once the watch holds is
 * a revision too, which reads whatever was written before it held. [pushed]
 * says after each answer whether the host watches the file now; while it
 * does not, Chat keeps its own polls and the watch is asked again after
 * [retry]. The reply the agent is writing comes on the same watch: each
 * new one goes to [live], and reads nothing. Its revisions and the file's
 * come from one counter, so the next wait starts after both. Runs until
 * cancelled.
 */
internal suspend fun followTranscript(
    watch: suspend (since: Long) -> Result<TranscriptWatch>,
    pushed: (Boolean) -> Unit,
    changed: () -> Unit,
    live: (LiveReply) -> Unit = {},
    retry: suspend () -> Unit = { delay(WATCH_RETRY_MS) },
): Nothing {
    var since = 0L
    while (true) {
        val answer = watch(since).getOrNull()
        val push = answer?.push == true
        pushed(push)
        if (answer != null) {
            val reply = answer.live?.takeIf { it.rev > since }
            reply?.let(live)
            if (answer.rev > since) changed()
            since = maxOf(since, answer.rev, reply?.rev ?: 0L)
        }
        if (!push) retry()
    }
}

/**
 * How long Chat waits for a change before it reads the transcript again: a
 * failed read soon, while the host pushes changes only as a fallback, and
 * otherwise by the agent's state.
 */
internal fun readInterval(ok: Boolean, push: Boolean, busy: Boolean): Long = when {
    !ok -> ERROR_POLL_MS
    push -> PUSH_FALLBACK_MS
    busy -> BUSY_POLL_MS
    else -> IDLE_POLL_MS
}

/** How often chat rereads the transcript without push while the agent is busy or waiting, and otherwise. */
internal const val BUSY_POLL_MS = 1_500L
internal const val IDLE_POLL_MS = 4_000L
internal const val ERROR_POLL_MS = 5_000L

/**
 * When the run the working clock counts from began: once known it holds
 * for the whole run, through a steer and a question (Blocked), so the clock
 * never runs back. A run Chat saw begin ([sawIdle]: it saw the agent idle
 * before) began [now]; one already running when Chat first saw the agent
 * began at its newest message that is no steer, once a read has one. Not
 * running, or a status Chat cannot read, is no run.
 */
internal fun runStart(kept: Long?, status: AgentStatus, sawIdle: Boolean, items: List<ChatItem>, now: Long): Long? = when {
    status != AgentStatus.Working && status != AgentStatus.Blocked -> null
    kept != null -> kept
    sawIdle -> now
    else -> items.lastOrNull { it is ChatItem.User && it.steer == null }?.timestamp?.coerceAtMost(now)
}

/**
 * What Chat saw of the link for one pane (B4): the agent's status the last time the link was live, and
 * since when it has been down. While it is down Chat says so in one calm line, "Reconnecting" with the
 * time since ([reconnecting]), and, when a run was on screen ([running]), that the agent keeps running on
 * the host; it is the one sign of the outage in Chat, gone the moment the link is back.
 */
internal data class LinkWatch(val liveStatus: AgentStatus? = null, val lostAt: Long? = null) {
    fun observe(live: Boolean, status: AgentStatus, now: Long): LinkWatch = when {
        live -> LinkWatch(status, null)
        lostAt == null && liveStatus != null -> copy(lostAt = now)
        else -> this
    }

    /** When the link went; null while live, or before Chat ever saw it live (a first connect is no loss). */
    val reconnecting: Long? get() = lostAt

    /** The agent was running or asking when the link went. */
    val running: Boolean get() = liveStatus == AgentStatus.Working || liveStatus == AgentStatus.Blocked
}
