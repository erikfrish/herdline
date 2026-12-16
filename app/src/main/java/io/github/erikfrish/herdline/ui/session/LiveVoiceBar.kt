package io.github.erikfrish.herdline.ui.session

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import kotlinx.coroutines.launch
import io.github.erikfrish.herdline.ui.chat.chatColors
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import io.github.erikfrish.herdline.ui.components.CrookSpinner
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import io.github.erikfrish.herdline.ui.components.rememberHaptics
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.live.AudioRouteKind
import io.github.erikfrish.herdline.core.live.LiveLevels
import io.github.erikfrish.herdline.core.live.LiveStatus
import io.github.erikfrish.herdline.core.live.LiveUi
import io.github.erikfrish.herdline.ui.components.AppSheet
import io.github.erikfrish.herdline.ui.components.Press
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.components.pressScale
import io.github.erikfrish.herdline.ui.theme.onColor
import kotlinx.coroutines.delay

/** What the bar says and shows for one moment of a session. */
internal enum class LivePhase { Connecting, Listening, Speaking, Working, Muted, Error }

/** OMP's audible voice wins over mute: the user still hears it, so the bar says Speaking. */
internal fun livePhase(ui: LiveUi): LivePhase = when {
    ui.status == LiveStatus.Error -> LivePhase.Error
    ui.status == LiveStatus.Connecting -> LivePhase.Connecting
    ui.speaking -> LivePhase.Speaking
    ui.muted || ui.phase == "muted" -> LivePhase.Muted
    ui.phase == "working" -> LivePhase.Working
    else -> LivePhase.Listening
}

/** The level the waveform follows in [phase]: OMP's voice while it speaks, the mic while listening, else silence. */
internal fun waveTarget(phase: LivePhase, levels: LiveLevels): Float = when (phase) {
    LivePhase.Speaking -> levels.output
    LivePhase.Listening -> levels.input
    else -> 0f
}

/** One envelope step over [dtMs]: rises fast (~60 ms), falls smoothly (~240 ms). */
internal fun waveStep(prev: Float, target: Float, dtMs: Float): Float {
    val tau = if (target > prev) ATTACK_MS else DECAY_MS
    return prev + (target - prev) * (1f - kotlin.math.exp(-dtMs / tau))
}

private const val ATTACK_MS = 60f
private const val DECAY_MS = 240f
private const val WAVE_MS = 62L
private const val WAVE_BARS = 64
private const val PTT_HOLD_MS = 250L
private const val TALK_ACTION_MS = 5000L

/**
 * The inline voice console that takes the composer band's place while a phone Live session runs: the phase,
 * a rolling waveform of whoever is talking, the audio route picker, Mute and End.
 */
