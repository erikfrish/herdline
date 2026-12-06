/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline.ui.session

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContextWrapper
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isContainer
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.CARD_WAIT_MS
import io.github.erikfrish.herdline.CardCue
import io.github.erikfrish.herdline.CardFace
import io.github.erikfrish.herdline.cardState
import io.github.erikfrish.herdline.cardStep
import io.github.erikfrish.herdline.cardTapped
import io.github.erikfrish.herdline.core.RenderFrame
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.AttachmentStager
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.Harness
import io.github.erikfrish.herdline.core.HarnessKey
import io.github.erikfrish.herdline.core.OmpChatIntegration
import io.github.erikfrish.herdline.core.ReasonCode
import io.github.erikfrish.herdline.core.RequestReply
import io.github.erikfrish.herdline.core.Routes
import io.github.erikfrish.herdline.core.Staging
import io.github.erikfrish.herdline.core.Tab
import io.github.erikfrish.herdline.core.Viewport
import io.github.erikfrish.herdline.core.hostError
import io.github.erikfrish.herdline.core.isChatAgent
import io.github.erikfrish.herdline.core.notificationBody
import io.github.erikfrish.herdline.core.ompChatIntegration
import io.github.erikfrish.herdline.core.paneTabTitle
import io.github.erikfrish.herdline.core.paneTitle
import io.github.erikfrish.herdline.core.readableTitle
import io.github.erikfrish.herdline.core.refusal
import io.github.erikfrish.herdline.core.restartAgent
import io.github.erikfrish.herdline.core.startAgent
import io.github.erikfrish.herdline.core.tabTitle
import io.github.erikfrish.herdline.data.AttachConsent
import io.github.erikfrish.herdline.data.AuthMethod
import io.github.erikfrish.herdline.data.Backend
import io.github.erikfrish.herdline.data.DraftKey
import io.github.erikfrish.herdline.data.DraftStore
import io.github.erikfrish.herdline.data.ModeChoice
import io.github.erikfrish.herdline.data.ModeKey
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.data.PaneModes
import io.github.erikfrish.herdline.data.SessionKey
import io.github.erikfrish.herdline.data.SessionPlace
import io.github.erikfrish.herdline.data.composerDestination
import io.github.erikfrish.herdline.data.modeRun
import io.github.erikfrish.herdline.data.showsChat
import io.github.erikfrish.herdline.service.AlertKey
import io.github.erikfrish.herdline.service.HerdrEcho
import io.github.erikfrish.herdline.service.LockGate
import io.github.erikfrish.herdline.service.NoteSurface
import io.github.erikfrish.herdline.service.routeNote
import io.github.erikfrish.herdline.ui.LocalWindowClass
import io.github.erikfrish.herdline.ui.WindowClass
import io.github.erikfrish.herdline.ui.chat.ChatMemories
import io.github.erikfrish.herdline.ui.chat.ChatSessionFooter
import io.github.erikfrish.herdline.ui.chat.ChatView
import io.github.erikfrish.herdline.ui.chat.chatColors
import io.github.erikfrish.herdline.ui.chat.rememberHarnessRuntime
import io.github.erikfrish.herdline.ui.components.ConfirmDialog
import io.github.erikfrish.herdline.ui.components.PasswordsDialog
import io.github.erikfrish.herdline.ui.components.ArrivalCue
import io.github.erikfrish.herdline.ui.components.Haptic
import io.github.erikfrish.herdline.ui.components.haptic
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.components.rememberHaptics
import io.github.erikfrish.herdline.ui.glass.GlassIconButton
import io.github.erikfrish.herdline.ui.glass.GlassSnackbarHost
import io.github.erikfrish.herdline.ui.glass.menuColor
import io.github.erikfrish.herdline.ui.places.hostLabels
import io.github.erikfrish.herdline.ui.sideComposerWidthDp
import io.github.erikfrish.herdline.ui.terminal.ExtraKeysRow
import io.github.erikfrish.herdline.ui.terminal.TerminalReadiness
import io.github.erikfrish.herdline.ui.terminal.TerminalTypefaces
import io.github.erikfrish.herdline.ui.terminal.TerminalView
import io.github.erikfrish.herdline.ui.terminal.extraKeysFrom
import io.github.erikfrish.herdline.ui.terminal.sameLook
import io.github.erikfrish.herdline.ui.terminal.tapHintSettleMs
import io.github.erikfrish.herdline.ui.terminal.tapHintSpanPx
import io.github.erikfrish.herdline.ui.terminal.tapHintTop
import io.github.erikfrish.herdline.ui.terminal.tapHintWanted
import io.github.erikfrish.herdline.ui.terminal.terminalDescription
import io.github.erikfrish.herdline.ui.terminal.terminalReadiness
import io.github.erikfrish.herdline.ui.theme.LocalCompact
import io.github.erikfrish.herdline.ui.theme.color
import io.github.erikfrish.herdline.ui.theme.sessionAccent
import io.github.erikfrish.herdline.ui.theme.terminalScheme
import io.github.erikfrish.herdline.ui.theme.withCursor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Below this window height (a phone held sideways) the header and tab row share one 48 dp row. */
private val MergedHeaderHeight: Dp = 480.dp
/** What a confirmation or text dialog is for. */
sealed interface Prompt {
    /** [kind]: the program the form starts on, when this host offers it. [quick]: made at once, the form unseen (I5). */
    data class NewTab(val workspaceId: String, val kind: String? = null, val quick: Boolean = false) : Prompt
    /** `current` is the workspace on screen, the form's Current workspace source. */
    data class NewWorkspace(val current: String?) : Prompt
    data class RenameTab(val id: String, val label: String) : Prompt
    data class RenameWorkspace(val id: String, val label: String) : Prompt
    data class CloseTab(val id: String, val label: String) : Prompt
    data class ClosePane(val id: String) : Prompt
    data class CloseWorkspace(val id: String, val label: String) : Prompt
    data class Disconnect(val host: String) : Prompt
}

