package io.github.erikfrish.herdline.ui.chat.tsp

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.erikfrish.herdline.ui.chat.Markdown

/** The node omp has focused (the ask's own-answer field takes the keyboard when it appears). */
val LocalTspFocus = compositionLocalOf<String?> { null }

private fun gap(name: String?): Dp = when (name) {
    "none" -> 0.dp
    "xs" -> 2.dp
    "sm" -> 6.dp
    "md" -> 10.dp
    "lg" -> 16.dp
    else -> 6.dp
}

private val ANSI = Regex("\u001b\\[[0-9;?]*[ -/]*[@-~]")

/** Text for a node nothing here draws: its own words, then those of its children. */
fun tspFallbackText(n: TspNode): String {
    if (n.hidden) return ""
    val own = listOf("head", "title", "label", "text", "spans", "target")
        .firstNotNullOfOrNull { k -> plainText(n.text(k)).takeIf { it.isNotBlank() } }
    val inner = n.children.map(::tspFallbackText).filter { it.isNotBlank() }
    return (listOfNotNull(own) + inner).joinToString("\n")
}

/** Draws a TSP node and what it holds; kinds not known here fall back to their plain text. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TspNodeView(n: TspNode, c: TspColors, live: TspLive, modifier: Modifier = Modifier) {
    if (n.hidden) return
    val click = n.click
    val tap = if (click != null) modifier.clickable { live.click(n, click) } else modifier
    // The list that holds the option items is the one a pick names; older omp nests more lists and sections around it.
    if (n.kind == "list" && n.role == "omp.ask.options" && n.children.any { it.kind == "item" }) return TspAskOptions(n, c, live, modifier)
    when (n.kind) {
        "col", "section", "overlay", "tray" -> {
            Column(tap, verticalArrangement = Arrangement.spacedBy(gap(n.str("gap"))), horizontalAlignment = when (n.str("align")) {
                "center" -> Alignment.CenterHorizontally
                "end" -> Alignment.End
                else -> Alignment.Start
            }) {
                if (n.kind == "section" && n.has("head")) TspText(n.text("head"), c, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium), color = c.text)
                for (ch in n.shown) TspNodeView(ch, c, live)
            }
        }
        "card" -> TspCard(n, c, live, modifier)
        "row" -> {
            val align = when (n.str("align")) {
                "start" -> Alignment.Top
                "end" -> Alignment.Bottom
                else -> Alignment.CenterVertically
            }
            val arrange = when (n.str("justify")) {
                "between" -> Arrangement.SpaceBetween
                "end" -> Arrangement.spacedBy(gap(n.str("gap")), Alignment.End)
                else -> Arrangement.spacedBy(gap(n.str("gap")))
            }
            val buttons = n.shown.filter { it.kind != "spacer" }
            if (n.role == "omp.actions" || buttons.isNotEmpty() && buttons.all { it.kind == "button" }) {
                // Actions wrap onto further lines rather than squeeze; the primary one comes last, at the end.
                FlowRow(
                    tap.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    for (b in buttons.sortedBy { if (it.str("variant") == "primary") 1 else 0 }) TspNodeView(b, c, live)
                }
            } else if (n.bool("wrap")) {
                FlowRow(tap, horizontalArrangement = Arrangement.spacedBy(gap(n.str("gap"))), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (ch in n.shown) TspNodeView(ch, c, live)
                }
            } else {
                Row(if (n.role == "omp.actions") tap.fillMaxWidth() else tap, horizontalArrangement = arrange, verticalAlignment = align) {
                    for (ch in n.shown) {
                        val grow = ch.double("grow") ?: 0.0
                        TspNodeView(ch, c, live, if (grow > 0.0) Modifier.weight(grow.toFloat()) else Modifier)
                    }
                }
            }
        }
        "spacer" -> Spacer(modifier.height(when (n.str("size")) { "none" -> 0.dp; "xs" -> 2.dp; "sm" -> 6.dp; "md" -> 12.dp; "lg" -> 20.dp; else -> 8.dp }))
        "rule" -> if (n.has("label")) {
            Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HorizontalDivider(Modifier.weight(1f), color = c.outline)
                TspText(n.text("label"), c, style = TextStyle(fontSize = 11.5.sp), color = c.dim)
                HorizontalDivider(Modifier.weight(1f), color = c.outline)
            }
        } else HorizontalDivider(modifier.padding(vertical = 4.dp), color = c.outline)
        "text" -> TspTextNode(n, c, tap)
        "md" -> n.str("text")?.takeIf { it.isNotBlank() }?.let { Markdown(it, c.chat, modifier, dense = true) }
        "code", "ansi", "json", "math" -> {
            val text = (if (n.kind == "json") n.props.opt("value")?.toString() else n.str("text")).orEmpty().replace(ANSI, "").trimEnd('\n')
            if (text.isNotEmpty()) Text(
                text, tap.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.chat.codeBg).horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
                color = c.text, style = monoStyle(12.5.sp, 18.sp), softWrap = false,
            )
        }
        "diff" -> TspDiff(n, c, modifier)
        "kv" -> TspKeyValues(n, c, modifier)
        "table" -> TspTable(n, c, live, modifier)
        "badge" -> TspBadgeChip(n.str("text").orEmpty(), c.tone(toneOf(n.str("tone"))) ?: c.muted, tap)
        "icon" -> Text(tspGlyph(n.str("name")), tap, color = c.tone(toneOf(n.str("tone"))) ?: c.muted, fontSize = 14.sp)
        "button" -> TspButton(n, c, live, modifier)
        "kbd" -> Row(tap, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            for (k in n.arr("keys")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()) TspBadgeChip(k, c.muted, Modifier)
        }
        "meter" -> TspMeterNode(n, c, tap)
        "progress" -> Column(tap, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (n.has("label")) TspText(n.text("label"), c, style = TextStyle(fontSize = 12.sp), color = c.muted)
            TspBar((n.double("value") ?: 0.0).toFloat(), c.accent, c, Modifier.fillMaxWidth().height(4.dp))
        }
        "rate" -> n.double("value")?.let { Text(rateText(it, n.str("unit")), tap, color = c.muted, style = monoStyle(11.5.sp)) }
        "effort" -> Text(effortGlyph(n.str("level")), tap, color = c.accent, fontSize = 13.sp)
        "spinner" -> Row(tap, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = c.accent)
            if (n.has("label")) TspText(n.text("label"), c, style = TextStyle(fontSize = 13.sp), color = c.muted)
        }
        "list" -> Column(tap, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            val items = n.shown
            if (items.isEmpty()) n.str("empty")?.let { Text(it, color = c.muted, fontSize = 13.sp, modifier = Modifier.padding(8.dp)) }
            for (ch in items) if (ch.kind == "item") TspListItem(ch, n, c, live) else TspNodeView(ch, c, live)
        }
        "item" -> TspListItem(n, n, c, live)
        "tabs" -> Row(tap.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val items = n.arr("items")
            for (i in 0 until (items?.length() ?: 0)) {
                val it = items?.optJSONObject(i) ?: continue
                val on = it.optString("id") == n.str("active")
                TspPill(plainText(parseTspText(it.opt("label"))), on, c) { live.send(TspEvents.select(n.id, it.optString("id"))) }
            }
        }
        "input", "editor" -> TspInput(n, c, live, modifier)
        "toast" -> Column(modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.surface).padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(n.str("text").orEmpty(), color = c.text, fontSize = 13.sp)
            n.str("sub")?.let { Text(it, color = c.muted, fontSize = 12.sp) }
        }
        else -> tspFallbackText(n).takeIf { it.isNotBlank() }?.let { Text(it, tap, color = c.muted, fontSize = 13.sp, lineHeight = 18.sp) }
    }
}

@Composable
private fun TspTextNode(n: TspNode, c: TspColors, modifier: Modifier) {
    val role = n.role
    val style = when {
        role == "omp.ask.legend" -> TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium)
        role == "omp.ask.card.tag" -> TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
        else -> TextStyle(fontSize = 14.sp, lineHeight = 20.sp)
    }
    val lines = n.int("lines") ?: if (n.str("wrap") == "none" || n.bool("truncate")) 1 else Int.MAX_VALUE
    val color = c.tone(toneOf(n.str("tone"))) ?: c.text
    TspText(n.words(), c, modifier, style, color, maxLines = lines)
}

@Composable
private fun TspCard(n: TspNode, c: TspColors, live: TspLive, modifier: Modifier) {
    val headNode = n.str("head")?.let { id -> n.children.firstOrNull { it.id == id } }
    val bare = n.str("variant") == "bare"
    val border = if (n.bool("selected")) c.accent else c.tone(toneOf(n.str("tone"))) ?: c.outline
    val box = if (bare) modifier else modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).border(1.dp, border, RoundedCornerShape(8.dp)).background(c.surface)
    Column(box.padding(if (bare) 0.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (headNode != null) TspNodeView(headNode, c, live)
        else if (n.has("head")) TspText(n.text("head"), c, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium))
        for (ch in n.shown) if (ch !== headNode) TspNodeView(ch, c, live)
    }
}

@Composable
internal fun TspBadgeChip(text: String, color: Color, modifier: Modifier) {
    Text(
        text, modifier.border(1.dp, color, RoundedCornerShape(9.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
        color = color, fontSize = 10.5.sp, lineHeight = 14.sp, maxLines = 1,
    )
}

@Composable
internal fun TspPill(label: String, on: Boolean, c: TspColors, onClick: () -> Unit) {
    Text(
        label,
        Modifier.clip(CircleShape).background(if (on) c.hover else Color.Transparent).border(1.dp, if (on) c.accent else c.outline, CircleShape)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 5.dp),
        color = if (on) c.text else c.muted, fontSize = 12.5.sp, maxLines = 1,
    )
}

/** A thin value bar: [value] of its width in [color]. */
@Composable
internal fun TspBar(value: Float, color: Color, c: TspColors, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(2.dp)).background(c.hover)) {
        Box(Modifier.fillMaxWidth(value.coerceIn(0f, 1f)).fillMaxHeight().background(color))
    }
}

