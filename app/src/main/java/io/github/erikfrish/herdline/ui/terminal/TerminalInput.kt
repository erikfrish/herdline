package io.github.erikfrish.herdline.ui.terminal

import android.text.Editable
import android.text.Selection
import android.text.SpannableStringBuilder
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import java.text.BreakIterator
import java.util.regex.Pattern

/** What turns the pane's copy of a line into the keyboard's: erase this many characters from its end, then type this. */
data class LineEdit(val erase: Int, val type: String) {
    val isEmpty: Boolean get() = erase == 0 && type.isEmpty()
}

/**
 * The edit from [sent], what the pane was given of the line, to [target],
 * what the keyboard now holds. Everything after the first difference is
 * retyped, so a correction of an earlier word replaces exactly that word and
 * what follows it, wherever the keyboard's cursor is. A Backspace erases
 * one grapheme, including any combining marks or joined emoji.
 */
fun lineEdit(sent: String, target: String): LineEdit {
    var common = 0
    val limit = minOf(sent.length, target.length)
    while (common < limit && sent[common] == target[common]) common++
    if (common == sent.length && common == target.length) return LineEdit(0, "")
    if (common == sent.length && (common == 0 ||
            (sent[common - 1] in ' '..'~' && target[common] in ' '..'~'))) {
        return LineEdit(0, target.substring(common))
    }

    // Adding a mark can extend the last shared character in the target alone.
    // Snap to its start before counting the old suffix, not just to a code point.
    val iterator = BreakIterator.getCharacterInstance()
    if (common > 0 && common < target.length) {
        var boundary = 0
        iterator.forEachClusterEnd(target) { end ->
            if (end > common) return@forEachClusterEnd false
            boundary = end
            end < common
        }
        common = boundary
    }
    var erase = 0
    var keep = 0
    iterator.forEachClusterEnd(sent) { end ->
        if (end <= common) keep = end else erase++
        true
    }
    return LineEdit(erase, target.substring(keep))
}

// Android's ICU understands extended graphemes. On older desktop JDKs (including
// JDK 17), only the regex engine groups ZWJ sequences and regional indicator pairs.
private val legacyGraphemePattern: Pattern? = BreakIterator.getCharacterInstance().run {
    val joined = "\uD83D\uDC69\u200D\uD83D\uDCBB"
    setText(joined)
    if (next() == joined.length) null else Pattern.compile("\\X")
}

private inline fun BreakIterator.forEachClusterEnd(text: String, visit: (Int) -> Boolean) {
    val legacy = legacyGraphemePattern
    if (legacy != null) {
        val matcher = legacy.matcher(text)
        while (matcher.find() && visit(matcher.end())) Unit
    } else {
        setText(text)
        while (true) {
            val end = next()
            if (end == BreakIterator.DONE || !visit(end)) break
        }
    }
}

/**
 * Whether [keyCode] only changes what the next key means (Shift, Ctrl, Alt,
 * Meta, Fn, Sym, the locks) and types nothing itself. Such a key is not
 * input: it sends nothing, buzzes no refusal, leaves the latched modifiers
 * for the key it modifies, and keeps the keyboard's line. Taken as a key,
 * Shift started a new line and restarted the keyboard just as it was about
 * to commit the shifted character, which then went to the dropped
 * connection: every capital or shifted symbol typed after other text was
 * lost ("ABCD" from a hardware keyboard or `adb shell input text` arrived
 * as "AC").
 */
internal fun isModifierOnly(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT,
    KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT,
    KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT,
    KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT,
    KeyEvent.KEYCODE_FUNCTION, KeyEvent.KEYCODE_SYM, KeyEvent.KEYCODE_NUM,
    KeyEvent.KEYCODE_CAPS_LOCK, KeyEvent.KEYCODE_NUM_LOCK, KeyEvent.KEYCODE_SCROLL_LOCK,
    -> true
    else -> false
}

/** What text typed or sent from the key bar becomes under the latched modifiers. */
internal sealed interface Latched {
    data class Chord(val codepoint: Int, val meta: Int) : Latched
    data class Text(val text: String) : Latched
}

