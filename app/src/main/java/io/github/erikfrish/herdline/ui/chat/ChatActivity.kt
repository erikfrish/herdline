package io.github.erikfrish.herdline.ui.chat

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.draw.alpha
import io.github.erikfrish.herdline.ui.components.motionAllowed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.runtime.produceState
import io.github.erikfrish.herdline.core.IngressJob
import kotlinx.coroutines.delay
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.components.StatusLabel
import io.github.erikfrish.herdline.core.TranscriptTodoPhase
import io.github.erikfrish.herdline.core.TranscriptTodoTask

/** The todo list's one-line state: the phase at hand, how much of it is done, and what runs now. */
internal data class TodoSummary(val phase: String, val done: Int, val total: Int, val current: String?)

private val TranscriptTodoTask.open: Boolean get() = status != "completed" && status != "abandoned"

/**
 * The phase the agent is in — the one holding an in-progress task, else the
 * first with an open task — or null when there is no list or nothing is open.
 */
internal fun todoSummary(phases: List<TranscriptTodoPhase>?): TodoSummary? {
    val list = phases.orEmpty()
    val phase = list.firstOrNull { p -> p.tasks.any { it.status == "in_progress" } }
        ?: list.firstOrNull { p -> p.tasks.any { it.open } }
        ?: return null
    return TodoSummary(
        phase = phase.name,
        done = phase.tasks.count { it.status == "completed" },
        total = phase.tasks.size,
        current = phase.tasks.firstOrNull { it.status == "in_progress" }?.content,
    )
}

/** `<phase> · done/total — <current>`; each part is left out when it has nothing to say. */
internal fun todoLine(summary: TodoSummary): String {
    val head = listOf(summary.phase.takeIf { it.isNotBlank() }, "${summary.done}/${summary.total}").filterNotNull().joinToString(" · ")
    return if (summary.current == null) head else "$head — ${summary.current}"
}

internal fun todoMark(status: String): String = when (status) {
    "completed" -> "✓"
    "in_progress" -> "●"
    "abandoned" -> "✕"
    else -> "○"
}

/**
 * The subagents of the latest turn (after the last message of the person), one per exact id and ordered
 * failed or stopped first, then live, then completed. Whatever ended badly stays, so a green parent never
 * hides a failed child. A turn whose children all completed has nothing to show here; its tool row says Done.
 */
internal fun activitySubagents(items: List<ChatItem>): List<Subagent> {
    val start = items.indexOfLast { it is ChatItem.User } + 1
    val all = items.subList(start, items.size).asSequence().filterIsInstance<ChatItem.Tool>()
        .flatMap { it.subagents.asSequence() }.distinctBy { it.id }.toList()
    if (all.none { it.alive || it.unfinished }) return emptyList()
    return all.sortedBy { if (it.unfinished) 0 else if (it.alive) 1 else 2 }
}

/** Whether [ChatActivity] has anything to draw: an open todo, a section of subagents, or [extra] (live jobs). */
internal fun hasActivity(todos: List<TranscriptTodoPhase>?, subagents: List<Subagent>, extra: Boolean = false): Boolean =
    extra || subagents.isNotEmpty() || todoSummary(todos) != null

/**
 * The quiet activity block ending the transcript, inside the list's gutters: the todo line, one subagents
 * line (counts of running, done and failed; opens to every child) and [extra], the live jobs, in the same block.
 * Nothing is drawn when none has anything to show.
 */
@Composable
internal fun ChatActivity(todos: List<TranscriptTodoPhase>?, subagents: List<Subagent>, colors: ChatColors, modifier: Modifier = Modifier, extra: (@Composable ColumnScope.() -> Unit)? = null) {
    val summary = remember(todos) { todoSummary(todos) }
    if (!hasActivity(todos, subagents, extra != null)) return
    Column(modifier.fillMaxWidth().testTag("chat:activity")) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.rule))
        if (summary != null) TodoLine(todos.orEmpty(), summary, colors)
        if (subagents.isNotEmpty()) SubagentsLine(subagents, colors)
        extra?.invoke(this)
    }
}

