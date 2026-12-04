package io.github.erikfrish.herdline.ui.home

import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.paneTitle
import io.github.erikfrish.herdline.core.tabTitle
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.ui.session.shortHostLabels

/*
 * One row model for every home variant: host → space (Herdr workspace) → tab → pane, each with a status and a
 * roll-up of its children. Built from attached connections by [homeModel]; nothing below it names Herdr, so another
 * orchestrator only has to produce the same tree.
 */

/** What a row says about the work under it, most urgent first: [ordinal] is the roll-up and the section order. */
enum class HomeStatus { NeedsYou, Error, Working, Done, Idle }

fun AgentStatus.toHome(): HomeStatus = when (this) {
    AgentStatus.Blocked -> HomeStatus.NeedsYou
    AgentStatus.Working -> HomeStatus.Working
    AgentStatus.Done -> HomeStatus.Done
    AgentStatus.Idle, AgentStatus.Unknown -> HomeStatus.Idle
}

/** The glyph's status; an error is drawn as the offline ring, which [AgentStatus.Unknown] stands for. */
fun HomeStatus.toAgent(): AgentStatus = when (this) {
    HomeStatus.NeedsYou -> AgentStatus.Blocked
    HomeStatus.Working -> AgentStatus.Working
    HomeStatus.Done -> AgentStatus.Done
    HomeStatus.Idle -> AgentStatus.Idle
    HomeStatus.Error -> AgentStatus.Unknown
}

/** The roll-up of [this]: the most urgent status, Idle for none. */
fun Iterable<HomeStatus>.worst(): HomeStatus = minOrNull() ?: HomeStatus.Idle

/** A pane: an agent when [program] is set, else a shell. */
data class HomePane(
    val id: String,
    val title: String,
    /** The agent's own name (omp, claude…); null for a shell. */
    val program: String?,
    val status: HomeStatus,
    val focused: Boolean,
    val cwd: String?,
    /** The orchestrator's order of state changes; larger is later. */
    val seq: Long?,
) {
    val isAgent: Boolean get() = program != null
    val key: String get() = "p:$id"
}

data class HomeTab(
    val id: String,
    val title: String,
    val number: Int,
    val label: String,
    /** The worst status of its panes. */
    val status: HomeStatus,
    val panes: List<HomePane>,
    val focused: Boolean,
    val zoomed: Boolean,
) {
    val key: String get() = "t:$id"

    /** The pane a tap on the tab opens: the focused one, else the first agent, else the first. */
    val entry: HomePane? get() = panes.firstOrNull { it.focused } ?: panes.firstOrNull { it.isAgent } ?: panes.firstOrNull()
    val programs: List<String> get() = panes.mapNotNull { it.program }.distinct()
}

data class HomeSpace(
    val id: String,
    val label: String,
    val number: Int,
    val branch: String?,
    /** The worst status of its tabs. */
    val status: HomeStatus,
    val tabs: List<HomeTab>,
    val focused: Boolean,
)

data class HomeHost(
    val node: Node,
    /** The name to show: the title, numbered only when another attached host has the same one. */
    val label: String,
    val offline: Boolean,
    /** No view has arrived yet. */
    val loading: Boolean,
    val boot: String,
    /** [HomeStatus.Error] while offline, else the worst status of its spaces. */
    val status: HomeStatus,
    val spaces: List<HomeSpace>,
) {
    val nodeId: String get() = node.id
}

/** A pane with where it is: the unit of agent lists, search and events. */
data class HomeLeaf(
    val nodeId: String,
    val host: String,
    val boot: String,
    val spaceId: String,
    val space: String,
    val branch: String?,
    val tabId: String,
    val tab: String,
    /** What the row is called: the agent's task, or a shell's tab. */
    val title: String,
    val pane: HomePane,
    val offline: Boolean,
) {
    val isAgent: Boolean get() = pane.isAgent
    val key: String get() = "$nodeId\u0000${pane.id}"
    val where: String get() = listOf(space, tab).filter { it.isNotBlank() }.joinToString(" › ")

    /** Identifies one occurrence of the pane's state: a new state change is a new event. */
    val eventKey: String get() = "$boot\u0000$key\u0000${pane.status}\u0000${pane.seq ?: ""}"
}

/** Where a tap goes: [pane] when set, else the tab's entry pane. */
data class HomeGo(val nodeId: String, val tab: String? = null, val pane: String? = null) {
    /** The remembered-place key, the one the Tabs sheet pins and recents use. */
    val placeKey: String? get() = tab?.let { "t:$it" } ?: pane?.let { "p:$it" }
}

/** One attached host as the model reads it. */
data class HostInput(val node: Node, val view: ShellView?, val offline: Boolean = false)

data class HomeModel(val hosts: List<HomeHost>, val leaves: List<HomeLeaf>) {
    /** A host's name is shown only when there is another to tell it from. */
    val showHost: Boolean get() = hosts.size > 1
    val agents: List<HomeLeaf> get() = leaves.filter { it.isAgent }

    /** The one needs-you count: every agent asking, on every attached host. */
    val needsYou: Int get() = leaves.count { it.isAgent && it.pane.status == HomeStatus.NeedsYou }