/**
 * [text] under [meta], the extra-keys row's latched modifiers as KeyEvent
 * meta-state bits: one character is upper-cased by Shift and made a chord by
 * Ctrl or Alt (which is not part of the line, Bellterm #35); longer text goes
 * as it is.
 */
internal fun latched(text: String, meta: Int): Latched {
    if (meta == 0 || text.codePointCount(0, text.length) != 1) return Latched.Text(text)
    var codepoint = text.codePointAt(0)
    if (meta and KeyEvent.META_SHIFT_ON != 0) codepoint = Character.toUpperCase(codepoint)
    return if (meta and (KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON) != 0) {
        Latched.Chord(codepoint, meta)
    } else {
        Latched.Text(String(Character.toChars(codepoint)))
    }
}

/**
 * The line being typed in the terminal as the keyboard sees it. A soft
 * keyboard corrects, completes, and dictates by rewriting text it believes
 * is in the field; without this copy it would see an empty field and append
 * its replacement instead. [sent] is what the pane has been given of it.
 */
internal class LineMirror {
    val editable: Editable = SpannableStringBuilder()
    var sent = ""
        private set

    init {
        Selection.setSelection(editable, 0)
    }

    val isEmpty: Boolean get() = editable.isEmpty() && sent.isEmpty()

    fun pending(): LineEdit = lineEdit(sent, editable.toString())

    fun settled() {
        sent = editable.toString()
    }

    /** Forgets the line: the pane has moved on (Enter, a cursor key, a tap, another pane). */
    fun reset() {
        editable.clearSpans()
        editable.clear()
        Selection.setSelection(editable, 0)
        sent = ""
    }
}

/**
 * The keyboard's connection to the terminal: a real editor over [mirror],
 * so composing regions, corrections, and deletions apply to the right text,
 * with [onEdit] after each edit or batch of edits to carry the change to the
 * pane, and key events handed to [onKey].
 */
internal class TerminalInputConnection(
    view: View,
    private val mirror: LineMirror,
    private val onEdit: () -> Unit,
    private val onKey: (KeyEvent) -> Unit,
) : BaseInputConnection(view, true) {
    private var depth = 0
    // Some soft keyboards (notably Samsung Keyboard) dispatch Return while a composing word
    // is still active and commit/finish the composition right after; holding Return until the
    // composition ends prevents Enter from overtaking the word.
    private val heldReturn = ArrayDeque<KeyEvent>()

    private fun isComposing(): Boolean = getComposingSpanStart(mirror.editable) >= 0

    private fun flushHeldReturn() {
        if (heldReturn.isEmpty() || depth > 0 || isComposing()) return
        while (heldReturn.isNotEmpty()) {
            onKey(heldReturn.removeFirst())
        }
    }

    override fun getEditable(): Editable = mirror.editable

    override fun beginBatchEdit(): Boolean {
        depth++
        return true
    }

    override fun endBatchEdit(): Boolean {
        if (depth > 0) depth--
        if (depth == 0) {
            onEdit()
            flushHeldReturn()
        }
        return depth > 0
    }

    private fun edited(result: Boolean): Boolean {
        if (depth == 0) {
            onEdit()
            flushHeldReturn()
        }
        return result
    }

    override fun commitText(text: CharSequence, newCursorPosition: Int) = edited(super.commitText(text, newCursorPosition))

    override fun setComposingText(text: CharSequence, newCursorPosition: Int) =
        edited(super.setComposingText(text, newCursorPosition))

    override fun setComposingRegion(start: Int, end: Int) = edited(super.setComposingRegion(start, end))

    override fun finishComposingText() = edited(super.finishComposingText())

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) =
        edited(super.deleteSurroundingText(beforeLength, afterLength))

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) =
        edited(super.deleteSurroundingTextInCodePoints(beforeLength, afterLength))

    override fun setSelection(start: Int, end: Int) = edited(super.setSelection(start, end))

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val isReturn = event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
            if (isReturn && (heldReturn.isNotEmpty() || isComposing())) {
                heldReturn.addLast(event)
            } else {
                onKey(event)
            }
        }
        return true
    }
}
