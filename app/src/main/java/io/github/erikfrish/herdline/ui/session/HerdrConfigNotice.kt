package io.github.erikfrish.herdline.ui.session

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.HerdrConfigNotice
import io.github.erikfrish.herdline.core.HerdrConfigPending
import io.github.erikfrish.herdline.core.HerdrConfigUndo
import io.github.erikfrish.herdline.data.HerdrConfigSeen

/**
 * Tells, once per change, that Herdline edited the host's Herdr config.toml
 * (one tap undoes it), or which lines the user must add when Herdline may
 * not edit it (one tap copies them).
 */
@Composable
internal fun HerdrConfigNoticeEffect(connection: Connection, nodeId: String, snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val seen = remember { HerdrConfigSeen(context.applicationContext) }
    val pending by HerdrConfigPending.byNode.collectAsState()
    val notice = pending[nodeId]
    val live by rememberUpdatedState(connection)
    // Keyed on the notice, not the Connection: a reconnect to the same host at start-up keeps a showing one.
    // The notice leaves the pending store last, so clearing it never cancels this effect's own follow-up.
    LaunchedEffect(nodeId, notice) {
        val shown = notice ?: return@LaunchedEffect
        when (shown) {
            is HerdrConfigNotice.Changed -> {
                val answer = seen.tell(nodeId, shown.id) {
                    snackbar.showSnackbar(
                        context.getString(R.string.herdr_config_changed),
                        actionLabel = context.getString(R.string.herdr_config_undo),
                        withDismissAction = true,
                        duration = SnackbarDuration.Long,
                    )
                }
                if (answer == SnackbarResult.ActionPerformed) {
                    snackbar.showSnackbar(undoText(context, live.undoHerdrConfig(shown)), duration = SnackbarDuration.Long)
                }
            }
            // Shown until the user answers, or the host's config has the lines: a Settled then takes it out of
            // the pending store, which cancels this effect and with it the snackbar.
            is HerdrConfigNotice.Needed -> {
                val text = shown.section?.let { context.getString(R.string.herdr_config_needed_section, it, shown.lines) }
                    ?: context.getString(R.string.herdr_config_needed, shown.lines)
                val answer = seen.tell(nodeId, shown.id) {
                    snackbar.showSnackbar(
                        text,
                        actionLabel = context.getString(R.string.copy),
                        withDismissAction = true,
                        duration = SnackbarDuration.Indefinite,
                    )
                }
                if (answer == SnackbarResult.ActionPerformed) {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("config.toml", shown.lines))
                    snackbar.showSnackbar(context.getString(R.string.herdr_config_lines_copied))
                }
            }
            // Never held as pending (see HerdrConfigPending.put).
            HerdrConfigNotice.Settled -> {}
        }
        HerdrConfigPending.told(nodeId, shown)
    }
}

private fun undoText(context: android.content.Context, outcome: HerdrConfigUndo): String = when (outcome) {
    HerdrConfigUndo.Restored -> context.getString(R.string.herdr_config_restored)
    HerdrConfigUndo.RestoredNotReloaded -> context.getString(R.string.herdr_config_restored_not_reloaded)
    is HerdrConfigUndo.ChangedSince -> outcome.backup?.let { context.getString(R.string.herdr_config_changed_since_backup, it) }
        ?: context.getString(R.string.herdr_config_changed_since)
    HerdrConfigUndo.NoBackup -> context.getString(R.string.herdr_config_no_backup)
    HerdrConfigUndo.Failed -> context.getString(R.string.herdr_config_undo_failed)
}
