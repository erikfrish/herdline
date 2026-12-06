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
import androidx.compose.ui.platform.LocalContext
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.HerdrConfigNotice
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
    val notice by connection.herdrConfig.collectAsState()
    LaunchedEffect(notice) {
        val shown = notice ?: return@LaunchedEffect
        if (!seen.firstTime(nodeId, shown.id)) return@LaunchedEffect
        when (shown) {
            is HerdrConfigNotice.Changed -> {
                val answer = snackbar.showSnackbar(
                    context.getString(R.string.herdr_config_changed),
                    actionLabel = context.getString(R.string.herdr_config_undo),
                    withDismissAction = true,
                    duration = SnackbarDuration.Long,
                )
                if (answer == SnackbarResult.ActionPerformed) {
                    snackbar.showSnackbar(context.getString(undoText(connection.undoHerdrConfig(shown))), duration = SnackbarDuration.Long)
                }
            }
            is HerdrConfigNotice.Needed -> {
                val text = shown.section?.let { context.getString(R.string.herdr_config_needed_section, it, shown.lines) }
                    ?: context.getString(R.string.herdr_config_needed, shown.lines)
                val answer = snackbar.showSnackbar(
                    text,
                    actionLabel = context.getString(R.string.copy),
                    withDismissAction = true,
                    duration = SnackbarDuration.Indefinite,
                )
                if (answer == SnackbarResult.ActionPerformed) {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("config.toml", shown.lines))
                    snackbar.showSnackbar(context.getString(R.string.herdr_config_lines_copied))
                }
            }
        }
    }
}

private fun undoText(outcome: HerdrConfigUndo): Int = when (outcome) {
    HerdrConfigUndo.Restored -> R.string.herdr_config_restored
    HerdrConfigUndo.RestoredNotReloaded -> R.string.herdr_config_restored_not_reloaded
    HerdrConfigUndo.ChangedSince -> R.string.herdr_config_changed_since
    HerdrConfigUndo.NoBackup -> R.string.herdr_config_no_backup
    HerdrConfigUndo.Failed -> R.string.herdr_config_undo_failed
}