@Composable
internal fun LiveVoiceBar(
    ui: LiveUi,
    levelsFlow: StateFlow<LiveLevels>,
    accent: Color,
    onMute: () -> Unit,
    onSetMuted: (Boolean) -> Unit = { onMute() },
    onSelectRoute: (Int) -> Unit,
    onClearRouteError: () -> Unit,
    onEnd: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val phase = livePhase(ui)
    val failed = phase == LivePhase.Error
    var picking by remember { mutableStateOf(false) }
    val hostMuted = ui.phase == "muted"
    Surface(modifier.fillMaxWidth().testTag("live:bar"), shape = RoundedCornerShape(28.dp), color = scheme.surfaceContainerHigh, contentColor = scheme.onSurface) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PhaseDot(phase, accent)
                Text(
                    phaseText(phase, ui),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (failed) scheme.error else scheme.onSurface,
                    maxLines = if (failed) 4 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).semantics { liveRegion = if (failed) LiveRegionMode.Assertive else LiveRegionMode.Polite },
                )
            }
            if (!failed) {
                Waveform(phase, levelsFlow, if (phase == LivePhase.Speaking) scheme.tertiary else accent, scheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (failed) {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onRetry, Modifier.heightIn(min = 48.dp).testTag("live:retry")) { Text(stringResource(R.string.live_retry), color = chatColors(accent).accentText) }
                    TextButton(onClick = onEnd, Modifier.heightIn(min = 48.dp).testTag("live:stop")) { Text(stringResource(R.string.close), color = scheme.onSurface) }
                } else {
                    val active = ui.routes.firstOrNull { it.id == ui.activeRouteId }
                    val routeLabel = active?.name ?: stringResource(R.string.live_audio_title)
                    val routeSource = remember { MutableInteractionSource() }
                    val chooseAudio = stringResource(R.string.live_choose_audio)
                    Box(
                        Modifier
                            .pressScale(routeSource, Press.Button)
                            .size(width = 52.dp, height = 48.dp)
                            .alpha(if (ui.routes.isEmpty()) 0.38f else 1f)
                            .clip(CircleShape)
                            .background(scheme.secondaryContainer)
                            .clickable(interactionSource = routeSource, indication = LocalIndication.current, enabled = ui.routes.isNotEmpty(), role = Role.Button, onClickLabel = chooseAudio, onClick = { picking = true })
                            .semantics { contentDescription = routeLabel }
                            .testTag("live:route"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(routeGlyph(active?.kind), null, tint = scheme.onSecondaryContainer, modifier = Modifier.size(22.dp))
                    }
                    val muted = ui.muted || hostMuted
                    val muteSource = remember { MutableInteractionSource() }
                    val latestHostMuted by rememberUpdatedState(hostMuted)
                    var pttActive by remember { mutableStateOf(false) }
                    val scope = rememberCoroutineScope()
                    val latestMuted by rememberUpdatedState(muted)
                    val latestOnMuteRaw by rememberUpdatedState(onMute)
                    val latestOnSetMuted by rememberUpdatedState(onSetMuted)
                    // A temporary unmute (TalkBack's timed talk) is undone only while nothing else changed the mic since.
                    var talkJob by remember { mutableStateOf<Job?>(null) }
                    val latestOnMute: () -> Unit = { talkJob?.cancel(); talkJob = null; latestOnMuteRaw() }
                    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
                        onPauseOrDispose {
                            talkJob?.let {
                                it.cancel()
                                talkJob = null
                                latestOnSetMuted(true)
                            }
                        }
                    }
                    val haptics = rememberHaptics()
                    val motion = motionAllowed()
                    val latestMotion by rememberUpdatedState(motion)
                    val holdFill = remember { Animatable(0f) }
                    val description = stringResource(if (muted) R.string.live_unmute else R.string.live_mute)
                    val talking = stringResource(R.string.live_talking)
                    val hostLabel = stringResource(R.string.live_muted_by_host)
                    val stateText = stringResource(if (pttActive) R.string.live_talking else if (muted) R.string.live_muted else R.string.live_listening)
                    val label = when {
                        pttActive -> talking
                        hostMuted -> hostLabel
                        else -> description
                    }
                    val muteBg = if (muted && !pttActive && !hostMuted) accent else scheme.secondaryContainer
                    val muteFg = if (muted && !pttActive && !hostMuted) onColor(accent) else scheme.onSecondaryContainer
                    Row(
                        Modifier
                            .weight(1f)
                            .pressScale(muteSource, Press.Button)
                            .heightIn(min = 48.dp)
                            .clip(CircleShape)
                            .background(muteBg)
                            .drawBehind {
                                if (!pttActive && holdFill.value > 0f) {
                                    drawRect(muteFg.copy(alpha = 0.18f), size = Size(size.width * holdFill.value, size.height))
                                }
                            }
                            .indication(muteSource, LocalIndication.current)
                            .semantics(mergeDescendants = true) {
                                role = Role.Switch
                                stateDescription = stateText
                                if (hostMuted) {
                                    stateDescription = hostLabel
                                    disabled()
                                } else {
                                    onClick(label = description) { latestOnMute(); true }
                                    // TalkBack has no press-and-hold: offer the push-to-talk as a timed unmute.
                                    if (latestMuted) customActions = listOf(CustomAccessibilityAction(talking) {
                                        talkJob?.cancel()
                                        latestOnSetMuted(false)
                                        talkJob = scope.launch {
                                            delay(TALK_ACTION_MS)
                                            latestOnSetMuted(true)
                                            talkJob = null
                                        }
                                        true
                                    })
                                }
                            }
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    if (latestHostMuted) return@awaitEachGesture
                                    val press = PressInteraction.Press(down.position)
                                    scope.launch { muteSource.emit(press) }
                                    val slop = viewConfiguration.touchSlop
                                    // True on release; false when the gesture is taken (a tab swipe, a scroll) or drifts past the slop.
                                    suspend fun AwaitPointerEventScope.released(): Boolean {
                                        while (true) {
                                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return false
                                            if (change.isConsumed || (change.position - down.position).getDistanceSquared() > slop * slop) return false
                                            if (change.changedToUp()) return true
                                        }
                                    }
                                    var ended = true
                                    var fill: Job? = null
                                    try {
                                        if (!latestMuted) {
                                            if (released()) { latestOnMute(); haptics.tick() } else ended = false
                                        } else {
                                            if (latestMotion) fill = scope.launch { holdFill.animateTo(1f, tween(PTT_HOLD_MS.toInt(), easing = LinearEasing)) }
                                            val early = withTimeoutOrNull(PTT_HOLD_MS) { released() }
                                            if (early != null) {
                                                if (early) { latestOnMute(); haptics.tick() } else ended = false
                                            } else {
                                                talkJob?.cancel(); talkJob = null
                                                pttActive = true
                                                haptics.armed()
                                                latestOnSetMuted(false)
                                                try {
                                                    ended = released()
                                                } finally {
                                                    pttActive = false
                                                    latestOnSetMuted(true)
                                                }
                                                if (ended) haptics.tick()
                                            }
                                        }
                                    } finally {
                                        fill?.cancel()
                                        scope.launch { holdFill.snapTo(0f) }
                                        scope.launch { muteSource.emit(if (ended) PressInteraction.Release(press) else PressInteraction.Cancel(press)) }
                                    }
                                }
                            }
                            .padding(horizontal = 16.dp)
                            .testTag("live:mute"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    ) {
                        Icon(if (muted && !pttActive) MicOffGlyph else MicGlyph, null, tint = muteFg, modifier = Modifier.size(22.dp))
                        Text(
                            label,
                            style = MaterialTheme.typography.labelLarge,
                            color = muteFg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val end = stringResource(R.string.live_end)
                    val stopSource = remember { MutableInteractionSource() }
                    Box(
                        Modifier
                            .pressScale(stopSource, Press.Button)
                            .size(width = 52.dp, height = 48.dp)
                            .clip(CircleShape)
                            .background(scheme.error)
                            .clickable(interactionSource = stopSource, indication = LocalIndication.current, role = Role.Button, onClickLabel = end, onClick = onEnd)
                            .semantics { contentDescription = end }
                            .testTag("live:stop"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(CallEndGlyph, null, tint = scheme.onError, modifier = Modifier.size(24.dp))
                    }
                }
            }
        }
    }
    if (picking && !failed) AudioRouteSheet(ui, onSelectRoute) { picking = false; onClearRouteError() }
}

