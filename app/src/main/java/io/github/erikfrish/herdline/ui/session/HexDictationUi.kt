package io.github.erikfrish.herdline.ui.session

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.hex.HexErrorKind
import io.github.erikfrish.herdline.core.hex.HexModel
import io.github.erikfrish.herdline.core.hex.HexPhase
import io.github.erikfrish.herdline.core.hex.HexUi
import io.github.erikfrish.herdline.ui.chat.chatColors
import io.github.erikfrish.herdline.ui.components.AppSheet
import io.github.erikfrish.herdline.ui.components.CrookSpinner
import io.github.erikfrish.herdline.ui.components.Press
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.components.pressScale
import io.github.erikfrish.herdline.ui.theme.onColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

private const val HEX_BARS = 32
private const val HEX_FRAME_MS = 62L

/**
 * The inline console for one Hex dictation, in [LiveVoiceBar]'s shape: Checking and Transcribing show a spinner and Cancel,
 * Recording the live bars with the clock, Cancel and Done, and a failure stays until it is retried or closed.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HexDictationBar(
    ui: HexUi,
    levelsFlow: () -> StateFlow<Float>,
    accent: Color,
    onCancel: () -> Unit,
    onDone: () -> Unit,
    onRetry: () -> Unit,
    onModels: () -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
    /** Where the text can land: the chat and each open form field. Chips show while more than one is open. */
    targets: List<HexTarget> = emptyList(),
    selectedTargetId: String? = null,
    onSelectTarget: (String) -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    Surface(
        modifier.fillMaxWidth().testTag("hex:bar"),
        shape = RoundedCornerShape(24.dp),
        color = scheme.surfaceContainerHigh,
        contentColor = scheme.onSurface,
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.4f)),
    ) {
      Column {
        if (ui.phase != HexPhase.Error) HexTargetRow(targets, selectedTargetId, accent, onSelectTarget)
        Box(Modifier.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
            when (ui.phase) {
                HexPhase.Error -> {
                    val message = when (ui.errorKind) {
                        HexErrorKind.NoSpeech -> stringResource(R.string.hex_no_speech)
                        HexErrorKind.PermissionDenied -> stringResource(R.string.hex_err_permission)
                        HexErrorKind.MissingHex -> stringResource(R.string.hex_err_missing)
                        HexErrorKind.Generic -> ui.error ?: stringResource(R.string.hex_err_generic)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            message,
                            style = MaterialTheme.typography.titleSmall,
                            color = scheme.error,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive },
                        )
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val link = chatColors(accent).accentText
                            if (ui.errorKind == HexErrorKind.PermissionDenied) {
                                TextButton(
                                    onClick = {
                                        context.startActivity(
                                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("hex:settings"),
                                ) { Text(stringResource(R.string.hex_open_settings), color = link) }
                            } else {
                                TextButton(onClick = onRetry, Modifier.heightIn(min = 48.dp).testTag("hex:retry")) { Text(stringResource(R.string.hex_retry), color = link) }
                                TextButton(onClick = onModels, Modifier.heightIn(min = 48.dp).testTag("hex:models")) { Text(stringResource(R.string.hex_models_action), color = link) }
                            }
                            TextButton(onClick = onDismissError, Modifier.heightIn(min = 48.dp).testTag("hex:dismiss")) { Text(stringResource(R.string.close), color = scheme.onSurface) }
                        }
                    }
                }
                HexPhase.Recording -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RoundIconButton(Icons.Default.Close, stringResource(R.string.hex_cancel), scheme.surfaceContainerHighest, scheme.onSurface, "hex:cancel", onCancel)
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.hex_dictating), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "%02d:%02d".format(ui.elapsedSec / 60, ui.elapsedSec % 60),
                                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                                modifier = Modifier.testTag("hex:timer"),
                            )
                        }
                        HexWave(levelsFlow, accent)
                    }
                    RoundIconButton(Icons.Default.Settings, stringResource(R.string.hex_models_action), scheme.surfaceContainerHighest, scheme.onSurface, "hex:models", onModels)
                    RoundIconButton(Icons.Default.Check, stringResource(R.string.hex_done), accent, onColor(accent), "hex:done", onDone)
                }
                else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CrookSpinner(Modifier.size(20.dp), accent)
                    Text(
                        stringResource(if (ui.phase == HexPhase.Transcribing) R.string.hex_transcribing else R.string.hex_checking_bar),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    TextButton(onClick = onCancel, Modifier.heightIn(min = 48.dp).testTag("hex:cancel")) {
                        Text(stringResource(R.string.hex_cancel_short), color = scheme.onSurface)
                    }
                }
            }
        }
      }
    }
}

