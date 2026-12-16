package io.github.erikfrish.herdline.ui.session

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdaptiveHeaderTest {

    private val wsBlue = Color(0xFF3E63DD)

    @Test
    fun stripHiddenShowsTabOverWorkspaceAndHost() {
        val h = adaptiveHeader(
            tabStripVisible = false,
            tabName = "omp-chat",
            workspaceName = "/home/erikfrish/herdline",
            hostName = "compik",
            workspaceColor = wsBlue,
        )
        assertEquals("omp-chat", h.title)
        assertEquals("herdline · compik", h.subtitle)
        assertNull(h.dotColor)
    }

    @Test
    fun stripVisibleShowsWorkspaceAndDotOverHost() {
        val h = adaptiveHeader(
            tabStripVisible = true,
            tabName = "omp-chat",
            workspaceName = "herdline",
            hostName = "compik",
            workspaceColor = wsBlue,
        )
        assertEquals("herdline", h.title)
        assertEquals("compik", h.subtitle)
        assertEquals(wsBlue, h.dotColor)
    }

    @Test
    fun stripVisibleWithoutWorkspaceFallsBackToTabName() {
        val h = adaptiveHeader(
            tabStripVisible = true,
            tabName = "shell",
            workspaceName = "   ",
            hostName = "compik",
            workspaceColor = wsBlue,
        )
        assertEquals("shell", h.title)
        assertEquals("compik", h.subtitle)
        assertNull(h.dotColor)
    }

    @Test
    fun stripHiddenDoesNotDuplicateEqualTabAndWorkspaceNames() {
        val h = adaptiveHeader(
            tabStripVisible = false,
            tabName = "Herdline",
            workspaceName = "herdline",
            hostName = "compik",
            workspaceColor = wsBlue,
        )
        assertEquals("Herdline", h.title)
        assertEquals("compik", h.subtitle)
        assertNull(h.dotColor)
    }

    @Test
    fun stripHiddenDoesNotDuplicateEqualWorkspaceAndHostNames() {
        val h = adaptiveHeader(
            tabStripVisible = false,
            tabName = "tab-1",
            workspaceName = "compik",
            hostName = "compik",
            workspaceColor = null,
        )
        assertEquals("tab-1", h.title)
        assertEquals("compik", h.subtitle)
    }

    @Test
    fun blankTabNameFallsBackToHost() {
        val h = adaptiveHeader(
            tabStripVisible = false,
            tabName = "  ",
            workspaceName = null,
            hostName = "compik",
            workspaceColor = null,
        )
        assertEquals("compik", h.title)
        assertEquals("", h.subtitle)
    }

    @Test
    fun stripHiddenTabNamedLikeHostKeepsDistinctWorkspaceOnly() {
        val h = adaptiveHeader(false, "compik", "herdline", "Compik")
        assertEquals("compik", h.title)
        assertEquals("herdline", h.subtitle)
        assertEquals("", adaptiveHeader(false, "compik", "compik", "compik").subtitle)
    }

    @Test
    fun stripVisibleWorkspaceNamedLikeHostHasNoSubtitle() {
        val h = adaptiveHeader(true, "tab", "compik", "Compik", wsBlue)
        assertEquals("compik", h.title)
        assertEquals("", h.subtitle)
        assertEquals(wsBlue, h.dotColor)
    }

    @Test
    fun stripVisibleTabNamedLikeHostHasNoSubtitle() {
        val h = adaptiveHeader(true, "compik", null, "compik")
        assertEquals("compik", h.title)
        assertEquals("", h.subtitle)
    }
}
