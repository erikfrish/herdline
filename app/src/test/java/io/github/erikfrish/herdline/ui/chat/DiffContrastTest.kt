package io.github.erikfrish.herdline.ui.chat

import androidx.compose.ui.graphics.compositeOver
import io.github.erikfrish.herdline.ui.theme.AppPalettes
import io.github.erikfrish.herdline.ui.theme.NodeColors
import io.github.erikfrish.herdline.ui.theme.contrast
import org.junit.Assert.assertTrue
import org.junit.Test

/** Diff `+`/`-` text keeps 4.5:1 on the tinted row it sits on, in every palette and mode. */
class DiffContrastTest {
    @Test
    fun diffTextMeetsAaOnItsTintedRow() {
        for (palette in AppPalettes.all) for (dark in listOf(false, true)) {
            val c = chatPalette(palette.tokens(dark).chat, NodeColors.all.first())
            for ((name, base) in listOf("add" to c.done, "del" to c.err)) {
                val row = base.copy(alpha = DIFF_TINT).compositeOver(c.codeBg)
                val ratio = contrast(diffTextColor(base, c.codeBg), row)
                assertTrue("${palette.id} dark=$dark $name is $ratio", ratio >= 4.5f)
            }
        }
    }
}
