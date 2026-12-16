package io.github.erikfrish.herdline.ui.session

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.withStyle
import io.github.erikfrish.herdline.core.Attachment
import io.github.erikfrish.herdline.core.AttachmentKind
import io.github.erikfrish.herdline.data.Backend
import io.github.erikfrish.herdline.data.DraftAttachment

/** Display only: neither the IME nor the recipient gets a label instead of the original text. */
internal data class PasteBlock(val id: Int, val start: Int, val end: Int, val lines: Int, val collapsed: Boolean = true)
internal data class EditSpan(val start: Int, val oldEnd: Int, val newEnd: Int) {
    val delta get() = newEnd - oldEnd
}

/** Prefer the actual selection: common prefixes alone put a repeated paste at the wrong end. */
internal fun editSpan(old: String, new: String, start: Int, end: Int): EditSpan? {
    if (old == new) return null
    val insertedEnd = end + new.length - old.length
    if (insertedEnd >= start && new.regionMatches(0, old, 0, start) && new.regionMatches(insertedEnd, old, end, old.length - end)) {
        return EditSpan(start, end, insertedEnd)
    }
    val room = minOf(old.length, new.length)
    var first = 0
    while (first < room && old[first] == new[first]) first++
    var suffix = 0
    while (suffix < room - first && old[old.length - 1 - suffix] == new[new.length - 1 - suffix]) suffix++
    if (first > 0 && new[first - 1].isHighSurrogate()) first--
    if (suffix > 0 && old[old.length - suffix].isLowSurrogate()) suffix--
    return EditSpan(first, old.length - suffix, new.length - suffix)
}

internal fun remapAt(at: Int, span: EditSpan): Int = when {
    at <= span.start -> at
    at >= span.oldEnd -> at + span.delta
    else -> span.start
}

internal fun List<DraftAttachment>.movedBy(span: EditSpan): List<DraftAttachment> =
    if (none { it.at != null }) this else map { a -> a.at?.let { a.copy(at = remapAt(it, span)) } ?: a }

/** Editing a folded block makes its content plain text; a separate large insertion folds independently. */
internal fun List<PasteBlock>.edited(span: EditSpan, text: String): List<PasteBlock> {
    val kept = mapNotNull { block ->
        when {
            span.oldEnd <= block.start -> block.copy(start = block.start + span.delta, end = block.end + span.delta)
            span.start >= block.end -> block
            else -> null
        }
    }
    val size = span.newEnd - span.start
    if (size <= 10) return kept
    var lines = 1
    for (i in span.start until span.newEnd) if (text[i] == '\n') lines++
    if (size <= 1000 && lines <= 10) return kept
    val block = PasteBlock((maxOfOrNull { it.id } ?: 0) + 1, span.start, span.newEnd, lines)
    return (kept + block).sortedBy { it.start }
}

internal fun inlineImages(backend: Backend?, agent: String?): Boolean =
    (backend == Backend.Herdr || backend == Backend.Tern) && agent.equals("omp", ignoreCase = true)

internal fun positioned(attachments: List<DraftAttachment>, inline: Boolean): List<Attachment> =
    attachments.mapNotNull { a ->
        a.staged?.let { if (inline && a.kind == AttachmentKind.IMAGE && a.at != null) it.copy(at = a.at) else it }
    }

internal fun imageNumbers(attachments: List<DraftAttachment>, inline: Boolean): Map<String, Int> =
    attachments.filter { it.kind == AttachmentKind.IMAGE }
        .let { if (inline) it.sortedBy { a -> a.at ?: 0 } else it }
        .withIndex().associate { (index, image) -> image.id to index + 1 }

internal data class PasteLabel(val start: Int, val end: Int, val label: String)

/** Sparse mapping: a 100 kB paste needs one entry, not 100,000 boxed offsets on every keystroke. */
internal class PasteTransformation(private val labels: List<PasteLabel>, private val style: SpanStyle) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val out = AnnotatedString.Builder()
        var cursor = 0
        for (mark in labels) {
            if (mark.start < cursor || mark.end > text.length) return VisualTransformation.None.filter(text)
            out.append(text, cursor, mark.start)
            out.withStyle(style) { append(mark.label) }
            cursor = mark.end
        }
        out.append(text, cursor, text.length)
        return TransformedText(out.toAnnotatedString(), object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int {
                var delta = 0
                for (mark in labels) {
                    if (offset < mark.start) break
                    if (offset < mark.end) return mark.start + delta
                    delta += mark.label.length - (mark.end - mark.start)
                }
                return offset + delta
            }
            override fun transformedToOriginal(offset: Int): Int {
                var delta = 0
                for (mark in labels) {
                    val start = mark.start + delta
                    if (offset < start) break
                    // A tap inside a folded label enters the block, so the editor opens it for inspection.
                    if (offset < start + mark.label.length) return if (offset == start || mark.start == mark.end) mark.start else mark.start + 1
                    delta += mark.label.length - (mark.end - mark.start)
                }
                return offset - delta
            }
        })
    }
}
