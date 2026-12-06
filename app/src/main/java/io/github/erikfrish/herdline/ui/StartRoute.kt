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

/**
 * The host a cold start connects before its first frame: the one a launching notification names, else the session
 * [start] opens; none for the onboarding. Root shows the same host, so its own launch connect then finds it attached.
 */
internal fun coldStartHost(openedNode: String?, start: Start): String? = openedNode ?: (start as? Start.Session)?.nodeId

/**
 * What Back does at the root of the navigation [stack] when no screen of its own took it: a pushed page pops;
 * the session shown goes to the Hosts list, which becomes the root; on that root (or the onboarding) Back is the
 * system's and leaves the app (null). An open drawer is closed by its own handler first.
 */
internal fun rootBack(stack: List<String>, sessionShown: Boolean, drawerOpen: Boolean): List<String>? = when {
    drawerOpen -> null
    stack.size > 1 -> stack.dropLast(1)
    sessionShown && stack.single() == MAIN -> listOf(HOSTS)
    else -> null
}

/**
 * Whether going from [before] to [now] is a move back (B6: the page leaves toward the end it came from):
 * a page popped, or the session root giving way to Hosts as [rootBack] does. Anything else is a push.
 */
internal fun pagePops(before: List<String>, now: List<String>): Boolean =
    now.size < before.size || (now.size == 1 && before.size == 1 && before.single() == MAIN && now.single() == HOSTS)