@Composable
private fun phaseText(phase: LivePhase, ui: LiveUi): String = when (phase) {
    LivePhase.Error -> liveErrorText(ui.error)
    LivePhase.Connecting -> stringResource(R.string.live_connecting)
    LivePhase.Speaking -> stringResource(R.string.live_speaking)
    LivePhase.Muted -> stringResource(R.string.live_muted)
    LivePhase.Working -> stringResource(R.string.live_working)
    LivePhase.Listening -> stringResource(R.string.live_listening)
}

@Composable
private fun liveErrorText(code: String?): String {
    val raw = code?.trim().orEmpty()
    return when {
        raw.isEmpty() -> stringResource(R.string.live_failed)
        raw == "disconnected" -> stringResource(R.string.live_err_disconnected)
        raw == "already_active" -> stringResource(R.string.live_err_already_active)
        raw == "bad_answer" || raw == "omp_unreachable" -> stringResource(R.string.live_err_unreachable)
        raw.startsWith("connection failed", ignoreCase = true) -> stringResource(R.string.live_err_connection_failed)
        else -> raw
    }
}

/** A small dot that says the phase; Connecting spins unless motion is off. */
@Composable
private fun PhaseDot(phase: LivePhase, accent: Color) {
    val scheme = MaterialTheme.colorScheme
    if (phase == LivePhase.Connecting && motionAllowed()) {
        CrookSpinner(Modifier.size(14.dp), color = accent)
        return
    }
    val color = when (phase) {
        LivePhase.Error -> scheme.error
        LivePhase.Speaking -> scheme.tertiary
        LivePhase.Listening -> accent
        else -> scheme.onSurfaceVariant
    }
    Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(10.dp).background(color, CircleShape)) }
}

/**
 * Rolling waveform: every ~60 ms the newest amplitude joins on the right and the rest scroll left. With motion
 * off nothing scrolls; the bars show the current level in a fixed profile.
 */
