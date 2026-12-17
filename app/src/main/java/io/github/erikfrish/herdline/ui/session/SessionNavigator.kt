package io.github.erikfrish.herdline.ui.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Tab
import io.github.erikfrish.herdline.core.paneTabTitle
import io.github.erikfrish.herdline.data.DrawerOrder
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.data.Settings
import io.github.erikfrish.herdline.ui.places.viewFor
import io.github.erikfrish.herdline.ui.places.HostInput
import io.github.erikfrish.herdline.ui.places.activityKeys
import io.github.erikfrish.herdline.ui.places.lastActivityOrder
import io.github.erikfrish.herdline.ui.places.placesModel
import io.github.erikfrish.herdline.ui.places.entries
import io.github.erikfrish.herdline.ui.places.ranks
import io.github.erikfrish.herdline.ui.places.seq

/** What the session's navigation asks of the live link; [connectionLink] is the real one. */
internal interface SessionLink {
    /** The live view, read at the call, never a composition's. */
    val view: ShellView?

    /** The link is Connected now. */
    val connected: Boolean

    fun focusPane(pane: String)

    fun focusTab(tab: String)
}

internal fun connectionLink(connection: Connection): SessionLink = object : SessionLink {
    override val view: ShellView? get() = connection.view.value
    override val connected: Boolean get() = connection.state.value is Connection.State.Connected
    override fun focusPane(pane: String) {
        connection.focusPane(pane)
    }
    override fun focusTab(tab: String) {
        connection.focusTab(tab)
    }
}

/** The part of [SessionNavigator] that outlives a connection: it lives as long as the screen. */
internal class NavigatorKept {
    // The pane last read in each tab on this phone, for a choice of the tab (paneForTab).
    val lastRead = mutableStateMapOf<String, String>()

    // [terminalLate]: the opening whose wait ran out; [terminalTitle]: its tab's name as the header says it,
    // while it opens and if it couldn't; [terminalFailed]: the pane it couldn't open, said once with Try again.
    var terminalLate by mutableStateOf<TerminalOpening?>(null)
    var terminalTitle by mutableStateOf("")
    var terminalFailed by mutableStateOf<String?>(null)

    // The user's choices on this screen (Chat, a pane, tab or workspace): a newer one cancels a pending Terminal.
    var choices by mutableIntStateOf(0)
}

/**
 * Which pane this phone reads on one live link, and the choices that move it: a pane, a tab, a step, the
 * landing of a tab Herdr focuses, a created tab, and an explicit Terminal from Chat ([TerminalOpen.kt]).
 * One per connection ([rememberSessionNavigator]); [kept] holds what the screen keeps across reconnects.
 */
