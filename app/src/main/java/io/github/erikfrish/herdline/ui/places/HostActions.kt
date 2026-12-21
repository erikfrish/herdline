package io.github.erikfrish.herdline.ui.places

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import io.github.erikfrish.herdline.core.Capabilities
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.data.Backend

/** What ending a tab does on its backend: Herdr and Tern kill its programs, T3 Code archives the thread, Orca ends the agent session. */
enum class Ending { Close, Archive, EndSession }

/**
 * Which structural actions a host offers, from what its backend reported ([capabilities]; null before it has) and,
 * until then, from the backend itself. On OpenCode and T3 Code closing a tab archives the session (reversible;
 * never deletes it). An action this says no to is not shown.
 */
class HostOps(val backend: Backend?, private val capabilities: Capabilities?) {
    fun can(action: String): Boolean {
        if (backend == Backend.OpenCode && (action == "workspace.close" || action == "pane.close")) return false
        if (action == "workspace.color") {
            return capabilities?.supports(action) ?: (backend == Backend.HerdrCore || backend == Backend.OpenCode)
        }
        return capabilities?.supports(action) ?: (backend == Backend.Herdr || backend == Backend.HerdrCore || backend == Backend.Tern)
    }

    /** What closing a tab does here, null where it cannot be closed. */
    val tabEnding: Ending?
        get() = if (!can("tab.close")) null else when (backend) {
            Backend.T3Code, Backend.OpenCode -> Ending.Archive
            Backend.Orca -> Ending.EndSession
            else -> Ending.Close
        }

    /** Tern's daemon takes only a name, a folder and focus for a new workspace: a source and an environment would be ignored. */
    val workspaceSourceAndEnv: Boolean get() = backend != Backend.Tern

    companion object {
        val Herdr = HostOps(Backend.Herdr, null)
    }
}

/** [connection]'s [HostOps], following its state. */
@Composable
internal fun rememberHostOps(connection: Connection): HostOps {
    val state by connection.state.collectAsState()
    val caps = (state as? Connection.State.Connected)?.capabilities
    val backend = connection.node.backend
    return remember(backend, caps) { HostOps(backend, caps) }
}

/** The drawer's menu label for ending a tab. */
internal fun endingMenuLabel(ending: Ending): Int = when (ending) {
    Ending.Close -> io.github.erikfrish.herdline.R.string.close_tab
    Ending.Archive -> io.github.erikfrish.herdline.R.string.archive_tab
    Ending.EndSession -> io.github.erikfrish.herdline.R.string.close_session
}

val PlaceHost.ops: HostOps get() = HostOps(node.backend, capabilities)
