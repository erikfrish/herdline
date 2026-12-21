package io.github.erikfrish.herdline.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import io.github.erikfrish.herdline.ui.LocalAgentTransfer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.components.rememberTick
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.max

/** One line of a viewer's text: its styled [text] and the wash behind the whole row ([Color.Transparent] for none). */
internal class ViewerLine(val text: AnnotatedString, val tint: Color = Color.Transparent)

/** A search hit: the line it is on and its offset there. */
internal data class ViewerMatch(val line: Int, val start: Int)

/** The most hits one search keeps, so a one-letter query in a huge file stays cheap. */
private const val MAX_VIEWER_MATCHES = 5000

/** The widest a line's column may be laid out, in px; Compose constraints top out near 262k. */
private const val MAX_VIEWER_WIDTH_PX = 200_000

/** Every case-insensitive, non-overlapping occurrence of [query] in [lines], in reading order. */
internal fun findMatches(lines: List<String>, query: String, limit: Int = MAX_VIEWER_MATCHES): List<ViewerMatch> {
    if (query.isEmpty()) return emptyList()
    val out = ArrayList<ViewerMatch>()
    for ((index, line) in lines.withIndex()) {
        var at = line.indexOf(query, 0, ignoreCase = true)
        while (at >= 0) {
            out += ViewerMatch(index, at)
            if (out.size >= limit) return out
            at = line.indexOf(query, at + query.length, ignoreCase = true)
        }
    }
    return out
}

/** [text] cut at its newlines, each line keeping its styles. */
private fun splitLines(text: AnnotatedString): List<ViewerLine> {
    val out = ArrayList<ViewerLine>()
    var start = 0
    while (true) {
        val end = text.text.indexOf('\n', start)
        if (end < 0) { out += ViewerLine(text.subSequence(start, text.length)); return out }
        out += ViewerLine(text.subSequence(start, end))
        start = end + 1
    }
}

/** A long code block's [code] full screen, highlighted as in the chat. */
@Composable
internal fun CodeViewer(code: String, language: String, colors: ChatColors, onDismiss: () -> Unit) {
    val syntax = rememberCodeStyle(colors)
    val body = remember(code) { code.trimEnd('\n') }
    val lines by produceState(remember(body) { splitLines(AnnotatedString(body)) }, body, language, syntax) {
        value = withContext(Dispatchers.Default) { splitLines(highlight(body, language, syntax.roles)) }
    }
    TextViewer(language.ifBlank { stringResource(R.string.chat_viewer_code) }, lines, code, ChatType.code, colors, onDismiss)
}

/** A big unified diff full screen, rows tinted as in the chat. */
@Composable
internal fun DiffViewer(text: String, colors: ChatColors, onDismiss: () -> Unit) {
    val diff = rememberDiffLines(text, colors)
    TextViewer("diff", diff.body, text.trimEnd('\n'), DIFF_STYLE, colors, onDismiss, diff.gutters)
}

/**
 * A wide table full screen: its columns aligned in monospace so they line up under one sideways scroll,
 * the header bold. Copy takes the whole table as tab-separated values.
 */
@Composable
internal fun TableViewer(table: MdBlock.Table, colors: ChatColors, onDismiss: () -> Unit) {
    val (lines, tsv) = remember(table) { tableLines(table) }
    TextViewer(stringResource(R.string.chat_viewer_table), lines, tsv, ChatType.code, colors, onDismiss)
}



