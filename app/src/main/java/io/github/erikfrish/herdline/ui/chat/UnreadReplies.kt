package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.MarkerKind

internal data class ReadBoundary(val key: String, val pending: Boolean)

/** One answer per user turn, even if text, tool calls and notes alternate. A live row can finish in place. */
internal fun unreadReplies(items: List<ChatItem>, seen: ReadBoundary?, pending: Boolean): Int {
    if (seen == null) return 0
    var count = 0
    var complete = !pending
    var answered = false
    for (i in items.indices.reversed()) {
        val item = items[i]
        val boundary = item.key == seen.key
        if (boundary && !seen.pending) return count
        when (item) {
            is ChatItem.User -> {
                complete = true
                answered = false
            }
            is ChatItem.Marker -> if (item.kind == MarkerKind.Stopped || item.kind == MarkerKind.StoppedByYou) complete = false
            is ChatItem.Assistant -> if (complete && !answered && !item.streaming && item.text.isNotBlank()) {
                count++
                answered = true
            }
            else -> Unit
        }
        if (boundary) return count
    }
    // A replaced transcript is not a burst of new answers.
    return 0
}
