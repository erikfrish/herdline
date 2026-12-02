/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline.ui.session

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import io.github.erikfrish.herdline.core.AttachmentStager
import io.github.erikfrish.herdline.core.Staging
import io.github.erikfrish.herdline.data.AttachConsent
import io.github.erikfrish.herdline.ui.components.ConfirmDialog
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import io.github.erikfrish.herdline.ui.components.glide
import io.github.erikfrish.herdline.ui.components.motionSpec
import kotlinx.coroutines.coroutineScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.zIndex
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.isContainer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.startAgent
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.OmpChatIntegration
import io.github.erikfrish.herdline.core.ompChatIntegration
import io.github.erikfrish.herdline.core.isChatAgent
import io.github.erikfrish.herdline.core.Pane
import io.github.erikfrish.herdline.core.RenderFrame
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Native
import io.github.erikfrish.herdline.core.ReasonCode
import io.github.erikfrish.herdline.core.Routes
import io.github.erikfrish.herdline.core.RequestReply
import io.github.erikfrish.herdline.core.refusal
import org.json.JSONObject
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import io.github.erikfrish.herdline.core.Tab
import io.github.erikfrish.herdline.core.Viewport
import io.github.erikfrish.herdline.core.readableTitle
import io.github.erikfrish.herdline.data.AuthMethod
import io.github.erikfrish.herdline.core.Harness
import io.github.erikfrish.herdline.core.HarnessKey
import io.github.erikfrish.herdline.data.SheetSection
import io.github.erikfrish.herdline.data.SheetSections
import io.github.erikfrish.herdline.data.TabsView
import io.github.erikfrish.herdline.ui.inbox.hostLabels
import io.github.erikfrish.herdline.data.DraftKey
import io.github.erikfrish.herdline.data.ModeChoice
import io.github.erikfrish.herdline.data.DraftStore
import io.github.erikfrish.herdline.data.composerDestination
import io.github.erikfrish.herdline.data.ModeKey
import io.github.erikfrish.herdline.data.PaneModes
import io.github.erikfrish.herdline.data.SessionKey
import io.github.erikfrish.herdline.data.SessionPlace
import io.github.erikfrish.herdline.data.modeRun
import io.github.erikfrish.herdline.data.showsChat
import io.github.erikfrish.herdline.data.Backend
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.service.AgentNotifications
import io.github.erikfrish.herdline.service.AlertKey
import io.github.erikfrish.herdline.service.HerdrEcho
import io.github.erikfrish.herdline.service.MonitorKey
import io.github.erikfrish.herdline.service.LockGate
import io.github.erikfrish.herdline.service.NoteSurface
import io.github.erikfrish.herdline.service.routeNote
import io.github.erikfrish.herdline.ui.chat.ChatMemories
import io.github.erikfrish.herdline.ui.chat.ChatView
import io.github.erikfrish.herdline.ui.chat.ChatSessionFooter
import io.github.erikfrish.herdline.ui.chat.rememberHarnessRuntime
import io.github.erikfrish.herdline.ui.chat.ChatType
import io.github.erikfrish.herdline.ui.chat.chatColors
import io.github.erikfrish.herdline.ui.LocalWindowClass
import io.github.erikfrish.herdline.ui.sessionSidebar
import io.github.erikfrish.herdline.ui.sideComposerWidthDp
import io.github.erikfrish.herdline.ui.components.PasswordsDialog
import io.github.erikfrish.herdline.ui.components.ConnectionGlyph
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.components.ChatIcon
import io.github.erikfrish.herdline.ui.components.TerminalIcon
import io.github.erikfrish.herdline.ui.components.SplitDownIcon
import io.github.erikfrish.herdline.ui.components.SplitRightIcon
import io.github.erikfrish.herdline.ui.glass.GlassButton
import io.github.erikfrish.herdline.ui.glass.menuColor
import io.github.erikfrish.herdline.ui.glass.GlassIconButton
import io.github.erikfrish.herdline.ui.glass.GlassMenu
import io.github.erikfrish.herdline.ui.glass.GlassSnackbarHost
import io.github.erikfrish.herdline.ui.glass.GroupShape
import io.github.erikfrish.herdline.ui.glass.IconBadge
import androidx.compose.ui.draw.shadow
import io.github.erikfrish.herdline.ui.terminal.extraKeysFrom
import io.github.erikfrish.herdline.ui.terminal.ExtraKeysRow
import io.github.erikfrish.herdline.ui.terminal.TerminalTypefaces
import io.github.erikfrish.herdline.ui.terminal.TerminalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import io.github.erikfrish.herdline.ui.theme.LocalCompact
import io.github.erikfrish.herdline.ui.theme.sessionAccent
import io.github.erikfrish.herdline.ui.theme.terminalScheme
import io.github.erikfrish.herdline.ui.theme.color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.layout
import io.github.erikfrish.herdline.ui.terminal.TAP_HINT_SETTLE_MS
import io.github.erikfrish.herdline.ui.terminal.sameLook
import io.github.erikfrish.herdline.ui.terminal.tapHintSettleMs
import io.github.erikfrish.herdline.ui.terminal.tapHintSpanPx
import io.github.erikfrish.herdline.ui.terminal.tapHintTop
import io.github.erikfrish.herdline.ui.terminal.tapHintWanted
import io.github.erikfrish.herdline.ui.terminal.terminalDescription
import io.github.erikfrish.herdline.ui.terminal.TerminalReadiness
import io.github.erikfrish.herdline.ui.terminal.terminalReadiness

/** Below this window height (a phone held sideways) the header and tab row share one 48 dp row. */
private val MergedHeaderHeight: Dp = 480.dp
/** The widest the place button gets in that merged row, so the tab strip keeps the rest. */
private val MergedPlaceWidth: Dp = 220.dp
/** Narrower than this, the place button's second line leaves out the workspace (TalkBack keeps it). */
private val PlaceNarrow: Dp = 96.dp
/** The least the place button keeps in the one-row header: one 48 dp target, never collapsed by what follows it. */
private val PlaceMin: Dp = 48.dp
/** The header's fixed share beside the place and Chat | Terminal: its 6 dp side padding twice, ← and ⋮ at 48 dp each. */
private val HeaderFixed: Dp = 12.dp + 48.dp * 2

/** How the phone header lays out Chat | Terminal: as [glyphs] or words, and [wrapped] onto a second row. */
internal data class HeaderFit(val glyphs: Boolean, val wrapped: Boolean)

/**
 * The one-row header's choice (SESSION-HDR-308, SESSION-HDR-WRAP) for a header [width] wide, with
 * Chat | Terminal [modeWords] wide in words and the need-you [chip] at its own width (null: no chip).
 * Words with 4 dp gaps while they leave the place [PlaceNarrow]; else glyphs with 1 dp gaps, which
 * without the chip always stay on one row (the place keeps its 48 dp floor). With the chip, one row
 * only while the place keeps [PlaceNarrow] and the chip its whole count; else the chip, Chat | Terminal
 * and ⋮ move to a second row under ← and the place, in words if they fit there, else as glyphs.
 * At a larger [fontScale] the place needs as much more room before words win, so the tab's name
 * is not cut to a few letters beside Chat | Terminal.
 */
internal fun headerFit(width: Dp, modeWords: Dp, chip: Dp?, fontScale: Float = 1f): HeaderFit {
    val chipWidth = chip?.coerceAtLeast(48.dp)
    val placeNarrow = PlaceNarrow * fontScale.coerceAtLeast(1f)
    if (width - HeaderFixed - 4.dp * 3 - (chipWidth?.plus(4.dp) ?: 0.dp) - modeWords >= placeNarrow) return HeaderFit(glyphs = false, wrapped = false)
    if (chipWidth == null || width - HeaderFixed - 1.dp * 4 - chipWidth - 48.dp * 2 >= PlaceNarrow) return HeaderFit(glyphs = true, wrapped = false)
    return HeaderFit(glyphs = chipWidth + 4.dp + modeWords + 4.dp + 48.dp > width - 12.dp, wrapped = true)
}

