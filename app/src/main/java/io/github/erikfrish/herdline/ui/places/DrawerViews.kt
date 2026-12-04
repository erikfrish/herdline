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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
import io.github.erikfrish.herdline.ui.components.SheetCloseButton
import io.github.erikfrish.herdline.ui.components.StatusGlyph
import io.github.erikfrish.herdline.ui.components.TerminalIcon
import io.github.erikfrish.herdline.ui.components.pressScale
import io.github.erikfrish.herdline.ui.glass.GlassMenu
import io.github.erikfrish.herdline.ui.glass.GlassMenuItem
import io.github.erikfrish.herdline.ui.session.Prompt
import io.github.erikfrish.herdline.ui.glass.menuColor
import io.github.erikfrish.herdline.ui.session.statusLabel

/* The drawer's View pill and its sheet, and the Cards and Rails layouts. The rows they draw come from drawerRows. */

@Composable
private fun DrawerLayout.label() = stringResource(
    when (this) {
        DrawerLayout.List -> R.string.view_layout_list
        DrawerLayout.Compact -> R.string.view_layout_compact
        DrawerLayout.Cards -> R.string.view_layout_cards
        DrawerLayout.Rails -> R.string.view_layout_rails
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
private fun DrawerView.label(): String {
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
    val press = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(20.dp)
    val scheme = MaterialTheme.colorScheme
    val label = view.label()
    val name = stringResource(R.string.view_name)
    val state = if (hidden > 0) label + ", " + pluralStringResource(R.plurals.view_hidden, hidden, hidden) else label
    Row(
        modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 40.dp)
            .pressScale(press, 0.94f)
            .clip(shape)
            .border(1.dp, scheme.outlineVariant, shape)
            .clickable(interactionSource = press, indication = LocalIndication.current, role = Role.Button, onClickLabel = stringResource(R.string.view_open), onClick = onClick)
            .semantics { contentDescription = name; stateDescription = state }
            .padding(start = 12.dp, end = 6.dp)
            .testTag("drawer:view"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (hidden > 0) Box(Modifier.size(8.dp).background(scheme.primary, CircleShape).testTag("drawer:view:dot"))
        Text(
            label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 132.dp).clearAndSetSemantics { },
        )
        Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(18.dp), tint = scheme.onSurfaceVariant)
    }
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
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton, onClick = onClick)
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
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun ViewSheet(view: DrawerView, hidden: Int, onChange: (DrawerView) -> Unit, onClose: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = menuColor(),
        modifier = Modifier.testTag("drawer:view:sheet"),
    ) {
        // A sheet is its own window, outside the root that exposes test tags.
        Column(Modifier.semantics { testTagsAsResourceId = true }.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.view_name), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                SheetCloseButton(onClose, tag = "view:close")
            }
            SheetHeading(stringResource(R.string.view_layout))
            for (choice in DrawerLayout.entries) {
                CheckRow(choice.label(), view.layout == choice, "view:layout:${choice.name.lowercase()}") { onChange(view.copy(layout = choice)) }
            }
            SheetHeading(stringResource(R.string.view_order))
            CheckRow(stringResource(R.string.view_order_workspace), view.order == DrawerOrder.Workspace, "view:order:workspace") { onChange(view.copy(order = DrawerOrder.Workspace)) }
            CheckRow(stringResource(R.string.view_order_activity), view.order == DrawerOrder.LastActivity, "view:order:activity") { onChange(view.copy(order = DrawerOrder.LastActivity)) }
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
                TextButton(onClick = { onChange(DrawerView()) }, enabled = !view.isDefault, modifier = Modifier.heightIn(min = 48.dp).testTag("view:reset")) {
                    Text(stringResource(R.string.view_reset))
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
        shape = RoundedCornerShape(24.dp),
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
    val status = tab.status.toAgent()
    return listOfNotNull(
        tab.programs.joinToString(" + ").takeIf { tab.isAgentTab && !split },
        pluralStringResource(R.plurals.pane_count, tab.panes.size, tab.panes.size).takeIf { split },
        statusLabel(status)?.takeIf { tab.isAgentTab },
    ).joinToString(" · ").takeIf { it.isNotEmpty() }
}