internal class SessionNavigator(
    private val link: SessionLink,
    private val node: String,
    private val session: String,
    private val kept: NavigatorKept,
) {
    // Reading is local to the live link; the settled tab/pane checkpoint belongs to the host session.
    var chosenReading by mutableStateOf<ReadingTarget?>(null)
        private set
    var entered by mutableStateOf(false)
        private set
    var restoreRefused by mutableStateOf(false)

    // A Terminal tab or workspace choice: the tab whose pane Herdr focuses next becomes the one read here.
    // Per connection: one asked of a lost link never lands, and must not hold navigation after Retry.
    var pendingTab by mutableStateOf<String?>(null)
        private set
    var createdTab by mutableStateOf<Connection.CreatedTab?>(null)
        private set
    private var createdAtChoice by mutableIntStateOf(0)

    // An explicit Terminal from Chat on a pane the desktop isn't on (TerminalOpen.kt): Chat stays on that pane until
    // Herdr's focus lands there.
    var terminalOpening by mutableStateOf<TerminalOpening?>(null)
        private set

    // The pane of a new tab whose program the phone is still starting.
    var agentStarting by mutableStateOf<String?>(null)
        private set

    val lastRead: Map<String, String> get() = kept.lastRead
    var terminalLate by kept::terminalLate
    val terminalTitle: String get() = kept.terminalTitle
    var terminalFailed by kept::terminalFailed
    var choices by kept::choices
        private set

    /** A choice of the user's on this screen that reads no pane itself (a Chat tap): it cancels a pending Terminal. */
    fun chose() {
        choices++
    }

    /** Reads [pane] here. Nothing is asked of Herdr. */
    fun readHere(pane: String) {
        val shown = link.view?.takeIf { entered && link.connected } ?: return
        val target = shown.panes.firstOrNull { it.id == pane } ?: return
        choices++
        terminalFailed = null
        chosenReading = ReadingTarget(pane, shown.boot)
        pendingTab = null
        kept.lastRead[target.tab] = pane
    }

    /** The screen entered on [reading], once it was ready; false when it had already, or isn't. */
    fun enter(reading: ReadingTarget?, ready: Boolean): Boolean {
        if (entered || !ready) return false
        chosenReading = reading
        entered = true
        return true
    }

    fun choosePane(pane: String, ready: Boolean) {
        if (!ready) return
        readHere(pane)
        link.focusPane(pane)
    }

    /**
     * A tab choice opens and focuses the exact pane remembered on this phone. [view] is the one on screen,
     * [shownTab] its tab; [land] hears the side the tab comes in from (I2).
     */
    fun chooseTab(tab: String, ready: Boolean, view: ShellView?, shownTab: String?, land: (Int) -> Unit) {
        if (!ready) return
        choices++
        val shown = view ?: return
        // Strip tap, drawer pick, TalkBack step, swipe: the tab comes in from the side it sits on (I2).
        land(landingStep(shown.workspaces.flatMap { shown.tabsOf(it.id) }.map { it.id }, shownTab, tab))
        val pane = paneForTab(shown, tab, kept.lastRead)
        if (pane != null) {
            choosePane(pane, ready)
        } else {
            pendingTab = tab
            link.focusTab(tab)
        }
    }

    /**
     * The tab [step] away from [tab] in [order] (see [swipeTabs]), on the run on screen ([shownBoot]);
     * null at either end, or when the link is on another run.
     */
    fun stepTarget(shownBoot: String?, order: List<Tab>, tab: String?, step: Int): String? {
        if (link.view?.boot != shownBoot) return null
        val index = order.indexOfFirst { it.id == tab }
        return if (index >= 0) order.getOrNull(index + step)?.id else null
    }

    /** A Terminal tab or workspace choice lands where Herdr puts the focus: that pane is then the one read here. */
    fun onDesktopPane(desktopPane: String?, view: ShellView?) {
        val wanted = pendingTab ?: return
        val landed = desktopPane?.takeIf { p -> view?.panes?.firstOrNull { it.id == p }?.tab == wanted } ?: return
        pendingTab = null
        readHere(landed)
    }

    /** A tab made on this screen: a choice of its own, whose pane is read once a view of its run has it ([landCreated]). */
    fun created(created: Connection.CreatedTab) {
        choices++
        terminalOpening = null
        createdTab = created
        createdAtChoice = choices
    }

    /**
     * The created tab to read now that [view] holds its pane, else null; a view of another run or a later
     * choice drops it.
     */
    fun landCreated(view: ShellView?): Connection.CreatedTab? {
        val created = createdTab ?: return null
        val shown = view ?: return null
        if (shown.boot != created.boot || choices != createdAtChoice) {
            createdTab = null
        } else if (shown.panes.any { it.id == created.pane && it.tab == created.tab }) {
            createdTab = null
            return created
        }
        return null
    }

    /**
     * Runs [start] for [pane]'s program, its tab taking no keys until it ends: typing would mix with its
     * command. The hold goes however it ends, a cancel included, unless a newer start holds it.
     */
    suspend fun <T> whileAgentStarts(pane: String, start: suspend () -> T): T {
        agentStarting = pane
        try {
            return start()
        } finally {
            if (agentStarting == pane) agentStarting = null
        }
    }

    /** Whether keys may go to [desktopPane]: not while its program is still starting. */
    fun takesKeys(desktopPane: String?): Boolean = agentStarting.let { it == null || it != desktopPane }

    /** The core restarted: terminal ids may name other terminals now, so what this phone chose by id goes. */
    fun coreRestarted() {
        chosenReading = null
        entered = false
        kept.lastRead.clear()
        pendingTab = null
        terminalOpening = null
        terminalLate = null
        terminalFailed = null
    }

    /** The pane on screen was seen in [tab]. */
    fun seen(tab: String, pane: String) {
        kept.lastRead[tab] = pane
    }

    /**
     * Every explicit Terminal for [pane] (null: the desktop's). Terminal shows the desktop's pane, so from
     * Chat it shows at once only when the live view and the frame are both on [pane]; otherwise Chat stays
     * on it until they are ([TerminalOpening], [terminalStart]), asking Herdr to focus it only when the view
     * is elsewhere. From Terminal, as before. [show] puts Terminal on screen.
     */
    fun openTerminal(
        pane: String?,
        chatMode: Boolean,
        keyboard: Boolean,
        view: ShellView?,
        seen: (timedOut: Boolean) -> TerminalSeen,
        show: (pane: String?, keyboard: Boolean) -> Unit,
    ) {
        terminalFailed = null
        if (!chatMode || pane == null) {
            terminalOpening = null
            show(pane, keyboard)
            return
        }
        // A repeat tap while it opens asks nothing more.
        if (terminalOpening?.let { it.pane == pane && it.choice == choices } == true) return
        kept.terminalTitle = view?.paneTabTitle(pane).orEmpty()
        val opening = view?.boot?.let { TerminalOpening(node, session, it, pane, choices, keyboard) }
        when (opening?.let { terminalStart(it, seen(false)) } ?: TerminalStart.Failed) {
            TerminalStart.Immediate -> {
                terminalOpening = null
                show(pane, keyboard)
            }
            TerminalStart.AwaitOnly -> terminalOpening = opening
            TerminalStart.FocusAndAwait -> {
                terminalOpening = opening
                link.focusPane(pane)
            }
            TerminalStart.Failed -> {
                terminalOpening = null
                terminalFailed = pane
            }
        }
    }

    /** The pending Terminal, against what the screen shows now: it lands only when the view and the frame are on its pane. */
    fun landTerminal(seen: (timedOut: Boolean) -> TerminalSeen, show: (pane: String?, keyboard: Boolean) -> Unit) {
        val opening = terminalOpening ?: return
        when (terminalLanding(opening, seen(terminalLate === opening))) {
            TerminalLanding.Waiting -> Unit
            TerminalLanding.Cancelled -> terminalOpening = null
            TerminalLanding.Failed -> {
                terminalOpening = null
                terminalFailed = opening.pane
            }
            TerminalLanding.Landed -> {
                terminalOpening = null
                show(opening.pane, opening.keyboard)
            }
        }
    }
}

