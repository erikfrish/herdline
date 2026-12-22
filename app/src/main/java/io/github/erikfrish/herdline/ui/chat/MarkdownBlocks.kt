package io.github.erikfrish.herdline.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.chat.tsp.tspIcon
import io.github.erikfrish.herdline.ui.components.motionAllowed

enum class StepStatus { Done, Failed, Pending }
data class MdStep(val status: StepStatus, val body: List<MdBlock>)
data class MdStat(val value: String, val label: String, val before: String? = null)
data class MdNode(val name: String, val comment: String?, val children: List<MdNode>) {
    val directory get() = name.endsWith('/')
}

private const val TONES = "note|tip|important|warning|caution|insight"
private val opener = Regex("""^(:{3,})(steps|timeline|stats|metrics|tree|cards|grid|card|tabs|tab|columns|column|details|fold|$TONES)(?=\s|\[|$)(.*)$""", RegexOption.IGNORE_CASE)
private val alert = Regex("""^>\s*\[!($TONES)]\s*(.*)$""", RegexOption.IGNORE_CASE)
private val details = Regex("""^<details(?:\s+([^>]*))?>""", RegexOption.IGNORE_CASE)
private val openAttribute = Regex("""(?:^|\s)open(?:\s|=|$)""", RegexOption.IGNORE_CASE)
private val summary = Regex("""^\s*<summary>(.*?)</summary>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val item = Regex("""^(\s*)(?:[-+*]|\d+[.)])\s+(.*)$""")
private val statusMark = Regex("""^(✓|✗|○|\[[xX ]])\s*""")
private val labelSeparator = Regex("[·|—]")
private val change = Regex("→|->")
private val commentSeparator = Regex("""\s+[—#]\s*| {2,}""")

/** Shared by streaming and block parsing. Zero denotes an HTML fence. */
internal class MarkdownFences {
    private val stack = mutableListOf<Int>()
    private var code: String? = null
    val empty get() = stack.isEmpty() && code == null
    val inDetails get() = stack.lastOrNull() == 0

    fun consume(line: String) {
        val marker = code
        if (marker != null) {
            if (line.startsWith(marker)) code = null
        } else if (line.startsWith("```") || line.startsWith("~~~")) {
            code = line.take(3)
        } else if (line.startsWith(":::")) {
            val width = line.trimEnd().length
            if (line.take(width).all { it == ':' }) {
                // An exact outer close also terminates any unfinished children.
                val at = stack.lastIndexOf(width).takeIf { it >= 0 } ?: stack.indexOfLast { it in 3 until width }
                if (at >= 0) stack.subList(at, stack.size).clear()
            } else opener.matchEntire(line)?.let { stack.add(it.groupValues[1].length) }
        } else {
            if (line.startsWith('<') && details.containsMatchIn(line)) stack.add(0)
            if (inDetails && line.trimEnd().endsWith("</details>", ignoreCase = true)) stack.removeAt(stack.lastIndex)
        }
    }
}

internal fun parseDirective(lines: List<String>, start: Int, depth: Int): Pair<MdBlock, Int>? {
    val first = lines[start].trimStart()
    var next = start + 1
    if (first.startsWith('>')) {
        val match = alert.matchEntire(first) ?: return null
        val body = mutableListOf<String>()
        while (next < lines.size && lines[next].trimStart().startsWith('>')) {
            body += lines[next++].trimStart().drop(1).removePrefix(" ")
        }
        return MdBlock.Callout(match.groupValues[1].lowercase(), match.groupValues[2].trim(), parseMarkdown(body, depth)) to next
    }
    val html = details.find(first)
    val match = html ?: opener.matchEntire(first) ?: return null
    val fences = MarkdownFences()
    fences.consume(first)
    while (!fences.empty && next < lines.size) fences.consume(lines[next++].trimStart())
    if (html != null) {
        val raw = lines.subList(start, next).joinToString("\n").trim().drop(html.value.length)
        val content = if (fences.empty) raw.dropLast("</details>".length) else raw
        val heading = summary.find(content)
        val body = content.drop(heading?.value?.length ?: 0).lines()
        return MdBlock.Details(heading?.groupValues?.get(1)?.trim().orEmpty(), parseMarkdown(body, depth),
            openAttribute.containsMatchIn(html.groupValues[1])) to next
    }
    val kind = match.groupValues[2].lowercase()
    val title = match.groupValues[3].trim().removeSurrounding("[", "]").trim()
    val body = lines.subList(start + 1, if (fences.empty) next - 1 else next)
    fun children() = parseMarkdown(body, depth)
    val block = when (kind) {
        "steps", "timeline" -> MdBlock.Steps(steps(body, depth))
        "stats", "metrics" -> MdBlock.Stats(body.mapNotNull { line ->
            val text = item.matchEntire(line)?.groupValues?.get(2) ?: line.trim().ifEmpty { return@mapNotNull null }
            val parts = text.split(labelSeparator, limit = 2)
            val values = parts.first().split(change, limit = 2)
            MdStat(values.last().trim(), parts.getOrNull(1)?.trim().orEmpty(), values.first().trim().takeIf { values.size > 1 })
        })
        "tree" -> tree(body)
        "card" -> MdBlock.Card(title, children())
        "tab" -> MdBlock.Tab(title, children())
        "column" -> MdBlock.Column(title, children())
        "cards", "grid" -> MdBlock.Cards(cards(children()))
        "tabs" -> MdBlock.Tabs(children().map { it as? MdBlock.Tab ?: MdBlock.Tab("", listOf(it)) })
        "columns" -> MdBlock.Columns(children().map { it as? MdBlock.Column ?: MdBlock.Column("", listOf(it)) })
        "details", "fold" -> MdBlock.Details(title, children())
        else -> MdBlock.Callout(kind, title, children())
    }
    return block to next
}

private fun steps(lines: List<String>, depth: Int): List<MdStep> = buildList {
    val fences = MarkdownFences()
    var indent: Int? = null
    var status = StepStatus.Pending
    val body = mutableListOf<String>()
    fun flush() {
        if (body.any { it.isNotBlank() }) add(MdStep(status, parseMarkdown(body, depth)))
        body.clear()
    }
    for (line in lines) {
        val bullet = if (fences.empty) item.matchEntire(line) else null
        if (bullet != null && bullet.groupValues[1].length <= (indent ?: Int.MAX_VALUE)) {
            flush()
            indent = bullet.groupValues[1].length
            val text = bullet.groupValues[2]
            val mark = statusMark.find(text)
            status = when (mark?.groupValues?.get(1)) {
                "✓", "[x]", "[X]" -> StepStatus.Done
                "✗" -> StepStatus.Failed
                else -> StepStatus.Pending
            }
            body += text.drop(mark?.value?.length ?: 0)
        } else body += line.removePrefix("  ")
        fences.consume(body.last().trimStart())
    }
    flush()
}

private fun tree(lines: List<String>): MdBlock {
    fun literal() = MdBlock.Code("", lines.joinToString("\n"))
    val roots = mutableListOf<MdNode>()
    val parents = mutableListOf(-1 to roots)
    for (line in lines) {
        if (line.isBlank()) continue
        val match = item.matchEntire(line) ?: return literal()
        val indent = match.groupValues[1].length
        while (parents.last().first >= indent) parents.removeAt(parents.lastIndex)
        val parts = match.groupValues[2].trim().split(commentSeparator, limit = 2)
        val children = mutableListOf<MdNode>()
        val node = MdNode(parts.first(), parts.getOrNull(1), children)
        parents.last().second.add(node)
        if (node.directory && parents.size < 32) parents.add(indent to children)
    }
    return if (roots.isEmpty()) literal() else MdBlock.Tree(roots)
}

private fun cards(blocks: List<MdBlock>): List<MdBlock.Card> = buildList {
    val headings = blocks.any { it is MdBlock.Heading }
    var index = 0
    while (index < blocks.size) {
        val block = blocks[index++]
        if (block is MdBlock.Card) {
            add(block)
            continue
        }
        val title = when {
            block is MdBlock.Heading -> block.text
            !headings && block is MdBlock.Bullet -> block.text.substringBefore('\n')
            else -> ""
        }
        val body = mutableListOf<MdBlock>()
        if (title.isEmpty()) body += block
        else if (block is MdBlock.Bullet && '\n' in block.text) body += MdBlock.Paragraph(block.text.substringAfter('\n'))
        while (index < blocks.size) {
            val child = blocks[index]
            if (child is MdBlock.Card || child is MdBlock.Heading || (!headings && child is MdBlock.Bullet && child.depth == 0)) break
            body += child
            index++
        }
        add(MdBlock.Card(title, body))
    }
}

private typealias Body = @Composable (List<MdBlock>) -> Unit
private val panelShape = RoundedCornerShape(12.dp)

@Composable
internal fun DirectiveBlock(block: MdBlock.Directive, colors: ChatColors, modifier: Modifier, render: Body) {
    Column(modifier.fillMaxWidth()) {
        when (block) {
            is MdBlock.Steps -> Stepper(block.items, colors, render)
            is MdBlock.Tree -> TreeRows(block.roots, colors, 0)
            is MdBlock.Stats -> Tiles(block.items, 280.dp) { stat ->
                Panel(colors) {
                    stat.before?.let { Text(it, color = colors.muted, textDecoration = TextDecoration.LineThrough) }
                    Text(stat.value, style = MaterialTheme.typography.headlineSmall, color = colors.text, fontWeight = FontWeight.Bold)
                    Text(stat.label, style = MaterialTheme.typography.bodySmall, color = colors.muted)
                }
            }
            is MdBlock.Cards -> Tiles(block.cards, 360.dp) { card -> Panel(colors) { Section(card.title, card.body, colors, render) } }
            is MdBlock.Card -> Panel(colors) { Section(block.title, block.body, colors, render) }
            is MdBlock.Columns -> Tiles(block.columns, 480.dp) { Section(it.title, it.body, colors, render) }
            is MdBlock.Column -> Section(block.title, block.body, colors, render)
            is MdBlock.Tab -> Section(block.title, block.body, colors, render)
            is MdBlock.Tabs -> Tabs(block.tabs, colors, render)
            is MdBlock.Details -> Panel(colors) {
                var expanded by rememberSaveable(block.title, block.open) { mutableStateOf(block.open) }
                Disclosure(expanded, colors, { expanded = !expanded }) {
                    Text(block.title.ifEmpty { stringResource(R.string.md_details) }, color = colors.text, fontWeight = FontWeight.SemiBold)
                }
                if (expanded) render(block.body)
            }
            is MdBlock.Callout -> Callout(block, colors, render)
        }
    }
}

@Composable
private fun Panel(colors: ChatColors, content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = panelShape, color = colors.surf, border = BorderStroke(1.dp, colors.border), shadowElevation = 1.dp) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) { content() }
    }
}

