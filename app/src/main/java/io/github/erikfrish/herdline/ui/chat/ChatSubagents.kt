package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import io.github.erikfrish.herdline.ui.components.CrookSpinner
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.TranscriptSubagent
import io.github.erikfrish.herdline.core.TranscriptSubagentEnd
import io.github.erikfrish.herdline.ui.components.StatusLabel

/**
 * A subagent a `task` call spawned, as the UI holds it: one row per child
 * under the tool row. The wire is the source of truth; nothing here figures
 * a child's state out of result text. [status] is the value the wire
 * carried — a tool result arriving never marks a child "done".
 *
 * Three wires carry children, all read exactly as given:
 * - the tool result's `subagents[]` snapshot
 *   ([TranscriptBlock.ToolResult.subagents]), the canvas contract below,
 *   bounded at `MAX_SUBAGENTS` (64) entries with each `output` cut to
 *   `MAX_SUBAGENT_OUTPUT_CHARS` (4096) chars at the wire parser;
 * - a settled end: the entry's `subagent_ends` field
 *   ([TranscriptEntry.subagentEnds]), each `{id,status,durationMs}` for the
 *   child with that exact id, terminal only, matched by id alone;
 * - the ingress endpoint's live `state.subagents[]` ([IngressSubagent],
 *   `parentCallId` naming the spawning tool call id), folded into that
 *   call's rows by exact parent call id, else exact child id.
 *
 * ```
 * {"id":"a1","agent":"explorer","type":"researcher","status":"running",
 *  "task":"Find the parser","stage":"reading parser.ts","output":"…tail…",
 *  "durationMs":5210,"requests":3}
 * ```
 * All fields but `id` and `status` are optional; `agent` is the child's
 * name (OMP child names are unique) and `type` its role, never raw JSON
 * argument lines; `durationMs`/`requests` are numbers. Statuses are the
 * task-progress values `pending`, `running`, `completed`, `failed`,
 * `aborted`, plus `cancelled` for an ended async job. Matching keys on `id`
 * alone; within one source only the newest snapshot per id is kept.
 */
@Immutable
data class Subagent(
    val id: String,
    val name: String? = null,
    val type: String? = null,
    val status: SubagentStatus,
    val task: String? = null,
    val stage: String? = null,
    val output: String? = null,
    val error: String? = null,
    val durationMs: Long? = null,
    val requests: Int? = null,
    /** End of a settled run: exit code when one was reported. */
    val exitCode: Int? = null,
)

enum class SubagentStatus { Pending, Running, Completed, Failed, Aborted, Cancelled }

/** One subagent's row: how its glyph draws. The chip below names the exact status. */
enum class SubagentGraphic { Spinner, Done, Failed, Stopped }

/** What a settled end says: one close for the child [id] matches. */
data class SubagentCompletion(val id: String, val status: SubagentStatus, val durationMs: Long? = null)

/** Labels fall back to the id, so they are cut to something a head row can hold. */
const val SUBAGENT_LABEL_CHARS = 48

/**
 * The child this snapshot states, else null: [TranscriptSubagent.id] and a
 * status are required, and an unknown status is not guessed into anything.
 */
internal fun subagentOf(wire: TranscriptSubagent): Subagent? = subagentStatus(wire.status)?.let { known ->
    Subagent(
        id = wire.id,
        name = wire.agent?.takeIf(String::isNotBlank),
        type = wire.type?.takeIf(String::isNotBlank),
        status = known,
        task = wire.task?.takeIf(String::isNotBlank),
        stage = wire.stage?.takeIf(String::isNotBlank),
        output = wire.output?.takeIf(String::isNotBlank),
        error = wire.error?.takeIf(String::isNotBlank),
        durationMs = wire.durationMs,
        requests = wire.requests,
        exitCode = wire.exitCode,
    )
}

/** The children [snapshot] states; a child without a known id or status is left out entirely. */
internal fun subagentsOf(snapshot: List<TranscriptSubagent>): List<Subagent> = snapshot.mapNotNull(::subagentOf)

/**
 * The settled outcome this end states for the child it names, or null: an
 * end is terminal only ([SubagentStatus.Completed], [SubagentStatus.Failed],
 * [SubagentStatus.Aborted], [SubagentStatus.Cancelled]), so a `pending` or
 * `running` one settles nothing, and an unknown status settles nothing at
 * all — even when the model was built without the JSON parser.
 */
internal val TranscriptSubagentEnd.completion: SubagentCompletion?
    get() = subagentStatus(status)?.takeIf { it != SubagentStatus.Pending && it != SubagentStatus.Running }
        ?.let { SubagentCompletion(id, it, durationMs = durationMs) }

