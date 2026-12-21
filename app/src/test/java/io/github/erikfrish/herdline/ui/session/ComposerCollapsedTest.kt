package io.github.erikfrish.herdline.ui.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerCollapsedTest {
    @Test
    fun openingKeyboardDoesNotStealFocusBeforeTheFirstInset() {
        assertFalse(shouldClearFocusOnImeClose(previousTarget = 0, target = 0, peak = 0, bottom = 0))
        assertFalse(shouldClearFocusOnImeClose(previousTarget = 800, target = 800, peak = 0, bottom = 0))
        assertFalse(shouldClearFocusOnImeClose(previousTarget = 800, target = 800, peak = 200, bottom = 400))
    }

    @Test
    fun dismissalStartsWithTargetOrFirstClearDescentEvenIfTargetIsStale() {
        assertTrue(shouldClearFocusOnImeClose(previousTarget = 800, target = 0, peak = 800, bottom = 800))
        assertTrue(shouldClearFocusOnImeClose(previousTarget = 800, target = 800, peak = 800, bottom = 796))
        assertTrue(shouldClearFocusOnImeClose(previousTarget = 0, target = 0, peak = 800, bottom = 796))
        assertTrue(shouldClearFocusOnImeClose(previousTarget = 0, target = 0, peak = 800, bottom = 0))
    }

    @Test
    fun roundingAndSwitchingToAShorterKeyboardKeepFocus() {
        assertFalse(shouldClearFocusOnImeClose(previousTarget = 800, target = 800, peak = 800, bottom = 799))
        assertFalse(shouldClearFocusOnImeClose(previousTarget = 800, target = 640, peak = 800, bottom = 760))
        assertFalse(shouldClearFocusOnImeClose(previousTarget = 640, target = 640, peak = 800, bottom = 640))
    }

    @Test
    fun dismissingKeyboardInCompactChatKeepsOpenControlsAndUnsentDraftsVisible() {
        assertFalse(composerCollapsed(twoRow = false, hasTspBar = true, menu = true))
        assertFalse(composerCollapsed(twoRow = false, hasTspBar = true, text = "draft"))
        assertTrue(composerCollapsed(twoRow = false, hasTspBar = true, menu = false, text = ""))
    }

    @Test
    fun idleChatCollapsesWheneverThereIsASecondRow() {
        assertTrue(composerCollapsed(twoRow = true, hasTspBar = true))
        assertTrue(composerCollapsed(twoRow = true, hasTspBar = false))
        assertTrue(composerCollapsed(twoRow = false, hasTspBar = true))
        assertFalse(composerCollapsed(twoRow = false, hasTspBar = false))
    }

    @Test
    fun terminalKeepsThePaneDestinationVisible() {
        assertFalse(composerCollapsed(twoRow = true, hasTspBar = true, namesPane = true))
    }

    @Test
    fun editingExpandsEvenBeforeThereIsSendableText() {
        assertFalse(composerCollapsed(twoRow = true, hasTspBar = true, focused = true))
        assertFalse(composerCollapsed(twoRow = true, hasTspBar = true, text = "draft"))
        assertFalse(composerCollapsed(twoRow = true, hasTspBar = true, text = " "))
        assertFalse(composerCollapsed(twoRow = true, hasTspBar = true, hasAttachments = true))
    }

    @Test
    fun losingFocusWithEmptyFieldCollapsesAgain() {
        assertTrue(composerCollapsed(twoRow = true, hasTspBar = true, focused = false, text = ""))
    }

    @Test
    fun deliveryStateAndOpenControlsKeepTheBandExpanded() {
        assertFalse(composerCollapsed(twoRow = true, hasTspBar = true, hasNotice = true))
        assertFalse(composerCollapsed(twoRow = true, hasTspBar = true, locked = true))
        assertFalse(composerCollapsed(twoRow = true, hasTspBar = true, destinationMismatch = true))
        assertFalse(composerCollapsed(twoRow = true, hasTspBar = true, inFlight = true))
        assertFalse(composerCollapsed(twoRow = true, hasTspBar = true, menu = true))
        assertFalse(composerCollapsed(twoRow = true, hasTspBar = true, cardOpen = true))
    }
}
