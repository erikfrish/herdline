package io.github.erikfrish.herdline.ui.session

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import io.github.erikfrish.herdline.core.AttachmentKind
import io.github.erikfrish.herdline.data.DraftAttachment
import org.junit.Assert.*
import org.junit.Test

class PasteMarksTest {
    @Test fun onlyLongInsertionsFoldAndEditingInsideOpensTheBlock() {
        fun pasted(text: String) = emptyList<PasteBlock>().edited(EditSpan(0, 0, text.length), text)
        assertTrue(pasted("x".repeat(1000)).isEmpty())
        assertEquals(1001, pasted("x".repeat(1001)).single().end)
        assertTrue(pasted("row\n".repeat(9)).isEmpty())
        val text = "row\n".repeat(10)
        val blocks = pasted(text)
        assertEquals(11, blocks.single().lines)
        val moved = blocks.edited(EditSpan(0, 0, 2), "𐐀$text")
        assertEquals(2, moved.single().start)
        assertTrue(moved.edited(EditSpan(4, 5, 4), "𐐀$text".removeRange(4, 5)).isEmpty())
    }

    @Test fun labelsOnlyTransformTheDisplayAndMapBothEdgesAndTheFollowingCursor() {
        val original = AnnotatedString("до " + "код\n".repeat(250) + "после")
        val result = PasteTransformation(listOf(PasteLabel(3, 3, "[Image #1]"), PasteLabel(3, 1003, "[Paste #1]")), SpanStyle()).filter(original)
        assertEquals("до [Image #1][Paste #1]после", result.text.text)
        val map = result.offsetMapping
        assertEquals(3, map.transformedToOriginal(8))
        assertEquals(13, map.originalToTransformed(3))
        assertEquals(1003, map.transformedToOriginal(23))
        assertEquals(23, map.originalToTransformed(1003))
        assertEquals(original.length, map.transformedToOriginal(result.text.length))
        assertTrue((1..original.length).all { map.originalToTransformed(it - 1) <= map.originalToTransformed(it) })
    }

    @Test fun imagesFollowTheirOwnTextAcrossDuplicateWordsAndRestoration() {
        fun image(id: String, at: Int) = DraftAttachment(id, "content://image/$id", AttachmentKind.IMAGE, "$id.png", 23L, at = at)
        val files = listOf(image("right", 3), image("left", 1), image("also", 1))
        val moved = files.movedBy(editSpan("abc", "abcabc", 0, 0)!!)
        assertEquals(listOf(6, 4, 4), moved.map { DraftAttachment.fromJson(it.toJson())?.at })
        assertEquals(mapOf("left" to 1, "also" to 2, "right" to 3), imageNumbers(moved, true))
        assertEquals(1, imageNumbers(moved.drop(1), true)["left"])
        assertEquals(2, remapAt(4, EditSpan(2, 6, 5)))
    }
}
