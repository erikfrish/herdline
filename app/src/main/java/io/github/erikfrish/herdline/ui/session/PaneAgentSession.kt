package io.github.erikfrish.herdline.ui.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.AgentControl
import io.github.erikfrish.herdline.core.OmpControl
import io.github.erikfrish.herdline.core.OmpModels
import io.github.erikfrish.herdline.core.ServerAgentControl
import io.github.erikfrish.herdline.core.tsp.TspLive
import io.github.erikfrish.herdline.core.tsp.TspView

/** Which of a pane's own agent UIs the session offers: the one place that decides it. */
internal sealed interface AgentControls {
    /** Nothing of the agent's own: the pane is typed into and Chat reads its history. */
    data object None : AgentControls

    /** An omp-native pane draws its own live UI (model chip, completion, asks, cost) over the TSP link. */
    data class Tsp(val live: TspLive, val view: TspView) : AgentControls

    /** An ordinary OMP with a control line: the same bar, from its own model list. */
    data class Control(val control: OmpControl, val models: OmpModels?) : AgentControls

    /** An OpenCode or Kilo whose server answers: the same bar, from the server's own model list. */
    data class Server(val control: ServerAgentControl, val models: OmpModels?) : AgentControls
}

/**
 * What the pane's agent offers beyond its history. The live link and the control line are both
 * kept, because Chat drives them; [controls] says which one the screen shows: TSP wins over the
 * control line, which needs the endpoint's say-so ([controlSupported]).
 */
internal class PaneAgentSession(
    val tsp: TspLive,
    val tspView: TspView,
    val control: OmpControl,
    val controlSupported: Boolean?,
    val models: OmpModels?,
    val server: ServerAgentControl,
    val serverSupported: Boolean?,
    val serverModels: OmpModels?,
) {
    val controls: AgentControls = when {
        tspView.available -> AgentControls.Tsp(tsp, tspView)
        controlSupported == true -> AgentControls.Control(control, models)
        serverSupported == true -> AgentControls.Server(server, serverModels)
        else -> AgentControls.None
    }

    /** The model bar's control and models, whichever agent they come from; null where the pane has none. */
    val barControl: AgentControl? = when (controls) {
        is AgentControls.Control -> control
        is AgentControls.Server -> server
        else -> null
    }
    val barModels: OmpModels? = if (controls is AgentControls.Server) serverModels else models
}

/** The session of [pane] on [connection]. */
@Composable
internal fun rememberPaneAgentSession(connection: Connection, pane: String): PaneAgentSession {
    val tsp = remember(connection, pane) { connection.tsp(pane) }
    val tspView by tsp.view.collectAsState()
    val control = remember(connection, pane) { connection.control(pane) }
    val supported by control.supported.collectAsState()
    val models by control.models.collectAsState()
    val server = remember(connection, pane) { connection.serverControl(pane) }
    val serverSupported by server.supported.collectAsState()
    val serverModels by server.models.collectAsState()
    return PaneAgentSession(tsp, tspView, control, supported, models, server, serverSupported, serverModels)
}