/** What a confirmation or text dialog is for. */
internal sealed interface Prompt {
    /** [kind]: the program the form starts on, when this host offers it. */
    data class NewTab(val workspaceId: String, val kind: String? = null) : Prompt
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
    onFocusPaneRead: () -> Unit,
    dark: Boolean,
    onLeave: () -> Unit,
    /** Opens Settings above the session, from the session menu; Back returns here. */
    onSettings: () -> Unit,
) {
    val context = LocalContext.current
    // The bell's feedback goes through the screen's root view, so Chat and Terminal both feel it.
    val feedbackView = LocalView.current
    val settings by app.settings.settings.collectAsState()
    val fontChanges by app.fonts.changes.collectAsState()
    val state by key(connection) { connection.state.collectAsState() }
    val view by key(connection) { connection.view.collectAsState() }
    val frame by key(connection) { connection.frame.collectAsState() }
    var switcherOpen by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(SwitcherFilter.All) }
    val pins by app.targets.pins.collectAsState()
    val recent by app.targets.recent.collectAsState()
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
    var menu by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf<Prompt?>(null) }
    // The agent pane whose pin sheet is open.
    var pinFor by remember { mutableStateOf<String?>(null) }
    val pinOrUnpin: (String) -> Unit = { pane ->
        val nodeId = connection.node.id
        if (app.monitor.isMonitored(nodeId, pane)) {
            app.monitor.unpin(setOf(MonitorKey(nodeId, pane)))
        } else {
            switcherOpen = false
            pinFor = pane
        }
    }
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
    val monitored by app.monitor.monitored.collectAsState()
    val node = connection.node
    val sessionKey = SessionKey(node.id, node.session)
    // The Tabs overview's chosen workspace (TB1 §4): kept across closing the sheet, Grid ⇄ List and rotation.
    var tabsScope by rememberSaveable(node.id, node.session) { mutableStateOf<String?>(null) }
    // Rails' two scroll axes (F2 §5), the same way: never keyed by the view, a status or the view mode.
    val railsScroll = rememberSaveable(node.id, node.session, saver = RailsScroll.Saver) { RailsScroll() }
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

    // Set while the passwords dialog collects sign-ins for installing or updating Herdr.
    var setupAfterPasswords by remember { mutableStateOf(false) }
    fun setupHerdr() {
        val needed = app.passwordsToAsk(app.nodes.get(node.id) ?: node)
        if (needed.isEmpty()) {
            app.setupHerdr(node, emptyMap(), dark)
        } else {
            setupAfterPasswords = true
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
    // the Tabs sheet holds it too, for its whole life, so hiding the keyboard under it never grows the pane.
    LaunchedEffect(composerField, imeVisible, switcherOpen, terminal) { terminal?.holdGrid = (composerField && imeVisible) || switcherOpen }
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
                    if (wanted) feedbackView.performHapticFeedback(BellHaptic)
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
                    AgentNotifications.echoes.received(key, now)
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
                    if (route == NoteSurface.Banner && !AgentNotifications.echoes.isEcho(key, now)) {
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
    var outage by rememberOutage(
        live = entered && state is Connection.State.Connected,
        onDrop = { reconnected?.cancel() },
        onReconnected = {
            reconnected = scope.launch { snackbar.showSnackbar(context.getString(R.string.session_reconnected)) }
        },
    )
    // A loss of a live screen: the strip, not the card, which keeps the states that need a decision.
    val lostLive = state is Connection.State.Disconnected && outage.wasLive

    BackHandler { onLeave() }

    // The composer writes to the viewed pane while its draft is empty; written
    // text stays with its pane until the user moves it (see composerPane).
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
    // ...and its own loaded transcript, for this connection and daemon boot (C9: a new boot may reuse pane ids).
    val chatMemory = remember(connection) { ChatMemories() }.at(view?.boot)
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
                val path = withContext(Dispatchers.IO) { connection.composerInstance(pane) }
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
    val ready = entered && live || entryReady
    val terminalReady = ready && frameFocus != null && frameFocus == view?.focusedPane
    val retained = presented?.takeIf { saved -> !ready && (view == null || modeRun(saved.view.boot) == modeRun(view?.boot) &&
        view?.panes?.any { pane -> pane.id == saved.pane } == true && (entry == null || entry.id == saved.pane)) }
    val chatMode = retained?.chat ?: if (closed) presented?.chat == true else ready && chatWanted
    val headerMode = sessionHeaderMode(ready, chatMode, retained?.chat)
    val inputReady by rememberUpdatedState(terminalReady && (!chatMode || rawKeys))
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
            }
        }
    }
    // A delivery in flight keeps the composer on its pane until it settles (HB2).
    val flying by drafts.inFlight.collectAsState()
    val unconfirmed by drafts.unconfirmed.collectAsState()
    LaunchedEffect(ready, viewedPane, composerText, flying, unconfirmed) {
        if (!ready) return@LaunchedEffect
        composerPane = composerDestination(composerPane, viewedPane, composerText, boundHeld = composerPane?.let { drafts.releasesComposer(DraftKey(node.id, node.session, it)) } == true)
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
        viewedPane?.let { AgentNotifications.clear(context, node.id, it) }
        onPauseOrDispose { }
    }
    // While this session is resumed its notifications are its banner, not the system's (BN-1 §2).
    LifecycleResumeEffect(node.id) {
        app.viewingSession = node.id
        onPauseOrDispose { if (app.viewingSession == node.id) app.viewingSession = null }
    }
    // A completion of the pane on screen says nothing new, and a question goes once answered (BN-1 §3).
    val blockedPanes = view?.agents?.filter { it.status == AgentStatus.Blocked }?.mapTo(HashSet()) { it.pane }
    LaunchedEffect(banners, viewedPane, blockedPanes) { banners = banners.settle(viewedPane, blockedPanes) }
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
        it == focusedPane && chatReason == ReasonCode.IDENTITY_UNKNOWN && currentProgram.equals("omp", ignoreCase = true)
    }
    var chatSetup by remember(connection, setupPane) { mutableStateOf<ChatSetup>(ChatSetup.Unknown) }
    var installAsked by remember(connection, setupPane) { mutableStateOf(false) }
    LaunchedEffect(connection, setupPane, installAsked) {
        setupPane ?: return@LaunchedEffect
        if (installAsked) chatSetup = ChatSetup.Installing
        chatSetup = withContext(Dispatchers.IO) { askChatSetup(install = installAsked, connection::ompChatIntegration) }
    }
    fun installChat() {
        installAsked = true
    }
    // An integration the user installed earlier is kept current on its own, once per connection: an OMP started
    // after that loads the new hook, where an old one keeps the fixes out until the user finds the Install tap.
    // Only `outdated`, Herdline's own files: an absent one is never installed without the user's tap.
    LaunchedEffect(connection, live) {
        if (!live || node.backend != Backend.HerdrCore) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            val status = connection.ompChatIntegration(OmpChatIntegration.Action.Status).getOrNull()
            if (status?.state == OmpChatIntegration.State.Outdated) connection.ompChatIntegration(OmpChatIntegration.Action.Install)
        }
    }
    // The pane Terminal shows, as herdr-core reports it: no terminal at all, or watched without control.
    val desktopRecord = desktopPane?.let { p -> view?.panes?.firstOrNull { it.id == p } }
    val paneUnsupported = desktopRecord?.unsupported.takeIf { !chatMode }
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
        desktopInteractive = paneInteractive,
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

    /** A tab choice opens and focuses the exact pane remembered on this phone. */
    fun chooseTab(tab: String) {
        if (!ready) return
        choices++
        val shown = view ?: return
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

    val navigationTarget = remember(node.id, node.session, view?.boot, workspace?.id, tab?.id, focusedPane, chatMode) { Any() }
    val navigationEnabled = settings.headerGestures && ready && !closed &&
        pendingTab == null && terminalOpening == null
    val chatSwipes = if (navigationEnabled) Modifier.headerSwipes(
        enabled = true, target = navigationTarget, horizontalOnly = true,
    ) { swipe ->
        when (swipe) {
            HeaderSwipe.Left -> stepTab(1)
            HeaderSwipe.Right -> stepTab(-1)
            else -> Unit
        }
    } else Modifier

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
    // A later notification/deep link is also a one-shot local reading choice.
    LaunchedEffect(connection, entered, focusPane, view?.boot) {
        if (entered && live && focusPane != null) {
            readHere(focusPane)
            onFocusPaneRead()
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

    /** Terminal on screen for [pane], the desktop's already; with [keyboard], its keyboard too. */
    fun showTerminal(pane: String?, keyboard: Boolean) {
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
        val pane = chatPane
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

    fun openSwitcher() {
        // Each open starts on the saved filter; hidden chips always mean All, not a stale chip selection.
        filter = if (SheetSections.shows(settings.sheetSections, SheetSection.Filters)) settings.startFilter.switcherFilter else SwitcherFilter.All
        switcherOpen = true
        // Held before the keyboard starts to go, not on the next effect pass.
        terminal?.holdGrid = true
        terminal?.hideKeyboard()
    }

    fun toggleSidebar() {
        app.settings.update { it.copy(sidebarOpen = !it.sidebarOpen) }
    }

    /** Goes where the user tapped, focuses it on Herdr, and remembers it as recent. */
    fun go(target: SwitchTarget) {
        when (target) {
            is SwitchTarget.TabRow -> chooseTab(target.tab.id)
            is SwitchTarget.PaneRow -> choosePane(target.pane.id)
        }
        app.targets.visited(node.id, target.key)
        switcherOpen = false
    }

    val actions = SwitcherActions(
        go = ::go,
        workspace = { chooseWorkspace(it.id); switcherOpen = false },
        pin = { app.targets.togglePin(node.id, it) },
        monitor = pinOrUnpin,
        newWorkspace = { prompt = Prompt.NewWorkspace(workspace?.id) },
        newTab = { prompt = Prompt.NewTab(it.id) },
        renameWorkspace = { prompt = Prompt.RenameWorkspace(it.id, it.label) },
        closeWorkspace = { prompt = Prompt.CloseWorkspace(it.id, it.label) },
        renameTab = { prompt = Prompt.RenameTab(it.id, it.label) },
        closeTab = { prompt = Prompt.CloseTab(it.id, it.label) },
    )
    val switcher: @Composable (Modifier) -> Unit = { modifier ->
        Switcher(
            node = node,
            view = view,
            state = state,
            accent = accent,
            order = settings.targetOrder,
            pins = pins[node.id].orEmpty(),
            recent = recent[node.id].orEmpty(),
            monitored = { MonitorKey(node.id, it) in monitored },
            query = query,
            onQuery = { query = it },
            filter = filter,
            onFilter = { filter = it },
            actions = actions,
            modifier = modifier,
            here = focusedPane,
            reading = chatMode,
            unseen = unseenTabs,
        )
    }

    // Terminal wears its scheme's page to the screen edges; Chat wears the app's, so no strip of the
    // terminal page shows under the composer.
    val chromeColor = if (chatMode) MaterialTheme.colorScheme.background else Color(0xff000000 or scheme.background)

    BoxWithConstraints(Modifier.fillMaxSize().background(chromeColor)) {
        // The app-wide window class, so this sidebar and the root rail never disagree.
        val wide = sessionSidebar(settings.layoutMode, LocalWindowClass.current)
        // The session window in pixels, for the pane-row estimate (PaneRows.kt).
        val windowPx = constraints.maxWidth to constraints.maxHeight
        val windowWidth = maxWidth
        LaunchedEffect(wide) { if (wide) switcherOpen = false }
        // A sideways phone typing: the keyboard leaves about 138 dp, which the status
        // bar, the merged header and the composer used up (lab.6 I2). While it is up,
        // the header and status bar step aside so the transcript or terminal keeps
        // its latest lines; the composer still names the target. Back restores both.
        val short = maxHeight < MergedHeaderHeight
        val typingShort = short && imeVisible
        // Hoisted so the terminal's window key sees the bar come or go (OBS-Z1).
        val paneBar = paneBarShown(typingShort, tab?.let { t -> view?.panesOf(t.id)?.size }, wide)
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
        // One tree for both layouts: the sidebar is added beside the same session
        // column, so the terminal view, composer and drafts survive a resize.
        Row(Modifier.fillMaxSize()) {
            if (wide) {
                SessionSidebar(
                    open = settings.sidebarOpen,
                    workspaces = view?.workspaces.orEmpty(),
                    onToggle = ::toggleSidebar,
                    onWorkspace = actions.workspace,
                    modifier = Modifier.width(if (settings.sidebarOpen) SidebarWidth else SidebarRailWidth).fillMaxHeight(),
                ) { switcher(Modifier.fillMaxSize()) }
                Box(Modifier.width(1.dp).fillMaxHeight().background(accent.copy(alpha = 0.35f)))
            }
            Box(Modifier.weight(1f)) {
                // Sideways and typing, the composer becomes a column beside the content (J2).
                val sessionWidth = if (wide) windowWidth - (if (settings.sidebarOpen) SidebarWidth else SidebarRailWidth) - 1.dp else windowWidth
                val sideComposer = sideComposerWidthDp(sessionWidth.value, typingShort)?.dp?.takeIf { !composerHidden }
                // The terminal hears the column's height under the header as it is measured, before its own layout.
                SessionColumn(sideComposer, Modifier.fillMaxSize().background(chromeColor).imePadding(), onRoom = { terminal?.chatRoomPx = it }) {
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
                                val blocked = groups.agentsWith(AgentStatus.Blocked)
                                val up = @Composable {
                                    GlassIconButton(
                                        Icons.AutoMirrored.Filled.ArrowBack,
                                        stringResource(R.string.session_up),
                                        onClick = onLeave,
                                        modifier = Modifier.testTag("session:up"),
                                    )
                                }
                                val title = workspace?.let { readableTitle(it.label) } ?: node.title
                                // W10152: the header's line names the node, "lab · 2" when two share a name;
                                // the full qualifier and the workspace (often a path) are spoken, not drawn.
                                val hosts = app.connections.value.values.map { it.node }
                                val hostName = hostLabels(hosts)[node.id] ?: node.title
                                val shownHost = shortHostLabels(hosts)[node.id] ?: node.title
                                val placeWhere = listOf(hostName, title).distinct().joinToString(", ")
                                // Up, the workspace label, the tabs, what needs the user, the one
                                // Chat | Terminal control, and ⋮ (Herdr actions, Settings, Disconnect).
                                // The need-you count stays finite: past 99 it shows 99+, and TalkBack says the exact count.
                                val needLabel = if (blocked.size > 99) "99+" else blocked.size.toString()
                                val trailing = @Composable { compactMode: Boolean, modifier: Modifier ->
                                    // Compact, 1 dp gaps: at 308 dp ←, the place, the chip, two glyph segments and ⋮ (48 dp each) fit.
                                    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (compactMode) 1.dp else 4.dp)) {
                                        if (blocked.isNotEmpty()) {
                                            // Measured last and at least 48 dp: in a bounded one-row header only its count can ellipsize
                                            // (headerFit wraps the phone header first), never ⋮ or Chat | Terminal.
                                            AttentionChip(
                                                needLabel,
                                                AgentStatus.Blocked.color(),
                                                "session:need_you",
                                                spokenLabel = pluralStringResource(R.plurals.need_you_chip, blocked.size, blocked.size),
                                                modifier = Modifier.weight(1f, fill = false).widthIn(min = 48.dp),
                                            ) {
                                                groups.nextNeedingInput(focusedPane)?.let(::go)
                                            }
                                        }
                                        if (headerMode != null && displayReading?.let { chatOnly(displayView, it) } != true) {
                                            ModeSwitch(chat = headerMode, chatAvailable = headerMode || chatPane != null, accent = accent, compact = compactMode, onMode = ::chooseMode)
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
                                                paneActions = !wide,
                                                settingsFirst = short,
                                                onPrompt = { prompt = it },
                                                onDisconnect = { prompt = Prompt.Disconnect(node.title) },
                                                // The strip can be hidden; the menu keeps a way to retry.
                                                onReconnect = if (lostLive) ::retry else null,
                                                onSettings = onSettings,
                                                pinned = focusedPane?.takeIf { view?.agentIn(it) != null }?.let { MonitorKey(node.id, it) in monitored },
                                                onPin = { focusedPane?.let(pinOrUnpin) },
                                                onWorksHere = focusedPane?.let { p -> view?.agentIn(p) }?.let { agent -> { harnessCard = HarnessCardKey(agent.pane, agent.agent) } },
                                            )
                                        }
                                    }
                                }
                                // SESSION-HDR-308: the width Chat | Terminal takes with its words in this font and
                                // language, so the header knows before measuring the row whether they leave the place
                                // its room. A segment is its label plus 10 dp each side, at least 52 dp.
                                val headerDensity = LocalDensity.current
                                val modeMeasurer = rememberTextMeasurer()
                                val labelStyle = MaterialTheme.typography.labelLarge
                                val chatWord = stringResource(R.string.chat)
                                val terminalWord = stringResource(R.string.chat_terminal)
                                val modeWords = remember(chatWord, terminalWord, labelStyle, headerDensity) {
                                    with(headerDensity) {
                                        listOf(chatWord, terminalWord).fold(0.dp) { sum, word ->
                                            sum + (modeMeasurer.measure(word, labelStyle, maxLines = 1).size.width.toDp() + 20.dp).coerceAtLeast(52.dp)
                                        }
                                    }
                                }
                                // The need-you chip at its own width (the count, 12 dp padding each side, the 8 dp dot
                                // and its 6 dp gap), at least 48 dp; null without it.
                                val chipWidth = remember(needLabel, labelStyle, headerDensity) {
                                    with(headerDensity) { modeMeasurer.measure(needLabel, labelStyle, maxLines = 1).size.width.toDp() } + 38.dp
                                }.coerceAtLeast(48.dp).takeIf { blocked.isNotEmpty() }
                                val chipShare = chipWidth?.plus(4.dp) ?: 0.dp
                                val readingHereLabel = stringResource(R.string.chat_reading_here)
                                val onDesktopLabel = stringResource(R.string.chat_on_desktop)
                                val tabTitle: (Tab) -> String = { t -> displayView?.tabTitle(t.id) ?: readableTitle(t.label) ?: t.number.toString() }
                                // Every phone orientation keeps direct tab navigation visible.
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
                                val tabName = tab?.let(tabTitle) ?: title
                                val at = tabs.indexOfFirst { it.id == tab?.id }
                                val position = if (at >= 0) stringResource(R.string.session_tabs_position, at + 1, tabs.size) else null
                                val heldElsewhere = held.isNotEmpty() && view?.let { v -> tabs.any { it.id != tab?.id && v.heldPaneOf(it.id, held) != null } } == true
                                val changedElsewhere = unseenTabs.any { it != tab?.id }
                                // Wide, the tap shows or hides the sidebar, so say which; settings is collected state, so it follows a toggle.
                                val placeSpokenRes = when {
                                    !wide -> R.string.session_place_spoken
                                    settings.sidebarOpen -> R.string.session_place_spoken_wide_open
                                    else -> R.string.session_place_spoken_wide
                                }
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
                                            stepTab(if (swipe == HeaderSwipe.Left) 1 else -1)
                                        }
                                        HeaderSwipe.Down -> if (wide) {
                                            app.settings.update { it.copy(sidebarOpen = true) }
                                        } else openSwitcher()
                                        HeaderSwipe.Up -> {
                                            keyboard?.hide()
                                            terminal?.hideKeyboard()
                                        }
                                    }
                                }
                                val place = @Composable { twoLines: Boolean, modifier: Modifier ->
                                    if (headerMode == null) {
                                        if (state is Connection.State.Connecting || state is Connection.State.Connected) {
                                            Text(stringResource(R.string.connecting), modifier, style = MaterialTheme.typography.titleSmall)
                                        } else {
                                            Spacer(modifier)
                                        }
                                    } else {
                                        PlaceButton(
                                            tabName = tabName,
                                            workspace = shownHost,
                                            position = position,
                                            marked = changedElsewhere || heldElsewhere,
                                            desktopElsewhere = desktopOther != null,
                                            desktop = desktopText,
                                            state = state,
                                            twoLines = twoLines,
                                            halo = headerColor,
                                            spoken = placeSpoken,
                                            marks = placeMarks,
                                            onClick = if (wide) ::toggleSidebar else ::openSwitcher,
                                            onRename = tab?.let { t -> { prompt = Prompt.RenameTab(t.id, t.label) } },
                                            onClose = tab?.let { t -> { prompt = Prompt.CloseTab(t.id, t.label) } },
                                            modifier = modifier.then(headerGestures),
                                        )
                                    }
                                }
                                if (typingShort) {
                                    // Nothing: the keyboard is up in a short window (see typingShort).
                                } else {
                                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                                        // One rule for Chat and Terminal: Chat | Terminal shows its words only while they
                                        // leave the place its room (and, merged, the strip its share); else its glyphs.
                                        // Merged, the place is at most MergedPlaceWidth and the strip keeps at least PlaceNarrow.
                                        val fit = headerFit(maxWidth, modeWords, chipWidth, LocalDensity.current.fontScale)
                                        val compactMode = if (short) {
                                            maxWidth - HeaderFixed - 4.dp * 4 - chipShare - modeWords < MergedPlaceWidth + PlaceNarrow
                                        } else {
                                            fit.glyphs
                                        }
                                        // The words keep the 4 dp gaps; the glyphs close them to 1 dp, as inside trailing.
                                        val gap = if (compactMode && (short || !fit.wrapped)) 1.dp else 4.dp
                                        // What follows the place in the one-row header: all but the padding, ←, its two gaps and the place's 48 dp.
                                        val trailingMax = (maxWidth - 12.dp - 48.dp - gap * 2 - PlaceMin).coerceAtLeast(0.dp)
                                        if (short) {
                                            // Sideways phone: one row, so the content keeps the height. The place
                                            // button on one line (tab, n/N, marks), then the strip.
                                            Row(
                                                Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 6.dp).testTag("session:header_merged"),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(gap),
                                            ) {
                                                up()
                                                place(false, Modifier.widthIn(max = MergedPlaceWidth))
                                                Box(Modifier.weight(1f)) { tabRow() }
                                                trailing(compactMode, Modifier)
                                            }
                                        } else {
                                            // One 48 dp row, growing only for a large font; no host, no "N tabs" (n/N says it).
                                            // The row measures what follows the place first, so that is bounded to leave the
                                            // place its 48 dp target whatever the font or language. Wrapped, the controls
                                            // take a second row, so the place keeps its tab name and the chip its count.
                                            // A Column, as BoxWithConstraints is a Box: the controls row stacks under the header row.
                                            Column {
                                                Row(
                                                    Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 6.dp).testTag("session:header"),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(gap),
                                                ) {
                                                    up()
                                                    place(true, Modifier.weight(1f))
                                                    if (!fit.wrapped) trailing(compactMode, Modifier.widthIn(max = trailingMax))
                                                }
                                                if (fit.wrapped) {
                                                    Row(
                                                        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 6.dp).testTag("session:header_controls"),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.End,
                                                    ) {
                                                        trailing(compactMode, Modifier)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    // Keep the strip below the header on portrait phones too.
                                    if (!short) tabRow()
                                }
                                val shown = view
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
                            .background(accent.copy(alpha = 0.6f)),
                    )
                    // Nothing in Chat or Terminal draws above this box, under the
                    // tab row and its accent line: overscroll stretch and bubble
                    // shadows would otherwise spill up (lab.7 L3).
                    Box(Modifier.layoutId(ContentSlot).fillMaxSize().clipToBounds().onSizeChanged { contentPx = it.height }) {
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
                            val chatSettled = ready && chatMode && !imeVisible && imeBottom == 0 && !switcherOpen &&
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
                                modifier = Modifier.fillMaxSize().clipToBounds().testTag("terminal"),
                                factory = { ctx ->
                                    TerminalView(ctx).also { view ->
                                        view.fontSizeSp = app.settings.settings.value.fontSize
                                        typefaces?.let(view::setTypefaces)
                                        view.listener = terminalListener(
                                            app,
                                            connection,
                                            view,
                                            ready = { inputReady },
                                            onCell = { cellPx = it },
                                            drew = { drawnViewport = it },
                                            onLatchCleared = { latched = it },
                                            // A tap on a pane in the mirror is a choice on this phone: read there, as Terminal focuses it.
                                            onPaneTapped = { readHere(it) },
                                            onUsed = { typedOnce = true },
                                        )
                                        terminal = view
                                    }
                                },
                                update = { view ->
                                    view.latchedMeta = latched
                                    view.onTabSwipe = if (terminalShown && navigationEnabled) { step -> stepTab(step) } else null
                                    view.windowKey = windowKey
                                    // Terminal on screen owns Herdr's grid; under Chat one grid goes per visit, Chat's settled one.
                                    view.sharesGrid = terminalShown
                                    view.chatSettled = chatSettled
                                    view.chatFitViewport = fitViewport
                                    view.scheme = scheme
                                    view.frame = frame.takeIf { ready }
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
                                    .then(if (top == null) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .padding(horizontal = 12.dp, vertical = 2.dp)
                                    .testTag("session:tap_to_type"),
                            )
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
                        // animator scale 0 Compose's motion scale makes both ends instant.
                        androidx.compose.animation.AnimatedVisibility(
                            visible = chatSurface != null,
                            enter = fadeIn(tween(150, easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f))),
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
                                        chatSwipes
                                    },
                                    // The tab's readable title (Titles.kt), never a pane ID.
                                    tabTitle = tab?.let { t -> displayView?.tabTitle(t.id) },
                                    dense = typingShort,
                                    memory = retained?.memory ?: chatMemory,
                                    sessionReady = ready && !leaving && shown == chatPane,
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
                        if (state is Connection.State.Connected) paneUnsupported?.let { reason ->
                            // The ⋮ menu's rule: the pane of a split closes alone, a tab's only pane closes with its tab.
                            val record = desktopRecord
                            val split = record != null && (view?.panes?.count { it.tab == record.tab } ?: 0) > 1
                            UnsupportedPaneCard(
                                reason,
                                accent,
                                closeLabel = if (split) R.string.session_close_pane else R.string.session_close_tab,
                                close = record?.let { pane ->
                                    {
                                        prompt = if (split) {
                                            Prompt.ClosePane(pane.id)
                                        } else {
                                            Prompt.CloseTab(pane.tab, view?.tabs?.firstOrNull { it.id == pane.tab }?.label.orEmpty())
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
                        val stripShown = stripSince != null && outage.strip && (stripLost != null || restoring)
                        val stripNow = if (stripShown && stripSince != null) {
                            OutageWords(
                                title = if (stripLost != null) {
                                    stringResource(R.string.outage_saved_at, outageTime(stripSince))
                                } else {
                                    stringResource(R.string.outage_reconnecting)
                                },
                                detail = if (stripLost != null) {
                                    stringResource(R.string.outage_not_connected, coreReasonText(stripLost.reason))
                                } else {
                                    stringResource(R.string.outage_last_live, outageTime(stripSince))
                                },
                                retrying = stripLost == null,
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
                                enter = EnterTransition.None,
                                exit = if (motionAllowed()) fadeOut(tween(150)) else ExitTransition.None,
                            ) {
                                (stripNow ?: stripLast)?.let { words ->
                                    OutageStrip(
                                        title = words.title,
                                        detail = words.detail,
                                        retrying = words.retrying,
                                        onRetry = ::retry,
                                        onDismiss = { outage = outage.dismiss() },
                                        tag = "session:outage",
                                    )
                                }
                            }
                        }
                        // A live terminal not yet drawn or held by this phone says it waits, and offers no typing.
                        if (!chatMode && !noRoom && paneUnsupported == null && view != null &&
                            state is Connection.State.Connected && readiness == TerminalReadiness.Waiting
                        ) {
                            TerminalWaitingPill()
                        }
                        if (!lostLive) {
                            // A password host signs in with its saved password, which never enters the
                            // attempt's secrets: its rejection is the password's even when none was typed.
                            val passwordUsed = rejected != null && (rejected.auth == AuthMethod.Password || app.usedPassword(node.id, rejected.id))
                            StateCard(
                                state = state,
                                accent = accent,
                                passwordUsed = passwordUsed,
                                signIn = rejected != null && (Routes.fallbackEligible(rejected) || passwordUsed),
                                onRetry = ::retry,
                                onSignIn = {
                                    rejected?.let {
                                        askKeyRejectedBy = (state as? Connection.State.AuthRejected)?.host?.takeUnless { passwordUsed }
                                        askPasswords = listOf(it)
                                    }
                                },
                                onTrust = { trusted ->
                                    app.nodes.trust(trusted.host, trusted.fingerprint)
                                    retry()
                                },
                                onSetup = ::setupHerdr,
                                core = node.backend == Backend.HerdrCore,
                                onLeave = { app.disconnect(node.id); onLeave() },
                            )
                        }
                        // Over the terminal's top edge, under the tab row: an overlay that never resizes the grid (BN-1).
                        val note = banners.settle(viewedPane, blockedPanes).shown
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
                                    ?: chatHintContent(reason, currentProgram.equals("omp", ignoreCase = true), chatSetup)
                                val target = workspace?.id
                                ChatHint(
                                    content = content.takeIf { it.action != ChatHintAction.NewTab || target != null } ?: content.copy(action = null),
                                    onAction = { action ->
                                        when (action) {
                                            ChatHintAction.NewTab -> target?.let { id -> chatHint = null; prompt = Prompt.NewTab(id, kind = HERDLINE_OMP) }
                                            ChatHintAction.Install -> installChat()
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
                        GlassSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
                    }
                    if (!chatMode) {
                        // Direct terminal input and autocomplete keys, never a Chat field.
                        Column(Modifier.navigationBarsPadding()) {
                            // Keys only where they go in: never under a watched or terminal-less herdr-core pane.
                            if (terminalReady && settings.showExtraKeys && paneInteractive != false && paneUnsupported == null) {
                                ExtraKeysRow(
                                    keys = remember(settings.extraKeys) { extraKeysFrom(settings.extraKeys) },
                                    latched = latched,
                                    accent = accent,
                                    background = chromeColor,
                                    onLatch = { latched = it; terminal?.latchedMeta = it },
                                    onKey = { code, repeat -> terminal?.sendKey(code, 0, 0, repeat) },
                                    onText = { typedOnce = true; connection.text(focusedPane, it) },
                                    compact = LocalCompact.current,
                                    rowsOf = extraKeyRowCount(
                                        landscape = orientation == Configuration.ORIENTATION_LANDSCAPE,
                                        imeVisible = imeVisible,
                                        windowHeightDp = LocalConfiguration.current.screenHeightDp,
                                    ),
                                    onAttach = attachForTerminal,
                                )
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
                            fittedChat = fittedChatPane != null && fittedChatPane == composerPane,
                            onOpenPane = { if (ready) choosePane(it) },
                            onShowShared = { if (ready) connection.focusPane(it) },
                            onZoom = {
                                if (!ready) return@Composer
                                val target = composerPane
                                val targetTab = target?.let { p -> view?.panes?.firstOrNull { it.id == p } }?.let { p -> view?.tabs?.firstOrNull { it.id == p.tab } }
                                // Zoom is shared with the desktop: only ever turn it on here, never toggle it off by surprise.
                                if (target != null && targetTab?.zoomed == false) connection.toggleZoom(target)
                            },
                            modifier = Modifier.onSizeChanged { composerPx = it.height }.navigationBarsPadding(),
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
        if (switcherOpen && !wide) {
            val switcherSheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            // INVIS-SHEET-2: once shown, the sheet at Hidden is dropped, whoever moved it there. A hide cut short leaves it up;
            // an anchor change (the rotation) then snaps it to Hidden through trySnapTo, the one M3 path that calls no
            // onDismissRequest: kept composed, its invisible scrim ate the next tap. The opening Hidden is skipped.
            LaunchedEffect(switcherSheet) {
                snapshotFlow { switcherSheet.currentValue }.dropWhile { it == SheetValue.Hidden }.first { it == SheetValue.Hidden }
                switcherOpen = false
            }
            // Scope the explicit Close animation to this opening so it cannot close a later one.
            val sheetScope = rememberCoroutineScope()
            val closeSwitcher: () -> Unit = {
                sheetScope.launch { switcherSheet.hide() }.invokeOnCompletion { cause ->
                    if (cause == null || !switcherSheet.isVisible) switcherOpen = false
                }
            }
            ModalBottomSheet(
                onDismissRequest = { switcherOpen = false },
                sheetState = switcherSheet,
                sheetGesturesEnabled = false,
                properties = ModalBottomSheetProperties(shouldDismissOnClickOutside = false),
                containerColor = menuColor(),
                // A sheet is its own window, outside the root that exposes test tags.
                modifier = Modifier.testTag("switcher:sheet").semantics { testTagsAsResourceId = true },
                dragHandle = null,
            ) {
                // The sheet's own drag stays off so its list scrolls; a pull from its header closes it.
                Column(Modifier.fillMaxWidth().pullToDismiss(closeSwitcher)) {
                    // TB1: every view shares one header, whose chooser switches views directly.
                    val showAs: (TabsView) -> Unit = { picked -> app.settings.update { it.copy(tabsView = picked) } }
                    // One qualified host label for the one header in every view (H1).
                    val sheetHost = hostLabels(app.connections.value.values.map { it.node })[node.id] ?: node.title
                    when (settings.tabsView) {
                        TabsView.TwoColumns, TabsView.Rails -> TabsOverview(
                            host = sheetHost,
                            view = view,
                            state = state,
                            pins = pins[node.id].orEmpty(),
                            monitored = { MonitorKey(node.id, it) in monitored },
                            query = query,
                            onQuery = { query = it },
                            filter = filter,
                            onFilter = { filter = it },
                            filtersShown = SheetSections.shows(settings.sheetSections, SheetSection.Filters),
                            hideShells = settings.hideShells,
                            hideIdleDone = settings.hideIdleDone,
                            scope = tabsScope,
                            onScope = { tabsScope = it },
                            actions = actions,
                            onTabsView = showAs,
                            modifier = Modifier.fillMaxWidth(),
                            here = focusedPane,
                            reading = chatMode,
                            unseen = unseenTabs,
                            onClose = closeSwitcher,
                            rails = railsScroll.takeIf { settings.tabsView == TabsView.Rails },
                            onRailNewTab = { prompt = Prompt.NewTab(it.id) },
                        )
                        TabsView.List -> Switcher(
                            node = node,
                            view = view,
                            state = state,
                            accent = accent,
                            order = settings.targetOrder,
                            pins = pins[node.id].orEmpty(),
                            recent = recent[node.id].orEmpty(),
                            monitored = { MonitorKey(node.id, it) in monitored },
                            query = query,
                            onQuery = { query = it },
                            filter = filter,
                            onFilter = { filter = it },
                            actions = actions,
                            modifier = Modifier.fillMaxWidth(),
                            here = focusedPane,
                            reading = chatMode,
                            unseen = unseenTabs,
                            onTabsView = showAs,
                            appliesStartFilter = false,
                            scope = tabsScope,
                            onScope = { tabsScope = it },
                            onClose = closeSwitcher,
                            host = sheetHost,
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
            onCreated = { created, kind ->
                choices++
                terminalOpening = null
                switcherOpen = false
                createdTab = created
                createdAtChoice = choices
                if (kind != null) scope.launch {
                    connection.startAgent(created, kind).onFailure { error ->
                        snackbar.showSnackbar(context.getString(R.string.new_tab_start_failed, error.message.orEmpty()), duration = SnackbarDuration.Long)
                    }
                }
            },
            onDone = { prompt = null },
        )
    }
    pinFor?.let { pane ->
        PinSheet(
            live = app.settings.liveLockDetail.value,
            saved = remember { app.settings.savedLockDetail() },
            nodeId = node.id,
            node = node.title,
            pane = pane,
            agent = view?.agentIn(pane)?.displayName ?: pane,
            onPin = { level ->
                app.settings.chooseLiveLockDetail(level)
                app.monitor.pin(node.id, pane)
                pinFor = null
            },
            onDismiss = { pinFor = null },
        )
    }
    askPasswords?.let { hops ->
        PasswordsDialog(
            hops = hops,
            reason = askKeyRejectedBy?.let { stringResource(R.string.key_rejected_fallback_text, it) },
            onConnect = { secrets, remember ->
                askPasswords = null
                askKeyRejectedBy = null
                if (setupAfterPasswords) app.setupHerdr(node, secrets, dark, remember) else reconnect(secrets, remember)
                setupAfterPasswords = false
            },
            onDismiss = {
                askPasswords = null
                askKeyRejectedBy = null
                setupAfterPasswords = false
            },
        )
    }
}

/** How much of a failed install or update the state card shows. */
private const val SETUP_OUTPUT_LINES = 40

/** REJECT, the closest haptic to a bell, exists from API 30; older devices get a long press. */
private val BellHaptic =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS

private fun pasteClipboard(context: android.content.Context, connection: Connection, pane: String?) {
    val clip = context.getSystemService(ClipboardManager::class.java).primaryClip ?: return
    val text = (0 until clip.itemCount).joinToString("") { clip.getItemAt(it).coerceToText(context) }
    if (text.isNotEmpty()) connection.paste(pane, text)
}

private fun terminalListener(
    app: HerdlineApp,
    connection: Connection,
    view: TerminalView,
    ready: () -> Boolean,
    onCell: (Int) -> Unit,
    drew: (Viewport?) -> Unit,
    onLatchCleared: (Int) -> Unit,
    onPaneTapped: (String) -> Unit,
    /** Any key, text or scroll the user sent from the terminal: they found their way in. */
    onUsed: () -> Unit,
) = object : TerminalView.Listener {
    private fun pane() = view.frame?.panes?.firstOrNull { it.focused }?.id

    override fun onGrid(cols: Int, rows: Int, cellWidth: Int, cellHeight: Int) {
        app.settings.lastGrid = intArrayOf(cols, rows, cellWidth, cellHeight)
        onCell(cellHeight)
        connection.resize(cols, rows, cellWidth, cellHeight)
    }

    override fun onViewport(viewport: Viewport?) = drew(viewport)

    override fun onFocusPane(pane: RenderFrame.PaneArea) {
        if (!ready()) return
        onPaneTapped(pane.id)
        connection.focusPane(pane.id)
    }

    override fun onTap(pane: RenderFrame.PaneArea?, column: Int, row: Int) {
        if (ready()) connection.touch(pane?.id ?: "", Native.TOUCH_TAP, column, row)
    }

    override fun onScroll(pane: RenderFrame.PaneArea?, column: Int, row: Int, up: Boolean, lines: Int) {
        if (!ready()) return
        onUsed()
        connection.touch(pane?.id ?: "", if (up) Native.TOUCH_SCROLL_UP else Native.TOUCH_SCROLL_DOWN, column, row, lines)
    }

    override fun onKey(keyCode: Int, metaState: Int, unicode: Int, repeat: Boolean): Boolean {
        if (!ready()) return false
        onUsed()
        return connection.key(pane(), keyCode, metaState, unicode, repeat)
    }

    override fun onText(text: String) {
        if (!ready()) return
        onUsed()
        connection.text(pane(), text)
    }

    override fun onChord(codepoint: Int, metaState: Int) {
        if (!ready()) return
        onUsed()
        connection.chord(pane(), codepoint, metaState)
    }

    override fun onCopy(startColumn: Int, startRow: Int, endColumn: Int, endRow: Int) {
        val text = connection.selectionText(startColumn, startRow, endColumn, endRow)
        if (text.isNotEmpty()) {
            view.context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("Herdline", text))
        }
    }

    override fun onPaste() {
        if (!ready()) return
        onUsed()
        pasteClipboard(view.context, connection, pane())
    }

    override fun onFontSize(sp: Float) {
        app.settings.update { it.copy(fontSize = sp.coerceIn(8f, 24f)) }
    }

    override fun onModifiersConsumed() = onLatchCleared(0)
}

/**
 * The session ⋮, in the same groups at every width: the tab, the shared pane
 * actions (phone only; [paneActions] false on wide layouts, where the pane
 * toolbar has them), then Settings above Disconnect…. In a short window
 * ([settingsFirst], a phone held sideways) the menu cannot show every row, so
 * Settings and Disconnect… come first and stay reachable without scrolling
 * (lab.6 limit, DR10). Workspace actions live on the workspace rows of the
 * Tabs sheet and sidebar.
 */
@Composable
private fun SessionMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    connection: Connection,
    workspaceId: String?,
    tabId: String?,
    tabLabel: String?,
    pane: String?,
    /** The tab has more than one pane: closing its only pane would close the tab. */
    split: Boolean,
    paneActions: Boolean,
    settingsFirst: Boolean,
    onPrompt: (Prompt) -> Unit,
    onDisconnect: () -> Unit,
    /** Set while the link is lost: Retry stays here when the outage strip is hidden. */
    onReconnect: (() -> Unit)?,
    onSettings: () -> Unit,
    /** Whether the focused pane's agent is pinned as a live update; null when it runs no agent. */
    pinned: Boolean?,
    onPin: () -> Unit,
    /** Opens "What works here"; null when the focused pane runs no Herdr agent. */
    onWorksHere: (() -> Unit)? = null,
) {
    @Composable
    fun item(
        label: Int,
        icon: ImageVector,
        enabled: Boolean = true,
        destructive: Boolean = false,
        tag: String? = null,
        run: () -> Unit,
    ) {
        val color = (if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            .let { if (enabled) it else it.copy(alpha = 0.38f) }
        DropdownMenuItem(
            text = { Text(stringResource(label), color = color) },
            leadingIcon = { Icon(icon, null, tint = color.copy(alpha = 0.8f), modifier = Modifier.size(20.dp)) },
            enabled = enabled,
            onClick = { onDismiss(); run() },
            contentPadding = PaddingValues(horizontal = 18.dp),
            modifier = if (tag != null) Modifier.testTag(tag) else Modifier,
        )
    }

    @Composable
    fun divider() = HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))

    @Composable
    fun account() {
        item(R.string.settings, Icons.Default.Settings, tag = "session:menu:settings") { onSettings() }
        onReconnect?.let { item(R.string.reconnect, Icons.Default.Refresh, tag = "session:menu:reconnect") { it() } }
        item(R.string.session_disconnect, Icons.AutoMirrored.Filled.ExitToApp, destructive = true, tag = "session:menu:disconnect") { onDisconnect() }
    }

    GlassMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (settingsFirst) {
            account()
            divider()
        }
        item(R.string.new_tab, Icons.Default.Add, workspaceId != null, tag = "session:menu:new_tab") { workspaceId?.let { onPrompt(Prompt.NewTab(it)) } }
        item(R.string.new_workspace, Icons.Default.AddCircle, tag = "session:menu:new_workspace") { onPrompt(Prompt.NewWorkspace(workspaceId)) }
        item(R.string.rename_tab, Icons.Default.Edit, tabId != null) { tabId?.let { onPrompt(Prompt.RenameTab(it, tabLabel.orEmpty())) } }
        item(R.string.session_close_tab, Icons.Default.Close, tabId != null, destructive = true) { tabId?.let { onPrompt(Prompt.CloseTab(it, tabLabel.orEmpty())) } }
        if (pinned != null) {
            divider()
            item(if (pinned) R.string.monitor_stop else R.string.monitor_agent, Icons.Default.Notifications, tag = "session:menu:pin") { onPin() }
            onWorksHere?.let { item(R.string.harness_works_here, Icons.Default.Info, tag = "session:menu:works_here") { it() } }
        }
        if (paneActions) {
            divider()
            item(R.string.session_split_right_shared, SplitRightIcon, pane != null) { pane?.let { connection.split(it, "right") } }
            item(R.string.session_split_down_shared, SplitDownIcon, pane != null) { pane?.let { connection.split(it, "down") } }
            // As in the pane toolbar: the only pane is closed with its tab, by Close tab.
            if (split) {
                item(R.string.session_close_pane, Icons.Default.Close, pane != null, destructive = true) { pane?.let { onPrompt(Prompt.ClosePane(it)) } }
            }
        }
        if (!settingsFirst) {
            divider()
            account()
        }
    }
}

/** The header's one-tap way to what needs the user: the next agent asking, or the working ones. */
@Composable
private fun AttentionChip(label: String, color: Color, tag: String, spokenLabel: String = label, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(color.copy(alpha = 0.2f))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = spokenLabel }
            .padding(horizontal = 12.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The session header's place (HEADER-COMPACT): the [tabName] on screen with a
 * ▾, then on [twoLines] the link glyph and [PlaceLine] (workspace, n/N, marks,
 * the desktop marker); on one line, in a short window, the glyph, the tab and
 * n/N with the marks. A tap ([onClick]) goes to Tabs, where New tab is; a long
 * press is the tab's Rename / Close ([TabMenu]), as on the strip. TalkBack
 * reads one node: [spoken], with [marks] as its state.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlaceButton(
    tabName: String,
    workspace: String,
    position: String?,
    marked: Boolean,
    desktopElsewhere: Boolean,
    desktop: String?,
    state: Connection.State,
    twoLines: Boolean,
    halo: Color,
    spoken: String,
    marks: String?,
    onClick: () -> Unit,
    onRename: (() -> Unit)?,
    onClose: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    val canMenu = onRename != null && onClose != null
    Box(
        modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(
                role = Role.Button,
                onClick = onClick,
                onLongClick = if (canMenu) {
                    {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        menu = true
                    }
                } else null,
                onLongClickLabel = if (canMenu) stringResource(R.string.more) else null,
            )
            .semantics {
                contentDescription = spoken
                if (marks != null) stateDescription = marks
            }
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .testTag("session:place"),
        contentAlignment = Alignment.CenterStart,
    ) {
        // W10152: the host is drawn at any width; n/N gives way first, then the host wraps (ContextLine.kt).
        Column(Modifier.clearAndSetSemantics { }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!twoLines) {
                    ConnectionGlyph(state)
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    tabName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).testTag("session:title"),
                )
                Icon(Icons.Filled.ArrowDropDown, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!twoLines) PlaceLine(null, position, marked, desktopElsewhere, desktop = null, halo = halo)
            }
            if (twoLines) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ConnectionGlyph(state)
                    PlaceLine(workspace, position, marked, desktopElsewhere, desktop, halo, Modifier.testTag("session:context"))
                }
            }
        }
        if (onRename != null && onClose != null) TabMenu(menu, onDismiss = { menu = false }, onRename = onRename, onClose = onClose)
    }
}

/**
 * One segmented control for the viewed pane: Chat or Terminal, both always
 * labelled, the selected one under a pill. Chat reads OMP's transcript, so on
 * any other pane it is dimmed and a tap explains why. [compact] (a header too
 * tight for the words, SESSION-HDR-308) draws each segment as its glyph,
 * still a selectable Tab spoken by its label.
 *
 * The pill is one indicator behind both segments, on the edges they were
 * placed at: a tap glides it across, its leading edge first and the trailing
 * one 25 ms after; anything else ([indicatorSnaps]) puts it there at once.
 */
@Composable
private fun ModeSwitch(chat: Boolean, chatAvailable: Boolean, accent: Color, compact: Boolean, onMode: (Boolean) -> Unit) {
    val outline = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
    val pill = accent.copy(alpha = 0.24f)
    val ring = MaterialTheme.colorScheme.onSurface
    val allowed = motionAllowed()
    var chatEdges by remember { mutableStateOf<Edges?>(null) }
    var terminalEdges by remember { mutableStateOf<Edges?>(null) }
    val geometry = chatEdges?.let { c -> terminalEdges?.let { SegmentGeometry(c, it) } }
    val start = remember { Animatable(0f) }
    val end = remember { Animatable(0f) }
    // Effect-only bookkeeping: the geometry the pill was last put on, and the mode a tap asked for.
    val placed = remember { mutableStateOf<SegmentGeometry?>(null) }
    val tappedTo = remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(geometry, chat) {
        val now = geometry ?: return@LaunchedEffect
        val to = if (chat) now.chat else now.terminal
        val tapped = tappedTo.value == chat
        tappedTo.value = null
        val snaps = indicatorSnaps(placed.value, now, tapped) || !allowed
        placed.value = now
        if (snaps) {
            start.snapTo(to.start)
            end.snapTo(to.end)
            return@LaunchedEffect
        }
        val forward = to.end > end.value
        val (lead, leadTo) = if (forward) end to to.end else start to to.start
        val (trail, trailTo) = if (forward) start to to.start else end to to.end
        coroutineScope {
            launch { lead.animateTo(leadTo, motionSpec(allowed, glide())) }
            launch {
                delay(25)
                trail.animateTo(trailTo, motionSpec(allowed, glide()))
            }
        }
    }
    val pick = { toChat: Boolean ->
        tappedTo.value = toChat
        onMode(toChat)
    }
    Row(
        Modifier
            .height(36.dp)
            .clip(CircleShape)
            .border(1.dp, outline, CircleShape)
            .drawBehind {
                if (placed.value == null) return@drawBehind
                val w = end.value - start.value
                if (w <= 0f) return@drawBehind
                val r = CornerRadius(size.height / 2)
                drawRoundRect(pill, Offset(start.value, 0f), Size(w, size.height), r)
                val s = 2.dp.toPx()
                drawRoundRect(
                    ring,
                    Offset(start.value + s / 2, s / 2),
                    Size(w - s, size.height - s),
                    CornerRadius((size.height - s) / 2),
                    style = Stroke(s),
                )
            }
            .selectableGroup()
            .testTag("session:mode"),
    ) {
        ModeSegment(stringResource(R.string.chat), chat, chatAvailable, "session:chat", ChatIcon.takeIf { compact }, state = stringResource(R.string.harness_chat_state), onEdges = { chatEdges = it }) { pick(true) }
        ModeSegment(stringResource(R.string.chat_terminal), !chat, true, "session:terminal", TerminalIcon.takeIf { compact }, onEdges = { terminalEdges = it }) { pick(false) }
    }
}

@Composable
private fun ModeSegment(label: String, selected: Boolean, enabled: Boolean, tag: String, glyph: ImageVector?, state: String? = null, onEdges: (Edges) -> Unit, onClick: () -> Unit) {
    val text = MaterialTheme.colorScheme.onSurface.let { if (enabled) it else it.copy(alpha = 0.38f) }
    // A stateDescription replaces the Tab's own Selected, so a selected unavailable
    // segment says both itself (M5-U1); unselected, it keeps the harness's reason (N1).
    val unavailable = when {
        enabled -> null
        selected -> stringResource(R.string.chat_mode_unavailable_selected)
        else -> state ?: stringResource(R.string.chat_mode_unavailable)
    }
    Box(
        Modifier
            .fillMaxHeight()
            .widthIn(min = if (glyph != null) 48.dp else 52.dp)
            .onPlaced {
                val x = it.positionInParent().x
                onEdges(Edges(x, x + it.size.width))
            }
            .clip(CircleShape)
            // Unavailable says so by shape too, not by the dimming alone: a dashed
            // ring, drawn inside the segment, so it costs no width. A selected one
            // has the switch's pill ring instead.
            .then(
                if (enabled || selected) Modifier else Modifier.drawBehind {
                    val w = 1.dp.toPx()
                    drawRoundRect(
                        text,
                        Offset(w / 2, w / 2),
                        Size(size.width - w, size.height - w),
                        CornerRadius((size.height - w) / 2),
                        style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))),
                    )
                },
            )
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 10.dp)
            .testTag(tag)
            .then(if (unavailable != null) Modifier.semantics { stateDescription = unavailable } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        // The pill's thick onSurface ring says which mode is on without the fill colour, at no
        // width: both segments keep labelLarge's one weight, so switching never resizes them.
        // As a glyph, the label is still what TalkBack reads, with the Tab's selected state.
        if (glyph != null) {
            Icon(glyph, label, Modifier.size(20.dp), tint = text)
        } else {
            Text(label, color = text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/**
 * The Panes row: on a split tab, the focused tab's panes as outlined chips,
 * so a phone too narrow to read a split can still pick a pane by name. As the
 * wide layout's pane toolbar ([toolbar]) it also carries Split, Zoom and Close
 * pane, the ⋮ menu's pane group on phones. Zoom and splits are Herdr's and
 * every attached client sees them, so each says "(shared)".
 */
@Composable
private fun PaneBar(
    panes: List<Pane>,
    view: ShellView,
    focused: String?,
    zoomed: Boolean,
    accent: Color,
    toolbar: Boolean,
    onPane: (String) -> Unit,
    onZoom: () -> Unit,
    onSplit: (String) -> Unit,
    onClosePane: () -> Unit,
) {
    val split = panes.size > 1
    Row(
        Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (split) {
            Text(
                stringResource(R.string.session_panes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        LazyRow(
            Modifier.weight(1f).testTag("session:panes"),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (split) {
                itemsIndexed(panes, key = { _, pane -> pane.id }) { _, pane ->
                    val chosen = pane.id == focused
                    val outline = if (chosen) accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
                    Row(
                        Modifier
                            .height(30.dp)
                            .widthIn(max = 200.dp)
                            .clip(CircleShape)
                            .border(1.dp, outline, CircleShape)
                            .clickable(role = Role.Tab) { onPane(pane.id) }
                            .padding(horizontal = 12.dp)
                            .testTag("pane-chip:${pane.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        view.agentIn(pane.id)?.let { Box(Modifier.size(7.dp).clip(CircleShape).background(it.status.color())) }
                        Text(
                            view.paneTitle(pane.id),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = if (chosen) FontWeight.Medium else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (toolbar) {
            PaneAction(stringResource(R.string.session_split_right_shared), false, accent, "session:split_right") { onSplit("right") }
            PaneAction(stringResource(R.string.session_split_down_shared), false, accent, "session:split_down") { onSplit("down") }
        }
        PaneAction(stringResource(if (zoomed) R.string.session_unzoom_shared else R.string.zoom_shared), zoomed, accent, "session:zoom", onZoom)
        if (toolbar && split) {
            PaneAction(stringResource(R.string.session_close_pane), false, accent, "session:close_pane", onClosePane)
        }
    }
}

@Composable
private fun PaneAction(label: String, on: Boolean, accent: Color, tag: String, onClick: () -> Unit) {
    val fill by animateColorAsState(if (on) accent.copy(alpha = 0.28f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f), label = "paneAction")
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        maxLines = 1,
        modifier = Modifier
            .clip(CircleShape)
            .background(fill)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp)
            .testTag(tag),
    )
}

@Composable
private fun StateCard(
    state: Connection.State,
    accent: Color,
    // What was rejected (the body) and what can be done (the action) differ: a rejected
    // device key still offers its password, but only a password actually sent was rejected as one.
    passwordUsed: Boolean,
    signIn: Boolean,
    onRetry: () -> Unit,
    onSignIn: () -> Unit,
    onTrust: (Connection.State.UntrustedHostKey) -> Unit,
    onSetup: () -> Unit,
    /** The node runs herdr-core: the user installs and updates it on the host; no Install or Update here. */
    core: Boolean,
    onLeave: () -> Unit,
) {
    val (title, body) = when (state) {
        is Connection.State.Connecting, is Connection.State.Connected -> return
        is Connection.State.Disconnected -> stringResource(R.string.disconnected) to coreReasonText(state.reason)
        is Connection.State.AuthRejected -> stringResource(R.string.sign_in_rejected) to stringResource(
            if (passwordUsed) R.string.password_rejected_text else R.string.key_rejected_text,
            state.host,
        )
        is Connection.State.Incompatible -> {
            val version = state.serverVersion ?: stringResource(R.string.unknown_version)
            if (state.daemonOutdated && core) {
                stringResource(R.string.hc_incompatible_title) to stringResource(R.string.hc_incompatible_text, version)
            } else if (state.daemonOutdated) {
                stringResource(R.string.incompatible_daemon_title) to
                    stringResource(R.string.incompatible_daemon_text, version, state.minVersion)
            } else {
                stringResource(R.string.incompatible_app_title) to stringResource(R.string.incompatible_app_text, version)
            }
        }
        is Connection.State.Failed -> stringResource(R.string.could_not_connect) to state.reason
        is Connection.State.HerdrMissing -> stringResource(R.string.herdr_missing_title) to stringResource(R.string.herdr_missing_text)
        is Connection.State.CoreMissing -> stringResource(R.string.hc_missing_title) to stringResource(R.string.hc_missing_text)
        is Connection.State.SettingUp -> stringResource(R.string.herdr_setup_running_title) to stringResource(R.string.herdr_setup_running_text)
        is Connection.State.SetupFailed -> stringResource(R.string.herdr_setup_failed_title) to stringResource(
            R.string.herdr_setup_failed_text,
            state.exitStatus?.toString() ?: stringResource(R.string.unknown_exit_status),
        )
        is Connection.State.UntrustedHostKey -> stringResource(
            if (state.changed) R.string.host_key_changed else R.string.host_key_unknown,
        ) to stringResource(
            if (state.changed) R.string.host_key_changed_text else R.string.host_key_unknown_text,
            if (state.hop > 0) stringResource(R.string.host_on_hop, state.host, state.hop + 1) else state.host,
            state.fingerprint,
        )
    }
    val warning = state is Connection.State.UntrustedHostKey && state.changed
    val (icon, tone) = when (state) {
        is Connection.State.UntrustedHostKey -> Icons.Default.Lock to if (warning) MaterialTheme.colorScheme.error else accent
        is Connection.State.AuthRejected -> Icons.Default.Lock to MaterialTheme.colorScheme.error
        is Connection.State.Incompatible, is Connection.State.HerdrMissing, is Connection.State.CoreMissing, is Connection.State.SetupFailed ->
            Icons.Default.Warning to AgentStatus.Blocked.color()
        is Connection.State.SettingUp -> Icons.Default.Refresh to accent
        else -> Icons.Default.Refresh to MaterialTheme.colorScheme.error
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
            .padding(20.dp)
            .testTag("session:state_card"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .shadow(1.dp, GroupShape)
                .clip(GroupShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, GroupShape)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                IconBadge(icon, tone, Modifier.size(44.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (state is Connection.State.SettingUp) {
                LinearProgressIndicator(Modifier.fillMaxWidth().testTag("session:setup_progress"), color = accent)
                GlassButton(stringResource(R.string.nodes), onClick = onLeave, modifier = Modifier.fillMaxWidth())
                return@Column
            }
            if (state is Connection.State.SetupFailed && state.output.isNotBlank()) {
                Text(
                    state.output.lines().takeLast(SETUP_OUTPUT_LINES).joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.testTag("session:setup_output"),
                )
            }
            // Installing or updating Herdr is offered only where it is the fix, and runs only on this tap;
            // never for herdr-core, which the user keeps on the host (capability herdr.setup: core_managed).
            val setupLabel = when {
                core -> null
                state is Connection.State.Incompatible && state.daemonOutdated -> R.string.update_herdr
                state is Connection.State.HerdrMissing -> R.string.install_herdr
                state is Connection.State.SetupFailed -> R.string.try_again
                else -> null
            }
            setupLabel?.let {
                GlassButton(
                    stringResource(it),
                    onClick = onSetup,
                    primary = true,
                    accent = accent,
                    modifier = Modifier.fillMaxWidth().testTag("session:setup_herdr"),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
                GlassButton(stringResource(R.string.nodes), onClick = onLeave, modifier = Modifier.weight(1f))
                val (label, action) = when (state) {
                    is Connection.State.UntrustedHostKey -> stringResource(R.string.trust_and_connect) to { onTrust(state) }
                    is Connection.State.AuthRejected -> if (signIn) {
                        stringResource(R.string.enter_password) to onSignIn
                    } else {
                        stringResource(R.string.reconnect) to onRetry
                    }
                    else -> stringResource(R.string.reconnect) to onRetry
                }
                GlassButton(
                    label,
                    onClick = action,
                    primary = setupLabel == null,
                    accent = if (warning) MaterialTheme.colorScheme.error else accent,
                    modifier = Modifier.weight(1.4f).testTag("session:primary_action"),
                )
            }
        }
    }
}

/** Marks the terminal and transcript box among [SessionColumn]'s children. */
private object ContentSlot

/** The pane and Herdr program a harness card was opened for; null [program] is a shell. */
private data class HarnessCardKey(val pane: String?, val program: String?)

private data class SessionPresentation(val view: ShellView, val pane: String, val chat: Boolean, val probed: Boolean, val memory: io.github.erikfrish.herdline.ui.chat.ChatMemory)

/** The outage strip's words, kept so the strip leaving does not change them mid-fade. */
private data class OutageWords(val title: String, val detail: String, val retrying: Boolean)

/**
 * The session column: what comes before the [ContentSlot] child stacks on
 * top at full width; what comes after it is the composer. That goes under
 * the content, or, with a [side] width, into a column of that width at the
 * bottom right, beside the content, which then keeps the full height (J2).
 * One tree for both, so the terminal view and the draft survive the switch.
 * [onRoom] hears the height under the header, before the content is measured.
 */
@Composable
private fun SessionColumn(side: Dp?, modifier: Modifier, onRoom: (Int) -> Unit, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val at = measurables.indexOfFirst { it.layoutId == ContentSlot }
        var top = 0
        val header = measurables.take(if (at < 0) measurables.size else at).map { m ->
            m.measure(Constraints(maxWidth = width, maxHeight = max(0, height - top))).also { top += it.height }
        }
        if (at < 0) {
            return@Layout layout(width, height) {
                var y = 0
                header.forEach { it.place(0, y); y += it.height }
            }
        }
        val left = max(0, height - top)
        onRoom(left)
        val sidePx = side?.roundToPx()?.coerceAtMost(width)
        val composerWidth = sidePx ?: width
        var composerHeight = 0
        val composer = measurables.drop(at + 1).map { m ->
            val bounds = Constraints(minWidth = if (sidePx != null) composerWidth else 0, maxWidth = composerWidth, maxHeight = max(0, left - composerHeight))
            m.measure(bounds).also { composerHeight += it.height }
        }
        val body = measurables[at].measure(
            if (sidePx != null) Constraints.fixed(width - sidePx, left) else Constraints.fixed(width, max(0, left - composerHeight)),
        )
        layout(width, height) {
            var y = 0
            header.forEach { it.place(0, y); y += it.height }
            body.place(0, y)
            var composerY = if (sidePx != null) y + left - composerHeight else y + body.height
            val composerX = if (sidePx != null) width - sidePx else 0
            composer.forEach { it.place(composerX, composerY); composerY += it.height }
        }
    }
}

/**
 * Where the composer is for a program whose history Chat only shows
 * (design NIGHT-READONLY-HARNESS section 1): plain text, not tappable;
 * the mode toggle above is the way to Terminal. [subline], under it, says
 * why this one is read only. One TalkBack node, no live region, no
 * animation, never cut short.
 */
@Composable
private fun ReadOnlyFooter(agent: String, accent: Color, sendReason: String? = null, subline: String? = null) {
    val colors = chatColors(accent)
    // Where the card says why Send is not here (§3.5), that line, read as is.
    val spoken = (sendReason ?: stringResource(R.string.chat_readonly_footer_spoken, agent)) + subline?.let { "\n$it" }.orEmpty()
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.bg)
            .navigationBarsPadding()
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 13.dp)
            .clearAndSetSemantics { contentDescription = spoken }
            .testTag("chat:readonly"),
    ) {
        Text(sendReason ?: stringResource(R.string.chat_readonly_footer), style = ChatType.body.copy(color = colors.muted))
        subline?.let { Text(it, style = ChatType.meta.copy(color = colors.muted), modifier = Modifier.testTag("chat:readonly:subline")) }
    }
}

/** The windows a session on screen holds awake, and by how many sessions: two overlap while one cross-fades into the next. */
private val awakeHolds = java.util.WeakHashMap<Window, Int>()

/**
 * Keep screen on, while this session is composed: the activity window's own FLAG_KEEP_SCREEN_ON, set and cleared
 * here alone. A view's keepScreenOn only adds a derived flag to the window's layout params; once those were applied
 * again as the client's own flags, ViewRootImpl kept the window awake after the view cleared it.
 * Released when it turns off or the session leaves for Nodes or Settings.
 */
@Composable
private fun KeepScreenOn(on: Boolean) {
    val host = LocalView.current
    DisposableEffect(on, host) {
        val window = if (on) {
            generateSequence(host.context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()?.window
        } else {
            null
        }
        if (window != null) {
            awakeHolds[window] = (awakeHolds[window] ?: 0) + 1
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            if (window != null) {
                val left = (awakeHolds[window] ?: 1) - 1
                if (left > 0) {
                    awakeHolds[window] = left
                } else {
                    awakeHolds.remove(window)
                    // Window.setFlags always dispatches its attributes, so this also replaces a stale client flag.
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
    }
}

/**
 * The pane this phone holds interactively on herdr-core, so the core sizes it here: the one Terminal shows, as
 * before, or in Chat on herdr-core only the pane read here once a Fit tap named it ([fitPane]). Null releases it.
 */
internal fun coreControlPane(
    chatMode: Boolean,
    closed: Boolean,
    connected: Boolean,
    desktopPane: String?,
    desktopInteractive: Boolean?,
    core: Boolean,
    readPane: String?,
    readInteractive: Boolean?,
    fitPane: String?,
): String? = when {
    closed || !connected -> null
    !chatMode -> desktopPane?.takeIf { desktopInteractive != null }
    core && readInteractive != null && fitPane != null && fitPane == readPane -> fitPane
    else -> null
}

/**
 * A Fit outlives nothing that released it: once Chat is left or [controlPane] is not the fitted pane, the Fit is
 * gone for good, and only another tap takes the pane again.
 */
internal fun keptFit(chatMode: Boolean, fitPane: String?, controlPane: String?): String? =
    fitPane?.takeIf { chatMode && it == controlPane }

/** What a Fit tap on [pane] holds: herdr-core only; Herdr sizes the pane on the focus alone. */
internal fun fitAfterTap(core: Boolean, pane: String): String? = pane.takeIf { core }

/** Whether a resume of [controlPane]'s hold asks for it again: always in Terminal, in Chat only while still fitted. */
internal fun resumeTakes(chatMode: Boolean, controlPane: String, fitPane: String?): Boolean =
    !chatMode || fitPane == controlPane
