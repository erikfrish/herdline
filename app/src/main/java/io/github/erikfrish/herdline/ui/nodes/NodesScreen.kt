/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline.ui.nodes

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.height
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import io.github.erikfrish.herdline.ui.components.InfoSheet
import io.github.erikfrish.herdline.core.shortPlace
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import io.github.erikfrish.herdline.ui.components.rememberHaptics
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.data.IconVariants
import io.github.erikfrish.herdline.data.Backend
import io.github.erikfrish.herdline.data.AuthMethod
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.data.inNodeOrder
import io.github.erikfrish.herdline.data.Keychain
import io.github.erikfrish.herdline.ui.components.ConfirmDialog
import io.github.erikfrish.herdline.ui.components.HelpSheet
import io.github.erikfrish.herdline.ui.components.ConnectionGlyph
import io.github.erikfrish.herdline.ui.components.StatusGlyph
import io.github.erikfrish.herdline.ui.components.CopyIcon
import io.github.erikfrish.herdline.ui.components.NodeAvatar
import io.github.erikfrish.herdline.ui.components.StatusLabel
import io.github.erikfrish.herdline.ui.components.Group
import io.github.erikfrish.herdline.ui.components.ItemRow
import io.github.erikfrish.herdline.ui.components.SectionHeader
import io.github.erikfrish.herdline.ui.components.UpdateBanner
import io.github.erikfrish.herdline.ui.components.pressScale
import io.github.erikfrish.herdline.ui.glass.CapsuleAction
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.components.motionSpec
import io.github.erikfrish.herdline.ui.components.glide
import io.github.erikfrish.herdline.ui.glass.GlassButton
import io.github.erikfrish.herdline.ui.glass.GlassField
import io.github.erikfrish.herdline.ui.glass.GlassDivider
import io.github.erikfrish.herdline.ui.glass.GlassMenu
import io.github.erikfrish.herdline.ui.glass.GlassScreen
import io.github.erikfrish.herdline.ui.glass.GroupShape
import io.github.erikfrish.herdline.ui.theme.NodeColors
import io.github.erikfrish.herdline.ui.theme.color
import io.github.erikfrish.herdline.ui.session.coreReasonRes
import io.github.erikfrish.herdline.core.paneTitle
import io.github.erikfrish.herdline.ui.session.sessionEntry
import io.github.erikfrish.herdline.ui.session.spokenTab
import io.github.erikfrish.herdline.data.SessionKey
import io.github.erikfrish.herdline.data.SessionPlace
import io.github.erikfrish.herdline.core.paneWhere

/**
 * A host this list just opened, and the list as it stood at the tap: it stays on screen over the session
 * coming up (MainActivity), so nothing in it moves meanwhile. [attached] the hosts attached then, [state]
 * this host's link then (null: none).
 */
class Opening(val nodeId: String, val attached: Set<String>, val state: Connection.State?)

/** Where the nodes screen can send the user. */
interface NodesNavigation {
    fun open(node: Node)
    fun edit(node: Node?)
    fun importConfig()
    fun openFocused(node: Node, pane: String)

    /** The user disconnected [node]: it stays down until they connect it again (no launch reconnects it). */
    fun disconnect(node: Node)

    /** Opens Settings (the only way to it while no host is saved and there is no drawer). */
    fun settings() {}

    /** Opens Settings, which shows About › App updates for the banner's Review update. */
    fun reviewUpdate() = settings()
}

/**
 * Saved nodes, grouped, in the order the user arranged them (drag a card, or Move up / down). Tapping one attaches to its Herdr session.
 * While [opening], the list keeps its rows as they stood at the tap: no Return card or pill arrives above the tapped row.
 */
