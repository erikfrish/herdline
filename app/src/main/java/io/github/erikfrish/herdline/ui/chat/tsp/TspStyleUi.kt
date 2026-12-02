package io.github.erikfrish.herdline.ui.chat.tsp

import io.github.erikfrish.herdline.core.tsp.TspSpan
import io.github.erikfrish.herdline.core.tsp.TspTone
import io.github.erikfrish.herdline.core.tsp.spanStyle
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import io.github.erikfrish.herdline.ui.chat.ChatColors
import io.github.erikfrish.herdline.ui.chat.chatColors

/** The colours TSP's style tokens and tones resolve to: Chat's own palette, over the Material scheme. */
@Immutable
class TspColors(val chat: ChatColors, val surface: Color, val outline: Color, val hover: Color) {
    val text: Color get() = chat.text
    val muted: Color get() = chat.muted
    val dim: Color get() = chat.dim
    val accent: Color get() = chat.accentText

    fun tone(tone: TspTone?): Color? = when (tone) {
        null -> null
        TspTone.Muted -> chat.muted
        TspTone.Dim -> chat.dim
        TspTone.Accent -> chat.accentText
        TspTone.Success -> chat.done
        TspTone.Warning -> chat.blocked
        TspTone.Error -> chat.err
        TspTone.Info -> chat.working
    }
}

@Composable
fun rememberTspColors(accent: Color): TspColors {
    val chat = chatColors(accent)
    val scheme = MaterialTheme.colorScheme
    return remember(chat, scheme) {
        TspColors(chat, scheme.surfaceContainerHigh, scheme.onSurface.copy(alpha = 0.16f), scheme.onSurface.copy(alpha = 0.08f))
    }
}

private val Mono = FontFamily.Monospace

/** TSP spans as styled text; [mono] sets the whole run in the monospace face. */
fun tspAnnotated(spans: List<TspSpan>, colors: TspColors, mono: Boolean = false): AnnotatedString = buildAnnotatedString {
    for (s in spans) {
        val st = spanStyle(s.style)
        if (st.hidden) continue
        val decoration = when {
            st.underline && st.strike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
            st.underline -> TextDecoration.Underline
            st.strike -> TextDecoration.LineThrough
            else -> null
        }
        withStyle(
            SpanStyle(
                color = colors.tone(st.tone) ?: Color.Unspecified,
                fontWeight = if (st.bold) FontWeight.SemiBold else null,
                fontStyle = if (st.italic) FontStyle.Italic else null,
                textDecoration = decoration,
                fontFamily = if (mono || st.mono) Mono else null,
                background = when {
                    st.code -> colors.chat.codeChip
                    st.mark -> colors.accent.copy(alpha = 0.28f)
                    else -> Color.Unspecified
                },
            ),
        ) { append(s.text) }
    }
}

/** A TSP text value as one run of styled text; plain words follow [color]. */
@Composable
fun TspText(
    spans: List<TspSpan>,
    colors: TspColors,
    modifier: Modifier = Modifier,
    style: TextStyle = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    color: Color = colors.text,
    mono: Boolean = false,
    maxLines: Int = Int.MAX_VALUE,
) {
    val text = remember(spans, colors, mono) { tspAnnotated(spans, colors, mono) }
    Text(text, modifier, color = color, style = style, maxLines = maxLines, overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis)
}

@Composable
fun TspText(text: String, colors: TspColors, modifier: Modifier = Modifier, style: TextStyle = TextStyle(fontSize = 14.sp, lineHeight = 20.sp), color: Color = colors.text, mono: Boolean = false, maxLines: Int = 1) =
    Text(text, modifier, color = color, style = style.copy(fontFamily = if (mono) Mono else style.fontFamily), maxLines = maxLines, overflow = TextOverflow.Ellipsis)

internal fun monoStyle(size: TextUnit, line: TextUnit = TextUnit.Unspecified) = TextStyle(fontFamily = Mono, fontSize = size, lineHeight = line)

internal val FullWidth = Modifier.fillMaxWidth()

private val GLYPHS = mapOf(
    "copy" to "⧉", "edit" to "✎", "refresh" to "↻", "rewind" to "↺", "branch" to "⑂", "chev" to "⌄", "chev-down" to "⌄", "chev-right" to "›",
    "chev-up" to "⌃", "lightbulb" to "✦", "model" to "◇", "cpu" to "◇", "swap" to "⇄", "rocket" to "➚", "advisor" to "◎", "agents" to "⚇",
    "wave" to "∿", "plan" to "☰", "loop" to "↻", "fast" to "»", "extension" to "⬡", "todo" to "☑", "sparkles" to "✦", "list" to "☰",
    "search" to "⌕", "close" to "✕", "x" to "✕", "check" to "✓", "check-circle" to "✓", "warning" to "⚠", "alert" to "⚠", "error" to "✕",
    "info" to "ⓘ", "folder" to "▸", "file" to "▤", "gear" to "⚙", "settings" to "⚙", "key" to "⚿", "lock" to "⚿", "user" to "◉",
    "users" to "⚇", "clock" to "◷", "time" to "◷", "history" to "↺", "play" to "▶", "stop" to "■", "plus" to "+", "minus" to "−",
    "dot" to "•", "star" to "★", "link" to "↗", "external" to "↗", "terminal" to "❯", "message" to "✉", "git-branch" to "⑂", "git" to "⑂",
    "host" to "▣", "mcp" to "⬡", "brain" to "✦", "action" to "⚡", "image" to "▧", "memory" to "◈", "queue" to "≡", "send" to "↵",
)

/** A glyph for one of omp's icon names; a dot for the ones without. */
fun tspGlyph(name: String?): String = GLYPHS[name] ?: if (name != null && name.startsWith("provider:")) "◆" else "•"
