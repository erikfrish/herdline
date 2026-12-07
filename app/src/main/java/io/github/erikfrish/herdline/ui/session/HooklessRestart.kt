package io.github.erikfrish.herdline.ui.session

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.chat.ChatType
import io.github.erikfrish.herdline.ui.components.ConfirmDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The Restart dialog's words: a session never written comes back as a new one, not with its history. */
@StringRes
internal fun restartConfirmRes(fresh: Boolean): Int = if (fresh) R.string.restart_confirm_fresh else R.string.restart_confirm

/**
 * Whether a hookless OMP whose session the host proved (read only Chat, or the fresh session it has not
 * written yet) offers Restart with Chat: the core names the [process] its restart would take as it stands
 * ([Pane.restartable][io.github.erikfrish.herdline.core.Pane.restartable]: OMP by its command line, idle or
 * done, started from a shell), none is under way, and no refusal that would only repeat ([restartGivesUp])
 * came back. Callers offer it only where the session is proved, so the core never refuses it as
 * `session_unknown`.
 */
internal fun hooklessRestartOffer(process: Long?, phase: HintRestart): Boolean =
    process != null &&
        phase != HintRestart.Running &&
        (phase as? HintRestart.Refused)?.code?.let(::restartGivesUp) != true

/**
 * The compact Terminal line of a Chat tap's probe ([res]): for an OMP proved on a fresh session
 * ([UnboundReason.Fresh][io.github.erikfrish.herdline.core.UnboundReason.Fresh]) Restart with Chat
 * where [offer]ed, the restart's progress, or its refusal under the same line.
 */
internal fun probeHintContent(@StringRes res: Int, offer: Boolean, phase: HintRestart): ChatHintContent = when {
    res != R.string.chat_probe_fresh_restart -> ChatHintContent(res, null, null)
    phase == HintRestart.Running -> ChatHintContent(R.string.restart_running, null, null)
    else -> ChatHintContent(
        res, null, ChatHintAction.RestartWithChat.takeIf { offer },
        note = (phase as? HintRestart.Refused)?.let { restartReasonRes(it.code) },
    )
}

/** A confirm dialog's question: restart [process] in [pane], whose session is not written yet where [fresh]. */
internal data class RestartAsk(val pane: String, val process: Long, val fresh: Boolean)

/**
 * Restart with Chat for a hookless OMP: the core's own restart (hook staged first, only the proved
 * session, its environment replayed, refused while its input box holds text), after a confirm whose
 * words say whether the session comes back or a new one starts. One pane's at a time; its phase
 * lives with the session screen, so the read-only footer and the Terminal hint say the same.
 */
@Stable
internal class HooklessRestart {
    private var pane by mutableStateOf<String?>(null)
    private var process by mutableStateOf<Long?>(null)
    private var phase by mutableStateOf<HintRestart>(HintRestart.Idle)

    var asking by mutableStateOf<RestartAsk?>(null)
        private set

    /**
     * What [pane] running [process] (its [Pane.restartable][io.github.erikfrish.herdline.core.Pane.restartable],
     * null while none) shows: a restart under way; a refusal of that same process, so another OMP started in
     * the pane is offered afresh; or a refusal that would only repeat on this host ([restartGivesUp]: the hook
     * cannot be staged or loaded, the environment cannot be kept), whichever process the pane runs, as the
     * process a failed restart left behind is a new one too.
     */
    fun phaseOf(pane: String, process: Long?): HintRestart {
        val phase = phase.takeIf { this.pane == pane } ?: return HintRestart.Idle
        return when {
            phase !is HintRestart.Refused -> phase
            restartGivesUp(phase.code) || process == this.process -> phase
            else -> HintRestart.Idle
        }
    }

    fun ask(pane: String, process: Long, fresh: Boolean) {
        if (phase != HintRestart.Running) asking = RestartAsk(pane, process, fresh)
    }

    fun dismiss() {
        asking = null
    }

    /** The confirmed restart: [restart] the asked pane, then [after] it came back (identify it afresh). */
    fun confirm(scope: CoroutineScope, restart: suspend (String) -> Result<Boolean>, after: suspend (String) -> Unit) {
        val target = asking ?: return
        asking = null
        if (phase == HintRestart.Running) return
        pane = target.pane
        process = target.process
        phase = HintRestart.Running
        scope.launch {
            val done = restart(target.pane)
            phase = if (done.isSuccess) HintRestart.Idle else HintRestart.Refused(restartReason(done.exceptionOrNull()))
            if (done.isSuccess) after(target.pane)
        }
    }
}

/** The confirm a [HooklessRestart] asks for, while it asks. */
@Composable
internal fun HooklessRestartDialog(restart: HooklessRestart, onConfirm: () -> Unit) {
    val fresh = restart.asking?.fresh ?: return
    ConfirmDialog(
        title = stringResource(R.string.chat_restart_with_chat),
        text = stringResource(restartConfirmRes(fresh)),
        confirm = stringResource(R.string.restart_confirm_action),
        onConfirm = onConfirm,
        onDismiss = { restart.dismiss() },
        destructive = false,
    )
}

/**
 * The read-only footer's way out of read only: Restart with Chat where [offer]ed, the restart under
 * way, or why the core refused it.
 */
@Composable
internal fun HooklessRestartAction(phase: HintRestart, offer: Boolean, muted: Color, onRestart: () -> Unit) {
    val said = when (phase) {
        HintRestart.Running -> R.string.restart_running
        is HintRestart.Refused -> restartReasonRes(phase.code)
        HintRestart.Idle -> null
    }
    said?.let {
        Text(
            stringResource(it),
            style = ChatType.meta.copy(color = muted),
            modifier = Modifier.padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("chat:readonly:restart_state"),
        )
    }
    if (offer) {
        FilledTonalButton(onClick = onRestart, modifier = Modifier.padding(top = 8.dp).testTag("chat:readonly:restart")) {
            Text(stringResource(R.string.chat_restart_with_chat))
        }
    }
}
