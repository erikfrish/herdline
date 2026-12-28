package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.LaunchedEffect
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R

/** The Markdown an agent writes, reduced to what reads well on a phone. */
sealed interface MdBlock {
    data class Paragraph(val text: String) : MdBlock
    data class Heading(val level: Int, val text: String) : MdBlock
    /** A list item; [task] is a `- [ ]` / `- [x]` checklist item's state, null for a plain one. */
    data class Bullet(val marker: String, val text: String, val depth: Int, val task: Boolean? = null) : MdBlock
    data class Quote(val text: String) : MdBlock
    /** A fenced block; one still being written has no closing fence yet and shows as code all the same. */
    data class Code(val language: String, val code: String) : MdBlock
    data class Math(val tex: String) : MdBlock
    /**
     * A pipe table: a header row, a `---` separator, then [rows], each padded to the header's width.
     * [align] is each column's, from the separator: `:---` or `---` start, `:---:` centre, `---:` end.
     */
    data class Table(val header: List<String>, val rows: List<List<String>>, val align: List<ColumnAlign> = emptyList()) : MdBlock
    data object Rule : MdBlock
    sealed interface Directive : MdBlock
    data class Steps(val items: List<MdStep>) : Directive
    data class Stats(val items: List<MdStat>) : Directive
    data class Tree(val roots: List<MdNode>) : Directive
    data class Cards(val cards: List<Card>) : Directive
    data class Card(val title: String, val body: List<MdBlock>) : Directive
    data class Tabs(val tabs: List<Tab>) : Directive
    data class Tab(val title: String, val body: List<MdBlock>) : Directive
    data class Columns(val columns: List<Column>) : Directive
    data class Column(val title: String, val body: List<MdBlock>) : Directive
    data class Details(val title: String, val body: List<MdBlock>, val open: Boolean = false) : Directive
    data class Callout(val kind: String, val title: String, val body: List<MdBlock>) : Directive
}

/** A table column's alignment, as its separator cell marks it. */
enum class ColumnAlign { Start, Center, End }

private val HEADING = Regex("^(#{1,6})\\s+(.*)$")
private val BULLET = Regex("^(\\s*)([-*+]|\\d{1,3}[.)])\\s+(.*)$")
private val TASK = Regex("^\\[([ xX])]\\s+(.*)$")
private val CLOSING_HASHES = Regex("\\s+#+\\s*$")
private val QUOTE_MARKS = Regex("^(\\s*>)+\\s*")
private val BREAK_TAG = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
private val ENTITIES = mapOf("&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&nbsp;" to "\u00A0")
private val RULE = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")
private val TABLE_SEPARATOR = Regex("^\\s*\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)*\\|?\\s*$")