@Composable
internal fun ActivityHeader(label: String, open: Boolean, colors: ChatColors, tag: String, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val state = stringResource(if (open) R.string.chat_state_expanded else R.string.chat_state_collapsed)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag(tag)
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = label
                stateDescription = state
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, style = ChatType.meta.copy(color = colors.muted), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        trailing?.invoke()
        DisclosureArrow(open, 16.dp, colors.dim)
    }
}

/** `Subagents · 1 running · 2 done · 1 failed · 1 stopped`: each count only when above zero. */
@Composable
private fun subagentsLabel(roll: SubagentRollup): String = listOfNotNull(
    stringResource(R.string.chat_activity_subagents_title),
    roll.running.takeIf { it > 0 }?.let { stringResource(R.string.chat_activity_running, it) },
    roll.completed.takeIf { it > 0 }?.let { stringResource(R.string.chat_activity_done, it) },
    roll.failed.takeIf { it > 0 }?.let { stringResource(R.string.chat_activity_failed, it) },
    roll.stopped.takeIf { it > 0 }?.let { stringResource(R.string.chat_activity_stopped, it) },
).joinToString(" · ")

@Composable
private fun TodoLine(phases: List<TranscriptTodoPhase>, summary: TodoSummary, colors: ChatColors) {
    var open by rememberSaveable { mutableStateOf(false) }
    val label = todoLine(summary)
    val state = stringResource(if (open) R.string.chat_state_expanded else R.string.chat_state_collapsed)
    Column(Modifier.fillMaxWidth().chatResize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("chat:activity:todo")
                .clickable(role = Role.Button) { open = !open }
                .clearAndSetSemantics {
                    contentDescription = "todo $label"
                    stateDescription = state
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "todo",
                style = ChatType.meta.copy(color = colors.done, fontWeight = FontWeight.Medium),
                maxLines = 1,
                softWrap = false,
            )
            Text(label, style = ChatType.meta.copy(color = colors.muted), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TodoSegments(todoSegments(phases), colors)
            DisclosureArrow(open, 16.dp, colors.dim)
        }
        if (open) {
            TodoCard(phases, colors, Modifier.padding(bottom = 8.dp))
        }
    }
}

internal enum class TodoSegment { Done, Active, Pending }

/**
 * The list as at most [cap] segments: one per task, or, past [cap], one per even slice of tasks.
 * A slice is done when all its tasks are, active when one runs or it is partly done, else pending.
 */
internal fun todoSegments(phases: List<TranscriptTodoPhase>, cap: Int = 12): List<TodoSegment> {
    val tasks = phases.flatMap { it.tasks }
    if (tasks.isEmpty()) return emptyList()
    val count = minOf(tasks.size, cap)
    return List(count) { i ->
        val slice = tasks.subList(i * tasks.size / count, (i + 1) * tasks.size / count)
        val done = slice.count { it.status == "completed" }
        when {
            done == slice.size -> TodoSegment.Done
            done > 0 || slice.any { it.status == "in_progress" } -> TodoSegment.Active
            else -> TodoSegment.Pending
        }
    }
}

