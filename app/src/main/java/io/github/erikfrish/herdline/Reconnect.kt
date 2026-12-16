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
        state.reason != ReasonCode.UNSUPPORTED_BACKEND && state.reason != Connection.State.Disconnected.INVALID_SESSION &&
        // SSH reached the host and no daemon runs: the Start server card is the fix, not another probe.
        state.reason !in SERVER_NOT_RUNNING

private val SERVER_NOT_RUNNING = setOf(
    Connection.State.Disconnected.TERN_NOT_RUNNING,
    Connection.State.Disconnected.OPENCODE_NOT_RUNNING,
    Connection.State.Disconnected.T3CODE_NOT_RUNNING,
    Connection.State.Disconnected.ORCA_NOT_RUNNING,
)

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

/**
 * The reconnect card's answer to a tap on it (J1): the card keeps its place while the attempt the
 * tap started runs, then dissolves on success or shakes with the new reason on failure. Automatic
 * reconnects never enter [Waiting], so they keep today's behaviour.
 */
internal sealed interface CardFace {
    /** No tap-caused attempt: the card follows the state as before. */
    data object Idle : CardFace

    /**
     * A Reconnect, Trust or Sign in tapped at [since], from [shown]: the card keeps showing [shown]'s
     * words with "◌ Reconnecting…" in its button. [left] once the link moved off [shown], so the
     * old state seen again right after the tap is not taken for the attempt's failure.
     */
    data class Waiting(val shown: Connection.State, val since: Long, val left: Boolean = false) : CardFace

    /** The attempt connected: the card fades out (150 ms, scale 1.02) and the scrim with it. */
    data object Dissolving : CardFace
}

/** What the card plays as it moves: the `sent` haptic with the dissolve, `failed` with the shake. */
internal enum class CardCue { Dissolve, Shake }

internal data class CardStep(val face: CardFace, val cue: CardCue? = null)

/** The longest the card holds its waiting face for one tap; then it follows the state again. */
internal const val CARD_WAIT_MS = 30_000L

/** The card was tapped at [now] while showing [state]: it waits on the attempt that starts. */
internal fun cardTapped(state: Connection.State, now: Long): CardFace = CardFace.Waiting(state, now)

/**
 * The card [face] sees the link's [state] at [now]. While waiting: Connecting and setup keep the
 * waiting face; Connected dissolves it; any other state after the link left the tapped one (or a
 * different state at once) is the attempt's failure: the card shakes and shows that state's reason.
 * Past [CARD_WAIT_MS] the card stops waiting without a cue.
 */
internal fun cardStep(face: CardFace, state: Connection.State, now: Long): CardStep {
    if (face !is CardFace.Waiting) {
        return CardStep(if (face == CardFace.Dissolving && state !is Connection.State.Connected) CardFace.Idle else face)
    }
    return when {
        state is Connection.State.Connected -> CardStep(CardFace.Dissolving, CardCue.Dissolve)
        now - face.since > CARD_WAIT_MS -> CardStep(CardFace.Idle)
        state is Connection.State.Connecting || state is Connection.State.SettingUp || state is Connection.State.AuthPrompt -> CardStep(face.copy(left = true))
        state == face.shown && !face.left -> CardStep(face)
        else -> CardStep(CardFace.Idle, CardCue.Shake)
    }
}

/** The state the card draws under [face]: the tapped one while waiting, else the live one; null hides it. */
internal fun cardState(face: CardFace, state: Connection.State): Connection.State? = when (face) {
    is CardFace.Waiting -> face.shown
    CardFace.Dissolving -> null
    CardFace.Idle -> state
}