private fun cells(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

fun markdownBlocks(text: String): List<MdBlock> = parseMarkdown(text.lines(), 0)

internal fun parseMarkdown(lines: List<String>, depth: Int): List<MdBlock> {
    val blocks = mutableListOf<MdBlock>()
    val paragraph = StringBuilder()
    fun flush() {
        if (paragraph.isNotBlank()) blocks += MdBlock.Paragraph(paragraph.toString().trim())
        paragraph.clear()
    }
    var index = 0
    while (index < lines.size) {
        val line = lines[index]
        val fence = line.trimStart()
        if (depth < 16 && (fence.startsWith(":::") || fence.startsWith('<') || fence.startsWith('>'))) {
            val directive = parseDirective(lines, index, depth + 1)
            if (directive != null) {
                flush()
                blocks += directive.first
                index = directive.second
                continue
            }
        }
        // A fence inside a quote ("> ```go" … "> ```", as Quote writes a reply's code) is that code.
        val quotedFence = line.takeIf { it.startsWith(">") }?.replace(QUOTE_MARKS, "")?.trimStart()
            ?.takeIf { it.startsWith("```") || it.startsWith("~~~") }
        if (quotedFence != null) {
            flush()
            val marker = quotedFence.take(3)
            val code = mutableListOf<String>()
            index++
            while (index < lines.size && lines[index].startsWith(">") && !lines[index].replace(QUOTE_MARKS, "").trimStart().startsWith(marker)) {
                code += lines[index++].replaceFirst(Regex("^(\\s*> ?)+"), "")
            }
            blocks += MdBlock.Code(quotedFence.drop(3).trim(), code.joinToString("\n"))
            if (index < lines.size && lines[index].startsWith(">")) index++
            continue
        }
        if (fence.startsWith("```") || fence.startsWith("~~~")) {
            flush()
            val marker = fence.take(3)
            val code = mutableListOf<String>()
            index++
            while (index < lines.size && !lines[index].trimStart().startsWith(marker)) code += lines[index++]
            blocks += MdBlock.Code(fence.drop(3).trim(), code.joinToString("\n"))
            index++
            continue
        }
        if (line.trimStart().startsWith("$$")) {
            flush()
            val first = line.trimStart().removePrefix("$$")
            val math = mutableListOf<String>()
            if (first.endsWith("$$") && first.length > 2) math += first.removeSuffix("$$")
            else {
                if (first.isNotEmpty()) math += first
                index++
                while (index < lines.size && !lines[index].trim().endsWith("$$")) math += lines[index++]
                if (index < lines.size) math += lines[index].trim().removeSuffix("$$")
            }
            blocks += MdBlock.Math(math.joinToString("\n").trim())
            index++
            continue
        }
        // A table needs its separator line; pipes without one stay a paragraph.
        if (line.trimStart().startsWith("|") && index + 1 < lines.size && TABLE_SEPARATOR.matches(lines[index + 1])) {
            flush()
            val header = cells(line)
            val rows = mutableListOf<List<String>>()
            val marks = cells(lines[index + 1])
            val align = header.indices.map { column ->
                val mark = marks.getOrElse(column) { "" }
                when {
                    mark.startsWith(':') && mark.endsWith(':') && mark.length > 1 -> ColumnAlign.Center
                    mark.endsWith(':') -> ColumnAlign.End
                    else -> ColumnAlign.Start
                }
            }
            index += 2
            while (index < lines.size && lines[index].trimStart().startsWith("|")) {
                val row = cells(lines[index++])
                rows += List(header.size) { row.getOrElse(it) { "" } }
            }
            blocks += MdBlock.Table(header, rows, align)
            continue
        }
        val heading = HEADING.matchEntire(line)
        val bullet = BULLET.matchEntire(line)
        when {
            line.isBlank() -> flush()
            // A closing run of #s is decoration, as CommonMark reads it: "## Title ##" is "Title".
            heading != null -> { flush(); blocks += MdBlock.Heading(heading.groupValues[1].length, heading.groupValues[2].replace(CLOSING_HASHES, "")) }
            RULE.matches(line) -> { flush(); blocks += MdBlock.Rule }
            bullet != null -> {
                flush()
                val marker = bullet.groupValues[2].let { if (it[0].isDigit()) it else "•" }
                val task = TASK.matchEntire(bullet.groupValues[3])?.takeIf { marker == "•" }
                blocks += if (task != null) {
                    MdBlock.Bullet(marker, task.groupValues[2], bullet.groupValues[1].length / 2, task = task.groupValues[1] != " ")
                } else {
                    MdBlock.Bullet(marker, bullet.groupValues[3], bullet.groupValues[1].length / 2)
                }
            }
            // "> > text" is a quote inside a quote; one bar reads it, without the inner marks.
            line.startsWith(">") -> { flush(); blocks += MdBlock.Quote(line.replace(QUOTE_MARKS, "")) }
            // A line right under a list item, with no blank between, continues that item (its wrapped
            // text), as CommonMark reads it: it stays under the item's text, not a paragraph of its own.
            paragraph.isEmpty() && index > 0 && lines[index - 1].isNotBlank() && blocks.lastOrNull() is MdBlock.Bullet -> {
                val item = blocks.removeAt(blocks.lastIndex) as MdBlock.Bullet
                blocks += item.copy(text = item.text + "\n" + line.trim())
            }
            else -> paragraph.append(line).append('\n')
        }
        index++
    }
    flush()
    return blocks
}

/** Whether a link target may open the browser: `http` and `https` only. */
fun openableLink(target: String): Boolean =
    target.startsWith("https://", ignoreCase = true) || target.startsWith("http://", ignoreCase = true)

/** Marks inline code in [inlineMarkdown]'s result; [InlineText] draws its chip. */
const val INLINE_CODE = "chat:code"

/**
 * `code`, **bold** (or __bold__), *italic* (or _italic_), ***both***,
 * ~~struck~~ and [links](…) inside a line; emphasis nests, so a bold span may
 * hold code or a link. A link opens the browser only for http(s), styled by
 * [link]; any other target stays its plain label. Code is styled by [code]
 * and annotated [INLINE_CODE].
 */
fun inlineMarkdown(text: String, code: SpanStyle, link: TextLinkStyles? = null): AnnotatedString = inlineMarkdown(text, code, link, 0)

/** Emphasis nests at most this deep; deeper marks read as written, so pathological input cannot overflow the stack. */
private const val MAX_INLINE_DEPTH = 16

private fun inlineMarkdown(text: String, code: SpanStyle, link: TextLinkStyles?, depth: Int): AnnotatedString = buildAnnotatedString {
    var i = 0
    val bold = SpanStyle(fontWeight = FontWeight.SemiBold)
    /** [token]-wrapped text from [i] in [style], its inside parsed again; false when [token] does not close. */
    fun span(token: String, style: SpanStyle): Boolean {
        val end = text.indexOf(token, i + token.length)
        if (depth >= MAX_INLINE_DEPTH || end <= i + token.length) return false
        withStyle(style) { append(inlineMarkdown(text.substring(i + token.length, end), code, link, depth + 1)) }
        i = end + token.length
        return true
    }
    while (i < text.length) {
        val c = text[i]
        val closeAt = { token: String -> text.indexOf(token, i + token.length).takeIf { it > i + token.length - 1 } }
        when {
            // A backslash-escaped mark is that character as written: file\_name reads file_name.
            c == '\\' && text.getOrNull(i + 1)?.let { it in "\\`*_{}[]()#+-.!|~<>" } == true -> { append(text[i + 1]); i += 2 }
            c == '`' -> {
                val end = closeAt("`")
                if (end != null) {
                    pushStringAnnotation(INLINE_CODE, "")
                    withStyle(code) { append(text, i + 1, end) }
                    pop()
                    i = end + 1
                } else { append(c); i++ }
            }
            c == '$' && text.getOrNull(i + 1)?.let { !it.isWhitespace() && !it.isDigit() } == true -> {
                val end = text.indexOf('$', i + 1)
                if (end > i + 1 && !text.substring(i + 1, end).any { it == '\n' }) {
                    withStyle(mathSpanStyle()) { append(formatTex(text.substring(i + 1, end), false)) }
                    i = end + 1
                } else { append(c); i++ }
            }
            // A bare web address opens as a link; read before emphasis so its _ and * stay as written.
            (text.startsWith("https://", i, ignoreCase = true) || text.startsWith("http://", i, ignoreCase = true)) &&
                text.getOrNull(i - 1).let { it == null || it.isWhitespace() || it in "(<" } -> {
                var end = i
                while (end < text.length && !text[end].isWhitespace() && text[end] != '<' && text[end] != '>') end++
                // Sentence punctuation after an address is not part of it; a closing ) is only with an opening one inside.
                while (end > i && (text[end - 1] in ".,;:!?'\"" || (text[end - 1] == ')' && text.substring(i, end).count { it == '(' } < text.substring(i, end).count { it == ')' }))) end--
                val target = text.substring(i, end)
                if (link != null) withLink(LinkAnnotation.Url(target, link)) { append(target) } else append(target)
                i = end
            }
            text.startsWith("***", i) && span("***", bold.copy(fontStyle = FontStyle.Italic)) -> Unit
            text.startsWith("**", i) && span("**", bold) -> Unit
            // Not inside a word, as GitHub reads it: foo__bar__baz stays as written.
            text.startsWith("__", i) && text.getOrNull(i - 1)?.isLetterOrDigit() == true -> { append("__"); i += 2 }
            text.startsWith("__", i) && span("__", bold) -> Unit
            text.startsWith("~~", i) && span("~~", SpanStyle(textDecoration = TextDecoration.LineThrough)) -> Unit
            (c == '*' || c == '_') && i + 1 < text.length && !text[i + 1].isWhitespace() && text[i + 1] != c &&
                (c == '*' || text.getOrNull(i - 1)?.isLetterOrDigit() != true) -> {
                val end = closeAt(c.toString())
                if (depth < MAX_INLINE_DEPTH && end != null && end > i + 1 && (c == '*' || text.getOrNull(end + 1)?.isLetterOrDigit() != true)) {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(inlineMarkdown(text.substring(i + 1, end), code, link, depth + 1)) }; i = end + 1
                } else { append(c); i++ }
            }
            // An image the chat cannot show reads as a link to it, its alt text the label: the ! goes.
            c == '!' && text.getOrNull(i + 1) == '[' && text.indexOf("](", i).let { close -> close > i && text.indexOf(')', close) > close } -> i++
            // The HTML agents put in Markdown: <br> breaks the line (often inside a table cell), and
            // the common entities read as their character.
            c == '<' -> {
                val tag = BREAK_TAG.matchAt(text, i)
                if (tag != null) { append('\n'); i += tag.value.length } else { append(c); i++ }
            }
            c == '&' -> {
                val entity = ENTITIES.keys.firstOrNull { text.startsWith(it, i) }
                if (entity != null) { append(ENTITIES.getValue(entity)); i += entity.length } else { append(c); i++ }
            }
            text.startsWith("[INFERENCE]", i) && text.getOrNull(i + "[INFERENCE]".length) != '(' -> {
                pushStringAnnotation(INLINE_CODE, "inference")
                withStyle(bold) { append("[INFERENCE]") }
                pop()
                i += "[INFERENCE]".length
            }
            c == '[' -> {
                val close = text.indexOf("](", i)
                val end = if (close > i) text.indexOf(')', close) else -1
                if (close > i && end > close) {
                    val target = text.substring(close + 2, end).trim()
                    if (link != null && openableLink(target)) {
                        withLink(LinkAnnotation.Url(target, link)) { append(text, i + 1, close) }
                    } else {
                        append(text, i + 1, close)
                    }
                    i = end + 1
                } else { append(c); i++ }
            }
            else -> { append(c); i++ }
        }
    }
}