@Composable
private fun TodoSegments(segments: List<TodoSegment>, colors: ChatColors) {
    if (segments.isEmpty()) return
    val motion = motionAllowed()
    Row(Modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        segments.forEach { seg ->
            val target = when (seg) {
                TodoSegment.Done -> colors.done
                TodoSegment.Active -> colors.working
                TodoSegment.Pending -> colors.border
            }
            val color = if (motion) animateColorAsState(target, tween(250), label = "todo_seg").value else target
            Box(Modifier.width(8.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(color))
        }
    }
}

/** A todo list as one card: phase headers, then each task with its mark; the same card in the activity block and under an expanded `todo` call. */
@Composable
internal fun TodoCard(phases: List<TranscriptTodoPhase>, colors: ChatColors, modifier: Modifier = Modifier) {
    val totalTasks = phases.sumOf { it.tasks.size }
    val doneTasks = phases.sumOf { p -> p.tasks.count { it.status == "completed" } }
    val progress = if (totalTasks > 0) doneTasks.toFloat() / totalTasks else 0f
    Column(
        modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (totalTasks > 0) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val barShape = androidx.compose.foundation.shape.RoundedCornerShape(2.dp)
                Box(
                    Modifier.weight(1f).height(4.dp).clip(barShape).background(colors.border.copy(alpha = 0.6f)),
                ) {
                    Box(
                        Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(4.dp)
                            .clip(barShape).background(if (doneTasks == totalTasks) colors.done else colors.working),
                    )
                }
                Text(
                    "$doneTasks/$totalTasks",
                    style = ChatType.meta.copy(color = colors.muted, fontFeatureSettings = "tnum"),
                )
            }
        }
        phases.forEachIndexed { index, phase ->
            if (phase.name.isNotBlank()) {
                val done = phase.tasks.count { it.status == "completed" }
                Row(
                    Modifier.fillMaxWidth().padding(top = if (index == 0) 0.dp else 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(phase.name, style = ChatType.label.copy(color = colors.text), modifier = Modifier.weight(1f, fill = false))
                    Text("$done/${phase.tasks.size}", style = ChatType.meta.copy(color = colors.muted, fontFeatureSettings = "tnum"))
                }
            }
            // A thin guide runs down the phase's tasks, like the tree in OMP's own list.
            Column(
                Modifier.padding(start = 4.dp).drawBehind { drawLine(colors.border, Offset(0f, 0f), Offset(0f, size.height), 1.dp.toPx()) }
                    .padding(start = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                phase.tasks.forEach { task ->
                    val active = task.status == "in_progress"
                    val ended = task.status == "completed" || task.status == "abandoned"
                    val color = if (active) colors.working else if (task.status == "completed") colors.done else if (ended) colors.dim else colors.muted
                    val dotAlpha = if (active && io.github.erikfrish.herdline.ui.components.motionAllowed()) {
                        val pulse = rememberInfiniteTransition(label = "todo_pulse")
                        pulse.animateFloat(
                            initialValue = 1f,
                            targetValue = 0.25f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(750),
                                repeatMode = RepeatMode.Reverse,
                            ),
                            label = "todo_dot_alpha",
                        ).value
                    } else 1f
                    val statusWord = stringResource(
                        when (task.status) {
                            "completed" -> R.string.chat_tool_done
                            "in_progress" -> R.string.chat_tool_running
                            "abandoned" -> R.string.chat_subagents_aborted
                            else -> R.string.chat_subagents_pending
                        },
                    )
                    val rowMod = if (active) {
                        Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp)).background(colors.working.copy(alpha = 0.10f)).padding(horizontal = 6.dp, vertical = 3.dp)
                    } else {
                        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 1.dp)
                    }
                    Row(
                        rowMod.semantics(mergeDescendants = true) { stateDescription = statusWord },
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(todoMark(task.status), Modifier.clearAndSetSemantics {}, style = ChatType.meta.copy(color = color.copy(alpha = color.alpha * dotAlpha)))
                        Text(
                            task.content,
                            style = ChatType.meta.copy(
                                color = if (active) colors.text else if (ended) colors.dim else colors.muted,
                                fontWeight = if (active) FontWeight.SemiBold else null,
                                textDecoration = if (task.status == "completed") TextDecoration.LineThrough else null,
                            ),
                        )
                    }
                }
            }
        }
    }
}

private val TODO_TASK = Regex("""^\s*[-*]\s*\[(.)]\s*(.*)$""")
private val TODO_PHASE_COUNT = Regex("""^\s*(?:Phase\s+\d+/\d+\s*)?"?([^"]*?)"?\s*(?:\(\d+/\d+\))?:?\s*$""")

/** The checklist a `todo` call's result prints (`- [x] done`, `- [ ] open`, `(in progress)`), under its phase headings; empty when it has none. */
internal fun parseTodoText(text: String): List<TranscriptTodoPhase> {
    val phases = mutableListOf<TranscriptTodoPhase>()
    var name = ""
    var tasks = mutableListOf<TranscriptTodoTask>()
    fun close() { if (tasks.isNotEmpty()) phases += TranscriptTodoPhase(name, tasks); tasks = mutableListOf() }
    for (line in text.lineSequence()) {
        val task = TODO_TASK.matchEntire(line)
        if (task != null) {
            var content = task.groupValues[2].trim()
            val progress = content.endsWith("(in progress)", true)
            if (progress) content = content.dropLast("(in progress)".length).trim()
            val mark = task.groupValues[1]
            val status = when {
                progress || mark == "/" || mark == ">" || mark == "~" -> "in_progress"
                mark.equals("x", true) -> "completed"
                mark == "-" -> "abandoned"
                else -> "pending"
            }
            tasks += TranscriptTodoTask(content, status)
        } else if (line.isNotBlank() && !line.trimStart().startsWith("Overall", true)) {
            close()
            name = line.trim().trimStart('#', ' ').trimEnd(':')
        }
    }
    close()
    return phases
}

