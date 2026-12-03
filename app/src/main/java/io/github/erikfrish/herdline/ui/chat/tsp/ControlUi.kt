package io.github.erikfrish.herdline.ui.chat.tsp

import androidx.compose.foundation.layout.RowScope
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
    if (usage) UsageDialog(usageFacts(models, context, entries)) { usage = false }
}

/**
 * The composer's bottom-row parts for any other agent: the model its last reply recorded and the session's
 * cost, read-only. Nothing to pick, so no chevron; a tap on the cost opens the usage sheet.
 */
@Composable
fun RowScope.ChatReadOnlyBar(entries: List<TranscriptEntry>?, c: TspColors) {
    val data = remember(entries) { entries?.let(::chatFooterData) }
    val cost = remember(entries) { sessionCostText(entries) }
    var usage by remember { mutableStateOf(false) }
    BarParts(
        modelName = data?.model?.takeIf { it.isNotBlank() }?.let { listOf(TspSpan(it, "accent")) },
        effort = null, rate = null, cost = cost, c = c,
        onModel = null, onEffort = null,
        onCost = if (cost != null) ({ usage = true }) else null,
    )
    if (usage) UsageDialog(usageFacts(null, null, entries)) { usage = false }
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

/** The context meter over the field, from the agent's own numbers; a tap opens the usage sheet. */
@Composable
fun OmpMeterOver(control: AgentControl, entries: List<TranscriptEntry>?, c: TspColors) {
    val context by control.context.collectAsState()
    val models by control.models.collectAsState()
    ContextMeterOver(context, models, entries, c)
}

/** The same meter from numbers an agent publishes in its transcript (Claude Code), with no control to ask. */
@Composable
fun ContextMeterOver(context: OmpContext?, models: OmpModels?, entries: List<TranscriptEntry>?, c: TspColors) {
    val meter = remember(context) { contextMeter(context) }
    var usage by remember { mutableStateOf(false) }
    if (meter != null) MeterLine(meter, c, onClick = { usage = true })
    if (usage) UsageDialog(usageFacts(models, context, entries)) { usage = false }
}
