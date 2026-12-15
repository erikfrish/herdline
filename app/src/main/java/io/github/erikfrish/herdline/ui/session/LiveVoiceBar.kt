package io.github.erikfrish.herdline.ui.session

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.live.LiveStatus
import io.github.erikfrish.herdline.core.live.LiveUi
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.components.pressScale
import io.github.erikfrish.herdline.ui.theme.onColor

/**
 * The inline voice bar that takes the composer band's place while a phone Live session runs: level bars,
 * the phase and last transcript line, and Mute · Speaker · End. Same footprint shape as the band.
 */
@Composable
internal fun LiveVoiceBar(
    ui: LiveUi,
    level: Float,
    accent: Color,
    onMute: () -> Unit,
    onSpeaker: () -> Unit,
    onEnd: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val failed = ui.status == LiveStatus.Error
    val muted = ui.muted || ui.phase == "muted"
    val status = when {
        failed -> ui.error?.takeIf { it.isNotBlank() } ?: stringResource(R.string.live_failed)
        ui.status == LiveStatus.Connecting -> stringResource(R.string.live_connecting)
        ui.phase == "muted" -> stringResource(R.string.live_muted)
        ui.phase == "working" -> stringResource(R.string.live_working)
        ui.muted -> stringResource(R.string.live_muted)
        else -> stringResource(R.string.live_listening)
    }
    val line = ui.transcript?.takeIf { it.text.isNotBlank() && !failed }
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(scheme.onSurface.copy(alpha = 0.06f))
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("live:bar"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LevelBars(level = if (muted || failed) 0f else level, active = ui.status == LiveStatus.Active && !muted, color = if (failed) scheme.error else accent)
            Column(Modifier.weight(1f)) {
                Text(
                    status,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (failed) scheme.error else scheme.onSurface,
                    maxLines = if (failed) 3 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (line != null) {
                    val mine = line.role == "user"
                    Text(
                        stringResource(if (mine) R.string.live_you else R.string.live_omp, line.text),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (mine) scheme.onSurfaceVariant else scheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            if (failed) {
                Text(
                    stringResource(R.string.live_retry),
                    style = MaterialTheme.typography.labelLarge,
                    color = accent,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClick = onRetry)
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .testTag("live:retry"),
                )
            } else {
                RoundButton(
                    if (muted) MicOffGlyph else MicGlyph,
                    stringResource(if (ui.muted) R.string.live_unmute else R.string.live_mute),
                    fill = if (muted) accent else scheme.onSurface.copy(alpha = 0.12f),
                    ink = if (muted) onColor(accent) else scheme.onSurface,
                    tag = "live:mute",
                    onClick = onMute,
                )
                Box(Modifier.width(8.dp))
                RoundButton(
                    if (ui.speaker) SpeakerGlyph else EarpieceGlyph,
                    stringResource(if (ui.speaker) R.string.live_use_earpiece else R.string.live_use_speaker),
                    fill = scheme.onSurface.copy(alpha = 0.12f),
                    ink = scheme.onSurface,
                    tag = "live:speaker",
                    onClick = onSpeaker,
                )
                Box(Modifier.width(8.dp))
            }
            RoundButton(
                Icons.Default.Close,
                stringResource(R.string.live_end),
                fill = scheme.error,
                ink = scheme.onError,
                tag = "live:stop",
                onClick = onEnd,
            )
        }
    }
}

@Composable
private fun RoundButton(icon: ImageVector, description: String, fill: Color, ink: Color, tag: String, onClick: () -> Unit) {
    val press = remember { MutableInteractionSource() }
    Box(
        Modifier
            .size(48.dp)
            .pressScale(press, io.github.erikfrish.herdline.ui.components.Press.Button)
            .clickable(interactionSource = press, indication = null, role = Role.Button, onClickLabel = description, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(40.dp).background(fill, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, description, tint = ink, modifier = Modifier.size(20.dp))
        }
    }
}

/** Five equalizer bars driven by [level]; a still row of dots when motion is off or nothing is live. */
@Composable
private fun LevelBars(level: Float, active: Boolean, color: Color) {
    val moves = motionAllowed() && active
    val wave = if (moves) {
        rememberInfiniteTransition(label = "liveBars").animateFloat(0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "wave").value
    } else {
        0f
    }
    Canvas(Modifier.size(width = 44.dp, height = 32.dp)) {
        val bar = 5.dp.toPx()
        val gap = (size.width - bar * BARS) / (BARS - 1)
        for (i in 0 until BARS) {
            val sway = if (moves) 0.5f + 0.5f * kotlin.math.sin((wave + i / BARS.toFloat()) * 2f * Math.PI.toFloat()) else 0f
            val h = barHeight(level, sway, size.height, bar)
            drawRoundRect(
                color,
                Offset(i * (bar + gap), (size.height - h) / 2f),
                Size(bar, h),
                CornerRadius(bar / 2f),
            )
        }
    }
}

private const val BARS = 5

/** A bar is at least a dot and grows with [level]; [sway] (0..1) varies the bars of one frame. */
internal fun barHeight(level: Float, sway: Float, max: Float, dot: Float): Float =
    (dot + (max - dot) * (level.coerceIn(0f, 1f) * (0.4f + 0.6f * sway.coerceIn(0f, 1f)))).coerceIn(dot, max)

private fun glyph(name: String, path: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(addPathNodes(path), fill = SolidColor(Color.Black)).build()

/** Material Symbols mic (Apache-2.0, as in material-icons-extended). */
internal val MicGlyph: ImageVector by lazy {
    glyph("Mic", "M12,14c1.66,0 3,-1.34 3,-3V5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v6c0,1.66 1.34,3 3,3zM17.3,11c0,3 -2.54,5.1 -5.3,5.1S6.7,14 6.7,11H5c0,3.41 2.72,6.23 6,6.72V21h2v-3.28c3.28,-0.48 6,-3.3 6,-6.72h-1.7z")
}
private val MicOffGlyph: ImageVector by lazy {
    glyph("MicOff", "M19,11h-1.7c0,0.74 -0.16,1.43 -0.43,2.05l1.23,1.23c0.56,-0.98 0.9,-2.09 0.9,-3.28zM14.98,11.17c0,-0.06 0.02,-0.11 0.02,-0.17V5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v0.18l5.98,5.99zM4.27,3L3,4.27l6.01,6.01V11c0,1.66 1.33,3 2.99,3c0.22,0 0.44,-0.03 0.65,-0.08l1.66,1.66c-0.71,0.33 -1.5,0.52 -2.31,0.52c-2.76,0 -5.3,-2.1 -5.3,-5.1H5c0,3.41 2.72,6.23 6,6.72V21h2v-3.28c0.91,-0.13 1.77,-0.45 2.54,-0.9L19.73,21L21,19.73L4.27,3z")
}
private val SpeakerGlyph: ImageVector by lazy {
    glyph("VolumeUp", "M3,9v6h4l5,5V4L7,9H3zM16.5,12c0,-1.77 -1.02,-3.29 -2.5,-4.03v8.05c1.48,-0.73 2.5,-2.25 2.5,-4.02zM14,3.23v2.06c2.89,0.86 5,3.54 5,6.71s-2.11,5.85 -5,6.71v2.06c4.01,-0.91 7,-4.49 7,-8.77s-2.99,-7.86 -7,-8.77z")
}
private val EarpieceGlyph: ImageVector by lazy {
    glyph("Phone", "M6.62,10.79c1.44,2.83 3.76,5.14 6.59,6.59l2.2,-2.2c0.27,-0.27 0.67,-0.36 1.02,-0.24 1.12,0.37 2.33,0.57 3.57,0.57 0.55,0 1,0.45 1,1V20c0,0.55 -0.45,1 -1,1 -9.39,0 -17,-7.61 -17,-17 0,-0.55 0.45,-1 1,-1h3.5c0.55,0 1,0.45 1,1 0,1.25 0.2,2.45 0.57,3.57 0.11,0.35 0.03,0.74 -0.25,1.02l-2.2,2.2z")
}
