package io.github.erikfrish.herdline.ui.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.ui.components.PasswordsDialog
import kotlinx.coroutines.CoroutineScope

/** The session's ⋮ menu and the dialogs it and the screen open: a confirmation or form, and the passwords one. */
internal class SessionDialogs {
    var menu by mutableStateOf(false)
    var search by mutableStateOf(false)
    var attachments by mutableStateOf(false)
    var prompt by mutableStateOf<Prompt?>(null)
    var askPasswords by mutableStateOf<List<Node>?>(null)
        private set

    // The host whose device key was rejected when the password dialog opened for it, so the dialog says why.
    var askKeyRejectedBy by mutableStateOf<String?>(null)
        private set

    // Set while the passwords dialog collects sign-ins for a job on the host: Herdr's setup or a server start.
    var jobAfterPasswords by mutableStateOf<HostJob?>(null)
        private set

    /**
     * Asks the [needed] passwords first, for [job] when one is given (else a reconnect). True when none
     * is needed, so the caller goes on at once.
     */
    fun askIfNeeded(needed: List<Node>, job: HostJob? = null): Boolean {
        if (needed.isEmpty()) return true
        if (job != null) jobAfterPasswords = job
        askPasswords = needed
        return false
    }

    /** [hops]' passwords, after [rejectedBy]'s device key was rejected (null: say no reason). */
    fun askAfterRejection(hops: List<Node>, rejectedBy: String?) {
        askKeyRejectedBy = rejectedBy
        askPasswords = hops
    }

    /** The dialog's Connect: it closes, and names the job the passwords were for (null: a reconnect). */
    fun passwordsGiven(): HostJob? {
        askPasswords = null
        askKeyRejectedBy = null
        val job = jobAfterPasswords
        jobAfterPasswords = null
        return job
    }

    fun passwordsDismissed() {
        askPasswords = null
        askKeyRejectedBy = null
        jobAfterPasswords = null
    }
}

/**
 * [dialogs]' prompt and passwords dialogs. [onPasswords] runs what the passwords were given for
 * (a job, or a reconnect when null); [onPasswordsClosed] hears a cancel.
 */
@Composable
internal fun SessionDialogsHost(
    dialogs: SessionDialogs,
    connection: Connection,
    outlives: CoroutineScope,
    onDisconnect: () -> Unit,
    onCreated: (Connection.CreatedTab, String?) -> Unit,
    onPasswords: (job: HostJob?, secrets: Map<String, String>, remember: Boolean) -> Unit,
    onPasswordsClosed: () -> Unit,
) {
    dialogs.prompt?.let { current ->
        PromptDialog(
            current, connection,
            onDisconnect = onDisconnect,
            outlives = outlives,
            onCreated = onCreated,
            onDone = { dialogs.prompt = null },
        )
    }
    dialogs.askPasswords?.let { hops ->
        PasswordsDialog(
            hops = hops,
            reason = dialogs.askKeyRejectedBy?.let { stringResource(R.string.key_rejected_fallback_text, it) },
            onConnect = { secrets, remember -> onPasswords(dialogs.passwordsGiven(), secrets, remember) },
            onDismiss = {
                onPasswordsClosed()
                dialogs.passwordsDismissed()
            },
        )
    }
}
