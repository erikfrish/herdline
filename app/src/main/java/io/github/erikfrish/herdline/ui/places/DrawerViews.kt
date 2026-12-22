package io.github.erikfrish.herdline.ui.places

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import io.github.erikfrish.herdline.ui.components.rememberHaptics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.data.DrawerLayout
import io.github.erikfrish.herdline.data.DrawerOrder
import io.github.erikfrish.herdline.data.DrawerShow
import io.github.erikfrish.herdline.data.DrawerView
import io.github.erikfrish.herdline.ui.components.AppSheet
import io.github.erikfrish.herdline.ui.components.PickerPill
import io.github.erikfrish.herdline.ui.components.TerminalIcon
import io.github.erikfrish.herdline.ui.components.pressScale
import io.github.erikfrish.herdline.ui.glass.GlassMenu
import io.github.erikfrish.herdline.ui.glass.GlassMenuItem
import io.github.erikfrish.herdline.ui.session.Prompt
import io.github.erikfrish.herdline.ui.glass.menuColor

/* The drawer's View pill and its sheet, and the Cards and Rails layouts. The rows they draw come from drawerRows. */

@Composable
private fun DrawerLayout.label() = stringResource(
    when (this) {
        DrawerLayout.List -> R.string.view_layout_list
        DrawerLayout.Compact -> R.string.view_layout_compact
        DrawerLayout.Cards -> R.string.view_layout_cards
        DrawerLayout.Rails -> R.string.view_layout_rails
        DrawerLayout.All -> R.string.view_layout_all
        DrawerLayout.Inbox -> R.string.view_layout_inbox
    },
)

@Composable
private fun DrawerShow.short() = stringResource(
    when (this) {
        DrawerShow.All -> R.string.view_show_all
        DrawerShow.NeedsYou -> R.string.view_show_needs_short
        DrawerShow.Working -> R.string.view_show_working_short
        DrawerShow.Ready -> R.string.view_show_ready_short
    },
)

/** The pill's label: the layout, then the order and status choice when they are not the defaults ("Cards · Activity"). */
@Composable
internal fun DrawerView.label(): String {
    val parts = ArrayList<String>(3)
    for (part in labelParts()) {
        parts += when (part) {
            is DrawerLayout -> part.label()
            is DrawerOrder -> stringResource(R.string.view_order_short)
            else -> (part as DrawerShow).short()
        }
    }
    return parts.joinToString(" · ")
}

/**
 * The one View trigger in the drawer header (P4): an outlined 40 dp pill inside a 48 dp target naming the current view,
 * with a dot while the view leaves tabs out. TalkBack hears "View" with the label and how many tabs are hidden.
 */
@Composable
fun ViewPill(view: DrawerView, hidden: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val label = view.label()
    val name = stringResource(R.string.view_name)
    val state = if (hidden > 0) label + ", " + pluralStringResource(R.plurals.view_hidden, hidden, hidden) else label
    PickerPill(
        label,
        modifier.semantics { contentDescription = name; stateDescription = state }.testTag("drawer:view"),
        dot = hidden > 0,
        dotTag = "drawer:view:dot",
        onClickLabel = stringResource(R.string.view_open),
        onClick = onClick,
    )
}

@Composable
private fun SheetHeading(text: String) {
    Text(
        text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
    )
}

@Composable
private fun CheckRow(label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    val tick = io.github.erikfrish.herdline.ui.components.rememberTick()
    Row(
        // A tick only for a real change: re-picking the checked row is silent (A3).
        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton) { if (!selected) tick(); onClick() }
            .padding(horizontal = 24.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            fontWeight = if (selected) FontWeight.SemiBold else null,
        )
        Icon(Icons.Default.Check, null, Modifier.size(20.dp), tint = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
    }
}

@Composable
private fun SwitchRow(label: String, on: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(on, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 24.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(on, onCheckedChange = null)
    }
}

