package io.github.erikfrish.herdline.ui.session

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.components.motionAllowed
import kotlinx.coroutines.delay
import java.util.Date

/**
 * Follows [live] (null: nothing known yet) through an [Outage]: the loss is
 * stamped when seen, and its strip comes up once it outlasts a blip.
 * [onDrop] hears each new outage and [onReconnected] the recovery from one
 * whose strip was shown.
 */
@Composable
internal fun rememberOutage(
    live: Boolean?,
    onDrop: () -> Unit = {},
    onReconnected: () -> Unit = {},
    // A holder that outlives this composition keeps the outage across a re-entry.
    state: MutableState<Outage> = remember { mutableStateOf(Outage()) },
): MutableState<Outage> {
    val outage = state
    val drop by rememberUpdatedState(onDrop)
    val reconnected by rememberUpdatedState(onReconnected)
    LaunchedEffect(live) {
        if (live == null) return@LaunchedEffect
        val step = outage.value.observe(live, System.currentTimeMillis())
        outage.value = step.outage
        if (step.dropped) drop()
        if (step.reconnected) reconnected()
    }
    val since = outage.value.since
    val shown = outage.value.shown
    LaunchedEffect(since, shown) {
        if (since == null || shown) return@LaunchedEffect
        delay((since + OUTAGE_SHOW_AFTER_MS - System.currentTimeMillis()).coerceAtLeast(0))
        outage.value = outage.value.tick(System.currentTimeMillis())
    }
    return outage
}

/** M3's emphasized-decelerate curve, as AgentBanner slides in with. */
private val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

/**
 * The thin strip under the header while a surface shows what it saved
 * (Collie row 4). [title] says what the reader is looking at, [detail] what
 * is known about the loss; neither guesses a cause. Retry shows a spinner
 * while [retrying]; without [onRetry] there is none, for a loss no retry
 * ends. ✕ closes the strip for this outage; without [onDismiss] there is
 * none, for a strip that must stay.
 *
 * It slides in from above the moment it is composed and crossfades a new
 * title or detail, so the loss and each change of it are seen. Both are
 * drawn over what is under it, which keeps its place (the strip is an
 * overlay; its height never animates). With motion off it is simply there.
 * Its going is the caller's: it leaves composition at once.
 */
@Composable
internal fun OutageStrip(
    title: String,
    detail: String?,
    reason: String? = null,
    retrying: Boolean,
    onRetry: (() -> Unit)?,
    onDismiss: (() -> Unit)?,
    modifier: Modifier = Modifier,
    tag: String = "outage",
) {
    val motion = motionAllowed()
    var showReason by remember { mutableStateOf(false) }
    val shown = remember { MutableTransitionState(!motion).apply { targetState = true } }
    AnimatedVisibility(
        visibleState = shown,
        enter = if (motion) {
            slideInVertically(tween(200, easing = EmphasizedDecelerate)) { -it } + fadeIn(tween(200))
        } else {
            EnterTransition.None
        },
        modifier = modifier.fillMaxWidth(),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            // Laid over the transcript: the shadow separates the strip from the messages scrolling under it.
            shadowElevation = 3.dp,
            modifier = Modifier.fillMaxWidth().testTag(tag),
        ) {
            val edge = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.25f)
            val ink = MaterialTheme.colorScheme.onErrorContainer
            // Two rows: what happened and the close; then what is known with the actions, all in the strip's own ink.
            Column(
                Modifier
                    // A hairline under the strip: a shadow alone does not show on a dark page.
                    .drawBehind { drawRect(edge, topLeft = Offset(0f, size.height - 1.dp.toPx()), size = Size(size.width, 1.dp.toPx())) }
                    .padding(start = 16.dp, end = 4.dp, bottom = 4.dp),
            ) {
                AnimatedContent(
                    targetState = title to detail,
                    transitionSpec = {
                        // No size transform: the strip keeps its height while the words change.
                        if (motion) {
                            (fadeIn(tween(150)) togetherWith fadeOut(tween(150))).using(null)
                        } else {
                            (EnterTransition.None togetherWith ExitTransition.None).using(null)
                        }
                    },
                    label = "outage-text",
                ) { (shownTitle, shownDetail) ->
                    // The words fading out are not read again: only the new ones are announced,
                    // in full even where the strip cuts them, since the cause is at the end. Text
                    // and the polite live region sit on this one node, not on the strip around the
                    // buttons, which has no words of its own to announce (QA m14, QF-4).
                    val leaving = transition.targetState == EnterExitState.PostExit
                    val spoken = listOfNotNull(shownTitle, shownDetail?.takeIf { it.isNotBlank() }).joinToString("\n")
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clearAndSetSemantics {
                                if (!leaving) {
                                    text = AnnotatedString(spoken)
                                    liveRegion = LiveRegionMode.Polite
                                }
                            },
                    ) {
                        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Warning, null, Modifier.size(16.dp))
                            Text(
                                shownTitle,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 8.dp).weight(1f),
                            )
                            // Reserves the close button's place, which sits over it.
                            Spacer(Modifier.width(if (onDismiss != null) 48.dp else 12.dp))
                        }
                        if (!shownDetail.isNullOrBlank()) {
                            Text(
                                shownDetail,
                                style = MaterialTheme.typography.bodySmall,
                                color = ink.copy(alpha = 0.8f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(end = 12.dp),
                            )
                        }
                    }
                }
                val actionColors = ButtonDefaults.textButtonColors(contentColor = ink)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    if (reason != null) {
                        TextButton(
                            onClick = { showReason = true },
                            colors = actionColors,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("$tag:details"),
                        ) { Text(stringResource(R.string.outage_details)) }
                    }
                    if (onRetry != null) {
                        if (retrying) {
                            // An attempt is already under way: no button to start another, only that it runs.
                            val label = stringResource(R.string.outage_retrying)
                            Row(
                                Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp).testTag("$tag:retry"),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(Modifier.size(14.dp).semantics { contentDescription = label }, strokeWidth = 2.dp, color = ink)
                                Text(label, style = MaterialTheme.typography.labelLarge)
                            }
                        } else {
                            TextButton(
                                onClick = onRetry,
                                colors = actionColors,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("$tag:retry"),
                            ) { Text(stringResource(R.string.outage_retry)) }
                        }
                    }
                }
            }
            if (onDismiss != null) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopEnd) {
                    IconButton(onClick = onDismiss, modifier = Modifier.testTag("$tag:dismiss")) {
                        Icon(Icons.Default.Close, stringResource(R.string.outage_dismiss))
                    }
                }
            }
        }
    }
    if (showReason && reason != null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showReason = false },
            confirmButton = { TextButton(onClick = { showReason = false }) { Text(stringResource(R.string.close)) } },
            title = { Text(stringResource(R.string.outage_details)) },
            text = { Text(reason) },
        )
    }
}

/** [at], epoch milliseconds, as the device's own clock reads it (12 or 24 hour). */
@Composable
internal fun outageTime(at: Long): String {
    val context = LocalContext.current
    return remember(at) { DateFormat.getTimeFormat(context).format(Date(at)) }
}
