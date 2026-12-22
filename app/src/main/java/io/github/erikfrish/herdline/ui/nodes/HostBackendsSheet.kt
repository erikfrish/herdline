package io.github.erikfrish.herdline.ui.nodes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.data.Backend
import io.github.erikfrish.herdline.data.DiscoveredBackend
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.ui.components.AppSheet
@Composable
fun HostBackendsSheet(
    source: Node,
    offered: List<DiscoveredBackend>,
    onAdd: (List<DiscoveredBackend>, Boolean) -> Unit,
    onSkip: (List<DiscoveredBackend>) -> Unit,
    onDismissTemporary: () -> Unit = {},
) {
    val hasRunning = offered.any { it.running }
    var checked by rememberSaveable(source.id, offered) {
        mutableStateOf(offered.filter { if (hasRunning) it.running else it.installed }.map { it.backend.key })
    }
    var connect by rememberSaveable(source.id, offered) { mutableStateOf(true) }
    val canConnect = offered.any { it.running && it.backend.key in checked }
    AppSheet(title = stringResource(R.string.discover_title, source.address), onDismiss = onDismissTemporary) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.discover_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            offered.forEach { item ->
                val key = item.backend.key
                val label = when (item.backend) {
                    Backend.Herdr -> R.string.backend_herdr
                    Backend.HerdrCore -> R.string.backend_herdr_core
                    Backend.Tern -> R.string.backend_tern
                    Backend.OpenCode -> R.string.backend_opencode
                    Backend.T3Code -> R.string.backend_t3code
                    Backend.Orca -> R.string.backend_orca
                }
                DiscoveryRow(
                    label = stringResource(label),
                    checked = key in checked,
                    modifier = Modifier.testTag("discover:$key"),
                    onChange = { checked = if (it) checked + key else checked - key },
                ) {
                    val colors = MaterialTheme.colorScheme
                    Surface(
                        shape = CircleShape,
                        color = if (item.running) colors.primaryContainer else colors.surfaceVariant,
                        contentColor = if (item.running) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    ) {
                        Text(
                            stringResource(if (item.running) R.string.discover_running else R.string.discover_installed),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
            if (hasRunning) {
                DiscoveryRow(
                    label = stringResource(R.string.discover_connect),
                    checked = canConnect && connect,
                    enabled = canConnect,
                    onChange = { connect = it },
                )
            }
            Button(
                onClick = { onAdd(offered.filter { it.backend.key in checked }, canConnect && connect) },
                enabled = checked.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().testTag("discover:add"),
            ) { Text(stringResource(R.string.discover_add, checked.size)) }
            TextButton(onClick = onDismissTemporary, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.discover_skip))
            }
            TextButton(onClick = { onSkip(offered) }, modifier = Modifier.fillMaxWidth().testTag("discover:skip")) {
                Text(stringResource(R.string.discover_dont_suggest_again))
            }
        }
    }
}

@Composable
private fun DiscoveryRow(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        trailing()
    }
}
