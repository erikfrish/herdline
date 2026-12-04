package io.github.erikfrish.herdline.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.ui.components.NodeAvatar
import io.github.erikfrish.herdline.ui.components.StatusGlyph
import io.github.erikfrish.herdline.ui.components.statusSpoken
import io.github.erikfrish.herdline.ui.glass.GlassMenu
import io.github.erikfrish.herdline.ui.glass.GlassMenuItem
import io.github.erikfrish.herdline.ui.inbox.InboxItem
import io.github.erikfrish.herdline.ui.inbox.InboxRow
import io.github.erikfrish.herdline.ui.inbox.ScopeKey
import io.github.erikfrish.herdline.ui.session.Entry
import io.github.erikfrish.herdline.ui.session.Prompt
import io.github.erikfrish.herdline.ui.session.SearchField
import io.github.erikfrish.herdline.ui.session.elidePlace
import io.github.erikfrish.herdline.ui.session.statusLabel

/** What every home list needs to draw itself and to act; the lists hold no other state of their own. */
class HomeCtx(
    val model: HomeModel,
    /** The side panel's density: the Switcher sidebar's row style, no card margin, no per-row ⋮ until selected. */
    val dense: Boolean,
    val accent: Color,
    /** The pane on screen: host and pane id; null outside a session. */
    val here: Pair<String, String>?,
    val pins: Map<String, List<String>>,
    val questions: Map<String, String>,
    val expanded: MutableMap<String, Boolean>,
    /** Opens [paneId] on [nodeId]; [key] is the place it was chosen as (a tab or a pane), for recents. */
    val go: (nodeId: String, paneId: String, key: String?) -> Unit,
    val prompt: (nodeId: String, Prompt) -> Unit,
    val pin: (nodeId: String, key: String) -> Unit,
) {
    fun isHere(nodeId: String, paneId: String) = here?.let { it.first == nodeId && it.second == paneId } == true

    fun pinned(nodeId: String, key: String) = key in pins[nodeId].orEmpty()

    /** A split tab starts open when it holds the pane on screen or one that needs the user. */
    fun open(host: HomeHost, tab: HomeTab): Boolean =
        expanded[host.nodeId + ":" + tab.id] ?: tab.panes.any { isHere(host.nodeId, it.id) || it.status == HomeStatus.NeedsYou }

    fun toggle(host: HomeHost, tab: HomeTab) {
        expanded[host.nodeId + ":" + tab.id] = !open(host, tab)
    }
}

// --- Jump -----------------------------------------------------------------------------------------------------

/** The Jump field's state: what is typed, and whether it has focus; either one shows Jump's results over the list. */
class JumpState(val query: MutableState<String>, val focused: MutableState<Boolean>) {
    val active: Boolean get() = focused.value || query.value.isNotBlank()

    fun clear() {
        query.value = ""
    }
}

@Composable
fun rememberJump(): JumpState = JumpState(rememberSaveable { mutableStateOf("") }, remember { mutableStateOf(false) })

fun LazyListScope.jumpField(jump: JumpState) {
    item(key = "jump:field") {
        Box(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            SearchField(
                jump.query.value,
                { jump.query.value = it },
                stringResource(R.string.home_jump),
                minHeight = 44.dp,
                tag = "home:jump",
                onFocus = { jump.focused.value = it },
            )
        }
    }
}

