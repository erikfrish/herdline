package io.github.erikfrish.herdline.ui.session

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.terminal.ZoomShown
import kotlinx.coroutines.delay

/**
 * H2: a pinch ([now], the one on; [last], the last one's values while its pill fades) shows the size it
 * lands on and the grid that gives, opaque, in the upper third; it fades in over 100 ms and goes 400 ms
 * after the pinch ends.
 */
@Composable
internal fun BoxScope.ZoomPill(now: ZoomShown?, last: ZoomShown?) {
    val zoomPinching = now != null
    var zoomVisible by remember { mutableStateOf(false) }
    LaunchedEffect(zoomPinching) {
        if (zoomPinching) zoomVisible = true else { delay(400); zoomVisible = false }
    }
    Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().fillMaxHeight(1f / 3f), contentAlignment = Alignment.Center) {
        val zoomMotion = motionAllowed()
        AnimatedVisibility(
            zoomVisible,
            enter = if (zoomMotion) fadeIn(tween(100)) else EnterTransition.None,
            exit = if (zoomMotion) fadeOut(tween(150)) else ExitTransition.None,
        ) {
            last?.let { z ->
                val spoken = stringResource(R.string.terminal_zoom_spoken, z.sizeSp, z.cols, z.rows)
                Text(
                    stringResource(R.string.terminal_zoom_size, z.sizeSp, z.cols, z.rows),
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .clearAndSetSemantics { contentDescription = spoken; liveRegion = LiveRegionMode.Polite }
                        .testTag("session:zoom"),
                )
            }
        }
    }
}

/**
 * The outage strip over the content's top (Collie row 4) for [host]: it fades out on reconnect (M2b),
 * its words staying the last ones shown while it goes. [onHeight] hears its drawn height, through its
 * fade-out, and 0 once it has left: an agent banner starts under it (M2b-1).
 */
@Composable
internal fun BoxScope.OutageStripSlot(
    outage: Outage,
    state: Connection.State,
    ready: Boolean,
    chatMode: Boolean,
    host: String,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onHeight: (Int) -> Unit,
) {
    val stripSince = outage.since
    // A host action (Start server) is a decision: the card shows it, not the strip.
    val stripLost = (state as? Connection.State.Disconnected)?.takeIf { hostAction(state, null) == null }
    val restoring = !ready && (state is Connection.State.Connecting || state is Connection.State.Connected)
    // B4: a restore shows the strip only once it has itself outlasted a blip, or when the strip
    // already showed in this outage: a link back within it never flashes the strip on its way in.
    var restoringLong by remember { mutableStateOf(false) }
    LaunchedEffect(restoring) {
        restoringLong = false
        if (restoring) {
            delay(OUTAGE_SHOW_AFTER_MS)
            restoringLong = true
        }
    }
    var stripUp by remember(stripSince) { mutableStateOf(false) }
    // In Chat its own "Reconnecting" line is the one sign of the outage (B4): no banner beside it.
    val stripShown = !chatMode && stripSince != null && outage.strip && (stripLost != null || restoring && (restoringLong || stripUp))
    SideEffect { if (stripShown) stripUp = true }
    val stripNow = if (stripShown && stripSince != null) {
        OutageWords(
            title = if (stripLost != null) {
                stringResource(R.string.outage_cant_reach, host)
            } else {
                stringResource(R.string.outage_reconnecting)
            },
            detail = if (stripLost != null) {
                stringResource(R.string.outage_saved_at, outageTime(stripSince))
            } else {
                stringResource(R.string.outage_last_live, outageTime(stripSince))
            },
            retrying = stripLost == null,
            reason = stripLost?.let { stringResource(R.string.outage_not_connected, coreReasonText(it.reason)) },
        )
    } else {
        null
    }
    var stripLast by remember { mutableStateOf<OutageWords?>(null) }
    SideEffect { if (stripNow != null) stripLast = stripNow }
    // The Box stays composed so it reports that 0.
    Box(Modifier.align(Alignment.TopCenter).onSizeChanged { onHeight(it.height) }) {
        AnimatedVisibility(
            visible = stripShown,
            enter = if (motionAllowed()) fadeIn(tween(150)) else EnterTransition.None,
            exit = if (motionAllowed()) fadeOut(tween(150)) else ExitTransition.None,
        ) {
            (stripNow ?: stripLast)?.let { words ->
                OutageStrip(
                    title = words.title,
                    detail = words.detail,
                    reason = words.reason,
                    retrying = words.retrying,
                    onRetry = onRetry,
                    onDismiss = onDismiss,
                    tag = "session:outage",
                )
            }
        }
    }
}