@Composable
private fun TspMeterNode(n: TspNode, c: TspColors, modifier: Modifier) {
    val v = (n.double("value") ?: 0.0).coerceIn(0.0, 1.0).toFloat()
    val th = n.obj("thresholds")
    val tone = when {
        th != null && th.has("bad") && v >= th.optDouble("bad") -> TspTone.Error
        th != null && th.has("warn") && v >= th.optDouble("warn") -> TspTone.Warning
        else -> null
    }
    val color = c.tone(tone) ?: c.accent
    val style = n.str("style")
    if (style == "ring" || style == "blocks") {
        val steps = n.int("steps") ?: 8
        val on = (v * steps).toInt()
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("▰".repeat(on) + "▱".repeat((steps - on).coerceAtLeast(0)), color = color, style = monoStyle(11.5.sp))
            if (n.has("label")) TspText(n.text("label"), c, style = monoStyle(11.5.sp), color = c.muted)
        }
        return
    }
    val parts = n.arr("parts")
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        if (parts != null && parts.length() > 0) {
            Row(Modifier.fillMaxWidth().height(if (n.str("size") == "lg") 8.dp else 4.dp).clip(RoundedCornerShape(3.dp)).background(c.hover)) {
                for (i in 0 until parts.length()) {
                    val p = parts.optJSONObject(i) ?: continue
                    val w = p.optDouble("value").toFloat().coerceIn(0f, 1f)
                    if (w > 0f) Box(Modifier.weight(w).fillMaxWidth().heightIn(min = 1.dp).background(c.tone(spanStyle(p.optString("token")).tone) ?: c.accent))
                }
                val rest = 1f - v
                if (rest > 0f) Spacer(Modifier.weight(rest))
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TspBar(v, color, c, Modifier.width(if (n.str("size") == "lg") 160.dp else if (n.str("size") == "sm") 48.dp else 90.dp).height(4.dp))
                if (n.has("label")) TspText(n.text("label"), c, style = monoStyle(11.5.sp), color = c.muted)
                if (n.has("total")) TspText(n.text("total"), c, style = monoStyle(11.5.sp), color = c.dim)
            }
        }
    }
}

