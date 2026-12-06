package io.github.erikfrish.herdline.ui.session

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.animation.animateContentSize
import io.github.erikfrish.herdline.ui.components.glide
import io.github.erikfrish.herdline.ui.components.motionAllowed
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.RenderFrame
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Viewport
import io.github.erikfrish.herdline.data.ComposerMenu
import io.github.erikfrish.herdline.data.DraftKey
import io.github.erikfrish.herdline.data.DraftStore
import io.github.erikfrish.herdline.ui.chat.tsp.field

/**
 * The app's own multiline editor for one explicit pane. Typing, dictation
 * and autocorrect happen in a real Android text field; text leaves only on
 * Insert without Enter (one bracketed paste, no Enter), Send (paste, then
 * one Enter), or, while OMP works, Steer (the paste alone, then one Enter
 * once the pane shows it; see [SteerPhase]), each checked against the
 * pane's current state by the native core. One notice block above the
 * field names why nothing may go, one state at a time, with its actions as
 * 48 dp buttons.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Composer(
    connection: Connection,
    pane: String?,
    view: ShellView?,
    frame: RenderFrame?,
    accent: Color,
    onRetarget: (String) -> Unit,
    onHasText: (Boolean) -> Unit,
    onFieldFocus: (Boolean) -> Unit,
    onTerminalKeyboard: () -> Unit,
    onOpenTerminal: () -> Unit,
    /** The "Fit to this phone" tap on [String], the pane the draft is for. */
    onFitPane: (String) -> Unit,
    onZoom: () -> Unit,
    modifier: Modifier = Modifier,
    /** True only where the caller's row estimate says hiding the keyboard gives the pane 12 rows. */
    hideKeyboardReachesSend: Boolean = false,
    /** True only where the caller's row estimate says portrait gives the pane 12 rows. */
    portraitReachesSend: Boolean = false,
    /**
     * True while the caller lays the composer out in the landscape + keyboard
     * side column (J2 ruling S), at whatever width it gives: [ComposerFit.Side].
     */
    side: Boolean = false,
    /** True while the shown draft's delivery is unsettled or its Unlocked notice is up (K12), false once it clears. */
    onReceiptNotice: (Boolean) -> Unit = {},
    /**
     * Called synchronously on the main thread when a Send, Insert, Append,
     * Steer or Steer Enter is about to be recorded and asked of the core,
     * before its Queued record and before any admission. It may be refused
     * afterwards; the caller must treat it as "may deliver", never as sent.
     */
    onDeliveryStart: () -> Unit = {},
    /**
     * HG-VIS: what the terminal view last drew (`TerminalView.viewport()`,
     * kept as state from `onViewport`), for the checks before a tap. Null
     * before the first frame: the native core then refuses every delivery.
     */
    viewport: Viewport?,
    /**
     * Reads `TerminalView.viewport()` now. Called synchronously on the main
     * thread right after [onDeliveryStart] and at each steer Enter; what it
     * returns goes with that call, and null is refused natively.
     */
    captureViewport: () -> Viewport?,
    /**
     * The shown draft's file count, on every change and 0 when its editor
     * leaves, for the caller's height forecast ([ComposerFit.heightDp]'s
     * `attachments`). [onHasText] merges files with text; this does not.
     */
    onAttachments: (Int) -> Unit = {},
    /**
     * CT-1: in Chat, the pane read here, which the composer treats as viewed
     * in place of Herdr's focus; null in Terminal. Send's checks are the same either way.
     */
    reading: String? = null,
    /** The draft's "Open" action: in Chat it reads that pane here, in Terminal it focuses it. */
    onOpenPane: (String) -> Unit = { connection.focusPane(it) },
    /** The one labelled move of Herdr's shared focus to [reading] (CT-1 S6). */
    onShowShared: (String) -> Unit = { connection.focusPane(it) },
    /** Read-only metadata below notices and attachments, immediately above the input band. */
    beforeInput: (@Composable () -> Unit)? = null,
    presentation: ShellView? = view,
    sessionReady: Boolean = true,
    /** Chat's memory: a send from Chat shows there at once as its bubble. Null in Terminal. */
    outbox: io.github.erikfrish.herdline.ui.chat.ChatMemory? = null,
) {
    val context = LocalContext.current
    val store = remember { DraftStore.get(context) }
    // The + menu's entries in the order Settings › Layout › Controls saved.
    val menuIds = (context.applicationContext as? HerdlineApp)?.settings?.settings?.collectAsState()?.value?.composerMenu
    val menuItems = remember(menuIds) { ComposerMenu.actions(menuIds ?: ComposerMenu.DEFAULT) }
    val node = connection.node
    // Herdr's shared focus, and what this screen shows: the pane read here in Chat (CT-1).
    val desktop = frame?.panes?.firstOrNull { it.focused }?.id ?: view?.focusedPane
    val viewed = reading ?: desktop
    // L1: the same composables either way, so the field keeps its focus,
    // keyboard and draft while the fit changes with rotation or the IME.
    val configuration = LocalConfiguration.current
    val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val imeVisible = WindowInsets.isImeVisible
    val fit = composerFit(landscape = landscape, imeVisible = imeVisible, screenHeightDp = configuration.screenHeightDp, side = side)
    val offers = { tabZoomed: Boolean? ->
        shortPaneOffers(tabZoomed, landscape, imeVisible, hideKeyboardReachesSend, portraitReachesSend)
    }
    // D2: in Chat the composer grows and shrinks with Glide (a notice, chips, completions, more lines, a send
    // emptying the field), so the history above rides its edge instead of jumping. Never while the keyboard
    // moves (the inset animation already moves it) and never in Terminal, whose grid must see final heights only.
    val density = androidx.compose.ui.platform.LocalDensity.current
    val imeSettled = WindowInsets.ime.getBottom(density) == WindowInsets.imeAnimationTarget.getBottom(density)
    val grows = reading != null && imeSettled && motionAllowed()
    Column(
        modifier
            .fillMaxWidth()
            .then(if (grows) Modifier.animateContentSize(glide()) else Modifier)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f))
            .padding(start = 12.dp, end = 12.dp, top = if (beforeInput == null) fit.outer.dp else 0.dp, bottom = fit.outer.dp)
            .testTag("composer"),
    ) {
        if (pane == null) {
            Text(
                stringResource(R.string.composer_no_pane),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.heightIn(min = 48.dp),
            )
        } else {
            // One editor per destination: switching panes swaps the whole state.
            androidx.compose.runtime.key(node.id, node.session, pane) {
                Editor(
                    store = store,
                    key = DraftKey(node.id, node.session, pane),
                    connection = connection,
                    viewed = viewed,
                    desktop = desktop,
                    reading = reading != null,
                    outbox = outbox,
                    onOpenPane = onOpenPane,
                    onShowShared = onShowShared,
                    view = view,
                    frame = frame,
                    presentation = presentation,
                    sessionReady = sessionReady,
                    accent = accent,
                    menuItems = menuItems,
                    fit = fit,
                    offers = offers,
                    onRetarget = onRetarget,
                    onHasText = onHasText,
                    onAttachments = onAttachments,
                    onFieldFocus = onFieldFocus,
                    onTerminalKeyboard = onTerminalKeyboard,
                    onOpenTerminal = onOpenTerminal,
                    onFitPane = onFitPane,
                    onZoom = onZoom,
                    onReceiptNotice = onReceiptNotice,
                    onDeliveryStart = onDeliveryStart,
                    viewport = viewport,
                    captureViewport = captureViewport,
                    imeVisible = imeVisible,
                    beforeInput = beforeInput,
                )
            }
        }
    }
    // Leaving the composer never leaves the terminal holding a stale grid.
    DisposableEffect(Unit) { onDispose { onFieldFocus(false) } }
}