/** A table column reads as identifiers when every body cell is one word of path or name characters. */
private val IDENTIFIER = Regex("^[\\w./:@#-]+$")

/**
 * Text whose [INLINE_CODE] ranges sit on a chip (§16.3): a codeChip fill
 * with a hairline edge, 6 dp corners and 4 dp either side, drawn behind the
 * glyphs line by line so a wrapped span gets one chip per line.
 */
@Composable
private fun InlineText(
    text: AnnotatedString,
    style: TextStyle,
    colors: ChatColors,
    modifier: Modifier = Modifier,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
) {
    val chips = remember(text) { text.getStringAnnotations(INLINE_CODE, 0, text.length) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val fill = colors.codeChip
    val edge = colors.border.copy(alpha = 0.6f)
    val hair = 1.dp
    val chipped = if (chips.isEmpty()) modifier else modifier.drawBehind {
        val laid = layout?.takeIf { it.layoutInput.text == text } ?: return@drawBehind
        // Less than a space's width, so the chip never runs over the space next to it.
        val pad = 2.dp.toPx()
        val hairPx = hair.toPx()
        val inset = 2.dp.toPx()
        val corner = CornerRadius(6.dp.toPx())
        chips.filter { it.end > it.start }.forEach { chip ->
            val first = laid.getLineForOffset(chip.start)
            val last = laid.getLineForOffset(chip.end - 1)
            for (line in first..last) {
                val left = if (line == first) laid.getBoundingBox(chip.start).left else laid.getLineLeft(line)
                val right = if (line == last) laid.getBoundingBox(chip.end - 1).right else laid.getLineRight(line)
                val top = laid.getLineTop(line) + inset
                val bottom = laid.getLineBottom(line) - inset
                val origin = Offset(left - pad, top)
                val box = Size(right - left + 2 * pad, bottom - top)
                val inference = chip.item == "inference"
                drawRoundRect(if (inference) colors.warnBg else fill, origin, box, corner)
                drawRoundRect(if (inference) colors.blocked else edge, origin, box, corner, style = Stroke(hairPx))
            }
        }
    }
    Text(text, style = style, softWrap = softWrap, maxLines = maxLines, onTextLayout = { layout = it }, modifier = chipped)
}

/** The gap between two paragraphs or other unlike blocks of a reply. */
private val PARAGRAPH_GAP = 12.dp

/** [content] as selectable text, its selection held by [state], or plain when [on] is false. */
@Composable
private fun Selectable(on: Boolean, state: SelectionState, modifier: Modifier, content: @Composable () -> Unit) {
    if (on) SelectionContainer(state, modifier, content) else Box(modifier) { content() }
}

/**
 * A block that answers a hold itself (code, a diagram, a table): out of the text selection, and its down is
 * consumed after its own handlers have seen it, so the message's hold ([messageHold] in ChatRows) never counts the gesture
 * as its own. Its own long press (or none) decides what a hold does there.
 */
@Composable
private fun OwnsPress(content: @Composable () -> Unit) {
    androidx.compose.foundation.text.selection.DisableSelection {
        Box(Modifier.pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false).consume() } }) { content() }
    }
}

