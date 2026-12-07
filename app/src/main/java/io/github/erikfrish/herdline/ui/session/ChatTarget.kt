package io.github.erikfrish.herdline.ui.session

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import io.github.erikfrish.herdline.core.tabTitle
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.isChatAgent
import io.github.erikfrish.herdline.core.readableTitle
import io.github.erikfrish.herdline.core.Pane
import io.github.erikfrish.herdline.data.SessionPlace
import io.github.erikfrish.herdline.data.modeRun
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.constrainHeight

/**
 * CT-1: the pane this phone reads ("Reading here"), kept apart from Herdr's
 * shared focus ("On desktop"). Explicit pane, tab and workspace choices on
 * the phone also focus that target on Herdr. Incoming notifications may be
 * read locally. Desktop focus changes never pull the phone away from its
 * chosen conversation, and navigation never sends input.
 *
 * It holds for one daemon run ([boot]): pane ids are only unique within one,
 * so a new run drops it. A new agent instance in the same pane keeps it; the
 * transcript's own identity resets what Chat shows (ChatHistory.merge).
 */
data class ReadingTarget(val pane: String, val boot: String)

/**
 * The reading target once the view says [boot]: the [current] one within the
 * same daemon run, even if its pane has closed (Chat says so, S5, and never
 * falls back to the desktop by itself). Otherwise, the first time, [opened]
 * (a notification, deep link or Agents row) or else [desktop], read once and
 * not followed. Before any view, nothing changes.
 */
fun readingFor(current: ReadingTarget?, boot: String?, opened: String?, desktop: String?): ReadingTarget? = when {
    boot == null -> current
    current != null && current.boot == boot -> current
    else -> (opened ?: desktop)?.let { ReadingTarget(it, boot) }
}

/** A validated entry: explicit opens win, then the exact saved tab/pane, then the live desktop. */
internal fun sessionEntry(view: ShellView?, saved: SessionPlace?, opened: String? = null): Pane? {
    if (view == null || view.boot.isBlank()) return null
    fun pane(id: String?) = view.panes.firstOrNull { it.id == id && view.tabs.any { tab -> tab.id == it.tab } }
    return pane(opened)
        ?: saved?.takeIf { samePanes(it.boot, view.boot) }?.let { place -> pane(place.pane)?.takeIf { it.tab == place.tab } }
        ?: pane(view.focusedPane)
        ?: view.focusedTab?.let { tab -> pane(paneForTab(view, tab, emptyMap())) }
}

/**
 * Whether a place saved in run [saved] can name the same pane in run [now]: the same run, or a
 * herdr-core server restarted on the same core, whose holder keeps each terminal's address and
 * its tab label (the tab must still hold the pane, [sessionEntry]). A Herdr restart reuses pane ids.
 */
internal fun samePanes(saved: String, now: String): Boolean =
    modeRun(saved) == modeRun(now) || coreId(saved)?.let { it == coreId(now) } == true

/** The core id in a herdr-core boot (`core-<id>-<pid>…`, pump.rs), else null. */
private fun coreId(boot: String): String? =
    boot.removePrefix("core-").takeIf { it != boot }?.substringBefore('-')?.takeIf { it.isNotEmpty() }

/** A first snapshot can establish topology before an asynchronous core Chat claim settles. */
internal fun sessionEntryReady(
    view: ShellView?, entry: Pane?, chat: Boolean, chatPending: Boolean, frameFocus: String?,
): Boolean = view != null && !chatPending &&
    (entry == null || chat || (view.focusedPane == entry.id && frameFocus == entry.id))

/** No mode is selected before entry unless this screen has a valid retained presentation. */
internal fun sessionHeaderMode(ready: Boolean, chat: Boolean, retained: Boolean?): Boolean? =
    if (ready) chat else retained

/** Whether the session's mode is known yet: entered, or shown from a retained presentation. */
internal fun sessionModeKnown(ready: Boolean, retained: Boolean): Boolean = ready || retained

/**
 * Whether the terminal is drawn on the way in: once the mode is known, or when the remembered look says this
 * pane opens in Terminal ([lookChat] false). Before that a pane that opens in Chat never shows its terminal.
 */
internal fun terminalDrawn(ready: Boolean, retained: Boolean, lookChat: Boolean?): Boolean =
    sessionModeKnown(ready, retained) || lookChat == false

/** How Chat appears: the first Chat of a screen at once (a fade would show the terminal beneath), later ones fade in. */
internal fun chatEnters(seen: Boolean): EnterTransition =
    if (seen) fadeIn(tween(150, easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f))) else EnterTransition.None

/**
 * Chat → Terminal: Chat stays over the terminal until the terminal drew its pane at its own grid, as the
 * connect reveal does (SessionScreen's framePainted). Coming on screen the terminal keeps its body blank
 * until the host repainted at the new grid (TerminalView's EnterQuiet), and Chat fading out at once showed
 * the key bar over that blank body. [on] from the switch; it ends on the first painted frame after the
 * terminal went blank for its entry ([drew]), back in Chat, or after [CHAT_COVER_MS].
 */
internal data class ChatCover(val on: Boolean = false, val blanked: Boolean = false) {
    /** What the terminal drew now: nothing ([blank]), or its pane at its grid ([painted]). */
    fun drew(blank: Boolean, painted: Boolean): ChatCover = when {
        !on -> this
        blank -> copy(blanked = true)
        blanked && painted -> ChatCover()
        else -> this
    }
}

/** The longest Chat covers a terminal coming on screen: a pane that never paints shows as it is. */
internal const val CHAT_COVER_MS = 1_200L

