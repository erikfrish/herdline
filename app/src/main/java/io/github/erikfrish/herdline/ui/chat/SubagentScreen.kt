package io.github.erikfrish.herdline.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.components.StatusLabel
import io.github.erikfrish.herdline.ui.components.motionAllowed

internal data class SubagentInspection(val child: Subagent, val siblings: List<Subagent>)

/** Include completed children and historical turns, even when the activity line has disappeared. */
internal fun resolveSubagent(items: List<ChatItem>, id: String): SubagentInspection? {
    val at = items.indexOfLast { it is ChatItem.Tool && it.subagents.any { child -> child.id == id } }
    if (at < 0) return null
    fun ChatItem.endsTurn() = this is ChatItem.User || this is ChatItem.Boundary
    var start = at
    while (start > 0 && !items[start - 1].endsTurn()) start--
    val children = linkedMapOf<String, Subagent>()
    for (i in start until items.size) {
        val item = items[i]
        if (item.endsTurn()) break
        if (item is ChatItem.Tool) for (child in item.subagents) children[child.id] = child
    }
    return SubagentInspection(children.getValue(id), children.values.toList())
}

@Composable
internal fun SubagentOverlay(
    inspection: SubagentInspection,
    colors: ChatColors,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val motion = motionAllowed()
    val visible = remember { MutableTransitionState(!motion).apply { targetState = true } }
    val close = { visible.targetState = false }
    if (!visible.targetState && visible.isIdle) LaunchedEffect(Unit) { onDismiss() }
    // A separate window keeps gestures, accessibility focus and Back away from the session drawer.
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BackHandler(onBack = close)
        AnimatedVisibility(
            visibleState = visible,
            enter = slideInHorizontally(tween(if (motion) 220 else 0)) { it / 5 } + fadeIn(tween(if (motion) 180 else 0)),
            exit = slideOutHorizontally(tween(if (motion) 160 else 0)) { it / 5 } + fadeOut(tween(if (motion) 160 else 0)),
        ) {
            val child = inspection.child
            val dark = colors.bg.luminance() < 0.5f
            val accent = subagentColor(child.colorSeed(), dark)
            Column(
                Modifier.fillMaxSize().background(colors.bg).safeDrawingPadding().padding(6.dp)
                    .clip(ChatShapes.panel).background(colors.surf).background(accent.copy(alpha = 0.05f))
                    .border(1.dp, accent.copy(alpha = 0.55f), ChatShapes.panel).testTag("chat:subagent"),
            ) {
                Box(Modifier.fillMaxWidth().height(4.dp).background(accent))
                SubagentHeader(child, accent, colors, close)
                if (inspection.siblings.size > 1) SubagentTabs(inspection, dark, colors, onSelect)
                Box(Modifier.fillMaxWidth().height(1.dp).background(colors.rule))
                key(child.id) { SubagentBody(child, accent, colors) }
            }
        }
    }
}

@Composable
private fun SubagentHeader(child: Subagent, accent: Color, colors: ChatColors, close: () -> Unit) {
    val status = child.statusWord()
    val tint = when (child.graphic) {
        SubagentGraphic.Spinner -> accent
        SubagentGraphic.Done -> colors.done
        SubagentGraphic.Failed -> colors.err
        SubagentGraphic.Stopped -> colors.blocked
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = close, modifier = Modifier.testTag("chat:subagent:back")) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_subagent_back), tint = colors.text)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (child.status == SubagentStatus.Running) SubagentDot(accent, true)
                else SubagentGlyph(child, status, colors)
                Text(child.displayName, Modifier.weight(1f, fill = false).semantics { heading() },
                    style = ChatType.toolName.copy(color = colors.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
                child.type?.let { SubagentRole(it, accent) }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusLabel(status, tint, dot = false, compact = true)
                val metrics = child.metrics
                if (metrics.isNotEmpty()) Text(metrics, style = ChatType.meta.copy(color = colors.muted, fontFeatureSettings = "tnum"))
            }
        }
        IconButton(onClick = close, modifier = Modifier.testTag("chat:subagent:close")) {
            Icon(Icons.Default.Close, stringResource(R.string.close), tint = colors.text)
        }
    }
}

@Composable
private fun SubagentTabs(inspection: SubagentInspection, dark: Boolean, colors: ChatColors, onSelect: (String) -> Unit) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = inspection.siblings.indexOf(inspection.child))
    LazyRow(
        Modifier.fillMaxWidth().selectableGroup(), state = state,
        contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(inspection.siblings, key = { it.id }) { sibling ->
            val selected = sibling.id == inspection.child.id
            val color = subagentColor(sibling.colorSeed(), dark)
            Box(
                Modifier.height(48.dp).widthIn(min = 48.dp, max = 192.dp)
                    .selectable(selected, role = Role.Tab) { onSelect(sibling.id) },
                contentAlignment = Alignment.Center,
            ) {
                Text(sibling.displayName,
                    Modifier.background(if (selected) color.copy(alpha = 0.15f) else colors.bg, CircleShape)
                        .border(1.dp, if (selected) color else colors.border, CircleShape).padding(horizontal = 12.dp, vertical = 6.dp),
                    style = ChatType.label.copy(color = if (selected && dark) color else colors.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun SubagentBody(child: Subagent, accent: Color, colors: ChatColors) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        child.task?.let { task ->
            ChatCard(colors) {
                Text(stringResource(R.string.chat_subagent_task), style = ChatType.label.copy(color = accent))
                Text(task, style = ChatType.body.copy(color = colors.text))
            }
        }
        child.stage?.let { stage ->
            Row(
                Modifier.fillMaxWidth().background(accent.copy(alpha = 0.1f), ChatShapes.panel).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (child.alive) SubagentDot(accent, child.status == SubagentStatus.Running)
                Text(stage, style = ChatType.meta.copy(color = colors.text))
            }
        }
        val output = child.outputText
        if (!output.isNullOrBlank()) {
            FullOutput(output, "", colors) { Markdown(output, colors, selectable = false) }
        }
    }
}