@Composable
fun NodesScreen(app: HerdlineApp, navigation: NodesNavigation, onBack: (() -> Unit)? = null, opening: Opening? = null) {
    val nodes by app.nodes.nodes.collectAsState()
    val connections by app.connections.collectAsState()
    val identities by app.keychain.identities.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Node?>(null) }
    var help by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val motion by rememberUpdatedState(motionAllowed())
    val drag = remember(list) {
        HostDrag(
            list, scope, edgeSpeed = with(density) { 12.dp.toPx() }, motion = { motion },
            onSwap = { haptics.tick() },
            onDrop = app.nodes::reorder,
        )
    }
    // Measured, not assumed: a larger font scale makes Add node taller than 56 dp.
    var fabHeight by remember { mutableStateOf(56.dp) }
    // The saved order, never re-sorted: a host keeps its place whether connected or not, used or not.
    val shown = nodes.filter { node ->
        query.isBlank() || listOf(node.title, node.address, node.user, node.group).any { it.contains(query.trim(), ignoreCase = true) }
    }
    val groups = shown.groupBy { it.group.trim() }.toSortedMap(compareBy<String> { it.isEmpty() }.thenBy { it.lowercase() })
    val attached = connections.values.filter { it.isOpen }.inNodeOrder(nodes) { it.node.id }
    // Rows above the tapped one only from hosts attached before it: the list must not move under the finger.
    val listed = if (opening == null) attached else attached.filter { it.node.id in opening.attached }

    GlassScreen(
        title = stringResource(R.string.app_name),
        subtitle = if (nodes.isEmpty()) null else pluralStringResource(R.plurals.node_count, nodes.size, nodes.size),
        large = true,
        onBack = onBack,
        titleAccessory = if (attached.isNotEmpty()) {
            // Connected is green, as the avatar's dot: amber is Needs input everywhere else.
            { StatusLabel(stringResource(R.string.attached_count, attached.size), AgentStatus.Done.color()) }
        } else {
            null
        },
        actions = {
            // Bare icons on the bar; each also has a row in the More group.
            if (onBack == null) {
                CapsuleAction(Icons.Default.Settings, stringResource(R.string.settings), onClick = navigation::settings, modifier = Modifier.testTag("action:settings"))
            }
            if (nodes.isNotEmpty()) {
                CapsuleAction(Icons.Default.Search, stringResource(R.string.search), onClick = {
                    searching = !searching
                    if (!searching) query = ""
                }, modifier = Modifier.testTag("action:search"))
            }
            Box {
                CapsuleAction(Icons.Default.MoreVert, stringResource(R.string.more), onClick = { menu = true }, modifier = Modifier.testTag("action:more"))
                GlassMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    MenuItem(R.string.import_ssh_config, Icons.Default.Add) { menu = false; navigation.importConfig() }
                    MenuItem(R.string.help, painterResource(R.drawable.ic_help)) { menu = false; help = true }
                }
            }
        },
        // The empty state offers its own buttons.
        floatingActionButton = {
            if (nodes.isNotEmpty()) {
                val addNode = stringResource(R.string.add_node)
                val addPress = remember { MutableInteractionSource() }
                // Named on the button itself: TalkBack and uiautomator read its label as text-less (NAF).
                ExtendedFloatingActionButton(
                    text = { Text(addNode, Modifier.clearAndSetSemantics {}) },
                    icon = { Icon(Icons.Default.Add, null) },
                    onClick = { navigation.edit(null) },
                    interactionSource = addPress,
                    modifier = Modifier
                        .pressScale(addPress, 0.92f)
                        .testTag("add_node")
                        .semantics { contentDescription = addNode }
                        .onSizeChanged { fabHeight = with(density) { it.height.toDp() } },
                )
            }
        },
    ) { padding ->
        if (nodes.isEmpty()) {
            EmptyNodes(Modifier.padding(padding), navigation)
            return@GlassScreen
        }
        // The last row clears Add node at scroll end: Scaffold sets the FAB
        // 16 dp above the nav bar inset (in padding's bottom), then its own
        // height, then 16 dp of air.
        val direction = LocalLayoutDirection.current
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(
                start = padding.calculateStartPadding(direction),
                top = padding.calculateTopPadding(),
                end = padding.calculateEndPadding(direction),
                bottom = padding.calculateBottomPadding() + 16.dp + fabHeight + 16.dp,
            ),
            modifier = Modifier.fillMaxSize().testTag("nodes"),
        ) {
            item(key = "update") { UpdateBanner(app.updates, onReview = navigation::reviewUpdate) }
            item(key = "search") {
                AnimatedVisibility(searching, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    GlassField(
                        query, { query = it },
                        placeholder = { Text(stringResource(R.string.search_nodes)) },
                        leadingIcon = { Icon(Icons.Default.Search, null) },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, stringResource(R.string.clear)) }
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).focusRequester(focus).testTag("search_field"),
                    )
                }
            }
            if (shown.isEmpty()) {
                item(key = "nothing") {
                    Text(
                        stringResource(R.string.no_matches),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                    )
                }
            }
            // A quick way back into the session the user just left; the
            // connection stays attached behind it.
            listed.forEach { connection ->
                item(key = "return:${connection.node.id}") {
                    val places by app.targets.places.collectAsState()
                    ReturnCard(connection, places[SessionKey(connection.node.id, connection.node.session)], onOpen = { navigation.open(connection.node) })
                }
            }
            // Attention across every attached host, in front of the host list.
            val blocked = listed.flatMap { connection ->
                (connection.view.value ?: return@flatMap emptyList()).agents
                    .filter { it.status == AgentStatus.Blocked }
                    .map { connection to it }
            }
            if (blocked.isNotEmpty()) {
                item(key = "needs:header") { SectionHeader(stringResource(R.string.needs_you_across_hosts)) }
                items(blocked, key = { "${it.first.node.id}:${it.second.pane}" }) { (connection, agent) ->
                    val view = connection.view.value
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(GroupShape)
                            .clickable {
                                navigation.openFocused(connection.node, agent.pane)
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Text(
                            view?.paneTitle(agent.pane) ?: agent.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            listOf(connection.node.title, shortPlace(view?.paneWhere(agent.pane).orEmpty()))
                                .filter { it.isNotEmpty() }
                                .joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            groups.forEach { (group, found) ->
                item(key = "g:$group") {
                    SectionHeader(group.ifEmpty { if (groups.size > 1) stringResource(R.string.ungrouped) else stringResource(R.string.nodes) })
                }
                // While a card of this group is dragged, the group shows as arranged so far.
                val members = if (found.any { it.id == drag.key }) drag.arranged.mapNotNull { id -> found.firstOrNull { it.id == id } } else found
                val order = members.map { it.id }
                items(members, key = { it.id }) { node ->
                    val lifted = node.id == drag.key || node.id == drag.settling
                    NodeCard(
                        node = node,
                        jump = app.nodes.get(node.jumpId),
                        hasCertificate = node.auth == AuthMethod.Key && identities.firstOrNull { it.id == (node.identityId ?: Keychain.DEVICE) }?.certificate != null,
                        connection = connections[node.id],
                        opening = opening?.takeIf { it.nodeId == node.id },
                        onOpen = { navigation.open(node) },
                        onEdit = { navigation.edit(node) },
                        onDuplicate = { app.nodes.upsert(node.copy(id = java.util.UUID.randomUUID().toString(), name = node.title + " (2)", lastUsed = 0)) },
                        onDisconnect = { navigation.disconnect(node) },
                        onDelete = { deleting = node },
                        drag = drag,
                        group = order,
                        lifted = lifted,
                        onMove = { by -> app.nodes.reorder(moved(order, node.id, by)) },
                        // The held card follows the finger, not the list's placement animation.
                        modifier = (if (lifted) Modifier.zIndex(1f).animateItem(placementSpec = null) else Modifier.animateItem())
                            .graphicsLayer { translationY = drag.offsetOf(node.id) },
                    )
                }
            }
            // Every header action again, low on the page within thumb reach (M8).
            item(key = "more:header") { SectionHeader(stringResource(R.string.section_more)) }
            item(key = "more") {
                Group {
                    ItemRow(
                        stringResource(R.string.import_ssh_config),
                        onClick = navigation::importConfig,
                        leading = { Icon(Icons.Default.Add, null) },
                        modifier = Modifier.testTag("footer:import"),
                    )
                    GlassDivider()
                    ItemRow(
                        stringResource(R.string.help),
                        onClick = { help = true },
                        leading = { Icon(painterResource(R.drawable.ic_help), null) },
                        modifier = Modifier.testTag("footer:help"),
                    )
                }
            }
        }
    }

    if (help) HelpSheet(onDismiss = { help = false })

    deleting?.let { node ->
        ConfirmDialog(
            title = stringResource(R.string.delete_node_title, node.title),
            text = stringResource(R.string.delete_node_text),
            confirm = stringResource(R.string.delete),
            onConfirm = {
                app.disconnect(node.id)
                app.nodes.delete(node)
                app.keychain.forgetPassword(node.id)
                app.targets.forget(node.id)
                app.pages.forgetNode(node.id)
                app.settings.forgetHost(node.id)
                deleting = null
            },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun MenuItem(label: Int, icon: ImageVector, destructive: Boolean = false, onClick: () -> Unit) =
    MenuItem(label, rememberVectorPainter(icon), destructive, onClick)

@Composable
private fun MenuItem(label: Int, icon: Painter, destructive: Boolean = false, onClick: () -> Unit) {
    val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    DropdownMenuItem(
        text = { Text(stringResource(label), color = color) },
        leadingIcon = { Icon(icon, null, tint = color.copy(alpha = 0.8f), modifier = Modifier.size(20.dp)) },
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 18.dp),
    )
}

@Composable
private fun EmptyNodes(modifier: Modifier, navigation: NodesNavigation) {
    val context = LocalContext.current
    val settings by (context.applicationContext as HerdlineApp).settings.settings.collectAsState()
    val logo = remember(context, settings.iconVariant) { IconVariants.icon(context, settings.iconVariant).asImageBitmap() }
    Box(modifier.fillMaxSize().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .shadow(1.dp, GroupShape)
                .background(MaterialTheme.colorScheme.surfaceContainerLow, GroupShape)
                .padding(horizontal = 28.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Image(logo, null, Modifier.size(76.dp))
            Text(stringResource(R.string.no_nodes_title), style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(R.string.no_nodes_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.size(4.dp))
            GlassButton(
                stringResource(R.string.add_node),
                onClick = { navigation.edit(null) },
                primary = true,
                icon = Icons.Default.Add,
                modifier = Modifier.fillMaxWidth().testTag("add_node"),
            )
            GlassButton(stringResource(R.string.import_ssh_config), onClick = navigation::importConfig, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** How loudly a host card's pill speaks: a fault, a first-time step, a loss, or a plain fact. */
internal enum class HostTone { Error, Step, Warning, Neutral }

/** Why a host card is not connected, named only from the type of [Connection.State]; [text] is the pill. */
internal enum class HostReason(val text: Int, val tone: HostTone) {
    Rejected(R.string.sign_in_rejected, HostTone.Error),
    /** The host wants a verification code too: no password retry fixes it, only the host's sign-in policy. */
    SecondFactor(R.string.second_factor_title, HostTone.Error),
    KeyChanged(R.string.host_key_changed, HostTone.Error),
    KeyUnknown(R.string.host_state_key_unknown, HostTone.Step),
    NoHerdr(R.string.host_state_no_herdr, HostTone.Step),
    /** No herdr-core answered: the user installs it on the host, the app offers no install. */
    NoCore(R.string.host_state_no_core, HostTone.Step),
    /** No `tern` command on the host: the user installs it there. */
    NoTern(R.string.host_state_no_tern, HostTone.Step),
    SetupFailed(R.string.host_state_setup_failed, HostTone.Error),
    CannotConnect(R.string.host_state_cannot_connect, HostTone.Error),
    UpdateHerdr(R.string.incompatible_daemon_title, HostTone.Step),
    /** herdr-core is too old or too new: the user updates it on the host; nothing here does. */
    UpdateCore(R.string.hc_incompatible_title, HostTone.Step),
    UpdateApp(R.string.incompatible_app_title, HostTone.Step),
    Lost(R.string.host_state_lost, HostTone.Warning),
    /** The user disconnected: said plainly, not as a fault, and with no badge. */
    Closed(R.string.disconnected, HostTone.Neutral),
}

/** The reason [state] names, or null while it is up or on its way there; [backend] is the node's (null: unknown). */
internal fun hostReason(state: Connection.State, backend: Backend? = Backend.Herdr): HostReason? = when (state) {
    is Connection.State.Connected, Connection.State.Connecting, Connection.State.SettingUp -> null
    is Connection.State.Disconnected -> if (state.byUser) HostReason.Closed else HostReason.Lost
    is Connection.State.UntrustedHostKey -> if (state.changed) HostReason.KeyChanged else HostReason.KeyUnknown
    is Connection.State.AuthRejected -> HostReason.Rejected
    is Connection.State.SecondFactor -> HostReason.SecondFactor
    is Connection.State.Failed -> HostReason.CannotConnect
    Connection.State.HerdrMissing -> HostReason.NoHerdr
    Connection.State.CoreMissing -> HostReason.NoCore
    Connection.State.TernMissing -> HostReason.NoTern
    is Connection.State.SetupFailed -> HostReason.SetupFailed
    is Connection.State.Incompatible -> when {
        !state.daemonOutdated -> HostReason.UpdateApp
        backend == Backend.HerdrCore -> HostReason.UpdateCore
        else -> HostReason.UpdateHerdr
    }
}

/**
 * The native or server text [state] carries, spoken after the pill and never
 * drawn: it is unbounded and untranslated. None for a disconnect the user chose,
 * nor the unnamed placeholder, which would only repeat the pill.
 */
internal fun hostDetail(state: Connection.State): String? = when (state) {
    is Connection.State.Disconnected -> state.reason.takeUnless { state.byUser }
    is Connection.State.Failed -> state.reason
    else -> null
}?.trim()?.takeIf { it.isNotEmpty() && it != Connection.State.Disconnected.UNNAMED }

/**
 * Whether the avatar carries the link badge. Not for a disconnect the user chose,
 * nor for a step the user takes next: its failed cross would say fault where the
 * pill says do this.
 */
internal fun hasBadge(reason: HostReason?): Boolean = reason?.tone != HostTone.Neutral && reason?.tone != HostTone.Step

/** What a host card's menu offers besides Edit, Duplicate and Delete. */
internal enum class NodeAction { Connect, Open, Disconnect }

/**
 * Connect and Disconnect never show together: a detached host, or one whose
 * link failed or ended, offers Connect; an attached one Open and Disconnect;
 * one still connecting or setting up only Disconnect, which stops it.
 */
internal fun nodeMenuActions(state: Connection.State?): List<NodeAction> = when (state) {
    is Connection.State.Connected -> listOf(NodeAction.Open, NodeAction.Disconnect)
    Connection.State.Connecting, Connection.State.SettingUp -> listOf(NodeAction.Disconnect)
    else -> listOf(NodeAction.Connect)
}

/** What a host's pill says while its server is being set up: a Tern host starts Tern's daemon, the others set up Herdr. */
internal fun setupPill(backend: Backend?): Int = if (backend == Backend.Tern) R.string.tern_start_running_title else R.string.herdr_setup_pill

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun NodeCard(
    node: Node,
    jump: Node?,
    hasCertificate: Boolean,
    connection: Connection?,
    /** The list opened this host and stays up while its session comes up: the card keeps its height (Opening). */
    opening: Opening?,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDisconnect: () -> Unit,
    onDelete: () -> Unit,
    /** The card's group as listed, for dragging it and moving it up or down. */
    drag: HostDrag,
    group: List<String>,
    /** Held by the finger, or gliding into place after it. */
    lifted: Boolean,
    onMove: (by: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    val state = connection?.state?.collectAsState()?.value
    val reason = state?.let { hostReason(it, node.backend) }
    // The pill names the reason and is read with the card; this adds what the pill leaves out:
    // "Connected" (its pills are counts), or the state's own words after a failure.
    val spoken = when (state) {
        is Connection.State.Connected -> stringResource(R.string.connection_connected)
        null -> null
        // A frozen native code (invalid_session, …) is said in the user's language, free text as it came.
        else -> hostDetail(state)?.let { detail -> coreReasonRes(detail)?.let { stringResource(it) } ?: detail }
    }
    val view = connection?.view?.collectAsState()?.value
    val interaction = remember { MutableInteractionSource() }
    val haptics = rememberHaptics()
    val at = group.indexOf(node.id)
    val canUp = at > 0
    val canDown = at in 0 until group.lastIndex
    val moreLabel = stringResource(R.string.more)
    val upLabel = stringResource(R.string.host_move_up)
    val downLabel = stringResource(R.string.host_move_down)
    val lift by animateDpAsState(if (lifted) 8.dp else 0.dp, motionSpec(motionAllowed(), glide()), label = "lift")
    val pickUp = { haptics.hold() }
    Box(modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                // Held through a long press until the menu opens or the card is picked up, then released.
                .pressScale(interaction, if (menu || lifted) 1f else 0.97f)
                .shadow(lift, GroupShape)
                .clip(GroupShape)
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .clickable(interactionSource = interaction, indication = LocalIndication.current, onClick = onOpen)
                // A long press picks the card up to drag it; let go without moving and it opens the menu instead.
                .reorderable(drag, node.id, group, handle = false, onPicked = pickUp, onStill = { menu = true })
                .padding(start = 16.dp, top = 16.dp, bottom = 16.dp, end = 6.dp)
                .semantics {
                    onLongClick(moreLabel) { menu = true; true }
                    customActions = listOfNotNull(
                        if (canUp) CustomAccessibilityAction(upLabel) { onMove(-1); true } else null,
                        if (canDown) CustomAccessibilityAction(downLabel) { onMove(1); true } else null,
                    )
                    if (spoken != null) stateDescription = spoken
                }
                .testTag("node:${node.title}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                NodeAvatar(node.title, node.color, size = 50.dp)
                if (state != null && hasBadge(reason)) {
                    // The link's shape, not a colour-only dot: disc up, arc trying, ring lost, cross failed.
                    // Silent: the card's pill and state say it.
                    Box(
                        Modifier
                            .align(Alignment.BottomEnd)
                            .offset(3.dp, 3.dp)
                            .size(15.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.background)
                            .clearAndSetSemantics {},
                        contentAlignment = Alignment.Center,
                    ) {
                        ConnectionGlyph(state)
                    }
                }
            }
            Spacer(Modifier.size(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(node.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    buildString {
                        append(node.destination)
                        if (node.session != "default") append(" · ").append(node.session)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // Opening, the pills stay as they were at the tap; the avatar's arc and the bar below say it is trying.
                val pillState = if (opening != null) opening.state else state
                val pills = jump != null || hasCertificate || pillState != null
                if (pills) {
                    FlowRow(
                        Modifier.padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        when (pillState) {
                            is Connection.State.Connected -> {
                                val workspaces = view?.workspaces?.size ?: 0
                                val agents = view?.agents?.size ?: 0
                                StatusLabel(pluralStringResource(R.plurals.host_workspace_count, workspaces, workspaces), AgentStatus.Done.color(), dot = false)
                                StatusLabel(pluralStringResource(R.plurals.host_agent_count, agents, agents), MaterialTheme.colorScheme.tertiary, dot = false)
                                // How many are at work right now, as the Tabs strip counts them.
                                val working = view?.agents?.count { it.status == AgentStatus.Working } ?: 0
                                if (working > 0) StatusLabel(stringResource(R.string.working_chip, working), AgentStatus.Working.color())
                            }
                            is Connection.State.Connecting -> StatusLabel(stringResource(R.string.connecting), MaterialTheme.colorScheme.secondary)
                            is Connection.State.SettingUp -> StatusLabel(stringResource(setupPill(node.backend)), MaterialTheme.colorScheme.secondary)
                            null -> {}
                            else -> reason?.let {
                                val tone = when (it.tone) {
                                    HostTone.Error -> MaterialTheme.colorScheme.error
                                    HostTone.Step -> MaterialTheme.colorScheme.secondary
                                    HostTone.Warning -> AgentStatus.Blocked.color()
                                    HostTone.Neutral -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                // The text always names it; a plain fact gets no coloured dot.
                                StatusLabel(stringResource(it.text), tone, dot = it.tone != HostTone.Neutral)
                            }
                        }
                        // A-22: panes of one program in one state share a chip with a count; the first two
                        // chips show, as before. One pane is today's chip, word for word.
                        val blocked = view?.agents?.filter { it.status == AgentStatus.Blocked }.orEmpty()
                        chipGroups(blocked.map { it.displayName to it.status }).take(2).forEach { (key, count) ->
                            if (count == 1) {
                                StatusLabel(stringResource(R.string.needs_input_named, key.first), AgentStatus.Blocked.color())
                            } else {
                                val spoken = pluralStringResource(R.plurals.needs_input_named_spoken, count, key.first, count)
                                StatusLabel(
                                    stringResource(R.string.needs_input_named_count, key.first, count),
                                    AgentStatus.Blocked.color(),
                                    Modifier.clearAndSetSemantics { contentDescription = spoken },
                                )
                            }
                        }
                        jump?.let { StatusLabel(stringResource(R.string.via_jump, it.title), NodeColors.of(it.color), dot = false) }
                        if (hasCertificate) StatusLabel(stringResource(R.string.certificate), MaterialTheme.colorScheme.secondary, dot = false)
                    }
                }
            }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.testTag("node_more:${node.title}")) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.more), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                GlassMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    val actions = nodeMenuActions(state)
                    if (NodeAction.Connect in actions) {
                        MenuItem(R.string.connect, Icons.Default.PlayArrow) { menu = false; onOpen() }
                    }
                    if (NodeAction.Open in actions) {
                        MenuItem(R.string.node_open, Icons.Default.PlayArrow) { menu = false; onOpen() }
                    }
                    MenuItem(R.string.edit, Icons.Default.Edit) { menu = false; onEdit() }
                    MenuItem(R.string.duplicate, CopyIcon) { menu = false; onDuplicate() }
                    if (NodeAction.Disconnect in actions) {
                        MenuItem(R.string.disconnect, Icons.Default.Close) { menu = false; onDisconnect() }
                    }
                    if (canUp) MenuItem(R.string.host_move_up, Icons.Default.KeyboardArrowUp) { menu = false; onMove(-1) }
                    if (canDown) MenuItem(R.string.host_move_down, Icons.Default.KeyboardArrowDown) { menu = false; onMove(1) }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                    MenuItem(R.string.delete, Icons.Default.Delete, destructive = true) { menu = false; onDelete() }
                }
            }
            if (group.size > 1) {
                // Drags at once, with no long press. Silent: the card's Move up / Move down actions say the same.
                Box(
                    Modifier
                        .size(48.dp)
                        .reorderable(drag, node.id, group, handle = true, onPicked = pickUp)
                        .clearAndSetSemantics {}
                        .testTag("node_handle:${node.title}"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(DragHandleIcon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (opening != null) {
            // Over the card's bottom edge, not under it: nothing below moves.
            Box(Modifier.matchParentSize().clip(GroupShape)) {
                LinearProgressIndicator(
                    Modifier.fillMaxWidth().height(2.dp).align(Alignment.BottomCenter),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = Color.Transparent,
                )
            }
        }
    }
}

/**
 * The way back into the session of a host that is still attached, named by
 * the pane the user last looked at. Tapping it re-attaches without a second
 * tap on the host card.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReturnCard(connection: Connection, saved: SessionPlace?, onOpen: () -> Unit) {
    val view = connection.view.collectAsState().value
    val state = connection.state.collectAsState().value
    val host = connection.node.title
    var details by remember { mutableStateOf(false) }
    val tabId = view?.let { shown -> sessionEntry(shown, saved)?.tab ?: shown.focusedTab }
    val place = tabId?.let { view.spokenTab(it, host) }
    val title = place?.title ?: host
    // The tab's state beside its name, as the Tabs list shows it, so "done" reads before the tap.
    val status = tabId?.let { id -> view.tabs.firstOrNull { it.id == id }?.status }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(GroupShape)
            // The same card surface as the node groups below, so it reads as a card, not loose text.
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .combinedClickable(onClick = onOpen, onLongClick = { details = true })
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.return_to_session),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                status?.let { StatusGlyph(it, 10.dp) }
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                shortPlace(listOfNotNull(place?.workspace, host).distinct().joinToString(" · ")),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                // Cut in the middle, so a long workspace never hides the host that ends the line.
                overflow = TextOverflow.MiddleEllipsis,
            )
        }
        when (state) {
            // The title already counts attached hosts; this card only needs to say it opens the session.
            is Connection.State.Connected -> Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            is Connection.State.Connecting -> StatusLabel(stringResource(R.string.connecting), MaterialTheme.colorScheme.secondary)
            is Connection.State.SettingUp -> StatusLabel(stringResource(setupPill(connection.node.backend)), MaterialTheme.colorScheme.secondary)
            else -> {}
        }
    }
    if (details) {
        InfoSheet(title, onDismiss = { details = false }) {
            Text(listOfNotNull(place?.workspace, host).distinct().joinToString("\n"), style = MaterialTheme.typography.bodyLarge)
        }
    }
}
