package io.github.erikfrish.herdline.ui.places

import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.paneTitle
import io.github.erikfrish.herdline.core.tabTitle
import io.github.erikfrish.herdline.core.userLabel
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.ui.session.shortHostLabels

/*
 * One row model for the drawer: host → space (Herdr workspace) → tab → pane, each with a status and a
 * roll-up of its children. Built from attached connections by [placesModel]; nothing below it names Herdr, so another
 * orchestrator only has to produce the same tree.
 */

/** What a row says about the work under it, most urgent first: [ordinal] is the roll-up and the section order. */
enum class PlaceStatus { NeedsYou, Error, Working, Done, Idle }

fun AgentStatus.toHome(): PlaceStatus = when (this) {
    AgentStatus.Blocked -> PlaceStatus.NeedsYou
    AgentStatus.Working -> PlaceStatus.Working
    AgentStatus.Done -> PlaceStatus.Done
    AgentStatus.Idle, AgentStatus.Unknown -> PlaceStatus.Idle
}

/** AgentStatus has no error value. Drawer glyphs and labels also take the original place status. */
fun PlaceStatus.toAgent(): AgentStatus = when (this) {
    PlaceStatus.NeedsYou -> AgentStatus.Blocked
    PlaceStatus.Working -> AgentStatus.Working
    PlaceStatus.Done -> AgentStatus.Done
    PlaceStatus.Idle -> AgentStatus.Idle
    PlaceStatus.Error -> AgentStatus.Unknown
}

/** The roll-up of [this]: the most urgent status, Idle for none. */
fun Iterable<PlaceStatus>.worst(): PlaceStatus = minOrNull() ?: PlaceStatus.Idle

/** A pane: an agent when [program] is set, else a shell. */
data class PlacePane(
    val id: String,
    val title: String,
    /** The agent's own name (omp, claude…); null for a shell. */
    val program: String?,
    val status: PlaceStatus,
    val focused: Boolean,
    val cwd: String?,
    /** The orchestrator's order of state changes; larger is later. */
    val seq: Long?,
) {
    val isAgent: Boolean get() = program != null
    val key: String get() = "p:$id"
}

data class PlaceTab(
    val id: String,
    val title: String,
    val number: Int,
    val label: String,
    /** The worst status of its panes. */
    val status: PlaceStatus,
    val panes: List<PlacePane>,
    val focused: Boolean,
    val zoomed: Boolean,
    /** Tern's split tree of the tab; null where the host does not say. */
    val layout: io.github.erikfrish.herdline.core.Layout? = null,
    val color: String? = null,
    /** Epoch millis of the last update; null where the backend does not say. */
    val updatedMs: Long? = null,
) {
    val key: String get() = "t:$id"

    /** The pane a tap on the tab opens: the focused one, else the first agent, else the first. */
    val entry: PlacePane? get() = panes.firstOrNull { it.focused } ?: panes.firstOrNull { it.isAgent } ?: panes.firstOrNull()
    val programs: List<String> get() = panes.mapNotNull { it.program }.distinct()
}

data class PlaceSpace(
    val id: String,
    val label: String,
    val number: Int,
    val branch: String?,
    /** The worst status of its tabs. */
    val status: PlaceStatus,
    val tabs: List<PlaceTab>,
    val focused: Boolean,
    val color: String? = null,
    val icon: String? = null,
)

data class PlaceHost(
    val node: Node,
    /** The name to show: the title, numbered only when another attached host has the same one. */
    val label: String,
    val offline: Boolean,
    /** No view has arrived yet. */
    val loading: Boolean,
    val boot: String,
    /** [PlaceStatus.Error] while offline, else the worst status of its spaces. */
    val status: PlaceStatus,
    val spaces: List<PlaceSpace>,
    /** What the backend reported it does; null before it connected. */
    val capabilities: io.github.erikfrish.herdline.core.Capabilities? = null,
    /** Sessions the backend archived, newest archived first. */
    val archived: List<io.github.erikfrish.herdline.core.ArchivedSession> = emptyList(),
) {
    val nodeId: String get() = node.id
}

/** A pane with where it is: the unit of agent lists, search and events. */
data class PlaceLeaf(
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
    val pane: PlacePane,
    val offline: Boolean,
) {
    val isAgent: Boolean get() = pane.isAgent
    val key: String get() = "$nodeId\u0000${pane.id}"
    val where: String get() = listOf(space, tab).filter { it.isNotBlank() }.joinToString(" › ")

    /** Identifies one occurrence of the pane's state: a new state change is a new event. */
    val eventKey: String get() = "$boot\u0000$key\u0000${pane.status}\u0000${pane.seq ?: ""}"
}