/** The settled outcomes [ends] state; one that settles nothing is left out entirely. */
internal fun completionsOf(ends: List<TranscriptSubagentEnd>): List<SubagentCompletion> = ends.mapNotNull { it.completion }

/** The status the wire named, or null: a value this app knows or nothing. */
internal fun subagentStatus(raw: String): SubagentStatus? = when (raw) {
    "pending" -> SubagentStatus.Pending
    "running" -> SubagentStatus.Running
    "completed" -> SubagentStatus.Completed
    "failed" -> SubagentStatus.Failed
    "aborted" -> SubagentStatus.Aborted
    "cancelled" -> SubagentStatus.Cancelled
    else -> null
}

/**
 * The children one call shows: [held] merged with a newer tool-result
 * [snapshot] and any settled [ends]. Every `id` keeps at most one row — the
 * newest snapshot wins field by field, and a settled end only moves a row to
 * its terminal status. A settled id nothing shows yet appears (as running
 * that just closed) only when the end names that id and [claimed] has it: a
 * `task` tool can return its result before its children finish, so a result
 * never closes them and one result never discards an earlier result's
 * children. Rows the newest snapshot no longer carries stay with their last
 * known state and are never relabelled or closed from text.
 */
internal fun mergeSubagents(
    held: List<Subagent>,
    snapshot: List<Subagent>,
    ends: List<SubagentCompletion> = emptyList(),
    claimed: List<String> = emptyList(),
): List<Subagent> {
    val merged = LinkedHashMap<String, Subagent>()
    for (child in held + snapshot) merged[child.id] = merged[child.id]?.mergedWith(child) ?: child
    for (end in ends) {
        val row = merged[end.id]
        when {
            row != null -> merged[end.id] = row.settledBy(end)
            end.id in claimed -> merged[end.id] = Subagent(end.id, status = SubagentStatus.Running).settledBy(end)
        }
    }
    return merged.values.toList()
}

/** [update] merged over this child: newest wins field by field. A settled row is not reopened to running by a slower snapshot. */
private fun Subagent.mergedWith(update: Subagent): Subagent = Subagent(
    id = id,
    name = update.name ?: name,
    type = update.type ?: type,
    status = if (alive || !update.alive) update.status else status,
    task = update.task ?: task,
    stage = update.stage ?: stage,
    output = update.output ?: output,
    error = update.error ?: error,
    durationMs = update.durationMs ?: durationMs,
    requests = update.requests ?: requests,
    exitCode = update.exitCode ?: exitCode,
)

/** This child as [end] left it. An end is the newest channel and only ever a terminal close, so it applies. */
private fun Subagent.settledBy(end: SubagentCompletion): Subagent = copy(
    status = end.status,
    durationMs = end.durationMs ?: durationMs,
)

/** Whether the wire still runs this child. Only its own snapshot says so; result text never does. */
val Subagent.alive: Boolean get() = status == SubagentStatus.Pending || status == SubagentStatus.Running

/** A child that ended without completing: failed, aborted or cancelled. Never green. */
val Subagent.unfinished: Boolean get() = status == SubagentStatus.Failed || status == SubagentStatus.Aborted || status == SubagentStatus.Cancelled

/** How many children are in each outcome: what one line says of a whole fleet. */
data class SubagentRollup(val running: Int, val completed: Int, val failed: Int, val stopped: Int)

fun rollupOf(children: List<Subagent>) = SubagentRollup(
    running = children.count { it.alive },
    completed = children.count { it.status == SubagentStatus.Completed },
    failed = children.count { it.status == SubagentStatus.Failed },
    stopped = children.count { it.status == SubagentStatus.Aborted || it.status == SubagentStatus.Cancelled },
)

/** How the child's row draws. Failed reads apart from ended-and-cancelled, like tool rows. */
val Subagent.graphic: SubagentGraphic
    get() = when (status) {
        SubagentStatus.Pending, SubagentStatus.Running -> SubagentGraphic.Spinner
        SubagentStatus.Completed -> SubagentGraphic.Done
        SubagentStatus.Failed -> SubagentGraphic.Failed
        SubagentStatus.Aborted, SubagentStatus.Cancelled -> SubagentGraphic.Stopped
    }

/** What the head line previews: the stage when the child says one, else the task itself. */
val Subagent.headline: String? get() = stage ?: task

/** A failed task can have partial output as well as a separate cause. Keep both searchable. */
val Subagent.outputText: String? get() = when {
    output == null -> error
    error == null || error in output -> output
    else -> "$output\n$error"
}

