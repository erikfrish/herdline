package io.github.erikfrish.herdline.ui.terminal

import io.github.erikfrish.herdline.core.RenderFrame

/**
 * What the screen says, cell by cell: word and selection boundaries, the text TalkBack reads, and the
 * last command's output. Pure over [RenderFrame], so none of it needs a view.
 *
 * A row is an array with one slot per column: the character cluster drawn there, [TAIL] for the second
 * column of a wide character, null where nothing is drawn.
 */
internal const val TAIL = ""

/**
 * The cells of [row]. With [readable], text the screen hides or only suggests (invisible, e.g. a typed
 * password, and faint autosuggestions) is left out, as the copied text leaves it out.
 */
internal fun rowCells(frame: RenderFrame, row: Int, readable: Boolean = false): Array<String?> {
    val cells = arrayOfNulls<String>(frame.cols)
    for (run in frame.runs) {
        if (run.row != row) continue
        if (readable && (run.has(RenderFrame.INVISIBLE) || run.has(RenderFrame.FAINT))) continue
        if (run.has(RenderFrame.ASCII)) {
            for (i in run.text.indices) if (run.col + i in cells.indices) cells[run.col + i] = run.text[i].toString()
        } else if (run.col in cells.indices) {
            cells[run.col] = run.text
            if (run.cells > 1) for (c in run.col + 1 until minOf(run.col + run.cells, cells.size)) cells[c] = TAIL
        }
    }
    return cells
}

/** One line per row of the frame, trailing blanks trimmed. */
internal fun screenLines(frame: RenderFrame): List<String> =
    List(frame.rows) { lineOf(rowCells(frame, it, readable = true)) }

internal fun lineOf(cells: Array<String?>): String = buildString {
    for (cell in cells) append(if (cell == null) " " else cell)
}.trimEnd()

internal enum class CellClass { Blank, Border, Separator, Word, Cjk }

/** How a cell groups for word selection. [TAIL] is the caller's to resolve to its head cell. */
internal fun classOf(cell: String?): CellClass {
    if (cell.isNullOrEmpty()) return CellClass.Blank
    val cp = cell.codePointAt(0)
    if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) return CellClass.Blank
    // Box drawing and block elements are pane borders; the Private Use Area holds prompt and icon glyphs.
    if (cp in 0x2500..0x259F || Character.getType(cp) == Character.PRIVATE_USE.toInt()) return CellClass.Border
    if (cp > 0x7F) {
        when (Character.getType(cp).toByte()) {
            Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
            Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION,
            -> return CellClass.Separator
        }
        when (Character.UnicodeScript.of(cp)) {
            Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL,
            -> return CellClass.Cjk
            else -> {}
        }
    }
    // ASCII punctuation stays in the word: paths, URLs and options are one word to a shell user.
    return CellClass.Word
}

/** The column where the character at [col] starts: a wide character's second column maps to its first. */
internal fun headOf(cells: Array<String?>, col: Int): Int {
    var c = col.coerceIn(0, cells.lastIndex.coerceAtLeast(0))
    while (c > 0 && cells[c] == TAIL) c--
    return c
}

/** The last column of the character at [col]: a wide character's second column. */
internal fun tailOf(cells: Array<String?>, col: Int): Int {
    val head = headOf(cells, col)
    return if (head + 1 < cells.size && cells[head + 1] == TAIL) head + 1 else head
}

/**
 * The columns of the word around [col], or null on blank. A run of the same kind (letters and ASCII
 * punctuation; ideographs and kana; ...) is one word; a border or other punctuation is a word of its
 * own character. Whole wide characters always.
 */
internal fun wordAt(cells: Array<String?>, col: Int): IntRange? {
    if (col !in cells.indices) return null
    val head = headOf(cells, col)
    val kind = classOf(cells[head])
    if (kind == CellClass.Blank) return null
    if (kind == CellClass.Border || kind == CellClass.Separator) return head..tailOf(cells, head)
    var start = head
    while (start > 0) {
        val before = headOf(cells, start - 1)
        if (classOf(cells[before]) != kind) break
        start = before
    }
    var end = tailOf(cells, head)
    while (end + 1 < cells.size && classOf(cells[headOf(cells, end + 1)]) == kind) end = tailOf(cells, end + 1)
    return start..end
}

/**
 * The selection a drag to [cell] makes from the word [first]..[last] that the long press picked: the
 * word's far end stays the anchor, so dragging back past the word keeps the word selected. Ends are
 * whole characters. [cellsOf] gives a row's cells.
 */