/** One attached host as the model reads it. */
data class HostInput(val node: Node, val view: ShellView?, val offline: Boolean = false, val capabilities: io.github.erikfrish.herdline.core.Capabilities? = null)

data class PlacesModel(val hosts: List<PlaceHost>, val leaves: List<PlaceLeaf>) {
    /** A host's name is shown only when there is another to tell it from. */
    val showHost: Boolean get() = hosts.size > 1
    val agents: List<PlaceLeaf> get() = leaves.filter { it.isAgent }

    /** The one needs-you count: every agent asking, on every attached host. */
    val needsYou: Int get() = leaves.count { it.isAgent && it.pane.status == PlaceStatus.NeedsYou }

    fun tab(nodeId: String, tabId: String): PlaceTab? =
        hosts.firstOrNull { it.nodeId == nodeId }?.spaces?.firstNotNullOfOrNull { s -> s.tabs.firstOrNull { it.id == tabId } }

    /** The leaf of [paneId] on [nodeId]. */
    fun leaf(nodeId: String, paneId: String): PlaceLeaf? = leaves.firstOrNull { it.nodeId == nodeId && it.pane.id == paneId }
}

fun placesModel(inputs: List<HostInput>): PlacesModel {
    val labels = shortHostLabels(inputs.map { it.node })
    val leaves = ArrayList<PlaceLeaf>()
    val hosts = inputs.map { input ->
        val label = labels.getValue(input.node.id)
        val view = input.view
        val spaces = view?.workspaces.orEmpty().map { ws ->
            val tabs = view!!.tabsOf(ws.id).map { tab ->
                val panes = view.panesOf(tab.id).map { pane ->
                    val agent = view.agentIn(pane.id)
                    PlacePane(
                        id = pane.id,
                        title = view.paneTitle(pane.id),
                        program = agent?.displayName,
                        status = if (agent?.error == true) PlaceStatus.Error else agent?.status?.toHome() ?: PlaceStatus.Idle,
                        focused = pane.focused,
                        cwd = pane.cwd,
                        seq = agent?.stateSeq,
                    )
                }
                val tabTitle = view.tabTitle(tab.id)
                // A one-pane tab the user named reads that name, as its header does, even under an agent
                // whose terminal title follows its folder (QA 0.6.198: a tab named gb listed as gc).
                val named = panes.size == 1 && view.userLabel(tab) != null
                for (pane in panes) {
                    leaves += PlaceLeaf(
                        nodeId = input.node.id, host = label, boot = view.boot,
                        spaceId = ws.id, space = ws.label, branch = ws.branch,
                        tabId = tab.id, tab = tabTitle,
                        title = if (!named && (pane.isAgent || panes.size > 1)) pane.title else tabTitle,
                        pane = pane, offline = input.offline,
                    )
                }
                PlaceTab(tab.id, tabTitle, tab.number, tab.label, panes.map { it.status }.worst(), panes, tab.focused, tab.zoomed, tab.layout, tab.color, tab.updatedMs)
            }
            PlaceSpace(ws.id, ws.label, ws.number, ws.branch, tabs.map { it.status }.worst(), tabs, ws.focused, ws.color, ws.icon)
        }
        PlaceHost(
            node = input.node,
            label = label,
            offline = input.offline,
            loading = view == null,
            boot = view?.boot.orEmpty(),
            status = if (input.offline) PlaceStatus.Error else spaces.map { it.status }.worst(),
            spaces = spaces,
            capabilities = input.capabilities,
            archived = view?.archived.orEmpty().sortedByDescending { it.archivedMs },
        )
    }
    return PlacesModel(hosts, leaves)
}

/** Every pane, agent or shell, that matches every word of [query] in its host, space, branch, tab, title, program or directory. */
fun List<PlaceLeaf>.jump(query: String): List<PlaceLeaf> {
    val words = query.lowercase().split(' ').filter { it.isNotBlank() }
    if (words.isEmpty()) return emptyList()
    return filter { leaf ->
        val text = listOfNotNull(leaf.host, leaf.space, leaf.branch, leaf.tab, leaf.title, leaf.pane.title, leaf.pane.program, leaf.pane.cwd)
            .joinToString("\n").lowercase()
        words.all { it in text }
    }.sortedBy { it.pane.status.ordinal }
}
