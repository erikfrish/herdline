package io.github.erikfrish.herdline.ui.session

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PromptHistoryTest {
    @Test fun downPastNewestRestoresDraftSelectionAndComposition() {
        val draft = TextFieldValue("unfinished", TextRange(7, 3), TextRange(2, 8))
        val start = PromptHistory(draft, listOf("new", "old"))
        assertNull(start.move(older = false))
        val newest = start.move(older = true)!!
        assertEquals(TextFieldValue("new", TextRange(3)), newest.value)
        val oldest = newest.move(older = true)!!
        assertEquals("old", oldest.value.text)
        assertNull(oldest.move(older = true))
        val back = oldest.move(older = false)!!
        assertEquals(newest.value, back.value)
        val restored = back.move(older = false)!!
        assertEquals(draft, restored.value)
        assertNull(restored.move(older = false))
    }
}
