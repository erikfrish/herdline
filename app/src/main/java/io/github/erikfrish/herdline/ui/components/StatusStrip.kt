package io.github.erikfrish.herdline.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

/** How loudly a [StatusStrip] speaks: [Error] a loss of the live link, [Info] a state that is only worth knowing. */
enum class StripSeverity { Error, Info }

/**
 * The one edge strip for a connection or binding state that lasts while it is
 * true (P20b): Stale, Outage, Detached. Same palette per [severity], the same
 * raised edge with a hairline (a shadow alone does not show on a dark page), the
 * same motion: a 150 ms fade-in, never a height change, so the page under it is
 * not moved while it is read. Strips never time out; a close is the strip's own.
 * With motion off it is simply there. Its going is the caller's: it leaves
 * composition at once.
 *
 * [content] fills the strip; it may stack its own overlay (a close button) in the
 * strip's Box. In a column it sits above the list; as an overlay the caller
 * aligns it. Out-of-context events are banners, and a note about what is being
 * written is a [NoticeRow].
 */
@Composable
fun StatusStrip(
    severity: StripSeverity,
    modifier: Modifier = Modifier,
    tag: String? = null,
    content: @Composable () -> Unit,
) {
    val motion = motionAllowed()
    val shown = remember { MutableTransitionState(!motion).apply { targetState = true } }
    val scheme = MaterialTheme.colorScheme
    val container = if (severity == StripSeverity.Error) scheme.errorContainer else scheme.secondaryContainer
    val ink = if (severity == StripSeverity.Error) scheme.onErrorContainer else scheme.onSecondaryContainer
    val edge = ink.copy(alpha = 0.25f)
    AnimatedVisibility(
        visibleState = shown,
        enter = if (motion) fadeIn(tween(150)) else EnterTransition.None,
        exit = ExitTransition.None,
        modifier = modifier.fillMaxWidth().zIndex(1f),
    ) {
        Surface(
            color = container,
            contentColor = ink,
            // Raised over the transcript, which scrolls clipped under its lower edge.
            shadowElevation = 3.dp,
            modifier = Modifier.fillMaxWidth().let { if (tag != null) it.testTag(tag) else it },
        ) {
            Box(Modifier.drawBehind { drawRect(edge, topLeft = Offset(0f, size.height - 1.dp.toPx()), size = Size(size.width, 1.dp.toPx())) }) {
                content()
            }
        }
    }
}
