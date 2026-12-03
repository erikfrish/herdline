package io.github.erikfrish.herdline.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * A message sent from Chat, shown at once as a pale bubble until the
 * session's history has it. It promises nothing: the composer still owns
 * the delivery and its notices; a refused send takes its bubble back.
 */
internal class Outgoing(val id: Long, val text: String, val at: Long) {
    /** The newest user message the history held when Chat first saw this send; null until then. */
    var baseline by mutableStateOf<String?>(null)
    /** Chat has seen the history at least once since the send. */
    var anchored by mutableStateOf(false)
}

/** How long a sent bubble waits pale before it says it isn't confirmed yet. */
internal const val OUTGOING_DOUBT_MS = 20_000L

/** A bubble the history never matched goes; the composer's own notice still speaks for the send. */
internal const val OUTGOING_KEPT_MS = 120_000L

/**
 * Settles [outbox] against the history's newest user message [newestUser]
 * at [now]: each send anchors to the newest user message when first seen,
 * and a newer one appearing takes the oldest send that waited on it. A send
 * first seen when the history already ends on it ([newestText], written at
 * [newestAt] no earlier than the send's window) is settled at once: the
 * history was unread, or not yet on disk, until after it landed.
 */
internal fun settleOutbox(outbox: MutableList<Outgoing>, newestUser: String?, now: Long, newestText: String? = null, newestAt: Long? = null) {
    outbox.removeAll { now - it.at > OUTGOING_KEPT_MS }
    val fresh = outbox.filterNot { it.anchored }
    val landed = fresh.firstOrNull()?.takeIf { it === outbox.firstOrNull() && newestText != null && it.text.trim() == newestText.trim() && (newestAt ?: Long.MAX_VALUE) >= it.at - OUTGOING_KEPT_MS }
    fresh.forEach { it.baseline = newestUser; it.anchored = true }
    if (landed != null) {
        outbox.remove(landed)
        return
    }
    val first = outbox.firstOrNull() ?: return
    if (first.baseline != newestUser) {
        // The new user message is the send with its text, wherever it waits; else the oldest.
        val match = newestText?.trim()?.let { text -> outbox.indexOfFirst { it.baseline != newestUser && it.text.trim() == text } } ?: -1
        outbox.removeAt(if (match >= 0) match else 0)
        outbox.forEach { it.baseline = newestUser }
    }
}