/** Matches across every host, agents and shells; with nothing typed, what needs the user and the places visited last. */
fun LazyListScope.jumpBody(c: HomeCtx, jump: JumpState, recent: Map<String, List<String>>) {
    val query = jump.query.value
    if (query.isBlank()) {
        val idle = c.model.jumpIdle(recent)
        if (idle.needsYou.isEmpty() && idle.recent.isEmpty()) {
            item(key = "jump:none") { Muted(stringResource(R.string.switcher_nothing)) }
            return
        }
        if (idle.needsYou.isNotEmpty()) {
            item(key = "jump:needs") { Label(stringResource(R.string.home_needs_you), HomeStatus.NeedsYou, idle.needsYou.size) }
            items(idle.needsYou, key = { "jn:" + it.key }) { LeafRow(c, it, "") }
        }
        if (idle.recent.isNotEmpty()) {
            item(key = "jump:recent") { Label(stringResource(R.string.section_recent), null, null) }
            items(idle.recent, key = { "jr:" + it.key }) { LeafRow(c, it, "") }
        }
        return
    }
    val found = c.model.leaves.jump(query)
    if (found.isEmpty()) {
        item(key = "jump:none") { Muted(stringResource(R.string.switcher_nothing)) }
    } else {
        items(found, key = { "j:" + it.key }) { LeafRow(c, it, query) }
    }
}

/** One pane found by Jump or listed on its own: its name, where it is, and its program. */
@Composable
private fun LeafRow(c: HomeCtx, leaf: HomeLeaf, query: String) {
    val key = "p:" + leaf.pane.id
    val status = leaf.pane.status.toAgent()
    Entry(
        selected = c.isHere(leaf.nodeId, leaf.pane.id),
        accent = c.accent,
        indent = 0.dp,
        onClick = { c.go(leaf.nodeId, leaf.pane.id, key) },
        leading = { if (!(c.dense && leaf.pane.status == HomeStatus.Idle)) StatusGlyph(status, 10.dp, slot = 24.dp, offline = leaf.offline) },
        title = leaf.title,
        titleStyle = MaterialTheme.typography.bodyLarge,
        detail = listOfNotNull(
            leaf.host.takeIf { c.model.showHost },
            leaf.where.takeIf { it.isNotBlank() },
            leaf.pane.program ?: stringResource(R.string.switcher_shell),
        ).joinToString(" · "),
        badges = emptyList(),
        hereLabel = null,
        sidebar = c.dense,
        highlight = query,
        tag = "jump:${leaf.pane.id}",
        minHeight = 56.dp,
        pinned = c.pinned(leaf.nodeId, key),
        status = status,
        menu = { close ->
            GlassMenuItem(
                stringResource(if (c.pinned(leaf.nodeId, key)) R.string.unpin else R.string.pin),
                Icons.Default.Star,
                onClick = { close(); c.pin(leaf.nodeId, key) },
            )
        },
    )
}

// --- Places ---------------------------------------------------------------------------------------------------

fun LazyListScope.placesItems(c: HomeCtx, items: List<PlaceItem>) {
    items(items, key = { it.key }) { item ->
        // The cards of Agents sit 16 dp in; Places rows keep the same margin, 4 in the side panel.
        Box(Modifier.padding(horizontal = if (c.dense) 4.dp else 12.dp)) {
            when (item) {
                is PlaceItem.Host -> HostHeader(item.host)
                is PlaceItem.Space -> SpaceHeader(c, item.host, item.space)
                is PlaceItem.Tab -> TabEntry(c, item)
                is PlaceItem.Pane -> PaneEntry(c, item)
            }
        }
    }
}

