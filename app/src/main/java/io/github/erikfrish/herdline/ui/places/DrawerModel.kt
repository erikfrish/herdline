package io.github.erikfrish.herdline.ui.places

import io.github.erikfrish.herdline.data.Node

/** The pane on screen: host and pane id. */
data class Here(val nodeId: String, val paneId: String)

/** What the drawer's folds remember: closed hosts and workspaces, and split tabs opened or closed by hand. */
data class DrawerFolds(
    val hosts: Set<String> = emptySet(),
    val spaces: Set<String> = emptySet(),
    /** Split tabs by `node:tab`; a tab not here is open when it holds the pane on screen or one that needs the user. */
    val tabs: Map<String, Boolean> = emptyMap(),
)

/** One line of the drawer, flat so a LazyColumn, a scroll target and a test read the same rows. */
sealed interface DrawerRow {
    val key: String

    data class NeedsHeader(val count: Int) : DrawerRow {
        override val key get() = "needs"
    }

    data class Needs(val leaf: PlaceLeaf) : DrawerRow {
        override val key get() = "n:" + leaf.key
    }

    /** A host group header; [attached] is false for a saved host with no connection. */
    data class Host(val host: PlaceHost, val attached: Boolean, val collapsed: Boolean) : DrawerRow {
        override val key get() = "h:" + host.nodeId
    }

    /** What a host with nothing to list says: it is connecting, offline or has no workspace. */
    data class Note(val host: PlaceHost, val attached: Boolean) : DrawerRow {
        override val key get() = "note:" + host.nodeId
    }

    data class Space(val host: PlaceHost, val space: PlaceSpace, val collapsed: Boolean) : DrawerRow {
        override val key get() = "s:" + host.nodeId + ":" + space.id
    }

    data class Tab(val host: PlaceHost, val space: PlaceSpace, val tab: PlaceTab, val open: Boolean, val current: Boolean) : DrawerRow {
        override val key get() = "t:" + host.nodeId + ":" + tab.id
    }

    data class Pane(val host: PlaceHost, val tab: PlaceTab, val pane: PlacePane, val current: Boolean) : DrawerRow {
        override val key get() = "p:" + host.nodeId + ":" + pane.id
    }

    data class NewTab(val host: PlaceHost, val space: PlaceSpace) : DrawerRow {
        override val key get() = "nt:" + host.nodeId + ":" + space.id
    }

    /** With one host there is no host header to carry its ⋮, so the workspace is added from the end of the list. */
    data class NewWorkspace(val host: PlaceHost) : DrawerRow {
        override val key get() = "nw:" + host.nodeId
    }

    data class Found(val leaf: PlaceLeaf) : DrawerRow {
        override val key get() = "j:" + leaf.key
    }

    data object NothingFound : DrawerRow {
        override val key get() = "none"
    }

    data object NoHosts : DrawerRow {
        override val key get() = "nohosts"
    }
}

/** The host a saved, unattached [node] stands for in the drawer. */
fun idleHost(node: Node, label: String): PlaceHost =
    PlaceHost(node, label, offline = false, loading = false, boot = "", status = PlaceStatus.Idle, spaces = emptyList())

/** Whether a split [tab] shows its panes: by hand, else while it holds [here] or something that needs the user. */
fun DrawerFolds.isOpen(host: PlaceHost, tab: PlaceTab, here: Here?): Boolean =
    tabs[host.nodeId + ":" + tab.id]
        ?: tab.panes.any { here != null && here.nodeId == host.nodeId && here.paneId == it.id || it.status == PlaceStatus.NeedsYou }

/** The needs-you rows: agents asking, on every host. */
fun PlacesModel.asking(): List<PlaceLeaf> = agents.filter { it.pane.status == PlaceStatus.NeedsYou }

/**
 * The drawer's rows. A [query] replaces them with what Jump finds across every host. Otherwise: Needs you (only when
 * something is asking), then each host as a group; the host header only with more than one host, attached or saved
 * ([idle] are the saved hosts with no connection). Folded hosts and workspaces list nothing under them.
 */
fun drawerRows(
    model: PlacesModel,
    idle: List<PlaceHost>,
    here: Here?,
    folds: DrawerFolds,
    query: String,
): List<DrawerRow> {
    if (query.isNotBlank()) {
        val found = model.leaves.jump(query)
        return if (found.isEmpty()) listOf(DrawerRow.NothingFound) else found.map { DrawerRow.Found(it) }
    }
    if (model.hosts.isEmpty() && idle.isEmpty()) return listOf(DrawerRow.NoHosts)
    val many = model.hosts.size + idle.size > 1
    return buildList {
        val asking = model.asking()
        if (asking.isNotEmpty()) {
            add(DrawerRow.NeedsHeader(asking.size))
            asking.forEach { add(DrawerRow.Needs(it)) }
        }
        fun group(host: PlaceHost, attached: Boolean) {
            val collapsed = host.nodeId in folds.hosts
            if (many) add(DrawerRow.Host(host, attached, collapsed))
            if (collapsed && many) return
            if (host.spaces.isEmpty()) add(DrawerRow.Note(host, attached))
            for (space in host.spaces) {
                val spaceClosed = host.nodeId + ":" + space.id in folds.spaces
                add(DrawerRow.Space(host, space, spaceClosed))
                if (spaceClosed) continue
                for (tab in space.tabs) {
                    val split = tab.panes.size > 1
                    val open = split && folds.isOpen(host, tab, here)
                    val current = here != null && here.nodeId == host.nodeId && tab.panes.any { it.id == here.paneId }
                    add(DrawerRow.Tab(host, space, tab, open, current && !open))
                    if (open) tab.panes.forEach { add(DrawerRow.Pane(host, tab, it, here?.nodeId == host.nodeId && here.paneId == it.id)) }
                }
                if (!host.readOnly) add(DrawerRow.NewTab(host, space))
            }
            if (!many && attached && !host.offline && !host.readOnly) add(DrawerRow.NewWorkspace(host))
        }
        model.hosts.forEach { group(it, true) }
        idle.forEach { group(it, false) }
    }
}

/** The index of [nodeId]'s group in [rows], where the drawer opens when the header's ▾ asks for this host. */
fun List<DrawerRow>.hostIndex(nodeId: String): Int =
    indexOfFirst { (it is DrawerRow.Host && it.host.nodeId == nodeId) || (it is DrawerRow.Space && it.host.nodeId == nodeId) }.coerceAtLeast(0)
