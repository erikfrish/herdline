package io.github.erikfrish.herdline.ui.session

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.ReasonCode
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.tabTitle
import io.github.erikfrish.herdline.ui.components.StatusGlyph
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.theme.color
import io.github.erikfrish.herdline.ui.theme.ensureContrast
import io.github.erikfrish.herdline.ui.theme.onColor

data class WatchedTab(
    val tabId: String,
    val paneId: String,
    val title: String,
    val status: AgentStatus,
    val agent: String?,
    // AgentStatus has no failure value; Unknown alone is not evidence of an error.
    val failed: Boolean = false,
)

/** What the pill says of the tab left at work: nothing while it still works, only that it ended, failed or waits on the user. */
fun watchedTabState(view: ShellView?, watchedTabId: String?, currentTabId: String?): WatchedTab? {
    if (view == null || watchedTabId == null || watchedTabId == currentTabId) return null
    val tab = view.tabs.firstOrNull { it.id == watchedTabId } ?: return null
    val agent = view.agents.asSequence().filter { it.tab == tab.id }.minByOrNull { it.status.attention }
    val pane = view.panes.firstOrNull { it.tab == tab.id && it.id == agent?.pane }
        ?: view.panes.firstOrNull { it.tab == tab.id && it.focused }
        ?: view.panes.firstOrNull { it.tab == tab.id } ?: return null
    val status = agent?.status ?: tab.status
    val failed = pane.unsupported == ReasonCode.TERMINAL_LOST || (pane.tern?.exited ?: 0) != 0
    if (!failed && status != AgentStatus.Blocked && tab.id in workingTabs(view)) return null
    return WatchedTab(
        tabId = tab.id,
        paneId = pane.id,
        title = view.tabTitle(tab.id),
        status = status,
        agent = agent?.agent,
        failed = failed,
    )
}

/** The tabs with an agent at work. */
internal fun workingTabs(view: ShellView): Set<String> =
    view.tabs.filter { it.status == AgentStatus.Working }.mapTo(LinkedHashSet()) { it.id } +
        view.agents.filter { it.status == AgentStatus.Working }.map { it.tab }

@Composable
fun WatchPill(
    watched: WatchedTab?,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = watched != null,
        modifier = modifier,
        enter = if (motionAllowed()) fadeIn() + slideInVertically { -it / 2 } else EnterTransition.None,
        exit = ExitTransition.None,
    ) {
        val item = watched ?: return@AnimatedVisibility
        val status = if (item.status == AgentStatus.Idle) AgentStatus.Done else item.status
        val scheme = MaterialTheme.colorScheme
        val background = scheme.surfaceContainerHigh
        val tint = when {
            item.failed -> scheme.error
            status == AgentStatus.Unknown -> scheme.onSurfaceVariant
            else -> status.color()
        }
        val accent = remember(tint, background) { ensureContrast(tint, listOf(background), 4.5f, onColor(background)) }
        val label = if (item.failed) R.string.watch_error else when (status) {
            AgentStatus.Working -> R.string.status_working
            AgentStatus.Blocked -> R.string.status_blocked
            AgentStatus.Done, AgentStatus.Idle -> R.string.status_done
            AgentStatus.Unknown -> R.string.status_unknown
        }
        Surface(
            onClick = onOpen,
            modifier = Modifier.heightIn(min = 48.dp).testTag("session:watch_pill")
                .semantics { liveRegion = LiveRegionMode.Polite },
            shape = RoundedCornerShape(24.dp),
            color = background,
            contentColor = scheme.onSurface,
            shadowElevation = 3.dp,
            border = BorderStroke(1.dp, accent.copy(alpha = .45f)),
        ) {
            Row(
                modifier = Modifier.padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    item.failed -> Icon(Icons.Default.Warning, null, Modifier.size(20.dp), tint = accent)
                    status != AgentStatus.Unknown -> StatusGlyph(status, 20.dp, Modifier.clearAndSetSemantics {}, tint = accent)
                }
                Column(Modifier.weight(1f, fill = false).widthIn(max = 156.dp).padding(vertical = 4.dp)) {
                    Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                    Text(stringResource(label), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = accent)
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.watch_dismiss))
                }
            }
        }
    }
}