@Composable
private fun Waveform(phase: LivePhase, levelsFlow: StateFlow<LiveLevels>, color: Color, idle: Color) {
    val motion = motionAllowed()
    val levels by levelsFlow.collectAsState()
    val target by rememberUpdatedState(waveTarget(phase, levels))
    val ring = remember { FloatArray(WAVE_BARS) }
    var tick by remember { mutableIntStateOf(0) }
    var level by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(motion) {
        if (!motion) return@LaunchedEffect
        while (true) {
            if (target == 0f && level < 0.002f && ring.all { it < 0.002f }) {
                snapshotFlow { target }.first { it != 0f }
            }
            delay(WAVE_MS)
            level = waveStep(level, target, WAVE_MS.toFloat())
            System.arraycopy(ring, 1, ring, 0, WAVE_BARS - 1)
            ring[WAVE_BARS - 1] = level
            tick++
        }
    }
    val still = target
    Canvas(Modifier.fillMaxWidth().height(34.dp).clearAndSetSemantics { }) {
        tick.let { }
        val bar = 3.dp.toPx()
        val n = minOf(WAVE_BARS, (size.width / 6.dp.toPx()).toInt()).coerceAtLeast(1)
        val pitch = size.width / n
        val dot = bar
        for (i in 0 until n) {
            val amp = if (motion) ring[WAVE_BARS - n + i] else still * (0.35f + 0.65f * kotlin.math.sin(Math.PI.toFloat() * (i + 0.5f) / n))
            val h = dot + (size.height - dot) * amp.coerceIn(0f, 1f)
            drawRoundRect(
                if (amp > 0.01f) color else idle.copy(alpha = 0.5f),
                Offset(i * pitch + (pitch - bar) / 2f, (size.height - h) / 2f),
                Size(bar, h),
                CornerRadius(bar / 2f),
            )
        }
    }
}

private fun routeGlyph(kind: AudioRouteKind?): ImageVector = when (kind) {
    AudioRouteKind.Bluetooth -> BluetoothGlyph
    AudioRouteKind.Wired, AudioRouteKind.Usb -> HeadphonesGlyph
    AudioRouteKind.Earpiece -> EarpieceGlyph
    else -> SpeakerGlyph
}

