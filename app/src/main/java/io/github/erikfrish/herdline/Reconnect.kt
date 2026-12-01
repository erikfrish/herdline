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

/** The wait before automatic try [tries] (0-based): 1, 2, 4, 8, 16 s, then every 30 s. */
internal fun reconnectDelayMs(tries: Int): Long = (1_000L shl tries.coerceIn(0, 5)).coerceAtMost(30_000L)
