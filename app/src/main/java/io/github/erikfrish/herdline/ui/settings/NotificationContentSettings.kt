package io.github.erikfrish.herdline.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.data.NotificationFields
import io.github.erikfrish.herdline.data.Settings
import io.github.erikfrish.herdline.data.SettingsStore
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.service.AttachedState
import io.github.erikfrish.herdline.service.ConnectionService
import io.github.erikfrish.herdline.service.NotificationCardPreview
import io.github.erikfrish.herdline.service.ResourceTexts
import io.github.erikfrish.herdline.service.attachedContent
import io.github.erikfrish.herdline.service.attachedTitle
import io.github.erikfrish.herdline.ui.components.Group
import io.github.erikfrish.herdline.ui.components.ItemRow
import io.github.erikfrish.herdline.ui.components.SectionHeader
import io.github.erikfrish.herdline.ui.glass.GlassButton

/** Finite controls and the same projection the foreground service posts. */
internal fun LazyListScope.notificationContentSettings(store: SettingsStore, settings: Settings) {
    item { SectionHeader(stringResource(R.string.notification_content)) }
    item {
        val active by ConnectionService.preview.collectAsState()
        val level = active?.level ?: settings.lockDetail
        Group {
            Text(stringResource(R.string.notification_content_help), Modifier.padding(18.dp), style = MaterialTheme.typography.bodySmall)
            val selected = settings.notificationFields
            val allowed = NotificationFields.allowed(level)
            NotificationFields.ALL.forEach { id ->
                val label = stringResource(fieldLabel(id))
                // One node per field: the row is the switch, named by its label, disabled while the lock detail
                // forbids it; the help says why and is never cut.
                ItemRow(
                    title = label,
                    detail = if (allowed) null else stringResource(R.string.notification_requires_full),
                    detailMaxLines = Int.MAX_VALUE,
                    modifier = Modifier
                        .toggleable(value = id in selected, enabled = allowed, role = Role.Switch, onValueChange = { store.update { it.copy(notificationFields = NotificationFields.toggle(it.notificationFields, id)) } })
                        .testTag("settings:notification:field:$id"),
                    trailing = { Switch(id in selected, onCheckedChange = null, enabled = allowed) },
                )
            }
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NotificationPreview(settings, active, level)
                PromotionDetails()
            }
            GlassButton(stringResource(R.string.notification_content_reset), onClick = { store.update { it.copy(notificationFields = NotificationFields.DEFAULT) } }, modifier = Modifier.padding(14.dp))
        }
    }
}

@Composable
private fun NotificationPreview(settings: Settings, active: NotificationCardPreview?, level: io.github.erikfrish.herdline.data.LockDetail) {
    val context = LocalContext.current
    if (settings.liveActivity) {
        Text(stringResource(R.string.live_activity_help), style = MaterialTheme.typography.bodySmall)
        return
    }
    // Labelled generic sample only; never personal data or a pretend live agent.
    val shown = active ?: NotificationCardPreview(1, "host", 2, 1, level, AttachedState.Connected)
    val attached = attachedContent(ResourceTexts(context), shown.nodes, shown.host, level, locked = true, settings.notificationFields, shown.agents, shown.needYou, shown.connection, attachedTitle(context, shown.connection)).main
    Column(Modifier.fillMaxWidth().testTag("settings:notification:preview")) {
        Text(stringResource(if (active == null) R.string.notification_preview_sample else R.string.notification_preview_actual), style = MaterialTheme.typography.labelMedium)
        Text(attached.title, style = MaterialTheme.typography.titleSmall)
        attached.text?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun PromotionDetails() {
    val context = LocalContext.current
    val notifications = (context.applicationContext as HerdlineApp).notifications
    var details by remember { mutableStateOf(notifications.promotionDetails()) }
    LifecycleResumeEffect(Unit) {
        details = notifications.promotionDetails()
        onPauseOrDispose { }
    }
    val yes = stringResource(R.string.notification_yes)
    val no = stringResource(R.string.notification_no)
    Text(
        if (details.allowed == null) stringResource(R.string.notification_promotion_unavailable) else stringResource(
            R.string.notification_promotion_details,
            if (details.requested) yes else no, if (details.allowed == true) yes else no,
            if (details.eligible == true) yes else no, if (details.shown == true) yes else no,
        ),
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.testTag("settings:notification:promotion"),
    )
}

private fun fieldLabel(id: String): Int = when (id) {
    "host" -> R.string.notification_field_host
    else -> R.string.notification_field_counts
}
