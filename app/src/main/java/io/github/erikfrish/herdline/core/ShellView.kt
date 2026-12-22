/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline.core

import io.github.erikfrish.herdline.core.json.longOrNull
import io.github.erikfrish.herdline.core.json.stringOrNull
import org.json.JSONObject

/** Herdr's agent status, as the daemon reports it for every client alike. */
enum class AgentStatus {
    Idle, Working, Blocked, Done, Unknown;

    /** Rank for attention ordering: lower needs the user sooner. */
    val attention: Int get() = when (this) {
        Blocked -> 0
        Working -> 1
        Done -> 2
        Idle -> 3
        Unknown -> 4
    }

    companion object {
        fun parse(value: String) = when (value) {
            "idle" -> Idle
            "working" -> Working
            "blocked" -> Blocked
            "done" -> Done
            else -> Unknown
        }
    }
}

data class Workspace(
    val id: String,
    val number: Int,
    val label: String,
    val branch: String?,
    val ahead: Int?,
    val behind: Int?,
    val worktree: String?,
    val linkedWorktree: Boolean,
    val activeTab: String,
    val focused: Boolean,
    val status: AgentStatus,
    val color: String? = null,
    val icon: String? = null,
)

data class Tab(
    val id: String,
    val workspace: String,
    val number: Int,
    val label: String,
    val zoomed: Boolean,
    val focused: Boolean,
    val status: AgentStatus,
    /** Tern only: the tab's split tree; null where Tern's tree was not understood. */
    val layout: Layout? = null,
    /**
     * Classic Herdr only: whether the user named the tab in Herdr ([label] is theirs), or Herdr chose it;
     * null where the server does not say (herdr-core, Tern).
     */
    val custom: Boolean? = null,
    val color: String? = null,
    /** Epoch millis of the tab's last update; null where the backend does not say. */
    val updatedMs: Long? = null,
)

/** A session the backend moved to its archive (OpenCode): not a tab until it is unarchived. */
data class ArchivedSession(
    val id: String,
    val workspace: String,
    val workspaceLabel: String,
    val title: String,
    val updatedMs: Long,
    val archivedMs: Long,
    val color: String? = null,
    val icon: String? = null,
)

/** A tab's split tree as Tern reports it: panes at the leaves, [Split.ratio] the share of [Split.a]. */
sealed interface Layout {
    data class Leaf(val pane: String) : Layout
    data class Split(val horizontal: Boolean, val ratio: Double, val a: Layout, val b: Layout) : Layout

    companion object {
        /** `{"leaf":pane}` or `{"split":{axis,ratio,a,b}}`; null for anything else. Axis `row` puts a beside b. */
        fun parse(o: JSONObject?): Layout? {
            o ?: return null
            o.stringOrNull("leaf")?.let { return Leaf(it) }
            val split = o.optJSONObject("split") ?: return null
            val a = parse(split.optJSONObject("a")) ?: return null
            val b = parse(split.optJSONObject("b")) ?: return null
            return Split(split.optString("axis") == "row", split.optDouble("ratio", 0.5), a, b)
        }
    }
}

/** What only Tern says about a pane (`panes[].tern`). */
data class TernPane(
    val program: String?,
    /** The exit status once the program ended. */
    val exited: Int?,
    val keepOpen: Boolean,
    val cols: Int,
    val rows: Int,
    /** Its output was recent. */
    val active: Boolean,
    /** OMP's session file, reported only once it exists on the host. */
    val ompSessionFile: String?,
) {
    companion object {
        fun parse(o: JSONObject?): TernPane? = o?.let {
            TernPane(
                program = it.stringOrNull("program"),
                exited = if (it.isNull("exited")) null else it.optInt("exited"),
                keepOpen = it.optBoolean("keep_open"),
                cols = it.optInt("cols"),
                rows = it.optInt("rows"),
                active = it.optBoolean("active"),
                ompSessionFile = it.stringOrNull("omp_session_file"),
            )
        }
    }
}

data class Pane(
    val id: String,
    val workspace: String,
    val tab: String,
    val label: String?,
    val cwd: String?,
    val focused: Boolean,
    /**
     * A native omp, never a terminal the phone draws: herdr-core's mod panel (nothing attached
     * or drawn for it), or Tern's omp drawing its UI as surfaces (its grid holds only the shell's lines).
     */
    val kind: PaneKind = PaneKind.Terminal,
    /** Why Chat cannot read this pane (a [ReasonCode]); null where it can. Herdr panes never carry one. */
    val chat: String? = null,
    /**
     * herdr-core only: a hookless OMP's pid where the core's restart would take it as it stands (OMP by its
     * command line, idle or done, started from a shell), the process a Restart with Chat offer is for; null
     * where none is.
     */
    val restartable: Long? = null,
    /** Why the pane shows no terminal at all (`mod_panel`, `terminal_lost`); null for a live terminal. */
    val unsupported: String? = null,
    /**
     * herdr-core only: true while this phone holds an interactive stream, so it
     * owns the core's size and its input goes in. Herdr panes omit it (null):
     * they always take input.
     */
    val interactive: Boolean? = null,
    val chatPending: Boolean = false,
    /** Tern only: what Tern says of the pane; its screen is a snapshot at the pane's own size. */
    val tern: TernPane? = null,
) {
    /** Whether typing and paste may go to this pane now. */
    val takesInput: Boolean get() = interactive != false && unsupported == null
}

enum class PaneKind {
    Terminal, Mod;

    companion object {
        fun parse(value: String?) = if (value == "mod") Mod else Terminal
    }
}