/** [table] as aligned rows (header, rule, body) and as tab-separated values. */
private fun tableLines(table: MdBlock.Table): Pair<List<ViewerLine>, String> {
    val plain = (listOf(table.header) + table.rows).map { row ->
        row.map(::tableCellText)
    }
    val widths = table.header.indices.map { c -> plain.maxOf { it[c].length }.coerceIn(3, 256) }
    fun pad(cell: String, c: Int): String {
        val gap = (widths[c] - cell.length).coerceAtLeast(0)
        return when (table.align.getOrNull(c)) {
            ColumnAlign.End -> " ".repeat(gap) + cell
            ColumnAlign.Center -> " ".repeat(gap / 2) + cell + " ".repeat(gap - gap / 2)
            else -> cell + " ".repeat(gap)
        }
    }
    val lines = ArrayList<ViewerLine>()
    plain.forEachIndexed { r, row ->
        val text = row.indices.joinToString(" │ ") { pad(row[it], it) }
        lines += ViewerLine(if (r == 0) AnnotatedString(text, SpanStyle(fontWeight = FontWeight.SemiBold)) else AnnotatedString(text))
        if (r == 0) lines += ViewerLine(AnnotatedString(widths.joinToString("─┼─") { "─".repeat(it) }))
    }
    return lines to plain.joinToString("\n") { it.joinToString("\t") }
}

@Composable
private fun ViewerAction(label: String, color: Color, tag: String, onTransfer: (() -> Unit)?, onClick: () -> Unit) = Box(
    Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).combinedClickable(
        role = Role.Button,
        onLongClickLabel = if (onTransfer != null) stringResource(R.string.transfer_to_agent) else null,
        onLongClick = onTransfer,
        onClick = onClick,
    ).padding(horizontal = 10.dp).testTag(tag),
    contentAlignment = Alignment.Center,
) { Text(label, style = ChatType.action.copy(color = color)) }

/**
 * Text [lines] filling the window: a bar with close, search, a wrap toggle and Copy (all of [copyText]);
 * the lines scroll both ways (sideways unless wrapped) and select for copy; search steps through its
 * hits, scrolling each into view. It is a window over the chat, so closing it leaves the chat where it was.
 */