@Composable
private fun HostHeader(host: HomeHost) {
    val state = when {
        host.offline -> stringResource(R.string.disconnected)
        host.loading -> stringResource(R.string.connecting)
        else -> null
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 14.dp, bottom = 2.dp).semantics { heading() }.testTag("home:host:${host.nodeId}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        NodeAvatar(host.node.title, host.node.color, size = 24.dp)
        Text(host.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        state?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Spacer(Modifier.weight(1f))
        if (host.status != HomeStatus.Idle) StatusGlyph(host.status.toAgent(), 8.dp, slot = 24.dp, offline = host.offline)
    }
}

@Composable
private fun SpaceHeader(c: HomeCtx, host: HomeHost, space: HomeSpace) {
    var menu by remember { mutableStateOf(false) }
    val label = elidePlace(space.label)
    Row(
        Modifier.fillMaxWidth().padding(start = 8.dp).heightIn(min = 36.dp).testTag("home:space:${space.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.StartEllipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (space.status != HomeStatus.Idle) {
                Spacer(Modifier.size(6.dp))
                StatusGlyph(space.status.toAgent(), 8.dp, slot = 16.dp, offline = host.offline)
            }
        }
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.size(40.dp).testTag("workspace:${space.id}:menu")) {
                Icon(Icons.Default.MoreVert, stringResource(R.string.workspace_actions, space.label), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            }
            GlassMenu(expanded = menu, onDismissRequest = { menu = false }, offset = DpOffset(0.dp, 0.dp)) {
                GlassMenuItem(stringResource(R.string.new_tab), Icons.Default.Add, onClick = { menu = false; c.prompt(host.nodeId, Prompt.NewTab(space.id)) })
                GlassMenuItem(stringResource(R.string.rename_workspace), Icons.Default.Edit, onClick = { menu = false; c.prompt(host.nodeId, Prompt.RenameWorkspace(space.id, space.label)) })
                GlassMenuItem(stringResource(R.string.close_workspace), Icons.Default.Delete, onClick = { menu = false; c.prompt(host.nodeId, Prompt.CloseWorkspace(space.id, space.label)) }, destructive = true)
            }
        }
    }
}