/** The label a row shows and TalkBack hears: agent name, else task's first line, else the type. */
val Subagent.displayName: String
    get() = (
        name?.takeIf(String::isNotBlank)
            ?: task?.lineSequence()?.firstOrNull(String::isNotBlank)?.trim()
            ?: type?.takeIf(String::isNotBlank)
            ?: id
        ).take(SUBAGENT_LABEL_CHARS)

/** A millisecond span as `"3s"`, `"2:05"`, `"1:02:05"` — short enough for a meta line. */
internal fun subagentDuration(ms: Long?): String {
    val s = (ms ?: 0) / 1000
    val h = s / 3600
    val m = s % 3600 / 60
    val sec = s % 60
    return when {
        h > 0 -> "%d:%02d:%02d".format(h, m, sec)
        m > 0 -> "%d:%02d".format(m, sec)
        else -> "${sec}s"
    }
}

internal val LocalOpenSubagent = androidx.compose.runtime.compositionLocalOf<((String) -> Unit)?> { null }

internal val Subagent.metrics: String
    get() = listOfNotNull(requests?.let { "$it ↻" }, durationMs?.let(::subagentDuration)).joinToString(" · ")

@Composable
internal fun Subagent.statusWord(): String = stringResource(
    when (status) {
        SubagentStatus.Pending -> R.string.chat_subagents_pending
        SubagentStatus.Running -> R.string.chat_tool_running
        SubagentStatus.Completed -> R.string.chat_tool_done
        SubagentStatus.Failed -> R.string.chat_tool_failed
        SubagentStatus.Aborted -> R.string.chat_subagents_aborted
        SubagentStatus.Cancelled -> R.string.chat_subagents_cancelled
    },
)

/** Task children open in their own view. Standalone rows without a host disclose inline. */
@Composable
internal fun SubagentSection(subagents: List<Subagent>, colors: ChatColors, expanded: MutableMap<String, Boolean>, key: String) {
    if (subagents.isEmpty()) return
    Column(Modifier.fillMaxWidth().chatResize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        subagents.forEach { child -> SubagentRow(child, colors, expanded, "$key:sub:" + child.id) }
    }
}

