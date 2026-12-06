package io.github.erikfrish.herdline

import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.ReasonCode

/**
 * Whether a link in [state] reconnects on its own: lost without the user
 * asking, for a reason a new attempt can mend. A closed link, and every
 * state that waits on a decision (a sign-in, a host key, setup, an
 * incompatible host), never does.
 */
internal fun reconnectsByItself(state: Connection.State): Boolean =
    state is Connection.State.Disconnected && !state.byUser &&
        state.reason != ReasonCode.UNSUPPORTED_BACKEND && state.reason != Connection.State.Disconnected.INVALID_SESSION

/**
 * The wait before automatic try [tries] (0-based): 1 s, then every 2 s for the first half minute, so a
 * short drop (a tunnel, a train, a Wi-Fi hand-over) is back within 2 s of the network (B4); then 4, 8, 16 s,
 * then every 30 s. A failed try against a host that is not reachable costs one refused or timed-out connect.
 */
internal fun reconnectDelayMs(tries: Int): Long = when {
    tries <= 0 -> 1_000L
    tries < QUICK_TRIES -> 2_000L
    else -> (2_000L shl (tries - QUICK_TRIES + 1).coerceAtMost(4)).coerceAtMost(30_000L)
}

/** Tries 2 s apart after the first: together about the first half minute of an outage. */
private const val QUICK_TRIES = 15
