package io.github.erikfrish.herdline.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.data.HomeVariant
import io.github.erikfrish.herdline.ui.components.SheetCloseButton
import io.github.erikfrish.herdline.ui.components.StatusGlyph
import io.github.erikfrish.herdline.ui.glass.GlassButton
import io.github.erikfrish.herdline.ui.glass.GlassScreen
import io.github.erikfrish.herdline.ui.glass.GlassSegmented
import io.github.erikfrish.herdline.ui.inbox.InboxItem
import io.github.erikfrish.herdline.ui.session.Prompt

/** What a home panel remembers while it is on screen: its tab, drill-down, Show more, inbox and Jump. */
class HomeUi(
    val tab: MutableState<Int>,
    /** Board: the host whose places are shown; null shows the board. */
    val drill: MutableState<String?>,
    val showAll: MutableState<Boolean>,
    /** One list: the inbox is shown instead of the list. */
    val inbox: MutableState<Boolean>,
    val jump: JumpState,
)

@Composable
fun rememberHomeUi(): HomeUi = HomeUi(
    rememberSaveable { mutableStateOf(0) },
    rememberSaveable { mutableStateOf<String?>(null) },
    rememberSaveable { mutableStateOf(false) },
    rememberSaveable { mutableStateOf(false) },
    rememberJump(),
)

/** Builds the context a home list draws and acts through; [go] and [prompt] are the caller's way to navigate and to ask. */
@Composable
fun rememberHomeCtx(
    app: HerdlineApp,
    data: HomeData,
    dense: Boolean,
    accent: Color,
    here: Pair<String, String>?,
    go: (nodeId: String, paneId: String, key: String?) -> Unit,
    prompt: (nodeId: String, Prompt) -> Unit,
): HomeCtx {
    val pins by app.targets.pins.collectAsState()
    val questions = rememberQuestions(app, data.model.leaves)
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    return HomeCtx(data.model, dense, accent, here, pins, questions, expanded, go, prompt, app.targets::togglePin)
}

private fun HomeVariant.title(): Int = when (this) {
    HomeVariant.Current -> R.string.dest_agents
    HomeVariant.AgentsPlaces -> R.string.dest_home
    HomeVariant.Board -> R.string.dest_board
    HomeVariant.OneList -> R.string.dest_places
}

/** The bottom bar's and the rail's label for the home destination. */
fun HomeVariant.destination(): Int = title()

/**
 * The home destination of variants B, C and D: its top bar, and [HomePanel] under it. Tapping any agent or place opens
 * that pane's session, as a notification does. The needs-you count here is [HomeModel.needsYou], the bar's badge.
 */
@Composable
fun HomeScreen(
    app: HerdlineApp,
    variant: HomeVariant,
    onOpen: (nodeId: String, pane: String) -> Unit,
    onConnectHost: () -> Unit,
) {
    val data = rememberHomeData(app)
    val ui = rememberHomeUi()
    val recent by app.targets.recent.collectAsState()
    var prompt by remember { mutableStateOf<Pair<String, Prompt>?>(null) }
    val c = rememberHomeCtx(
        app, data, dense = false, accent = MaterialTheme.colorScheme.primary, here = null,
        go = { node, pane, key ->
            key?.let { app.targets.visited(node, it) }
            onOpen(node, pane)
        },
        prompt = { node, p -> prompt = node to p },
    )
    val inbox = variant == HomeVariant.OneList && ui.inbox.value
    GlassScreen(
        title = if (inbox) stringResource(R.string.home_inbox) else stringResource(variant.title()),
        large = true,
        onBack = if (inbox) ({ ui.inbox.value = false }) else null,
        actions = {
            if (variant == HomeVariant.OneList && !inbox) InboxBell(data.model.needsYou) { ui.inbox.value = true }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            HomePanel(variant, c, data, ui, recent, onConnectHost = onConnectHost)
        }
    }
    PromptHost(app, prompt, onDone = { prompt = null }, onOpen = { node, pane -> onOpen(node, pane) })
}

/** The one-list home's bell: the needs-you count over every host. */
@Composable
fun InboxBell(needsYou: Int, onClick: () -> Unit) {
    val spoken = if (needsYou > 0) pluralStringResource(R.plurals.home_inbox_spoken, needsYou, needsYou) else stringResource(R.string.home_inbox)
    IconButton(onClick = onClick, modifier = Modifier.testTag("home:bell").semantics { contentDescription = spoken }) {
        BadgedBox(badge = { if (needsYou > 0) Badge { Text(needsYou.toString()) } }) {
            Icon(Icons.Default.Notifications, contentDescription = null)
        }
    }
}

