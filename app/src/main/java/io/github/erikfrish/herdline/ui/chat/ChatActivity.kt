package io.github.erikfrish.herdline.ui.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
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

/** Every subagent still pending or running across [items], one per exact id, in history order. */
internal fun aliveSubagents(items: List<ChatItem>): List<Subagent> =
    items.asSequence().filterIsInstance<ChatItem.Tool>().flatMap { it.subagents.asSequence() }.filter { it.alive }.distinctBy { it.id }.toList()

/** Whether [ChatActivity] has anything to draw: an open todo, or a live subagent. */
internal fun hasActivity(todos: List<TranscriptTodoPhase>?, subagents: List<Subagent>): Boolean = subagents.isNotEmpty() || todoSummary(todos) != null

/**
 * The quiet activity block ending the transcript, inside the list's gutters: the todo line and the live
 * subagents line, each opening on a tap. Nothing is drawn when neither has anything to show.
 */
@Composable
internal fun ChatActivity(todos: List<TranscriptTodoPhase>?, subagents: List<Subagent>, colors: ChatColors, modifier: Modifier = Modifier) {
    val summary = remember(todos) { todoSummary(todos) }
    if (!hasActivity(todos, subagents)) return
    Column(modifier.fillMaxWidth().testTag("chat:activity")) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.rule))
        if (summary != null) TodoLine(todos.orEmpty(), summary, colors)
        if (subagents.isNotEmpty()) SubagentsLine(subagents, colors)
    }
}

@Composable
private fun ActivityHeader(label: String, open: Boolean, colors: ChatColors, tag: String, onClick: () -> Unit) {
    val state = stringResource(if (open) R.string.chat_state_expanded else R.string.chat_state_collapsed)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = label
                stateDescription = state
            }
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, style = ChatType.meta.copy(color = colors.muted), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        DisclosureArrow(open, 16.dp, colors.dim)
    }
}

@Composable
private fun TodoLine(phases: List<TranscriptTodoPhase>, summary: TodoSummary, colors: ChatColors) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        ActivityHeader(todoLine(summary), open, colors, "chat:activity:todo") { open = !open }
        if (open) {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState()).padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                phases.forEach { phase ->
                    if (phase.name.isNotBlank()) Text(phase.name, style = ChatType.label.copy(color = colors.text), modifier = Modifier.padding(top = 4.dp))
                    phase.tasks.forEach { task ->
                        val color = when (task.status) {
                            "in_progress" -> colors.working
                            "completed", "abandoned" -> colors.dim
                            else -> colors.muted
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(todoMark(task.status), style = ChatType.meta.copy(color = color))
                            Text(task.content, style = ChatType.meta.copy(color = if (task.status == "in_progress") colors.text else color))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubagentsLine(subagents: List<Subagent>, colors: ChatColors) {
    var open by rememberSaveable { mutableStateOf(false) }
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        ActivityHeader(pluralStringResource(R.plurals.chat_activity_subagents, subagents.size, subagents.size), open, colors, "chat:activity:subagents") { open = !open }
        if (open) {
            Column(Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
                SubagentSection(subagents, colors, expanded, "activity")
            }
        }
    }
}