@Composable
private fun Section(title: String, body: List<MdBlock>, colors: ChatColors, render: Body) {
    if (title.isNotBlank()) Text(title, Modifier.padding(bottom = 6.dp), color = colors.text, fontWeight = FontWeight.Bold)
    render(body)
}

@Composable
private fun <T> Tiles(items: List<T>, breakpoint: Dp, tile: @Composable (T) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= breakpoint && items.size > 1) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (start in items.indices step columns) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(columns) { offset ->
                        Column(Modifier.weight(1f)) { if (start + offset < items.size) tile(items[start + offset]) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Stepper(items: List<MdStep>, colors: ChatColors, render: Body) {
    items.forEachIndexed { index, step ->
        val (color, label) = when (step.status) {
            StepStatus.Done -> colors.done to R.string.chat_tool_done
            StepStatus.Failed -> colors.err to R.string.chat_marker_failed
            StepStatus.Pending -> colors.muted to R.string.chat_subagents_pending
        }
        val last = index == items.lastIndex
        Row(Modifier.fillMaxWidth().drawBehind {
            val x = 13.dp.toPx()
            if (!last) drawLine(colors.rule, Offset(x, x * 2), Offset(x, size.height), 1.dp.toPx())
        }) {
            val state = stringResource(label)
            Box(Modifier.size(26.dp).border(1.5.dp, color, CircleShape).semantics { stateDescription = state }, contentAlignment = Alignment.Center) {
                if (step.status == StepStatus.Pending) Text("${index + 1}", style = MaterialTheme.typography.labelSmall, color = colors.muted)
                else Icon(if (step.status == StepStatus.Done) Icons.Default.Check else Icons.Default.Close, null, Modifier.size(18.dp), tint = color)
            }
            Column(Modifier.weight(1f).padding(start = 10.dp, bottom = if (last) 0.dp else 14.dp)) { render(step.body) }
        }
    }
}

@Composable
private fun Disclosure(expanded: Boolean, colors: ChatColors, toggle: () -> Unit, label: @Composable () -> Unit) {
    val state = stringResource(if (expanded) R.string.chat_state_expanded else R.string.chat_state_collapsed)
    val target = if (expanded) 180f else 0f
    val angle = if (motionAllowed()) animateFloatAsState(target, tween(160), label = "Disclosure").value else target
    DisableSelection {
        Row(Modifier.fillMaxWidth().clip(panelShape).clickable(role = Role.Button, onClick = toggle)
            .semantics { stateDescription = state }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(20.dp).rotate(angle), tint = colors.muted)
            Spacer(Modifier.width(6.dp))
            label()
        }
    }
}

@Composable
private fun TreeRows(nodes: List<MdNode>, colors: ChatColors, depth: Int) {
    nodes.forEach { node ->
        var expanded by rememberSaveable(node.name) { mutableStateOf(true) }
        val label: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(tspIcon(if (node.directory) "folder" else "file"), null, Modifier.size(18.dp), tint = colors.accentText)
                Column {
                    Text(node.name, color = colors.text, style = ChatType.body, fontFamily = FontFamily.Monospace)
                    node.comment?.let { Text(it, color = colors.muted, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        Column(Modifier.padding(start = (depth.coerceAtMost(6) * 14).dp)) {
            if (node.directory) Disclosure(expanded, colors, { expanded = !expanded }, label)
            else Box(Modifier.padding(start = 26.dp, top = 4.dp, bottom = 4.dp)) { label() }
        }
        if (expanded && node.directory) TreeRows(node.children, colors, depth + 1)
    }
}

@Composable
private fun Tabs(tabs: List<MdBlock.Tab>, colors: ChatColors, render: Body) {
    if (tabs.isEmpty()) return
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val active = selected.coerceAtMost(tabs.lastIndex)
    DisableSelection {
        Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            tabs.forEachIndexed { index, tab ->
                val current = index == active
                Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(CircleShape)
                    .background(if (current) colors.codeChip else colors.surf)
                    .border(1.dp, if (current) colors.accentText else colors.border, CircleShape)
                    .selectable(current, role = Role.Tab, onClick = { selected = index }).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                    Text(tab.title.ifEmpty { "${index + 1}" }, color = if (current) colors.accentText else colors.text,
                        fontWeight = if (current) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
    key(active) { render(tabs[active].body) }
}

@Composable
private fun Callout(block: MdBlock.Callout, colors: ChatColors, render: Body) {
    val (accent, icon, title) = when (block.kind) {
        "tip" -> Triple(colors.done, tspIcon("lightbulb"), R.string.md_tip)
        "insight" -> Triple(colors.accentText, tspIcon("lightbulb"), R.string.md_insight)
        "important" -> Triple(colors.accentText, Icons.Default.Star, R.string.md_important)
        "warning" -> Triple(colors.blocked, Icons.Default.Warning, R.string.md_warning)
        "caution" -> Triple(colors.err, Icons.Default.Warning, R.string.md_caution)
        else -> Triple(colors.working, Icons.Default.Info, R.string.md_note)
    }
    Column(Modifier.fillMaxWidth().clip(panelShape).background(colors.surf).background(accent.copy(alpha = 0.06f)).drawBehind {
        drawLine(accent, Offset(1.5.dp.toPx(), 0f), Offset(1.5.dp.toPx(), size.height), 3.dp.toPx())
    }.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, if (block.title.isBlank()) null else stringResource(title), Modifier.size(20.dp), tint = accent)
            Text(block.title.ifBlank { stringResource(title) }, color = colors.text, fontWeight = FontWeight.Bold)
        }
        render(block.body)
    }
}
