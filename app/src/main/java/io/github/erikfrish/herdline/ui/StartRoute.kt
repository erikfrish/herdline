package io.github.erikfrish.herdline.ui

import io.github.erikfrish.herdline.data.LastViewed
import io.github.erikfrish.herdline.data.Node

/** What a launch opens: the add-host onboarding, or a host's session (at [pane] when one was last on screen). */
internal sealed interface Start {
    data object Onboarding : Start
    data class Session(val nodeId: String, val pane: String?) : Start
}

/**
 * No saved host: the onboarding. Else the host last viewed (and its pane) while it still exists; else the host used
 * most recently. A host that is offline is still a session: its screen says so and keeps the draft.
 */
internal fun startRoute(nodes: List<Node>, last: LastViewed?): Start {
    if (nodes.isEmpty()) return Start.Onboarding
    last?.let { l -> if (nodes.any { it.id == l.nodeId }) return Start.Session(l.nodeId, l.pane) }
    return Start.Session(nodes.maxBy { it.lastUsed }.id, null)
}
