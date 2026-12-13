package io.github.erikfrish.herdline.ui.chat

/** What a blocked agent's Chat shows where no question card is. */
internal enum class BlockedAnswer {
    /** A card answers it (or the agent is not blocked): no row. */
    Hidden,

    /** What Chat can do is not settled yet: no warning, it may still turn into the card. */
    Pending,

    /** Settled: Chat cannot answer this one, so say so and point to the terminal. */
    NeedsTerminal,
}

/** A supporting agent whose dialogs read still returns none this long after it blocked is asking something Chat cannot answer. */
internal const val ASK_GRACE_MS = 3_000L
/** How long an approval the host confirmed stays as its quiet "Approved"/"Denied" line. */
internal const val APPROVAL_SETTLED_MS = 2_500L

/** A capability or first read that is still unsettled this long after the block stops holding the row back (link down, probes failing). */
internal const val ASK_SETTLE_CAP_MS = 10_000L

/**
 * The one rule for the blocked row: a warning comes only from a settled fact.
 * [shown] is whether any dialog or ask card is on screen; [dialogsPending] a first dialogs read not yet answered;
 * [controlBound] whether Chat drives an OMP control line for this pane; [controlSupported] / [asksSupported]
 * that line's answers (null: not asked or not answered); [noControl] the endpoint probe read absent or unsupported;
 * [waitedMs] the time spent blocked with nothing shown.
 */
internal fun blockedAnswer(
    blocked: Boolean,
    shown: Boolean,
    readOnlyProbe: Boolean,
    dialogsPending: Boolean,
    controlBound: Boolean,
    controlSupported: Boolean?,
    asksSupported: Boolean?,
    noControl: Boolean,
    waitedMs: Long,
): BlockedAnswer = when {
    !blocked || shown -> BlockedAnswer.Hidden
    readOnlyProbe -> BlockedAnswer.NeedsTerminal
    dialogsPending && waitedMs < ASK_SETTLE_CAP_MS -> BlockedAnswer.Pending
    noControl || !controlBound -> BlockedAnswer.NeedsTerminal
    controlSupported == false || asksSupported == false -> BlockedAnswer.NeedsTerminal
    asksSupported == true -> if (waitedMs >= ASK_GRACE_MS) BlockedAnswer.NeedsTerminal else BlockedAnswer.Pending
    else -> if (waitedMs >= ASK_SETTLE_CAP_MS) BlockedAnswer.NeedsTerminal else BlockedAnswer.Pending
}
