package io.github.erikfrish.herdline.ui.chat.tsp

import io.github.erikfrish.herdline.R
import androidx.compose.ui.res.stringResource
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.github.erikfrish.herdline.ui.components.AppSheet
import io.github.erikfrish.herdline.ui.components.PickerPill
import io.github.erikfrish.herdline.ui.glass.GlassSnackbarHost
import io.github.erikfrish.herdline.ui.glass.GlassMenu
import io.github.erikfrish.herdline.ui.chat.ChatPill
import io.github.erikfrish.herdline.core.tsp.TspColumn
import io.github.erikfrish.herdline.core.tsp.TspEvents
import io.github.erikfrish.herdline.core.tsp.TspLive
import io.github.erikfrish.herdline.core.tsp.TspMark
import io.github.erikfrish.herdline.core.tsp.TspNode
import io.github.erikfrish.herdline.core.tsp.TspPicker
import io.github.erikfrish.herdline.core.tsp.TspPickerItem
import io.github.erikfrish.herdline.core.tsp.TspPickerRow
import io.github.erikfrish.herdline.core.tsp.TspView
import io.github.erikfrish.herdline.core.tsp.markSlot
import io.github.erikfrish.herdline.core.tsp.tspDismissAction
import io.github.erikfrish.herdline.core.tsp.tspLayer
import io.github.erikfrish.herdline.core.tsp.tspNotices
import io.github.erikfrish.herdline.core.tsp.tspPicker
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import io.github.erikfrish.herdline.ui.components.motionAllowed
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Whatever omp holds open over the chat: its picker as a bottom sheet, its report or dialog as a dialog. */
@Composable
fun TspSheets(view: TspView, live: TspLive, c: TspColors) {
    val layer = remember(view.layer) { tspLayer(view.layer) }
    layer.picker?.let { key(it.id) { TspPickerSheet(it, c, live) } }
    layer.overlay?.let { key(it.id) { TspOverlayDialog(it, c, live) } }
}

/** Notices omp raised (toasts) as a snackbar, each once. */
@Composable
fun TspNotices(view: TspView, modifier: Modifier = Modifier) {
    val host = remember { SnackbarHostState() }
    val seen = remember { HashSet<String>() }
    val notices = remember(view) { tspNotices(view) }
    LaunchedEffect(notices) {
        for ((id, text) in notices) if (seen.add(id + "\u0000" + text)) host.showSnackbar(text)
    }
    GlassSnackbarHost(host, modifier)
}

private val MarkColors = listOf(Color(0xFF5B9CFF), Color(0xFFB083FF), Color(0xFF3CCBDC), Color(0xFF4CD694), Color(0xFFE4B84A), Color(0xFFF07A7A))

@Composable
private fun MarkBadge(mark: TspMark, size: Int, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size.dp).clip(RoundedCornerShape(6.dp)).background(MarkColors[markSlot(mark.seed.ifEmpty { mark.text }, MarkColors.size)]),
        contentAlignment = Alignment.Center,
    ) { Text(mark.text.take(2), color = Color(0xFF0E1116), fontSize = (size * 0.42f).sp, fontWeight = FontWeight.Bold, maxLines = 1) }
}

/** omp's picker (models, sessions, rewind points, …) as a Material bottom sheet. */
@Composable
fun TspPickerSheet(node: TspNode, c: TspColors, live: TspLive) {
    val picker = remember(node) { tspPicker(node) }
    PickerSheet(
        picker, c,
        onQuery = { old, new -> live.keys(TspEvents.searchKeys(old, new)) },
        onScope = { live.action(picker.id, "scope", it) },
        onTab = { live.action(picker.id, "tab", it) },
        onAction = { live.action(picker.id, it) },
        onPick = { live.activate(picker.id, it) },
        onDismiss = { live.keys(TspEvents.ESCAPE) },
    )
}

