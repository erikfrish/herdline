package io.github.erikfrish.herdline.ui.session

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.hex.HexModel
import io.github.erikfrish.herdline.core.hex.HexPhase
import io.github.erikfrish.herdline.core.hex.HexUi
import io.github.erikfrish.herdline.ui.components.AppSheet
import io.github.erikfrish.herdline.ui.components.CrookSpinner
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.theme.onColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

private const val HEX_BARS = 5
private const val HEX_FRAME_MS = 62L

/** The inline console for one Hex dictation: live bars and the clock while recording, a spinner while the host transcribes. */
@Composable
internal fun HexDictationBar(
    ui: HexUi,
    levelsFlow: () -> StateFlow<Float>,
    accent: Color,
    onSettings: () -> Unit,
    onCancel: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth().padding(top = 14.dp).testTag("hex:bar"), shape = RoundedCornerShape(28.dp), color = scheme.surfaceContainerHigh, contentColor = scheme.onSurface) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val failed = ui.phase == HexPhase.Error
            Row(Modifier.weight(1f).padding(start = 10.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                when (ui.phase) {
                    HexPhase.Recording -> {
                        HexBars(levelsFlow, accent)
                        Text("%02d:%02d".format(ui.elapsedSec / 60, ui.elapsedSec % 60), style = MaterialTheme.typography.titleSmall)
                    }
                    HexPhase.Transcribing -> {
                        CrookSpinner(Modifier.size(20.dp), accent)
                        Text(stringResource(R.string.hex_transcribing), style = MaterialTheme.typography.titleSmall)
                    }
                    else -> Text(
                        ui.error ?: stringResource(R.string.hex_no_speech),
                        style = MaterialTheme.typography.titleSmall,
                        color = scheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!failed) {
                RoundIconButton(Icons.Default.Settings, stringResource(R.string.hex_settings), scheme.secondaryContainer, scheme.onSecondaryContainer, "hex:settings", onSettings)
                RoundIconButton(Icons.Default.Close, stringResource(R.string.hex_cancel), scheme.secondaryContainer, scheme.onSecondaryContainer, "hex:cancel", onCancel)
                RoundIconButton(
                    Icons.Default.Check, stringResource(R.string.hex_done), accent, onColor(accent), "hex:done",
                    onDone, enabled = ui.phase == HexPhase.Recording,
                )
            }
        }
    }
}

@Composable
private fun RoundIconButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, fill: Color, ink: Color, tag: String, onClick: () -> Unit, enabled: Boolean = true) {
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(if (enabled) fill else fill.copy(alpha = 0.38f))
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = ink, modifier = Modifier.size(22.dp))
    }
}

/** Five bars that follow the mic level; still when motion is off. */
@Composable
private fun HexBars(levelsFlow: () -> StateFlow<Float>, color: Color) {
    val motion = motionAllowed()
    val flow = levelsFlow()
    val level by flow.collectAsState()
    val ring = remember { FloatArray(HEX_BARS) }
    var tick by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(motion, flow) {
        if (!motion) return@LaunchedEffect
        while (true) {
            delay(HEX_FRAME_MS)
            System.arraycopy(ring, 1, ring, 0, HEX_BARS - 1)
            ring[HEX_BARS - 1] = flow.value
            tick += 1f
        }
    }
    val still = level
    Canvas(Modifier.size(width = 36.dp, height = 24.dp).clearAndSetSemantics { }) {
        tick.let { }
        val bar = 4.dp.toPx()
        val pitch = size.width / HEX_BARS
        for (i in 0 until HEX_BARS) {
            val v = if (motion) ring[i] else still
            val h = (size.height * (0.15f + 0.85f * v)).coerceAtMost(size.height)
            drawRoundRect(color, Offset(i * pitch + (pitch - bar) / 2, (size.height - h) / 2), Size(bar, h), CornerRadius(bar / 2))
        }
    }
}

/** Setup for the host's Hex: install it when missing, else pick (and download) the model it transcribes with. */
@Composable
internal fun HexDictationSheet(
    ui: HexUi,
    accent: Color,
    onInstall: () -> Unit,
    onSelect: (HexModel) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    AppSheet(title = stringResource(R.string.hex_models_title), onDismiss = onDismiss, closeTag = "hex:sheet:close") {
        val status = ui.status
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).testTag("hex:sheet"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                status == null && ui.loadingStatus -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CrookSpinner(Modifier.size(20.dp), accent)
                    Text(stringResource(R.string.hex_checking))
                }
                status == null -> ui.installError?.let { Text(it, color = scheme.error, style = MaterialTheme.typography.bodyMedium) }
                !status.installed -> {
                    val os = when (status.os) {
                        "linux" -> stringResource(R.string.hex_os_linux)
                        "macos" -> stringResource(R.string.hex_os_macos)
                        else -> stringResource(R.string.hex_os_other)
                    }
                    Text(stringResource(R.string.hex_not_installed, os))
                    val canInstall = status.os == "linux" || (status.os == "macos" && status.hasBrew)
                    if (canInstall) {
                        Button(onClick = onInstall, enabled = !ui.installingHex, modifier = Modifier.heightIn(min = 48.dp).testTag("hex:install")) {
                            if (ui.installingHex) {
                                CrookSpinner(Modifier.size(18.dp), onColor(accent))
                                Text(stringResource(R.string.hex_installing), Modifier.padding(start = 8.dp))
                            } else Text(stringResource(R.string.hex_install))
                        }
                    } else {
                        Text(stringResource(if (status.os == "macos") R.string.hex_no_brew else R.string.hex_install_unsupported), color = scheme.onSurfaceVariant)
                    }
                    ui.installError?.let { Text(it, color = scheme.error, style = MaterialTheme.typography.bodySmall, maxLines = 12, overflow = TextOverflow.Ellipsis) }
                }
                else -> {
                    val selected = status.models.firstOrNull { it.selected }?.name ?: status.selectedModel.orEmpty()
                    Text(stringResource(R.string.hex_version_model, status.version.orEmpty(), selected), color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    ui.installError?.let { Text(it, color = scheme.error, style = MaterialTheme.typography.bodySmall) }
                    val ordered = status.models.sortedByDescending { it.installed }
                    LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(ordered, key = { it.id }) { m -> HexModelRow(m, busy = ui.busyModelId == m.id, enabled = ui.busyModelId == null, accent = accent, onClick = { onSelect(m) }) }
                    }
                }
            }
        }
    }
}

@Composable
private fun HexModelRow(model: HexModel, busy: Boolean, enabled: Boolean, accent: Color, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(enabled = enabled && !model.selected, role = Role.Button, onClick = onClick)
            .testTag("hex:model:${model.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(model.name, style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.hex_model_meta, model.size, model.languages),
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurfaceVariant,
            )
        }
        when {
            busy -> CrookSpinner(Modifier.size(20.dp), accent)
            model.selected -> Icon(Icons.Default.Check, stringResource(R.string.hex_selected), tint = accent)
            !model.installed -> Text(stringResource(R.string.hex_download), style = MaterialTheme.typography.labelLarge, color = accent)
        }
    }
}