internal fun dragSelection(
    first: IntArray,
    last: IntArray,
    cell: IntArray,
    cellsOf: (Int) -> Array<String?>,
): Pair<IntArray, IntArray> {
    val before = cell[1] < first[1] || (cell[1] == first[1] && cell[0] < first[0])
    val cells = cellsOf(cell[1])
    return if (before) last to intArrayOf(headOf(cells, cell[0]), cell[1])
    else first to intArrayOf(tailOf(cells, cell[0]), cell[1])
}

/** Whether the cells [from]..[to] of a row show anything but blanks. */
internal fun hasInk(cells: Array<String?>, from: Int, to: Int): Boolean {
    for (c in from.coerceAtLeast(0)..minOf(to, cells.lastIndex)) if (classOf(cells[c]) != CellClass.Blank || cells[c] == TAIL) return true
    return false
}

/**
 * The rows of the last output on a screen of [lines]: the block of non-blank rows right above the prompt
 * line the cursor is on (blank rows between skipped), or, where no cursor shows, the last block on screen.
 * Null when there is none. An agent's own screen has no such blocks; this is for a shell.
 */
internal fun lastOutput(lines: List<String>, cursorRow: Int?): IntRange? {
    var end = (if (cursorRow != null) minOf(cursorRow, lines.size) - 1 else lines.lastIndex)
    while (end >= 0 && lines[end].isBlank()) end--
    if (end < 0) return null
    var start = end
    while (start > 0 && lines[start - 1].isNotBlank()) start--
    return start..end
}

/** The part of [frame] that is "the screen" for reading and copying: the popup, else the focused pane of a split, else all. */
internal fun screenRegion(frame: RenderFrame): RenderFrame.CellRect {
    frame.popup?.let { return it }
    val focused = frame.panes.firstOrNull { it.focused }
    if (focused != null && frame.panes.size > 1) return focused.rect
    return RenderFrame.CellRect(0, 0, frame.cols, frame.rows)
}

/** The text of [region]'s rows, one line each, trailing blanks trimmed; hidden and faint text left out. */
internal fun regionLines(frame: RenderFrame, region: RenderFrame.CellRect): List<String> =
    (region.y until minOf(region.y + region.height, frame.rows)).map { row ->
        val cells = rowCells(frame, row, readable = true)
        val to = minOf(region.x + region.width, cells.size)
        lineOf(if (region.x >= to) emptyArray() else cells.copyOfRange(region.x, to))
    }

/** [lines] as one text, without the blank rows around it. */
internal fun joinedText(lines: List<String>): String = lines.joinToString("\n").trim('\n')

/** Boundaries and copyable text from one snapshot of the same pane. */
internal fun lastOutputSelection(frame: RenderFrame, region: RenderFrame.CellRect): Pair<Pair<IntArray, IntArray>, String>? {
    val lines = regionLines(frame, region)
    val cursor = frame.cursor.takeIf { it.visible && it.y in region.y until region.y + region.height }?.let { it.y - region.y }
    val rows = lastOutput(lines, cursor) ?: return null
    val end = cellColumnOf(rowCells(frame, region.y + rows.last, readable = true), region.x, lines[rows.last].length)
    val cells = intArrayOf(region.x, region.y + rows.first) to intArrayOf(end, region.y + rows.last)
    return cells to joinedText(lines.subList(rows.first, rows.last + 1))
}

/** The frame column of the last character of a trimmed line [length] chars long, counting from [from]. */
private fun cellColumnOf(cells: Array<String?>, from: Int, length: Int): Int {
    var seen = 0
    var last = from
    for (c in from until cells.size) {
        val cell = cells[c]
        if (cell == TAIL) { last = c; continue }
        if (seen >= length) break
        seen += cell?.length ?: 1
        last = c
    }
    return last
}

/** Even a single trailing Return may execute the line in a shell without bracketed paste. */
internal fun pasteNeedsConfirm(text: String): Boolean = text.any { it.isISOControl() && it != '\t' }

/** What the paste confirmation shows of [text]: its first [maxLines] lines with control characters made visible, cut at [maxChars]. */
internal fun pastePreview(text: String, maxLines: Int = 6, maxChars: Int = 400): String {
    val lines = text.take(maxChars * 2 + 1).replace("\r\n", "\n").replace('\r', '\n').trimEnd('\n').split('\n')
    val shown = lines.take(maxLines).joinToString("\n") { line ->
        line.map { if (it.isISOControl() && it != '\t') '\u2400' else it }.joinToString("")
    }
    val cut = if (shown.length > maxChars) shown.take(maxChars).trimEnd() + "…" else shown
    return if (lines.size > maxLines && !cut.endsWith("…")) "$cut\n…" else cut
}