/** A picker as a bottom sheet; where its search goes and what a tap does is the caller's. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PickerSheet(
    picker: TspPicker,
    c: TspColors,
    onQuery: (old: String, new: String) -> Unit,
    onScope: (String) -> Unit,
    onTab: (String) -> Unit,
    onAction: (String) -> Unit,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AppSheet(
        onDismiss = onDismiss,
        modifier = Modifier.testTag("tsp:picker"),
        header = { PickerHeader(picker, c, onQuery, onScope, Modifier.weight(1f)) },
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.82f).imePadding().navigationBarsPadding()) {
            if (picker.tabs.isNotEmpty()) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (t in picker.tabs) ChatPill(t.label + (t.count?.let { " $it" } ?: ""), t.id == picker.tab, c.chat) { onTab(t.id) }
                }
            }
            HorizontalDivider(color = c.outline)
            if (picker.rows.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(picker.empty, color = c.muted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
                        val typed = picker.query.orEmpty()
                        if (typed.isNotEmpty()) {
                            androidx.compose.material3.TextButton(
                                { onQuery(typed, "") }, Modifier.testTag("tsp:search-clear"),
                            ) { Text(stringResource(R.string.picker_clear_search), color = c.accent, fontSize = 14.sp) }
                        }
                    }
                }
            } else {
                val firstGroup = picker.rows.indexOfFirst { it is TspPickerRow.Group }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 4.dp)) {
                    itemsIndexed(picker.rows, key = { i, r -> if (r is TspPickerRow.Item) "i:" + r.item.id else "g:$i" }) { i, row ->
                        when (row) {
                            is TspPickerRow.Group -> GroupHeader(row, if (i == firstGroup) picker.columns else emptyList(), c)
                            is TspPickerRow.Item -> PickerRow(row.item, picker.columns, c, picker.query.orEmpty()) { onPick(row.item.id) }
                        }
                    }
                }
            }
            if (picker.actions.isNotEmpty()) {
                HorizontalDivider(color = c.outline)
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (a in picker.actions) TextButton(onClick = { onAction(a.id) }, enabled = !a.disabled) {
                        Text(a.label, color = if (a.on) c.accent else c.muted, fontSize = 14.sp, fontWeight = if (a.on) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerHeader(picker: TspPicker, c: TspColors, onQuery: (String, String) -> Unit, onScope: (String) -> Unit, modifier: Modifier) {
    Row(modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (picker.icon != null) Text(tspGlyph(picker.icon), color = c.muted, fontSize = 18.sp)
        if (picker.title != null) {
            Column {
                Text(picker.title, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                picker.subtitle?.let { Text(it, color = c.muted, fontSize = 12.sp, maxLines = 1) }
            }
        }
        if (picker.scopes.isNotEmpty()) ScopeSelector(picker, c, onScope)
        val query = picker.query
        if (query != null) PickerSearch(picker, query, c, onQuery, Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun ScopeSelector(picker: TspPicker, c: TspColors, onScope: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val current = picker.scopes.firstOrNull { it.id == picker.scope }
    Box {
        PickerPill(
            current?.label ?: androidx.compose.ui.res.stringResource(io.github.erikfrish.herdline.R.string.tsp_scope),
            Modifier.testTag("tsp:scope"),
            border = c.outline, ink = c.text, chevron = c.muted,
            onClick = { open = true },
        )
        GlassMenu(open, { open = false }) {
            val tick = io.github.erikfrish.herdline.ui.components.rememberTick()
            // A tick only when the scope changes (A3).
            val pick = { id: String -> if (id != (current?.id ?: "all")) tick(); open = false; onScope(id) }
            DropdownMenuItem(text = { Text(androidx.compose.ui.res.stringResource(io.github.erikfrish.herdline.R.string.tsp_scope_all)) }, onClick = { pick("all") }, trailingIcon = { if (current == null) Icon(Icons.Default.Check, null, Modifier.size(18.dp)) })
            for (s in picker.scopes) DropdownMenuItem(
                text = { Text(s.label + (s.count?.let { "  $it" } ?: "")) },
                leadingIcon = s.mark?.let { m -> { MarkBadge(m, 20) } },
                enabled = !s.disabled,
                onClick = { pick(s.id) },
                trailingIcon = { if (s.id == picker.scope) Icon(Icons.Default.Check, null, Modifier.size(18.dp)) },
            )
        }
    }
}

/** The search text goes to omp as the keys that make it: omp owns the query and answers with the filtered rows. */
@Composable
private fun PickerSearch(picker: TspPicker, initial: String, c: TspColors, onQuery: (String, String) -> Unit, modifier: Modifier) {
    var typed by remember(picker.id) { mutableStateOf(initial) }
    var sent by remember(picker.id) { mutableStateOf(initial) }
    Box(modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
        if (typed.isEmpty()) Text(picker.placeholder.orEmpty(), color = c.dim, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        BasicTextField(
            value = typed,
            onValueChange = { next ->
                val text = next.replace("\n", "")
                if (text != sent) {
                    onQuery(sent, text)
                    sent = text
                }
                typed = text
            },
            singleLine = true,
            textStyle = TextStyle(color = c.text, fontSize = 15.sp),
            cursorBrush = SolidColor(c.accent),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = picker.placeholder.orEmpty() }.testTag("tsp:search"),
        )
    }
}