@Composable
private fun TspDiff(n: TspNode, c: TspColors, modifier: Modifier) {
    val lines = n.str("text").orEmpty().trimEnd('\n').lines()
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.chat.codeBg).horizontalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
        for (l in lines) {
            val add = l.startsWith("+") && !l.startsWith("+++")
            val del = l.startsWith("-") && !l.startsWith("---")
            val color = when {
                add -> c.chat.done
                del -> c.chat.err
                l.startsWith("@@") -> c.accent
                else -> c.text
            }
            Text(l.ifEmpty { " " }, Modifier.fillMaxWidth().background(if (add || del) color.copy(alpha = 0.12f) else Color.Transparent).padding(horizontal = 12.dp), color = color, style = monoStyle(12.5.sp, 18.sp), softWrap = false)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TspKeyValues(n: TspNode, c: TspColors, modifier: Modifier) {
    val items = n.arr("items")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
    if (n.str("layout") == "inline") {
        FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (it in items) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TspText(parseTspText(it.opt("k")), c, style = TextStyle(fontSize = 12.5.sp), color = c.muted)
                TspText(parseTspText(it.opt("v")), c, style = TextStyle(fontSize = 12.5.sp))
            }
        }
        return
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        for (it in items) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TspText(parseTspText(it.opt("k")), c, Modifier.width(112.dp), TextStyle(fontSize = 12.5.sp), c.muted)
            TspText(parseTspText(it.opt("v")), c, Modifier.weight(1f), TextStyle(fontSize = 12.5.sp))
        }
    }
}

