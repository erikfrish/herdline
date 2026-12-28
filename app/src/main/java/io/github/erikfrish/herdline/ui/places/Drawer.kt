package io.github.erikfrish.herdline.ui.places

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import io.github.erikfrish.herdline.ui.theme.NodeColors
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import io.github.erikfrish.herdline.ui.components.rememberHaptics
import io.github.erikfrish.herdline.ui.components.Press
import io.github.erikfrish.herdline.ui.components.enter
import io.github.erikfrish.herdline.ui.components.glide
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.components.motionSpec
import io.github.erikfrish.herdline.ui.components.pressScale
import io.github.erikfrish.herdline.ui.chat.DisclosureArrow
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import androidx.compose.material3.TextButton
import io.github.erikfrish.herdline.ui.theme.color
import io.github.erikfrish.herdline.data.DrawerOrder
import io.github.erikfrish.herdline.data.DrawerLayout
import io.github.erikfrish.herdline.data.DrawerView
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.ui.components.NodeAvatar
import io.github.erikfrish.herdline.ui.components.StatusGlyph
import io.github.erikfrish.herdline.ui.components.TerminalIcon
import io.github.erikfrish.herdline.ui.components.statusSpoken
import io.github.erikfrish.herdline.ui.glass.GlassMenu
import io.github.erikfrish.herdline.ui.glass.GlassMenuItem
import io.github.erikfrish.herdline.ui.glass.menuColor
import io.github.erikfrish.herdline.ui.session.Prompt
import io.github.erikfrish.herdline.ui.session.SearchField
import io.github.erikfrish.herdline.ui.session.elidePlace
import io.github.erikfrish.herdline.ui.session.statusLabel

/** What the drawer asks of the app: every way out of it. */
class DrawerActions(
    /** Opens [paneId] of [nodeId] on the session screen; [key] (`t:…` or `p:…`) is the place it was picked as. */
    val openPane: (nodeId: String, paneId: String, key: String?) -> Unit,
    val prompt: (nodeId: String, Prompt) -> Unit,
    val pin: (nodeId: String, key: String) -> Unit,
    val connect: (Node) -> Unit,
    val disconnect: (Node) -> Unit,
    val edit: (Node) -> Unit,
    val hosts: () -> Unit,
    val addHost: () -> Unit,
    val settings: () -> Unit,
    val importConfig: () -> Unit = hosts,
    /** Asks the launcher to pin a shortcut to the host, or to one of its workspaces. */
    val shortcut: (Node, PlaceSpace?) -> Unit = { _, _ -> },
    /** Brings an archived session of [nodeId] back as a tab. */
    val unarchive: (nodeId: String, id: String) -> Unit = { _, _ -> },
) {
    companion object {
        /**
         * Actions that always run what [latest] gives now. The drawer keeps one set of actions across recompositions,
         * but what they act on (the host on screen, its connection, a new request) is the screen's state at the time
         * of the tap, not the state when the set was first made.
         */
        fun following(latest: () -> DrawerActions) = DrawerActions(
            openPane = { node, pane, key -> latest().openPane(node, pane, key) },
            prompt = { node, p -> latest().prompt(node, p) },
            pin = { node, key -> latest().pin(node, key) },
            connect = { latest().connect(it) },
            disconnect = { latest().disconnect(it) },
            edit = { latest().edit(it) },
            hosts = { latest().hosts() },
            addHost = { latest().addHost() },
            settings = { latest().settings() },
            importConfig = { latest().importConfig() },
            shortcut = { node, space -> latest().shortcut(node, space) },
            unarchive = { node, id -> latest().unarchive(node, id) },
        )
    }
}

