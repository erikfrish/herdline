package io.github.erikfrish.herdline.ui.places

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.platform.LocalContext
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.ChatDialog
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.FormBlock
import io.github.erikfrish.herdline.core.firstLine
import io.github.erikfrish.herdline.core.hostError
import io.github.erikfrish.herdline.core.startAgent
import io.github.erikfrish.herdline.core.visibleDialogs
import io.github.erikfrish.herdline.ui.session.Prompt
import io.github.erikfrish.herdline.ui.session.PromptDialog
import io.github.erikfrish.herdline.ui.session.startFailureText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import io.github.erikfrish.herdline.data.inNodeOrder

/**
 * Every attached host's live view as one [PlacesModel], the hosts in the user's saved order (so Jump and Needs you list
 * them so too); any status change on any host recomposes the caller.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun rememberPlaces(app: HerdlineApp): State<PlacesModel> {
    val flow = remember(app) {
        val inputs = app.connections.flatMapLatest { connections ->
            if (connections.isEmpty()) {
                flowOf(emptyList())
            } else {
                combine(connections.values.map { c ->
                    combine(c.state, c.view) { state, view -> HostInput(c.node, view, state is Connection.State.Disconnected, (state as? Connection.State.Connected)?.capabilities) }
                }) { it.toList() }
            }
        }
        combine(inputs, app.nodes.nodes) { list, nodes -> placesModel(list.inNodeOrder(nodes) { it.node.id }) }
    }
    val initial = remember(app) {
        val inputs = app.connections.value.values.map { HostInput(it.node, it.view.value, it.state.value is Connection.State.Disconnected, (it.state.value as? Connection.State.Connected)?.capabilities) }
        placesModel(inputs.inNodeOrder(app.nodes.nodes.value) { it.node.id })
    }
    return flow.collectAsState(initial = initial)
}

/** What each needs-you agent asked, by event; an empty text is a read that found none. */
private val asked: SnapshotStateMap<String, String> = mutableStateMapOf()

/** The question each of [leaves] is asking, where the host can say it; reads each state's once. */
@Composable
fun rememberQuestions(app: HerdlineApp, leaves: List<PlaceLeaf>): Map<String, String> {
    val wanted = leaves.filter { it.isAgent && it.pane.status == PlaceStatus.NeedsYou && !it.offline }.take(QUESTIONS_READ)
    LaunchedEffect(wanted.map { it.eventKey }) {
        for (leaf in wanted) {
            if (leaf.eventKey in asked) continue
            val connection = app.connection(leaf.nodeId) ?: continue
            asked[leaf.eventKey] = askedBy(connection, leaf).orEmpty()
        }
    }
    return asked
}

private const val QUESTIONS_READ = 8

private suspend fun askedBy(connection: Connection, leaf: PlaceLeaf): String? {
    val identity = connection.composerInstance(leaf.pane.id).getOrNull() ?: return null
    val target = Connection.ComposerTarget(leaf.nodeId, connection.node.session, leaf.boot, leaf.pane.id, identity.agent, identity)
    val snapshot = connection.ingressDialogs(target).getOrNull() ?: return null
    val array = snapshot.dialogs
    val dialogs = visibleDialogs((0 until array.length()).mapNotNull { runCatching { ChatDialog.parse(array.getJSONObject(it)) }.getOrNull() })
    return dialogs.firstNotNullOfOrNull(::questionText)
}

/** The first line of what a dialog asks: its first text block, else its first section title, else its own title. */
internal fun questionText(dialog: ChatDialog): String? {
    val form = dialog.form
    val text = form?.sections?.firstNotNullOfOrNull { section ->
        section.blocks.filterIsInstance<FormBlock.Text>().firstOrNull { !it.heading && it.spans.isNotEmpty() }?.spans?.joinToString("") { it.text }
            ?: section.title.takeIf { it.isNotEmpty() }?.joinToString("") { it.text }
    }
    return (text ?: dialog.title).let { firstLine(it) }
}

/** Runs the Rename, New and Close dialogs of any attached host, wherever the list that offered them is drawn. */
@Composable
internal fun PromptHost(app: HerdlineApp, prompt: Pair<String, Prompt>?, snackbar: SnackbarHostState, onDone: () -> Unit, onOpen: (nodeId: String, pane: String) -> Unit) {
    // Above the early return: the scope outlives the prompt, so the start's failure still reaches the snackbar.
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptics = io.github.erikfrish.herdline.ui.components.rememberHaptics()
    val (nodeId, shown) = prompt ?: return
    val connection = app.connection(nodeId)
    if (connection == null) {
        LaunchedEffect(prompt) { onDone() }
        return
    }
    PromptDialog(
        shown, connection,
        onDisconnect = onDone,
        outlives = scope,
        onCreated = { created, kind ->
            onDone()
            onOpen(nodeId, created.pane)
            if (kind != null) scope.launch {
                connection.startAgent(created, kind).onFailure { error ->
                    haptics.failed()
                    snackbar.showSnackbar(startFailureText(context, error))
                }
            }
        },
        onDone = onDone,
    )
}