/**
 * An attached Herdr session: the switcher holds workspaces, tabs, panes and
 * agents, the tab row and pane bar the focused tab's neighbours, the
 * terminal the focused tab's panes as the daemon lays them out, and the
 * composer, folded or open, sits under it near the thumb.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SessionScreen(
    app: HerdlineApp,
    connection: Connection,
    focusPane: String?,
    /** The notification asked for Chat on [focusPane]; it opens there when the pane has Chat. */
    focusChat: Boolean = false,
    onFocusPaneRead: () -> Unit,
    /** The drawer picked a pane (or tab) of this host: read it here. */
    request: PaneRequest?,
    onRequestHandled: (PaneRequest) -> Unit,
    dark: Boolean,
    /** The host was disconnected from this screen: the app shows it as a session with no link. */
    onLeave: () -> Unit,
    /** Opens the drawer, at this host when [host]. */
    onMenu: (host: Boolean) -> Unit,
    /** The ☰'s badge: what needs the user, on every host. */
    needsYou: () -> Int,
) {
    val context = LocalContext.current
    // The bell's feedback goes through the screen's root view, so Chat and Terminal both feel it.
    val feedbackView = LocalView.current
    // Bells and questions that arrive buzz at most once per 2 s, and never in the screen's first 3 s.
    val arrivals = remember(connection) { ArrivalCue(android.os.SystemClock.uptimeMillis()) }
    val settings by app.settings.settings.collectAsState()
    val fontChanges by app.fonts.changes.collectAsState()
    val state by key(connection) { connection.state.collectAsState() }
    val view by key(connection) { connection.view.collectAsState() }
    val frame by key(connection) { connection.frame.collectAsState() }
    // The last frame drawn while ready, across reconnects: a new terminal view shows it until its own frame settles.
    val heldFrame = remember { arrayOfNulls<RenderFrame>(1) }
    val snackbar = remember { SnackbarHostState() }
    // Herdr's notifications and the host's problems, as the top banner (BN-1), one shown at a time.
    var banners by remember { mutableStateOf(BannerQueue()) }
    // Why Chat is off for the pane's program (N1): shown on a Chat tap, dropped on ✕, Open Terminal, or a pane, tab or program change.
    var harnessCard by remember { mutableStateOf<HarnessCardKey?>(null) }
    // A herdr-core agent pane Chat cannot read yet: a compact hint, the reason and the way to a Chat session.
    // Shown only on a Chat tap; per connection, so a reconnect never brings it back.
    var chatHint by remember(connection) { mutableStateOf<String?>(null) }
    // For a hookless OMP pane, the hint's own line: checking, or why no session is proved (ProbeOutcome).
    var probeHint by remember(connection) { mutableStateOf<Pair<String, Int>?>(null) }
    // The pane a Chat tap is identifying now: one read at a time.
    var probing by remember(connection) { mutableStateOf<String?>(null) }
    var noteCount by remember { mutableLongStateOf(0L) }
    // When each pane-less banner arrived, by its id: a pane notification just after it shows it was Herdr's echo.
    val bareBanners = remember { HashMap<Long, Long>() }
    var latched by remember { mutableIntStateOf(0) }
    // Modifiers a double tap locked on: a key that uses the latch leaves these latched (H4).
    var lockedKeys by remember { mutableIntStateOf(0) }
    // H2: the pinch on now, and the last one's values while its pill fades.
    var zoomNow by remember { mutableStateOf<io.github.erikfrish.herdline.ui.terminal.ZoomShown?>(null) }
    // The mode a tap asked for, the header pill's or the keys' Chat cap (H6): either glides the pill.
    val modeTap = remember { mutableStateOf<Boolean?>(null) }
    var zoomLast by remember { mutableStateOf<io.github.erikfrish.herdline.ui.terminal.ZoomShown?>(null) }
    var menu by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf<Prompt?>(null) }
    var askPasswords by remember { mutableStateOf<List<Node>?>(null) }
    // The host whose device key was rejected when the password dialog opened for it, so the dialog says why.
    var askKeyRejectedBy by remember { mutableStateOf<String?>(null) }
    var terminal by remember { mutableStateOf<TerminalView?>(null) }
    // What the terminal view last drew, for the composer's checks (HG-VIS);
    // a new connection starts with none, which the native core refuses.
    var drawnViewport by remember(connection) { mutableStateOf<Viewport?>(null) }
    // The pane the composer's draft is for; see composerDestination below.
    var composerPane by rememberSaveable { mutableStateOf<String?>(null) }
    // Reading is local to the live link; the settled tab/pane checkpoint belongs to the host session.
    var chosenReading by remember(connection) { mutableStateOf<ReadingTarget?>(null) }
    var entered by remember(connection) { mutableStateOf(false) }
    var restoreRefused by remember(connection) { mutableStateOf(false) }
    // The pane last read in each tab on this phone, for a choice of the tab (paneForTab).
    val lastRead = remember { mutableStateMapOf<String, String>() }
    // A Terminal tab or workspace choice: the tab whose pane Herdr focuses next becomes the one read here.
    // Per connection: one asked of a lost link never lands, and must not hold navigation after Retry.
    var pendingTab by remember(connection) { mutableStateOf<String?>(null) }
    var createdTab by remember(connection) { mutableStateOf<Connection.CreatedTab?>(null) }
    var createdAtChoice by remember(connection) { mutableIntStateOf(0) }
    // An explicit Terminal from Chat on a pane the desktop isn't on (TerminalOpen.kt): Chat stays on that pane until
    // Herdr's focus lands there. [terminalLate]: the one whose wait ran out; [terminalTitle]: its tab's name as the header says it,
    // while it opens and if it couldn't; [terminalFailed]: the pane it couldn't open, said once with Try again.
    var terminalOpening by remember(connection) { mutableStateOf<TerminalOpening?>(null) }
    var terminalLate by remember { mutableStateOf<TerminalOpening?>(null) }
    // The pane of a new tab whose program the phone is still starting.
    var agentStarting by remember(connection) { mutableStateOf<String?>(null) }
    var terminalTitle by remember { mutableStateOf("") }
    var terminalFailed by remember { mutableStateOf<String?>(null) }
    // The user's choices on this screen (Chat, a pane, tab or workspace): a newer one cancels a pending Terminal.
    var choices by remember { mutableIntStateOf(0) }
    /** Reads [pane] here. Nothing is asked of Herdr. */
    fun readHere(pane: String) {
        val shown = connection.view.value?.takeIf { entered && connection.state.value is Connection.State.Connected } ?: return
        val target = shown.panes.firstOrNull { it.id == pane } ?: return
        choices++
        terminalFailed = null
        chosenReading = ReadingTarget(pane, shown.boot)
        pendingTab = null
        lastRead[target.tab] = pane
    }
    // Raw input: the terminal's keyboard and extra keys take the composer's place.
    var rawKeys by rememberSaveable { mutableStateOf(false) }
    // A K12 notice reads the bottom rows: the full terminal while it shows.
    var receiptNotice by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var composerField by remember { mutableStateOf(false) }
    // The pane-row estimate behind the too-short notice's offers (PaneRows.kt):
    // one terminal row, and what the terminal and the composer share, measured.
    var cellPx by remember { mutableIntStateOf(0) }
    var contentPx by remember { mutableIntStateOf(0) }
    var composerPx by remember { mutableIntStateOf(0) }
    // Per orientation, the space last seen with the keyboard down.
    val openSpace = remember { mutableStateMapOf<Int, SessionSpace>() }
    val orientation = LocalConfiguration.current.orientation
    // Chat or Terminal per pane, and the last one tapped per host session, persisted; Chat is the default where Chat can read the agent.
    val modes = remember { PaneModes.get(context) }
    val modeChoices by modes.choices.collectAsState()
    val sessionModes by modes.sessions.collectAsState()
    val imeVisible = WindowInsets.isImeVisible
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    // Once the keyboard has opened here, the user knows the way in; the hint never comes back (D3-2).
    var typedOnce by remember { mutableStateOf(false) }
    LaunchedEffect(imeVisible) { if (imeVisible) typedOnce = true }
    val node = connection.node
    val sessionKey = SessionKey(node.id, node.session)
    // The node's colour label marks this session: the bar under the tabs, the
    // selected tab, and the terminal cursor. A chosen app accent overrides it.
    val accent = sessionAccent(settings.accent, node.color)
    val scheme = settings.terminalScheme(dark).withCursor(accent)
    // Spelled out rather than produceState, whose lint check misses this assignment.
    var typefaces by remember { mutableStateOf<TerminalTypefaces?>(null) }
    LaunchedEffect(settings.font, fontChanges) { typefaces = app.fonts.typefaces(settings.font) }

    fun reconnect(secrets: Map<String, String>, remember: Boolean = false) {
        focusManager.clearFocus(force = true)
        keyboard?.hide()
        app.reconnect(node, secrets, dark, remember)
    }

    /** Reconnect along the node's route, asking for any unsaved passwords it needs first. */
    fun retry() {
        if (connection.state.value is Connection.State.Connecting) return
        val needed = app.passwordsToAsk(app.nodes.get(node.id) ?: node)
        if (needed.isEmpty()) reconnect(emptyMap()) else askPasswords = needed
    }

    // Set while the passwords dialog collects sign-ins for a job on the host: Herdr's setup or a server start.
    var jobAfterPasswords by remember { mutableStateOf<HostJob?>(null) }
    fun runHostJob(job: HostJob, passwords: Map<String, String> = emptyMap(), remember: Boolean = false) = when (job) {
        HostJob.SetupHerdr -> app.setupHerdr(node, passwords, dark, remember)
        HostJob.StartServer -> app.startServer(node, passwords, dark, remember)
    }
    fun askHostJob(job: HostJob) {
        val needed = app.passwordsToAsk(app.nodes.get(node.id) ?: node)
        if (needed.isEmpty()) {
            runHostJob(job)
        } else {
            jobAfterPasswords = job
            askPasswords = needed
        }
    }

    // Automatic password fallback: a typed rejection of an implicit device
    // key asks for that hop's password once — a saved one retries at once
    // with no dialog. Cancel, or a wrong password, never reopens on its own.
    LaunchedEffect(state) {
        val rejection = state as? Connection.State.AuthRejected ?: return@LaunchedEffect
        val route = app.nodes.route(app.nodes.get(node.id) ?: node).getOrNull() ?: return@LaunchedEffect
        val hop = route.getOrNull(rejection.hop) ?: return@LaunchedEffect
        if (!Routes.fallbackEligible(hop)) return@LaunchedEffect
        // The credential actually carried settles what was rejected.
        if (app.usedPassword(node.id, hop.id)) return@LaunchedEffect
        // One automatic try per hop per attachment; a cancel or wrong
        // password surfaces sign-in again but never loops on its own.
        if (!app.claimPasswordFallback(node.id, hop.id)) return@LaunchedEffect
        if (!app.fallbackWithSavedPassword(node, hop, dark)) {
            askKeyRejectedBy = rejection.host
            askPasswords = listOf(hop)
        }
    }

    LaunchedEffect(scheme, state) { connection.setTheme(scheme.toJson().toString()) }
    LaunchedEffect(typefaces, terminal) { typefaces?.let { terminal?.setTypefaces(it) } }
    LaunchedEffect(settings.fontSize, terminal) { terminal?.fontSizeSp = settings.fontSize }
    KeepScreenOn(settings.keepScreenOn)
    LaunchedEffect(settings.terminalSuggestions, terminal) { terminal?.keyboardSuggestions = settings.terminalSuggestions }
    // While the composer's field has the keyboard, the daemon's pane keeps its size so Send stays allowed;
    LaunchedEffect(composerField, imeVisible, terminal) { terminal?.holdGrid = composerField && imeVisible }
    // An unconfirmed delivery's pane is never resized while the agent takes it (S-4a).
    LaunchedEffect(receiptNotice, terminal) { terminal?.freezeRows = receiptNotice }
    LaunchedEffect(frame) { terminal?.frame = frame }
    LaunchedEffect(connection) {
        connection.events.collect { event ->
            when (event) {
                is Connection.Event.Clipboard -> context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Herdline", event.text))
                is Connection.Event.Bell -> {
                    // Read at the bell, never a stale composition's value; only on this screen, in the foreground, unlocked.
                    val wanted = app.settings.settings.value.vibrateOnBell && app.viewingSession == node.id &&
                        feedbackView.isAttachedToWindow && feedbackView.hasWindowFocus() && !LockGate.isDeviceLocked(context)
                    if (wanted && arrivals.allow(android.os.SystemClock.uptimeMillis())) feedbackView.haptic(Haptic.Armed, always = true)
                }
                is Connection.Event.Problem -> banners = banners.add(AgentNote(coreReasonText(context, event.message), null, NoteKind.Problem, null, ++noteCount))
                // Terminal ids may name other terminals now: what this phone chose by id goes.
                is Connection.Event.CoreRestarted -> {
                    chosenReading = null
                    entered = false
                    lastRead.clear()
                    pendingTab = null
                    terminalOpening = null
                    terminalLate = null
                    terminalFailed = null
                    harnessCard = null
                    chatHint = null
                }
                // The service makes the same decision and posts the system notification instead (BN-1 §2).
                is Connection.Event.Notification -> {
                    val key = AlertKey(node.id, event.pane)
                    val now = System.currentTimeMillis()
                    // Before any switch: a pane notification nothing shows still makes its pane-less copy an echo.
                    app.notifications.echoes.received(key, now)
                    if (event.pane != null) {
                        // Every pane-less banner before now is either this one's echo or past its window.
                        bareBanners.forEach { (id, at) -> if (HerdrEcho.follows(at, now)) banners = banners.dismiss(id) }
                        bareBanners.clear()
                    }
                    val route = routeNote(
                        viewing = app.viewingSession == node.id,
                        locked = LockGate.isDeviceLocked(context),
                        enabled = if (event.attention) settings.notifyAttention else settings.notifyDone,
                    )
                    if (route == NoteSurface.Banner && !app.notifications.echoes.isEcho(key, now)) {
                        val shown = connection.view.value
                        val id = ++noteCount
                        banners = banners.add(
                            AgentNote(
                                // The system notification's words: Herdr's title, and where the pane is.
                                title = readableTitle(event.title) ?: node.title,
                                location = event.pane?.let { pane -> shown?.let { notificationBody(it, pane) } } ?: event.body,
                                kind = if (event.attention) NoteKind.Attention else NoteKind.Finished,
                                pane = event.pane,
                                id = id,
                            ),
                        )
                        if (event.pane == null) bareBanners[id] = now
                    }
                }
            }
        }
    }

    // Collie rows 4 and 5: a loss after the screen was live shows a strip over
    // the last screen; the recovery from one whose strip was shown says
    // "Reconnected" once, and a new loss takes that back.
    var reconnected by remember { mutableStateOf<Job?>(null) }
    // Chat says the loss in its own run line, gone the moment the link is back (B4): no "Reconnected" over its reply.
    val chatOnScreen = remember { mutableStateOf(false) }
    var outage by rememberOutage(
        live = entered && state is Connection.State.Connected,
        onDrop = { reconnected?.cancel() },
        onReconnected = {
            if (!chatOnScreen.value) reconnected = scope.launch { snackbar.showSnackbar(context.getString(R.string.session_reconnected)) }
        },
    )
    // A loss of a live screen: the strip, not the card, which keeps the states that need a decision.
    val lostLive = state is Connection.State.Disconnected && outage.wasLive

    // The composer writes to the viewed pane, each with its own draft; only a
    // delivery in flight keeps it on its pane (see composerPane).
    val drafts = remember { DraftStore.get(context) }
    var composerText by remember(composerPane) {
        mutableStateOf(composerPane?.let { drafts.get(DraftKey(node.id, node.session, it)) }?.blank == false)
    }
    // Files in the composer's draft, for its height forecast (composerMaxPx); the editor reports 0 when it goes.
    var composerFiles by remember { mutableStateOf(0) }
    // Herdr's shared focus: what the desktop and Terminal show.
    val live = state is Connection.State.Connected && view?.boot?.isNotBlank() == true
    val frameFocus = frame?.panes?.firstOrNull { it.focused }?.id
    val desktopPane = frameFocus ?: view?.focusedPane
    // Use the same entry resolver as Hosts; never let an empty new link choose the desktop.
    val checkpoint = app.targets.places.value[sessionKey]
    val entry = if (live && !entered) sessionEntry(view, checkpoint.takeUnless { restoreRefused }, focusPane.takeUnless { restoreRefused }) else null
    val reading = if (entered) readingFor(chosenReading, view?.boot, opened = null, desktop = desktopPane)
        else entry?.let { ReadingTarget(it.id, requireNotNull(view).boot) }
    // The read pane's title while it is there, so S5 can still name it once it has closed.
    var readingTitle by remember { mutableStateOf("") }
    LaunchedEffect(reading?.pane, view) {
        reading?.pane?.takeIf { p -> view?.panes?.any { it.id == p } == true }?.let { readingTitle = view?.paneTitle(it).orEmpty() }
    }
    // Each pane read here keeps its own Chat scroll anchor and follow state (CT-1 §3).
    val chatState = rememberSaveableStateHolder()
    // ...and its own loaded transcript and sends on their way, for this host and daemon boot (C9: a new boot may
    // reuse pane ids). A reconnect to the same boot keeps them: the history stays, read on from where it was,
    // and a send still on its way keeps its bubble through the outage (B4).
    val chatMemory = remember(node.id, node.session) { ChatMemories() }.at(view?.boot)
    val closed = readingClosed(reading, view)
    // The agent session the host confirmed in each pane read or shown here, with the run it was read in
    // (ModeChoice.session). Absent: none confirmed now, which keeps a pane's choice (staleChoices).
    val confirmedSessions = remember(connection) { mutableStateMapOf<String, Pair<String?, String>>() }
    fun sessionOf(pane: String): String? =
        confirmedSessions[pane]?.takeIf { it.first == modeRun(view?.boot) }?.second
    // Hookless OMP panes a Chat tap bound to a proved session, with the boot they were bound in (chatOpens).
    val probeBound = remember(connection) { mutableStateMapOf<String, String>() }
    // A remembered hookless Chat needs a fresh read-only proof; never carry a probe binding to another link.
    val restoreProbe = entry?.id?.takeIf { p -> !restoreRefused && hooklessOmp(view, p) &&
        showsChat(modeChoices, ModeKey(node.id, node.session, p), view?.boot, "omp",
            chatAvailable = true, remembered = sessionModes[sessionKey]) }
    var probeChecked by remember(connection, view?.boot) { mutableStateOf<String?>(null) }
    LaunchedEffect(connection, view?.boot, restoreProbe) {
        val pane = restoreProbe ?: return@LaunchedEffect
        val boot = view?.boot ?: return@LaunchedEffect
        if (probeOutcome(chatMemory.of(pane).identify(connection::transcript, pane)) == ProbeOutcome.Bound) {
            probeBound[pane] = boot
        }
        probeChecked = pane
    }
    for (pane in setOfNotNull(reading?.pane, desktopPane)) {
        key(pane) {
            val run = modeRun(view?.boot)
            val readable = chatReadable(view, pane)
            val agentNow = view?.agentIn(pane)
            // Read again whenever the pane's program, its Chat reason or its agent's state changes.
            LaunchedEffect(connection, run, readable, agentNow?.agent, agentNow?.stateSeq) {
                if (!readable) {
                    confirmedSessions.remove(pane)
                    return@LaunchedEffect
                }
                val path = connection.composerInstance(pane)
                    .getOrNull()?.path?.takeIf { it.isNotBlank() }
                if (path == null) confirmedSessions.remove(pane) else confirmedSessions[pane] = run to path
            }
        }
    }
    /**
     * Whether the selected supported agent's saved mode is Chat, in [stored]. The screen draws from the
     * collected choices; a choice made on it passes [modes]' current ones, so a mode set just before counts.
     */
    fun chatFor(pane: String?, stored: Map<ModeKey, ModeChoice> = modeChoices): Boolean {
        val shown = view ?: return false
        val agent = pane?.let { shown.agentIn(it)?.agent }
        // A desktop panel Chat reads (omp-native) has no terminal: Chat is the only view.
        return pane != null && (chatOnly(shown, pane) || showsChat(
            stored, ModeKey(node.id, node.session, pane), shown.boot, agent,
            chatAvailable = chatOpens(shown, pane, probeBound[pane]), remembered = sessionModes[sessionKey],
            session = sessionOf(pane),
        ))
    }
    val chatPane = reading?.pane?.takeIf { chatOpens(view, it, probeBound[it]) }
    // A choice holds for one daemon run and agent session (or program, where no session is confirmed):
    // a restarted daemon or another confirmed session in a pane forgets it, so a mode never carries
    // over to a replaced process. A view still loading or a shell in between changes nothing.
    val sessionsSeen = confirmedSessions.toMap()
    LaunchedEffect(view, sessionsSeen) {
        val shown = view ?: return@LaunchedEffect
        modes.forget(node.id, node.session, shown.boot, ::sessionOf) { pane -> shown.agentIn(pane)?.agent }
    }
    val chatWanted = chatFor(chatPane)
    // The pane read in Chat: Chat stays on it while its agent does not answer (suspended, say), on the same
    // tab, instead of falling back to the desktop's pane, which can be another tab's (QA 0.6.190).
    var chatHeldPane by remember { mutableStateOf<String?>(null) }
    val heldChat = chatHeld(chatHeldPane, reading?.pane, view, chatWanted)
    val entryChatPending = entry?.chatPending == true || restoreProbe != null && probeChecked != restoreProbe
    val entryReady = live && (restoreRefused || sessionEntryReady(view, entry, chatWanted, entryChatPending, frameFocus))
    LaunchedEffect(connection, entry?.id, entryChatPending, chatWanted, live) {
        if (entered || !live || entry == null || entryChatPending || chatWanted || entryReady || restoreRefused) return@LaunchedEffect
        val title = view?.paneTabTitle(entry.id).orEmpty()
        val boot = view?.boot ?: return@LaunchedEffect
        val landed = restoreTerminal(TERMINAL_LANDING_MS, focus = {
            if (view?.focusedPane == entry.id) true else {
                val reply = connection.awaitRequest("pane.focus", JSONObject().put("pane_id", entry.id), TERMINAL_LANDING_MS)
                reply is RequestReply.Answered && refusal(reply.envelope) == null
            }
        }, landed = snapshotFlow {
            sessionEntryReady(view?.takeIf { it.boot == boot }, entry, chat = false,
                chatPending = false, frameFocus = frame?.panes?.firstOrNull { it.focused }?.id)
        })
        if (!landed) {
            restoreRefused = true
            scope.launch { snackbar.showSnackbar(context.getString(R.string.terminal_open_failed, title)) }
        }
    }
    LaunchedEffect(connection, entryReady, reading, focusPane) {
        if (entered || !entryReady) return@LaunchedEffect
        chosenReading = reading
        entered = true
        if (focusPane != null) onFocusPaneRead()
    }

    // Only presentation survives a handoff. No cached frame/view feeds native checks, navigation or Fit.
    var presented by remember { mutableStateOf<SessionPresentation?>(null) }
    val wideWindow = LocalWindowClass.current == WindowClass.Expanded
    val ready = entered && live || entryReady
    val terminalReady = ready && frameFocus != null && frameFocus == view?.focusedPane
    val retained = presented?.takeIf { saved -> !ready && (view == null || modeRun(saved.view.boot) == modeRun(view?.boot) &&
        view?.panes?.any { pane -> pane.id == saved.pane } == true && (entry == null || entry.id == saved.pane)) }
    val chatMode = retained?.chat ?: if (closed) presented?.chat == true else ready && (chatWanted || heldChat)
    SideEffect {
        chatOnScreen.value = chatMode
        chatHeldPane = nextChatHeld(chatHeldPane, reading?.pane, chatMode && !closed, ready)
    }
    // How this session looked when it last settled (TargetStore.looked): the header, mode switch and key row are
    // drawn from the first frame of a launch or a reconnect from it, so nothing is revealed once the link is up.
    val look = checkpoint?.takeIf { it.title != null && (focusPane == null || focusPane == it.pane) }.takeIf { !ready && retained == null }
    val headerMode = sessionHeaderMode(ready, chatMode, retained?.chat) ?: look?.chat
    val inputReady by rememberUpdatedState(terminalReady && (!chatMode || rawKeys) && agentStarting.let { it == null || it != desktopPane })
    val displayView = retained?.view ?: view.takeIf { ready }
    val displayReading = retained?.takeIf { it.chat }?.pane ?: reading?.pane
    val chatProbed = retained?.probed ?: (chatMode && displayReading?.let { hooklessOmp(view, it) } == true)
    val chatAgentName = displayReading?.let { displayView?.agentIn(it) }?.displayName.orEmpty()
    val chatReadOnly = chatMode && (Harness.of(displayReading?.let { displayView?.agentIn(it)?.agent }.orEmpty()).readOnlyHistory || chatProbed)
    val focusedPane = if (chatMode) displayReading?.takeIf { !closed } else retained?.pane ?: desktopPane.takeIf { ready }
    val viewedPane = focusedPane
    // The key row's image key: the picked file is staged on the host as a Chat attachment is,
    // bound to this pane with no agent, and its path typed at the cursor (docs/attachments.md).
    val stager = remember(connection) { AttachmentStager(connection, context.contentResolver) }
    val attachConsent = remember { AttachConsent.get(context) }
    var uploadConsentAsk by remember { mutableStateOf<Pair<Node, () -> Unit>?>(null) }
    val pickForTerminal = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val pane = focusedPane ?: return@rememberLauncherForActivityResult
        val boot = view?.boot?.takeIf { it.isNotBlank() } ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        val target = Connection.ComposerTarget(node.id, node.session, boot, pane, agent = null)
        scope.launch {
            val progress = launch { snackbar.showSnackbar(context.getString(R.string.terminal_upload_progress), duration = SnackbarDuration.Indefinite) }
            val staged = stager.stage(uri, target) { _, _ -> }
            progress.cancel()
            when (staged) {
                is Staging.Staged -> { typedOnce = true; connection.text(pane, staged.attachment.path + " ") }
                is Staging.Refused -> snackbar.showSnackbar(context.getString(stagingReasonRes(staged.reason)))
            }
        }
    }
    val attachForTerminal = {
        val pick = { pickForTerminal.launch("*/*") }
        if (attachConsent.granted(node)) pick() else uploadConsentAsk = node to pick
    }
    uploadConsentAsk?.let { (asked, pick) ->
        ConfirmDialog(
            title = stringResource(R.string.attach_consent_title, asked.title),
            text = stringResource(R.string.attach_consent_body, asked.title),
            confirm = stringResource(R.string.attach_consent_ok, asked.title),
            onConfirm = { uploadConsentAsk = null; attachConsent.grant(asked); pick() },
            onDismiss = { uploadConsentAsk = null },
        )
    }
    LaunchedEffect(ready, entered, viewedPane, view, chatMode, chatProbed, chatMemory, frameFocus, pendingTab, terminalOpening) {
        val shown = view
        val pane = shown?.panes?.firstOrNull { it.id == viewedPane }
        if (ready && shown != null && pane != null && (chatMode || frameFocus == shown.focusedPane)) {
            lastRead[pane.tab] = pane.id
            presented = SessionPresentation(shown, pane.id, chatMode, chatProbed, chatMemory)
            if (entered && pendingTab == null && terminalOpening == null) {
                app.targets.settled(sessionKey, SessionPlace(shown.boot, pane.tab, pane.id))
                app.targets.looked(
                    sessionKey, pane.id, shown.tabTitle(pane.tab), chatMode, chatPane != null,
                    paneBarShown(false, shown.panesOf(pane.tab).size, wideWindow, chatMode),
                )
                app.targets.viewed(node.id, pane.id)
            }
        }
    }
    // Each viewed pane has its own draft; a delivery in flight keeps the composer on its pane until it settles (HB2).
    val flying by drafts.inFlight.collectAsState()
    val unconfirmed by drafts.unconfirmed.collectAsState()
    LaunchedEffect(ready, viewedPane, flying) {
        if (!ready) return@LaunchedEffect
        composerPane = composerDestination(composerPane, viewedPane, boundFlying = composerPane?.let { DraftKey(node.id, node.session, it) in flying } == true)
    }
    // Panes whose delivery is unconfirmed: their tabs carry the lock (M5).
    val held = remember(unconfirmed, node.id, node.session) { drafts.held(node.id, node.session) }
    // Terminal always uses its own editor; Chat drafts and delivery holds remain pane-bound.
    val composerHidden = !chatMode || chatReadOnly
    // Hidden, the composer measures nothing: no stale height, open space or held grid for the terminal to keep.
    LaunchedEffect(composerHidden, terminal) {
        if (composerHidden) {
            composerPx = 0
            openSpace.clear()
            terminal?.holdHeightPx = 0
        }
    }
    // The pane on screen has been seen: withdraw its notification, on a deep-link
    // arrival, a tab switch and every return to the app (lab.3 D7: resuming onto
    // the pane left its notification posted, since the pane itself never changed).
    LifecycleResumeEffect(viewedPane) {
        viewedPane?.let { app.notifications.clear(node.id, it) }
        onPauseOrDispose { }
    }
    // While this session is resumed its notifications are its banner, not the system's (BN-1 §2).
    LifecycleResumeEffect(node.id) {
        app.viewingSession = node.id
        onPauseOrDispose { if (app.viewingSession == node.id) app.viewingSession = null }
    }
    // A completion of the pane on screen says nothing new, and a question goes once answered (BN-1 §3).
    val blockedPanes = view?.agents?.filter { it.status == AgentStatus.Blocked }?.mapTo(HashSet()) { it.pane }
    val askingInChat = chatPane?.takeIf { chatMode }
    LaunchedEffect(banners, viewedPane, blockedPanes, askingInChat) { banners = banners.settle(viewedPane, blockedPanes, askingInChat) }
    // Rotating closes the banner shown; it doesn't come back (BN-1 §4).
    var bannerOrientation by remember { mutableIntStateOf(orientation) }
    LaunchedEffect(orientation) {
        if (orientation != bannerOrientation) {
            bannerOrientation = orientation
            banners.shown?.let { banners = banners.dismiss(it.id) }
        }
    }

    // The header names what is on screen: in Chat the tab and workspace read here, never the desktop's.
    val tab = focusedPane?.let { p -> displayView?.panes?.firstOrNull { it.id == p }?.tab }
        ?.let { id -> displayView?.tabs?.firstOrNull { it.id == id } }
        ?: displayView?.tab.takeUnless { chatMode }
    val workspace = tab?.workspace?.let { id -> displayView?.workspaces?.firstOrNull { it.id == id } } ?: displayView?.workspace
    val currentProgram = focusedPane?.let { view?.agentIn(it) }?.agent
    LaunchedEffect(focusedPane, tab?.id, currentProgram) {
        if (harnessCard != null && harnessCard != HarnessCardKey(focusedPane, currentProgram)) harnessCard = null
    }
    // herdr-core: an agent pane Chat cannot read shows Terminal; a Chat tap (chooseMode) says why in a compact
    // hint, never by itself. The hint goes on ✕, its action, a pane change, or once the view says Chat reads it.
    val focusedRecord = focusedPane?.let { p -> view?.panes?.firstOrNull { it.id == p } }
    val chatReason = focusedRecord?.chat?.takeIf { isChatAgent(currentProgram) }
    LaunchedEffect(focusedPane, chatReason) {
        if (chatHint != focusedPane || chatReason == null) chatHint = null
    }
    // What the host's Chat integration is, for the OMP pane the hint is on: asked when the hint shows, installed only
    // on its Install tap. Both live with the hint: a pane change, ✕ or a new connection drops the request and its
    // Installing line, and the next hint asks the host afresh, so it never shows a stale or stuck state.
    val setupPane = chatHint?.takeIf {
        it == focusedPane && chatReason == ReasonCode.IDENTITY_UNKNOWN &&
            (currentProgram.equals("omp", ignoreCase = true) || currentProgram.equals("pi", ignoreCase = true))
    }
    // Pi has its own extension discovery: the same install, into its folder.
    val setupPi = currentProgram.equals("pi", ignoreCase = true)
    var chatSetup by remember(connection, setupPane) { mutableStateOf<ChatSetup>(ChatSetup.Unknown) }
    var installAsked by remember(connection, setupPane) { mutableStateOf(false) }
    LaunchedEffect(connection, setupPane, installAsked) {
        setupPane ?: return@LaunchedEffect
        if (installAsked) chatSetup = ChatSetup.Installing
        chatSetup = askChatSetup(install = installAsked) { connection.ompChatIntegration(it, pi = setupPi) }
    }
    fun installChat() {
        installAsked = true
    }
    // The hint's Restart session: the core quits and resumes the pane's agent; a refusal keeps the by-hand steps
    // under its reason. Like the setup state, it lives with the hint.
    var hintRestart by remember(connection, setupPane) { mutableStateOf<HintRestart>(HintRestart.Idle) }
    fun restartForChat() {
        val pane = setupPane ?: return
        if (hintRestart == HintRestart.Running) return
        hintRestart = HintRestart.Running
        scope.launch {
            val done = connection.restartAgent(pane)
            if (done.isSuccess) chatHint = null else hintRestart = HintRestart.Refused(restartReason(done.exceptionOrNull()))
        }
    }
    // An integration the user installed earlier is kept current on its own, once per connection: an OMP started
    // after that loads the new hook, where an old one keeps the fixes out until the user finds the Install tap.
    // Only `outdated`, Herdline's own files: an absent one is never installed without the user's tap.
    LaunchedEffect(connection, live) {
        if (!live || node.backend != Backend.HerdrCore) return@LaunchedEffect
        val status = connection.ompChatIntegration(OmpChatIntegration.Action.Status).getOrNull()
        if (status?.state == OmpChatIntegration.State.Outdated) connection.ompChatIntegration(OmpChatIntegration.Action.Install)
        // The same for Pi's, which is only ever there because the user installed it.
        val piStatus = connection.ompChatIntegration(OmpChatIntegration.Action.Status, pi = true).getOrNull()
        if (piStatus?.state == OmpChatIntegration.State.Outdated) connection.ompChatIntegration(OmpChatIntegration.Action.Install, pi = true)
    }
    // The pane Terminal shows, as herdr-core reports it: no terminal at all, or watched without control.
    val desktopRecord = desktopPane?.let { p -> view?.panes?.firstOrNull { it.id == p } }
    val ternPane = node.backend == Backend.Tern
    val paneUnsupported = unsupportedShown(desktopRecord, chatMode)
    // Opening a core terminal is the user's request to type and size it.
    val paneInteractive = desktopRecord?.interactive.takeIf { paneUnsupported == null }
    // herdr-core sizes a pane only for an interactive viewer. In Chat that is only a Fit tap on the pane read here,
    // held until anything releases it: Chat or the pane left, a pause, the connection or the pane's terminal gone.
    val core = node.backend == Backend.HerdrCore
    var fitPane by remember(connection, view?.boot) { mutableStateOf<String?>(null) }
    val controlPane = coreControlPane(
        chatMode = chatMode,
        closed = closed,
        connected = ready && (chatMode || terminalReady),
        desktopPane = desktopPane,
        // Tern has no terminal.interact hold to take: over its protocol the phone's grid resize sizes the pane
        // and leaving it restores the host's size, so nothing is held here (the CLI fallback keeps the host's size).
        desktopInteractive = paneInteractive.takeIf { !ternPane },
        core = core,
        readPane = focusedPane,
        readInteractive = focusedRecord?.interactive.takeIf { focusedRecord?.unsupported == null },
        fitPane = fitPane,
    )
    val fittedChatPane = controlPane?.takeIf { chatMode && it == chatPane }
    LaunchedEffect(fitPane, controlPane, chatMode) { fitPane = keptFit(chatMode, fitPane, controlPane) }
    if (controlPane != null) {
        LifecycleResumeEffect(connection, controlPane, view?.boot, chatMode) {
            // A resume takes the pane again only where Terminal shows it: a Fit is cleared on pause, never restored.
            if (resumeTakes(chatMode, controlPane, fitPane)) connection.showCoreTerminal(controlPane)
            onPauseOrDispose {
                connection.showCoreTerminal(null)
                fitPane = null
            }
        }
    }
    // Tern reads its screens from the host only while a terminal is on screen.
    if (ternPane && !chatMode && live) {
        LifecycleResumeEffect(connection, view?.boot) {
            connection.setVisible(true)
            onPauseOrDispose { connection.setVisible(false) }
        }
    }
    // Watching takes no typing: the keyboard goes, so nothing typed is silently dropped.
    LaunchedEffect(paneInteractive, paneUnsupported, terminal) {
        if (paneInteractive == false || paneUnsupported != null) {
            terminal?.hideKeyboard()
            rawKeys = false
        }
    }

    val tabs = workspace?.let { displayView?.tabsOf(it.id) }.orEmpty()
    // S2: where the desktop is, said in Chat only when it isn't the pane read here.
    val desktopOther = desktopElsewhere(focusedPane, desktopPane).takeIf { chatMode }
    // One changed set for the strip, the place button and the Tabs sheet's rows, whichever is on screen (SN-2).
    val unseenTabs = rememberUnseenTabs(tabs, tab?.id, node.id, node.session)
    val groups = remember(view) { view?.let(::topology).orEmpty() }
    // Chat has no terminal keyboard: whichever way Chat comes on screen, raw keys and the IME go.
    LaunchedEffect(chatMode) {
        if (chatMode) {
            terminal?.hideKeyboard()
            rawKeys = false
        }
    }
    // While the composer on screen holds a draft, its notice coming and going never resizes the pane (V4-a).
    LaunchedEffect(composerText, composerHidden, rawKeys, chatMode, terminal) {
        terminal?.keepRows = composerText && !composerHidden && !(rawKeys && !chatMode)
    }

    fun choosePane(pane: String) {
        if (!ready) return
        readHere(pane)
        connection.focusPane(pane)
    }

    // The tab swipe, from anywhere below the header but Back's edges and the drawer's band: one peek for Chat,
    // the cards, the bottom bar and the terminal (which hears its own touches and reports here). Its landing
    // also plays for a tab chosen any other way (I2), so it is made before [chooseTab].
    val haptics = rememberHaptics()
    val swipe = rememberTabSwipeState(haptics)
    val shownTab = tab?.id
    // A dead tab or pane closed in one tap (I4): `sent` once the view no longer has it.
    var closedAtOnce by remember(node.id, node.session) { mutableStateOf<String?>(null) }
    // J1's reconnect card: a tap waits on the attempt it started (see the card below).
    var face by remember(node.id, node.session) { mutableStateOf<CardFace>(CardFace.Idle) }
    var cardShakes by remember(node.id, node.session) { mutableIntStateOf(0) }
    fun tapped() { face = cardTapped(state, android.os.SystemClock.elapsedRealtime()) }
    // Sign in opened the password dialog from the card: its Connect is the card's attempt.
    var cardSignIn by remember(node.id, node.session) { mutableStateOf(false) }
    LaunchedEffect(view, closedAtOnce) {
        val gone = closedAtOnce ?: return@LaunchedEffect
        val shown = view ?: return@LaunchedEffect
        if (shown.tabs.none { it.id == gone } && shown.panes.none { it.id == gone }) {
            haptics.sent()
            closedAtOnce = null
        }
    }

    /** A tab choice opens and focuses the exact pane remembered on this phone. */
    fun chooseTab(tab: String) {
        if (!ready) return
        choices++
        val shown = view ?: return
        // Strip tap, drawer pick, TalkBack step, swipe: the tab comes in from the side it sits on (I2).
        swipe.land(landingStep(shown.workspaces.flatMap { shown.tabsOf(it.id) }.map { it.id }, shownTab, tab))
        val pane = paneForTab(shown, tab, lastRead)
        if (pane != null) {
            choosePane(pane)
        } else {
            pendingTab = tab
            connection.focusTab(tab)
        }
    }

    /** A choice of [workspace]: as [chooseTab] for its active tab. */
    fun chooseWorkspace(workspace: String) {
        if (!ready) return
        choices++
        val shown = view ?: return
        val pane = paneForWorkspace(shown, workspace, lastRead)
        if (pane != null) {
            choosePane(pane)
        } else {
            pendingTab = shown.workspaces.firstOrNull { it.id == workspace }?.activeTab
            connection.focusWorkspace(workspace)
        }
    }
    fun stepTab(step: Int) {
        val shown = connection.view.value ?: return
        if (shown.boot != view?.boot) return
        val available = workspace?.id?.let(shown::tabsOf).orEmpty()
        val index = available.indexOfFirst { it.id == tab?.id }
        if (index >= 0) available.getOrNull(index + step)?.let { chooseTab(it.id) }
    }

    /** A header or terminal swipe: the next tab. */
    fun step(by: Int) = stepTab(by)

    // The drawer picked a pane or tab of this host: read it here, as a tap on its row in the old Tabs sheet did.
    LaunchedEffect(request, ready) {
        val asked = request ?: return@LaunchedEffect
        if (!ready) return@LaunchedEffect
        if (asked.tab != null) chooseTab(asked.tab) else choosePane(asked.pane)
        onRequestHandled(asked)
    }
    val navigationTarget = remember(node.id, node.session, view?.boot, workspace?.id, tab?.id, focusedPane, chatMode) { Any() }
    val navigationEnabled = settings.headerGestures && ready && !closed &&
        pendingTab == null && terminalOpening == null
    val tabIndex = tabs.indexOfFirst { it.id == tab?.id }
    swipe.has = { by -> by != 0 && tabIndex >= 0 && tabs.getOrNull(tabIndex + by) != null }
    swipe.onStep = ::step
    val tabSwipes = Modifier.tabSwipe(navigationEnabled, swipe)
    // Since when each tab has been in its status, as this screen saw it: the peek's "Working · 4m".
    var tabClock by remember(node.id, node.session) { mutableStateOf(emptyMap<String, StatusSince>()) }
    LaunchedEffect(tabs) { tabClock = statusClock(tabClock, tabs, android.os.SystemClock.uptimeMillis()) }
    val peekNow = android.os.SystemClock.uptimeMillis()
    val peekHost = app.connections.value.values.map { it.node }.let { hosts -> shortHostLabels(hosts)[node.id] } ?: node.title
    val previousPeek = displayView?.let { tabPeek(it, tabs, tab?.id, -1, peekHost, tabClock, peekNow) }
    val nextPeek = displayView?.let { tabPeek(it, tabs, tab?.id, 1, peekHost, tabClock, peekNow) }
    val othersWorking = othersWorking(tabs, tab?.id)
    // TalkBack's Next tab / Previous tab on the title: the same step, and where it went said aloud.
    val nextWords = tabStepWords(nextPeek, 1, othersWorking)
    val previousWords = tabStepWords(previousPeek, -1, othersWorking)
    val tabActions = if (navigationEnabled) listOf(
        CustomAccessibilityAction(stringResource(R.string.tab_swipe_next)) {
            if (nextPeek != null) step(1)
            @Suppress("DEPRECATION") feedbackView.announceForAccessibility(nextWords)
            true
        },
        CustomAccessibilityAction(stringResource(R.string.tab_swipe_previous)) {
            if (previousPeek != null) step(-1)
            @Suppress("DEPRECATION") feedbackView.announceForAccessibility(previousWords)
            true
        },
    ) else emptyList()
    // A question or approval arriving on the tab on screen: the agent turned to need the person here.
    var askedOn by remember(node.id) { mutableStateOf<Pair<String, AgentStatus>?>(null) }
    LaunchedEffect(tab?.id, tab?.status) {
        val now = tab?.let { it.id to it.status }
        val was = askedOn
        askedOn = now
        if (now != null && was?.first == now.first && was.second != AgentStatus.Blocked && now.second == AgentStatus.Blocked &&
            arrivals.allow(android.os.SystemClock.uptimeMillis())
        ) haptics.armed()
    }

    // A Terminal tab or workspace choice lands where Herdr puts the focus: that pane is then the one read here.
    LaunchedEffect(pendingTab, desktopPane) {
        val wanted = pendingTab ?: return@LaunchedEffect
        val landed = desktopPane?.takeIf { p -> view?.panes?.firstOrNull { it.id == p }?.tab == wanted } ?: return@LaunchedEffect
        pendingTab = null
        readHere(landed)
    }
    // Creation is an explicit navigation choice, including from Chat and every Rails tile.
    // The reply names the destination; a later snapshot makes it available without guessing.
    LaunchedEffect(createdTab, view, choices) {
        val created = createdTab ?: return@LaunchedEffect
        val shown = view ?: return@LaunchedEffect
        if (shown.boot != created.boot || choices != createdAtChoice) {
            createdTab = null
        } else if (shown.panes.any { it.id == created.pane && it.tab == created.tab }) {
            choosePane(created.pane)
            app.targets.visited(node.id, "t:${created.tab}")
            createdTab = null
        }
    }
    /** An explicit Chat or Terminal for [pane]: kept for the pane, and as the mode last tapped in this session. */
    fun showChat(on: Boolean, pane: String? = chatPane) {
        pane ?: return
        val boot = view?.boot ?: return
        val agent = view?.agentIn(pane)?.agent ?: return
        modes.prefer(sessionKey, on)
        modes.set(ModeKey(node.id, node.session, pane), ModeChoice(boot, agent, on, sessionOf(pane)))
    }

    // A later notification/deep link is also a one-shot local reading choice. A notification
    // opens Chat on its pane when the pane has Chat; a pane that is gone is simply not focused.
    LaunchedEffect(connection, entered, focusPane, view?.boot) {
        if (entered && live && focusPane != null) {
            readHere(focusPane)
            val shown = view
            if (focusChat && shown != null && shown.panes.any { it.id == focusPane } && chatOpens(shown, focusPane, probeBound[focusPane])) {
                showChat(true, focusPane)
            }
            onFocusPaneRead()
        }
    }

    /** Terminal on screen for [pane], the desktop's already; with [keyboard], its keyboard too. */
    fun showTerminal(pane: String?, keyboard: Boolean) {
        chatHeldPane = null
        showChat(false, pane)
        if (keyboard) {
            rawKeys = true
            terminal?.showKeyboard()
        }
    }

    // What an explicit Terminal from Chat reads: the live view, the terminal's frame (which can lag the view), this screen's choices.
    // frameFocus was sampled with the current link above.
    fun terminalSeen(timedOut: Boolean) = TerminalSeen(
        node.id,
        node.session,
        live = state is Connection.State.Connected,
        view = view,
        frameFocus = frameFocus,
        reading = reading?.pane,
        chatShown = chatMode,
        choice = choices,
        timedOut = timedOut,
    )

    /**
     * Every explicit Terminal: the mode switch, Chat's Open Terminal and answer and error rows, the
     * composer's Open Terminal and terminal keyboard, the harness card. Terminal shows the desktop's pane,
     * so from Chat it shows at once only when the live view and the frame are both on the pane read here;
     * otherwise Chat stays on it until they are ([TerminalOpening], [terminalStart]), asking Herdr to focus
     * it only when the view is elsewhere. From Terminal, as before.
     */
    fun openTerminal(keyboard: Boolean = false) {
        if (!ready) return
        terminalFailed = null
        // A Chat held on its pane while the agent does not answer opens that pane's terminal, not the desktop's.
        val pane = chatPane ?: reading?.pane?.takeIf { heldChat }
        if (!chatMode || pane == null) {
            terminalOpening = null
            showTerminal(pane, keyboard)
            return
        }
        // A repeat tap while it opens asks nothing more.
        if (terminalOpening?.let { it.pane == pane && it.choice == choices } == true) return
        terminalTitle = view?.paneTabTitle(pane).orEmpty()
        val opening = view?.boot?.let { TerminalOpening(node.id, node.session, it, pane, choices, keyboard) }
        when (opening?.let { terminalStart(it, terminalSeen(timedOut = false)) } ?: TerminalStart.Failed) {
            TerminalStart.Immediate -> {
                terminalOpening = null
                showTerminal(pane, keyboard)
            }
            TerminalStart.AwaitOnly -> terminalOpening = opening
            TerminalStart.FocusAndAwait -> {
                terminalOpening = opening
                connection.focusPane(pane)
            }
            TerminalStart.Failed -> {
                terminalOpening = null
                terminalFailed = pane
            }
        }
    }

    // While it opens Chat says so, for at most TERMINAL_LANDING_MS; the cue goes with the request.
    LaunchedEffect(terminalOpening) {
        val opening = terminalOpening ?: return@LaunchedEffect
        launch {
            delay(TERMINAL_LANDING_MS)
            terminalLate = opening
        }
        snackbar.showSnackbar(context.getString(R.string.terminal_opening, terminalTitle), duration = SnackbarDuration.Indefinite)
    }
    // It lands only when the view and the terminal's frame both put the desktop on its pane, on its run.
    LaunchedEffect(terminalOpening, terminalLate, state, view, frameFocus, reading, chatMode, choices) {
        val opening = terminalOpening ?: return@LaunchedEffect
        when (terminalLanding(opening, terminalSeen(timedOut = terminalLate === opening))) {
            TerminalLanding.Waiting -> Unit
            TerminalLanding.Cancelled -> terminalOpening = null
            TerminalLanding.Failed -> {
                terminalOpening = null
                terminalFailed = opening.pane
            }
            TerminalLanding.Landed -> {
                terminalOpening = null
                showTerminal(opening.pane, opening.keyboard)
            }
        }
    }
    // Couldn't: Chat stays on the pane with its draft; Try again asks once more, for that pane only.
    LaunchedEffect(terminalFailed) {
        val pane = terminalFailed ?: return@LaunchedEffect
        val result = snackbar.showSnackbar(
            context.getString(R.string.terminal_open_failed, terminalTitle),
            actionLabel = context.getString(R.string.try_again),
            withDismissAction = true,
            duration = SnackbarDuration.Long,
        )
        terminalFailed = null
        if (result == SnackbarResult.ActionPerformed && chatPane == pane) openTerminal()
    }

    /**
     * A Chat tap on a hookless OMP: one read that names no session asks the host to prove which one the
     * pane runs. Proved, Chat opens read only and the mode is kept; otherwise the pane stays in Terminal
     * with the reason in the compact hint, and no mode is remembered.
     */
    fun identifyHookless(pane: String) {
        val boot = view?.boot ?: return
        chatHint = pane
        probeHint = pane to R.string.chat_probe_checking
        if (probing != null) return
        probing = pane
        val tap = choices
        val memory = chatMemory
        scope.launch {
            try {
                val outcome = probeOutcome(memory.of(pane).identify(connection::transcript, pane))
                val still = connection.view.value?.takeIf { it.boot == boot }
                if (outcome == ProbeOutcome.Bound && still != null && hooklessOmp(still, pane)) {
                    probeBound[pane] = boot
                    if (chatHint == pane) chatHint = null
                    probeHint = null
                    // Only where nothing else was chosen meanwhile.
                    if (choices == tap) {
                        readHere(pane)
                        showChat(true, pane)
                    }
                } else if (chatHint == pane) {
                    probeHint = pane to (probeHintRes(outcome) ?: R.string.chat_probe_failed)
                }
            } finally {
                probing = null
            }
        }
    }

    /** Chat reads a supported agent; Terminal always types directly in its own editor. Only these taps write a mode. */
    fun chooseMode(chat: Boolean) {
        if (!ready) return
        if (chat) choices++
        // A hookless OMP no session is proved for yet: Chat only once the host proves one; never a remembered Chat before.
        val hookless = focusedPane?.takeIf { chat && !chatMode && hooklessOmp(view, it) && !chatOpens(view, it, probeBound[it]) }
        if (hookless != null) {
            identifyHookless(hookless)
            return
        }
        modes.prefer(sessionKey, chat)
        val desktopAgent = desktopPane?.takeIf { chat && !chatMode && chatPane == null && chatOpens(view, it, probeBound[it]) }
        when {
            desktopAgent != null -> {
                readHere(desktopAgent)
                showChat(true, desktopAgent)
            }
            chat == chatWanted -> Unit
            // herdr-core names why Chat cannot read this agent, in a compact hint with the way to a Chat session.
            chat && chatPane == null && chatReason != null -> chatHint = focusedPane
            chat && chatPane == null -> {
                // Herdr's program name only, never the pane's own label; a repeat tap sets the same card.
                harnessCard = HarnessCardKey(focusedPane, focusedPane?.let { view?.agentIn(it) }?.agent)
            }
            chat -> showChat(true)
            else -> openTerminal()
        }
    }

    /** ☰ opens the drawer at its top; the title's ▾ opens it at this host. */
    fun openDrawer(atHost: Boolean) {
        // Held before the keyboard starts to go, not on the next effect pass.
        terminal?.holdGrid = true
        terminal?.hideKeyboard()
        onMenu(atHost)
    }


    // Terminal wears its scheme's page to the screen edges; Chat wears the app's, so no strip of the
    // terminal page shows under the composer.
    val chromeColor = if (look?.chat ?: chatMode) MaterialTheme.colorScheme.background else Color(0xff000000 or scheme.background)

    BoxWithConstraints(Modifier.fillMaxSize().background(chromeColor)) {
        // Wide windows keep the drawer modal; only the pane toolbar and the centered Chat column change.
        val wide = LocalWindowClass.current == WindowClass.Expanded
        // The session window in pixels, for the pane-row estimate (PaneRows.kt).
        val windowPx = constraints.maxWidth to constraints.maxHeight
        val windowWidth = maxWidth
        // A sideways phone typing: the keyboard leaves about 138 dp, which the status
        // bar, the merged header and the composer used up (lab.6 I2). While it is up,
        // the header and status bar step aside so the transcript or terminal keeps
        // its latest lines; the composer still names the target. Back restores both.
        val short = maxHeight < MergedHeaderHeight
        val typingShort = short && imeVisible
        // Hoisted so the terminal's window key sees the bar come or go (OBS-Z1).
        val paneBar = paneBarShown(typingShort, tab?.let { t -> view?.panesOf(t.id)?.size }, wide, chatMode)
        // Wide Chat: transcript, reply menus and composer share one centered column; Terminal stays full width.
        val chatColumn = if (wide && chatMode) CHAT_COLUMN_DP.dp else null
        val composerColumn = if (chatColumn != null) CHAT_COMPOSER_COLUMN_DP.dp else null
        val hostView = LocalView.current
        DisposableEffect(typingShort, hostView) {
            val window = generateSequence(hostView.context) { (it as? ContextWrapper)?.baseContext }
                .filterIsInstance<Activity>()
                .firstOrNull()
                ?.window
            val bars = window?.let { WindowCompat.getInsetsController(it, hostView) }
            if (typingShort && bars != null) {
                bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                bars.hide(WindowInsetsCompat.Type.statusBars())
            }
            onDispose { if (typingShort) bars?.show(WindowInsetsCompat.Type.statusBars()) }
        }
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                // Sideways and typing, the composer becomes a column beside the content (J2).
                val sessionWidth = windowWidth
                val sideComposer = sideComposerWidthDp(sessionWidth.value, typingShort)?.dp?.takeIf { !composerHidden }
                // The terminal hears the column's height under the header as it is measured, before its own layout.
                SessionColumn(sideComposer, Modifier.fillMaxSize().tabLanding(swipe, tab?.id).background(chromeColor).imePadding(), onRoom = { terminal?.chatRoomPx = it }, column = composerColumn) {
                    // The palette's own container behind the header, lent to the glass controls on it: no hue
                    // laid over it, since most palettes' primaries are teal or green (Catppuccin, Gruvbox, Everforest).
                    val headerColor = MaterialTheme.colorScheme.surfaceContainer
                    // Compose 1.12 needs an important, non-merging header boundary to occlude its gaps too.
                    // isTraversalGroup does not participate in that pass; this adds no label, action or focus stop.
                    @Suppress("DEPRECATION")
                    Box(Modifier.zIndex(1f).semantics { isContainer = true }) {
                        Box(
                            Modifier
                                .matchParentSize()
                                .background(headerColor),
                        )
                            Column(Modifier.statusBarsPadding()) {
                                val up = @Composable { MenuButton(needsYou(), { openDrawer(false) }) }
                                val title = workspace?.let { readableTitle(it.label) } ?: node.title
                                // W10152: the header's line names the node, "lab · 2" when two share a name;
                                // the full qualifier and the workspace (often a path) are spoken, not drawn.
                                val hosts = app.connections.value.values.map { it.node }
                                val hostName = hostLabels(hosts)[node.id] ?: node.title
                                val shownHost = shortHostLabels(hosts)[node.id] ?: node.title
                                val placeWhere = listOf(hostName, title).distinct().joinToString(", ")
                                val trailing = @Composable {
                                    // 4 dp gaps: at 308 dp ←, the place, the chip, the two 40 dp mode glyphs and ⋮ fit one row.
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        if (headerMode != null && displayReading?.let { chatOnly(displayView, it) } != true) {
                                            ModeSwitch(chat = headerMode, chatAvailable = headerMode || chatPane != null || look?.chatOk == true, tappedTo = modeTap, onMode = ::chooseMode)
                                        }
                                        Box {
                                            GlassIconButton(
                                                Icons.Default.MoreVert,
                                                stringResource(R.string.more),
                                                onClick = { menu = true },
                                                modifier = Modifier.testTag("session:more"),
                                            )
                                            SessionMenu(
                                                expanded = menu,
                                                onDismiss = { menu = false },
                                                connection = connection,
                                                workspaceId = workspace?.id,
                                                tabId = tab?.id,
                                                tabLabel = tab?.label,
                                                pane = focusedPane,
                                                split = (tab?.let { t -> view?.panesOf(t.id)?.size } ?: 0) > 1,
                                                wide = wide,
                                                zoomed = tab?.zoomed == true,
                                                settingsFirst = short,
                                                onPrompt = { prompt = it },
                                                onDisconnect = { prompt = Prompt.Disconnect(node.title) },
                                                // The strip can be hidden; the menu keeps a way to retry.
                                                onReconnect = if (lostLive) ::retry else null,
                                                onWorksHere = focusedPane?.let { p -> view?.agentIn(p) }?.let { agent -> { harnessCard = HarnessCardKey(agent.pane, agent.agent) } },
                                            )
                                        }
                                    }
                                }
                                val readingHereLabel = stringResource(R.string.chat_reading_here)
                                val onDesktopLabel = stringResource(R.string.chat_on_desktop)
                                val tabTitle: (Tab) -> String = { t -> displayView?.tabTitle(t.id) ?: readableTitle(t.label) ?: t.number.toString() }
                                // Optional (Settings › Layout › Tab strip): the title and the header swipes switch tabs without it.
                                val tabRow = @Composable {
                                    if (tabs.isNotEmpty()) {
                                        TabRow(
                                            tabs = tabs,
                                            title = tabTitle,
                                            selectedId = tab?.id,
                                            heldPane = { view?.heldPaneOf(it.id, held) },
                                            accent = accent,
                                            backdrop = headerColor,
                                            // In Chat the selection is the tab read here; the desktop's, if another, says so (CT-1).
                                            tabState = { t ->
                                                when {
                                                    !chatMode -> null
                                                    t.id == tab?.id -> readingHereLabel
                                                    desktopOther != null && t.id == view?.panes?.firstOrNull { it.id == desktopOther }?.tab -> onDesktopLabel
                                                    else -> null
                                                }
                                            },
                                            unseen = unseenTabs,
                                            hostOffline = state is Connection.State.Disconnected,
                                            lean = { swipe.lean },
                                            onTab = ::chooseTab,
                                            onRename = { prompt = Prompt.RenameTab(it.id, it.label) },
                                            onClose = { prompt = Prompt.CloseTab(it.id, it.label) },
                                        )
                                    }
                                }
                                // HEADER-COMPACT: the tab on screen, its workspace, n/N and the desktop
                                // marker in one button; a tap is the way to Tabs (and New tab), a long press
                                // the tab's Rename / Close. On a phone it opens the Tabs sheet; wide, it
                                // shows or folds the sidebar, which is the switcher there.
                                val tabName = tab?.let(tabTitle) ?: look?.title ?: title
                                val at = tabs.indexOfFirst { it.id == tab?.id }
                                val heldElsewhere = held.isNotEmpty() && view?.let { v -> tabs.any { it.id != tab?.id && v.heldPaneOf(it.id, held) != null } } == true
                                val changedElsewhere = unseenTabs.any { it != tab?.id }
                                // Wide, the tap shows or hides the sidebar, so say which; settings is collected state, so it follows a toggle.
                                val placeSpokenRes = R.string.session_place_spoken
                                val placeSpoken = buildString {
                                    append(if (at < 0) placeWhere else stringResource(placeSpokenRes, tabName, at + 1, tabs.size, placeWhere))
                                    // S2: the desktop's pane, said whole even where the line cuts it; both named by their tab, as the header shows them.
                                    desktopOther?.let { other ->
                                        append(stringResource(R.string.session_spoken_sentence_joiner))
                                        // SN-1: a desktop tab named as the one read here is told apart by where it is.
                                        val desktopAt = view?.panes?.firstOrNull { it.id == other }
                                        val read = tab?.let { view?.spokenTab(it.id, node.title) }
                                        val there = desktopAt?.let { view?.spokenTab(it.tab, node.title) }
                                        val spoken = if (read != null && there != null) {
                                            desktopSpoken(read, there, sameWorkspace = desktopAt?.workspace == tab?.workspace)
                                        } else {
                                            DesktopSpoken.Named(view?.paneTabTitle(other).orEmpty())
                                        }
                                        append(
                                            when (spoken) {
                                                is DesktopSpoken.Named -> stringResource(R.string.chat_desktop_elsewhere_spoken, tabName, spoken.desktop)
                                                DesktopSpoken.SameTab -> stringResource(R.string.chat_desktop_elsewhere_spoken_same_tab, tabName)
                                                is DesktopSpoken.Numbered ->
                                                    stringResource(R.string.chat_desktop_elsewhere_spoken_numbered, tabName, spoken.desktop, spoken.number, spoken.count)
                                                is DesktopSpoken.InWorkspace ->
                                                    stringResource(R.string.chat_desktop_elsewhere_spoken_workspace, tabName, spoken.desktop, spoken.workspace)
                                                is DesktopSpoken.InWorkspaceNumbered ->
                                                    stringResource(
                                                        R.string.chat_desktop_elsewhere_spoken_workspace_numbered,
                                                        tabName, spoken.desktop, spoken.number, spoken.count,
                                                    )
                                            },
                                        )
                                    }
                                }
                                val placeMarks = listOfNotNull(
                                    stringResource(R.string.other_tabs_changed).takeIf { changedElsewhere },
                                    stringResource(R.string.other_tab_held).takeIf { heldElsewhere },
                                ).joinToString(", ").ifEmpty { null }
                                // The desktop's tab name alone: the monitor glyph beside it says "desktop".
                                val desktopText = desktopOther?.let { view?.paneTabTitle(it) }
                                val headerGestures = Modifier.headerSwipes(
                                    enabled = navigationEnabled,
                                    target = navigationTarget,
                                ) { swipe ->
                                    when (swipe) {
                                        HeaderSwipe.Left, HeaderSwipe.Right -> {
                                            step(if (swipe == HeaderSwipe.Left) 1 else -1)
                                        }
                                        HeaderSwipe.Down -> openDrawer(true)
                                        HeaderSwipe.Up -> {
                                            keyboard?.hide()
                                            terminal?.hideKeyboard()
                                        }
                                    }
                                }
                                val placeMotion = motionAllowed()
                                val place = @Composable { outer: Modifier ->
                                  // B4: "Connecting…" hands over to the tab name in a 150 ms crossfade, not a cut.
                                  androidx.compose.animation.Crossfade(headerMode == null, outer, tween(if (placeMotion) 150 else 0), label = "headerPlace") { connecting ->
                                    val modifier = Modifier.fillMaxWidth()
                                    if (connecting) {
                                        if (state is Connection.State.Connecting || state is Connection.State.Connected) {
                                            Text(stringResource(R.string.connecting), modifier, style = MaterialTheme.typography.titleSmall)
                                        } else {
                                            Spacer(modifier)
                                        }
                                    } else {
                                        PlaceButton(
                                            tabName = tabName,
                                            workspace = shownHost,
                                            marked = changedElsewhere || heldElsewhere,
                                            desktopElsewhere = desktopOther != null,
                                            desktop = desktopText,
                                            state = state,
                                            halo = headerColor,
                                            spoken = placeSpoken,
                                            marks = placeMarks,
                                            chevron = true,
                                            onClick = { openDrawer(true) },
                                            onRename = tab?.let { t -> { prompt = Prompt.RenameTab(t.id, t.label) } },
                                            onClose = tab?.let { t -> { prompt = Prompt.CloseTab(t.id, t.label) } },
                                            modifier = modifier.then(headerGestures).semantics { customActions = tabActions },
                                        )
                                    }
                                  }
                                }
                                if (typingShort) {
                                    // Nothing: the keyboard is up in a short window (see typingShort).
                                } else {
                                    // One row: ☰, the place (tab ▾ over host), what needs you, Chat | Terminal, ⋮.
                                    // 56 dp; 48 in a short window, where the content keeps the height.
                                    Row(
                                        Modifier.fillMaxWidth().height(if (short) 48.dp else 56.dp).padding(horizontal = 6.dp).testTag("session:header"),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        up()
                                        place(Modifier.weight(1f))
                                        trailing()
                                    }
                                    if (settings.showTabStrip) tabRow()
                                }
                                val shown = view
                                if (look?.bar == true && (shown == null || tab == null)) Spacer(Modifier.height(40.dp))
                                if (paneBar && shown != null && tab != null) {
                                    val panes = shown.panesOf(tab.id)
                                    // Phone: a split tab's panes only. Wide: also the pane toolbar, so
                                    // splitting and zooming are reachable from any tab (paneBarShown).
                                    PaneBar(
                                        panes = panes,
                                        view = shown,
                                        focused = focusedPane,
                                        zoomed = tab.zoomed,
                                        accent = accent,
                                        toolbar = wide,
                                        onPane = ::choosePane,
                                        onZoom = { focusedPane?.let(connection::toggleZoom) },
                                        onSplit = { direction -> focusedPane?.let { connection.split(it, direction) } },
                                        onClosePane = { focusedPane?.let { prompt = Prompt.ClosePane(it) } },
                                    )
                                }
                            }
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                    // Nothing in Chat or Terminal draws above this box, under the
                    // tab row and its accent line: overscroll stretch and bubble
                    // shadows would otherwise spill up (lab.7 L3).
                    // The tab swipe listens over all of it: Chat, a card the phone draws for a pane (a desktop mod panel, a
                    // lost, ended or starting terminal) and the banners; the terminal takes its own touches and reports them.
                    Box(Modifier.layoutId(ContentSlot).fillMaxSize().clipToBounds().then(tabSwipes).onSizeChanged { contentPx = it.height }) {
                        var historyBounds by remember(connection, view?.boot, chatPane, chatWanted) { mutableStateOf<Rect?>(null) }
                        // QF-6c, QF9-N: Terminal on a pane Herdr leaves no row of its own, keyboard up or down;
                        // its notice covers the terminal. Not while the keyboard is up for the composer's field.
                        val noRoom = !chatMode && paneHasNoRoom(frame, composerTyping = imeVisible && composerField)
                        // P1 audit: the pane ended, waits (no frame, not started, not held) or takes typing; only the last offers it.
                        val readiness = terminalReadiness(desktopRecord, state is Connection.State.Connected, framed = frame != null)
                        // QF-9: the tap-to-type hint, until the user first opens the keyboard, sends a key or scrolls.
                        // A-26: never under a notice over the terminal (a snackbar, as Chat's refusal, or no-room).
                        val hintWanted = tapHintWanted(
                            chatMode = chatMode,
                            imeVisible = imeVisible,
                            typedOnce = typedOnce,
                            terminalReady = readiness == TerminalReadiness.Ready,
                            noticeOver = snackbar.currentSnackbarData != null || noRoom,
                        )
                        // Its top in the view, null while hidden; reset whenever it is wanted anew.
                        var hintTop by remember(hintWanted) { mutableStateOf<Int?>(null) }
                        // QF9-F: set once a change hid a shown pill, so streamed output never blinks it.
                        var hintHidden by remember(hintWanted) { mutableStateOf(false) }
                        var pillPx by remember { mutableIntStateOf(0) }
                        val tapToType = stringResource(R.string.terminal_tap_to_type)
                        // A reconnect is a new Connection: rebuild the view so its
                        // listener never feeds a closed one.
                        key(connection) {
                            // The window's size, the keyboard as it animates and the pane bar: what may resize the grid.
                            val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
                            val windowKey = sessionWindowKey(windowPx, imeBottom, orientation, paneBar)
                            // Chat's own layout: the pane read and its composer's pane resolved, the keyboard
                            // all the way down and no sheet holding the grid. Its grid goes once from that one.
                            val chatSettled = ready && chatMode && !imeVisible && imeBottom == 0 && 
                                (composerHidden || composerPane != null)
                            // Until the session's view is in, the mode is not known: neither mode's grid goes yet.
                            val terminalShown = ready && !chatMode
                            // The layout already accounts for the composer and IME. Clip only where the history
                            // actually overlaps a system bar or cutout (e.g. beside a landscape composer).
                            val fitViewport = if (fittedChatPane != null) {
                                val density = LocalDensity.current
                                val direction = LocalLayoutDirection.current
                                val insets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
                                val root = hostView.rootView
                                val safe = Rect(
                                    insets.getLeft(density, direction).toFloat(), insets.getTop(density).toFloat(),
                                    (root.width - insets.getRight(density, direction)).toFloat(),
                                    (root.height - insets.getBottom(density)).toFloat(),
                                )
                                historyBounds?.intersect(safe)?.let {
                                    IntSize(it.width.roundToInt().coerceAtLeast(0), it.height.roundToInt().coerceAtLeast(0))
                                } ?: IntSize.Zero
                            } else null
                            AndroidView(
                                // TerminalView fills its canvas with drawColor; unclipped it would paint over the header.
                                // Before the session's mode is known it is laid out but not drawn: a pane that opens in
                                // Chat never shows its terminal on the way in. A retained or remembered look draws it.
                                modifier = Modifier.fillMaxSize().clipToBounds()
                                    .alpha(if (terminalDrawn(ready, retained != null, look?.chat)) 1f else 0f)
                                    .testTag("terminal"),
                                factory = { ctx ->
                                    TerminalView(ctx).also { view ->
                                        view.fontSizeSp = app.settings.settings.value.fontSize
                                        view.held = heldFrame[0]
                                        typefaces?.let(view::setTypefaces)
                                        view.listener = terminalListener(
                                            app,
                                            connection,
                                            view,
                                            ready = { inputReady },
                                            onCell = { cellPx = it },
                                            drew = { drawnViewport = it },
                                            onLatchCleared = { latched = lockedKeys; view.latchedMeta = lockedKeys },
                                            // A tap on a pane in the mirror is a choice on this phone: read there, as Terminal focuses it.
                                            onPaneTapped = { readHere(it) },
                                            onUsed = { typedOnce = true },
                                            zoomed = { zoomNow = it; if (it != null) zoomLast = it },
                                        )
                                        terminal = view
                                    }
                                },
                                update = { view ->
                                    view.latchedMeta = latched
                                    view.onTabSwipe = swipe.takeIf { terminalShown && navigationEnabled }
                                    view.windowKey = windowKey
                                    // Terminal on screen owns Herdr's grid; under Chat one grid goes per visit, Chat's settled one.
                                    view.sharesGrid = terminalShown
                                    view.chatSettled = chatSettled
                                    view.chatFitViewport = fitViewport
                                    view.scheme = scheme
                                    view.frame = frame.takeIf { ready }?.also { heldFrame[0] = it }
                                    view.held = heldFrame[0]
                                    // While the hint is hidden, TalkBack hears it on the terminal instead (QF-9b S2).
                                    view.contentDescription = terminalDescription(hintWanted, hintTop, tapToType)
                                },
                            )
                        }
                        if (hintWanted) {
                            // QF-9b: any change to the frame, the view or the pill hides it at once, so output
                            // never runs under it; it is placed again only after tapHintSettleMs still (QF9-F:
                            // longer once a change has hidden it), over enough blank rows to hold it, and moved
                            // without animation. A change is a change in what is drawn: Herdr resends unchanged
                            // surfaces as new frames (QF9-R).
                            LaunchedEffect(Unit) {
                                snapshotFlow { Triple(frame, drawnViewport, pillPx) }
                                    .distinctUntilChanged { a, b -> sameLook(a.first, b.first) && a.second == b.second && a.third == b.third }
                                    .collectLatest { (shown, drawn, pill) ->
                                        if (hintTop != null) hintHidden = true
                                        hintTop = null
                                        if (shown == null || drawn == null) return@collectLatest
                                        val settle = tapHintSettleMs(hintHidden)
                                        delay(settle)
                                        hintTop = tapHintTop(shown, drawn, pill, settle)
                                    }
                            }
                            val top = hintTop
                            // Fades in once placed; hidden at once, so output never runs under it.
                            val hintAlpha by animateFloatAsState(
                                if (top == null) 0f else 1f,
                                if (top == null || !motionAllowed()) snap() else tween(150),
                                label = "tapHint",
                            )
                            // Across the focused pane's columns only, so it never sits over its border.
                            val span = frame?.let { shown -> drawnViewport?.let { tapHintSpanPx(shown, it) } }
                            // An overlay, so it never changes the terminal's height: the extra keys have no room to
                            // spare. Opaque: a translucent pill let glyphs through and lost
                            // contrast. No input: a tap falls through to the terminal, which opens the keyboard.
                            // Shown, it is plain text, so TalkBack reads it and tests find the tag; no role, so it
                            // is no button. Hidden, it leaves the semantics tree and the terminal says it.
                            Text(
                                tapToType,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .onSizeChanged { pillPx = it.height }
                                    .layout { measurable, constraints ->
                                        val width = span?.let { (it.last - it.first + 1).coerceIn(0, constraints.maxWidth) } ?: constraints.maxWidth
                                        val pill = measurable.measure(constraints.copy(minWidth = 0, maxWidth = width))
                                        val x = (span?.first ?: 0) + (width - pill.width) / 2
                                        layout(pill.width, pill.height) { pill.place(x, top ?: 0) }
                                    }
                                    .alpha(hintAlpha)
                                    .then(if (top == null) Modifier.clearAndSetSemantics {} else Modifier)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .padding(horizontal = 12.dp, vertical = 2.dp)
                                    .testTag("session:tap_to_type"),
                            )
                        }
                        // H2: a pinch shows the size it lands on and the grid that gives, opaque, in the upper third;
                        // it fades in over 100 ms and goes 400 ms after the pinch ends.
                        val zoomPinching = zoomNow != null
                        var zoomVisible by remember { mutableStateOf(false) }
                        LaunchedEffect(zoomPinching) {
                            if (zoomPinching) zoomVisible = true else { delay(400); zoomVisible = false }
                        }
                        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().fillMaxHeight(1f / 3f), contentAlignment = Alignment.Center) {
                            val zoomMotion = motionAllowed()
                            androidx.compose.animation.AnimatedVisibility(
                                zoomVisible,
                                enter = if (zoomMotion) androidx.compose.animation.fadeIn(tween(100)) else EnterTransition.None,
                                exit = if (zoomMotion) fadeOut(tween(150)) else ExitTransition.None,
                            ) {
                                zoomLast?.let { z ->
                                    val spoken = stringResource(R.string.terminal_zoom_spoken, z.sizeSp, z.cols, z.rows)
                                    Text(
                                        stringResource(R.string.terminal_zoom_size, z.sizeSp, z.cols, z.rows),
                                        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                            .padding(horizontal = 16.dp, vertical = 6.dp)
                                            .clearAndSetSemantics { contentDescription = spoken; liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }
                                            .testTag("session:zoom"),
                                    )
                                }
                            }
                        }
                        if (chatMode && closed) {
                            // S5: the pane read here closed; Chat says so and never falls back to the desktop.
                            Text(
                                stringResource(R.string.chat_pane_closed, readingTitle),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.align(Alignment.Center).padding(24.dp).testTag("chat:pane_closed"),
                            )
                        }
                        // QF-6c, QF9-N: a pane Herdr leaves no row of its own (the 2-row landscape grid, or an
                        // unzoomed split that leaves it only its border): say so over the terminal, which shows
                        // only the border. Gone with the first frame that gives the pane a row: zoom, keyboard
                        // down, portrait or a font change.
                        if (noRoom) {
                            PaneNoRoomNotice(
                                offers = shortPaneOffers(
                                    tabZoomed = tab?.zoomed,
                                    landscape = orientation == Configuration.ORIENTATION_LANDSCAPE,
                                    imeVisible = imeVisible,
                                    hideKeyboardReachesSend = true,
                                    portraitReachesSend = imeVisible,
                                ),
                                accent = accent,
                                // Zoom is shared with the desktop: only ever turn it on here, as the composer's.
                                onZoom = { if (tab?.zoomed == false) focusedPane?.let(connection::toggleZoom) },
                                onHideKeyboard = { terminal?.hideKeyboard() },
                                modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
                            )
                        }
                        // The pane Chat last read, kept so the fade-out still draws it after it went away.
                        val chatSurface = displayReading?.takeIf { chatMode && !closed }
                        var shownChatPane by remember { mutableStateOf(chatSurface) }
                        if (chatSurface != null) shownChatPane = chatSurface
                        // A fade only (graphicsLayer alpha): no size, focus or scroll change, and with
                        // animator scale 0 Compose's motion scale makes both ends instant. The first Chat of a
                        // screen appears at once: fading it in would show the terminal beneath on the way in.
                        var chatSeen by remember(connection) { mutableStateOf(false) }
                        if (chatSurface != null) SideEffect { chatSeen = true }
                        androidx.compose.animation.AnimatedVisibility(
                            visible = chatSurface != null,
                            enter = chatEnters(chatSeen),
                            exit = fadeOut(tween(100)),
                        ) {
                            val leaving = transition.targetState != EnterExitState.Visible
                            val shown = shownChatPane
                            if (shown != null) chatState.SaveableStateProvider(shown) {
                                ChatView(
                                    connection,
                                    shown,
                                    accent,
                                    onTerminal = { openTerminal() },
                                    // While it fades out it is a picture of the old view: TalkBack reaches
                                    // Terminal beneath at once, but a tap in the 100 ms fade-out is dropped
                                    // here and never reaches Terminal (a logged limit, review M2a SHOULD 1).
                                    modifier = if (leaving) {
                                        Modifier.clearAndSetSemantics {}.pointerInput(Unit) {
                                            awaitPointerEventScope {
                                                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                            }
                                        }
                                    } else {
                                        Modifier
                                    },
                                    // The tab's readable title (Titles.kt), never a pane ID.
                                    tabTitle = tab?.let { t -> displayView?.tabTitle(t.id) },
                                    dense = typingShort,
                                    memory = retained?.memory ?: chatMemory,
                                    sessionReady = ready && !leaving && shown == chatPane,
                                    columnMax = chatColumn,
                                    footerByEditor = !typingShort && !chatReadOnly,
                                    historyModifier = if (ready && core && !leaving && shown == chatPane) {
                                        Modifier.onGloballyPositioned { historyBounds = it.boundsInWindow() }
                                    } else Modifier
                                )
                            }
                        }
                        if (state is Connection.State.Connecting && !outage.strip) {
                            LinearProgressIndicator(
                                Modifier.fillMaxWidth().height(2.dp).align(Alignment.TopCenter),
                                color = accent,
                                trackColor = Color.Transparent,
                            )
                        }
                        // herdr-core: a pane with no running terminal (a desktop mod panel, a lost or ended
                        // terminal, one the core is still starting) says so, never blank. Only while connected,
                        // and before the outage strip in source order: off the link, Not connected and its
                        // Retry are what the user needs, and the card's tap-eating surface would cover them.
                        // Only once the mode is known: before it, a pane that opens in Chat would flash this card.
                        if (state is Connection.State.Connected && sessionModeKnown(ready, retained != null)) paneUnsupported?.let { reason ->
                            // The ⋮ menu's rule: the pane of a split closes alone, a tab's only pane closes with its tab.
                            val record = desktopRecord
                            val split = record != null && (view?.panes?.count { it.tab == record.tab } ?: 0) > 1
                            // I4: an ended or lost terminal has nothing to lose, so it closes in one tap; a live one asks (P7).
                            val atOnce = closesAtOnce(reason)
                            UnsupportedPaneCard(
                                reason,
                                accent,
                                closeLabel = when {
                                    split && atOnce -> R.string.session_close_pane_now
                                    split -> R.string.session_close_pane
                                    atOnce -> R.string.session_close_tab_now
                                    else -> R.string.session_close_tab
                                },
                                close = record?.let { pane ->
                                    {
                                        when {
                                            atOnce && split -> {
                                                connection.closePane(pane.id)
                                                closedAtOnce = pane.id
                                            }
                                            atOnce -> {
                                                connection.closeTab(pane.tab)
                                                closedAtOnce = pane.tab
                                            }
                                            split -> prompt = Prompt.ClosePane(pane.id)
                                            else -> prompt = Prompt.CloseTab(pane.tab, view?.tabs?.firstOrNull { it.id == pane.tab }?.label.orEmpty())
                                        }
                                    }
                                },
                            )
                        }
                        // The node behind a rejected sign-in, so its password can be asked again.
                        val rejected = (state as? Connection.State.AuthRejected)?.let { rejection ->
                            app.nodes.route(app.nodes.get(node.id) ?: node).getOrNull()?.getOrNull(rejection.hop)
                        }
                        // The strip fades out on reconnect (M2b); its words stay the last ones shown while it goes.
                        val stripSince = outage.since
                        val stripLost = state as? Connection.State.Disconnected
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
                                    stringResource(R.string.outage_cant_reach, node.title)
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
                        // The strip's drawn height, through its fade-out, and 0 once it has left: an agent
                        // banner starts under it (M2b-1). The Box stays composed so it reports that 0.
                        var outagePx by remember { mutableIntStateOf(0) }
                        Box(Modifier.align(Alignment.TopCenter).onSizeChanged { outagePx = it.height }) {
                            androidx.compose.animation.AnimatedVisibility(
                                visible = stripShown,
                                enter = if (motionAllowed()) androidx.compose.animation.fadeIn(tween(150)) else EnterTransition.None,
                                exit = if (motionAllowed()) fadeOut(tween(150)) else ExitTransition.None,
                            ) {
                                (stripNow ?: stripLast)?.let { words ->
                                    OutageStrip(
                                        title = words.title,
                                        detail = words.detail,
                                        reason = words.reason,
                                        retrying = words.retrying,
                                        onRetry = ::retry,
                                        onDismiss = { outage = outage.dismiss() },
                                        tag = "session:outage",
                                    )
                                }
                            }
                        }
                        val hostEmpty = state is Connection.State.Connected && view?.let { it.panes.isEmpty() && it.workspaces.isEmpty() } == true
                        // A live terminal not yet drawn or held by this phone says it waits, and offers no typing.
                        if (!chatMode && !noRoom && paneUnsupported == null && view != null && !hostEmpty &&
                            state is Connection.State.Connected && readiness == TerminalReadiness.Waiting
                        ) {
                            TerminalWaitingPill()
                        }
                        // Nothing runs on the host yet (a server just started): say so and offer the first session.
                        if (hostEmpty) {
                            EmptyHost(accent) { prompt = Prompt.NewWorkspace(null) }
                        }
                        if (!lostLive) {
                            // J1: a tap on the card waits on the attempt it started, then dissolves (`sent`) or shakes (`failed`).
                            LaunchedEffect(state, face) {
                                val step = cardStep(face, state, android.os.SystemClock.elapsedRealtime())
                                when (step.cue) {
                                    CardCue.Dissolve -> haptics.sent()
                                    CardCue.Shake -> {
                                        haptics.failed()
                                        cardShakes++
                                    }
                                    null -> Unit
                                }
                                face = step.face
                                // No state may come to end a wait: past CARD_WAIT_MS the card follows the state again.
                                if (step.face is CardFace.Waiting) {
                                    delay(CARD_WAIT_MS + 1)
                                    face = cardStep(step.face, state, android.os.SystemClock.elapsedRealtime()).face
                                }
                            }
                            val drawn = cardState(face, state)
                            val lastDrawn = remember(node.id, node.session) { mutableStateOf<Connection.State?>(drawn) }
                            if (drawn != null) androidx.compose.runtime.SideEffect { lastDrawn.value = drawn }
                            val cardMotion = motionAllowed()
                            // A password host signs in with its saved password, which never enters the
                            // attempt's secrets: its rejection is the password's even when none was typed.
                            val passwordUsed = rejected != null && (rejected.auth == AuthMethod.Password || app.usedPassword(node.id, rejected.id))
                            androidx.compose.animation.AnimatedVisibility(
                                visible = drawn != null,
                                enter = androidx.compose.animation.EnterTransition.None,
                                exit = if (cardMotion && face == CardFace.Dissolving) {
                                    androidx.compose.animation.fadeOut(tween(150)) + androidx.compose.animation.scaleOut(tween(150), targetScale = 1.02f)
                                } else {
                                    androidx.compose.animation.ExitTransition.None
                                },
                            ) {
                                val cardOn = drawn ?: lastDrawn.value ?: return@AnimatedVisibility
                                StateCard(
                                    state = cardOn,
                                    accent = accent,
                                    passwordUsed = passwordUsed,
                                    signIn = rejected != null && (Routes.fallbackEligible(rejected) || passwordUsed),
                                    onRetry = {
                                        tapped()
                                        retry()
                                    },
                                    onSignIn = {
                                        rejected?.let {
                                            // The attempt starts with the dialog's Connect, not this tap: a cancel leaves the card as it was.
                                            cardSignIn = true
                                            askKeyRejectedBy = (state as? Connection.State.AuthRejected)?.host?.takeUnless { passwordUsed }
                                            askPasswords = listOf(it)
                                        }
                                    },
                                    onTrust = { trusted ->
                                        tapped()
                                        app.nodes.trust(trusted.host, trusted.fingerprint)
                                        retry()
                                    },
                                    onHostJob = ::askHostJob,
                                    backend = node.backend,
                                    onLeave = { onMenu(false) },
                                    waiting = face is CardFace.Waiting,
                                    shakes = cardShakes,
                                )
                            }
                        }
                        // Over the terminal's top edge, under the tab row: an overlay that never resizes the grid (BN-1).
                        val note = banners.settle(viewedPane, blockedPanes, askingInChat).shown
                        val notePane = note?.pane?.takeIf { pane -> view?.panes?.any { it.id == pane } == true }
                        // First in source order, so a banner draws over the card.
                        val cardTab = tab?.let { view?.tabTitle(it.id) }.orEmpty()
                        // A lost or ended terminal's own card says what is wrong; "Terminal works fully" over it would not.
                        val terminalDead = paneUnsupported == ReasonCode.TERMINAL_LOST || paneUnsupported == ReasonCode.TERMINAL_FINISHED
                        harnessCard?.takeIf { !terminalDead }?.let { card ->
                            // Keyed, so a new card is announced afresh and the one kept under the keyboard is not.
                            key(card) {
                                HarnessCardSlot(
                                    card.program,
                                    cardTab,
                                    keyboardUp = imeVisible,
                                    live = state is Connection.State.Connected,
                                    agentHere = card.pane?.let { view?.agentIn(it) } != null,
                                    onTerminal = { harnessCard = null; openTerminal() },
                                    onClose = { harnessCard = null },
                                    runtime = rememberHarnessRuntime(connection, chatMemory, card.pane),
                                )
                            }
                        }
                        chatHint?.takeIf { it == focusedPane }?.let {
                            chatReason?.let { reason ->
                                // A hookless OMP's line, while its pane is the one shown: checking, or why it stays here.
                                val probed = probeHint?.takeIf { it.first == focusedPane && hooklessOmp(view, it.first) }
                                val content = probed?.let { ChatHintContent(it.second, null, null) }
                                    ?: chatHintContent(reason, currentProgram.equals("omp", ignoreCase = true), chatSetup, pi = setupPi, restart = hintRestart)
                                val target = workspace?.id
                                ChatHint(
                                    content = content.takeIf { it.action != ChatHintAction.NewTab || target != null } ?: content.copy(action = null),
                                    onAction = { action ->
                                        when (action) {
                                            ChatHintAction.NewTab -> target?.let { id -> chatHint = null; prompt = Prompt.NewTab(id, kind = HERDLINE_OMP) }
                                            ChatHintAction.Install -> installChat()
                                            ChatHintAction.Restart -> restartForChat()
                                        }
                                    },
                                    onClose = { chatHint = null },
                                )
                            }
                        }
                        AgentBannerSlot(
                            note,
                            openable = notePane != null && notePane != viewedPane,
                            openLabel = notePane?.let { view?.paneTitle(it) },
                            onOpen = { pane ->
                                // Exactly that pane, if it is still there when Open is tapped.
                                val there = connection.view.value?.panes?.any { it.id == pane } == true
                                if (there) choosePane(pane)
                                there
                            },
                            onDismiss = { id -> banners = banners.dismiss(id) },
                            below = with(LocalDensity.current) { outagePx.toDp() },
                        )
                        TabPeekLayer(swipe, previousPeek, nextPeek, othersWorking)
                        GlassSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
                    }
                    if (!chatMode) {
                        // Direct terminal input and autocomplete keys, never a Chat field.
                        Column(Modifier.navigationBarsPadding()) {
                            // Keys only where they go in: never under a watched or terminal-less herdr-core pane.
                            // Kept from the first frame of a launch or reconnect from how the last one looked (look): the
                            // grid is laid out once under the same chrome, and the keys never arrive late. Held back until live.
                            val keysComing = (retained?.chat ?: look?.chat) == false && state.let { it is Connection.State.Connecting || it is Connection.State.Connected || it is Connection.State.Disconnected }
                            if ((terminalReady || keysComing) && settings.showExtraKeys && paneInteractive != false && paneUnsupported == null) {
                              Box {
                                ExtraKeysRow(
                                    keys = remember(settings.extraKeys) { extraKeysFrom(settings.extraKeys) },
                                    latched = latched,
                                    locked = lockedKeys,
                                    keyboardShown = imeVisible,
                                    onToggleKeyboard = { if (imeVisible) terminal?.hideKeyboard() else { rawKeys = true; terminal?.showKeyboard() } },
                                    // H6: one thumb back to Chat, exactly as the header's Chat segment.
                                    onChat = if (chatPane != null) { { modeTap.value = true; chooseMode(true) } } else null,
                                    onLatch = { now, lock -> latched = now; lockedKeys = lock; terminal?.latchedMeta = now },
                                    onKey = { code, repeat -> terminal?.sendKey(code, 0, 0, repeat) },
                                    onText = { typedOnce = true; terminal?.sendText(it) },
                                    compact = LocalCompact.current,
                                    rowsOf = extraKeyRowCount(
                                        landscape = orientation == Configuration.ORIENTATION_LANDSCAPE,
                                        imeVisible = imeVisible,
                                        windowHeightDp = LocalConfiguration.current.screenHeightDp,
                                    ),
                                    onAttach = attachForTerminal,
                                    modifier = if (terminalReady) Modifier else Modifier.alpha(0.5f),
                                )
                                if (!terminalReady) {
                                    // Not live yet: dimmed, and a press goes nowhere rather than to a terminal that is not there.
                                    Box(
                                        Modifier.matchParentSize().clearAndSetSemantics {}.pointerInput(Unit) {
                                            awaitPointerEventScope {
                                                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                            }
                                        },
                                    )
                                }
                              }
                            }
                        }
                    } else if (chatReadOnly) {
                        ReadOnlyFooter(
                            chatAgentName, accent,
                            controlReason(reading?.pane?.let { view?.agentIn(it)?.agent }, HarnessKey.Send, R.string.control_send_unavailable).takeUnless { chatProbed },
                            subline = if (chatProbed) stringResource(R.string.chat_probe_subline) else null,
                        )
                    } else {
                        val density = LocalDensity.current
                        // Beside the content, the composer takes none of its height.
                        val now = SessionSpace(windowPx.first, windowPx.second, if (sideComposer != null) contentPx else contentPx + composerPx)
                        LaunchedEffect(now, imeVisible, orientation) {
                            if (!imeVisible && contentPx > 0 && composerPx > 0) openSpace[orientation] = now
                        }
                        // Beside the side composer the held grid keeps the rows of the whole column, not
                        // the stacked layout's, whose composer grows with the font (S-4a, PaneRows.kt).
                        val sideHold = sideHoldPx(
                            side = sideComposer != null,
                            open = openSpace[orientation],
                            windowWidthPx = windowPx.first,
                            windowHeightPx = windowPx.second,
                            navBarPx = WindowInsets.navigationBars.getBottom(density),
                        )
                        LaunchedEffect(sideHold, terminal) { terminal?.holdHeightPx = sideHold ?: 0 }
                        val reach = shortPaneReach(
                            paneRows = composerPane?.let { p -> frame?.panes?.firstOrNull { it.id == p }?.rect?.height },
                            gridRows = frame?.rows ?: 0,
                            cellPx = cellPx,
                            landscape = orientation == Configuration.ORIENTATION_LANDSCAPE,
                            imeVisible = imeVisible,
                            open = openSpace[orientation],
                            now = now,
                            // Font scale grows the composer's text; never below the dp budget. A draft
                            // with files adds the chip row (ComposerFit.Regular.chips).
                            composerMaxPx = with(density) {
                                (ComposerFit.Regular.heightDp(ComposerFit.Regular.maxLines, notice = true, attachments = composerFiles) * fontScale.coerceAtLeast(1f)).dp.roundToPx()
                            } + WindowInsets.navigationBars.getBottom(density),
                            portraitExtraPx = with(density) { PORTRAIT_CHROME_EXTRA_DP.dp.roundToPx() },
                            sideHeld = sideHold != null,
                        )
                        Composer(
                            connection = connection,
                            pane = composerPane ?: viewedPane,
                            view = view.takeIf { ready },
                            frame = frame.takeIf { ready },
                            presentation = displayView,
                            sessionReady = ready,
                            accent = accent,
                            onRetarget = { composerPane = it },
                            onHasText = { composerText = it },
                            onAttachments = { composerFiles = it },
                            onFieldFocus = { composerField = it },
                            onTerminalKeyboard = { openTerminal(keyboard = true) },
                            onOpenTerminal = {
                                if (!inputReady && !chatMode) return@Composer
                                // From Terminal, as before; from Chat, openTerminal brings the desktop to the pane read here first.
                                if (!chatMode) composerPane?.takeIf { it != focusedPane }?.let(connection::focusPane)
                                openTerminal()
                            },
                            onFitPane = { p ->
                                if (!ready) return@Composer
                                // Herdr sizes the pane for the client that focuses it; herdr-core only for one
                                // that holds it interactively, which this tap asks for while Chat reads it.
                                connection.focusPane(p)
                                fitAfterTap(core, p)?.let { fitPane = it }
                            },
                            // In Chat the pane read here, also once it has closed (S5): the draft never drifts to the desktop's.
                            reading = displayReading?.takeIf { chatMode },
                            // The memory Chat reads through, so a send shows there at once.
                            outbox = (retained?.memory ?: chatMemory).takeIf { chatMode },
                            onOpenPane = { if (ready) choosePane(it) },
                            onShowShared = { if (ready) connection.focusPane(it) },
                            onZoom = {
                                if (!ready) return@Composer
                                val target = composerPane
                                val targetTab = target?.let { p -> view?.panes?.firstOrNull { it.id == p } }?.let { p -> view?.tabs?.firstOrNull { it.id == p.tab } }
                                // Zoom is shared with the desktop: only ever turn it on here, never toggle it off by surprise.
                                if (target != null && targetTab?.zoomed == false) connection.toggleZoom(target)
                            },
                            modifier = tabSwipes.onSizeChanged { composerPx = it.height }.navigationBarsPadding(),
                            hideKeyboardReachesSend = reach.hideKeyboard,
                            portraitReachesSend = reach.portrait,
                            side = sideComposer != null,
                            onReceiptNotice = { receiptNotice = it },
                            // The grid in force at the tap, before the delivery changes the layout (HG-1, S-4a-r).
                            onDeliveryStart = { terminal?.freezeAt() },
                            viewport = drawnViewport.takeIf { ready },
                            // Read at the tap, right after onDeliveryStart, from the view itself.
                            captureViewport = { terminal?.viewport().takeIf { ready } },
                            beforeInput = if (!typingShort && !closed) {
                                { displayReading?.let { ChatSessionFooter(connection, it, retained?.memory ?: chatMemory, chatColors(accent)) } }
                            } else null,
                        )
                    }
                }
            }
        }
    }

    prompt?.let { current ->
        PromptDialog(
            current, connection,
            onDisconnect = { app.disconnect(node.id); onLeave() },
            outlives = scope,
            onCreated = { created, kind ->
                choices++
                terminalOpening = null
                createdTab = created
                createdAtChoice = choices
                if (kind != null) scope.launch {
                    // Until the program runs, the new tab says so and takes no keys: typing would mix with its command.
                    agentStarting = created.pane
                    val notice = launch {
                        snackbar.showSnackbar(context.getString(R.string.agent_starting), duration = SnackbarDuration.Indefinite)
                    }
                    val result = connection.startAgent(created, kind)
                    notice.cancel()
                    if (agentStarting == created.pane) agentStarting = null
                    result.onFailure { error ->
                        haptics.failed()
                        snackbar.showSnackbar(startFailureText(context, error), duration = SnackbarDuration.Long)
                    }
                }
            },
            onDone = { prompt = null },
        )
    }
    askPasswords?.let { hops ->
        PasswordsDialog(
            hops = hops,
            reason = askKeyRejectedBy?.let { stringResource(R.string.key_rejected_fallback_text, it) },
            onConnect = { secrets, remember ->
                if (cardSignIn) tapped()
                cardSignIn = false
                askPasswords = null
                askKeyRejectedBy = null
                val job = jobAfterPasswords
                if (job != null) runHostJob(job, secrets, remember) else reconnect(secrets, remember)
                jobAfterPasswords = null
            },
            onDismiss = {
                cardSignIn = false
                askPasswords = null
                askKeyRejectedBy = null
                jobAfterPasswords = null
            },
        )
    }
}

/**
 * I4: a pane whose terminal ended or was lost closes in one tap, its tab with it when it is the only one:
 * nothing runs there, so nothing can be lost. Every other reason (a desktop-only panel, one still
 * starting) keeps the confirmation.
 */
internal fun closesAtOnce(reason: String): Boolean = reason == ReasonCode.TERMINAL_FINISHED || reason == ReasonCode.TERMINAL_LOST