/**
 * Where the dictated text will land: a chip per open target while there is a choice (tapping one moves the
 * destination, also mid-recording), or just "→ name" when the text goes to a form field and nothing else is open.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HexTargetRow(targets: List<HexTarget>, selectedId: String?, accent: Color, onSelect: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ink = chatColors(accent).accentText
    if (targets.size > 1) {
        // The chat first, then the fields in the order they opened.
        val ordered = targets.sortedBy { it.id != HEX_COMPOSER_TARGET }
        FlowRow(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp).testTag("hex:targets"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ordered.forEach { target ->
                val on = target.id == selectedId
                // A 36 dp chip inside a 48 dp touch target.
                Box(
                    Modifier
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.RadioButton, onClickLabel = stringResource(R.string.hex_dictate_into, target.label)) { onSelect(target.id) }
                        .semantics { selected = on }
                        .testTag("hex:target:${target.id}"),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        Modifier
                            .height(36.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (on) accent.copy(alpha = 0.18f) else scheme.surfaceContainerHighest)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (on) Icon(Icons.Default.Check, null, tint = ink, modifier = Modifier.size(16.dp))
                        Text(
                            stringResource(R.string.hex_target_to, target.label),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (on) ink else scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 160.dp),
                        )
                    }
                }
            }
        }
    } else targets.firstOrNull { it.id == selectedId && it.id != HEX_COMPOSER_TARGET }?.let { target ->
        Text(
            stringResource(R.string.hex_target_to, target.label),
            style = MaterialTheme.typography.labelLarge,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp).testTag("hex:target"),
        )
    }
}

@Composable
private fun RoundIconButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, fill: Color, ink: Color, tag: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier
            .pressScale(source, Press.Button)
            .size(48.dp)
            .clip(CircleShape)
            .background(fill)
            .clickable(interactionSource = source, indication = LocalIndication.current, role = Role.Button, onClickLabel = label, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = ink, modifier = Modifier.size(22.dp))
    }
}

/** Bars that scroll with the mic level; a still arch scaled by the level when motion is off. */
@Composable
private fun HexWave(levelsFlow: () -> StateFlow<Float>, color: Color) {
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
    val idle = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
    Canvas(Modifier.fillMaxWidth().height(20.dp).clearAndSetSemantics { }) {
        tick.let { }
        val bar = 3.dp.toPx()
        val n = minOf(HEX_BARS, (size.width / 6.dp.toPx()).toInt()).coerceAtLeast(1)
        val pitch = size.width / n
        for (i in 0 until n) {
            val amp = if (motion) ring[HEX_BARS - n + i] else level * (0.35f + 0.65f * kotlin.math.sin(Math.PI.toFloat() * (i + 0.5f) / n))
            val h = bar + (size.height - bar) * amp.coerceIn(0f, 1f)
            drawRoundRect(if (amp > 0.01f) color else idle, Offset(i * pitch + (pitch - bar) / 2f, (size.height - h) / 2f), Size(bar, h), CornerRadius(bar / 2f))
        }
    }
}