/** A block's inline marks, for the kinds that have them. */
private fun inlineOf(block: MdBlock, code: SpanStyle, link: TextLinkStyles): AnnotatedString? = when (block) {
    is MdBlock.Paragraph -> inlineMarkdown(block.text, code, link)
    is MdBlock.Heading -> inlineMarkdown(block.text, code, link)
    is MdBlock.Bullet -> inlineMarkdown(block.text, code, link)
    is MdBlock.Quote -> inlineMarkdown(block.text, code, link)
    else -> null
}

/**
 * Where a growing text's settled part ends: just after its last blank line outside code and directives,
 * [from] with none after it. What comes before it can no longer change how it parses
 * ([markdownBlocks] ends every block at a blank line), so it parses alone to the same blocks.
 * [from] must itself be such a cut (or 0): the scan starts there, outside any fence.
 */
internal fun frozenCut(text: String, from: Int = 0): Int {
    val fences = MarkdownFences()
    var cut = from
    var at = from
    while (at < text.length) {
        val end = text.indexOf('\n', at).let { if (it < 0) text.length else it }
        var first = at
        while (first < end && text[first].isWhitespace()) first++
        if (first == end) {
            if (fences.empty && end < text.length) cut = end + 1
        } else if (text[first] in "`~:<" || fences.inDetails) {
            fences.consume(text.substring(first, end))
        }
        at = end + 1
    }
    return cut
}

/**
 * The settled blocks of a reply being written ([frozenCut]), kept with their inline marks between
 * frames; only the open tail is parsed again, healed for display ([healed]).
 */
internal class MdFreeze {
    private var prefix = ""
    private var styles: Pair<SpanStyle, TextLinkStyles>? = null
    private var blocks: List<MdBlock> = emptyList()
    private var inline: List<AnnotatedString?> = emptyList()

    fun parse(text: String, code: SpanStyle, link: TextLinkStyles): Pair<List<MdBlock>, List<AnnotatedString?>> {
        val grows = styles == code to link && text.startsWith(prefix)
        if (!grows) {
            prefix = ""
            styles = code to link
            blocks = emptyList()
            inline = emptyList()
        }
        // Only the text after what settled is scanned and parsed again.
        val cut = frozenCut(text, prefix.length)
        if (cut > prefix.length) {
            // Only the part that settled since: blank-line bounded parts parse alone to the same blocks.
            val settled = markdownBlocks(text.substring(prefix.length, cut))
            prefix = text.substring(0, cut)
            blocks = blocks + settled
            inline = inline + settled.map { inlineOf(it, code, link) }
        }
        val tail = markdownBlocks(healed(text.substring(cut)))
        return (blocks + tail) to (inline + tail.map { inlineOf(it, code, link) })
    }
}

