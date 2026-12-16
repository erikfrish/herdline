package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import io.github.erikfrish.herdline.ui.theme.ensureContrast
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Whether [text] is a unified diff: a `@@ -a,b +c,d @@` hunk header, or a `---` line followed by `+++`.
 * Plain output that merely has lines starting with + or - is not.
 */
internal fun isUnifiedDiff(text: String): Boolean {
    var previousMinus = false
    for (line in text.lineSequence()) {
        if (line.startsWith("@@ -") && line.indexOf("@@", 3) > 0) return true
        if (previousMinus && line.startsWith("+++ ")) return true
        previousMinus = line.startsWith("--- ")
    }
    return false
}

/** How strongly an added or removed line's colour tints its row. */
internal const val DIFF_TINT = 0.12f

/** [base] as text on [ground] under its own [DIFF_TINT] wash, moved toward black or white until it reads at 4.5:1. */
internal fun diffTextColor(base: Color, ground: Color): Color {
    val row = base.copy(alpha = DIFF_TINT).compositeOver(ground)
    return ensureContrast(base, listOf(row), 4.5f, if (ground.luminance() > 0.5f) Color.Black else Color.White)
}

/**
 * A unified diff: added lines green, removed red, both tinted across the block's whole width (or the
 * longest line's, which scrolls sideways), hunk headers in the accent.
 */
@Composable
internal fun DiffBlock(text: String, colors: ChatColors, modifier: Modifier = Modifier) {
    val lines = text.trimEnd('\n').lines()
    val style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, lineHeight = 18.sp)
    BoxWithConstraints(modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.codeBg)) {
        Column(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp).width(IntrinsicSize.Max).widthIn(min = maxWidth)) {
            for (l in lines) {
                val add = l.startsWith("+") && !l.startsWith("+++")
                val del = l.startsWith("-") && !l.startsWith("---")
                val tint = if (add) colors.done else if (del) colors.err else null
                val color = when {
                    tint != null -> diffTextColor(tint, colors.codeBg)
                    l.startsWith("@@") -> colors.accentText
                    else -> colors.text
                }
                Text(l.ifEmpty { " " }, Modifier.fillMaxWidth().background(tint?.copy(alpha = DIFF_TINT) ?: Color.Transparent).padding(horizontal = 12.dp), color = color, style = style, softWrap = false)
            }
        }
    }
}
