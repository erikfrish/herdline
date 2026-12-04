package io.github.erikfrish.herdline.ui.chat.tsp

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.data.ModelNames
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.erikfrish.herdline.core.AgentControl
import io.github.erikfrish.herdline.core.HostFiles
import io.github.erikfrish.herdline.core.OmpContext
import io.github.erikfrish.herdline.core.OmpControl
import io.github.erikfrish.herdline.core.OmpModels
import io.github.erikfrish.herdline.core.TranscriptEntry
import io.github.erikfrish.herdline.core.tsp.TspSpan
import io.github.erikfrish.herdline.ui.chat.UsageDialog
import io.github.erikfrish.herdline.ui.chat.chatFooterData
import io.github.erikfrish.herdline.ui.chat.sessionCostText
import io.github.erikfrish.herdline.ui.chat.usageFacts

/** The model picker of any agent with model controls: its own list in the omp-native sheet, a pick sets the model. */
@Composable
fun OmpModelSheet(control: AgentControl, c: TspColors, onDismiss: () -> Unit) {
    val models by control.models.collectAsState()
    val all = models ?: return
    var query by remember { mutableStateOf("") }
    var scope by remember { mutableStateOf<String?>(null) }
    val picker = remember(all, query, scope) { modelPicker(all, query, scope) }
    PickerSheet(
        picker, c,
        onQuery = { _, new -> query = new },
        onScope = { scope = it },
        onTab = {},
        onAction = {},
        onPick = { key ->
            all.items.firstOrNull { it.key == key }?.let(control::pick)
            onDismiss()
        },
        onDismiss = onDismiss,
    )
}

/**
 * The composer's bottom-row parts from the agent's own model and effort; the cost is the session's from
 * the loaded [entries], and a tap on it opens the usage sheet.
 */
@Composable
fun RowScope.OmpControlBar(control: AgentControl, models: OmpModels?, entries: List<TranscriptEntry>?, c: TspColors, onModel: () -> Unit, onEffort: () -> Unit) {
    val context by control.context.collectAsState()
    val cost = remember(entries) { sessionCostText(entries) }
    var usage by remember { mutableStateOf(false) }
    // The names seen while the agent answers, so the same chip reads the same when it cannot be reached.
    val names = ModelNames.get(LocalContext.current)
    LaunchedEffect(models) { names.remember(modelDisplayNames(models)) }
    BarParts(
        modelName = modelChipSpans(models),
        effort = models?.takeIf { it.levels.isNotEmpty() }?.let { it.thinking ?: "off" },
        rate = null,
        cost = cost,
        c = c,
        onModel = onModel,
        onEffort = onEffort,
        onCost = if (cost != null) ({ usage = true }) else null,
    )
    ContextMeterChip(context, c) { usage = true }
    if (usage) UsageDialog(usageFacts(models, context, entries)) { usage = false }
}

/**
 * The composer's bottom-row parts for any other agent: the model its last reply recorded and the session's
 * cost, read-only. Nothing to pick, so no chevron; a tap on the cost opens the usage sheet.
 */
@Composable
fun RowScope.ChatReadOnlyBar(entries: List<TranscriptEntry>?, context: OmpContext?, c: TspColors) {
    val data = remember(entries) { entries?.let(::chatFooterData) }
    val cost = remember(entries) { sessionCostText(entries) }
    var usage by remember { mutableStateOf(false) }
    val names = ModelNames.get(LocalContext.current)
    BarParts(
        modelName = data?.model?.takeIf { it.isNotBlank() }?.let { recordedModelSpans(it, names.nameOf(it)) },
        effort = null, rate = null, cost = cost, c = c,
        onModel = null, onEffort = null,
        onCost = if (cost != null) ({ usage = true }) else null,
    )
    ContextMeterChip(context, c) { usage = true }
    if (usage) UsageDialog(usageFacts(null, context, entries)) { usage = false }
}

/** The slash list over the field while a `/word` is typed. */
@Composable
fun OmpSlashOver(control: OmpControl, c: TspColors) {
    val field = control.field()
    val typed by field.typed.collectAsState()
    val commands by control.commands.collectAsState()
    val slash = remember(typed, commands) { slashCompletion(typed, commands) }
    if (slash != null) CompletionCard(slash, c) { field.inserts.tryEmit(slashInsert(it)) }
}

/** The file list over the field while an `@word` is typed: the host's files under [cwd], read once per 30 s. */
@Composable
fun OmpFileOver(control: OmpControl, files: HostFiles, cwd: String?, c: TspColors) {
    val field = control.field()
    val typed by field.typed.collectAsState()
    val cursor by field.cursor.collectAsState()
    val word = remember(typed, cursor) { mentionWord(typed, cursor) }
    var listed by remember(cwd) { mutableStateOf<List<String>>(emptyList()) }
    val active = word != null && cwd != null
    LaunchedEffect(cwd, active) { if (active && cwd != null) listed = files.list(cwd) }
    val completion = remember(word?.prefix, listed) { word?.let { mentionCompletion(it.prefix, listed) } }
    if (completion != null && word != null) CompletionCard(completion, c) { field.edits.tryEmit(mentionEdit(typed, word, cursor, it)) }
}

/**
 * The context meter as one label, "5% of 200K", after a small ring: it sits in the composer's bottom row,
 * and a tap opens the usage sheet. Nothing when the agent has not published its numbers.
 */
@Composable
fun ContextMeterChip(context: OmpContext?, c: TspColors, onClick: () -> Unit) {
    val meter = remember(context) { contextMeter(context) } ?: return
    val color = c.tone(meter.tone) ?: c.accent
    val label = if (meter.total.isEmpty()) meter.label else stringResource(R.string.chat_context_meter, meter.label, meter.total)
    Row(
        Modifier.heightIn(min = 32.dp).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp).testTag("tsp:meter"),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(16.dp)) {
            val stroke = 2.dp.toPx()
            val inset = stroke / 2
            val arc = Size(size.width - stroke, size.height - stroke)
            drawArc(c.hover, 0f, 360f, false, androidx.compose.ui.geometry.Offset(inset, inset), arc, style = Stroke(stroke))
            drawArc(color, -90f, 360f * meter.value, false, androidx.compose.ui.geometry.Offset(inset, inset), arc, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Text(label, color = c.muted, fontSize = 12.sp, maxLines = 1, softWrap = false)
    }
}