/**
 * Lays the content out [heightPx] tall from the top while set, whatever room it has now: Chat covering the
 * terminal keeps the size it had, so the key bar taking the composer's place never moves its list (the
 * re-pin to the end scrolled it up and back). Taller than the room, it runs under the parent's clip.
 */
internal fun Modifier.heldHeight(heightPx: Int?): Modifier = if (heightPx == null) this else layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = heightPx, maxHeight = heightPx))
    layout(placeable.width, constraints.constrainHeight(heightPx)) { placeable.place(0, 0) }
}

/** Acknowledging focus is not landing: wait for the matching frame within the same deadline. */
internal suspend fun restoreTerminal(timeoutMs: Long, focus: suspend () -> Boolean, landed: Flow<Boolean>): Boolean =
    withTimeoutOrNull(timeoutMs) { focus() && landed.first { it } } == true


/** True when the [target]'s pane is no longer in [view] (S5). Unknown without a view of the same run. */
fun readingClosed(target: ReadingTarget?, view: ShellView?): Boolean =
    target != null && view != null && view.boot == target.boot && view.panes.none { it.id == target.pane }

/**
 * The pane a choice of [tab] reads: the one last read there on this phone
 * ([lastRead], by tab), else the one Herdr reports focused in it (read, not
 * set), else its first supported Chat agent, else its first pane.
 */
fun paneForTab(view: ShellView, tab: String, lastRead: Map<String, String>): String? {
    val panes = view.panesOf(tab)
    return lastRead[tab]?.takeIf { pane -> panes.any { it.id == pane } }
        ?: panes.firstOrNull { it.focused }?.id
        ?: panes.firstOrNull { isChatAgent(view.agentIn(it.id)?.agent) }?.id
        ?: panes.firstOrNull()?.id
}

/** The pane a choice of [workspace] reads: its active tab's, as [paneForTab] picks. */
fun paneForWorkspace(view: ShellView, workspace: String, lastRead: Map<String, String>): String? =
    view.workspaces.firstOrNull { it.id == workspace }?.activeTab?.let { paneForTab(view, it, lastRead) }

/**
 * The desktop's pane, named in Chat only when it isn't the one read here
 * (S2's "Desktop: ‹tab›"); null when they match or either is unknown.
 */
fun desktopElsewhere(reading: String?, desktop: String?): String? =
    desktop?.takeIf { reading != null && it != reading }

/**
 * A tab as the header says it: its [title] as displayed ([tabTitle]), its
 * 1-based [number] of [count] in its workspace's tabs, that workspace's
 * [workspace] title as `session_place_spoken` says it, and the workspace's
 * 1-based place [workspaceNumber] of [workspaceCount] by `Workspace.number`.
 */
data class SpokenTab(
    val id: String,
    val title: String,
    val number: Int,
    val count: Int,
    val workspace: String,
    val workspaceNumber: Int,
    val workspaceCount: Int,
)

/** [tabId] as the header says it; a workspace without a readable label is [fallback], as the header's is. Null when not in view. */
fun ShellView.spokenTab(tabId: String, fallback: String): SpokenTab? {
    val tab = tabs.firstOrNull { it.id == tabId } ?: return null
    val siblings = tabsOf(tab.workspace)
    val workspace = workspaces.firstOrNull { it.id == tab.workspace }?.let { readableTitle(it.label) } ?: fallback
    val place = workspaces.sortedBy { it.number }.indexOfFirst { it.id == tab.workspace } + 1
    return SpokenTab(
        tab.id, tabTitle(tab.id), siblings.indexOfFirst { it.id == tab.id } + 1, siblings.size,
        workspace, place, workspaces.size,
    )
}

/** Which S2 sentence says where the desktop is (SN-1). */
sealed interface DesktopSpoken {
    /** No collision: the desktop's tab by its name. */
    data class Named(val desktop: String) : DesktopSpoken

    /** The desktop is on another pane of the tab read here. */
    data object SameTab : DesktopSpoken

    /** Another tab of the same workspace with the same name: its n of N. */
    data class Numbered(val desktop: String, val number: Int, val count: Int) : DesktopSpoken

    /** A tab of another workspace with the same name: that workspace. */
    data class InWorkspace(val desktop: String, val workspace: String) : DesktopSpoken

    /** As [InWorkspace], but that workspace is said as the one read here: its n of N. */
    data class InWorkspaceNumbered(val desktop: String, val number: Int, val count: Int) : DesktopSpoken
}

/**
 * SN-1: the desktop's tab is said by name unless that name is the one of
 * [readTab], the tab read here (exact, as displayed: a case difference is
 * text the user sees differ). Then it is told apart by where it is: the same
 * tab, its place in the same workspace, or the other workspace, by its
 * place there too when that workspace is said as the one read here.
 */
fun desktopSpoken(readTab: SpokenTab, desktopTab: SpokenTab, sameWorkspace: Boolean): DesktopSpoken = when {
    desktopTab.title != readTab.title -> DesktopSpoken.Named(desktopTab.title)
    desktopTab.id == readTab.id -> DesktopSpoken.SameTab
    sameWorkspace -> DesktopSpoken.Numbered(desktopTab.title, desktopTab.number, desktopTab.count)
    desktopTab.workspace == readTab.workspace ->
        DesktopSpoken.InWorkspaceNumbered(desktopTab.title, desktopTab.workspaceNumber, desktopTab.workspaceCount)
    else -> DesktopSpoken.InWorkspace(desktopTab.title, desktopTab.workspace)
}

