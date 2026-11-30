package io.github.erikfrish.herdline.ui.session

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Workspace
import io.github.erikfrish.herdline.data.TabsView
import io.github.erikfrish.herdline.ui.components.SheetCloseButton
import io.github.erikfrish.herdline.ui.components.pressScale
import io.github.erikfrish.herdline.ui.glass.GlassMenu

/** The phone Tabs sheet's side inset: every view lays its header, and the List its rows, this far from the sheet edges. */
internal val TABS_SHEET_INSET = 16.dp

/** The phone Tabs sheet's search pill height in every view: 48 dp, growing with the font (TB1 §4). */
@Composable
internal fun tabsSearchMinHeight(): Dp = maxOf(48f, 16f * LocalDensity.current.fontScale + 24f).dp

/**
 * One phone header in every Tabs view: title and Close, then the labelled
 * view chooser beside New tab, then host and totals. New tab remains explicit
 * and workspace-bound; New workspace lives in the workspace scope menu.
 */
@Composable
internal fun TabsHeader(
    host: String,
    view: ShellView?,
    state: Connection.State,
    chosen: String?,
    gone: Boolean,
    newTab: (Workspace) -> Unit,
    tabsView: TabsView,
    onTabsView: (TabsView) -> Unit,
    onClose: () -> Unit,
    tag: String,
) {
    val live = state is Connection.State.Connected
    val stateLine = if (live && view != null) {
        stringResource(
            R.string.overview_counts,
            pluralStringResource(R.plurals.overview_tabs, view.tabs.size, view.tabs.size),
            pluralStringResource(R.plurals.overview_workspaces, view.workspaces.size, view.workspaces.size),
        )
    } else {
        when (state) {
            is Connection.State.Connecting -> stringResource(R.string.connecting)
            is Connection.State.SettingUp -> stringResource(R.string.herdr_setup_pill)
            // Live, before the first view arrives.
            is Connection.State.Connected -> stringResource(R.string.connected_empty)
            else -> stringResource(R.string.disconnected)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("$tag:header")) {
        val width = maxWidth
        Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.overview_title),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                SheetCloseButton(onClose, tag = "$tag:close")
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) { TabsViewChooser(tabsView, onTabsView, "$tag:view") }
                NewTabButton(
                    view, live, chosen, gone, newTab, menuWidth = width, tag = "$tag:new-tab",
                    compact = true, showLabel = width >= 368.dp && LocalDensity.current.fontScale <= 1.3f,
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    host,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                Text(
                    stateLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = width * (2f / 3f)),
                )
            }
        }
    }
}

/**
 * The Tabs view, chosen directly: the trigger names the current view, the
 * menu lists every view with the current one checked. Picking the current
 * view only closes the menu, so it never rewrites settings.
 */
@Composable
private fun TabsViewChooser(current: TabsView, onPick: (TabsView) -> Unit, tag: String) {
    var open by remember { mutableStateOf(false) }
    val press = remember { MutableInteractionSource() }
    val options = listOf(
        TabsView.List to R.string.tabs_view_list,
        TabsView.TwoColumns to R.string.tabs_view_columns,
        TabsView.Rails to R.string.tabs_view_rails,
    )
    val name = stringResource(R.string.tabs_view)
    val value = stringResource(options.first { it.first == current }.second)
    val shape = RoundedCornerShape(24.dp)
    BoxWithConstraints {
        val menuWidth = maxWidth.coerceAtLeast(240.dp)
        Row(
            Modifier
                .heightIn(min = 48.dp)
                .pressScale(press, 0.92f)
                .clip(shape)
                .border(1.dp, MaterialTheme.colorScheme.outline, shape)
                .clickable(interactionSource = press, indication = LocalIndication.current, role = Role.Button) { open = true }
                .semantics {
                    contentDescription = name
                    stateDescription = value
                }
                .padding(horizontal = 14.dp, vertical = 6.dp)
                .testTag(tag),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                stringResource(R.string.tabs_view_value, value),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).clearAndSetSemantics { },
            )
            Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(18.dp))
        }
        GlassMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.width(menuWidth)) {
            MenuHeading(name)
            Column(Modifier.selectableGroup()) {
                for ((choice, label) in options) {
                    MenuChoice(stringResource(label), choice == current, null, "$tag:${choice.name.lowercase()}") {
                        open = false
                        if (choice != current) onPick(choice)
                    }
                }
            }
        }
    }
}

/**
 * New workspace in a header: shown however many workspaces there are and
 * whatever the search or filter, a 48 dp target. It only opens the form,
 * which says why a create cannot be sent.
 */
@Composable
internal fun NewWorkspaceButton(onClick: () -> Unit, tag: String) {
    IconButton(onClick = onClick, modifier = Modifier.testTag(tag)) {
        Icon(Icons.Default.AddCircle, stringResource(R.string.new_workspace), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