@Composable
private fun SubagentRow(child: Subagent, colors: ChatColors, expanded: MutableMap<String, Boolean>, key: String) {
    val inspect = LocalOpenSubagent.current
    val open = inspect == null && expanded[key] == true
    val toggle = { expanded[key] = !open }
    val statusWord = child.statusWord()
    val stateWord = if (inspect == null) stringResource(if (open) R.string.chat_state_expanded else R.string.chat_state_collapsed) else null
    val spoken = listOfNotNull(child.displayName, child.task, statusWord).joinToString(", ")
    Column(Modifier.fillMaxWidth().testTag("subagent:" + key)) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) { if (inspect != null) inspect(child.id) else toggle() }
                .clearAndSetSemantics {
                    contentDescription = spoken
                    if (stateWord != null) {
                        stateDescription = stateWord
                        if (open) collapse { toggle(); true } else expand { toggle(); true }
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SubagentGlyph(child, statusWord, colors)
            // Name and headline share the one weighted slot, measured after the glyph, chip
            // and arrow: a long name ellipsizes instead of pushing those out, and a short one
            // leaves the headline all the rest. (A fill = false weight on the name beside the
            // headline's would cap the headline at half, since a Row never hands back the unused share.)
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(child.displayName, style = ChatType.toolName.copy(color = if (child.alive) colors.accentText else colors.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (child.alive) {
                    // Live metrics, like OMP's head line: calls and elapsed time, digits that do not jitter.
                    val metrics = child.metrics
                    if (metrics.isNotEmpty()) Text(metrics, style = ChatType.toolArg.copy(color = colors.muted, fontFeatureSettings = "tnum"), maxLines = 1)
                } else child.headline?.let {
                    Text(it, style = ChatType.toolArg.copy(color = colors.muted), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
            }
            when (child.graphic) {
                SubagentGraphic.Failed -> StatusLabel(stringResource(R.string.chat_subagents_failed_chip), colors.err, compact = true)
                SubagentGraphic.Stopped -> StatusLabel(
                    stringResource(if (child.status == SubagentStatus.Cancelled) R.string.chat_subagents_cancelled else R.string.chat_subagents_aborted),
                    colors.blocked,
                    compact = true,
                )
                // Pending in words, not by its glyph alone: the ring and the spinner are both small.
                else -> if (child.status == SubagentStatus.Pending) StatusLabel(stringResource(R.string.chat_subagents_pending), colors.dim, compact = true)
            }
            if (inspect == null) DisclosureArrow(open, 16.dp, colors.dim)
            else Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(16.dp), tint = colors.dim)
        }
        if (!open && child.alive) {
            // What the child does now: its task muted, then its stage as a child line under a thin guide.
            Column(Modifier.padding(start = SubagentBodyIndent, bottom = 6.dp)) {
                child.task?.takeIf { it != child.stage }?.let {
                    Text(it, style = ChatType.meta.copy(color = colors.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                child.stage?.let {
                    Row(
                        Modifier.drawBehind { drawLine(colors.border, Offset(0f, 0f), Offset(0f, size.height), 1.dp.toPx()) }.padding(start = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("└", Modifier.clearAndSetSemantics {}, style = ChatType.toolArg.copy(color = colors.dim))
                        Text(it, style = ChatType.toolArg.copy(color = colors.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (open) {
            Column(Modifier.padding(start = SubagentBodyIndent, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                child.task?.let { Text(it, style = ChatType.body.copy(color = colors.text)) }
                when {
                    child.requests != null -> Text(
                        stringResource(R.string.chat_subagents_calls, child.requests, subagentDuration(child.durationMs)),
                        style = ChatType.meta.copy(color = colors.dim),
                    )
                    child.durationMs != null -> Text(subagentDuration(child.durationMs), style = ChatType.meta.copy(color = colors.dim))
                }
                val output = child.outputText
                if (!output.isNullOrBlank()) {
                    val all = expanded["more:$key"] == true
                    val (tail, earlier) = remember(output) { outputTail(output, TOOL_TAIL_LINES) }
                    FullOutput(output.trimEnd('\n'), "", colors) { SubagentOutput(if (all) output.trimEnd('\n') else tail, colors) }
                    if (!all && earlier > 0) {
                        val total = earlier + TOOL_TAIL_LINES
                        SubagentDisclosure(pluralStringResource(R.plurals.chat_show_all_lines, total, total), colors) { expanded["more:$key"] = true }
                    }
                }
            }
        }
    }
}

/** Where a subagent's body starts: under its name, past the 16 dp glyph and the 8 dp gap. */
private val SubagentBodyIndent = 24.dp

@Composable
internal fun SubagentGlyph(child: Subagent, statusWord: String, colors: ChatColors) {
    Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
        when (child.graphic) {
            // A child not run yet moves nothing: a still, hollow ring (never an arrow,
            // which the row's disclosure already is), and its chip says pending.
            SubagentGraphic.Spinner -> if (child.status == SubagentStatus.Pending) {
                Box(Modifier.size(10.dp).border(1.5.dp, colors.dim, CircleShape))
            } else {
                CrookSpinner(Modifier.size(12.dp), colors.working)
            }
            SubagentGraphic.Failed -> Icon(Icons.Default.Close, statusWord, Modifier.size(14.dp), tint = colors.err)
            SubagentGraphic.Stopped -> Icon(Icons.Default.Close, statusWord, Modifier.size(14.dp), tint = colors.blocked)
            SubagentGraphic.Done -> Icon(Icons.Default.Check, statusWord, Modifier.size(14.dp), tint = colors.done)
        }
    }
}

/**
 * The ids of the children the activity section ending the history draws, so their tool row does not draw them
 * twice; empty where that section is not drawn (a dense pane), so no failed child is ever shown nowhere.
 */
internal val LocalActivityChildren = androidx.compose.runtime.staticCompositionLocalOf<Set<String>> { emptySet() }

/** The children a tool row keeps: the finished ones, and every other that the activity section does not carry. */
internal fun rowSubagents(children: List<Subagent>, inActivity: Set<String>): List<Subagent> =
    children.filter { it.status == SubagentStatus.Completed || it.id !in inActivity }

/** A child's output in its one frame, scrolling sideways. */
@Composable
private fun SubagentOutput(text: String, colors: ChatColors) {
    val shape = RoundedCornerShape(8.dp)
    Box(Modifier.fillMaxWidth().clip(shape).background(colors.codeBg).border(1.dp, colors.border, shape)) {
        Text(
            text,
            style = ChatType.toolOutput.copy(color = colors.text),
            softWrap = false,
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun SubagentDisclosure(label: String, colors: ChatColors, onClick: () -> Unit) {
    Row(
        Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(14.dp), tint = colors.accentText)
        Text(label, style = ChatType.action.copy(color = colors.accentText))
    }
}
