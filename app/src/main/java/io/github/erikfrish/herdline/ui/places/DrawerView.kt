package io.github.erikfrish.herdline.ui.places

import io.github.erikfrish.herdline.core.Layout
import io.github.erikfrish.herdline.data.DrawerLayout
import io.github.erikfrish.herdline.data.DrawerOrder
import io.github.erikfrish.herdline.data.DrawerShow
import io.github.erikfrish.herdline.data.DrawerView
import io.github.erikfrish.herdline.data.Settings

/*
 * The drawer's view: how its tabs are laid out, in what order and which of them show. Pure, so the filter, the order
 * with its hold and the pane map are tested without a screen. The order's meaning is in docs/ordering.md.
 */

fun Settings.drawerView() = DrawerView(drawerLayout, drawerOrder, drawerShow, hideShells, hideIdleDone)

fun Settings.withView(view: DrawerView) = copy(
    drawerLayout = view.layout, drawerOrder = view.order, drawerShow = view.show,
    hideShells = view.hideShells, hideIdleDone = view.hideIdleDone,
)

/** [nodeId]'s own view, or the default one when the host follows it. */
fun Settings.viewFor(nodeId: String): DrawerView = hostViews[nodeId] ?: drawerView()

/** These settings with [nodeId] wearing [view]; null puts the host back on the default view. */
fun Settings.withHostView(nodeId: String, view: DrawerView?) =
    copy(hostViews = if (view == null) hostViews - nodeId else hostViews + (nodeId to view))

/** What the pill's label names, in order: the layout, then the order and the status choice when they are not the defaults. */
fun DrawerView.labelParts(): List<Enum<*>> = buildList {
    add(layout)
    if (layout != DrawerLayout.Inbox && order != DrawerOrder.Workspace) add(order)
    if (show != DrawerShow.All) add(show)
}

/** A tab with an agent in it; the rest are shells. */
val PlaceTab.isAgentTab: Boolean get() = panes.any { it.isAgent }

/** The tab's latest state change: its agents' largest seq, null for a shell or an agent the host sent none for. */
val PlaceTab.seq: Long? get() = panes.mapNotNull { it.seq }.maxOrNull()

/**
 * Whether the drawer lists this tab. A tab that needs you is never left out by a toggle. A status choice other than All
 * lists exactly what matches it and replaces the toggles, so Ready never lists nothing under Hide idle and done.
 */
fun PlaceTab.shown(view: DrawerView): Boolean {
    val idleOrDone = status == PlaceStatus.Idle || status == PlaceStatus.Done
    return when (view.show) {
        DrawerShow.NeedsYou -> status == PlaceStatus.NeedsYou
        DrawerShow.Working -> panes.any { it.status == PlaceStatus.Working }
        DrawerShow.Ready -> isAgentTab && idleOrDone
        DrawerShow.All -> when {
            status == PlaceStatus.NeedsYou -> true
            !isAgentTab -> !view.hideShells
            else -> !(view.hideIdleDone && idleOrDone)
        }
    }
}

/** A tab with where it lives, so a flat list can name its workspace. */
data class TabEntry(val host: PlaceHost, val space: PlaceSpace, val tab: PlaceTab) {
    val key: String get() = host.nodeId + ":" + tab.id
}

/** The tabs [view] lists, in Herdr's order. */
fun PlaceHost.entries(view: DrawerView): List<TabEntry> =
    spaces.flatMap { space -> space.tabs.filter { it.shown(view) }.map { TabEntry(this, space, it) } }

/** How many of this host's tabs [view] leaves out. */
fun PlaceHost.hiddenTabs(view: DrawerView): Int =
    if (!view.narrowing) 0 else spaces.sumOf { s -> s.tabs.count { !it.shown(view) } }

/** How many tabs [view] leaves out on the hosts that wear it: every host but those with their [own] view. */
fun PlacesModel.hiddenTabs(view: DrawerView, own: Map<String, DrawerView> = emptyMap()): Int =
    hosts.sumOf { if (it.nodeId in own) 0 else it.hiddenTabs(view) }

/** The muted workspace a flat row says before its title: the last path part, at most 12 characters; blank when it has no name. */
fun workspacePrefix(space: PlaceSpace): String = space.label.trimEnd('/').substringAfterLast('/').trim().let { if (it.length > PREFIX_MAX) it.take(PREFIX_MAX - 1) + "…" else it }

private const val PREFIX_MAX = 12

/**
 * One tab as the order sees it. [seq] is the host's state-change sequence, null when unknown. Compare keys only within the
 * same host run, [boot].
 */
