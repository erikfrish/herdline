package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import io.github.erikfrish.herdline.R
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

/** The diff's monospace face, shared by the block and its full-screen viewer. */
internal val DIFF_STYLE = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, lineHeight = 18.sp)

/** A diff line's text colour and its row wash ([Color.Transparent] for none): added green, removed red, hunk headers in the accent. */
internal fun diffLineColors(line: String, colors: ChatColors): Pair<Color, Color> {
    val add = line.startsWith("+") && !line.startsWith("+++")
    val del = line.startsWith("-") && !line.startsWith("---")
    val tint = if (add) colors.done else if (del) colors.err else null
    val ink = when {
        tint != null -> diffTextColor(tint, colors.codeBg)
        line.startsWith("@@") -> colors.accentText
        else -> colors.text
    }
    return ink to (tint?.copy(alpha = DIFF_TINT) ?: Color.Transparent)
}

/**
 * A unified diff: added lines green, removed red, both tinted across the block's whole width (or the
 * longest line's, which scrolls sideways), hunk headers in the accent. Past [CODE_COLLAPSE_OVER] lines
 * a header offers it full screen ([DiffViewer]).
 */
@Composable
internal fun DiffBlock(text: String, colors: ChatColors, modifier: Modifier = Modifier, openable: Boolean = true) {
    val lines = text.trimEnd('\n').lines()
    var open by rememberSaveable(text) { mutableStateOf(false) }
    if (open) DiffViewer(text, colors) { open = false }
    // Inside a tool row's FullOutput the block is not [openable]: that one owns the menu and the full view.
    val menu: @Composable (@Composable () -> Unit) -> Unit = { body ->
        if (openable) BlockMenu(text.trimEnd('\n'), if (lines.size > CODE_COLLAPSE_OVER) ({ open = true }) else null, modifier.fillMaxWidth(), body)
        else Box(modifier.fillMaxWidth()) { body() }
    }
    menu {
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.codeBg)) {
        Column {
            if (openable && lines.size > CODE_COLLAPSE_OVER) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("diff", style = ChatType.codeBar.copy(color = colors.muted), maxLines = 1, modifier = Modifier.weight(1f))
                Box(
                    Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clickable(role = Role.Button) { open = true }.padding(horizontal = 10.dp).testTag("chat:diff:open"),
                    contentAlignment = Alignment.Center,
                ) { Text(stringResource(R.string.chat_viewer_open), style = ChatType.action.copy(color = colors.accentText)) }
            }
            Column(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp).width(IntrinsicSize.Max).widthIn(min = this@BoxWithConstraints.maxWidth)) {
                for (l in lines) {
                    val (color, wash) = diffLineColors(l, colors)
                    Text(l.ifEmpty { " " }, Modifier.fillMaxWidth().background(wash).padding(horizontal = 12.dp), color = color, style = DIFF_STYLE, softWrap = false)
                }
            }
        }
    }
    }
}