/** The tab's pane map: its split tree as small rectangles, a glyph in each pane that has something to say. */
@Composable
private fun PaneMap(tab: PlaceTab, hereId: String?, modifier: Modifier = Modifier) {
    val cells = remember(tab.layout, tab.panes) { miniMap(tab.layout, tab.panes.map { it.id }) }
    val byId = remember(tab.panes) { tab.panes.associateBy { it.id } }
    val scheme = MaterialTheme.colorScheme
    BoxWithConstraints(modifier.clip(RoundedCornerShape(8.dp)).background(scheme.surfaceContainerHighest).clearAndSetSemantics { }) {
        val gap = 2.dp
        for (cell in cells) {
            val pane = byId[cell.pane] ?: continue
            val here = pane.id == hereId
            Box(
                Modifier
                    .offset(maxWidth * cell.x, maxHeight * cell.y)
                    .size(maxWidth * cell.w, maxHeight * cell.h)
                    .padding(gap)
                    .border(if (here) 2.dp else 1.dp, if (here) scheme.primary else scheme.outline.copy(alpha = 0.5f), RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    pane.status != PlaceStatus.Idle -> StatusGlyph(pane.status.toAgent(), 8.dp, slot = 14.dp)
                    !pane.isAgent -> Icon(TerminalIcon, null, Modifier.size(10.dp), tint = scheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Two cards per line; a lone card leaves the other half empty so widths stay equal. */
@Composable
fun CardsLine(row: DrawerRow.Cards, here: Here?, pins: Map<String, List<String>>, actions: DrawerActions) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (entry in row.entries) {
            TabCard(entry, here, row.workspace, entry.tab.key in pins[entry.host.nodeId].orEmpty(), actions, Modifier.weight(1f))
        }
        if (row.entries.size == 1) Box(Modifier.weight(1f))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TabCard(entry: TabEntry, here: Here?, workspace: Boolean, pinned: Boolean, actions: DrawerActions, modifier: Modifier) {
    val (host, space, tab) = entry
    val current = here.holds(host, tab)
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    var open by remember { mutableStateOf(false) }
    val status = tab.status.toAgent()
    val split = tab.panes.size > 1
    val shape = MaterialTheme.shapes.large
    val detail = tabDetail(tab) ?: stringResource(R.string.switcher_shell)
    Column(
        modifier.clip(shape)
            .background(if (current) scheme.secondaryContainer else scheme.surfaceContainerHigh)
            .border(1.dp, if (tab.status == PlaceStatus.NeedsYou) scheme.error.copy(alpha = 0.7f) else scheme.outlineVariant, shape)
            .combinedClickable(
                onClick = { tab.entry?.let { actions.openPane(host.nodeId, it.id, tab.key) } },
                onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); open = true },
                onLongClickLabel = stringResource(R.string.more),
            )
            .padding(start = 8.dp, top = 8.dp, bottom = 0.dp)
            .testTag("tab-row:${tab.id}"),
    ) {
        PaneMap(tab, here?.paneId?.takeIf { here.nodeId == host.nodeId }, Modifier.fillMaxWidth().padding(end = 8.dp).height(44.dp))
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                if (workspace) {
                    Text(workspacePrefix(space), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (tab.status != PlaceStatus.Idle || host.offline) StatusGlyph(status, 8.dp, slot = 14.dp, offline = host.offline)
                    Text(
                        tab.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                        color = if (current) scheme.onSecondaryContainer else scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (pinned) Icon(Icons.Default.Star, stringResource(R.string.pinned), Modifier.size(12.dp), tint = scheme.primary)
                }
                Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
fun RailLine(row: DrawerRow.Rail, here: Here?, pins: Map<String, List<String>>, actions: DrawerActions) {
    LazyRow(
        Modifier.fillMaxWidth().testTag("drawer:rail:${row.space.id}"),
        contentPadding = PaddingValues(start = 4.dp, end = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(row.entries, key = { it.key }) { entry ->
            TabChip(entry, here.holds(entry.host, entry.tab), entry.tab.key in pins[entry.host.nodeId].orEmpty(), actions)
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
private fun TabChip(entry: TabEntry, current: Boolean, pinned: Boolean, actions: DrawerActions) {
    val (host, _, tab) = entry
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    var open by remember { mutableStateOf(false) }
    val shape = MaterialTheme.shapes.large
    val detail = tabDetail(tab) ?: stringResource(R.string.switcher_shell)
    Row(
        Modifier.widthIn(min = 132.dp, max = 220.dp).heightIn(min = 56.dp).clip(shape)
            .background(if (current) scheme.secondaryContainer else Color.Transparent)
            .border(1.dp, if (tab.status == PlaceStatus.NeedsYou) scheme.error.copy(alpha = 0.7f) else scheme.outlineVariant, shape)
            .combinedClickable(
                onClick = { tab.entry?.let { actions.openPane(host.nodeId, it.id, tab.key) } },
                onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); open = true },
                onLongClickLabel = stringResource(R.string.more),
            )
            .padding(start = 8.dp)
            .testTag("tab-row:${tab.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TabGlyph(tab.status.toAgent(), tab.isAgentTab, host.offline)
        Column(Modifier.weight(1f, fill = false).padding(vertical = 6.dp)) {
            Text(
                tab.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                color = if (current) scheme.onSecondaryContainer else scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    GlassMenuItem(stringResource(R.string.rename_tab), Icons.Default.Edit, onClick = { close(); actions.prompt(host.nodeId, Prompt.RenameTab(tab.id, tab.label)) })
    GlassMenuItem(stringResource(R.string.close_tab), Icons.Default.Close, onClick = { close(); actions.prompt(host.nodeId, Prompt.CloseTab(tab.id, tab.title)) }, destructive = true)
}
