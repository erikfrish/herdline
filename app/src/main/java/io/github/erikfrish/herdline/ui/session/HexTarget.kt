package io.github.erikfrish.herdline.ui.session

import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.hex.HexDictationController
import io.github.erikfrish.herdline.core.hex.HexPhase
import io.github.erikfrish.herdline.core.hex.HexUi
import io.github.erikfrish.herdline.ui.components.Press
import io.github.erikfrish.herdline.ui.components.pressScale

/** One place Hex dictation can deliver spoken text to (composer or an open form field). */
data class HexTarget(
    val id: String,
    val label: String,
    val insert: (String) -> Unit,
)

/** Shared dictation trigger & target registry provided over the active session (ChatView + Composer). */
@Stable
interface HexDictationHost {
    val active: Boolean
    val selectedTargetId: String?

    /** Register a live form/composer text target while it is on screen; returns an unregister handle. */
    fun register(target: HexTarget): () -> Unit

    /** Start dictation targeting [targetId] (null = keep current or default to composer). */
    fun dictateInto(targetId: String?)

    /** Change the destination target while recording/transcribing/ready. */
    fun selectTarget(targetId: String)
}

val LocalHexDictation = compositionLocalOf<HexDictationHost?> { null }

/** The session's one dictation: the composer's console reads its state and controls the recording. */
internal val LocalHexSession = compositionLocalOf<HexSession?> { null }

const val HEX_COMPOSER_TARGET = "composer"

/**
 * The text fields on screen that can take dictation, in registration order, and the one the user chose.
 * A chosen target that has since closed falls back to the composer, then to whatever is left.
 */
@Stable
class HexTargetRegistry {
    private val registered = mutableStateListOf<HexTarget>()
    val targets: List<HexTarget> get() = registered
    var selectedId: String? by mutableStateOf<String?>(null)

    /** Adds [target], replacing one with the same id in place; the returned handle removes only this registration. */
    fun register(target: HexTarget): () -> Unit {
        val at = registered.indexOfFirst { it.id == target.id }
        if (at >= 0) registered[at] = target else registered.add(target)
        return { registered.removeAll { it === target } }
    }

    fun resolveTarget(): HexTarget? =
        registered.firstOrNull { it.id == selectedId }
            ?: registered.firstOrNull { it.id == HEX_COMPOSER_TARGET }
            ?: registered.firstOrNull()

    fun deliver(text: String) {
        resolveTarget()?.insert?.invoke(text)
    }
}

/** The dictation of one session screen; [begin] checks the microphone permission, then records. */
@Stable
internal class HexSession(
    val controller: HexDictationController,
    val registry: HexTargetRegistry,
    val ui: State<HexUi>,
    private val begin: () -> Unit,
) : HexDictationHost {
    /** The speech model sheet. */
    var sheet by mutableStateOf(false)

    override val active: Boolean
        get() = ui.value.phase.let { it == HexPhase.Checking || it == HexPhase.Recording || it == HexPhase.Transcribing }
    override val selectedTargetId: String? get() = registry.resolveTarget()?.id

    override fun register(target: HexTarget) = registry.register(target)

    override fun dictateInto(targetId: String?) {
        if (targetId != null) registry.selectedId = targetId
        begin()
    }

    override fun selectTarget(targetId: String) {
        registry.selectedId = targetId
    }

    fun start() = begin()
}

/** Gives [content] (Chat and the composer alike) one [HexDictationController] and the targets that registered with it. */
@Composable
internal fun ProvideHexDictation(connection: Connection, accent: Color, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val registry = remember { HexTargetRegistry() }
    val controller = remember(connection) { HexDictationController(connection, registry::deliver) }
    DisposableEffect(controller) { onDispose { controller.close() } }
    val ui = controller.ui.collectAsState()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { controller.onBackground() }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) controller.start() else controller.onPermissionDenied()
    }
    val session = remember(controller, askMic, context) {
        HexSession(controller, registry, ui) {
            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                controller.start()
            } else {
                askMic.launch(android.Manifest.permission.RECORD_AUDIO)
            }
        }
    }
    // A finished or cancelled dictation forgets its destination: the next one starts at the composer again.
    val idle = ui.value.phase == HexPhase.Idle
    LaunchedEffect(idle) { if (idle) registry.selectedId = null }
    LaunchedEffect(ui.value.needsSetup) {
        if (ui.value.needsSetup) {
            session.sheet = true
            controller.consumeSetup()
        }
    }
    CompositionLocalProvider(LocalHexDictation provides session, LocalHexSession provides session) { content() }
    if (session.sheet) {
        LaunchedEffect(Unit) { controller.refreshStatus() }
        HexDictationSheet(
            hostName = connection.node.name.ifBlank { connection.node.address },
            ui = ui.value,
            accent = accent,
            onInstall = controller::installHex,
            onSelect = controller::selectModel,
            onRetryStatus = controller::refreshStatus,
            onStartDictation = session::start,
            onDismiss = { session.sheet = false },
        )
    }
}

/**
 * Registers this field as a dictation target while it is composed. [onText] always runs with the
 * latest closure. True when a dictation is provided here, so the field can show its mic.
 */
@Composable
fun rememberHexFieldTarget(id: String, label: String, onText: (String) -> Unit): Boolean {
    val host = LocalHexDictation.current
    val latest by rememberUpdatedState(onText)
    DisposableEffect(host, id, label) {
        val unregister = host?.register(HexTarget(id, label) { latest(it) })
        onDispose { unregister?.invoke() }
    }
    return host != null
}

/** A field's own mic: dictates into [targetId] at once. Shows only where a dictation is provided. */
@Composable
fun HexFieldMicButton(targetId: String, label: String, enabled: Boolean, tint: Color, modifier: Modifier = Modifier) {
    val host = LocalHexDictation.current ?: return
    val source = remember { MutableInteractionSource() }
    val on = host.active && host.selectedTargetId == targetId
    val description = stringResource(R.string.hex_dictate_into, label)
    Box(
        modifier
            .size(48.dp)
            .pressScale(source, Press.Icon)
            .clip(CircleShape)
            .alpha(if (enabled) 1f else 0.38f)
            .clickable(
                enabled = enabled,
                interactionSource = source,
                indication = LocalIndication.current,
                role = Role.Button,
                onClickLabel = description,
            ) { host.dictateInto(targetId) }
            .testTag("hex:field:$targetId"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(MicGlyph, description, tint = if (on) tint else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}