/**
 * The View choices as check rows (a sheet: there are more than a menu holds, P17): Layout, Order and Show pick one each,
 * the Hide toggles are switches, and Reset view is one tap. Every change is saved at once; the list behind updates.
 * With a [host] label it is that host's own view: it starts as the default view, any choice gives the host its own, and
 * Use default view (enabled while it has one, [own]) puts it back on the default through [onReset].
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun ViewSheet(
    view: DrawerView,
    hidden: Int,
    onChange: (DrawerView) -> Unit,
    onClose: () -> Unit,
    host: String? = null,
    own: Boolean = false,
    onReset: () -> Unit = { onChange(DrawerView()) },
) {
    val title = if (host == null) stringResource(R.string.view_name) else stringResource(R.string.view_host_title, host)
    AppSheet(title, onClose, Modifier.testTag(if (host == null) "drawer:view:sheet" else "drawer:host-view:sheet"), closeTag = "view:close") {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            if (host != null) {
                Text(
                    stringResource(if (own) R.string.view_host_own else R.string.view_host_default),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp).testTag("view:host-state"),
                )
            }
            SheetHeading(stringResource(R.string.view_layout))
            for (choice in DrawerLayout.entries) {
                // "All sessions" is cross-host, so a single host's override sheet omits it.
                if (host != null && choice == DrawerLayout.All) continue
                CheckRow(choice.label(), view.layout == choice, "view:layout:${choice.name.lowercase()}") { onChange(view.copy(layout = choice)) }
            }
            if (view.layout != DrawerLayout.Inbox) {
                SheetHeading(stringResource(R.string.view_order))
                CheckRow(stringResource(R.string.view_order_workspace), view.order == DrawerOrder.Workspace, "view:order:workspace") { onChange(view.copy(order = DrawerOrder.Workspace)) }
                CheckRow(stringResource(R.string.view_order_activity), view.order == DrawerOrder.LastActivity, "view:order:activity") { onChange(view.copy(order = DrawerOrder.LastActivity)) }
            }
            SheetHeading(stringResource(R.string.view_show))
            for (choice in DrawerShow.entries) {
                val label = stringResource(
                    when (choice) {
                        DrawerShow.All -> R.string.view_show_all
                        DrawerShow.NeedsYou -> R.string.view_show_needs
                        DrawerShow.Working -> R.string.view_show_working
                        DrawerShow.Ready -> R.string.view_show_ready
                    },
                )
                CheckRow(label, view.show == choice, "view:show:${choice.name.lowercase()}") { onChange(view.copy(show = choice)) }
            }
            SheetHeading(stringResource(R.string.view_options))
            SwitchRow(stringResource(R.string.view_hide_shells), view.hideShells, "view:hide-shells") { onChange(view.copy(hideShells = it)) }
            SwitchRow(stringResource(R.string.view_hide_idle), view.hideIdleDone, "view:hide-idle") { onChange(view.copy(hideIdleDone = it)) }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (hidden > 0) pluralStringResource(R.plurals.view_hidden, hidden, hidden) else "",
                    Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (host == null) {
                    TextButton(onClick = onReset, enabled = !view.isDefault, modifier = Modifier.heightIn(min = 48.dp).testTag("view:reset")) {
                        Text(stringResource(R.string.view_reset))
                    }
                } else {
                    TextButton(onClick = onReset, enabled = own, modifier = Modifier.heightIn(min = 48.dp).testTag("view:use-default")) {
                        Text(stringResource(R.string.view_use_default))
                    }
                }
            }
        }
    }
}

/** The floating "N changed · Update order" pill of the Activity order: rows move only when it is tapped. */
@Composable
fun UpdateOrderPill(changed: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp).testTag("drawer:update-order"),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shadowElevation = 6.dp,
    ) {
        Box(Modifier.padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
            Text(pluralStringResource(R.plurals.order_update, changed, changed), style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** What a tab's second line says: its agents, how many panes when split, and its state in words. */
@Composable
internal fun tabDetail(tab: PlaceTab): String? {
    val split = tab.panes.size > 1
    val programs = tab.programs.joinToString(" + ")
    return listOfNotNull(
        programs.takeIf { tab.isAgentTab && !split && !programs.equals(tab.title, ignoreCase = true) },
        pluralStringResource(R.plurals.pane_count, tab.panes.size, tab.panes.size).takeIf { split },
        tab.status.label()?.takeIf { tab.isAgentTab || tab.status == PlaceStatus.Error },
    ).joinToString(" · ").takeIf { it.isNotEmpty() }
}

/** The tab's pane map: its split tree as small rectangles, a glyph in each pane that has something to say. */
@Composable
private fun PaneMap(tab: PlaceTab, hereId: String?, modifier: Modifier = Modifier) {
    val cells = remember(tab.layout, tab.panes) { miniMap(tab.layout, tab.panes.map { it.id }) }
    val byId = remember(tab.panes) { tab.panes.associateBy { it.id } }
    val scheme = MaterialTheme.colorScheme
    BoxWithConstraints(modifier.clip(MaterialTheme.shapes.small).background(scheme.surfaceContainerHighest).clearAndSetSemantics { }) {
        val gap = 2.dp
        for (cell in cells) {
            val pane = byId[cell.pane] ?: continue
            val here = pane.id == hereId
            Box(
                Modifier
                    .offset(maxWidth * cell.x, maxHeight * cell.y)
                    .size(maxWidth * cell.w, maxHeight * cell.h)
                    .padding(gap)
                    .border(if (here) 2.dp else 1.dp, if (here) scheme.primary else scheme.outline.copy(alpha = 0.5f), MaterialTheme.shapes.extraSmall),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    pane.status != PlaceStatus.Idle -> PlaceGlyph(pane.status, size = 8.dp, slot = 14.dp)
                    !pane.isAgent -> Icon(TerminalIcon, null, Modifier.size(10.dp), tint = scheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Keep pairs in one lazy item, stacking them when the drawer is too narrow for two columns. */
@Composable
fun CardsLine(row: DrawerRow.Cards, here: Here?, showHost: Boolean, pins: Map<String, List<String>>, actions: DrawerActions) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val padding = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
        @Composable fun card(entry: TabEntry, modifier: Modifier) {
            TabCard(entry, here, row.workspace, showHost, entry.tab.key in pins[entry.host.nodeId].orEmpty(), actions, modifier)
        }
        if (maxWidth < 340.dp) {
            Column(padding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (entry in row.entries) card(entry, Modifier.fillMaxWidth())
            }
        } else {
            Row(padding, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (entry in row.entries) card(entry, Modifier.weight(1f))
                if (row.entries.size == 1) Box(Modifier.weight(1f))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TabCard(entry: TabEntry, here: Here?, workspace: Boolean, showHost: Boolean, pinned: Boolean, actions: DrawerActions, modifier: Modifier) {
    val (host, space, tab) = entry
    val current = here.holds(host, tab)
    val scheme = MaterialTheme.colorScheme
    val haptics = rememberHaptics()
    var open by remember { mutableStateOf(false) }
    val split = tab.panes.size > 1
    val shape = MaterialTheme.shapes.large
    val detail = tabDetail(tab) ?: stringResource(R.string.switcher_shell)
    val placeTint = rememberPlaceColor(tab.color ?: space.color)
    Column(
        modifier.clip(shape)
            .background(if (current) quietSelectedFill() else scheme.surfaceContainerHigh)
            .border(if (current) 2.dp else 1.dp, when {
                current -> scheme.primary
                tab.status == PlaceStatus.NeedsYou -> scheme.error.copy(alpha = 0.7f)
                else -> scheme.outlineVariant
            }, shape)
            .semantics { selected = current }
            .combinedClickable(
                hapticFeedbackEnabled = false,
                onClick = { tab.entry?.let { actions.openPane(host.nodeId, it.id, tab.key) } },
                onLongClick = { haptics.hold(); open = true },
                onLongClickLabel = stringResource(R.string.more),
            )
            .padding(start = 8.dp, top = 8.dp, bottom = 0.dp)
            .testTag("tab-row:${tab.id}"),
    ) {
        PaneMap(tab, here?.paneId?.takeIf { here.nodeId == host.nodeId }, Modifier.fillMaxWidth().padding(end = 8.dp).height(44.dp))
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                if (workspace) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (placeTint != null) PlaceDot(placeTint)
                        Text(workspacePrefix(space), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    PlaceGlyph(tab.status, host.offline, 8.dp, 14.dp)
                    Text(
                        tab.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (pinned) Icon(Icons.Default.Star, stringResource(R.string.pinned), Modifier.size(12.dp), tint = scheme.primary)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!workspace && placeTint != null) PlaceDot(placeTint)
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box {
                IconButton(onClick = { open = true }, modifier = Modifier.testTag("tab-row:${tab.id}:menu")) {
                    Icon(Icons.Default.MoreVert, stringResource(R.string.tab_actions, tab.title), Modifier.size(20.dp), tint = scheme.onSurfaceVariant)
                }
                GlassMenu(expanded = open, onDismissRequest = { open = false }, offset = DpOffset(0.dp, 0.dp)) {
                    TabMenuItems(host, tab, pinned, actions, panes = split) { open = false }
                }
            }
        }
    }
}

/** One workspace's tabs as chips in a single row that scrolls sideways, ending in a New tab chip. */
@Composable
fun RailLine(row: DrawerRow.Rail, here: Here?, showHost: Boolean, pins: Map<String, List<String>>, actions: DrawerActions, openSeq: Int = 0) {
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    // Each time the drawer opens, the chip of the place on screen comes into view (a rail of 60 tabs is mostly off screen).
    androidx.compose.runtime.LaunchedEffect(openSeq) {
        val at = row.entries.indexOfFirst { here.holds(it.host, it.tab) }
        if (at >= 0) state.scrollToItem(at)
    }
    LazyRow(
        Modifier.fillMaxWidth().testTag("drawer:rail:${row.space.id}"),
        state = state,
        contentPadding = PaddingValues(start = 4.dp, end = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(row.entries, key = { it.key }) { entry ->
            TabChip(entry, here.holds(entry.host, entry.tab), showHost, entry.tab.key in pins[entry.host.nodeId].orEmpty(), actions)
        }
        if (row.newTab) item(key = "new") {
            Row(
                Modifier.heightIn(min = 56.dp).clip(MaterialTheme.shapes.large)
                    .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), MaterialTheme.shapes.large)
                    .clickable(role = Role.Button) { actions.prompt(row.host.nodeId, Prompt.NewTab(row.space.id)) }
                    .padding(horizontal = 14.dp).testTag("drawer:new-tab:${row.space.id}"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Default.Add, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.new_tab), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TabChip(entry: TabEntry, current: Boolean, showHost: Boolean, pinned: Boolean, actions: DrawerActions) {
    val (host, space, tab) = entry
    val placeTint = rememberPlaceColor(tab.color ?: space.color)
    val scheme = MaterialTheme.colorScheme
    val haptics = rememberHaptics()
    var open by remember { mutableStateOf(false) }
    val shape = MaterialTheme.shapes.large
    val detail = tabDetail(tab) ?: stringResource(R.string.switcher_shell)
    Row(
        Modifier.widthIn(min = 132.dp, max = 220.dp).heightIn(min = 56.dp).clip(shape)
            .background(if (current) quietSelectedFill() else Color.Transparent)
            .border(if (current) 2.dp else 1.dp, when {
                current -> scheme.primary
                tab.status == PlaceStatus.NeedsYou -> scheme.error.copy(alpha = 0.7f)
                else -> scheme.outlineVariant
            }, shape)
            .semantics { selected = current }
            .combinedClickable(
                hapticFeedbackEnabled = false,
                onClick = { tab.entry?.let { actions.openPane(host.nodeId, it.id, tab.key) } },
                onLongClick = { haptics.hold(); open = true },
                onLongClickLabel = stringResource(R.string.more),
            )
            .padding(start = 8.dp)
            .testTag("tab-row:${tab.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val hasGlyph = host.offline || tab.status != PlaceStatus.Idle || !tab.isAgentTab
        if (hasGlyph) TabGlyph(tab.status, tab.isAgentTab, host.offline)
        Column(Modifier.weight(1f, fill = false).padding(vertical = 6.dp)) {
            Text(
                tab.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (placeTint != null) PlaceDot(placeTint)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (pinned) Icon(Icons.Default.Star, stringResource(R.string.pinned), Modifier.size(12.dp), tint = scheme.primary)
        Box {
            IconButton(onClick = { open = true }, modifier = Modifier.testTag("tab-row:${tab.id}:menu")) {
                Icon(Icons.Default.MoreVert, stringResource(R.string.tab_actions, tab.title), Modifier.size(20.dp), tint = scheme.onSurfaceVariant)
            }
            GlassMenu(expanded = open, onDismissRequest = { open = false }, offset = DpOffset(0.dp, 0.dp)) {
                TabMenuItems(host, tab, pinned, actions, panes = tab.panes.size > 1) { open = false }
            }
        }
    }
}

/** The "workspace" a flat row says before its title. */
@Composable
internal fun rememberPrefix(row: DrawerRow.Tab): String? = if (row.flat) remember(row.space.label) { workspacePrefix(row.space) }.takeIf { it.isNotBlank() } else null

/** The ⋮ and long-press menu of a tab, the same in every layout; [panes] adds Open for a split tab, whose tap folds its panes in the tree. */
@Composable
internal fun TabMenuItems(host: PlaceHost, tab: PlaceTab, pinned: Boolean, actions: DrawerActions, panes: Boolean, close: () -> Unit) {
    val entry = tab.entry
    if (panes && entry != null) {
        GlassMenuItem(stringResource(R.string.overview_open), Icons.Default.PlayArrow, onClick = { close(); actions.openPane(host.nodeId, entry.id, tab.key) })
    }
    PinItem(pinned, close) { actions.pin(host.nodeId, tab.key) }
    val ops = host.ops
    if (ops.can("tab.rename")) GlassMenuItem(stringResource(R.string.rename_tab), Icons.Default.Edit, onClick = { close(); actions.prompt(host.nodeId, Prompt.RenameTab(tab.id, tab.label)) })
    if (ops.can("tab.fork")) GlassMenuItem(stringResource(R.string.fork_tab), Icons.Default.Add, onClick = { close(); actions.prompt(host.nodeId, Prompt.ForkTab(tab.id)) })
    ops.tabEnding?.let { ending ->
        GlassMenuItem(stringResource(endingMenuLabel(ending)), Icons.Default.Close, onClick = { close(); actions.prompt(host.nodeId, Prompt.CloseTab(tab.id, tab.title)) }, destructive = !ops.can("tab.delete"))
    }
    if (ops.can("tab.delete")) GlassMenuItem(stringResource(R.string.delete_tab), Icons.Default.Delete, onClick = { close(); actions.prompt(host.nodeId, Prompt.DeleteTab(tab.id, tab.title)) }, destructive = true)
}

/** A small dot in the workspace/tab colour, the only workspace colour in a quiet row. */
@Composable
internal fun PlaceDot(color: Color) {
    Box(Modifier.padding(end = 4.dp).size(8.dp).background(color, CircleShape))
}