data class ActivityKey(val key: String, val boot: String, val seq: Long?)

/** The listed tabs as keys, in Herdr's order, each with its seq; a host with its [own] view lists what that view does. */
fun List<PlaceHost>.activityKeys(view: DrawerView, own: Map<String, DrawerView> = emptyMap()): List<ActivityKey> =
    flatMap { host -> host.entries(own[host.nodeId] ?: view).map { ActivityKey(it.key, host.boot, it.tab.seq) } }

/**
 * [rows], most recent state change first. They arrive in Herdr's order, which breaks ties and orders the rows without a
 * seq, placed last. Seqs are compared only within one boot: each boot's rows stay together, in the order the boots first
 * appear, so two hosts or a restarted daemon never interleave on numbers that do not compare.
 */
fun lastActivityOrder(rows: List<ActivityKey>): List<ActivityKey> =
    rows.groupBy { it.boot }.values.flatMap { run ->
        run.withIndex()
            .sortedWith(compareBy<IndexedValue<ActivityKey>>({ it.value.seq == null }, { -(it.value.seq ?: 0L) }, { it.index }))
            .map { it.value }
    }

/**
 * What the drawer keeps showing while it is open: the rows the user is looking at, [held], each with the seq it had then,
 * so it stays in its place. Rows that disappeared are dropped and new rows join at the end in [fresh] order. Nothing on
 * screen moves until the user asks for the fresh order or opens the drawer again.
 */
fun heldOrder(held: List<ActivityKey>, fresh: List<ActivityKey>): List<ActivityKey> {
    val present = fresh.mapTo(HashSet()) { it.key }
    val kept = held.filter { it.key in present }
    val seen = kept.mapTo(HashSet()) { it.key }
    return kept + fresh.filter { it.key !in seen }
}

/**
 * How many of the [fresh] rows changed state since [shown] was taken: a new seq or a row that was not there. Zero when
 * updating would move nothing; otherwise at least 1, so "N changed · Update order" never offers to update nothing.
 */
fun changedSince(shown: List<ActivityKey>, fresh: List<ActivityKey>): Int {
    fun layout(rows: List<ActivityKey>) = rows.map { it.key to (it.seq == null) }
    if (layout(shown) == layout(fresh)) return 0
    val before = shown.associate { it.key to it.seq }
    return fresh.count { it.key !in before || before[it.key] != it.seq }.coerceAtLeast(1)
}

/** The position of each held key, for sorting a host's tabs. */
fun List<ActivityKey>.ranks(): Map<String, Int> = withIndex().associate { it.value.key to it.index }

/** One pane of a tab's map: a rectangle in the unit square. */
data class MapCell(val pane: String, val x: Float, val y: Float, val w: Float, val h: Float)

/**
 * The pane map of a tab: its split tree laid into the unit square. A tab without a tree, or whose tree does not name
 * exactly its [panes], gets a balanced arrangement (two side by side, three as one beside two, four as a grid).
 */
fun miniMap(layout: Layout?, panes: List<String>): List<MapCell> {
    if (panes.isEmpty()) return emptyList()
    val tree = layout?.takeIf { l -> l.leaves().let { it.size == panes.size && it.toSet() == panes.toSet() } } ?: balanced(panes, true)
    val out = ArrayList<MapCell>(panes.size)
    place(tree, 0f, 0f, 1f, 1f, out)
    return out
}

private fun Layout.leaves(): List<String> = when (this) {
    is Layout.Leaf -> listOf(pane)
    is Layout.Split -> a.leaves() + b.leaves()
}

private fun balanced(panes: List<String>, horizontal: Boolean): Layout {
    if (panes.size == 1) return Layout.Leaf(panes[0])
    val half = panes.size / 2
    return Layout.Split(horizontal, 0.5, balanced(panes.take(half), !horizontal), balanced(panes.drop(half), !horizontal))
}

private fun place(l: Layout, x: Float, y: Float, w: Float, h: Float, out: MutableList<MapCell>) {
    when (l) {
        is Layout.Leaf -> out += MapCell(l.pane, x, y, w, h)
        is Layout.Split -> {
            val r = l.ratio.toFloat().coerceIn(0.2f, 0.8f)
            if (l.horizontal) {
                place(l.a, x, y, w * r, h, out)
                place(l.b, x + w * r, y, w * (1 - r), h, out)
            } else {
                place(l.a, x, y, w, h * r, out)
                place(l.b, x, y + h * r, w, h * (1 - r), out)
            }
        }
    }
}