/**
 * A reply's Markdown. [dense] sets the prose on 22 sp lines instead of 24,
 * for the short window over the keyboard (see [ChatType.prose]). A message bubble that has actions of
 * its own passes [selectable] false to take no part in selection. [selection] is the container's state, for a caller that clears it. [streaming]: the text only grows,
 * a reply being written; the blocks before its last blank line are parsed once and kept
 * ([MdFreeze]), only the open tail is parsed again. Both read the same blocks, so the finished
 * reply draws exactly what the live one did.
 */
@Composable
fun Markdown(text: String, colors: ChatColors, modifier: Modifier = Modifier, color: Color = colors.text, dense: Boolean = false, selectable: Boolean = true, selection: SelectionState = rememberSelectionState(), streaming: Boolean = false) {
    val codeStyle = rememberCodeStyle(colors)
    val code = remember(codeStyle) { SpanStyle(fontFamily = FontFamily.Monospace, fontSize = ChatType.inlineCode, color = codeStyle.inline.color) }
    val link = remember(colors) { TextLinkStyles(SpanStyle(color = colors.accentText, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline)) }
    val freeze = remember { MdFreeze() }
    // Each block's inline marks, parsed once per text: a recomposition that changes nothing (a scroll, a
    // status tick while the reply streams) does not parse the whole reply again.
    val (blocks, inline) = remember(text, streaming, code, link) {
        if (streaming) {
            freeze.parse(text, code, link)
        } else {
            markdownBlocks(text).let { it to it.map { block -> inlineOf(block, code, link) } }
        }
    }
    // A block still being written is not a command yet.
    val run = LocalRunCommand.current.let { if (streaming) it?.shownOnly() else it }
    androidx.compose.runtime.CompositionLocalProvider(LocalRunCommand provides run) {
        Selectable(selectable, selection, modifier) {
            MarkdownBlocks(blocks, colors, color, dense, code, link, inline)
        }
    }
}

@Composable
private fun MarkdownBlocks(
    blocks: List<MdBlock>, colors: ChatColors, color: Color, dense: Boolean,
    code: SpanStyle, link: TextLinkStyles,
    inline: List<AnnotatedString?> = remember(blocks, code, link) { blocks.map { inlineOf(it, code, link) } },
) {
    val codeStyle = rememberCodeStyle(colors)
    val body = ChatType.prose(dense).copy(color = color)
    // The marker box is one prose line tall, so the dot centres on the first line at any font scale.
    val markerLine = with(LocalDensity.current) { body.lineHeight.toDp() }
    Column {
            blocks.forEachIndexed { index, block ->
                val previous = blocks.getOrNull(index - 1)
                val top = when {
                    previous == null -> 0.dp
                    block is MdBlock.Heading -> 16.dp
                    previous is MdBlock.Heading -> 4.dp
                    previous is MdBlock.Bullet && block is MdBlock.Bullet -> 6.dp
                    previous is MdBlock.Quote && block is MdBlock.Quote -> 0.dp
                    else -> PARAGRAPH_GAP
                }
                val gap = Modifier.padding(top = top)
                // Prose keeps a readable line; code and tables keep the full width.
                val prose = gap.widthIn(max = LocalProseMaxWidth.current)
                when (block) {
                    is MdBlock.Paragraph -> InlineText(inline[index]!!, body, colors, prose)
                    is MdBlock.Heading -> InlineText(
                        inline[index]!!,
                        (if (block.level == 1) ChatType.heading1 else ChatType.heading2).copy(color = codeStyle.heading ?: color),
                        colors,
                        prose.semantics { heading() },
                    )
                    is MdBlock.Bullet -> {
                    val taskState = block.task?.let { stringResource(if (it) R.string.chat_tool_done else R.string.chat_subagents_pending) }
                    Row(prose.padding(start = (block.depth * 16).dp).then(if (taskState != null) Modifier.semantics(mergeDescendants = true) { stateDescription = taskState } else Modifier)) {
                        val text = inline[index]!!
                        if (block.task == null && block.marker != "•") {
                            // A number shares the text's baseline and fits "99." rather than wrapping "10." to "1".
                            Text(
                                block.marker,
                                style = body.copy(color = codeStyle.bullet ?: colors.muted),
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.widthIn(min = 26.dp).padding(end = 4.dp).alignByBaseline(),
                            )
                            InlineText(text, body, colors, Modifier.alignByBaseline())
                            return@Row
                        }
                        // A hanging indent: wrapped lines run under the text, not under the dot.
                        Box(Modifier.width(if (block.task != null) 24.dp else 16.dp).height(markerLine), contentAlignment = Alignment.CenterStart) {
                            when {
                                // A checklist box, ticked when done: drawn, never the literal "[x]".
                                block.task != null -> Box(
                                    Modifier.size(16.dp).clip(RoundedCornerShape(4.dp))
                                        .then(if (block.task) Modifier.background(colors.accentText) else Modifier.border(1.5.dp, colors.muted, RoundedCornerShape(4.dp))),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (block.task) Icon(Icons.Default.Check, null, tint = colors.codeBg, modifier = Modifier.size(12.dp))
                                }
                                // A nested level alternates to a ring, so the outline of a deep list reads at a glance.
                                block.depth % 2 == 1 -> Box(Modifier.size(5.5.dp).border(1.2.dp, codeStyle.bullet ?: colors.muted, CircleShape))
                                else -> Box(Modifier.size(4.8.dp).clip(CircleShape).background(codeStyle.bullet ?: colors.muted))
                            }
                        }
                        InlineText(text, if (block.task == true) body.copy(color = colors.muted) else body, colors)
                    }
                    }
                    is MdBlock.Quote -> Row(prose.height(IntrinsicSize.Min)) {
                        Box(Modifier.width(3.dp).fillMaxHeight().background(colors.rule))
                        Spacer(Modifier.width(11.dp))
                        InlineText(inline[index]!!, ChatType.quote.copy(color = colors.muted), colors)
                    }
                    is MdBlock.Code -> OwnsPress {
                        if (block.language.equals("svg", ignoreCase = true) && block.code.contains("<svg", ignoreCase = true)) SvgCodeBlock(block.code, colors, gap)
                        else if (block.language.equals("mermaid", ignoreCase = true)) MermaidCodeBlock(block.code, colors, gap)
                        else CodeBlock(block.code, colors, block.language, gap)
                    }
                    is MdBlock.Math -> OwnsPress { MathBlock(block.tex, colors, gap) }
                    is MdBlock.Table -> OwnsPress { Table(block, colors, code, link, gap) }
                    MdBlock.Rule -> Box(prose.padding(vertical = 12.dp).fillMaxWidth().height(1.dp).background(colors.border))
                    is MdBlock.Directive -> DirectiveBlock(block, colors, gap) { children ->
                        MarkdownBlocks(children, colors, colors.text, dense, code, link)
                    }
                }
            }
    }
}

