package io.github.erikfrish.herdline.ui.places

import io.github.erikfrish.herdline.data.DrawerLayout
import io.github.erikfrish.herdline.data.DrawerOrder
import io.github.erikfrish.herdline.data.DrawerView
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.data.inNodeOrder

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

    /** A host group header; [attached] is false for a saved host with no connection, [own] its own view, null on the default. */
    data class Host(val host: PlaceHost, val attached: Boolean, val collapsed: Boolean, val own: DrawerView? = null) : DrawerRow {
        override val key get() = "h:" + host.nodeId
    }

    /** What a host with nothing to list says: it is connecting, offline or has no workspace. */
    data class Note(val host: PlaceHost, val attached: Boolean) : DrawerRow {
        override val key get() = "note:" + host.nodeId
    }

    data class Space(val host: PlaceHost, val space: PlaceSpace, val collapsed: Boolean) : DrawerRow {
        override val key get() = "s:" + host.nodeId + ":" + space.id
    }

    /**
     * A tab row. [flat] says its workspace as a muted prefix because no header above it does; [dense] is Compact's
     * tighter two-line row; [showHost] tags the host on a flat cross-host row.
     */
    data class Tab(
        val host: PlaceHost, val space: PlaceSpace, val tab: PlaceTab, val open: Boolean, val current: Boolean,
        val flat: Boolean = false, val dense: Boolean = false, val showHost: Boolean = false,
    ) : DrawerRow {
        override val key get() = "t:" + host.nodeId + ":" + tab.id
    }

    /** Cards: up to two tab cards side by side; [workspace] names each card's workspace when no header does. */
    data class Cards(val entries: List<TabEntry>, val workspace: Boolean) : DrawerRow {
        override val key get() = "c:" + entries.first().key
    }

    /** Rails: one workspace's tabs as chips in a row that scrolls sideways, ending in a New tab chip when [newTab]. */
    data class Rail(val host: PlaceHost, val space: PlaceSpace, val entries: List<TabEntry>, val newTab: Boolean) : DrawerRow {
        override val key get() = "r:" + host.nodeId + ":" + space.id
    }

    /** What a host says when the view leaves none of its tabs. */
    data class NoMatch(val host: PlaceHost) : DrawerRow {
        override val key get() = "nm:" + host.nodeId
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

    /**
     * Search follows the view: [hidden] matches the view leaves out are not listed until the user reveals them for
     * this search ([revealed]); this row says so and toggles that. The view itself is not changed.
     */
    data class Scope(val hidden: Int, val revealed: Boolean = false) : DrawerRow {
        override val key get() = "scope"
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

/** Whether [tab] of [host] holds the pane on screen. */
fun Here?.holds(host: PlaceHost, tab: PlaceTab): Boolean =
    this != null && nodeId == host.nodeId && tab.panes.any { it.id == paneId }

/**
 * The drawer's rows. A [query] replaces them with what Jump finds across every host. Otherwise: Needs you (only when
 * something is asking), then each host as a group; the host header only with more than one host, attached or saved
 * ([idle] are the saved hosts with no connection). With [revealHidden] a search also lists the matches the view leaves out. Folded hosts and workspaces list nothing under them. [view] picks the
 * layout and which tabs show, for every host but those with their [own] view; under Last activity [ranks] is the held
 * order of the tabs (see [heldOrder]). Hosts, attached or not, follow the user's saved [order] of the nodes; with no
 * order the attached ones come first.
 */
fun drawerRows(
    model: PlacesModel,
    idle: List<PlaceHost>,
    here: Here?,
    folds: DrawerFolds,
    query: String,
    view: DrawerView = DrawerView(),
    ranks: Map<String, Int> = emptyMap(),
    own: Map<String, DrawerView> = emptyMap(),
    order: List<Node> = emptyList(),
    revealHidden: Boolean = false,
): List<DrawerRow> {
    val many = model.hosts.size + idle.size > 1
    if (query.isNotBlank()) {
        // Jump searches what the drawer lists: a tab the view leaves out is not found, and the hidden count says so.
        val matches = model.leaves.jump(query)
        val listed = HashSet<String>()
        for (host in model.hosts) {
            val v = (if (many && view.layout != DrawerLayout.All) own[host.nodeId] else null) ?: view
            for (space in host.spaces) for (tab in space.tabs) if (tab.shown(v)) listed += host.nodeId + "\u0000" + tab.id
        }
        val visible = matches.filter { (it.nodeId + "\u0000" + it.tabId) in listed }
        val hidden = matches.size - visible.size
        val found = if (revealHidden) matches else visible
        return buildList {
            if (found.isEmpty()) add(DrawerRow.NothingFound) else found.forEach { add(DrawerRow.Found(it)) }
            if (hidden > 0) add(DrawerRow.Scope(hidden, revealHidden))
        }
    }
    if (model.hosts.isEmpty() && idle.isEmpty()) return listOf(DrawerRow.NoHosts)
    val default = view
    return buildList {
        val asking = model.asking()
        if (asking.isNotEmpty()) {
            add(DrawerRow.NeedsHeader(asking.size))
            asking.forEach { add(DrawerRow.Needs(it)) }
        }
        fun tabRow(host: PlaceHost, space: PlaceSpace, tab: PlaceTab, flat: Boolean, dense: Boolean = false, showHost: Boolean = false) {
            val split = tab.panes.size > 1
            val open = split && folds.isOpen(host, tab, here)
            add(DrawerRow.Tab(host, space, tab, open, here.holds(host, tab) && !open, flat, dense, showHost))
            if (open) tab.panes.forEach { add(DrawerRow.Pane(host, tab, it, here?.nodeId == host.nodeId && here.paneId == it.id)) }
        }
        fun cards(entries: List<TabEntry>, workspace: Boolean) {
            entries.chunked(2).forEach { add(DrawerRow.Cards(it, workspace)) }
        }
        fun group(host: PlaceHost, attached: Boolean) {
            // A lone host has no header to pick its own view from: the View pill is its view.
            val mine = if (many) own[host.nodeId] else null
            val view = mine ?: default
            val activity = view.order == DrawerOrder.LastActivity
            fun List<TabEntry>.ordered() = if (activity) sortedBy { ranks[it.key] ?: Int.MAX_VALUE } else this
            val collapsed = host.nodeId in folds.hosts
            if (many) add(DrawerRow.Host(host, attached, collapsed, mine))
            if (collapsed && many) return
            if (host.spaces.isEmpty()) {
                add(DrawerRow.Note(host, attached))
            } else if (view.narrowing && host.entries(view).isEmpty()) {
                add(DrawerRow.NoMatch(host))
            } else if (view.layout == DrawerLayout.Rails || (!activity && view.layout != DrawerLayout.Compact)) {
                // Grouped by workspace: the tree, the cards or the rails, each workspace with its own header.
                for (space in host.spaces) {
                    val tabs = space.tabs.filter { it.shown(view) }
                    if (view.narrowing && tabs.isEmpty()) continue
                    val spaceClosed = host.nodeId + ":" + space.id in folds.spaces
                    add(DrawerRow.Space(host, space, spaceClosed))
                    if (spaceClosed) continue
                    val entries = tabs.map { TabEntry(host, space, it) }.ordered()
                    when (view.layout) {
                        DrawerLayout.Rails -> add(DrawerRow.Rail(host, space, entries, newTab = !view.narrowing && host.ops.can("tab.create")))
                        DrawerLayout.Cards -> {
                            cards(entries, false)
                            if (!view.narrowing && host.ops.can("tab.create")) add(DrawerRow.NewTab(host, space))
                        }
                        else -> {
                            entries.forEach { tabRow(host, space, it.tab, false) }
                            if (!view.narrowing && host.ops.can("tab.create")) add(DrawerRow.NewTab(host, space))
                        }
                    }
                }
            } else {
                // One flat run of the host's tabs: no workspace header, so each row names its workspace.
                val entries = host.entries(view).ordered()
                // One workspace says nothing a prefix could add.
                val named = host.spaces.size > 1
                when (view.layout) {
                    DrawerLayout.Cards -> cards(entries, named)
                    else -> entries.forEach { tabRow(host, it.space, it.tab, flat = named, dense = view.layout == DrawerLayout.Compact) }
                }
            }
            if (!many && attached && !host.offline && host.ops.can("workspace.create")) add(DrawerRow.NewWorkspace(host))
        }
        val hosts = (model.hosts.map { it to true } + idle.map { it to false }).inNodeOrder(order) { it.first.nodeId }
        if (default.layout == DrawerLayout.All) {
            val activity = default.order == DrawerOrder.LastActivity
            val entries = hosts.flatMap { (host, attached) ->
                if (!attached || host.spaces.isEmpty()) emptyList()
                else host.entries(default).let { list -> if (activity) list.sortedBy { ranks[it.key] ?: Int.MAX_VALUE } else list }
            }
            if (entries.isNotEmpty()) {
                entries.forEach { e ->
                    tabRow(e.host, e.space, e.tab, flat = e.host.spaces.size > 1, dense = false, showHost = many)
                }
            } else if (hosts.any { (h, a) -> a && h.spaces.isNotEmpty() }) {
                add(DrawerRow.NoMatch(hosts.first().first))
            }
            // Detached / empty hosts stay reachable at the end so one tap connects them.
            for ((host, attached) in hosts) {
                if (!attached || host.spaces.isEmpty()) {
                    if (many) add(DrawerRow.Host(host, attached, collapsed = false))
                    add(DrawerRow.Note(host, attached))
                }
            }
        } else {
            hosts.forEach { (host, attached) -> group(host, attached) }
        }
    }
}

/** The index of [nodeId]'s group in [rows], where the drawer opens when the header's ▾ asks for this host. */
fun List<DrawerRow>.hostIndex(nodeId: String): Int =
    indexOfFirst { (it is DrawerRow.Host && it.host.nodeId == nodeId) || (it is DrawerRow.Space && it.host.nodeId == nodeId) }.coerceAtLeast(0)

/**
 * The row of the place on screen in any layout: its tab or pane row, the cards line or the rail holding it; when its
 * workspace or host is folded, that fold's header. -1 when [here] is nowhere in the list.
 */
fun List<DrawerRow>.hereIndex(here: Here?): Int {
    if (here == null) return -1
    val direct = indexOfFirst {
        when (it) {
            is DrawerRow.Tab -> it.current
            is DrawerRow.Pane -> it.current
            is DrawerRow.Cards -> it.entries.any { e -> here.holds(e.host, e.tab) }
            is DrawerRow.Rail -> it.entries.any { e -> here.holds(e.host, e.tab) }
            else -> false
        }
    }
    if (direct >= 0) return direct
    val space = indexOfFirst { it is DrawerRow.Space && it.collapsed && it.host.nodeId == here.nodeId && it.space.tabs.any { t -> here.holds(it.host, t) } }
    if (space >= 0) return space
    return indexOfFirst { it is DrawerRow.Host && it.collapsed && it.host.nodeId == here.nodeId }
}

/**
 * The row the drawer opens at: one row above the place on screen, so "where am I" is in view with its context,
 * whatever is asking above it. Without a place on screen, [nodeId]'s group when the header asked for that host;
 * else the top.
 */
fun List<DrawerRow>.openIndex(nodeId: String?, here: Here?): Int {
    val at = hereIndex(here)
    return when {
        at >= 0 -> (at - 1).coerceAtLeast(0)
        nodeId != null -> hostIndex(nodeId)
        else -> 0
    }
}
