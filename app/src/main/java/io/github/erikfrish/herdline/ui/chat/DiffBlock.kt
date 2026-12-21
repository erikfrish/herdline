package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.remember
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.zIndex
import io.github.erikfrish.herdline.ui.theme.contrast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import io.github.erikfrish.herdline.R
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import io.github.erikfrish.herdline.ui.theme.ensureContrast
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Whether [text] is a unified diff: a `@@ -a,b +c,d @@` hunk header, or a `---` line followed by `+++`.
 * Plain output that merely has lines starting with + or - is not.
 */
internal fun isUnifiedDiff(text: String): Boolean {
    var previousMinus = false
    for (line in text.lineSequence()) {
        if (line.startsWith("@@ -") && line.indexOf("@@", 3) > 0) return true
        if (previousMinus && line.startsWith("+++ ")) return true
        previousMinus = line.startsWith("--- ")
    }
    return false
}

internal sealed interface DiffRow {
    data class Hunk(val oldStart: Int, val newStart: Int, val header: String, val contextFn: String) : DiffRow
    data class Del(val oldLine: Int, val text: String) : DiffRow
    data class Add(val newLine: Int, val text: String) : DiffRow
    data class Context(val oldLine: Int, val newLine: Int, val text: String) : DiffRow
    data class Meta(val text: String) : DiffRow
}

private val hunkHeader = Regex("""@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@(.*)""")

internal fun parseDiff(text: String): List<DiffRow> = buildList {
    var old = 1
    var new = 1
    var left = 0L
    var right = 0L
    var file = false
    for (line in text.trimEnd('\r', '\n').lineSequence()) {
        val hunk = if (line.startsWith("@@")) hunkHeader.matchEntire(line)?.groupValues else null
        val inHunk = left > 0 || right > 0
        when {
            hunk != null -> {
                old = hunk[1].toIntOrNull() ?: 0
                new = hunk[3].toIntOrNull() ?: 0
                left = hunk[2].toLongOrNull() ?: 1
                right = hunk[4].toLongOrNull() ?: 1
                file = false
                add(DiffRow.Hunk(old, new, line.substring(3, line.indexOf(" @@", 3)), hunk[5].trim()))
            }
            line.startsWith("diff --git ") || (!inHunk && (line.startsWith("--- ") || line.startsWith("+++ "))) -> {
                file = line.startsWith("+++ ")
                left = 0
                right = 0
                old = 1
                new = 1
                add(DiffRow.Meta(line))
            }
            (inHunk || file) && line.startsWith('-') -> { add(DiffRow.Del(old++, line.drop(1))); left-- }
            (inHunk || file) && line.startsWith('+') -> { add(DiffRow.Add(new++, line.drop(1))); right-- }
            (inHunk || file) && line.startsWith(' ') -> {
                add(DiffRow.Context(old++, new++, line.drop(1)))
                left--
                right--
            }
            else -> add(DiffRow.Meta(line))
        }
    }
}

internal fun diffPath(header: String): String? = header.drop(4).substringBefore('\t').trim().trim('"')
    .takeUnless { it.isBlank() || it == "/dev/null" }?.let {
        if (it.startsWith("a/") || it.startsWith("b/")) it.drop(2) else it
    }

private val wordToken = Regex("""[\p{L}\p{N}_]+|\s+|[^\s\p{L}\p{N}_]""")

/** Bounded token LCS; avoid a quadratic table for generated/minified lines. */
internal fun wordChanges(before: String, after: String): Pair<List<IntRange>, List<IntRange>> {
    if (before == after) return emptyList<IntRange>() to emptyList()
    val a = wordToken.findAll(before).take(257).toList()
    val b = wordToken.findAll(after).take(257).toList()
    if (a.size > 256 || b.size > 256) return listOf(before.indices) to listOf(after.indices)
    val left = a.map { it.value }
    val right = b.map { it.value }
    val lengths = Array(a.size + 1) { IntArray(b.size + 1) }
    for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
        lengths[i][j] = if (left[i] == right[j]) lengths[i + 1][j + 1] + 1
        else maxOf(lengths[i + 1][j], lengths[i][j + 1])
    }
    val deleted = mutableListOf<IntRange>()
    val added = mutableListOf<IntRange>()
    var i = 0
    var j = 0
    while (i < a.size || j < b.size) {
        when {
            i < a.size && j < b.size && left[i] == right[j] -> { i++; j++ }
            j == b.size || i < a.size && lengths[i + 1][j] >= lengths[i][j + 1] -> deleted.add(a[i++].range)
            else -> added.add(b[j++].range)
        }
    }
    return deleted to added
}