/** Whether a code block starts cut to [CODE_COLLAPSED_LINES]: past [CODE_COLLAPSE_OVER] lines, a trailing newline not counted. */
fun codeStartsCollapsed(code: String): Boolean = code.trimEnd('\n').lines().size > CODE_COLLAPSE_OVER

/**
 * A code block: a bar with the language, Copy and, on a shell script, Run ([LocalRunCommand]), then the code, which
 * scrolls sideways and never wraps. Past [CODE_COLLAPSE_OVER] lines it starts
 * cut to [CODE_COLLAPSED_LINES] with "Show all N lines". The bar is 28 dp;
 * Copy's touch area is 48 dp square, laid over the bar and the code's first
 * line, where a tap does nothing else.
 */
@Composable
fun CodeBlock(code: String, colors: ChatColors, language: String = "", modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val tick = io.github.erikfrish.herdline.ui.components.rememberTick()
    var copied by remember { mutableStateOf(0) }
    LaunchedEffect(copied) { if (copied > 0) { kotlinx.coroutines.delay(1500); copied = 0 } }
    val total = remember(code) { code.trimEnd('\n').lines().size }
    val command = remember(language, code) { shellCommand(language, code) }
    val commands = LocalRunCommand.current?.takeIf { command != null }
    val run = commands?.runs?.get(command)
    val start = commands?.run?.takeIf { run == null || run.output.collectAsState().value.ended }
    var all by rememberSaveable(code) { mutableStateOf(!codeStartsCollapsed(code)) }
    val shown = remember(code, all) { if (all) code.trimEnd('\n') else capLines(code, CODE_COLLAPSED_LINES).first }
    val shape = MaterialTheme.shapes.medium
    val scope = rememberCoroutineScope()
    val top = remember { BringIntoViewRequester() }
    val syntax = rememberCodeStyle(colors)
    val styled = remember(shown, language, syntax) { highlight(shown, language, syntax.roles) }
    val proseFence = remember(language) { language.lowercase() in setOf("text", "txt", "plain", "markdown", "md") }
    var wrap by rememberSaveable(code, language) { mutableStateOf(proseFence) }
    // Opened full screen over the chat: closing it returns to the block, the list untouched.
    var wide by rememberSaveable(code) { mutableStateOf(false) }
    if (wide) CodeViewer(code, language, colors) { wide = false }
    Column(
        modifier
            .fillMaxWidth()
            .bringIntoViewRequester(top)
            .clip(shape)
            .background(colors.codeBg)
            .border(1.dp, colors.border, shape)
            .testTag("chat:code"),
    ) {
        // The header and the code share the block menu; the text is out of selection ([OwnsPress]).
        BlockMenu(code, if (total > CODE_COLLAPSE_OVER) ({ wide = true }) else null) {
          Column {
            // The Copy target is the bar itself (48 dp), so it never covers the first line of code.
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(language, style = ChatType.codeBar.copy(color = colors.muted), maxLines = 1, modifier = Modifier.weight(1f))
                if (start != null) Box(
                    Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clickable(role = Role.Button) { tick(); start(language, code) }.padding(horizontal = 10.dp).testTag("chat:code:run"),
                    contentAlignment = Alignment.Center,
                ) { Text(stringResource(R.string.chat_run), style = ChatType.action.copy(color = colors.accentText)) }
                if (total > CODE_COLLAPSE_OVER) Box(
                    Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clickable(role = Role.Button) { wide = true }.padding(horizontal = 10.dp).testTag("chat:code:open"),
                    contentAlignment = Alignment.Center,
                ) { Text(stringResource(R.string.chat_viewer_open), style = ChatType.action.copy(color = colors.accentText)) }
                Box(
                    Modifier
                        .heightIn(min = 48.dp)
                        .widthIn(min = 48.dp)
                        .clickable(role = Role.Button) { wrap = !wrap }
                        .padding(horizontal = 10.dp)
                        .testTag("chat:code:wrap"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.chat_viewer_wrap),
                        style = ChatType.action.copy(color = if (wrap) colors.accentText else colors.muted),
                    )
                }
                Box(
                    Modifier
                        .heightIn(min = 48.dp)
                        .widthIn(min = 48.dp)
                        .clickable(role = Role.Button) {
                            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("code", code))
                            tick()
                            copied++
                        }
                        .padding(horizontal = 10.dp)
                        .testTag("chat:code:copy"),
                    contentAlignment = Alignment.Center,
                ) {
                    if (copied > 0) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = colors.accentText)
                        Text(stringResource(R.string.chat_copied), style = ChatType.action.copy(color = colors.accentText))
                    } else Text(stringResource(R.string.chat_copy), style = ChatType.action.copy(color = colors.accentText))
                }
            }
            Text(
                styled,
                style = ChatType.code.copy(color = colors.text),
                softWrap = wrap,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (wrap) Modifier else Modifier.horizontalScroll(rememberScrollState()))
                    .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            )
          }
        }
        if (total > CODE_COLLAPSE_OVER) {
            Text(
                if (all) stringResource(R.string.chat_show_less) else pluralStringResource(R.plurals.chat_show_all_lines, total, total),
                style = ChatType.action.copy(color = colors.accentText),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Button) {
                        all = !all
                        // Collapsing shrinks the block under the finger: keep its top on screen rather than the list jumping on.
                        if (!all) scope.launch { androidx.compose.runtime.withFrameNanos { }; top.bringIntoView() }
                    }
                    .padding(horizontal = 12.dp, vertical = 14.dp),
            )
        }
        if (run != null) RunResult(run, commands, colors)
    }
}

