package io.github.erikfrish.herdline.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class MessageHoldCardTest {
    @Test fun previewCountsHiddenLinesAndKeepsSupplementaryCharactersWhole() {
        val text = "a\uD834\uDD1E\r\nb\nc"
        assertEquals(HoldPreview("a", true, 3), holdCardPreview(text, 2))
        assertEquals(HoldPreview(text, false, 3), holdCardPreview(text, text.length))
    }

    @Test fun imageOnlyPromptCanRewindButHasNoTextActions() {
        assertEquals(listOf(HoldAction.Rewind), buildHoldActions(user = true, hasText = false, canPrefill = true, canRewind = true))
    }

    @Test fun assistantCanQuoteButNeverEditOrRewind() {
        assertEquals(
            listOf(HoldAction.Copy, HoldAction.Quote, HoldAction.Select),
            buildHoldActions(user = false, hasText = true, canPrefill = true, canRewind = true),
        )
    }

    @Test fun unavailableComposerStillAllowsCopyAndSelectionForBothRoles() {
        for (user in listOf(true, false)) {
            assertEquals(
                listOf(HoldAction.Copy, HoldAction.Select),
                buildHoldActions(user, hasText = true, canPrefill = false, canRewind = false),
            )
        }
    }

    @Test fun editablePromptDoesNotNeedRewindSupport() {
        assertEquals(
            listOf(HoldAction.Copy, HoldAction.Edit, HoldAction.Select),
            buildHoldActions(user = true, hasText = true, canPrefill = true, canRewind = false),
        )
    }
}
