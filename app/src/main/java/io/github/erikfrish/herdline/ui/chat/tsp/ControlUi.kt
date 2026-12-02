package io.github.erikfrish.herdline.ui.chat.tsp

import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.github.erikfrish.herdline.core.OmpControl
import io.github.erikfrish.herdline.core.OmpModels
import kotlinx.coroutines.launch

/** The model picker of an ordinary OMP: its own list in the omp-native sheet, a pick sets the model. */
@Composable
fun OmpModelSheet(control: OmpControl, c: TspColors, onDismiss: () -> Unit) {
    val models by control.models.collectAsState()
    val all = models ?: return
    var query by remember { mutableStateOf("") }
    var scope by remember { mutableStateOf<String?>(null) }
    val picker = remember(all, query, scope) { modelPicker(all, query, scope) }
    val rs = rememberCoroutineScope()
    PickerSheet(
        picker, c,
        onQuery = { _, new -> query = new },
        onScope = { scope = it },
        onTab = {},
        onAction = {},
        onPick = { key ->
            all.items.firstOrNull { it.key == key }?.let { m -> rs.launch { control.setModel(m) } }
            onDismiss()
        },
        onDismiss = onDismiss,
    )
}

/** The composer's bottom-row parts from OMP's own model and thinking level. */
@Composable
fun RowScope.OmpControlBar(models: OmpModels?, cost: String?, c: TspColors, onModel: () -> Unit, onEffort: () -> Unit) {
    BarParts(
        modelName = modelChipSpans(models),
        effort = models?.takeIf { it.levels.isNotEmpty() }?.let { it.thinking ?: "off" },
        rate = null,
        cost = cost,
        c = c,
        onModel = onModel,
        onEffort = onEffort,
        onCost = null,
    )
}

/** The slash list over the field while a `/word` is typed. */
@Composable
fun OmpSlashOver(control: OmpControl, c: TspColors) {
    val typed by control.typed.collectAsState()
    val commands by control.commands.collectAsState()
    val slash = remember(typed, commands) { slashCompletion(typed, commands) }
    if (slash != null) CompletionCard(slash, c) { control.inserts.tryEmit(slashInsert(it)) }
}

/** The context meter over the field, from OMP's own numbers. */
@Composable
fun OmpMeterOver(control: OmpControl, c: TspColors) {
    val context by control.context.collectAsState()
    val meter = remember(context) { contextMeter(context) }
    if (meter != null) MeterLine(meter, c)
}