/** A fenced `svg` block drawn as a picture in the chat theme; the header toggles the highlighted source and copies it. */
@Composable
private fun SvgCodeBlock(code: String, colors: ChatColors, modifier: Modifier) {
    val context = LocalContext.current
    val tick = io.github.erikfrish.herdline.ui.components.rememberTick()
    var copied by remember { mutableStateOf(0) }
    LaunchedEffect(copied) { if (copied > 0) { kotlinx.coroutines.delay(1500); copied = 0 } }
    var showCode by rememberSaveable(code) { mutableStateOf(false) }
    val shape = MaterialTheme.shapes.medium
    val vars = remember(colors) { svgThemeVars(colors) }
    @Composable
    fun Action(label: String, tag: String, onClick: () -> Unit) = Box(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = ChatType.action.copy(color = colors.accentText)) }
    Column(modifier.fillMaxWidth().clip(shape).background(colors.codeBg).border(1.dp, colors.outline, shape).testTag("chat:svg")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("svg", style = ChatType.codeBar.copy(color = colors.muted), maxLines = 1, modifier = Modifier.weight(1f))
            Action(stringResource(if (showCode) R.string.chat_svg_preview else R.string.chat_svg_code), "chat:svg:toggle") { showCode = !showCode }
            Action(stringResource(if (copied > 0) R.string.chat_copied else R.string.chat_copy), "chat:code:copy") {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("svg", code))
                tick()
                copied++
            }
        }
        if (showCode) {
            val syntax = rememberCodeStyle(colors)
            val styled = remember(code, syntax) { highlight(code.trimEnd('\n'), "xml", syntax.roles) }
            Text(
                styled,
                style = ChatType.code.copy(color = colors.text),
                softWrap = false,
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            )
        } else {
            SvgPicture(code, stringResource(R.string.chat_image), Modifier.padding(8.dp), vars)
        }
    }
}

/**
 * Whether [table]'s first column names things (files, paths, ids) and so is set in monospace:
 * every cell one token, and at least one with a dot, slash or other code mark. A column of
 * plain words ("Chat", "Core") stays in the prose face.
 */
internal fun identifierColumn(table: MdBlock.Table): Boolean =
    table.rows.isNotEmpty() && table.rows.all { IDENTIFIER.matches(it.first()) } &&
        table.rows.any { row -> row.first().any { it in "./:@#_-" } }

/** A text column wraps at no more than this share of the table's viewport, so one long description never takes the whole width. */
private const val TABLE_TEXT_CAP = 0.62f

/** The first column of a wide table is pinned only while it takes at most this share of the viewport. */
private const val TABLE_PIN_MAX = 0.35f