/**
 * The tabs a swipe walks through, in order. Under Inbox or Last activity: matches the drawer's status-grouped order
 * (Needs you → Working → Idle/Recent, newest first inside each group) when it lists [current]; else the workspace's
 * tabs in Herdr's order.
 */
internal fun swipeTabs(view: ShellView, node: Node, settings: Settings, workspace: String?, current: String?): List<Tab> {
    val inWorkspace = workspace?.let(view::tabsOf).orEmpty()
    val drawer = settings.viewFor(node.id)
    val inbox = drawer.layout == io.github.erikfrish.herdline.data.DrawerLayout.Inbox
    if (!inbox && drawer.order != DrawerOrder.LastActivity) return inWorkspace
    val hosts = placesModel(listOf(HostInput(node, view))).hosts
    val host = hosts.firstOrNull() ?: return inWorkspace
    val byId = view.tabs.associateBy { it.id }
    val entries = if (inbox) {
        val newest = compareByDescending<io.github.erikfrish.herdline.ui.places.TabEntry> { it.tab.updatedMs ?: Long.MIN_VALUE }
            .thenByDescending { it.tab.seq ?: Long.MIN_VALUE }
        val all = host.entries(drawer)
        val attention = all.filter { it.tab.status == io.github.erikfrish.herdline.ui.places.PlaceStatus.NeedsYou || it.tab.status == io.github.erikfrish.herdline.ui.places.PlaceStatus.Error }
            .sortedWith(compareBy<io.github.erikfrish.herdline.ui.places.TabEntry> { it.tab.status.ordinal }.then(newest))
        val working = all.filter { it.tab.status == io.github.erikfrish.herdline.ui.places.PlaceStatus.Working }.sortedWith(newest)
        val settled = all.filter { it.tab.status == io.github.erikfrish.herdline.ui.places.PlaceStatus.Done || it.tab.status == io.github.erikfrish.herdline.ui.places.PlaceStatus.Idle }.sortedWith(newest)
        attention + working + settled
    } else {
        val ranks = lastActivityOrder(hosts.activityKeys(drawer, mapOf(node.id to drawer))).ranks()
        val all = host.entries(drawer).sortedBy { ranks[it.key] ?: Int.MAX_VALUE }
        val attention = all.filter { it.tab.status == io.github.erikfrish.herdline.ui.places.PlaceStatus.NeedsYou || it.tab.status == io.github.erikfrish.herdline.ui.places.PlaceStatus.Error }
        val working = all.filter { it.tab.status == io.github.erikfrish.herdline.ui.places.PlaceStatus.Working }
        val idle = all.filter { it.tab.status == io.github.erikfrish.herdline.ui.places.PlaceStatus.Done || it.tab.status == io.github.erikfrish.herdline.ui.places.PlaceStatus.Idle }
        attention + working + idle
    }
    val ordered = entries.mapNotNull { byId[it.tab.id] }
    return ordered.takeIf { list -> list.any { it.id == current } } ?: inWorkspace
}

/** One navigator per connection, sharing the screen's [NavigatorKept]. */
@Composable
internal fun rememberSessionNavigator(connection: Connection): SessionNavigator {
    val kept = remember { NavigatorKept() }
    return remember(connection) { SessionNavigator(connectionLink(connection), connection.node.id, connection.node.session, kept) }
}