/** How strongly an added or removed line's colour tints its row. */
internal const val DIFF_TINT = 0.12f

/** [base] as text on [ground] under its own [DIFF_TINT] wash, moved toward black or white until it reads at 4.5:1. */
internal fun diffTextColor(base: Color, ground: Color): Color {
    val row = base.copy(alpha = DIFF_TINT).compositeOver(ground)
    return ensureContrast(base, listOf(row), 4.5f, if (ground.luminance() > 0.5f) Color.Black else Color.White)
}

internal class DiffLines(val body: List<ViewerLine>, val gutters: List<AnnotatedString>)

private class DiffInk(base: Color, ground: Color, syntax: CodeStyle, changed: Boolean) {
    val wash = if (changed) base.copy(alpha = DIFF_TINT) else Color.Transparent
    private val row = wash.compositeOver(ground)
    private val toward = if (contrast(Color.White, row) > contrast(Color.Black, row)) Color.White else Color.Black
    val emphasis = if (changed) {
        var alpha = .28f
        while (alpha > 0f && contrast(toward, base.copy(alpha = alpha).compositeOver(row)) < 4.5f) {
            alpha = (alpha - .02f).coerceAtLeast(0f)
        }
        base.copy(alpha = alpha)
    } else Color.Transparent
    private val backgrounds = listOf(row, emphasis.compositeOver(row))
    val ink = ensureContrast(base, backgrounds, 4.5f, toward)
    val roles = syntax.roles.mapValues { (_, span) -> span.copy(color = ensureContrast(span.color, backgrounds, 4.5f, toward)) }
}

@Composable
internal fun rememberDiffLines(text: String, colors: ChatColors): DiffLines {
    val syntax = rememberCodeStyle(colors)
    return remember(text, colors, syntax) {
        val rows = parseDiff(text)
        val add = DiffInk(colors.done, colors.codeBg, syntax, true)
        val del = DiffInk(colors.err, colors.codeBg, syntax, true)
        val plain = DiffInk(colors.text, colors.codeBg, syntax, false)
        val accent = DiffInk(colors.accentText, colors.codeBg, syntax, false)
        val digits = rows.maxOf { row -> when (row) {
            is DiffRow.Add -> row.newLine
            is DiffRow.Del -> row.oldLine
            is DiffRow.Context -> maxOf(row.oldLine, row.newLine)
            else -> 0
        } }.toString().length
        val gutters = ArrayList<AnnotatedString>(rows.size)
        val changes = arrayOfNulls<List<IntRange>>(rows.size)
        var language = ""
        val lines = rows.mapIndexed { index, row ->
            val paint = when (row) {
                is DiffRow.Add -> add
                is DiffRow.Del -> del
                is DiffRow.Hunk -> accent
                else -> plain
            }
            val content: String
            var old = ""
            var new = ""
            var marker = " "
            when (row) {
                is DiffRow.Add -> { new = row.newLine.toString(); marker = "+"; content = row.text }
                is DiffRow.Del -> {
                    old = row.oldLine.toString()
                    marker = "-"
                    content = row.text
                    if (rows.getOrNull(index - 1) !is DiffRow.Del) {
                        var split = index + 1
                        while (rows.getOrNull(split) is DiffRow.Del) split++
                        for (i in index until split) {
                            val j = split + i - index
                            val peer = rows.getOrNull(j) as? DiffRow.Add ?: break
                            val (before, after) = wordChanges((rows[i] as DiffRow.Del).text, peer.text)
                            changes[i] = before
                            changes[j] = after
                        }
                    }
                }
                is DiffRow.Context -> { old = row.oldLine.toString(); new = row.newLine.toString(); content = row.text }
                is DiffRow.Hunk -> content = "⋯ ${row.header}  ${row.contextFn}".trimEnd()
                is DiffRow.Meta -> {
                    content = row.text
                    if (content.startsWith("--- ") || content.startsWith("diff --git ")) language = ""
                    if (content.startsWith("--- ") || content.startsWith("+++ ")) {
                        diffPath(content)?.let { language = it.substringAfterLast('.', "") }
                    }
                }
            }
            gutters += AnnotatedString(" ${old.padStart(digits)} ${new.padStart(digits)} $marker ", SpanStyle(color = paint.ink))
            val body = buildAnnotatedString {
                append(content)
                addStyle(SpanStyle(color = paint.ink), 0, length)
                if (language.isNotEmpty() && row !is DiffRow.Meta && row !is DiffRow.Hunk) {
                    for (token in codeTokens(content, language)) addStyle(paint.roles.getValue(token.role), token.start, token.end)
                }
                changes[index]?.forEach { addStyle(SpanStyle(background = paint.emphasis), it.first, it.last + 1) }
            }
            ViewerLine(body, paint.wash)
        }
        DiffLines(lines, gutters)
    }
}

