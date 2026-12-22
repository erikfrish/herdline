package io.github.erikfrish.herdline.ui.chat.tsp

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import io.github.erikfrish.herdline.core.AgentControl
import io.github.erikfrish.herdline.core.HostFiles
import io.github.erikfrish.herdline.core.OmpContext
import io.github.erikfrish.herdline.core.OmpControl
import io.github.erikfrish.herdline.core.OmpModels
import io.github.erikfrish.herdline.core.TranscriptEntry
import io.github.erikfrish.herdline.core.tsp.TspMeter
import io.github.erikfrish.herdline.core.tsp.TspSpan
import io.github.erikfrish.herdline.ui.chat.UsageSheet
import io.github.erikfrish.herdline.ui.chat.chatFooterData
import io.github.erikfrish.herdline.ui.chat.sessionCostText
import io.github.erikfrish.herdline.ui.chat.usageFacts

private val lastContext = java.util.WeakHashMap<AgentControl, OmpContext>()

/** The model picker of any agent with model controls: its own list in the omp-native sheet, a pick sets the model. */
@Composable
fun OmpModelSheet(control: AgentControl, c: TspColors, onDismiss: () -> Unit) {
    val models by control.models.collectAsState()
    val all = models ?: return
    val effortScope = rememberCoroutineScope()
    val appContext = LocalContext.current.applicationContext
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
        levels = all.levels,
        effort = all.thinking ?: "off",
        onEffort = { level ->
            effortScope.launch {
                if (!control.setEffort(level)) android.widget.Toast.makeText(appContext, R.string.model_effort_failed, android.widget.Toast.LENGTH_SHORT).show()
            }
        },
    )
}

/**
 * The composer's second-row chips from the agent's own model and effort, then the context pill. The cost is
 * the session's from the loaded [entries]; it is in the usage sheet the context pill opens, and stands in
 * the pill's place while the agent has not published its context.
 */
@Composable
fun RowScope.OmpControlBar(control: AgentControl, models: OmpModels?, entries: List<TranscriptEntry>?, c: TspColors, onModel: () -> Unit) {
    val live by control.context.collectAsState()
    // The last context seen for this control, so a tab switch shows its meter at once instead of a model name that then shrinks.
    val context = live ?: lastContext[control]
    SideEffect { live?.let { lastContext[control] = it } }
    val cost = remember(entries) { sessionCostText(entries) }
    var usage by remember { mutableStateOf(false) }
    // The names seen while the agent answers, so the same chip reads the same when it cannot be reached.
    val names = ModelNames.get(LocalContext.current)
    LaunchedEffect(models) { names.remember(modelDisplayNames(models)) }
    BarParts(
        modelName = modelChipSpans(models),
        effort = models?.takeIf { it.levels.isNotEmpty() }?.let { it.thinking ?: "off" },
        rate = null,
        cost = null,
        c = c,
        onModel = onModel,
        onCost = null,
    )
    ContextMeterChip(context, c, cost) { usage = true }
    if (usage) UsageSheet(usageFacts(models, context, entries)) { usage = false }
}

/**
 * The composer's second-row chips for any other agent: the model its last reply recorded, read-only (no
 * chevron), then the context pill, which opens the usage sheet.
 */
@Composable
fun RowScope.ChatReadOnlyBar(entries: List<TranscriptEntry>?, context: OmpContext?, c: TspColors) {
    val data = remember(entries) { entries?.let(::chatFooterData) }
    val cost = remember(entries) { sessionCostText(entries) }
    var usage by remember { mutableStateOf(false) }
    val names = ModelNames.get(LocalContext.current)
    BarParts(
        modelName = data?.model?.takeIf { it.isNotBlank() }?.let { recordedModelSpans(it, names.nameOf(it)) },
        effort = null, rate = null, cost = null, c = c,
        onModel = null,
        onCost = null,
    )
    ContextMeterChip(context, c, cost) { usage = true }
    if (usage) UsageSheet(usageFacts(null, context, entries)) { usage = false }
}

