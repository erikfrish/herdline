package io.github.erikfrish.herdline.ui.chat

import androidx.compose.ui.graphics.Color
import io.github.erikfrish.herdline.data.CodeHighlight
import io.github.erikfrish.herdline.ui.theme.AppPalettes
import io.github.erikfrish.herdline.ui.theme.NodeColors
import io.github.erikfrish.herdline.ui.theme.contrast
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeHighlightTest {
    private fun colors(dark: Boolean, accent: Color) = chatPalette(AppPalettes.Herdline.tokens(dark).chat, accent)

    private fun inks(style: CodeStyle) = listOfNotNull(style.inline.color, style.heading, style.bullet) + style.roles.values.map { it.color }

    private fun assertReadable(c: ChatColors, style: CodeStyle) = inks(style).forEach { ink ->
        listOf(c.codeBg, c.codeChip).forEach { assertTrue("$ink on $it", contrast(ink, it) >= 4.5f) }
    }

    @Test
    fun accentInlineCodeFollowsTheAccentAndStaysReadable() {
        for (dark in listOf(true, false)) {
            val styles = NodeColors.all.map { accent ->
                val c = colors(dark, accent)
                codeStyle(c, dark, CodeHighlight.Accent).also { assertReadable(c, it); assertNull(it.heading); assertNull(it.bullet) }
            }
            assertTrue(styles.map { it.inline.color }.toSet().size > 1)
            assertTrue(styles.map { it.roles.getValue(CodeRole.Keyword).color }.toSet().size > 1)
        }
    }

    @Test
    fun toolInkRespectsCodeHighlightMode() {
        val c = colors(true, NodeColors.all.first())
        assertEquals(c.accentText, toolInkFor("bash", c, true, CodeHighlight.Accent))
        assertEquals(c.accentText, toolInkFor("read", c, true, CodeHighlight.Accent))
        assertEquals(c.text, toolInkFor("bash", c, true, CodeHighlight.Classic))
        assertNotEquals(toolInkFor("bash", c, true, CodeHighlight.Prism), toolInkFor("read", c, true, CodeHighlight.Prism))
    }

    @Test
    fun classicKeepsItsFixedInlineInk() {
        val a = NodeColors.all.first(); val b = NodeColors.all.last()
        assertEquals(codeStyle(colors(true, a), true, CodeHighlight.Classic).inline, codeStyle(colors(true, b), true, CodeHighlight.Classic).inline)
        assertReadable(colors(false, a), codeStyle(colors(false, a), false, CodeHighlight.Classic))
    }

    @Test
    fun prismHasDistinctReadableHeadingBulletAndInlineInks() {
        for (dark in listOf(true, false)) {
            val c = colors(dark, NodeColors.all.first())
            val s = codeStyle(c, dark, CodeHighlight.Prism)
            assertReadable(c, s)
            assertEquals(3, setOfNotNull(s.heading, s.bullet, s.inline.color).size)
            assertNotEquals(codeStyle(c, dark, CodeHighlight.Classic).roles, s.roles)
        }
    }
}
