package io.github.erikfrish.herdline.core

import kotlinx.coroutines.flow.MutableSharedFlow

/** Answers kept for deliveries that have not registered yet; each comes within milliseconds. */
private const val EARLY_ANSWERS = 32

/**
 * The book of queued deliveries awaiting their receipt's answer, and of
 * answers that came before the delivery that queued them got to register.
 * Settles each delivery exactly once into [updates]; an answer nobody awaits
 * that refused or failed is told to [problem], never taken for done.
 */
internal class DeliveryReceipts(
    private val updates: MutableSharedFlow<Connection.DeliveryUpdate>,
    private val problem: (String) -> Unit,
) {
    private val lock = Any()
    private val pending = mutableSetOf<String>()
    private val early = LinkedHashMap<String, Boolean>()

    /**
     * Waits for [receipt]'s answer, or settles it at once when the answer
     * came first or the link ended meanwhile ([linkUp] false).
     */
    fun track(receipt: String, linkUp: () -> Boolean) {
        val answered = synchronized(lock) {
            early.remove(receipt) ?: null.also { pending.add(receipt) }
        }
        when (answered) {
            true -> updates.tryEmit(Connection.DeliveryUpdate.Confirmed(receipt))
            false -> updates.tryEmit(Connection.DeliveryUpdate.Uncertain(receipt))
            // The link may have ended between queueing and now.
            null -> if (!linkUp()) settleUncertain()
        }
    }

    /**
     * Settles the delivery behind a request's answer: a response confirms it,
     * a rejection leaves it uncertain. An answer no delivery waits for is kept
     * briefly, in case its delivery has not registered yet.
     */
    fun settle(requestId: String, confirmed: Boolean, reason: String?) {
        val waiting = synchronized(lock) {
            pending.remove(requestId).also { found ->
                if (!found) {
                    early[requestId] = confirmed
                    if (early.size > EARLY_ANSWERS) early.remove(early.keys.first())
                }
            }
        }
        when {
            waiting && confirmed -> updates.tryEmit(Connection.DeliveryUpdate.Confirmed(requestId))
            waiting -> updates.tryEmit(Connection.DeliveryUpdate.Uncertain(requestId))
            reason != null -> problem(reason)
        }
    }

    /** Every delivery still waiting for its receipt can no longer get one. */
    fun settleUncertain() {
        val left = synchronized(lock) { pending.toList().also { pending.clear(); early.clear() } }
        left.forEach { updates.tryEmit(Connection.DeliveryUpdate.Uncertain(it)) }
    }
}