private val SUBAGENT_PALETTE_DARK = listOf(0xFFFFA45C, 0xFFFF7EB6, 0xFFC79BFF, 0xFF7DB4FF, 0xFF6FD98F, 0xFF5CD6E6).map { Color(it) }
private val SUBAGENT_PALETTE_LIGHT = listOf(0xFFB54A00, 0xFFB8275F, 0xFF7A3FC9, 0xFF1F5FBF, 0xFF1A7F3C, 0xFF00788A).map { Color(it) }

/** A subagent's own color, fixed by its name (else id): orange, pink, purple, blue, green or cyan, toned for the theme. */
internal fun subagentColor(seed: String, dark: Boolean): Color {
    val palette = if (dark) SUBAGENT_PALETTE_DARK else SUBAGENT_PALETTE_LIGHT
    return palette[(seed.hashCode() and Int.MAX_VALUE) % palette.size]
}

internal fun Subagent.colorSeed(): String = name?.takeIf { it.isNotBlank() } ?: id

@Composable
private fun SubagentsLine(subagents: List<Subagent>, colors: ChatColors) {
    // Open by default while any child runs; a tap overrides until the run ends.
    var choice by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    val dark = colors.bg.luminance() < 0.5f
    Column(Modifier.fillMaxWidth().chatResize()) {
        val roll = remember(subagents) { rollupOf(subagents) }
        val open = choice ?: (roll.running > 0)
        val label = subagentsLabel(roll)
        val tint = subagentColor("orange", dark).takeIf { roll.running > 0 } ?: colors.muted
        val state = stringResource(if (open) R.string.chat_state_expanded else R.string.chat_state_collapsed)
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("chat:activity:subagents")
                .clickable(role = Role.Button) { choice = !open }
                .clearAndSetSemantics {
                    contentDescription = label
                    stateDescription = state
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(label, style = ChatType.meta.copy(color = tint, fontWeight = if (roll.running > 0) FontWeight.Medium else null), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            // Failure is a chip of its own, red, so it reads at a glance even while the list is folded.
            if (roll.failed + roll.stopped > 0) {
                StatusLabel(stringResource(if (roll.failed > 0) R.string.chat_subagents_failed_chip else R.string.chat_subagents_aborted), if (roll.failed > 0) colors.err else colors.blocked, compact = true)
            }
            DisclosureArrow(open, 16.dp, colors.dim)
        }
        if (open) {
            Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                // Completed children are counted above; their detail opens in the task call that spawned them.
                subagents.filter { it.status != SubagentStatus.Completed }.forEach { child ->
                    ActivitySubagentRow(child, subagentColor(child.colorSeed(), dark), colors, expanded)
                }
            }
        }
    }
}