/**
 * The variant's own list, the same component in the home screen, in the wide side panel, and (Places only) in the
 * session's ▾ sheet. [c] decides its density; nothing here knows which of them it is in.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomePanel(
    variant: HomeVariant,
    c: HomeCtx,
    data: HomeData,
    ui: HomeUi,
    recent: Map<String, List<String>>,
    modifier: Modifier = Modifier,
    onConnectHost: (() -> Unit)? = null,
) {
    LaunchedEffect(data) { HomeSeen.prune(data.model.agents) }
    val model = data.model
    val drill = ui.drill.value
    // A drilled-into host that is gone returns to the board.
    LaunchedEffect(drill, model.hosts.size) {
        if (drill != null && model.hosts.none { it.nodeId == drill }) ui.drill.value = null
    }
    if (variant == HomeVariant.OneList && ui.inbox.value) {
        InboxList(c, data, modifier)
        return
    }
    val sections = homeSections(model.agents, data::recency, ui.showAll.value)
    HomeList(c, ui.jump.takeIf { model.hosts.isNotEmpty() }, recent, modifier) {
        when {
            model.hosts.isEmpty() -> item(key = "none") {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Muted(stringResource(R.string.inbox_no_hosts))
                    onConnectHost?.let {
                        GlassButton(stringResource(R.string.inbox_connect_host), onClick = it, primary = true, modifier = Modifier.heightIn(min = 48.dp).testTag("home:connect"))
                    }
                }
            }
            variant == HomeVariant.AgentsPlaces -> {
                item(key = "tabs") {
                    val asking = model.needsYou
                    GlassSegmented(
                        options = listOf(
                            stringResource(R.string.home_tab_agents) + if (asking > 0) " · $asking" else "",
                            stringResource(R.string.home_tab_places),
                        ),
                        selected = ui.tab.value,
                        onSelect = { ui.tab.value = it },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        tag = "home:tab",
                    )
                }
                if (ui.tab.value == 0) {
                    agentsContent(c, sections, lead = false, showAll = { ui.showAll.value = true })
                } else {
                    placesContent(c, model.placeItems(c::open))
                }
            }
            variant == HomeVariant.Board -> {
                if (drill != null) {
                    item(key = "drill") { DrillHeader(c, drill) { ui.drill.value = null } }
                    placesContent(c, model.placeItems(c::open, only = drill))
                } else {
                    item(key = "hosts") { HostChips(model) { ui.drill.value = it } }
                    agentsContent(c, sections, lead = !c.dense, showAll = { ui.showAll.value = true })
                }
            }
            else -> placesContent(c, model.placeItems(c::open))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HostChips(model: HomeModel, onHost: (String) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (host in model.hosts) {
            val asking = host.spaces.sumOf { s -> s.tabs.sumOf { t -> t.panes.count { it.status == HomeStatus.NeedsYou } } }
            AssistChip(
                onClick = { onHost(host.nodeId) },
                label = {
                    Text(
                        if (model.showHost) host.label else stringResource(R.string.dest_places),
                        maxLines = 1,
                    )
                },
                leadingIcon = if (host.status != HomeStatus.Idle) {
                    { Box(Modifier.clearAndSetSemantics { }) { StatusGlyph(host.status.toAgent(), 8.dp, slot = 18.dp, offline = host.offline) } }
                } else null,
                trailingIcon = if (asking > 0) {
                    { Text(asking.toString(), style = MaterialTheme.typography.labelMedium) }
                } else null,
                shape = CircleShape,
                modifier = Modifier.testTag("home:host-chip:${host.nodeId}"),
            )
        }
    }
}

@Composable
private fun DrillHeader(c: HomeCtx, host: String, onBack: () -> Unit) {
    val label = c.model.hosts.firstOrNull { it.nodeId == host }?.label.orEmpty()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.testTag("home:drill-back")) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
        }
        Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 1)
    }
}

/**
 * The events only: agents that need the user, with the question when the host says it, and agents that finished;
 * newest first. A tap opens the pane; a swipe marks the event seen, and it stays gone until the agent's state moves on.
 */
@Composable
fun InboxList(c: HomeCtx, data: HomeData, modifier: Modifier = Modifier) {
    val events = homeEvents(data.model.agents, HomeSeen.keys, data::recency)
    LazyColumn(modifier.fillMaxSize().testTag("home:inbox")) {
        if (events.isEmpty()) {
            item(key = "none") { Muted(stringResource(R.string.home_inbox_empty)) }
        }
        items(events, key = { it.key }) { event ->
            val swipe = rememberSwipeToDismissBoxState()
            val leaf = event.leaf
            SwipeToDismissBox(
                state = swipe,
                backgroundContent = {},
                onDismiss = { HomeSeen.dismiss(event.key) },
            ) {
                Box(Modifier.background(MaterialTheme.colorScheme.background)) {
                    InboxItem(
                        leaf.toRow(c.model.showHost),
                        onOpen = { c.go(leaf.nodeId, leaf.pane.id, "p:" + leaf.pane.id) },
                        question = c.questions[leaf.eventKey]?.takeIf { event.kind == HomeStatus.NeedsYou },
                        dense = c.dense,
                        selected = c.isHere(leaf.nodeId, leaf.pane.id),
                    )
                }
            }
        }
        item(key = "end") { Spacer(Modifier.size(24.dp)) }
    }
}

/**
 * The session's ▾ sheet in a Home variant: Places, the same rows as Home's Places and the side panel, opened at the
 * current [host] ([only] keeps just that host's, as the Board's drill-down does). Jump is on top.
 */
@Composable
fun PlacesSheet(
    c: HomeCtx,
    ui: HomeUi,
    recent: Map<String, List<String>>,
    host: String,
    only: String?,
    onNewWorkspace: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val items = c.model.placeItems(c::open, only)
    val at = items.indexOfFirst { it is PlaceItem.Host && it.host.nodeId == host }
    Column(modifier.testTag("home:sheet")) {
        Row(
            Modifier.fillMaxWidth().padding(start = 24.dp).heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.dest_places), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            SheetCloseButton(onClose, modifier = Modifier.padding(end = 8.dp), tag = "home:sheet:close")
        }
        HomeList(c, ui.jump, recent, Modifier.weight(1f), scrollIndex = at.coerceAtLeast(0), scrollKey = host) {
            placesContent(c, items)
            item(key = "new-workspace") {
                GlassButton(
                    stringResource(R.string.new_workspace),
                    onClick = onNewWorkspace,
                    icon = Icons.Default.Add,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).heightIn(min = 48.dp).testTag("home:new-workspace"),
                )
            }
        }
    }
}