/** The diff's monospace face, shared by the block and its full-screen viewer. */
internal val DIFF_STYLE = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, lineHeight = 18.sp)

@Composable
internal fun DiffLine(gutter: AnnotatedString, body: AnnotatedString, wash: Color, ground: Color, across: ScrollState?, wrap: Boolean) {
    Row(Modifier.fillMaxWidth().background(wash)) {
        // Counter the shared scroll during placement, without recomposing on each pixel.
        Text(gutter, Modifier.zIndex(1f).offset { IntOffset(across?.value ?: 0, 0) }.background(wash.compositeOver(ground)),
            style = DIFF_STYLE, softWrap = false)
        Text(body, Modifier.padding(end = 12.dp), style = DIFF_STYLE, softWrap = wrap)
    }
}

/** A diff line's text colour and its row wash ([Color.Transparent] for none): added green, removed red, hunk headers in the accent. */
internal fun diffLineColors(line: String, colors: ChatColors): Pair<Color, Color> {
    val add = line.startsWith("+") && !line.startsWith("+++")
    val del = line.startsWith("-") && !line.startsWith("---")
    val tint = if (add) colors.done else if (del) colors.err else null
    val ink = when {
        tint != null -> diffTextColor(tint, colors.codeBg)
        line.startsWith("@@") -> colors.accentText
        else -> colors.text
    }
    return ink to (tint?.copy(alpha = DIFF_TINT) ?: Color.Transparent)
}

/**
 * A unified diff: added lines green, removed red, both tinted across the block's whole width (or the
 * longest line's, which scrolls sideways), hunk headers in the accent. Past [CODE_COLLAPSE_OVER] lines
 * a header offers it full screen ([DiffViewer]).
 */
@Composable
internal fun DiffBlock(text: String, colors: ChatColors, modifier: Modifier = Modifier, openable: Boolean = true) {
    val diff = rememberDiffLines(text, colors)
    val lines = diff.body
    val across = rememberScrollState()
    var open by rememberSaveable(text) { mutableStateOf(false) }
    if (open) DiffViewer(text, colors) { open = false }
    // Inside a tool row's FullOutput the block is not [openable]: that one owns the menu and the full view.
    val menu: @Composable (@Composable () -> Unit) -> Unit = { body ->
        if (openable) BlockMenu(text.trimEnd('\n'), if (lines.size > CODE_COLLAPSE_OVER) ({ open = true }) else null, modifier.fillMaxWidth(), body)
        else Box(modifier.fillMaxWidth()) { body() }
    }
    menu {
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.codeBg)) {
        Column {
            if (openable && lines.size > CODE_COLLAPSE_OVER) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("diff", style = ChatType.codeBar.copy(color = colors.muted), maxLines = 1, modifier = Modifier.weight(1f))
                Box(
                    Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clickable(role = Role.Button) { open = true }.padding(horizontal = 10.dp).testTag("chat:diff:open"),
                    contentAlignment = Alignment.Center,
                ) { Text(stringResource(R.string.chat_viewer_open), style = ChatType.action.copy(color = colors.accentText)) }
            }
            Column(Modifier.horizontalScroll(across).padding(vertical = 8.dp).width(IntrinsicSize.Max).widthIn(min = this@BoxWithConstraints.maxWidth)) {
                lines.forEachIndexed { i, line ->
                    DiffLine(diff.gutters[i], line.text, line.tint, colors.codeBg, across, false)
                }
            }
        }
    }
    }
}