@Composable
private fun ActivitySubagentRow(child: Subagent, accent: Color, colors: ChatColors, expanded: MutableMap<String, Boolean>) {
    val key = "activity:sub:" + child.id
    val open = expanded[key] == true
    val alive = child.alive
    val state = stringResource(if (open) R.string.chat_state_expanded else R.string.chat_state_collapsed)
    val spoken = listOfNotNull(child.displayName, child.headline).joinToString(", ")
    val dotColor = if (alive) accent else if (child.unfinished) colors.err else colors.done
    val pulse = if (alive && motionAllowed()) {
        rememberInfiniteTransition(label = "sub_pulse").animateFloat(
            1f, 0.3f, infiniteRepeatable(tween(750), RepeatMode.Reverse), label = "sub_dot_alpha",
        ).value
    } else 1f
    Column(Modifier.fillMaxWidth().testTag("subagent:$key")) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) { expanded[key] = !open }
                .clearAndSetSemantics {
                    contentDescription = spoken
                    stateDescription = state
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(8.dp).alpha(pulse).clip(CircleShape).background(dotColor))
            Text(child.displayName, style = ChatType.toolName.copy(color = if (alive) accent else colors.text, fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            child.type?.let {
                Text(
                    it,
                    style = ChatType.toolArg.copy(color = accent),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(accent.copy(alpha = 0.14f)).padding(horizontal = 6.dp, vertical = 1.dp).widthIn(max = 96.dp),
                )
            }
            child.headline?.let {
                Text(it.lineSequence().firstOrNull().orEmpty(), style = ChatType.meta.copy(color = colors.muted), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            } ?: Box(Modifier.weight(1f))
            DisclosureArrow(open, 16.dp, colors.dim)
        }
        if (open) {
            Column(Modifier.padding(start = 16.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                child.task?.let { Text(it, style = ChatType.body.copy(color = colors.text)) }
                child.stage?.takeIf { it != child.task }?.let { Text(it, style = ChatType.meta.copy(color = colors.muted)) }
                val output = child.outputText
                if (!output.isNullOrBlank()) {
                    val all = expanded["more:$key"] == true
                    val (tail, earlier) = remember(output) { outputTail(output, TOOL_TAIL_LINES) }
                    FullOutput(output.trimEnd('\n'), "", colors) {
                        Text(
                            if (all) output.trimEnd('\n') else tail,
                            style = ChatType.toolOutput.copy(color = colors.text),
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(colors.codeBg).border(1.dp, colors.border, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                    if (!all && earlier > 0) {
                        val total = earlier + TOOL_TAIL_LINES
                        Row(
                            Modifier.heightIn(min = 48.dp).clickable(role = Role.Button) { expanded["more:$key"] = true },
                            verticalAlignment = Alignment.CenterVertically,
                        ) { Text(pluralStringResource(R.plurals.chat_show_all_lines, total, total), style = ChatType.action.copy(color = colors.accentText)) }
                    }
                }
            }
        }
    }
}

/** Background jobs (bash/eval/watchers) reported by OMP's `getAsyncJobSnapshot()` in plain TUI chat. */
@Composable
internal fun IngressJobsLine(jobs: List<IngressJob>, colors: ChatColors) {
    val label = pluralStringResource(R.plurals.chat_jobs, jobs.size, jobs.size)
    val anyRunning = jobs.any { it.endTime == null && it.status != "failed" }
    Column(Modifier.fillMaxWidth().chatResize().testTag("chat:activity:jobs").padding(top = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (anyRunning) WorkingDots(colors)
            Text(
                label,
                style = ChatType.meta.copy(color = if (anyRunning) colors.working else colors.muted),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).shimmer(anyRunning, colors.text),
            )
        }
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            jobs.forEach { job ->
                val failed = job.status == "failed"
                val running = job.endTime == null && !failed
                ChatCard(colors, Modifier.fillMaxWidth(), if (failed) colors.err else colors.border) {
                    val title = job.intent?.takeIf { it.isNotBlank() } ?: job.label.ifBlank { job.id }
                    val elapsed by produceState(
                        ((job.endTime ?: System.currentTimeMillis()) - job.startTime).coerceAtLeast(0L),
                        job.id, job.startTime, job.endTime,
                    ) {
                        if (job.endTime != null) {
                            value = (job.endTime - job.startTime).coerceAtLeast(0L)
                        } else while (true) {
                            value = (System.currentTimeMillis() - job.startTime).coerceAtLeast(0L)
                            delay(1000)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            title,
                            style = ChatType.label.copy(color = colors.text),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).shimmer(running, colors.working),
                        )
                        if (failed) StatusLabel(stringResource(R.string.chat_tool_failed), colors.err, compact = true)
                        Text(subagentDuration(elapsed), style = ChatType.meta.copy(color = colors.muted, fontFeatureSettings = "tnum"), maxLines = 1)
                    }
                    val detail = job.caption?.takeIf { it.isNotBlank() }
                        ?: job.label.takeIf { it.isNotBlank() && it != title }
                    if (detail != null) {
                        Text(detail, style = ChatType.meta.copy(color = colors.muted), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
