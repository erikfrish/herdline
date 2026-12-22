package io.github.erikfrish.herdline.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class MermaidNode(val id: String, val label: String, val shape: Char = '[')
internal data class MermaidEdge(val from: String, val to: String, val label: String = "")
internal data class MermaidModel(val direction: String, val nodes: List<MermaidNode>, val edges: List<MermaidEdge>, val sequence: Boolean = false)

internal fun parseMermaid(source: String): MermaidModel? {
    val lines = source.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("%%") }
    val head = lines.firstOrNull() ?: return null
    if (head.startsWith("sequenceDiagram", true)) {
        val names = lines.drop(1).mapNotNull { Regex("^(?:participant|actor)\\s+(\\S+)(?:\\s+as\\s+(.+))?", RegexOption.IGNORE_CASE).find(it)?.let { m -> MermaidNode(m.groupValues[1], m.groupValues[2].ifEmpty { m.groupValues[1] }) } }.distinctBy { it.id }
        val edges = lines.drop(1).mapNotNull { Regex("^(\\S+)\\s*(-{1,2}>{1,2})\\s*(\\S+)\\s*:\\s*(.*)$").find(it)?.let { m -> MermaidEdge(m.groupValues[1], m.groupValues[3], m.groupValues[4]) } }
        return MermaidModel("LR", names, edges, true)
    }
    if (!head.startsWith("flowchart", true) && !head.startsWith("graph", true) && !head.startsWith("stateDiagram", true)) return null
    val direction = head.substringAfter(' ', "TD").trim().ifEmpty { "TD" }
    val nodes = linkedMapOf<String, MermaidNode>(); val edges = mutableListOf<MermaidEdge>()
    val edge = Regex("^(.+?)\\s*(?:-->|-.->|==>)\\s*(?:\\|([^|]*)\\|\\s*)?(.+?)(?:\\s*:\\s*(.*))?$")
    fun node(raw: String): String {
        val x = raw.trim(); val m = Regex("^([\\w*]+)\\s*([\\[({].*[\\]})])$").find(x)
        val id = m?.groupValues?.get(1) ?: x; val body = m?.groupValues?.get(2)
        if (id != "[*]") nodes.putIfAbsent(id, MermaidNode(id, body?.drop(1)?.dropLast(1) ?: id, body?.firstOrNull() ?: '['))
        return id
    }
    lines.drop(1).forEach { line ->
        if (line.equals("end", true) || line.startsWith("subgraph", true)) return@forEach
        val m = edge.find(line)
        if (m != null) edges += MermaidEdge(node(m.groupValues[1]), node(m.groupValues[3]), (m.groupValues[2] ?: m.groupValues[4] ?: "").trim())
    }
    return MermaidModel(direction, nodes.values.toList(), edges)
}

@Composable
internal fun MermaidCodeBlock(code: String, colors: ChatColors, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var showCode by rememberSaveable(code) { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val model = remember(code) { parseMermaid(code) }
    Column(modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(colors.codeBg).border(1.dp, colors.border, MaterialTheme.shapes.medium).testTag("chat:mermaid")) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            Text("mermaid", style = ChatType.codeBar.copy(color = colors.muted), modifier = Modifier.weight(1f))
            if (model != null) {
                TextButton(onClick = { showCode = !showCode }) { Text(if (showCode) "Diagram" else "Code") }
            }
            TextButton(onClick = {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("mermaid", code))
                copied = true
            }) { Text(if (copied) "Copied" else "Copy") }
        }
        if (showCode || model == null) {
            CodeBlock(code, colors, "mermaid", Modifier.padding(8.dp))
        } else {
            MermaidCanvas(model, colors)
        }
    }
}

