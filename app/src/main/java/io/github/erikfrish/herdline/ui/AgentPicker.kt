package io.github.erikfrish.herdline.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.data.Backend
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.ui.components.AppSheet
import io.github.erikfrish.herdline.ui.components.StatusGlyph
import io.github.erikfrish.herdline.ui.glass.GlassButton
import io.github.erikfrish.herdline.ui.places.Here
import io.github.erikfrish.herdline.ui.places.PlaceLeaf
import io.github.erikfrish.herdline.ui.places.PlaceSpace
import io.github.erikfrish.herdline.ui.places.PlacesModel
import io.github.erikfrish.herdline.ui.places.ops
import io.github.erikfrish.herdline.ui.places.toAgent

internal enum class ShareHostState { Ready, Connecting, Offline }

/**
 * A saved host as the picker shows it: its agents when it is up, else what it needs from the user. [newChat] is the
 * workspace a new chat opens in, null where none can be made; [programs] whether the host starts an agent in it.
 */
internal data class ShareHost(
    val node: Node, val label: String, val state: ShareHostState, val agents: List<PlaceLeaf>,
    val newChat: PlaceSpace? = null, val programs: Boolean = false,
)

/**
 * Every saved host, in the user's order, with the agents that may take the text: running agents on an attached host,
 * minus the pane it came from ([exclude]). A host with no connection, or a lost one, is Offline: the user connects it
 * from the picker, nothing connects by itself. With [images], only agents that [takeFiles] are listed.
 */
internal fun shareHosts(
    nodes: List<Node>, model: PlacesModel, exclude: Here?, images: Boolean = false, takeFiles: (PlaceLeaf) -> Boolean = { true },
): List<ShareHost> = nodes.map { node ->
    val host = model.hosts.firstOrNull { it.nodeId == node.id }
    when {
        host == null || host.offline -> ShareHost(node, host?.label ?: node.title, ShareHostState.Offline, emptyList())
        host.loading -> ShareHost(node, host.label, ShareHostState.Connecting, emptyList())
        else -> ShareHost(
            node, host.label, ShareHostState.Ready,
            model.leaves.filter {
                it.nodeId == node.id && it.isAgent && !it.offline && !(exclude != null && exclude.nodeId == node.id && exclude.paneId == it.pane.id) &&
                    (!images || takeFiles(it))
            },
            newChat = (host.spaces.firstOrNull { it.focused } ?: host.spaces.firstOrNull())
                ?.takeIf { host.ops.can("tab.create") && (!images || host.ops.can("agent.start") || node.backend == Backend.OpenCode) },
            programs = host.ops.can("agent.start"),
        )
    }
}

/**
 * The one picker for text and [images] going to an agent's draft: one tap on an agent or on New chat, and nothing
 * else. They stay pending until a draft takes them or the user closes the picker, also while a host is connected or
 * asks for its password. [starting]: a new chat is on its way.
 */
@Composable
internal fun AgentPicker(
    hosts: List<ShareHost>, text: String, busy: Boolean, note: String?, onPick: (PlaceLeaf) -> Unit, onConnect: (Node) -> Unit, onDismiss: () -> Unit,
    images: Int = 0, starting: Boolean = false, onNewChat: (ShareHost) -> Unit = {},
) {
    AppSheet(title = stringResource(R.string.transfer_title), onDismiss = onDismiss, closeTag = "transfer:close") {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 16.dp)) {
            if (images > 0) Text(
                pluralStringResource(R.plurals.transfer_images, images, images),
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("transfer:images"),
            )
            if (text.isNotEmpty()) Text(
                text.take(PREVIEW_CHARS), maxLines = 3, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("transfer:text"),
            )
            Text(
                stringResource(R.string.transfer_hint), Modifier.padding(top = 8.dp, bottom = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            note?.let { Text(it, Modifier.padding(bottom = 8.dp).testTag("transfer:note"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            if (starting) Text(stringResource(R.string.agent_starting), Modifier.padding(bottom = 8.dp).testTag("transfer:starting"), style = MaterialTheme.typography.bodyMedium)
            if (hosts.isEmpty()) {
                Text(stringResource(R.string.transfer_no_hosts), Modifier.padding(vertical = 12.dp).testTag("transfer:no_hosts"), style = MaterialTheme.typography.bodyMedium)
            }
            if (hosts.isNotEmpty() && hosts.none { it.agents.isNotEmpty() || it.newChat != null } && hosts.any { it.state == ShareHostState.Ready }) {
                Text(stringResource(R.string.transfer_no_agents), Modifier.padding(vertical = 12.dp).testTag("transfer:no_agents"), style = MaterialTheme.typography.bodyMedium)
            }
            for (host in hosts) {
                Text(host.label, Modifier.padding(top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                when (host.state) {
                    ShareHostState.Offline -> GlassButton(
                        stringResource(R.string.connect), onClick = { onConnect(host.node) },
                        modifier = Modifier.testTag("transfer:connect:${host.node.id}"),
                    )
                    ShareHostState.Connecting -> Text(stringResource(R.string.connecting), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ShareHostState.Ready -> {
                        host.newChat?.let { space ->
                            PickRow(stringResource(R.string.transfer_new_chat), space.label, !busy, "transfer:new:${host.node.id}", { onNewChat(host) }) {
                                Icon(Icons.Default.Add, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        host.agents.forEach { leaf ->
                            PickRow(leaf.title, leaf.where, !busy, "transfer:agent:${leaf.key}", { onPick(leaf) }) { StatusGlyph(leaf.pane.status.toAgent(), 12.dp) }
                        }
                    }
                }
            }
        }
    }
}

/** One destination: its [glyph] in a fixed slot, so every title starts on one line, over [where] it is. */
@Composable
private fun PickRow(title: String, where: String, enabled: Boolean, tag: String, onClick: () -> Unit, glyph: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.foundation.layout.Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) { glyph() }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            if (where.isNotBlank()) {
                Text(where, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** How much of the text the picker shows: enough to tell what is being added, never a whole page to lay out. */
private const val PREVIEW_CHARS = 400