data class Agent(
    val pane: String,
    val workspace: String,
    val tab: String,
    val name: String?,
    val agent: String?,
    val title: String?,
    val status: AgentStatus,
    val focused: Boolean,
    /**
     * Herdr's `state_change_seq` for this agent: a larger value is a later
     * state change. It is an order, not a time; null when the daemon sent none.
     */
    val stateSeq: Long? = null,
    /** An explicit failure, distinct from an unrecognised status. */
    val error: Boolean = false,
) {
    val displayName: String get() = name ?: agent ?: "agent"
}

/** The daemon's workspaces, tabs, panes, and agents (see `view.rs`). */
data class ShellView(
    val revision: Long,
    /** The daemon run; pane IDs are never reused within one. */
    val boot: String,
    val focusedWorkspace: String?,
    val focusedTab: String?,
    val focusedPane: String?,
    val updateAvailable: String?,
    val workspaces: List<Workspace>,
    val tabs: List<Tab>,
    val panes: List<Pane>,
    val agents: List<Agent>,
    val archived: List<ArchivedSession> = emptyList(),
) {
    val workspace: Workspace? get() = workspaces.firstOrNull { it.id == focusedWorkspace }
    val tab: Tab? get() = tabs.firstOrNull { it.id == focusedTab }

    fun tabsOf(workspace: String) = tabs.filter { it.workspace == workspace }.sortedBy { it.number }

    fun panesOf(tab: String) = panes.filter { it.tab == tab }

    fun agentIn(pane: String) = agents.firstOrNull { it.pane == pane }

    /**
     * Agents by what needs the user first: asking, then working, then
     * finished, then idle. Within a status the daemon's order holds, so
     * rows move only when their status changes.
     */
    fun agentsByAttention(): List<Agent> = agents.sortedBy { it.status.attention }

    companion object {
        fun parse(json: String): ShellView {
            val o = JSONObject(json)
            return ShellView(
                revision = o.optLong("revision"),
                boot = o.optString("boot"),
                focusedWorkspace = o.stringOrNull("focused_workspace"),
                focusedTab = o.stringOrNull("focused_tab"),
                focusedPane = o.stringOrNull("focused_pane"),
                updateAvailable = o.stringOrNull("update_available"),
                workspaces = o.list("workspaces") {
                    Workspace(
                        id = getString("id"),
                        number = optInt("number"),
                        label = getString("label"),
                        branch = stringOrNull("branch"),
                        ahead = if (isNull("ahead")) null else optInt("ahead"),
                        behind = if (isNull("behind")) null else optInt("behind"),
                        worktree = stringOrNull("worktree"),
                        linkedWorktree = optBoolean("linked_worktree"),
                        activeTab = getString("active_tab"),
                        focused = optBoolean("focused"),
                        status = AgentStatus.parse(optString("status")),
                        color = optString("color").takeIf { it.isNotBlank() },
                        icon = optString("icon").takeIf { it.isNotBlank() },
                    )
                },
                tabs = o.list("tabs") {
                    Tab(
                        id = getString("id"),
                        workspace = getString("workspace"),
                        number = optInt("number"),
                        label = getString("label"),
                        zoomed = optBoolean("zoomed"),
                        focused = optBoolean("focused"),
                        status = AgentStatus.parse(optString("status")),
                        layout = Layout.parse(optJSONObject("layout")),
                        custom = if (has("custom") && !isNull("custom")) getBoolean("custom") else null,
                        color = optString("color").takeIf { it.isNotBlank() },
                        updatedMs = longOrNull("updated_ms"),
                    )
                },
                panes = o.list("panes") {
                    Pane(
                        id = getString("id"),
                        workspace = getString("workspace"),
                        tab = getString("tab"),
                        label = stringOrNull("label"),
                        cwd = stringOrNull("cwd"),
                        focused = optBoolean("focused"),
                        kind = PaneKind.parse(stringOrNull("kind")),
                        chat = stringOrNull("chat"),
                        restartable = if (has("restartable") && !isNull("restartable")) getLong("restartable") else null,
                        unsupported = stringOrNull("unsupported"),
                        interactive = if (has("interactive") && !isNull("interactive")) optBoolean("interactive") else null,
                        chatPending = optBoolean("chat_pending"),
                        tern = TernPane.parse(optJSONObject("tern")),
                    )
                },
                agents = o.list("agents") {
                    val status = optString("status")
                    Agent(
                        pane = getString("pane"),
                        workspace = getString("workspace"),
                        tab = getString("tab"),
                        name = stringOrNull("name"),
                        agent = stringOrNull("agent"),
                        title = stringOrNull("title"),
                        status = AgentStatus.parse(status),
                        error = status == "error",
                        stateSeq = longOrNull("state_seq"),
                        focused = optBoolean("focused"),
                    )
                },
                archived = o.list("archived") {
                    ArchivedSession(
                        id = getString("id"),
                        workspace = optString("workspace"),
                        workspaceLabel = optString("workspace_label"),
                        title = optString("title"),
                        updatedMs = optLong("updated_ms"),
                        archivedMs = optLong("archived_ms"),
                        color = optString("color").takeIf { it.isNotBlank() },
                        icon = optString("icon").takeIf { it.isNotBlank() },
                    )
                },
            )
        }


        private fun <T> JSONObject.list(key: String, item: JSONObject.() -> T): List<T> {
            val array = optJSONArray(key) ?: return emptyList()
            return List(array.length()) { array.getJSONObject(it).item() }
        }
    }
}