    fun tab(nodeId: String, tabId: String): HomeTab? =
        hosts.firstOrNull { it.nodeId == nodeId }?.spaces?.firstNotNullOfOrNull { s -> s.tabs.firstOrNull { it.id == tabId } }

    /** The pane [go] opens. */
    fun paneFor(go: HomeGo): String? = go.pane ?: go.tab?.let { tab(go.nodeId, it)?.entry?.id }

    /** The leaf of [paneId] on [nodeId]. */
    fun leaf(nodeId: String, paneId: String): HomeLeaf? = leaves.firstOrNull { it.nodeId == nodeId && it.pane.id == paneId }
}

fun homeModel(inputs: List<HostInput>): HomeModel {
    val labels = shortHostLabels(inputs.map { it.node })
    val leaves = ArrayList<HomeLeaf>()
    val hosts = inputs.map { input ->
        val label = labels.getValue(input.node.id)
        val view = input.view
        val spaces = view?.workspaces.orEmpty().map { ws ->
            val tabs = view!!.tabsOf(ws.id).map { tab ->
                val panes = view.panesOf(tab.id).map { pane ->
                    val agent = view.agentIn(pane.id)
                    HomePane(
                        id = pane.id,
                        title = view.paneTitle(pane.id),
                        program = agent?.displayName,
                        status = agent?.status?.toHome() ?: HomeStatus.Idle,
                        focused = pane.focused,
                        cwd = pane.cwd,
                        seq = agent?.stateSeq,
                    )
                }
                val tabTitle = view.tabTitle(tab.id)
                for (pane in panes) {
                    leaves += HomeLeaf(
                        nodeId = input.node.id, host = label, boot = view.boot,
                        spaceId = ws.id, space = ws.label, branch = ws.branch,
                        tabId = tab.id, tab = tabTitle,
                        title = if (pane.isAgent || panes.size > 1) pane.title else tabTitle,
                        pane = pane, offline = input.offline,
                    )
                }
                HomeTab(tab.id, tabTitle, tab.number, tab.label, panes.map { it.status }.worst(), panes, tab.focused, tab.zoomed)
            }
            HomeSpace(ws.id, ws.label, ws.number, ws.branch, tabs.map { it.status }.worst(), tabs, ws.focused)
        }
        HomeHost(
            node = input.node,
            label = label,
            offline = input.offline,
            loading = view == null,
            boot = view?.boot.orEmpty(),
            status = if (input.offline) HomeStatus.Error else spaces.map { it.status }.worst(),
            spaces = spaces,
        )
    }
    return HomeModel(hosts, leaves)
}

/** The agent sections' order: what needs the user first, then what is working, finished, and idle. */
val SECTION_ORDER = listOf(HomeStatus.NeedsYou, HomeStatus.Working, HomeStatus.Done, HomeStatus.Idle)

/** How many idle agents a list shows before "Show N more". */
const val IDLE_SHOWN = 5

data class HomeSection(val status: HomeStatus, val rows: List<HomeLeaf>, val hidden: Int)

/**
 * The agents in sections, [SECTION_ORDER]. Within a section the orchestrator's order holds, so rows move only when
 * their status changes; idle ones are newest first ([recency], then the state-change order) and show at most
 * [limit] unless [showAllIdle]. A section nobody is in is left out.
 */
fun homeSections(
    agents: List<HomeLeaf>,
    recency: (HomeLeaf) -> Long = { 0L },
    showAllIdle: Boolean = false,
    limit: Int = IDLE_SHOWN,
): List<HomeSection> = SECTION_ORDER.mapNotNull { status ->
    val rows = agents.filter { it.pane.status == status }
    if (rows.isEmpty()) return@mapNotNull null
    if (status != HomeStatus.Idle) return@mapNotNull HomeSection(status, rows, 0)
    val newest = rows.sortedWith(compareByDescending<HomeLeaf> { recency(it) }.thenByDescending { it.pane.seq ?: -1L })
    if (showAllIdle || newest.size <= limit) HomeSection(status, newest, 0) else HomeSection(status, newest.take(limit), newest.size - limit)
}

/** Every agent in board order: the sections, idle ones uncapped. */
fun homeOrder(agents: List<HomeLeaf>, recency: (HomeLeaf) -> Long = { 0L }): List<HomeLeaf> =
    homeSections(agents, recency, showAllIdle = true).flatMap { it.rows }

/** The agent [step] places from [current] in [order], wrapping; the first when [current] is not in it. */
fun stepAgent(order: List<HomeLeaf>, current: String?, step: Int): HomeLeaf? {
    if (order.isEmpty()) return null
    val at = order.indexOfFirst { it.key == current }
    if (at < 0) return order.first()
    return order[((at + step) % order.size + order.size) % order.size]
}

/** An agent that finished or needs the user and has not been marked seen. */
data class HomeEvent(val leaf: HomeLeaf, val kind: HomeStatus) {
    val key: String get() = leaf.eventKey
}

/**
 * The inbox: agents that need the user or have finished, minus [dismissed] ones, newest first ([recency], then the
 * state-change order; ties keep the orchestrator's order, needs-you before done).
 */