/** The slash list over the field while a `/word` is typed. */
@Composable
fun OmpSlashOver(control: io.github.erikfrish.herdline.core.ModelControl, fieldControl: OmpControl, c: TspColors) {
    val field = fieldControl.field()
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

/** The model alias list over the field while a `^word` is typed (OMP inline model mention). */
@Composable
fun OmpModelMentionOver(control: AgentControl, fieldControl: OmpControl, c: TspColors) {
    val field = fieldControl.field()
    val typed by field.typed.collectAsState()
    val cursor by field.cursor.collectAsState()
    val models by control.models.collectAsState()
    val word = remember(typed, cursor) { modelMentionWord(typed, cursor) }
    val completion = remember(word?.prefix, models) { word?.let { modelMentionCompletion(it.prefix, models?.items.orEmpty()) } }
    if (completion != null && word != null) CompletionCard(completion, c) { field.edits.tryEmit(modelMentionEdit(typed, word, cursor, it)) }
}

/** The skill list over the field while `skill://word` is typed. */
@Composable
fun OmpSkillMentionOver(control: io.github.erikfrish.herdline.core.ModelControl, fieldControl: OmpControl, c: TspColors) {
    val field = fieldControl.field()
    val typed by field.typed.collectAsState()
    val cursor by field.cursor.collectAsState()
    val commands by control.commands.collectAsState()
    val word = remember(typed, cursor) { skillMentionWord(typed, cursor) }
    val completion = remember(word?.prefix, commands) { word?.let { skillMentionCompletion(it.prefix, commands) } }
    if (completion != null && word != null) CompletionCard(completion, c) { field.edits.tryEmit(skillMentionEdit(typed, word, cursor, it)) }
}

/**
 * The context meter as quiet text, "5% · 200K", after a small ring: read-only telemetry, so no pill border,
 * yet still a 48 dp target that opens the usage sheet. 8 dp from what precedes it. While the agent has not
 * published its numbers the session's [cost], when known, takes its place; with neither, nothing.
 */
@Composable
fun ContextMeterChip(context: OmpContext?, c: TspColors, cost: String?, onClick: () -> Unit) {
    val meter = remember(context) { contextMeter(context) }
    if (meter != null) MeterChip(meter, c, onClick)
    else if (cost != null) ChipBox(cost, "tsp:cost", onClick) { Text(cost, color = c.muted, fontSize = 13.sp, maxLines = 1, softWrap = false) }
}

/** The ring and "percent · total" of a [meter]; a 48 dp target when [onClick] is given. */
@Composable
fun MeterChip(meter: TspMeter, c: TspColors, onClick: (() -> Unit)?) {
    val full = if (meter.total.isEmpty()) meter.label else stringResource(R.string.chat_context_meter, meter.label, meter.total)
    val compact = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.3f && meter.total.isNotEmpty()
    val shown = if (compact) meter.label else full
    ChipBox(full, "tsp:meter", onClick) {
        val color = c.tone(meter.tone) ?: c.accent
        Canvas(Modifier.size(16.dp)) {
            val stroke = 2.dp.toPx()
            val inset = stroke / 2
            val arc = Size(size.width - stroke, size.height - stroke)
            // A track of the muted ink itself: the palette's hover tint all but vanishes on dark.
            drawArc(c.muted.copy(alpha = 0.35f), 0f, 360f, false, androidx.compose.ui.geometry.Offset(inset, inset), arc, style = Stroke(stroke))
            drawArc(color, -90f, 360f * meter.value, false, androidx.compose.ui.geometry.Offset(inset, inset), arc, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Text(shown, color = c.muted, fontSize = 13.sp, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun ChipBox(spoken: String, tag: String, onClick: (() -> Unit)?, content: @Composable RowScope.() -> Unit) {
    Box(
        Modifier.padding(start = 8.dp).heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp))
            .let { if (onClick != null) it.clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick) else it }
            .semantics { contentDescription = spoken }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

private val EffortLow = Color(0xFF5B8DEF)
private val EffortHigh = Color(0xFF9B6BFF)
private val EffortMagenta = listOf(Color(0xFFD946EF), Color(0xFFFF4D8D))

/** Effort glyph tint: quiet up to `auto`, cooler at low, accent at medium, purple at high, magenta at xhigh/max. */
internal fun effortTint(level: String, c: TspColors): Color = when (level) {
    "xhigh", "max" -> EffortMagenta.first()
    "high" -> EffortHigh
    "medium" -> c.accent
    "low" -> EffortLow
    else -> c.muted
}