@Composable
private fun GroupHeader(group: TspPickerRow.Group, columns: List<TspColumn>, c: TspColors) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 20.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(group.label, color = c.muted, fontSize = 14.sp)
        group.count?.let { Text(it.toString(), color = c.dim, style = monoStyle(12.sp)) }
        Spacer(Modifier.weight(1f))
        for (col in columns) Text(col.head, Modifier.width(factWidth(col)), color = c.dim, style = monoStyle(12.sp), textAlign = TextAlign.End)
    }
}

private fun factWidth(c: TspColumn) = if (c.format == "price") 92.dp else 44.dp

@Composable
private fun PickerRow(item: TspPickerItem, columns: List<TspColumn>, c: TspColors, query: String, onPick: () -> Unit) {
    val tick = io.github.erikfrish.herdline.ui.components.rememberTick()
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (item.selected) c.hover else Color.Transparent)
            .alpha(if (item.disabled) 0.45f else 1f).clickable(enabled = !item.disabled) { if (!item.selected) tick(); onPick() }
            .heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            item.mark != null -> MarkBadge(item.mark, 26)
            item.dot != null -> Box(Modifier.size(8.dp).background(c.tone(item.dot) ?: c.muted, CircleShape))
            item.icon != null -> TspIconView(item.icon, c.muted, 22.dp, Modifier.width(26.dp))
        }
        Column(Modifier.weight(1f)) {
            // The provider is a small muted line of its own; the id below it takes the width and wraps, never cut.
            if (item.prefix.isNotEmpty()) TspText(item.prefix, c, Modifier, monoStyle(11.sp, 14.sp), c.muted, mono = true, maxLines = 1)
            run {
                val mono = item.mono || item.prefix.isNotEmpty()
                val style = if (mono) monoStyle(13.sp, 18.sp) else TextStyle(fontSize = 14.sp, lineHeight = 19.sp)
                Text(highlighted(tspAnnotated(item.label, c, mono), query, c), color = c.text, style = style, maxLines = if (item.prefix.isNotEmpty()) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
            }
            if (item.chips.isNotEmpty() || item.badges.isNotEmpty()) {
                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    for (chip in item.chips) TspBadgeChip(chip.text, if (chip.on) c.accent else c.dim, Modifier)
                    for (b in item.badges) TspBadgeChip(b.text, c.tone(b.tone) ?: c.muted, Modifier)
                }
            }
            if (item.detail.isNotEmpty()) TspText(item.detail, c, style = TextStyle(fontSize = 12.sp), color = c.muted, maxLines = 1)
        }
        item.facts.forEachIndexed { fi, f ->
            Box(Modifier.width(columns.getOrNull(fi)?.let { factWidth(it) } ?: 44.dp), contentAlignment = Alignment.CenterEnd) {
                when {
                    f == null -> Unit
                    f.bar != null -> TspBar(f.bar, c.accent, c, Modifier.width(40.dp).height(4.dp))
                    else -> Text(f.text.orEmpty(), color = if (f.dim) c.dim else c.muted, style = monoStyle(13.sp).copy(fontFeatureSettings = "tnum"), maxLines = 1)
                }
            }
        }
        Box(Modifier.size(20.dp)) { if (item.current) Icon(Icons.Default.Check, null, tint = c.chat.done) }
        if (item.specs.isNotEmpty()) IconButton({ open = !open }, Modifier.size(48.dp).testTag("tsp:model-info")) {
            Icon(Icons.Default.Info, stringResource(R.string.model_details), Modifier.size(20.dp), tint = if (open) c.accent else c.muted)
        }
    }
    val enter = motionAllowed()
    AnimatedVisibility(open, enter = if (enter) expandVertically() + fadeIn() else EnterTransition.None, exit = if (enter) shrinkVertically() + fadeOut() else ExitTransition.None) {
        ModelDetails(item.specs, item.badges, c)
    }
    }
}