@Composable
private fun TextViewer(
    title: String, lines: List<ViewerLine>, copyText: String, style: TextStyle, colors: ChatColors,
    onDismiss: () -> Unit, diffGutters: List<AnnotatedString>? = null,
) {
    val context = LocalContext.current
    val tick = rememberTick()
    var copied by remember { mutableIntStateOf(0) }
    LaunchedEffect(copied) { if (copied > 0) { delay(1500); copied = 0 } }
    var wrap by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var current by rememberSaveable { mutableIntStateOf(0) }
    val plain = remember(lines) { lines.map { it.text.text } }
    val matches = remember(plain, query) { findMatches(plain, query) }
    val at = if (matches.isEmpty()) -1 else current.mod(matches.size)
    val byLine = remember(matches) { matches.groupBy({ it.line }, { it.start }) }
    val hot = matches.getOrNull(at)
    val list = rememberLazyListState()
    val across = rememberScrollState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(searching) { if (searching) focus.requestFocus() }
    val measurer = rememberTextMeasurer()
    val charPx = remember(style, measurer) { measurer.measure("M", style).size.width.coerceAtLeast(1) }
    val density = LocalDensity.current
    val step = { by: Int -> if (matches.isNotEmpty()) current = (at + by).mod(matches.size) }
    val hit = colors.accent
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxSize().background(colors.codeBg).statusBarsPadding().displayCutoutPadding().navigationBarsPadding().testTag("chat:viewer"),
        ) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss, Modifier.testTag("chat:viewer:close")) {
                    Icon(Icons.Default.Close, stringResource(R.string.chat_viewer_close), tint = colors.text)
                }
                Text(title, style = ChatType.codeBar.copy(color = colors.muted), maxLines = 1, modifier = Modifier.weight(1f))
                IconButton(onClick = { searching = !searching; if (!searching) query = "" }, Modifier.testTag("chat:viewer:search")) {
                    Icon(Icons.Default.Search, stringResource(R.string.chat_viewer_search), tint = if (searching) colors.accentText else colors.text)
                }
                Box(
                    Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)
                        .toggleable(wrap, role = Role.Switch) { wrap = it }
                        .padding(horizontal = 10.dp).testTag("chat:viewer:wrap"),
                    contentAlignment = Alignment.Center,
                ) { Text(stringResource(R.string.chat_viewer_wrap), style = ChatType.action.copy(color = if (wrap) colors.accentText else colors.muted)) }
                ViewerAction(
                    stringResource(if (copied > 0) R.string.chat_copied else R.string.chat_copy),
                    colors.accentText, "chat:viewer:copy",
                    onTransfer = LocalAgentTransfer.current?.let { transfer -> { onDismiss(); transfer(copyText) } },
                ) {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("code", copyText))
                    tick()
                    copied++
                }
            }
            if (searching) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(
                    query,
                    { query = it; current = 0 },
                    Modifier.weight(1f).focusRequester(focus).testTag("chat:viewer:query"),
                    singleLine = true,
                    textStyle = ChatType.body.copy(color = colors.text),
                    cursorBrush = SolidColor(colors.accentText),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { step(1) }),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) Text(stringResource(R.string.chat_viewer_search_hint), style = ChatType.body.copy(color = colors.muted))
                            inner()
                        }
                    },
                )
                Text(
                    when {
                        query.isEmpty() -> ""
                        matches.isEmpty() -> stringResource(R.string.chat_viewer_no_match)
                        else -> stringResource(R.string.chat_viewer_count, at + 1, matches.size)
                    },
                    style = ChatType.action.copy(color = colors.muted),
                    modifier = Modifier.padding(horizontal = 8.dp).testTag("chat:viewer:count"),
                )
                IconButton(onClick = { step(-1) }, Modifier.testTag("chat:viewer:prev")) {
                    Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.chat_viewer_prev), tint = colors.text)
                }
                IconButton(onClick = { step(1) }, Modifier.testTag("chat:viewer:next")) {
                    Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.chat_viewer_next), tint = colors.text)
                }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val gutterPx = (diffGutters?.firstOrNull()?.length ?: 0) * charPx
                val width = with(density) { maxWidth.toPx() }
                val viewport = (width - gutterPx).coerceAtLeast(1f)
                val chars = remember(plain) { plain.maxOfOrNull { line -> line.length + 3 * line.count { it == '\t' } } ?: 0 }
                val pad = with(density) { 24.dp.toPx() }
                val content = max((chars * charPx + pad + gutterPx).coerceAtMost(MAX_VIEWER_WIDTH_PX.toFloat()), width)
                LaunchedEffect(matches, at, wrap) {
                    val m = hot ?: return@LaunchedEffect
                    list.animateScrollToItem((m.line - 2).coerceAtLeast(0))
                    if (!wrap) {
                        val from = with(density) { 12.dp.toPx() } + m.start * charPx
                        val to = from + query.length * charPx
                        if (from < across.value || to > across.value + viewport) across.animateScrollTo((from - viewport / 3).toInt().coerceAtLeast(0))
                    }
                }
                SelectionContainer {
                    Box(Modifier.fillMaxHeight().then(if (wrap) Modifier.fillMaxWidth() else Modifier.horizontalScroll(across))) {
                        LazyColumn(
                            state = list,
                            modifier = Modifier.fillMaxHeight().then(if (wrap) Modifier.fillMaxWidth() else Modifier.width(with(density) { content.toDp() })),
                            contentPadding = PaddingValues(vertical = 8.dp),
                        ) {
                            items(lines.size) { index ->
                                val line = lines[index]
                                val starts = byLine[index]
                                val activeStart = hot?.takeIf { it.line == index }?.start
                                val shown = remember(line, starts, activeStart, query) {
                                    if (starts == null) line.text else buildAnnotatedString {
                                        append(line.text)
                                        for (s in starts) addStyle(SpanStyle(background = hit.copy(alpha = if (s == activeStart) 0.6f else 0.28f)), s, s + query.length)
                                    }
                                }
                                if (diffGutters != null) {
                                    DiffLine(diffGutters[index], shown, line.tint, colors.codeBg, if (wrap) null else across, wrap)
                                } else Text(
                                    shown,
                                    Modifier.fillMaxWidth().background(line.tint).padding(horizontal = 12.dp),
                                    style = style.copy(color = colors.text),
                                    softWrap = wrap,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
