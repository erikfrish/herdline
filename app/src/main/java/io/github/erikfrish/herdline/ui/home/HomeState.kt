package io.github.erikfrish.herdline.ui.home

import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.runtime.Composable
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
import io.github.erikfrish.herdline.service.StatusClock
import io.github.erikfrish.herdline.ui.session.Prompt
import io.github.erikfrish.herdline.ui.session.PromptDialog
import io.github.erikfrish.herdline.ui.session.hostErrorRes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The model with when this device saw each agent's current state begin; a state already there when first seen has no time. */
class HomeData(val model: HomeModel, private val since: Map<String, Long?>) {
    fun recency(leaf: HomeLeaf): Long = since[leaf.key] ?: 0L

    val sections get() = homeSections(model.agents, ::recency)
    val order get() = homeOrder(model.agents, ::recency)
}

private val clock = StatusClock()

/** Every attached host's live view as one [HomeModel]; any status change on any host recomposes the caller. */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun rememberHomeData(app: HerdlineApp): HomeData {
    remember(app) { HomeSeen.init(app) }
    val flow = remember(app) {
        app.connections.flatMapLatest { connections ->
            if (connections.isEmpty()) {
                flowOf(emptyList())
            } else {
                combine(connections.values.map { c ->
                    combine(c.state, c.view) { state, view -> HostInput(c.node, view, state is Connection.State.Disconnected) }
                }) { it.toList() }
            }
        }.map { inputs ->
            val model = homeModel(inputs)
            val at = System.currentTimeMillis()
            HomeData(model, model.leaves.associate { it.key to clock.observe(it.key, it.pane.status.toAgent(), at) })
        }
    }
    val initial = remember(app) {
        val inputs = app.connections.value.values.map { HostInput(it.node, it.view.value, it.state.value is Connection.State.Disconnected) }
        HomeData(homeModel(inputs), emptyMap())
    }
    val data by flow.collectAsState(initial = initial)
    return data
}

/** Inbox events the user marked seen, until the agent's state moves on. Kept across restarts. */
object HomeSeen {
    private const val PREFS = "home_seen"
    private const val KEY = "keys"
    private var prefs: SharedPreferences? = null

    var keys by mutableStateOf(emptySet<String>())
        private set

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        keys = keys + (p.getStringSet(KEY, null) ?: emptySet())
    }

    private fun save() {
        prefs?.edit()?.putStringSet(KEY, keys)?.apply()
    }

    fun dismiss(vararg events: String) {
        keys = keys + events
        save()
    }

    /** Forgets marks whose state has moved on; a host that cannot say its state yet keeps its marks. */
    fun prune(model: HomeModel) {
        val seen = model.hosts.filter { !it.loading && !it.offline }.mapTo(HashSet()) { it.nodeId }
        val live = liveDismissals(model.agents, keys, seen)
        if (live != keys) {
            keys = live
            save()
        }
    }
}

/** What each needs-you agent asked, by event; an empty text is a read that found none. */
private val asked: SnapshotStateMap<String, String> = mutableStateMapOf()

/** The question each of [leaves] is asking, where the host can say it; reads each state's once. */
@Composable
fun rememberQuestions(app: HerdlineApp, leaves: List<HomeLeaf>): Map<String, String> {
    val wanted = leaves.filter { it.isAgent && it.pane.status == HomeStatus.NeedsYou && !it.offline }.take(QUESTIONS_READ)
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

private suspend fun askedBy(connection: Connection, leaf: HomeLeaf): String? {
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
internal fun PromptHost(app: HerdlineApp, prompt: Pair<String, Prompt>?, onDone: () -> Unit, onOpen: (nodeId: String, pane: String) -> Unit) {
    val (nodeId, shown) = prompt ?: return
    val connection = app.connection(nodeId)
    if (connection == null) {
        LaunchedEffect(prompt) { onDone() }
        return
    }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    PromptDialog(
        shown, connection,
        onDisconnect = onDone,
        onCreated = { created, kind ->
            onDone()
            onOpen(nodeId, created.pane)
            if (kind != null) scope.launch {
                connection.startAgent(created, kind).onFailure { error ->
                    Toast.makeText(context, context.getString(R.string.new_tab_start_failed, context.getString(hostErrorRes(error.hostError))), Toast.LENGTH_LONG).show()
                }
            }
        },
        onDone = onDone,
    )
}
