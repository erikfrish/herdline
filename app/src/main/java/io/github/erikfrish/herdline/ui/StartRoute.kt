package io.github.erikfrish.herdline.ui

import io.github.erikfrish.herdline.data.LastViewed
import io.github.erikfrish.herdline.data.Node

/** The session root, with setup actions when the user has not added a host. */
internal sealed interface Start {
    data object Empty : Start
    data class Session(val nodeId: String, val pane: String?) : Start
}

/**
 * No saved host: show setup. Else the host last viewed (and its pane) while it still exists; else the host used
 * most recently. A host that is offline is still a session: its screen says so and keeps the draft.
 */
internal fun startRoute(nodes: List<Node>, last: LastViewed?): Start {
    if (nodes.isEmpty()) return Start.Empty
    last?.let { l -> if (nodes.any { it.id == l.nodeId }) return Start.Session(l.nodeId, l.pane) }
    return Start.Session(nodes.maxBy { it.lastUsed }.id, null)
}

/**
 * The host a cold start connects before its first frame: the one a launching notification names, else the session
 * [start] opens; none for an empty list. Root shows the same host, so its launch connect finds it attached.
 */
internal fun coldStartHost(openedNode: String?, start: Start): String? = openedNode ?: (start as? Start.Session)?.nodeId

/** The drawer handles its own Back. Back at the session root belongs to Android. */
internal fun rootBack(stack: List<String>, drawerOpen: Boolean): List<String>? =
    if (!drawerOpen && stack.size > 1) stack.dropLast(1) else null

/** Back on the session root (nothing to pop, no drawer, no host list) opens the drawer instead of leaving. */
internal fun backOpensDrawer(stack: List<String>, pinned: Boolean, drawerOpen: Boolean, managing: Boolean): Boolean =
    stack.size <= 1 && !pinned && !drawerOpen && !managing

internal fun pagePops(before: List<String>, now: List<String>): Boolean = now.size < before.size