@Composable
private fun TabEntry(c: HomeCtx, item: PlaceItem.Tab) {
    val (host, tab) = item.host to item.tab
    val split = tab.panes.size > 1
    val status = tab.status.toAgent()
    val key = tab.key
    val here = !item.open && tab.panes.any { c.isHere(host.nodeId, it.id) }
    val entry = tab.entry
    val pinLabel = stringResource(if (c.pinned(host.nodeId, key)) R.string.unpin else R.string.pin)
    Entry(
        selected = here,
        accent = c.accent,
        indent = 0.dp,
        // As in the Tabs sheet: a split tab's tap offers its panes; Open in its menu goes to the whole tab.
        onClick = { if (split) c.toggle(host, tab) else entry?.let { c.go(host.nodeId, it.id, key) } },
        leading = { if (!(c.dense && tab.status == HomeStatus.Idle && !host.offline)) StatusGlyph(status, 10.dp, slot = 24.dp, offline = host.offline) },
        title = tab.title,
        titleStyle = MaterialTheme.typography.bodyLarge,
        detail = listOfNotNull(
            tab.programs.joinToString(" + ").takeIf { it.isNotEmpty() } ?: stringResource(R.string.switcher_shell).takeIf { !split },
            statusLabel(status)?.takeIf { tab.status != HomeStatus.Idle },
        ).joinToString(" · ").takeIf { it.isNotEmpty() },
        badges = listOfNotNull(
            pluralStringResource(R.plurals.pane_count, tab.panes.size, tab.panes.size).takeIf { split },
            stringResource(R.string.zoomed_badge).takeIf { tab.zoomed },
        ),
        hereLabel = null,
        sidebar = c.dense,
        tag = "tab-row:${tab.id}",
        minHeight = 56.dp,
        pinned = c.pinned(host.nodeId, key),
        status = status,
        trailing = if (split) {
            {
                IconButton(onClick = { c.toggle(host, tab) }, modifier = Modifier.testTag("home:expand:${tab.id}")) {
                    Icon(
                        if (item.open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        stringResource(if (item.open) R.string.switcher_collapse else R.string.switcher_expand),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else null,
        menu = { close ->
            if (split && entry != null) {
                GlassMenuItem(stringResource(R.string.overview_open), Icons.Default.PlayArrow, onClick = { close(); c.go(host.nodeId, entry.id, key) })
            }
            GlassMenuItem(pinLabel, Icons.Default.Star, onClick = { close(); c.pin(host.nodeId, key) })
            GlassMenuItem(stringResource(R.string.rename_tab), Icons.Default.Edit, onClick = { close(); c.prompt(host.nodeId, Prompt.RenameTab(tab.id, tab.label)) })
            GlassMenuItem(stringResource(R.string.close_tab), Icons.Default.Close, onClick = { close(); c.prompt(host.nodeId, Prompt.CloseTab(tab.id, tab.title)) }, destructive = true)
        },
    )
}

@Composable
private fun PaneEntry(c: HomeCtx, item: PlaceItem.Pane) {
    val (host, pane) = item.host to item.pane
    val status = pane.status.toAgent()
    val key = pane.key
    Entry(
        selected = c.isHere(host.nodeId, pane.id),
        accent = c.accent,
        indent = if (c.dense) 12.dp else 24.dp,
        onClick = { c.go(host.nodeId, pane.id, key) },
        leading = { if (!(c.dense && pane.status == HomeStatus.Idle && !host.offline)) StatusGlyph(status, 10.dp, slot = 24.dp, offline = host.offline) },
        title = pane.title,
        titleStyle = MaterialTheme.typography.bodyMedium,
        detail = listOfNotNull(
            pane.program ?: stringResource(R.string.switcher_shell),
            statusLabel(status)?.takeIf { pane.status != HomeStatus.Idle },
        ).joinToString(" · "),
        badges = emptyList(),
        hereLabel = null,
        sidebar = c.dense,
        tag = "pane:${pane.id}",
        pinned = c.pinned(host.nodeId, key),
        status = status,
        menu = { close ->
            GlassMenuItem(
                stringResource(if (c.pinned(host.nodeId, key)) R.string.unpin else R.string.pin),
                Icons.Default.Star,
                onClick = { close(); c.pin(host.nodeId, key) },
            )
        },
    )
}

/**
 * One scrolling home list: Jump on top; while it is active its results replace [content]. [scrollIndex] is the item
 * (counting from [content]'s first) the list opens at.
 */
@Composable
fun HomeList(
    c: HomeCtx,
    jump: JumpState?,
    recent: Map<String, List<String>>,
    modifier: Modifier = Modifier,
    /** The item (counting from [content]'s first) the list opens at, once per [scrollKey]. */
    scrollIndex: Int = 0,
    scrollKey: Any? = null,
    state: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    LaunchedEffect(scrollKey) { if (scrollIndex > 0) state.scrollToItem(scrollIndex + (if (jump != null) 1 else 0)) }
    LazyColumn(modifier.fillMaxSize().testTag("home:list"), state = state) {
        if (jump != null) jumpField(jump)
        if (jump != null && jump.active) jumpBody(c, jump, recent) else content()
        item(key = "end") { Spacer(Modifier.size(24.dp)) }
    }
}

/** The places of every host (or [only] one): Places as every variant draws it. */
fun LazyListScope.placesContent(c: HomeCtx, items: List<PlaceItem>) {
    if (c.model.hosts.isEmpty()) {
        item(key = "none") { Muted(stringResource(R.string.inbox_no_hosts)) }
    } else if (items.isEmpty()) {
        item(key = "none") { Muted(stringResource(if (c.model.hosts.all { it.loading }) R.string.agents_loading else R.string.home_no_places)) }
    } else {
        placesItems(c, items)
    }
}

// --- Agents ---------------------------------------------------------------------------------------------------

internal fun HomeLeaf.toRow(showHost: Boolean) = InboxRow(
    nodeId = nodeId,
    host = if (showHost) host else "",
    paneId = pane.id,
    title = title,
    where = where,
    status = pane.status.toAgent(),
    scope = ScopeKey(nodeId, "", spaceId),
    agent = pane.program,
)

@Composable
private fun Label(text: String, status: HomeStatus?, count: Int?) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Idle has no glyph; its slot stays so every section's name starts at one edge.
        Box(Modifier.size(16.dp).clearAndSetSemantics { }) {
            if (status != null && status != HomeStatus.Idle) StatusGlyph(status.toAgent(), 8.dp, slot = 16.dp)
        }
        Text(
            if (count != null) "$text · $count" else text,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun Muted(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(24.dp),
    )
}

@Composable
internal fun sectionName(status: HomeStatus): String = when (status) {
    HomeStatus.NeedsYou -> stringResource(R.string.home_needs_you)
    HomeStatus.Working -> stringResource(R.string.status_working)
    HomeStatus.Done -> stringResource(R.string.status_done)
    HomeStatus.Idle -> stringResource(R.string.status_idle)
    HomeStatus.Error -> stringResource(R.string.status_error)
}

/**
 * The agents in sections: needs you, working, done, idle (capped; "Show N more"). [lead] draws the first needs-you
 * agent as a larger card, as the Board does. An agent's question shows under a needs-you card when the host says it.
 */
fun LazyListScope.agentItems(c: HomeCtx, sections: List<HomeSection>, lead: Boolean, showAll: () -> Unit) {
    for (section in sections) {
        item(key = "sec:${section.status}") { Label(sectionName(section.status), section.status, section.rows.size + section.hidden) }
        items(section.rows, key = { "a:" + it.key }) { leaf ->
            val large = lead && section.status == HomeStatus.NeedsYou && leaf === section.rows.first()
            InboxItem(
                leaf.toRow(c.model.showHost),
                onOpen = { c.go(leaf.nodeId, leaf.pane.id, "p:" + leaf.pane.id) },
                question = c.questions[leaf.eventKey]?.takeIf { section.status == HomeStatus.NeedsYou },
                dense = c.dense,
                selected = c.isHere(leaf.nodeId, leaf.pane.id),
                large = large,
            )
        }
        if (section.hidden > 0) {
            item(key = "more:${section.status}") {
                TextButton(onClick = showAll, modifier = Modifier.padding(horizontal = 12.dp).testTag("home:show-more")) {
                    Text(pluralStringResource(R.plurals.home_show_more, section.hidden, section.hidden))
                }
            }
        }
    }
}

/** The agents content: sections of every host, or what to say when there are none. */
fun LazyListScope.agentsContent(c: HomeCtx, sections: List<HomeSection>, lead: Boolean, showAll: () -> Unit) {
    if (sections.isEmpty()) {
        item(key = "none") { Muted(stringResource(if (c.model.hosts.all { it.loading }) R.string.agents_loading else R.string.agents_none_match)) }
    } else {
        agentItems(c, sections, lead, showAll)
    }
}

// --- Rail -----------------------------------------------------------------------------------------------------

/** The folded side panel: a status glyph and two initials for each tab, what needs the user first. */
@Composable
fun HomeRail(model: HomeModel, here: Pair<String, String>?, go: (nodeId: String, paneId: String, key: String?) -> Unit) {
    val tabs = remember(model) {
        model.hosts.flatMap { host -> host.spaces.flatMap { it.tabs }.map { host to it } }.sortedBy { it.second.status.ordinal }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("home:rail"), verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        items(tabs, key = { (host, tab) -> host.nodeId + ":" + tab.id }) { (host, tab) ->
            val selected = here != null && here.first == host.nodeId && tab.panes.any { it.id == here.second }
            val status = tab.status.toAgent()
            val spoken = statusSpoken(status)?.let { stringResource(R.string.rail_workspace, tab.title, it) } ?: tab.title
            Box(
                Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                    .selectable(selected = selected, role = Role.Tab, onClick = { tab.entry?.let { go(host.nodeId, it.id, tab.key) } })
                    .semantics { contentDescription = spoken }
                    .testTag("home:rail:${tab.id}"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    tabInitials(tab.title),
                    modifier = Modifier.clearAndSetSemantics {},
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (tab.status != HomeStatus.Idle) Box(Modifier.align(Alignment.TopEnd)) { StatusGlyph(status, 8.dp, slot = 18.dp, offline = host.offline) }
            }
        }
    }
}

