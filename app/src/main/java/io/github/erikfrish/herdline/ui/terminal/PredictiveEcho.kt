package io.github.erikfrish.herdline.ui.terminal

import android.os.SystemClock
import io.github.erikfrish.herdline.core.RenderFrame

private val sensitivePrompt = Regex(
    """password\s*:|passphrase|pin\s*:|enter\s+pin|passcode|secret|token\s*:|verification\s+code|otp\s*:""",
    RegexOption.IGNORE_CASE,
)

internal fun isPasswordPrompt(row: String) = sensitivePrompt.containsMatchIn(row)

/** Only the unacknowledged suffix. Never part of the frame, selection, or accessible text. */
internal class PredictiveEcho(private val clock: () -> Long = SystemClock::uptimeMillis) {
    var text = ""
        private set
    var startRow = 0
        private set
    var startCol = 0
        private set
    private var paneId: String? = null
    private var checkedFrame: RenderFrame? = null
    private var started = 0L

    fun clear() {
        text = ""
        paneId = null
        checkedFrame = null
    }

    fun onBackspace() {
        if (text.length <= 1 || clock() - started > MAX_AGE) clear() else text = text.dropLast(1)
    }

    private fun eligible(frame: RenderFrame): RenderFrame.PaneArea? {
        val c = frame.cursor
        if (!c.visible || frame.popup != null || c.x !in 0 until frame.cols || c.y !in 0 until frame.rows) return null
        return frame.panes.firstOrNull {
            it.focused && !it.mouseReporting && !it.alternateScreen && it.rect.contains(c.x, c.y)
        }
    }

    fun onText(frame: RenderFrame?, input: String) {
        if (frame == null || input.any { it !in ' '..'~' }) return clear()
        if (input.isEmpty()) return
        val pane = eligible(frame) ?: return clear()
        val c = frame.cursor
        if (clock() - started > MAX_AGE) clear()
        if (input.length > minOf(frame.cols, pane.rect.x + pane.rect.width) - c.x - text.length) return clear()
        if (frame !== checkedFrame) {
            if (isPasswordPrompt(lineOf(rowCells(frame, c.y)))) return clear()
            checkedFrame = frame
        }
        if (text.isEmpty()) {
            paneId = pane.id
            startRow = c.y
            startCol = c.x
            started = clock()
        } else if (paneId != pane.id || startRow != c.y || startCol != c.x) return clear()
        text += input
    }

    fun onFrame(frame: RenderFrame?) {
        if (text.isEmpty()) return
        if (frame == null || clock() - started > MAX_AGE) return clear()
        val pane = eligible(frame) ?: return clear()
        val c = frame.cursor
        val advanced = c.x - startCol
        if (pane.id != paneId || c.y != startRow || advanced !in 0..text.length ||
            startCol + text.length > minOf(frame.cols, pane.rect.x + pane.rect.width)
        ) return clear()
        val cells = rowCells(frame, startRow)
        if (isPasswordPrompt(lineOf(cells))) return clear()
        checkedFrame = frame
        if (advanced == 0) return
        for (i in 0 until advanced) {
            val actual = cells[startCol + i] ?: " "
            if (actual.singleOrNull() != text[i]) return clear()
        }
        if (advanced == text.length) return clear()
        text = text.substring(advanced)
        startCol = c.x
    }

    fun remainingMillis() = MAX_AGE + 1 - (clock() - started)

    private companion object {
        const val MAX_AGE = 2500L
    }
}