@Composable
private fun MermaidCanvas(model: MermaidModel, colors: ChatColors) {
    val measure = rememberTextMeasurer()
    val horizontal = model.sequence || model.direction.equals("LR", true) || model.direction.equals("RL", true)
    val nodeCount = model.nodes.size.coerceAtLeast(1)
    val widthDp = if (horizontal) (nodeCount * 144 + 32).coerceAtLeast(300) else 320
    val heightDp = when {
        model.sequence -> (model.edges.size * 52 + 96).coerceAtLeast(160)
        horizontal -> 150
        else -> (nodeCount * 76 + 32).coerceAtLeast(160)
    }
    val labelStyle = TextStyle(color = colors.text, fontSize = 12.sp)
    val edgeStyle = TextStyle(color = colors.muted, fontSize = 11.sp)
    Box(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp)) {
        Canvas(Modifier.width(widthDp.dp).height(heightDp.dp)) {
            val boxW = 112.dp.toPx()
            val boxH = 38.dp.toPx()
            val r = CornerRadius(10.dp.toPx(), 10.dp.toPx())
            val stroke = Stroke(width = 1.5.dp.toPx())
            val arrowLen = 8.dp.toPx()
            if (model.sequence) {
                val xs = model.nodes.mapIndexed { i, n -> n.id to (16.dp.toPx() + boxW / 2f + i * 144.dp.toPx()) }.toMap()
                val topY = 24.dp.toPx()
                val bottomY = size.height - 12.dp.toPx()
                model.nodes.forEach { n ->
                    val cx = xs[n.id] ?: return@forEach
                    drawLine(colors.rule, Offset(cx, topY + boxH / 2f), Offset(cx, bottomY), strokeWidth = 1.dp.toPx())
                    val topLeft = Offset(cx - boxW / 2f, topY - boxH / 2f)
                    drawRoundRect(color = colors.surf, topLeft = topLeft, size = Size(boxW, boxH), cornerRadius = r)
                    drawRoundRect(color = colors.accent, topLeft = topLeft, size = Size(boxW, boxH), cornerRadius = r, style = stroke)
                    val m = measure.measure(n.label, style = labelStyle)
                    drawText(m, topLeft = Offset(cx - m.size.width / 2f, topY - m.size.height / 2f))
                }
                model.edges.forEachIndexed { idx, e ->
                    val x1 = xs[e.from] ?: return@forEachIndexed
                    val x2 = xs[e.to] ?: return@forEachIndexed
                    val y = topY + boxH / 2f + 28.dp.toPx() + idx * 50.dp.toPx()
                    drawLine(colors.accent, Offset(x1, y), Offset(x2, y), strokeWidth = 1.5.dp.toPx())
                    val dir = if (x2 >= x1) 1f else -1f
                    val head = Path().apply {
                        moveTo(x2, y)
                        lineTo(x2 - dir * arrowLen, y - arrowLen * 0.55f)
                        lineTo(x2 - dir * arrowLen, y + arrowLen * 0.55f)
                        close()
                    }
                    drawPath(head, colors.accent)
                    if (e.label.isNotEmpty()) {
                        val m = measure.measure(e.label, style = edgeStyle)
                        drawText(m, topLeft = Offset((x1 + x2) / 2f - m.size.width / 2f, y - m.size.height - 3.dp.toPx()))
                    }
                }
                return@Canvas
            }
            val pos = model.nodes.mapIndexed { i, n ->
                n.id to if (horizontal) {
                    Offset(16.dp.toPx() + boxW / 2f + i * 144.dp.toPx(), size.height / 2f)
                } else {
                    Offset(size.width / 2f, 24.dp.toPx() + boxH / 2f + i * 74.dp.toPx())
                }
            }.toMap()
            model.edges.forEach { e ->
                val a = pos[e.from] ?: return@forEach
                val b = pos[e.to] ?: return@forEach
                val dx = b.x - a.x
                val dy = b.y - a.y
                val angle = kotlin.math.atan2(dy.toDouble(), dx.toDouble()).toFloat()
                val start = Offset(a.x + kotlin.math.cos(angle) * (if (horizontal) boxW / 2f else boxH / 2f), a.y + kotlin.math.sin(angle) * (if (horizontal) boxW / 2f else boxH / 2f))
                val end = Offset(b.x - kotlin.math.cos(angle) * (if (horizontal) boxW / 2f else boxH / 2f), b.y - kotlin.math.sin(angle) * (if (horizontal) boxW / 2f else boxH / 2f))
                drawLine(colors.rule, start, end, strokeWidth = 1.5.dp.toPx())
                val head = Path().apply {
                    moveTo(end.x, end.y)
                    lineTo(end.x - arrowLen * kotlin.math.cos(angle - 0.5f), end.y - arrowLen * kotlin.math.sin(angle - 0.5f))
                    lineTo(end.x - arrowLen * kotlin.math.cos(angle + 0.5f), end.y - arrowLen * kotlin.math.sin(angle + 0.5f))
                    close()
                }
                drawPath(head, colors.accent)
                if (e.label.isNotEmpty()) {
                    val m = measure.measure(e.label, style = edgeStyle)
                    drawText(m, topLeft = Offset((start.x + end.x) / 2f - m.size.width / 2f, (start.y + end.y) / 2f - m.size.height - 2.dp.toPx()))
                }
            }
            model.nodes.forEach { n ->
                val p = pos[n.id] ?: return@forEach
                val topLeft = Offset(p.x - boxW / 2f, p.y - boxH / 2f)
                val corner = if (n.shape == '(') CornerRadius(boxH / 2f, boxH / 2f) else r
                drawRoundRect(color = colors.surf, topLeft = topLeft, size = Size(boxW, boxH), cornerRadius = corner)
                drawRoundRect(color = colors.accent, topLeft = topLeft, size = Size(boxW, boxH), cornerRadius = corner, style = stroke)
                val m = measure.measure(n.label, style = labelStyle)
                drawText(m, topLeft = Offset(p.x - m.size.width / 2f, p.y - m.size.height / 2f))
            }
        }
    }
}