/** The drawer's sheet content: Jump, Needs you, every host's places, and the fixed footer. */
@Composable
fun DrawerContent(
    app: HerdlineApp,
    places: PlacesModel,
    here: Here?,
    /** Bumped each time the drawer opens; [scrollHost] is the host to open at, null for the top. */
    openSeq: Int,
    scrollHost: String?,
    actions: DrawerActions,
    modifier: Modifier = Modifier,
    /** Whether the wide layout keeps this drawer open beside the session; shown by the pin button's state. */
    pinned: Boolean = false,
    /** Toggles the pin; the button is there only when this is set. */
    onPinDrawer: (() -> Unit)? = null,
) {
    val nodes by app.nodes.nodes.collectAsState()
    val pins by app.targets.pins.collectAsState()
    val updateDot by app.updates.stableDot.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var folds by rememberSaveable { mutableStateOf(DrawerFolds()) }
    val idle = remember(nodes, places) {
        val attached = places.hosts.mapTo(HashSet()) { it.nodeId }
        nodes.filter { it.id !in attached }.map { idleHost(it, it.title) }
    }
    val settings by app.settings.settings.collectAsState()
    val view = settings.drawerView()
    val showHost = places.hosts.size + idle.size > 1
    // A lone host has no header to pick its own view from: the pill's view is its view (as in drawerRows).
    val own = if (showHost) settings.hostViews else emptyMap()
    var sheet by rememberSaveable { mutableStateOf(false) }
    // The matches the view leaves out, shown for this search only; a cleared search is a new one.
    var reveal by remember(query.isBlank()) { mutableStateOf(false) }
    var hostSheet by rememberSaveable { mutableStateOf<String?>(null) }
    // Last activity: the order on screen is held from the moment the drawer opens (and from a change of order), each
    // tab with the rank it had then; live changes only count towards "N changed · Update order".
    val fresh = remember(places, view, own) {
        val hosts = places.hosts.filter { (own[it.nodeId] ?: view).order == DrawerOrder.LastActivity }
        if (hosts.isEmpty()) emptyList() else lastActivityOrder(hosts.activityKeys(view, own))
    }
    var held by remember(openSeq, view.order, own.mapValues { it.value.order }) { mutableStateOf(emptyList<ActivityKey>()) }
    val onScreen = heldOrder(held, fresh)
    SideEffect { held = onScreen }
    val changed = changedSince(onScreen, fresh)
    val ranks = remember(onScreen) { onScreen.ranks() }
    val hiddenTabs = remember(places, view, own) { places.hiddenTabs(view, own) }
    val rows = remember(places, idle, here, folds, query, view, ranks, own, nodes, reveal, pins) { drawerRows(places, idle, here, folds, query, view, ranks, own, nodes, reveal, pins) }
    val questions = rememberQuestions(app, places.leaves)
    val state = rememberLazyListState()
    LaunchedEffect(openSeq, query, view.layout) {
        state.scrollToItem(if (query.isBlank()) rows.openIndex(scrollHost, here) else 0)
    }
    // The place just tapped, highlighted at once while the drawer closes (C2); each open starts clean.
    val pick = remember(openSeq, here) { mutableStateOf<Pair<String, String>?>(null) }
    val motion = motionAllowed()
    Column(modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).statusBarsPadding().testTag("drawer")) {
        val empty = rows.singleOrNull() == DrawerRow.NoHosts
        if (!empty || onPinDrawer != null) {
            Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                // With no host there is nothing to search or filter: the footer's Add host is the way on.
                if (!empty) {
                    Box(Modifier.weight(1f)) { SearchField(query, { query = it }, stringResource(R.string.drawer_jump), tag = "drawer:jump") }
                    ViewPill(view, hiddenTabs) { sheet = true }
                } else {
                    Box(Modifier.weight(1f))
                }
                if (onPinDrawer != null) PinDrawerButton(pinned, onPinDrawer)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        CompositionLocalProvider(LocalPick provides pick) {
        LazyColumn(Modifier.fillMaxSize().testTag("drawer:list"), state = state, contentPadding = PaddingValues(bottom = 68.dp)) {
            // One level pins: the host where there are several, else the workspace, whose + stays in reach of a long list.
            fun pins(row: DrawerRow) = if (showHost) row is DrawerRow.Host else row is DrawerRow.Space
            val line: @Composable androidx.compose.foundation.lazy.LazyItemScope.(DrawerRow) -> Unit = { row ->
                // A fold or a question coming or going moves the rows, never snaps them (C1); nothing fades out over its replacement.
                val glides = if (motion) Modifier.animateItem(fadeInSpec = enter(), placementSpec = glide(), fadeOutSpec = null) else Modifier
                Box(
                    when {
                        row is DrawerRow.Cards -> glides
                        // Pinned while its tabs scroll under it, so it covers them.
                        pins(row) -> glides.background(menuColor()).padding(horizontal = 8.dp)
                        else -> glides.padding(horizontal = 8.dp)
                    },
                ) {
                    when (row) {
                        is DrawerRow.NeedsHeader -> SectionLabel(stringResource(R.string.drawer_needs_you), row.count, AgentStatus.Blocked)
                        is DrawerRow.Needs -> LeafRow(row.leaf, here, showHost, questions[row.leaf.eventKey], null, actions, pins, "needs", ringOn = openSeq)
                        is DrawerRow.Section -> InboxHeader(row) {
                            val k = folds.inboxKey(row.scopeId, row.kind)
                            folds = if (row.kind == InboxKind.Archived) {
                                folds.copy(inboxExpanded = if (k in folds.inboxExpanded) folds.inboxExpanded - k else folds.inboxExpanded + k)
                            } else {
                                folds.copy(inboxCollapsed = if (k in folds.inboxCollapsed) folds.inboxCollapsed - k else folds.inboxCollapsed + k)
                            }
                        }
                        is DrawerRow.ShowMore -> ActionRow(
                            stringResource(R.string.inbox_show_more, row.count), Icons.Default.Add, 8.dp, "drawer:more:${row.scopeId}",
                        ) { folds = folds.copy(inboxExpanded = folds.inboxExpanded + folds.inboxKey(row.scopeId, InboxKind.Recent)) }
                        is DrawerRow.ArchivedTab -> ArchivedItem(row, actions)
                        is DrawerRow.Found -> LeafRow(row.leaf, here, showHost, null, query, actions, pins, "jump")
                        is DrawerRow.Host -> HostHeader(row, actions, { hostSheet = row.host.nodeId }) { host ->
                            folds = folds.copy(hosts = if (host in folds.hosts) folds.hosts - host else folds.hosts + host)
                        }
                        is DrawerRow.Note -> HostNote(row, showHost, actions)
                        is DrawerRow.Space -> SpaceHeader(row, showHost, actions) {
                            val k = row.host.nodeId + ":" + row.space.id
                            folds = folds.copy(spaces = if (k in folds.spaces) folds.spaces - k else folds.spaces + k)
                        }
                        is DrawerRow.Tab -> TabItem(row, showHost, pins[row.host.nodeId].orEmpty(), actions) {
                            val k = row.host.nodeId + ":" + row.tab.id
                            folds = folds.copy(tabs = folds.tabs + (k to !row.open))
                        }
                        is DrawerRow.Pane -> PaneItem(row, showHost, pins[row.host.nodeId].orEmpty(), actions)
                        is DrawerRow.NewTab -> {
                            // I5: a long press makes the tab at once with the program last used on this host (hold, then sent).
                            val programs = row.host.ops.can("agent.start")
                            val quick = if (programs) stringResource(R.string.new_tab_quick, io.github.erikfrish.herdline.ui.session.quickTabProgram(row.host.nodeId)) else null
                            ActionRow(
                                stringResource(R.string.new_tab), Icons.Default.Add, 8.dp, "drawer:new-tab:${row.space.id}",
                                longLabel = quick,
                                onLong = if (programs) { { actions.prompt(row.host.nodeId, Prompt.NewTab(row.space.id, quick = true)) } } else null,
                            ) {
                                actions.prompt(row.host.nodeId, Prompt.NewTab(row.space.id))
                            }
                        }
                        is DrawerRow.NewWorkspace -> ActionRow(stringResource(R.string.new_workspace), Icons.Default.Add, 0.dp, "drawer:new-workspace") {
                            actions.prompt(row.host.nodeId, Prompt.NewWorkspace(null))
                        }
                        is DrawerRow.Cards -> CardsLine(row, here, showHost, pins, actions)
                        is DrawerRow.Rail -> RailLine(row, here, showHost, pins, actions, openSeq)
                        is DrawerRow.Scope -> Text(
                            pluralStringResource(if (row.revealed) R.plurals.drawer_search_revealed else R.plurals.drawer_search_hidden_reveal, row.hidden, row.hidden),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.large)
                                .clickable(role = Role.Button) { reveal = !row.revealed }.padding(12.dp).testTag("drawer:scope"),
                        )
                        is DrawerRow.NoMatch -> Column {
                            Muted(stringResource(R.string.view_none))
                            TextButton(onClick = {
                                app.settings.update {
                                    if (view.layout != DrawerLayout.All && row.host.nodeId in own) it.withHostView(row.host.nodeId, null)
                                    else it.withView(DrawerView())
                                }
                            }) { Text(stringResource(R.string.view_reset)) }
                        }
                        DrawerRow.NothingFound -> Muted(stringResource(R.string.drawer_nothing))
                        DrawerRow.NoHosts -> Column {
                            Muted(stringResource(R.string.drawer_no_hosts))
                            ActionRow(stringResource(R.string.import_ssh_config), Icons.Default.Add, 0.dp, "drawer:import", onClick = actions.importConfig)
                        }
                    }
                }
            }
            // One list item per row either way, so the row indices scrolled to stay the list's own.
            rows.forEach { row ->
                if (pins(row)) stickyHeader(key = row.key, contentType = row::class) { line(row) }
                else item(key = row.key, contentType = row::class) { line(row) }
            }
        }
        }
        if (changed > 0 && query.isBlank()) UpdateOrderPill(changed, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)) { held = fresh }
        }
        if (sheet) ViewSheet(view, hiddenTabs, { app.settings.update { s -> s.withView(it) } }, { sheet = false })
        hostSheet?.let { id ->
            val host = places.hosts.firstOrNull { it.nodeId == id } ?: idle.firstOrNull { it.nodeId == id }
            if (host == null) {
                // The host went away (removed) under its open sheet.
                SideEffect { hostSheet = null }
            } else {
                val hostView = own[id] ?: view
                ViewSheet(
                    hostView, host.hiddenTabs(hostView), { v -> app.settings.update { it.withHostView(id, v) } }, { hostSheet = null },
                    host = host.label, own = id in own, onReset = { app.settings.update { it.withHostView(id, null) } },
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp)) {
            FooterItem(Modifier.weight(1f), stringResource(R.string.drawer_hosts), Icons.Default.Home, "drawer:hosts", false, actions.hosts)
            FooterItem(Modifier.weight(1f), stringResource(R.string.add_node), Icons.Default.Add, "drawer:add-host", false, actions.addHost)
            FooterItem(Modifier.weight(1f), stringResource(R.string.settings), Icons.Default.Settings, "drawer:settings", updateDot, actions.settings)
        }
    }
}