/** Voice dictation on the host: what Hex is and what installing it runs, or the speech model it transcribes with. */
@Composable
internal fun HexDictationSheet(
    hostName: String,
    ui: HexUi,
    accent: Color,
    onInstall: () -> Unit,
    onSelect: (String) -> Unit,
    onRetryStatus: () -> Unit,
    onStartDictation: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val status = ui.status
    val title = if (status?.installed == true) R.string.hex_sheet_title else R.string.hex_sheet_title_setup
    AppSheet(title = stringResource(title), onDismiss = onDismiss, closeTag = "hex:sheet:close") {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).testTag("hex:sheet"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                ui.loadingStatus && status == null -> Box(Modifier.fillMaxWidth().heightIn(min = 96.dp), contentAlignment = Alignment.Center) {
                    CrookSpinner(Modifier.size(28.dp), accent)
                }
                ui.statusError != null || status == null -> {
                    Text(ui.statusError ?: stringResource(R.string.hex_status_failed), color = scheme.error, style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = onRetryStatus, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("hex:status_retry")) { Text(stringResource(R.string.hex_retry)) }
                }
                !status.installed -> Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.hex_intro, hostName), style = MaterialTheme.typography.bodyMedium)
                    val command = when {
                        status.os == "linux" -> "curl -fsSL https://anoma.ly/hex/install-linux.sh | sh"
                        status.os == "macos" && status.hasBrew -> "brew install --cask hex"
                        else -> null
                    }
                    if (command != null) {
                        Text(stringResource(R.string.hex_will_run), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = scheme.surfaceContainerHighest) {
                            Text(command, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                        }
                        Button(onClick = onInstall, enabled = !ui.installingHex, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("hex:install")) {
                            if (ui.installingHex) {
                                CrookSpinner(Modifier.size(18.dp), onColor(accent))
                                Text(stringResource(R.string.hex_installing), Modifier.padding(start = 8.dp))
                            } else Text(stringResource(R.string.hex_install_on, hostName))
                        }
                    } else {
                        Text(stringResource(if (status.os == "macos") R.string.hex_no_brew else R.string.hex_install_unsupported), color = scheme.onSurfaceVariant)
                    }
                    ui.installError?.let { Text(it, color = scheme.error, style = MaterialTheme.typography.bodySmall) }
                }
                else -> {
                    Text(stringResource(R.string.hex_version_host, status.version.orEmpty(), hostName), color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    if (ui.justInstalled) {
                        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = accent.copy(alpha = 0.12f)) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.hex_just_installed), style = MaterialTheme.typography.titleSmall)
                                Button(
                                    onClick = { onDismiss(); onStartDictation() },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("hex:start"),
                                ) { Text(stringResource(R.string.hex_start)) }
                            }
                        }
                    }
                    ui.installError?.let { Text(it, color = scheme.error, style = MaterialTheme.typography.bodySmall) }
                    val ordered = status.models.sortedByDescending { it.installed }
                    LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(ordered, key = { it.id }) { m ->
                            HexModelRow(m, busy = ui.busyModelId == m.id, enabled = ui.busyModelId == null, accent = accent, onClick = { onSelect(m.id) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HexModelRow(model: HexModel, busy: Boolean, enabled: Boolean, accent: Color, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val stacked = LocalDensity.current.fontScale >= 1.3f
    val pill: @Composable () -> Unit = { HexModelPill(model, busy, accent) }
    Row(
        Modifier
            .fillMaxWidth()
            .pressScale(source, Press.Button)
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (model.selected) accent.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(interactionSource = source, indication = LocalIndication.current, enabled = enabled && !model.selected && !busy, role = Role.Button, onClick = onClick)
            .semantics { selected = model.selected }
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("hex:model:${model.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(model.name, style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.hex_model_meta, model.size, model.languages),
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurfaceVariant,
            )
            if (stacked) Box(Modifier.padding(top = 4.dp)) { pill() }
        }
        if (!stacked) pill()
    }
}

@Composable
private fun HexModelPill(model: HexModel, busy: Boolean, accent: Color) {
    val ink = chatColors(accent).accentText
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        when {
            busy -> {
                CrookSpinner(Modifier.size(18.dp), accent)
                Text(stringResource(if (model.installed) R.string.hex_applying else R.string.hex_downloading), style = MaterialTheme.typography.labelLarge, color = ink)
            }
            model.selected -> {
                Icon(Icons.Default.Check, null, tint = ink, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.hex_active), style = MaterialTheme.typography.labelLarge, color = ink)
            }
            model.installed -> Text(stringResource(R.string.hex_select), style = MaterialTheme.typography.labelLarge, color = ink)
            else -> Text(stringResource(R.string.hex_download), style = MaterialTheme.typography.labelLarge, color = ink)
        }
    }
}
