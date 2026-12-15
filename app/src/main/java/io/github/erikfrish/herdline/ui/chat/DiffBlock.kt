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
                val color = when {
                    add -> colors.done
                    del -> colors.err
                    l.startsWith("@@") -> colors.accentText
                    else -> colors.text
                }
                Text(l.ifEmpty { " " }, Modifier.fillMaxWidth().background(if (add || del) color.copy(alpha = 0.12f) else Color.Transparent).padding(horizontal = 12.dp), color = color, style = style, softWrap = false)
            }
        }
    }
}
