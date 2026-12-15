package io.github.erikfrish.herdline.ui.chat

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SvgThemeTest {
    @Test fun aspectFromViewBox() {
        assertEquals(210f / 800f, svgAspect("""<svg viewBox="0 0 800 210"><rect/></svg>""")!!, 1e-6f)
    }

    @Test fun pageCarriesCssVars() {
        val page = svgPage("<svg/>", ":root{--c1:#112233;}")
        assertTrue(page.contains(":root{--c1:#112233;}"))
        assertTrue(page.contains("<svg/>"))
    }

    @Test fun themeVarsUseHex() {
        val c = Color(0xFF123456)
        val colors = ChatColors(c, c, c, c, c, c, c, Color(0xFFABCDEF), c, c, c, c, c, c, Color(0xFF010203), c, c, c, c)
        val css = svgThemeVars(colors)
        assertTrue(css.contains("--fg:#ABCDEF;"))
        assertTrue(css.contains("--success:#010203;"))
        assertTrue(css.contains("color-scheme:dark"))
    }
}