/**
 * A pipe table in a hairline outline. A compact table is as wide as its cells; a long text cell wraps at
 * [TABLE_TEXT_CAP] of the viewport and its row takes the tallest cell's height, text at the top. Columns of one-token
 * cells (ids, paths, numbers) never wrap. Wider than the viewport, the table scrolls sideways (a fade marks the
 * hidden side) and an identifier first column stays pinned when it is narrow.
 */
@Composable
private fun Table(table: MdBlock.Table, colors: ChatColors, code: SpanStyle, link: TextLinkStyles, modifier: Modifier) {
    val shape = MaterialTheme.shapes.small
    val idColumn = remember(table) { identifierColumn(table) }
    val columns = table.header.size
    val count = table.rows.size + 1
    // Every cell parsed once per table, a <br> reading " · ".
    val cells = remember(table, code, link) {
        (listOf(table.header) + table.rows).map { row -> row.map { inlineMarkdown(it.replace(BREAK_TAG, " · "), code, link) } }
    }
    // A column of single tokens keeps its natural width; any other column may wrap.
    val compact = remember(table) { BooleanArray(columns) { c -> table.rows.all { IDENTIFIER.matches(it[c]) } } }
    val scroll = rememberScrollState()
    var pinned by remember { mutableStateOf(false) }
    // The cell whose long-press menu is open (row * columns + column), and whether the wide viewer is up.
    var menuCell by remember { mutableStateOf(-1) }
    var wide by remember { mutableStateOf(false) }
    if (wide) TableViewer(table, colors) { wide = false }
    val fade = colors.border
    BoxWithConstraints(
        modifier.clip(shape).border(1.dp, colors.border, shape).testTag("chat:table")
            .drawWithContent {
                drawContent()
                val edge = 20.dp.toPx()
                if (scroll.canScrollForward) drawRect(Brush.horizontalGradient(listOf(Color.Transparent, fade.copy(alpha = 0.45f)), size.width - edge, size.width), Offset(size.width - edge, 0f), Size(edge, size.height))
                if (scroll.canScrollBackward && !pinned) drawRect(Brush.horizontalGradient(listOf(fade.copy(alpha = 0.45f), Color.Transparent), 0f, edge), Offset.Zero, Size(edge, size.height))
            },
    ) {
        val viewport = constraints.maxWidth
        val cap = (viewport * TABLE_TEXT_CAP).toInt().coerceAtLeast(with(LocalDensity.current) { 140.dp.roundToPx() })
        Layout(
            content = {
                for (row in 0 until count) for (column in 0 until columns) {
                    val pin = pinned && column == 0
                    val rule = colors.border
                    val bg = colors.bg
                    val cellIndex = row * columns + column
                    Box(
                        Modifier
                            .heightIn(min = 30.dp)
                            .onCellLongPress { menuCell = cellIndex }
                            .then(if (pin) Modifier.background(bg) else Modifier)
                            .drawBehind {
                                if (row < count - 1) drawLine(rule, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
                                if (pin) drawLine(rule, Offset(size.width, 0f), Offset(size.width, size.height), 1.dp.toPx())
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = when (table.align.getOrNull(column)) {
                            ColumnAlign.Center -> Alignment.TopCenter
                            ColumnAlign.End -> Alignment.TopEnd
                            else -> Alignment.TopStart
                        },
                    ) {
                        val style = ChatType.table.copy(
                            color = colors.text,
                            fontWeight = if (row == 0) FontWeight.SemiBold else FontWeight.Normal,
                            fontFamily = if (row > 0 && column == 0 && idColumn) FontFamily.Monospace else null,
                        )
                        InlineText(cells[row][column], style, colors)
                        if (menuCell == cellIndex) TableCellMenu(table, row, column, true, { menuCell = -1 }, { wide = true })
                    }
                }
            },
            modifier = Modifier.horizontalScroll(scroll),
        ) { measurables, _ ->
            val widths = IntArray(columns) { c ->
                var w = 0
                for (r in 0 until count) w = maxOf(w, measurables[r * columns + c].maxIntrinsicWidth(Constraints.Infinity))
                if (compact[c]) w else minOf(w, cap)
            }
            val heights = IntArray(count) { r ->
                var h = 0
                for (c in 0 until columns) h = maxOf(h, measurables[r * columns + c].maxIntrinsicHeight(widths[c]))
                h
            }
            val total = widths.sum()
            val pin = idColumn && total > viewport && widths[0] <= viewport * TABLE_PIN_MAX
            if (pin != pinned) pinned = pin
            val placeables = measurables.mapIndexed { i, m -> m.measure(Constraints.fixed(widths[i % columns], heights[i / columns])) }
            layout(total, heights.sum()) {
                var y = 0
                for (r in 0 until count) {
                    var x = 0
                    for (c in 0 until columns) {
                        if (!(pin && c == 0)) placeables[r * columns + c].placeRelative(x, y)
                        x += widths[c]
                    }
                    y += heights[r]
                }
                // The pinned column is placed last, over the cells that scroll under it.
                if (pin) {
                    y = 0
                    for (r in 0 until count) { placeables[r * columns].placeRelative(scroll.value, y, 1f); y += heights[r] }
                }
            }
        }
    }
}