@Composable
private fun TspTable(n: TspNode, c: TspColors, live: TspLive, modifier: Modifier) {
    val cols = n.arr("cols")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
    val rows = n.arr("rows")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).border(1.dp, c.outline, RoundedCornerShape(6.dp))) {
        Row(Modifier.fillMaxWidth().background(c.hover)) {
            for (col in cols) TspText(col.optString("head").ifEmpty { col.optString("id") }, c, Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 5.dp), TextStyle(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold), c.muted)
        }
        for (r in rows) {
            val row = if (n.bool("selectable")) Modifier.clickable { live.send(TspEvents.select(n.id, r.optString("id"))) } else Modifier
            Row(Modifier.fillMaxWidth().then(row)) {
                val cells = r.optJSONObject("cells")
                for (col in cols) TspText(parseTspText(cells?.opt(col.optString("id"))), c, Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 5.dp), TextStyle(fontSize = 13.sp), maxLines = 2)
            }
        }
    }
}

/** A button the host drew: its action goes back as an `action` event. */
@Composable
fun TspButton(n: TspNode, c: TspColors, live: TspLive, modifier: Modifier = Modifier) {
    val label = n.str("text").orEmpty()
    val variant = n.str("variant")
    val off = n.bool("busy") || n.has("disabled") && n.props.opt("disabled") != false
    val act = n.click ?: "click"
    val onClick = { live.click(n, act) }
    val content: @Composable () -> Unit = {
        if (n.bool("busy")) CircularProgressIndicator(Modifier.size(14.dp).padding(end = 2.dp), strokeWidth = 2.dp)
        if (n.has("icon") && !n.bool("busy")) Text(tspGlyph(n.str("icon")) + if (label.isNotEmpty()) " " else "", fontSize = 13.sp)
        Text(label, maxLines = 1, softWrap = false, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
    val pad = ButtonDefaults.ContentPadding
    when {
        variant == "primary" -> Button(onClick, modifier, enabled = !off, contentPadding = pad) { content() }
        variant == "danger" || n.str("tone") == "error" -> OutlinedButton(
            onClick, modifier, enabled = !off, contentPadding = pad, border = BorderStroke(1.dp, c.chat.err.copy(alpha = 0.4f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = c.chat.err),
        ) { content() }
        variant == "quiet" -> TextButton(onClick, modifier, enabled = !off, contentPadding = pad) { content() }
        else -> OutlinedButton(onClick, modifier, enabled = !off, contentPadding = pad) { content() }
    }
}

@Composable
private fun TspListItem(n: TspNode, list: TspNode, c: TspColors, live: TspLive) {
    val selected = n.id == list.str("selected")
    val off = n.bool("disabled")
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (selected) c.hover else Color.Transparent)
            .clickable(enabled = !off) { live.select(list.id, n.id) }.padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (n.has("icon")) Text(tspGlyph(n.str("icon")), color = if (selected) c.text else c.muted, fontSize = 13.sp)
        TspText(n.text("label"), c, Modifier.weight(1f, fill = !n.has("detail")), TextStyle(fontSize = 13.sp), if (n.str("tone") == "error") c.chat.err else c.text, maxLines = 3)
        if (n.has("detail")) TspText(n.text("detail"), c, Modifier.weight(1f), TextStyle(fontSize = 12.5.sp), c.muted, maxLines = 2)
        if (n.has("value")) TspText(n.text("value"), c, Modifier, TextStyle(fontSize = 12.sp), c.dim, maxLines = 1)
    }
}

/** An ask's options: radio rows, the highlighted one filled with an accent bar, descriptions under the labels. */
@Composable
private fun TspAskOptions(list: TspNode, c: TspColors, live: TspLive, modifier: Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (o in tspOptions(list)) {
            val shape = RoundedCornerShape(12.dp)
            val tone = when {
                o.error -> c.chat.err
                o.accent -> c.accent
                else -> c.text
            }
            Row(
                Modifier.fillMaxWidth().clip(shape).background(if (o.selected) c.accent.copy(alpha = 0.12f) else Color.Transparent)
                    .clickable(enabled = !o.disabled) { live.select(list.id, o.id) }
                    .padding(horizontal = 12.dp, vertical = 8.dp).heightIn(min = 37.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(18.dp).border(1.5.dp, if (o.selected) c.accent else c.dim, CircleShape), contentAlignment = Alignment.Center) {
                    if (o.selected) Box(Modifier.size(8.dp).background(c.accent, CircleShape))
                }
                Column(Modifier.weight(1f)) {
                    TspText(o.label, c, style = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium), color = tone)
                    if (o.detail.isNotEmpty()) TspText(o.detail, c, style = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp), color = c.muted)
                }
                if (o.value.isNotEmpty()) TspText(o.value, c, style = TextStyle(fontSize = 12.sp), color = c.dim, maxLines = 1)
            }
        }
    }
}

/** An editor or input a card holds (an ask's own answer): the whole text goes back with each change. */
@Composable
private fun TspInput(n: TspNode, c: TspColors, live: TspLive, modifier: Modifier) {
    var sent by remember(n.id) { mutableStateOf(n.str("text").orEmpty()) }
    var value by remember(n.id) { mutableStateOf(TextFieldValue(sent, androidx.compose.ui.text.TextRange(sent.length))) }
    val focus = remember(n.id) { FocusRequester() }
    val focused = LocalTspFocus.current == n.id
    LaunchedEffect(focused) { if (focused) runCatching { focus.requestFocus() } }
    OutlinedTextField(
        value = value,
        onValueChange = { next ->
            if (next.text != sent) {
                live.edit(n.id, sent, next.text, next.selection.end)
                sent = next.text
            }
            value = next
        },
        modifier = modifier.fillMaxWidth().focusRequester(focus),
        readOnly = n.bool("readonly"),
        singleLine = n.kind == "input",
        placeholder = n.str("placeholder")?.let { { Text(it) } },
        textStyle = MaterialTheme.typography.bodyMedium,
    )
}