/** The real audio devices a call can use, the active one checked; a pending switch spins, a refused one says so. */
@Composable
private fun AudioRouteSheet(ui: LiveUi, onSelect: (Int) -> Unit, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    AppSheet(stringResource(R.string.live_audio_title), onDismiss, closeTag = "live:routes:close") {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ui.routes.forEach { route ->
                val active = route.id == ui.activeRouteId
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (active) scheme.secondaryContainer else Color.Transparent)
                        .selectable(active, enabled = route.id != ui.switchingRouteId, role = Role.RadioButton) { if (!active) onSelect(route.id) }
                        .padding(horizontal = 16.dp)
                        .testTag("live:route:${route.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val ink = if (active) scheme.onSecondaryContainer else scheme.onSurface
                    Icon(routeGlyph(route.kind), null, tint = ink)
                    Text(route.name, style = MaterialTheme.typography.bodyLarge, color = ink, modifier = Modifier.weight(1f))
                    when {
                        route.id == ui.switchingRouteId -> CrookSpinner(Modifier.size(20.dp), color = ink)
                        active -> Icon(Icons.Default.Check, null, tint = ink)
                    }
                }
            }
            ui.routeError?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = scheme.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
            Text(
                stringResource(R.string.live_audio_mic_note),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

private fun glyph(name: String, path: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(addPathNodes(path), fill = SolidColor(Color.Black)).build()

/** Material Symbols mic (Apache-2.0, as in material-icons-extended). */
internal val MicGlyph: ImageVector by lazy {
    glyph("Mic", "M12,14c1.66,0 3,-1.34 3,-3V5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v6c0,1.66 1.34,3 3,3zM17.3,11c0,3 -2.54,5.1 -5.3,5.1S6.7,14 6.7,11H5c0,3.41 2.72,6.23 6,6.72V21h2v-3.28c3.28,-0.48 6,-3.3 6,-6.72h-1.7z")
}
private val MicOffGlyph: ImageVector by lazy {
    glyph("MicOff", "M19,11h-1.7c0,0.74 -0.16,1.43 -0.43,2.05l1.23,1.23c0.56,-0.98 0.9,-2.09 0.9,-3.28zM14.98,11.17c0,-0.06 0.02,-0.11 0.02,-0.17V5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v0.18l5.98,5.99zM4.27,3L3,4.27l6.01,6.01V11c0,1.66 1.33,3 2.99,3c0.22,0 0.44,-0.03 0.65,-0.08l1.66,1.66c-0.71,0.33 -1.5,0.52 -2.31,0.52c-2.76,0 -5.3,-2.1 -5.3,-5.1H5c0,3.41 2.72,6.23 6,6.72V21h2v-3.28c0.91,-0.13 1.77,-0.45 2.54,-0.9L19.73,21L21,19.73L4.27,3z")
}
private val CallEndGlyph: ImageVector by lazy {
    glyph("CallEnd", "M12,9c-1.6,0 -3.15,0.25 -4.6,0.72v3.1c0,0.39 -0.23,0.74 -0.56,0.9 -0.98,0.49 -1.87,1.12 -2.66,1.85 -0.18,0.18 -0.43,0.28 -0.7,0.28 -0.28,0 -0.53,-0.11 -0.71,-0.29L0.29,13.08c-0.18,-0.17 -0.29,-0.42 -0.29,-0.7 0,-0.28 0.11,-0.53 0.29,-0.71C3.34,8.78 7.46,7 12,7s8.66,1.78 11.71,4.67c0.18,0.18 0.29,0.43 0.29,0.71 0,0.28 -0.11,0.53 -0.29,0.71l-2.48,2.48c-0.18,0.18 -0.43,0.29 -0.71,0.29 -0.27,0 -0.52,-0.11 -0.7,-0.28 -0.79,-0.74 -1.69,-1.36 -2.67,-1.85 -0.33,-0.16 -0.56,-0.5 -0.56,-0.9v-3.1C15.15,9.25 13.6,9 12,9z")
}
private val BluetoothGlyph: ImageVector by lazy {
    glyph("Bluetooth", "M17.71,7.71L12,2h-1v7.59L6.41,5 5,6.41 10.59,12 5,17.59 6.41,19 11,14.41V22h1l5.71,-5.71 -4.3,-4.29 4.3,-4.29zM13,5.83l1.88,1.88L13,9.59V5.83zM14.88,16.29L13,18.17v-3.76l1.88,1.88z")
}
private val HeadphonesGlyph: ImageVector by lazy {
    glyph("Headphones", "M12,3c-4.97,0 -9,4.03 -9,9v7c0,1.1 0.9,2 2,2h4v-8H5v-1c0,-3.87 3.13,-7 7,-7s7,3.13 7,7v1h-4v8h4c1.1,0 2,-0.9 2,-2v-7c0,-4.97 -4.03,-9 -9,-9z")
}
private val SpeakerGlyph: ImageVector by lazy {
    glyph("VolumeUp", "M3,9v6h4l5,5V4L7,9H3zM16.5,12c0,-1.77 -1.02,-3.29 -2.5,-4.03v8.05c1.48,-0.73 2.5,-2.25 2.5,-4.02zM14,3.23v2.06c2.89,0.86 5,3.54 5,6.71s-2.11,5.85 -5,6.71v2.06c4.01,-0.91 7,-4.49 7,-8.77s-2.99,-7.86 -7,-8.77z")
}
private val EarpieceGlyph: ImageVector by lazy {
    glyph("Phone", "M6.62,10.79c1.44,2.83 3.76,5.14 6.59,6.59l2.2,-2.2c0.27,-0.27 0.67,-0.36 1.02,-0.24 1.12,0.37 2.33,0.57 3.57,0.57 0.55,0 1,0.45 1,1V20c0,0.55 -0.45,1 -1,1 -9.39,0 -17,-7.61 -17,-17 0,-0.55 0.45,-1 1,-1h3.5c0.55,0 1,0.45 1,1 0,1.25 0.2,2.45 0.57,3.57 0.11,0.35 0.03,0.74 -0.25,1.02l-2.2,2.2z")
}
/** Material Symbols graphic_eq: the assistant's voice. */
internal val VoiceWaveGlyph: ImageVector by lazy {
    glyph("GraphicEq", "M7,18h2V6H7v12zM11,22h2V2h-2v20zM3,14h2v-4H3v4zM15,18h2V6h-2v12zM19,10v4h2v-4h-2z")
}
