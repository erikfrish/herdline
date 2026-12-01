package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Tab
import io.github.erikfrish.herdline.core.readableTitle

/*
 * Readable names for Herdr targets. An agent kind such as "omp" says what
 * runs, not which task it is, so it never becomes a title; pane IDs are
 * internal and never shown as one either. Every terminal-supplied part goes
 * through readableTitle, the one sanitizer, before it is shown.
 */

/**
 * A label the user gave the tab, as opposed to Herdr's default number or the
 * program name Herdr gives a tab it starts from a template ("OMP"): such a
 * tab is named by its agent's task, as Agents names it.
 */
internal fun ShellView.userLabel(tab: Tab): String? =
    readableTitle(tab.label)?.takeIf { label ->
        label != tab.number.toString() &&
            panesOf(tab.id).none { pane -> agentIn(pane.id)?.agent?.equals(label, ignoreCase = true) == true }
    }

/**
 * The pane's title: the agent's task title, then the tab's own label when the
 * pane is the tab's only one, then the pane label, the working directory's
 * last segment, and finally the tab's number.
 */
fun ShellView.paneTitle(paneId: String): String {
    val pane = panes.firstOrNull { it.id == paneId }
    val tab = pane?.let { p -> tabs.firstOrNull { it.id == p.tab } }
    val agent = agentIn(paneId)
    return agent?.let { readableTitle(it.title, it.agent) }
        ?: tab?.takeIf { panesOf(it.id).size == 1 }?.let(::userLabel)
        ?: readableTitle(pane?.label, agent?.agent)
        ?: pane?.cwd?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
        ?: tab?.let { "Tab ${it.number}" }
        ?: "Pane"
}

/**
 * The tab's title: the name the user gave it in Herdr, which stays put while
 * agents retitle and tells apart tabs running the same task (lab.3 D1:
 * "alice" and "alice2" both read "work"); else a one-pane tab is named by its
 * pane, and a split tab by the pane it focuses.
 */
fun ShellView.tabTitle(tabId: String): String {
    val tab = tabs.firstOrNull { it.id == tabId } ?: return "Tab"
    userLabel(tab)?.let { return it }
    val panes = panesOf(tabId)
    val lead = panes.firstOrNull { it.focused } ?: panes.firstOrNull()
    return lead?.let { paneTitle(it.id) } ?: "Tab ${tab.number}"
}

/**
 * What the session header and the Tabs call the tab [paneId] is in
 * ([tabTitle]), so a cue about the pane names the tab the user sees there;
 * a pane not in view keeps its own [paneTitle].
 */
fun ShellView.paneTabTitle(paneId: String): String =
    panes.firstOrNull { it.id == paneId }?.let { tabTitle(it.tab) } ?: paneTitle(paneId)

/** Where a pane sits, "workspace › tab", to tell apart panes with equal titles. */
fun ShellView.paneWhere(paneId: String): String {
    val pane = panes.firstOrNull { it.id == paneId } ?: return ""
    val workspace = workspaces.firstOrNull { it.id == pane.workspace }?.label
    val tab = tabs.firstOrNull { it.id == pane.tab }?.let { userLabel(it) ?: it.number.toString() }
    return listOfNotNull(workspace, tab).joinToString(" › ")
}

/**
 * What the composer calls [paneId] in its placeholder, hint and notices: its tab as the header names
 * it ([paneTabTitle]), whatever the harness titles its terminal; "workspace › tab" when a pane of
 * another tab reads the same.
 */
fun ShellView.composerTitle(paneId: String): String {
    val title = paneTabTitle(paneId)
    val tab = panes.firstOrNull { it.id == paneId }?.tab
    val collides = panes.any { it.id != paneId && it.tab != tab && paneTabTitle(it.id) == title }
    return paneWhere(paneId).takeIf { collides && it.isNotEmpty() } ?: title
}

/**
 * A notification's text for [paneId]: "workspace › tab", then the pane's own
 * title when it says more than the tab's name. Null for a pane not in view.
 */
fun notificationBody(view: ShellView, paneId: String): String? {
    val where = view.paneWhere(paneId).ifEmpty { return null }
    val title = view.paneTitle(paneId)
    return if (where.endsWith(title)) where else "$where · $title"
}