/** The structured specs of one model: a key-value card under its row. */
@Composable
private fun ModelDetails(specs: List<Pair<String, String>>, badges: List<io.github.erikfrish.herdline.core.tsp.TspBadge>, c: TspColors) {
    Column(
        Modifier.fillMaxWidth().padding(start = 46.dp, end = 8.dp, bottom = 8.dp).clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(horizontal = 12.dp, vertical = 8.dp).testTag("tsp:model-details"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for ((k, v) in specs) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(k, color = c.muted, fontSize = 12.sp)
            Text(v, color = c.text, style = monoStyle(12.sp).copy(fontFeatureSettings = "tnum"), textAlign = TextAlign.End)
        }
    }
}

/** An overlay omp draws as a dialog (the context report, a notice with actions): its content as generic nodes. */
@Composable
fun TspOverlayDialog(node: TspNode, c: TspColors, live: TspLive) {
    val dismiss = {
        val close = tspDismissAction(node)
        if (close != null) live.action(close.first, close.second) else live.keys(TspEvents.ESCAPE)
    }
    Dialog(onDismissRequest = { dismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.safeDrawingPadding().imePadding().fillMaxWidth(0.94f).heightIn(max = 640.dp).testTag("tsp:overlay"),
            shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    if (node.has("head")) TspText(node.text("head"), c, Modifier.weight(1f), style = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold), maxLines = 2)
                    else Spacer(Modifier.weight(1f))
                    // The overlay always has a way out, even when omp drew no close button of its own.
                    if (tspDismissAction(node) == null) IconButton({ dismiss() }, Modifier.testTag("tsp:overlay:close")) {
                        Icon(Icons.Default.Close, stringResource(R.string.close))
                    }
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (ch in node.shown) TspNodeView(ch, c, live)
                }
            }
        }
    }
}

/** A live card in the transcript (an ask): omp's own layout, framed in its accent. */
@Composable
fun TspCardView(node: TspNode, c: TspColors, live: TspLive, focus: String?, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(16.dp)
    androidx.compose.runtime.CompositionLocalProvider(LocalTspFocus provides focus) {
        Column(
            modifier.fillMaxWidth().clip(shape).background(c.accent.copy(alpha = 0.05f)).border(1.dp, c.accent.copy(alpha = 0.28f), shape)
                .padding(horizontal = 16.dp, vertical = 14.dp).testTag("tsp:card"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (node.kind == "col" || node.kind == "row") for (ch in node.shown) TspNodeView(ch, c, live) else TspNodeView(node, c, live)
        }
    }
}

/** [label] with every case-insensitive hit of [query] in the accent, semibold. */
internal fun highlighted(label: androidx.compose.ui.text.AnnotatedString, query: String, c: TspColors): androidx.compose.ui.text.AnnotatedString {
    val q = query.trim()
    if (q.isEmpty()) return label
    val plain = label.text
    return androidx.compose.ui.text.buildAnnotatedString {
        append(label)
        var at = 0
        while (true) {
            val hit = plain.indexOf(q, at, ignoreCase = true)
            if (hit < 0) break
            addStyle(androidx.compose.ui.text.SpanStyle(color = c.accent, fontWeight = FontWeight.SemiBold), hit, hit + q.length)
            at = hit + q.length
        }
    }
}