@Composable
private fun PinDrawerButton(pinned: Boolean, onClick: () -> Unit) {
    val label = stringResource(if (pinned) R.string.drawer_unpin else R.string.drawer_pin)
    androidx.compose.material3.IconToggleButton(pinned, { onClick() }, Modifier.testTag("drawer:pin")) {
        Icon(PushPinIcon, label, tint = if (pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val PushPinIcon: androidx.compose.ui.graphics.vector.ImageVector by lazy {
    androidx.compose.ui.graphics.vector.ImageVector.Builder("PushPin", 24.dp, 24.dp, 24f, 24f)
        .addPath(
            androidx.compose.ui.graphics.vector.addPathNodes(
                "M16,9V4l1,0c0.55,0 1,-0.45 1,-1v0c0,-0.55 -0.45,-1 -1,-1H7C6.45,2 6,2.45 6,3v0c0,0.55 0.45,1 1,1l1,0v5c0,1.66 -1.34,3 -3,3h0v2h5.97v7l1,1l1,-1v-7H19v-2h0C17.34,12 16,10.66 16,9z",
            ),
            fill = androidx.compose.ui.graphics.SolidColor(androidx.compose.ui.graphics.Color.Black),
        ).build()
}

@Composable
private fun Muted(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(16.dp))
}

@Composable
private fun SectionLabel(label: String, count: Int, status: AgentStatus) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 12.dp, end = 8.dp, top = 4.dp).semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = status.color())
        Text(count.toString(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FooterItem(modifier: Modifier, label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tag: String, dot: Boolean, onClick: () -> Unit) {
    val spoken = if (dot) stringResource(R.string.settings_update_available) else label
    val press = remember { MutableInteractionSource() }
    Column(
        modifier.heightIn(min = 56.dp).pressScale(press, Press.Button).clip(MaterialTheme.shapes.large)
            .clickable(interactionSource = press, indication = ripple(), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = spoken }.testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BadgedBox(badge = { if (dot) Badge(containerColor = MaterialTheme.colorScheme.primary) }) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // Two lines, so "Manage hosts" fits a 272 dp sheet at 150% text.
        Text(
            label, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(horizontal = 2.dp).clearAndSetSemantics { },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ActionRow(
    label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, indent: Dp, tag: String,
    longLabel: String? = null, onLong: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val haptics = rememberHaptics()
    Row(
        Modifier.fillMaxWidth().padding(start = indent).heightIn(min = 48.dp).clip(MaterialTheme.shapes.large)
            .combinedClickable(
                role = Role.Button,
                hapticFeedbackEnabled = false,
                onLongClickLabel = longLabel,
                onLongClick = onLong?.let { long -> { haptics.hold(); long() } },
                onClick = onClick,
            ).padding(horizontal = 12.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

/** The place a drawer tap just picked, as (node, pane): its row takes the selected look before the drawer has closed. */
private val LocalPick = compositionLocalOf<MutableState<Pair<String, String>?>> { mutableStateOf(null) }

/**
 * One drawer line: [leading] glyph, [title] over an optional [detail], and a ⋮ menu. A long press opens the same
 * menu. [selected] is the pane on screen (the secondary container, as M3 marks the current destination); [place]
 * the (node, pane) a tap opens, which takes that look at once on the tap, the old row's fading as it comes.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Line(
    title: String,
    detail: String?,
    selected: Boolean,
    indent: Dp,
    tag: String,
    onClick: () -> Unit,
    leading: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
    state: String? = null,
    pinned: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    menu: (@Composable (close: () -> Unit) -> Unit)? = null,
    menuLabel: String = stringResource(R.string.more),
    /** Compact's tighter row. */
    dense: Boolean = false,
    minHeight: Dp = if (detail != null) (if (dense) 52.dp else 56.dp) else 48.dp,
    titleStyle: androidx.compose.ui.text.TextStyle = if (dense) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
    /** A tap opens what the row names (not a fold): it ticks when that is not what is open already. */
    picks: Boolean = true,
    place: Pair<String, String>? = null,
    /** Workspace/tab colour, shown beside the title or detail. */
    placeTint: androidx.compose.ui.graphics.Color? = null,
) {
    val haptics = rememberHaptics()
    var open by remember { mutableStateOf(false) }
    val pick = LocalPick.current
    val shown = pick.value?.let { it == place } ?: selected
    val indicator = MaterialTheme.colorScheme.primary
    val fill by animateColorAsState(
        if (shown) quietSelectedFill() else quietSelectedFill().copy(alpha = 0f),
        motionSpec(motionAllowed(), glide()),
        label = "lineSelected",
    )
    Row(
        modifier.fillMaxWidth().padding(start = indent).heightIn(min = minHeight).clip(MaterialTheme.shapes.large)
            .background(fill)
            .drawBehind {
                if (shown) {
                    val width = 3.dp.toPx()
                    val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) size.width - width else 0f
                    drawRoundRect(indicator, Offset(x, size.height / 4), Size(width, size.height / 2), CornerRadius(width / 2))
                }
            }
            .combinedClickable(
                hapticFeedbackEnabled = false,
                onClick = {
                    if (picks && !selected) haptics.tick()
                    if (picks && place != null) pick.value = place
                    onClick()
                },
                onLongClick = menu?.let { { haptics.hold(); open = true } },
                onLongClickLabel = if (menu != null) stringResource(R.string.more) else null,
            )
            .padding(start = 8.dp)
            .semantics { this.selected = shown; if (state != null) stateDescription = state }
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f).padding(vertical = if (dense) 3.dp else 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = titleStyle,
                    fontWeight = if (shown) FontWeight.SemiBold else FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (detail == null && placeTint != null) PlaceDot(placeTint)
            }
            if (detail != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (placeTint != null) PlaceDot(placeTint)
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (pinned) Icon(Icons.Default.Star, stringResource(R.string.pinned), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
        trailing?.invoke()
        if (menu != null) Box {
            IconButton(onClick = { open = true }, modifier = Modifier.testTag("$tag:menu")) {
                Icon(Icons.Default.MoreVert, menuLabel, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            GlassMenu(expanded = open, onDismissRequest = { open = false }, offset = DpOffset(0.dp, 0.dp)) { menu { open = false } }
        }
    }
}

@Composable
internal fun PlaceStatus.label(): String? = if (this == PlaceStatus.Error) stringResource(R.string.status_error) else statusLabel(toAgent())

@Composable
internal fun PlaceGlyph(status: PlaceStatus, offline: Boolean = false, size: Dp = 10.dp, slot: Dp = 24.dp, ringOn: Any? = null) {
    if (offline || status != PlaceStatus.Idle) {
        StatusGlyph(status.toAgent(), size, slot = slot, offline = offline, ringOn = ringOn, error = status == PlaceStatus.Error)
    }
}

/** A tab's glyph: its panes' worst state; a shell tab with nothing to report gets a neutral terminal mark, an idle agent omits the empty slot. */
@Composable
internal fun TabGlyph(status: PlaceStatus, agentTab: Boolean, offline: Boolean) {
    when {
        offline || status != PlaceStatus.Idle -> PlaceGlyph(status, offline)
        !agentTab -> Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            Icon(TerminalIcon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
        }
        else -> Unit
    }
}

/** What a needs-you row says under its title: the question, led by its host when several are attached; null without one. */
internal fun askedDetail(host: String?, question: String?): String? =
    question?.takeIf { it.isNotBlank() }?.let { listOfNotNull(host, it).joinToString(" · ") }

@Composable
private fun LeafRow(
    leaf: PlaceLeaf, here: Here?, showHost: Boolean, question: String?, query: String?,
    actions: DrawerActions, pins: Map<String, List<String>>, tagPrefix: String, ringOn: Any? = null,
) {
    val status = leaf.pane.status
    val key = leaf.pane.key
    val pinned = key in pins[leaf.nodeId].orEmpty()
    // The question stands in for the where-line, but never for the host: the same tab on two hosts must tell apart.
    val detail = askedDetail(leaf.host.takeIf { showHost }, question) ?: listOfNotNull(
        leaf.host.takeIf { showHost },
        leaf.where.takeIf { it.isNotBlank() },
        leaf.pane.program ?: stringResource(R.string.switcher_shell),
        status.label()?.takeIf { status != PlaceStatus.Idle },
    ).joinToString(" · ")
    Line(
        title = leaf.title,
        detail = detail,
        selected = here?.nodeId == leaf.nodeId && here.paneId == leaf.pane.id,
        indent = 8.dp,
        tag = "$tagPrefix:${leaf.pane.id}",
        onClick = { actions.openPane(leaf.nodeId, leaf.pane.id, key) },
        place = leaf.nodeId to leaf.pane.id,
        leading = null,
        trailing = { PlaceGlyph(status, leaf.offline, ringOn = ringOn) },
        pinned = pinned,
        menu = { close -> PinItem(pinned, close) { actions.pin(leaf.nodeId, key) } },
    )
}

@Composable
internal fun PinItem(pinned: Boolean, close: () -> Unit, onClick: () -> Unit) {
    GlassMenuItem(stringResource(if (pinned) R.string.unpin else R.string.pin), Icons.Default.Star, onClick = { close(); onClick() })
}

@Composable
private fun HostHeader(row: DrawerRow.Host, actions: DrawerActions, onView: () -> Unit, toggle: (String) -> Unit) {
    val host = row.host
    val node = host.node
    val accent = NodeColors.of(node.color)
    val expandedState = stringResource(if (row.collapsed) R.string.drawer_collapsed_state else R.string.drawer_expanded_state)
    val state = when {
        !row.attached -> stringResource(R.string.drawer_not_connected)
        host.offline -> stringResource(R.string.disconnected)
        host.loading -> stringResource(R.string.connecting)
        else -> null
    }
    var open by remember { mutableStateOf(false) }
    val shortcutContext = androidx.compose.ui.platform.LocalContext.current
    val canShortcut = remember { canPinShortcut(shortcutContext) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(top = 8.dp, bottom = 2.dp).clip(MaterialTheme.shapes.large)
            .background(accent.copy(alpha = 0.10f))
            .drawBehind {
                val w = 3.dp.toPx()
                val v = 8.dp.toPx()
                drawRoundRect(accent, Offset(0f, v), Size(w, (size.height - v * 2).coerceAtLeast(4f)), CornerRadius(w / 2f, w / 2f))
            }
            .clickable(onClickLabel = stringResource(if (row.collapsed) R.string.drawer_expand else R.string.drawer_collapse)) { toggle(host.nodeId) }
            .padding(start = 10.dp).semantics { heading(); stateDescription = expandedState }.testTag("drawer:host:${host.nodeId}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        NodeAvatar(node.title, node.color, size = 28.dp)
        // A host with its own view says it under its name, so the different list below it is never a surprise.
        val ownLabel = row.own?.label()
        Column(Modifier.weight(1f)) {
            Text(host.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = listOfNotNull(state, ownLabel).joinToString(" · ")
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (row.attached) PlaceGlyph(host.status, host.offline, 8.dp, 20.dp)
        DisclosureArrow(!row.collapsed, 20.dp, MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            IconButton(onClick = { open = true }, modifier = Modifier.testTag("drawer:host:${host.nodeId}:menu")) {
                Icon(Icons.Default.MoreVert, stringResource(R.string.host_actions, host.label), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            GlassMenu(expanded = open, onDismissRequest = { open = false }, offset = DpOffset(0.dp, 0.dp)) {
                if (!row.attached || host.offline) {
                    GlassMenuItem(stringResource(R.string.connect), Icons.Default.Refresh, onClick = { open = false; actions.connect(node) })
                }
                if (row.attached) {
                    GlassMenuItem(stringResource(R.string.disconnect), Icons.AutoMirrored.Filled.ExitToApp, onClick = { open = false; actions.disconnect(node) })
                }
                GlassMenuItem(stringResource(R.string.edit), Icons.Default.Edit, onClick = { open = false; actions.edit(node) })
                if (row.attached && !host.offline && host.ops.can("workspace.create")) {
                    GlassMenuItem(stringResource(R.string.new_workspace), Icons.Default.Add, onClick = { open = false; actions.prompt(node.id, Prompt.NewWorkspace(null)) })
                }
                GlassMenuItem(
                    stringResource(R.string.view_name) + (ownLabel?.let { " · $it" } ?: ""), Icons.AutoMirrored.Filled.List,
                    onClick = { open = false; onView() },
                )
                if (canShortcut) GlassMenuItem(stringResource(R.string.shortcut_add), Icons.Default.Add, onClick = { open = false; actions.shortcut(node, null) })
            }
        }
    }
}

@Composable
private fun HostNote(row: DrawerRow.Note, showHost: Boolean, actions: DrawerActions) {
    val host = row.host
    val text = when {
        !row.attached -> stringResource(R.string.connect)
        host.offline -> stringResource(R.string.reconnect)
        host.loading -> stringResource(R.string.connecting)
        else -> stringResource(R.string.drawer_no_workspaces)
    }
    val canConnect = !row.attached || host.offline
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (canConnect) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(start = if (showHost) 46.dp else 12.dp).heightIn(min = 48.dp).clip(MaterialTheme.shapes.large)
            .then(if (canConnect) Modifier.clickable(role = Role.Button) { actions.connect(host.node) } else Modifier)
            .padding(top = 14.dp).testTag("drawer:note:${host.nodeId}"),
    )
}

@Composable
private fun SpaceHeader(row: DrawerRow.Space, showHost: Boolean, actions: DrawerActions, toggle: () -> Unit) {
    val (host, space) = row.host to row.space
    var open by remember { mutableStateOf(false) }
    val shortcutContext = androidx.compose.ui.platform.LocalContext.current
    val canShortcut = remember { canPinShortcut(shortcutContext) }
    val expandedState = stringResource(if (row.collapsed) R.string.drawer_collapsed_state else R.string.drawer_expanded_state)
    Row(
        Modifier.fillMaxWidth().padding(start = if (showHost) 8.dp else 0.dp).heightIn(min = 48.dp).clip(MaterialTheme.shapes.large)
            .clickable(onClickLabel = stringResource(if (row.collapsed) R.string.drawer_expand else R.string.drawer_collapse), onClick = toggle)
            .padding(start = 12.dp).semantics { heading(); stateDescription = expandedState }.testTag("drawer:space:${space.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val tint = rememberPlaceColor(space.color)
        val pill = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
        WorkspaceBadge(label = space.label, icon = space.icon, tint = tint)
        Text(
            elidePlace(space.label), style = MaterialTheme.typography.labelLarge, color = tint ?: MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.StartEllipsis,
            modifier = Modifier.weight(1f).wrapContentWidth(Alignment.Start).clip(pill)
                .background(tint?.copy(alpha = 0.14f) ?: androidx.compose.ui.graphics.Color.Transparent)
                .border(1.dp, tint?.copy(alpha = 0.55f) ?: MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), pill)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
        if (row.collapsed) CollapsedCounts(space)
        DisclosureArrow(!row.collapsed, 18.dp, MaterialTheme.colorScheme.onSurfaceVariant)
        // Open, every tab below says its own status; folded, the header says it for them.
        if (row.collapsed || host.offline) PlaceGlyph(space.status, host.offline, 8.dp, 20.dp)
        if (host.ops.can("tab.create")) NewTabButton(host, space, actions)
        Box {
            IconButton(onClick = { open = true }, modifier = Modifier.size(48.dp).testTag("workspace:${space.id}:menu")) {
                Icon(Icons.Default.MoreVert, stringResource(R.string.workspace_actions, space.label), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            }
            GlassMenu(expanded = open, onDismissRequest = { open = false }, offset = DpOffset(0.dp, 0.dp)) {
                val ops = host.ops
                if (ops.can("workspace.rename")) GlassMenuItem(stringResource(R.string.rename_workspace), Icons.Default.Edit, onClick = { open = false; actions.prompt(host.nodeId, Prompt.RenameWorkspace(space.id, space.label)) })
                if (ops.can("workspace.color")) GlassMenuItem(stringResource(R.string.workspace_color), Icons.Default.Edit, onClick = { open = false; actions.prompt(host.nodeId, Prompt.ColorWorkspace(space.id, space.label, space.color)) })
                if (canShortcut) GlassMenuItem(stringResource(R.string.shortcut_add), Icons.Default.Add, onClick = { open = false; actions.shortcut(host.node, space) })
                if (ops.can("workspace.close")) GlassMenuItem(stringResource(R.string.close_workspace), Icons.Default.Close, onClick = { open = false; actions.prompt(host.nodeId, Prompt.CloseWorkspace(space.id, space.label)) }, destructive = true)
            }
        }
    }
}

/** A workspace header's +: New tab there; a long press makes it at once with the program last used on this host. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NewTabButton(host: PlaceHost, space: PlaceSpace, actions: DrawerActions) {
    val programs = host.ops.can("agent.start")
    val haptics = rememberHaptics()
    val quick = if (programs) stringResource(R.string.new_tab_quick, io.github.erikfrish.herdline.ui.session.quickTabProgram(host.nodeId)) else null
    Box(
        Modifier.size(48.dp).clip(androidx.compose.foundation.shape.CircleShape)
            .combinedClickable(
                role = Role.Button,
                hapticFeedbackEnabled = false,
                onLongClickLabel = quick,
                onLongClick = if (programs) { { haptics.hold(); actions.prompt(host.nodeId, Prompt.NewTab(space.id, quick = true)) } } else null,
                onClick = { actions.prompt(host.nodeId, Prompt.NewTab(space.id)) },
            )
            .testTag("drawer:new-tab:${space.id}"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Default.Add, stringResource(R.string.new_tab) + ", " + space.label, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun TabItem(row: DrawerRow.Tab, showHost: Boolean, pins: List<String>, actions: DrawerActions, toggle: () -> Unit) {
    val (host, tab) = row.host to row.tab
    val split = tab.panes.size > 1
    val status = tab.status
    val entry = tab.entry
    val pinned = tab.key in pins
    // An agent tab says who and in what state ("omp · Working"), idle ones too; a shell tab is one line.
    val agentTab = tab.programs.isNotEmpty()
    val baseDetail = tabDetail(tab)
    val prefix = rememberPrefix(row)
    // Quiet row: the workspace, agent and status read as one neutral second line; colour is only the small dot.
    val detail = listOfNotNull(host.label.takeIf { row.showHost }, prefix, baseDetail).joinToString(" · ").takeIf { it.isNotEmpty() }
    Line(
        title = tab.title,
        detail = detail,
        dense = row.dense,
        selected = row.current,
        indent = 8.dp,
        tag = "tab-row:${tab.id}",
        onClick = { if (split) toggle() else entry?.let { actions.openPane(host.nodeId, it.id, tab.key) } },
        picks = !split,
        place = if (split) null else entry?.let { host.nodeId to it.id },
        leading = null,
        pinned = pinned,
        menuLabel = stringResource(R.string.tab_actions, tab.title),
        trailing = {
            TabGlyph(status, agentTab, host.offline)
            if (split) {
                DisclosureArrow(row.open, 20.dp, MaterialTheme.colorScheme.onSurfaceVariant, stringResource(if (row.open) R.string.switcher_collapse else R.string.switcher_expand))
            }
        },
        menu = { close ->
            TabMenuItems(host, tab, pinned, actions, split && entry != null, close)
        },
        placeTint = rememberPlaceColor(tab.color ?: row.space.color),
        state = status.label()?.takeIf { status != PlaceStatus.Idle },
    )
}

/** A status or Inbox section header: colored label, count, and a chevron where the section folds. */
@Composable
private fun InboxHeader(row: DrawerRow.Section, toggle: () -> Unit) {
    val folds = row.kind == InboxKind.Working || row.kind == InboxKind.Idle || row.kind == InboxKind.Archived
    val label = stringResource(
        when (row.kind) {
            InboxKind.Attention -> R.string.drawer_needs_you
            InboxKind.Working -> R.string.inbox_working
            InboxKind.Recent -> R.string.inbox_recent
            InboxKind.Idle -> R.string.inbox_idle
            InboxKind.Archived -> R.string.inbox_archived
        },
    )
    val labelColor = when (row.kind) {
        InboxKind.Attention -> AgentStatus.Blocked.color()
        InboxKind.Working -> AgentStatus.Working.color()
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val state = stringResource(if (row.collapsed) R.string.drawer_collapsed_state else R.string.drawer_expanded_state)
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (folds) 48.dp else 44.dp).clip(MaterialTheme.shapes.large)
            .then(if (folds) Modifier.clickable(onClickLabel = stringResource(if (row.collapsed) R.string.drawer_expand else R.string.drawer_collapse), onClick = toggle) else Modifier)
            .padding(start = 12.dp, end = 8.dp)
            .semantics { heading(); if (folds) stateDescription = state }.testTag("drawer:inbox:${row.kind.name.lowercase()}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = labelColor)
        Text(row.count.toString(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
        if (folds) DisclosureArrow(!row.collapsed, 18.dp, MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** An archived session: its workspace badge, title and workspace; a tap or the Unarchive button restores it where the host can. */
@Composable
private fun ArchivedItem(row: DrawerRow.ArchivedTab, actions: DrawerActions) {
    val (host, item) = row.host to row.item
    val can = host.ops.can("tab.unarchive")
    val detail = listOfNotNull(host.label.takeIf { row.showHost }, item.workspaceLabel.takeIf { it.isNotBlank() }).joinToString(" · ").takeIf { it.isNotEmpty() }
    val restore = { actions.unarchive(host.nodeId, item.id) }
    Line(
        title = item.title,
        detail = detail,
        selected = false,
        indent = 8.dp,
        tag = "archived:${item.id}",
        onClick = { if (can) restore() },
        picks = false,
        leading = { WorkspaceBadge(label = item.workspaceLabel, icon = item.icon, tint = rememberPlaceColor(item.color)) },
        trailing = if (can) {
            {
                TextButton(onClick = restore, modifier = Modifier.heightIn(min = 48.dp).testTag("archived:${item.id}:unarchive")) {
                    Text(stringResource(R.string.inbox_unarchive))
                }
            }
        } else null,
    )
}

@Composable
private fun PaneItem(row: DrawerRow.Pane, showHost: Boolean, pins: List<String>, actions: DrawerActions) {
    val (host, pane) = row.host to row.pane
    val status = pane.status
    val pinned = pane.key in pins
    Line(
        title = pane.title,
        detail = listOfNotNull(pane.program ?: stringResource(R.string.switcher_shell), status.label()?.takeIf { status != PlaceStatus.Idle }).joinToString(" · "),
        selected = row.current,
        indent = 32.dp,
        tag = "pane:${pane.id}",
        onClick = { actions.openPane(host.nodeId, pane.id, pane.key) },
        place = host.nodeId to pane.id,
        leading = null,
        trailing = { PlaceGlyph(status, host.offline) },
        pinned = pinned,
        titleStyle = MaterialTheme.typography.bodyMedium,
        menu = { close -> PinItem(pinned, close) { actions.pin(host.nodeId, pane.key) } },
    )
}

/** A folded workspace says what is going on inside: waiting tabs first, then working ones. */
@Composable
private fun CollapsedCounts(space: PlaceSpace) {
    val waiting = space.tabs.count { it.status == PlaceStatus.NeedsYou }
    val working = space.tabs.count { it.status == PlaceStatus.Working }
    if (waiting == 0 && working == 0) return
    Row(Modifier.testTag("drawer:space:${space.id}:counts"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (waiting > 0) Text(stringResource(R.string.drawer_count_waiting, waiting), style = MaterialTheme.typography.labelSmall, color = AgentStatus.Blocked.color(), maxLines = 1)
        if (working > 0) Text(stringResource(R.string.drawer_count_working, working), style = MaterialTheme.typography.labelSmall, color = AgentStatus.Working.color(), maxLines = 1)
    }
}

/** The neutral, low-contrast surface of the selected row, card or chip (no accent tint). */
@Composable
internal fun quietSelectedFill(): androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
