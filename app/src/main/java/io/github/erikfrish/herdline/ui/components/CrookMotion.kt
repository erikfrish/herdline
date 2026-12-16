package io.github.erikfrish.herdline.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.progressSemantics
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.min

@Composable
private fun cycle(millis: Int) = if (motionAllowed()) {
    rememberInfiniteTransition(label = "crook").animateFloat(
        0f, 1f, infiniteRepeatable(tween(millis, easing = LinearEasing)), label = "phase",
    )
} else null

private fun ease(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

// The left tangent stays continuous as the arc unfurls into the shaft.
private fun DrawScope.crook(color: Color, form: Float, reveal: Float = 1f) {
    val unit = size.minDimension / 28f
    val r = (11f - 4f * form) * unit
    val cy = center.y - 5f * unit * form
    val x = center.x - r
    val length = 17f * unit * form
    val width = 2.6f * unit
    val shaft = min(1f, reveal * 2.5f)
    if (length > 0f) drawLine(color, Offset(x, cy + length), Offset(x, cy + length * (1f - shaft)), width, StrokeCap.Round)
    if (reveal > .4f) drawArc(
        color, 180f, (295f - 60f * form) * ((reveal - .4f) / .6f), false,
        Offset(x, cy - r), Size(2 * r, 2 * r), style = Stroke(width, cap = StrokeCap.Round),
    )
}

@Composable
internal fun CrookSpinner(modifier: Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    val phase = cycle(1800)
    Canvas(modifier.progressSemantics()) {
        val t = phase?.value ?: .75f
        val form = ease((t - .38f) / .25f) * ease((1f - t) / .2f)
        rotate(360f * ease(t / .52f)) { crook(color, form) }
    }
}

/** Draw once on entry. The connection glyph inside the hook keeps turning until the real link changes. */
@Composable
internal fun ConnectingCrook(modifier: Modifier, color: Color) {
    val progress = remember { androidx.compose.animation.core.Animatable(0f) }
    val allowed = motionAllowed()
    androidx.compose.runtime.LaunchedEffect(allowed) {
        if (allowed) progress.animateTo(1f, tween(620)) else progress.snapTo(1f)
    }
    Canvas(modifier) { crook(color, 1f, progress.value) }
}

/** A travelling weave means unknown duration. Only measured bytes advance the filled edge. */
@Composable
internal fun BraidProgress(modifier: Modifier, color: Color = MaterialTheme.colorScheme.primary, fraction: Float? = null) {
    val amount = fraction?.coerceIn(0f, 1f)
    val phase = if (amount == null) cycle(1200) else null
    val path = remember { Path() }
    val semantics = if (amount == null) Modifier.progressSemantics() else Modifier.progressSemantics(amount)
    Canvas(modifier.height(8.dp).then(semantics)) {
        val stroke = 1.6.dp.toPx()
        val half = 16.dp.toPx()
        val shift = (phase?.value ?: 0f) * 2 * half
        val end = size.width * (amount ?: 1f)
        val rtl = layoutDirection == LayoutDirection.Rtl
        if (amount != null) drawLine(color.copy(alpha = .22f), Offset(0f, center.y), Offset(size.width, center.y), stroke)
        clipRect(left = if (rtl) size.width - end else 0f, right = if (rtl) size.width else end) {
            for (strand in 0..1) {
                var x = if (rtl) -shift else shift - 2 * half
                var amplitude = (size.height - stroke) * if (strand == 0) 1f else -1f
                path.rewind()
                path.moveTo(x, center.y)
                while (x < size.width) {
                    path.quadraticTo(x + half / 2, center.y + amplitude, x + half, center.y)
                    x += half
                    amplitude = -amplitude
                }
                drawPath(path, color, alpha = if (strand == 0) .45f else 1f, style = Stroke(stroke))
            }
        }
    }
}