fun homeEvents(agents: List<HomeLeaf>, dismissed: Set<String>, recency: (HomeLeaf) -> Long = { 0L }): List<HomeEvent> =
    agents
        .filter { (it.pane.status == HomeStatus.NeedsYou || it.pane.status == HomeStatus.Done) && it.eventKey !in dismissed }
        .sortedWith(
            compareByDescending<HomeLeaf> { recency(it) }
                .thenByDescending { it.pane.seq ?: -1L }
                .thenBy { it.pane.status.ordinal },
        )
        .map { HomeEvent(it, it.pane.status) }

/**
 * The [dismissed] marks that still name a current event: a state that has moved on forgets its mark. A host in
 * [seen] are the hosts whose agents are in [agents] now; a mark of any other host (not attached yet, no view yet,
 * offline) has nothing to compare with and is kept. A mark is `boot, node, pane, status, seq`.
 */
fun liveDismissals(agents: List<HomeLeaf>, dismissed: Set<String>, seen: Set<String>? = null): Set<String> {
    val current = agents.mapTo(HashSet()) { it.eventKey }
    return dismissed.filterTo(HashSet()) { it in current || (seen != null && it.split('\u0000').getOrNull(1) !in seen) }
}

/** Every pane, agent or shell, that matches every word of [query] in its host, space, branch, tab, title, program or directory. */
fun List<HomeLeaf>.jump(query: String): List<HomeLeaf> {
    val words = query.lowercase().split(' ').filter { it.isNotBlank() }
    if (words.isEmpty()) return emptyList()
    return filter { leaf ->
        val text = listOfNotNull(leaf.host, leaf.space, leaf.branch, leaf.tab, leaf.title, leaf.pane.title, leaf.pane.program, leaf.pane.cwd)
            .joinToString("\n").lowercase()
        words.all { it in text }
    }.sortedBy { it.pane.status.ordinal }
}

/** Jump with nothing typed: what needs the user, then the places visited last ([recent] keys per host, newest first). */
data class JumpIdle(val needsYou: List<HomeLeaf>, val recent: List<HomeLeaf>)

fun HomeModel.jumpIdle(recent: Map<String, List<String>>, limit: Int = 5): JumpIdle {
    val asking = agents.filter { it.pane.status == HomeStatus.NeedsYou }
    val seen = asking.mapTo(HashSet()) { it.key }
    val visited = ArrayList<HomeLeaf>()
    for (host in hosts) {
        for (key in recent[host.nodeId].orEmpty()) {
            val leaf = when {
                key.startsWith("t:") -> tab(host.nodeId, key.removePrefix("t:"))?.entry?.let { leaf(host.nodeId, it.id) }
                key.startsWith("p:") -> leaf(host.nodeId, key.removePrefix("p:"))
                else -> null
            } ?: continue
            if (seen.add(leaf.key)) visited += leaf
        }
    }
    return JumpIdle(asking, visited.take(limit))
}

/** Two letters for a tab on the folded rail: the first letters of two words, or the first two of one. */
fun tabInitials(title: String): String {
    val words = title.split(' ', '-', '_', '.', '/', '·', '›').filter { it.isNotBlank() }
    val letters = when {
        words.size >= 2 -> words.take(2).joinToString("") { it.first().toString() }
        words.size == 1 -> words[0].take(2)
        else -> "?"
    }
    return letters.uppercase()
}

/** One line of a Places list, flattened so a list, a scroll target and a test all read the same rows. */
sealed interface PlaceItem {
    val key: String

    data class Host(val host: HomeHost) : PlaceItem {
        override val key get() = "h:" + host.nodeId
    }

    data class Space(val host: HomeHost, val space: HomeSpace) : PlaceItem {
        override val key get() = "s:" + host.nodeId + ":" + space.id
    }

    data class Tab(val host: HomeHost, val space: HomeSpace, val tab: HomeTab, val open: Boolean) : PlaceItem {
        override val key get() = "t:" + host.nodeId + ":" + tab.id
    }

    data class Pane(val host: HomeHost, val space: HomeSpace, val tab: HomeTab, val pane: HomePane) : PlaceItem {
        override val key get() = "p:" + host.nodeId + ":" + pane.id
    }
}

/**
 * Hosts, their spaces, tabs, and the panes of split tabs that are [open]. A host line only with more than one host
 * ([HomeModel.showHost]); [only] keeps one host's places.
 */
fun HomeModel.placeItems(open: (HomeHost, HomeTab) -> Boolean, only: String? = null): List<PlaceItem> = buildList {
    for (host in hosts) {
        if (only != null && host.nodeId != only) continue
        if (showHost) add(PlaceItem.Host(host))
        for (space in host.spaces) {
            add(PlaceItem.Space(host, space))
            for (tab in space.tabs) {
                val split = tab.panes.size > 1
                val isOpen = split && open(host, tab)
                add(PlaceItem.Tab(host, space, tab, isOpen))
                if (isOpen) tab.panes.forEach { add(PlaceItem.Pane(host, space, tab, it)) }
            }
        }
    }
}
