/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline.ui

import androidx.compose.runtime.LaunchedEffect
import android.Manifest
import android.app.UiModeManager
import androidx.annotation.RequiresApi
import android.content.Context
import android.app.ActivityManager
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import io.github.erikfrish.herdline.ui.components.glide
import io.github.erikfrish.herdline.ui.components.motionAllowed
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.runtime.IntState
import androidx.compose.ui.platform.LocalFocusManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.delay
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.testTagsAsResourceId
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.data.DraftStore
import io.github.erikfrish.herdline.ui.session.ShareOutcome
import io.github.erikfrish.herdline.ui.session.chatReadable
import io.github.erikfrish.herdline.ui.session.shareToAgent
import io.github.erikfrish.herdline.ui.session.startFailureText
import io.github.erikfrish.herdline.ui.session.startSharedChat
import androidx.lifecycle.lifecycleScope
import androidx.compose.material3.SnackbarResult
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.data.AppLanguages
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.data.IconVariants
import io.github.erikfrish.herdline.data.drawableRes
import io.github.erikfrish.herdline.data.Density as UiDensity
import io.github.erikfrish.herdline.ui.components.PasswordsDialog
import io.github.erikfrish.herdline.data.DiscoveredBackend
import io.github.erikfrish.herdline.data.cloneNodeForBackend
import io.github.erikfrish.herdline.data.hostKey
import io.github.erikfrish.herdline.data.missingHostBackends
import io.github.erikfrish.herdline.data.parseDiscoveredBackends
import io.github.erikfrish.herdline.ui.nodes.HostBackendsSheet
import io.github.erikfrish.herdline.ui.nodes.ImportConfigScreen
import io.github.erikfrish.herdline.ui.nodes.NodeEditor
import io.github.erikfrish.herdline.ui.nodes.NodesNavigation
import io.github.erikfrish.herdline.ui.nodes.NodesScreen
import io.github.erikfrish.herdline.ui.session.SessionScreen
import io.github.erikfrish.herdline.ui.settings.SettingsScreen
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import io.github.erikfrish.herdline.ui.theme.NodeColors
import io.github.erikfrish.herdline.ui.theme.dynamicColor
import io.github.erikfrish.herdline.ui.theme.isDark
import io.github.erikfrish.herdline.ui.theme.uiNightMode
import io.github.erikfrish.herdline.ui.theme.palette
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.ui.draw.alpha
import android.content.res.Configuration
import io.github.erikfrish.herdline.data.Settings
import io.github.erikfrish.herdline.ui.terminal.ExtraKeysRow
import io.github.erikfrish.herdline.ui.terminal.extraKeysFrom
import io.github.erikfrish.herdline.ui.session.extraKeyRowCount
import io.github.erikfrish.herdline.ui.chat.ChatMemories
import io.github.erikfrish.herdline.ui.chat.LocalCodeHighlight
import io.github.erikfrish.herdline.ui.theme.LocalCompact
import io.github.erikfrish.herdline.ui.theme.terminalScheme
import io.github.erikfrish.herdline.data.SessionKey
import io.github.erikfrish.herdline.data.SessionPlace
import io.github.erikfrish.herdline.ui.session.ModeSwitch
import io.github.erikfrish.herdline.ui.session.PlaceButton
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.ui.glass.GlassButton
import io.github.erikfrish.herdline.ui.glass.GlassSnackbarHost
import io.github.erikfrish.herdline.ui.glass.menuColor
import io.github.erikfrish.herdline.ui.places.DrawerActions
import io.github.erikfrish.herdline.ui.places.DrawerContent
import io.github.erikfrish.herdline.ui.places.Here
import io.github.erikfrish.herdline.ui.places.PromptHost
import io.github.erikfrish.herdline.ui.places.ShortcutLink
import io.github.erikfrish.herdline.ui.places.pickSpace
import io.github.erikfrish.herdline.ui.places.requestShortcut
import io.github.erikfrish.herdline.ui.places.retireStaleShortcuts
import io.github.erikfrish.herdline.ui.places.spaceEntry
import io.github.erikfrish.herdline.ui.places.rememberPlaces
import io.github.erikfrish.herdline.ui.session.MenuButton
import io.github.erikfrish.herdline.ui.session.PaneRequest
import io.github.erikfrish.herdline.ui.session.Prompt

class MainActivity : ComponentActivity() {
    private val opened = mutableStateOf<OpenTarget?>(null)
    private val drawerRequested = mutableStateOf(false)
    // Text and images another app shared in, waiting for the user to pick the agent that gets them. They are kept
    // across a recreation (below) and are dropped only by a pick or by the user closing the picker.
    private val shared = mutableStateOf<PendingShare?>(null)
    // What of [shared] is on its way into a draft now: always its beginning, since newer shares are appended.
    private val delivering = mutableStateOf<PendingShare?>(null)

    // Image shares not copied yet, oldest first, copied one at a time; a recreation meanwhile starts them over.
    private val incoming = ArrayDeque<Intent>()
    // Bumped when a notification opens a place: Root lets go of the focused field, so no keyboard is left up.
    private val imeDismissals = mutableIntStateOf(0)

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguages.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) fadeSplash()
        if (savedInstanceState == null) {
            handleShare(intent)
        } else {
            savedInstanceState.getString(STATE_SHARE)?.let {
                val images = savedInstanceState.getStringArrayList(STATE_SHARE_IMAGES).orEmpty()
                // The state may be older than the delivery under way: what a draft took meanwhile is not offered again.
                shared.value = restoredShare(
                    PendingShare(it, savedInstanceState.getBoolean(STATE_SHARE_EXTERNAL), images),
                    savedInstanceState.getInt(STATE_SHARE_SENDING_CHARS), savedInstanceState.getInt(STATE_SHARE_SENDING_IMAGES),
                ) { sending -> alreadyShared(DraftStore.get(applicationContext), sending) }
            }
            androidx.core.os.BundleCompat.getParcelableArrayList(savedInstanceState, STATE_SHARE_INCOMING, Intent::class.java)?.forEach(::handleShare)
        }
        // Images reach [shared] only once copied, but their launch is a share's from the start.
        val shareLaunch = shared.value != null || incoming.isNotEmpty()
        handle(intent)
        val app = application as HerdlineApp
        // A cold start brings the host it will show up now, before the first frame, so the link opens
        // while the screen composes instead of after it (Root's launch effect then finds it attached).
        // A share arrived cold shows the picker with a Connect for each host; nothing connects before the user says so.
        if (savedInstanceState == null && !shareLaunch) preconnect(app)
        setContent {
            val settings by app.settings.settings.collectAsState()
            // Recents follows the selected icon: this re-runs on every variant
            // change and on recreation, so in-flight tasks change with it too.
            DisposableEffect(settings.iconVariant) {
                val task = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ActivityManager.TaskDescription.Builder().setLabel(getString(R.string.app_name)).setIcon(settings.iconVariant.drawableRes).build()
                } else {
                    ActivityManager.TaskDescription(getString(R.string.app_name), IconVariants.currentIcon(app), 0)
                }
                setTaskDescription(task)
                onDispose {}
            }
            // The system keeps the in-app Light/Dark for the starting window and splash of the next cold start.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                LaunchedEffect(settings.themeMode) { getSystemService(UiModeManager::class.java).setApplicationNightMode(settings.themeMode.uiNightMode) }
            }
            val dark = settings.themeMode.isDark(isSystemInDarkTheme())
            // System bar icons follow the app's theme, not the system's, so a
            // light theme on a dark system keeps dark, readable icons.
            DisposableEffect(dark) {
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose {}
            }
            val accent = settings.accent.takeIf { it != 0 }?.let { NodeColors.of(it - 1) }
            HerdlineTheme(dark = dark, palette = settings.palette, accent = accent, dynamic = settings.dynamicColor, compact = settings.density == UiDensity.Compact) {
                // The interface scales on its own; the terminal sizes its text
                // in sp from the view's resources, which this does not touch.
                val base = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(base.density * settings.uiScale, base.fontScale), LocalCodeHighlight provides settings.codeHighlight) {
                    // Test tags double as resource ids, so UiAutomator end-to-end tests can find them.
                    Box(Modifier.semantics { testTagsAsResourceId = true }) {
                        Root(app, dark, opened, drawerRequested, imeDismissals, shared, delivering, shareLaunch)
                    }
                }
            }
        }
    }

    private fun preconnect(app: HerdlineApp) {
        val start = startRoute(app.nodes.nodes.value, app.targets.last.value)
        val node = coldStartHost(opened.value?.node, start)?.let(app.nodes::get) ?: return
        if (opened.value == null && node.id in app.targets.disconnected.value) return
        if (app.connection(node.id) != null || app.passwordsToAsk(node).isNotEmpty()) return
        val systemDark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        app.connect(node, emptyMap(), app.settings.settings.value.themeMode.isDark(systemDark))
    }

    /**
     * The splash already wears the first screen's page, so it goes at once when the first frame is up:
     * no fading mark between the splash and the screen, whose own skeleton is the one transition.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun fadeSplash() = splashScreen.setOnExitAnimationListener { view ->
        view.remove()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        shared.value?.let {
            outState.putString(STATE_SHARE, it.text)
            outState.putBoolean(STATE_SHARE_EXTERNAL, it.external)
            outState.putStringArrayList(STATE_SHARE_IMAGES, ArrayList(it.images))
            delivering.value?.let { sending ->
                outState.putInt(STATE_SHARE_SENDING_CHARS, sending.text.length)
                outState.putInt(STATE_SHARE_SENDING_IMAGES, sending.images.size)
            }
        }
        if (incoming.isNotEmpty()) outState.putParcelableArrayList(STATE_SHARE_INCOMING, ArrayList(incoming))
    }

    /**
     * Takes the plain text ([Intent.EXTRA_TEXT]) or the images another app shares as a pending share: nothing reaches
     * a draft, is sent or connected until the user picks a destination. Anything else, and an empty share, is ignored;
     * a share too big to hold and images that can't be read are said aloud.
     */
    private fun handleShare(intent: Intent?) {
        intent ?: return
        if (isTextShare(intent.action, intent.type)) {
            val text = sharedText(intent)
            if (text.isNotBlank()) addShare(text, emptyList())
        } else if (isImageShare(intent.action, intent.type)) {
            val uris = sharedImageUris(intent)
            if (uris.isEmpty()) return
            // Only what a share needs is queued, within limits: the queue is saved with the activity's state.
            // One past each limit is kept, so what was left out is still said.
            val text = sharedText(intent).take(SHARE_MAX_CHARS + 1)
            if (incoming.size >= MAX_INCOMING || incoming.sumOf { sharedText(it).length } + text.length > SHARE_MAX_CHARS + 1) {
                shareToast(R.string.transfer_too_long)
                return
            }
            incoming.addLast(
                Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").putExtra(Intent.EXTRA_TEXT, text)
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris.take(io.github.erikfrish.herdline.data.MAX_ATTACHMENTS + 1))),
            )
            if (incoming.size == 1) copyIncoming()
        }
    }

    private fun sharedText(intent: Intent) = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()

    private fun copyIncoming() {
        lifecycleScope.launch {
            while (true) {
                val next = incoming.firstOrNull() ?: break
                val uris = sharedImageUris(next)
                val images = keepSharedImages(applicationContext, uris, shared.value?.images.orEmpty())
                incoming.removeFirst()
                if (images.size < uris.size) shareToast(R.string.transfer_images_left_out)
                val text = sharedText(next)
                if (images.isNotEmpty() || text.isNotBlank()) addShare(text.takeIf { it.isNotBlank() }.orEmpty(), images)
            }
        }
    }

    private fun addShare(text: String, images: List<String>) {
        val merged = mergedShare(shared.value, text, external = true, images = images)
        if (merged != null) {
            shared.value = merged
            return
        }
        shareToast(R.string.transfer_too_long)
        if (images.isNotEmpty()) lifecycleScope.launch { dropSharedImages(applicationContext, images) }
    }

    private fun shareToast(message: Int) = android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
        // A notification opens a tab or the drawer, never a composer the user asked for: a keyboard left up
        // from before (the drawer's Jump search, a composer) goes.
        if (handle(intent)) {
            WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
            imeDismissals.intValue++
        }
    }

    /** Applies the intent's destination; whether it named one. */
    private fun handle(intent: Intent?): Boolean {
        intent ?: return false
        // A share names no place: its extras are another app's and never open a host or pane.
        if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) return false
        when (val target = launchTarget(
            intent.getStringExtra(EXTRA_NODE), intent.getStringExtra(EXTRA_PANE),
            intent.getBooleanExtra(EXTRA_CHAT, false), intent.getBooleanExtra(EXTRA_AGENTS, false),
        )) {
            is LaunchTarget.Session -> {
                val link = ShortcutLink.read(intent)
                if (link != null && (application as HerdlineApp).nodes.get(target.node) == null) {
                    // A shortcut to a host that was deleted: say so and show the places that exist.
                    android.widget.Toast.makeText(this, R.string.shortcut_host_gone, android.widget.Toast.LENGTH_LONG).show()
                    opened.value = null
                    drawerRequested.value = true
                } else {
                    opened.value = OpenTarget(target.node, target.pane, target.chat, link)
                }
            }
            LaunchTarget.Drawer -> {
                opened.value = null
                drawerRequested.value = true
            }
            null -> return false
        }
        return true
    }

    override fun onStart() {
        super.onStart()
        val app = application as HerdlineApp
        app.foreground = true
        // Back in front after sleep: a link that died meanwhile shows it within seconds and reconnects.
        app.checkLinks()
        // At most daily; a process kept alive by a connection still rechecks.
        app.scope.launch { app.updates.check(force = false) }
    }

    override fun onStop() {
        (application as HerdlineApp).foreground = false
        super.onStop()
    }

    companion object {
        private const val EXTRA_NODE = "node"
        private const val EXTRA_PANE = "pane"
        private const val EXTRA_CHAT = "chat"
        private const val EXTRA_AGENTS = "agents"
        private const val STATE_SHARE = "share"
        private const val STATE_SHARE_EXTERNAL = "share_external"
        private const val STATE_SHARE_IMAGES = "share_images"
        private const val STATE_SHARE_SENDING_CHARS = "share_sending_chars"
        private const val STATE_SHARE_SENDING_IMAGES = "share_sending_images"
        private const val STATE_SHARE_INCOMING = "share_incoming"

        /** The most image shares waiting to be copied at once. */
        private const val MAX_INCOMING = 10

        /** Opens [pane] of [nodeId] (the session alone when [pane] is null) and, for a pane, Chat if it has Chat. */
        fun intent(context: Context, nodeId: String, pane: String?) = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_NODE, nodeId)
            .putExtra(EXTRA_PANE, pane)
            .putExtra(EXTRA_CHAT, pane != null)

        /** Opens the drawer, which lists what needs the user first. */
        fun agentsIntent(context: Context) = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_AGENTS, true)
    }
}

/** How long a new chat for a share is given to become readable before the picker says so. */
private const val NEW_CHAT_READY_MS = 30_000L

/** A session to open: [pane] focused in it, and Chat on that pane when [chat] and the pane has Chat. */
internal data class OpenTarget(val node: String, val pane: String?, val chat: Boolean = false, val shortcut: ShortcutLink? = null)

/** Where a launching intent's extras lead. */
internal sealed interface LaunchTarget {
    data class Session(val node: String, val pane: String?, val chat: Boolean) : LaunchTarget
    data object Drawer : LaunchTarget
}

/**
 * Whether the root brings [host] up by itself (a launch, or the host shown losing its link record): only when it is
 * not [attached] and the user did not disconnect it ([left], from the drawer or a Hosts card), until they connect it.
 */
internal fun launchConnects(host: String, attached: Boolean, left: Set<String>): Boolean = !attached && host !in left

/**
 * The destination the extras of a launching intent name: a node's session
 * (Chat only with a pane), else the drawer (a summary notification), else none
 * (a plain launch keeps whatever was open).
 */
internal fun launchTarget(node: String?, pane: String?, chat: Boolean, agents: Boolean): LaunchTarget? = when {
    node != null -> LaunchTarget.Session(node, pane, chat && pane != null)
    agents -> LaunchTarget.Drawer
    else -> null
}

/** The form routes: the node editor and import. */
internal fun isForm(route: String): Boolean = route == "import" || route.startsWith("edit:")

/**
 * The form routes in [old] that [next] no longer holds. A form that left the
 * stack, by Back, Save, Discard or a jump to another destination (a
 * notification opening a session), must open empty next time, so its saved
 * state is dropped; every other route keeps its state for when it is shown again.
 */
internal fun formsLeaving(old: List<String>, next: List<String>): Set<String> =
    old.filter { isForm(it) && it !in next }.toSet()

/** The session is always the root, even before a host is saved. */
internal const val MAIN = "main"

private const val OPEN_HOLD_MS = 3_000L

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Root(
    app: HerdlineApp, dark: Boolean, opened: MutableState<OpenTarget?>, drawerRequested: MutableState<Boolean>, imeDismissals: IntState,
    shared: MutableState<PendingShare?>, delivering: MutableState<PendingShare?>, shareLaunch: Boolean,
) {
    var stack by rememberSaveable(
        stateSaver = Saver(save = { routes -> routes.joinToString(" ") }, restore = { saved -> saved.split(" ") }),
    ) { mutableStateOf(listOf(MAIN)) }
    val saved = rememberSaveableStateHolder()
    var askPasswords by rememberSaveable { mutableStateOf<String?>(null) }
    val connections by app.connections.collectAsState()
    val nodes by app.nodes.nodes.collectAsState()
    val last by app.targets.last.collectAsState()
    // A launch that came with a share connects nothing by itself: the picker has a Connect for each host.
    val holdLaunch = remember { shareLaunch }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val fullWindow = rememberWindowClass()
    val scope = rememberCoroutineScope()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val places = rememberPlaces(app)
    var drawerSeq by rememberSaveable { mutableIntStateOf(0) }
    var drawerHost by rememberSaveable { mutableStateOf<String?>(null) }
    var promptFor by remember { mutableStateOf<Pair<String, Prompt>?>(null) }
    var discoveredOffer by remember { mutableStateOf<Pair<Node, List<DiscoveredBackend>>?>(null) }
    val probedHosts = remember(app) { mutableSetOf<String>() }
    val snackbar = remember { SnackbarHostState() }
    var request by remember { mutableStateOf<PaneRequest?>(null) }
    var requests by remember { mutableIntStateOf(0) }
    val left by app.targets.disconnected.collectAsState()
    val route = stack.last()
    val onMain = route == MAIN
    val canPin = fullWindow == WindowClass.Expanded && nodes.isNotEmpty()
    val pinned = canPin && onMain && app.settings.settings.collectAsState().value.drawerPinned
    LaunchedEffect(pinned) { if (pinned) drawer.snapTo(DrawerValue.Closed) }
    var managing by rememberSaveable { mutableStateOf(false) }
    var opening by remember { mutableStateOf<String?>(null) }
    // A notification opened a place: the field that had the keyboard lets go of it (MainActivity.onNewIntent).
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun hideKeyboard() {
        focus.clearFocus(force = true)
        keyboard?.hide()
    }
    LaunchedEffect(imeDismissals.intValue) {
        if (imeDismissals.intValue > 0) hideKeyboard()
    }

    // Where the session is: the host the user picked, else the one last viewed (or used last).
    var current by rememberSaveable { mutableStateOf<String?>(null) }
    val start = remember(nodes, last) { startRoute(nodes, last) }
    val here = current?.takeIf { id -> nodes.any { it.id == id } } ?: (start as? Start.Session)?.nodeId
    // Keep the current session's pane presentations while a settings page replaces it.
    val chatMemories = remember(here, here?.let { connections[it]?.node?.session }) { ChatMemories() }

    fun replace(next: List<String>) {
        formsLeaving(stack, next).forEach(saved::removeState)
        stack = next
    }
    fun push(route: String) {
        if (stack.last() != route) stack = stack + route
    }
    fun pop() {
        if (stack.size > 1) replace(stack.dropLast(1))
    }
    fun closeDrawer() {
        opening = null
        if (pinned) managing = false
        if (!pinned && (drawer.currentValue == DrawerValue.Open || drawer.targetValue == DrawerValue.Open)) scope.launch { drawer.close() }
    }
    fun openDrawer(host: String?) {
        hideKeyboard()
        managing = false
        drawerHost = host
        drawerSeq++
        if (!pinned) scope.launch { drawer.open() }
    }

    // Keep the drawer in front until the first real frame, but never hide a slow link indefinitely.
    LaunchedEffect(opening) {
        if (opening != null) {
            delay(OPEN_HOLD_MS)
            closeDrawer()
        }
    }
    fun connect(node: Node) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        current = node.id
        val live = app.connection(node.id)?.isOpen == true
        if (!live && app.passwordsToAsk(node).isNotEmpty()) {
            askPasswords = node.id
            return
        }
        app.connect(node, emptyMap(), dark)
    }

    /** Shows [pane] of [nodeId]: this host's session goes there at once, another host's opens in its place. */
    fun openPane(nodeId: String, pane: String?, key: String? = null) {
        replace(listOf(MAIN))
        closeDrawer()
        if (nodeId == here && connections.containsKey(nodeId) && pane != null) {
            request = PaneRequest(pane, key?.removePrefix("t:")?.takeIf { key.startsWith("t:") }, ++requests)
        } else {
            current = nodeId
            opened.value = OpenTarget(nodeId, pane)
            if (!connections.containsKey(nodeId)) app.nodes.get(nodeId)?.let { connect(it) }
        }
    }

    fun disconnectHost(nodeId: String) {
        if (opening == nodeId) opening = null
        if (opened.value?.node == nodeId) opened.value = null
        app.disconnect(nodeId)
    }

    // A cold launch brings the host last viewed up; its session screen shows the progress, or the offline state.
    LaunchedEffect(here, connections.containsKey(here)) {
        val id = here ?: return@LaunchedEffect
        if (holdLaunch || !launchConnects(id, connections.containsKey(id), left)) return@LaunchedEffect
        app.nodes.get(id)?.let { node ->
            if (app.passwordsToAsk(node).isEmpty()) app.connect(node, emptyMap(), dark) else askPasswords = id
        }
    }

    // A summary notification opens the drawer, once.
    LaunchedEffect(drawerRequested.value) {
        if (drawerRequested.value) {
            drawerRequested.value = false
            replace(listOf(MAIN))
            openDrawer(null)
        }
    }

    // A notification or deep link opens the pane on the session with the drawer closed. A cold start has no
    // connection yet: the node comes up first and the pane opens once it is there.
    LaunchedEffect(opened.value, connections) {
        val target = opened.value ?: return@LaunchedEffect
        val (nodeId, pane, _) = target
        if (!connections.containsKey(nodeId)) {
            app.nodes.get(nodeId)?.let { node ->
                if (app.passwordsToAsk(node).isEmpty()) app.connect(node, emptyMap(), dark) else askPasswords = nodeId
            }
            return@LaunchedEffect
        }
        if (here != nodeId || stack.size > 1 || drawer.currentValue == DrawerValue.Open) {
            replace(listOf(MAIN))
            closeDrawer()
            current = nodeId
        }
        // A shortcut resolves its workspace once the host's view is there (below); the others have nothing more to wait for.
        if (pane == null && target.shortcut == null) opened.value = null
    }

    // A pinned shortcut names a host and maybe a workspace: its focused tab opens once the host's view is in. A
    // workspace that is gone (or renamed twice over) falls back to the host's own session.
    LaunchedEffect(opened.value, places.value, connections) {
        val target = opened.value ?: return@LaunchedEffect
        val link = target.shortcut ?: return@LaunchedEffect
        val host = places.value.hosts.firstOrNull { it.nodeId == target.node }
        if (!connections.containsKey(target.node) || host == null || host.loading) return@LaunchedEffect
        val entry = pickSpace(host.spaces, link.spaceId, link.spaceLabel)?.let(::spaceEntry)
        // A host that is offline has no view to resolve against: its session screen says so.
        val named = link.spaceId != null || link.spaceLabel != null
        if (named && entry == null && !host.offline) scope.launch { snackbar.showSnackbar(app.getString(R.string.shortcut_workspace_gone)) }
        if (entry != null) {
            openPane(target.node, entry.second.id, entry.first.key)
            if (opened.value?.shortcut != null && opened.value?.pane == null) opened.value = null
        } else {
            replace(listOf(MAIN))
            closeDrawer()
            current = target.node
            opened.value = null
        }
    }
    LaunchedEffect(nodes) {
        val ids = nodes.mapTo(HashSet()) { it.id }
        withContext(Dispatchers.Default) { retireStaleShortcuts(app, ids) }
    }
    // Once any host connects, probe once per SSH machine for other installed/running backends and offer to add them.
    LaunchedEffect(connections) {
        for ((_, conn) in connections) {
            launch {
                conn.state.collect { st ->
                    if (st !is Connection.State.Connected) return@collect
                    val key = hostKey(conn.node)
                    if (!probedHosts.add(key)) return@collect
                    val raw = conn.probeBackends()
                    val missing = missingHostBackends(
                        source = conn.node,
                        existing = app.nodes.nodes.value,
                        discovered = parseDiscoveredBackends(raw),
                        dismissed = app.hostDiscovery.dismissed(),
                    )
                    if (missing.isNotEmpty() && discoveredOffer == null) {
                        discoveredOffer = conn.node to missing
                    }
                }
            }
        }
    }

    fun selectHost(node: Node) {
        if (pinned || (node.id == here && app.connection(node.id) != null) || app.passwordsToAsk(node).isNotEmpty()) {
            closeDrawer()
            managing = false
        } else {
            opening = node.id
        }
        connect(node)
    }
    fun connectFromDrawer(node: Node) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        val live = app.connection(node.id)?.isOpen == true
        if (!live && app.passwordsToAsk(node).isNotEmpty()) {
            askPasswords = node.id
            return
        }
        app.connect(node, emptyMap(), dark)
    }
    fun fromMenu(page: String) {
        focus.clearFocus(force = true)
        if (pinned) {
            closeDrawer()
            push(page)
        } else {
            opening = null
            scope.launch {
                drawer.close()
                push(page)
            }
        }
    }
    val navigation = object : NodesNavigation {
        override fun open(node: Node) = selectHost(node)
        override fun edit(node: Node?) = fromMenu("edit:${node?.id.orEmpty()}")
        override fun importConfig() = fromMenu("import")
        override fun settings() = fromMenu("settings")
        override fun disconnect(node: Node) = disconnectHost(node.id)
    }

    val latestActions = rememberUpdatedState(
        DrawerActions(
            openPane = { node, pane, key -> key?.let { app.targets.visited(node, it) }; openPane(node, pane, key) },
            prompt = { node, p -> promptFor = node to p },
            pin = { node, key -> app.targets.togglePin(node, key) },
            unarchive = { node, id -> app.connection(node)?.unarchiveTab(id) },
            connect = ::connectFromDrawer,
            disconnect = navigation::disconnect,
            edit = navigation::edit,
            hosts = { managing = true },
            addHost = { navigation.edit(null) },
            settings = navigation::settings,
            importConfig = navigation::importConfig,
            shortcut = { node, space -> if (!requestShortcut(app, node, space)) scope.launch { snackbar.showSnackbar(app.getString(R.string.shortcut_failed)) } },
        )
    )
    // One stable set for the drawer that runs this composition's lambdas: they read `here`, which a set made once would keep stale.
    val actions: DrawerActions = remember(app) { DrawerActions.following { latestActions.value } }

    val back = rootBack(stack, drawerOpen = drawer.currentValue == DrawerValue.Open)
    // B6: Back follows the finger. While the gesture runs the page shrinks toward 0.92 and leans 8 dp the
    // way the finger goes; a release goes back, a cancel springs the page home with Glide.
    val backPull = remember { Animatable(0f) }
    var backFromLeft by remember { mutableStateOf(true) }
    val backScope = rememberCoroutineScope()
    val backMotion = motionAllowed()
    PredictiveBackHandler(enabled = back != null) { events ->
        try {
            events.collect { e ->
                backFromLeft = e.swipeEdge == BackEventCompat.EDGE_LEFT
                if (backMotion) backPull.snapTo(e.progress)
            }
            backPull.snapTo(0f)
            back?.let(::replace)
        } catch (cancel: kotlin.coroutines.cancellation.CancellationException) {
            backScope.launch { backPull.animateTo(0f, glide()) }
            throw cancel
        }
    }
    BackHandler(enabled = drawer.currentValue == DrawerValue.Open) { closeDrawer() }
    // Deeper handlers (sheets, dialogs, the session's own) register later and win; what reaches here opens the drawer.
    BackHandler(enabled = onMain && backOpensDrawer(stack, pinned, drawer.currentValue == DrawerValue.Open, managing)) { openDrawer(here) }

    BackHandler(enabled = managing && (pinned || drawer.currentValue == DrawerValue.Open)) { managing = false }
    @Composable
    fun Screen(target: String) {
        when {
            target == "settings" -> SettingsScreen(app, onBack = { pop() })
            target == "import" -> ImportConfigScreen(app, onDone = { pop() })
            target.startsWith("edit:") -> NodeEditor(app, app.nodes.get(target.removePrefix("edit:").ifEmpty { null }), onDone = { pop() })
            here == null -> IdleSession(
                node = null, needsYou = { 0 }, connecting = false, look = null,
                settings = app.settings.settings.collectAsState().value, dark = dark,
                onMenu = { openDrawer(null) }, onConnect = { openDrawer(null) },
                firstRun = navigation.takeIf { nodes.isEmpty() },
            )
            else -> {
                val nodeId = here
                val connection = connections[nodeId]
                if (connection == null) {
                    IdleSession(
                        node = app.nodes.get(nodeId), needsYou = { places.value.needsYou },
                        // Not left by the user: the launch effect above connects it at once, so no Connect screen flashes by.
                        connecting = !holdLaunch && launchConnects(nodeId, attached = false, left = left),
                        look = app.targets.places.collectAsState().value[SessionKey(nodeId, app.nodes.get(nodeId)?.session ?: "default")],
                        settings = app.settings.settings.collectAsState().value, dark = dark,
                        onMenu = { openDrawer(nodeId) }, onConnect = { app.nodes.get(nodeId)?.let(::connect) },
                    )
                } else {
                    androidx.compose.runtime.key(connection.node.session) {
                        val requested = opened.value?.takeIf { it.node == nodeId }
                        SessionScreen(
                            app = app,
                            chatMemories = chatMemories,
                            connection = connection,
                            focusPane = requested?.pane,
                            focusChat = requested?.chat == true,
                            onFocusPaneRead = { if (opened.value == requested) opened.value = null },
                            request = request,
                            onRequestHandled = { handled -> if (request == handled) request = null },
                            dark = dark,
                            onLeave = { opened.value = null },
                            onMenu = { host -> openDrawer(if (host) nodeId else null) },
                            needsYou = { places.value.needsYou },
                            onContent = { if (opening == nodeId) closeDrawer() },
                            onEditHost = { id -> fromMenu("edit:$id") },
                            showGesturesHint = shared.value == null,
                        )
                    }
                }
            }
        }
    }

    val unscale = uiUnscale()
    val width = (LocalConfiguration.current.screenWidthDp * unscale).dp
    val density = LocalDensity.current
    // The sheet stays composed while closed: its working glyphs stand still there and ask for no frames (LocalShown).
    val drawerShown by remember(drawer) {
        androidx.compose.runtime.derivedStateOf {
            drawer.currentValue == DrawerValue.Open || DrawerDrag.of(drawer).progress(DrawerValue.Closed, DrawerValue.Open) > 0f
        }
    }
    LaunchedEffect(drawerShown) {
        if (drawerShown && !pinned) {
            hideKeyboard()
        } else if (!drawerShown && !pinned) {
            managing = false
            opening = null
        }
    }
    @Composable
    fun Sidebar() {
        ModalDrawerSheet(
            modifier = Modifier.width(minOf(width * 0.85f, 360.dp)),
            drawerContainerColor = menuColor(), windowInsets = WindowInsets(0),
        ) {
            if (managing) {
                NodesScreen(app, navigation, onBack = { managing = false }, opening = opening)
            } else {
                CompositionLocalProvider(io.github.erikfrish.herdline.ui.components.LocalShown provides (pinned || drawerShown)) {
                    DrawerContent(
                        app = app, places = places.value,
                        here = here?.let { id -> last?.takeIf { it.nodeId == id }?.pane?.let { Here(id, it) } },
                        openSeq = drawerSeq, scrollHost = drawerHost, actions = actions,
                        pinned = pinned, onPinDrawer = if (!canPin) null else ({
                            closeDrawer()
                            app.settings.update { it.copy(drawerPinned = !pinned) }
                        }),
                    )
                }
            }
        }
    }
    val transfer: (String) -> Unit = remember(shared) {
        { text ->
            val merged = mergedShare(shared.value, text, external = false)
            if (merged == null) scope.launch { snackbar.showSnackbar(app.getString(R.string.transfer_too_long)) } else shared.value = merged
        }
    }
    CompositionLocalProvider(LocalAgentTransfer provides transfer) {
    Row(Modifier.fillMaxSize()) {
        if (pinned) Sidebar()
        ModalNavigationDrawer(
            modifier = Modifier.weight(1f), drawerState = drawer,
            gesturesEnabled = onMain && !pinned && drawer.currentValue == DrawerValue.Open,
            drawerContent = { if (!pinned) Sidebar() },
        ) {
        Box(Modifier.fillMaxSize().testTag("drawer:edge")) {
            val pageMotion = motionAllowed()
            val lastStack = remember { mutableStateOf(stack) }
            val pops = pagePops(lastStack.value, stack)
            androidx.compose.runtime.SideEffect { lastStack.value = stack }
            val travel = with(density) { 24.dp.roundToPx() } * if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
            AnimatedContent(targetState = route, label = "screen",
                transitionSpec = {
                    when {
                        !pageMotion -> fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                        else -> {
                            val direction = if (pops) -travel else travel
                            val enterMs = if (pops) 110 else 140
                            (fadeIn(tween(enterMs, delayMillis = 80)) +
                                slideInHorizontally(tween(enterMs, delayMillis = 80)) { direction }) togetherWith
                                (fadeOut(tween(80)) + slideOutHorizontally(tween(80)) { -direction })
                        }
                    }
                },
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    val p = backPull.value
                    if (p == 0f) return@graphicsLayer
                    val s = 1f - 0.08f * p
                    scaleX = s
                    scaleY = s
                    translationX = 8.dp.toPx() * p * if (backFromLeft) 1f else -1f
                },
            ) { target ->
                saved.SaveableStateProvider(if (target == MAIN) "main:$here" else target) {
                    val available = if (pinned) windowClass(width.value.toInt() - 360, (LocalConfiguration.current.screenHeightDp * unscale).toInt()) else fullWindow
                    CompositionLocalProvider(LocalWindowClass provides available) { Screen(target) }
                }
            }
            GlassSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
        }
        }
    }

    }

    shared.value?.let { pending ->
        val drafts = remember { DraftStore.get(app) }
        var sharing by remember { mutableStateOf(false) }
        var shareNote by remember { mutableStateOf<String?>(null) }
        var starting by remember { mutableStateOf(false) }
        // Images join the draft in the pane's own composer, so a share with them opens its Chat.
        fun openShared(nodeId: String, pane: String) {
            shared.value = afterDelivered(shared.value, pending)
            replace(listOf(MAIN))
            closeDrawer()
            opened.value = OpenTarget(nodeId, pane, chat = true)
        }
        // Keep the text, but let the session ask its authentication questions first.
        var connecting by rememberSaveable { mutableStateOf<String?>(null) }
        val state = connecting?.takeIf { it == here && onMain }?.let { connections[it]?.state?.collectAsState()?.value }
        if (askPasswords != null || state is Connection.State.AuthPrompt || state is Connection.State.UntrustedHostKey) return@let
        val exclude = if (pending.external) null else here?.let { id -> last?.takeIf { it.nodeId == id }?.pane?.let { Here(id, it) } }
        AgentPicker(
            hosts = shareHosts(nodes, places.value, exclude, images = pending.images.isNotEmpty()) { leaf ->
                app.connection(leaf.nodeId)?.view?.value?.agentIn(leaf.pane.id)?.agent?.let { io.github.erikfrish.herdline.core.Harness.of(it).files } == true
            },
            text = pending.text, images = pending.images.size, busy = sharing, starting = starting,
            note = shareNote ?: when (state) {
                is Connection.State.Failed, is Connection.State.Disconnected, is Connection.State.AuthRejected ->
                    app.getString(R.string.could_not_connect)
                else -> null
            },
            onPick = pick@{ leaf ->
                if (sharing) return@pick
                sharing = true
                delivering.value = pending
                scope.launch {
                    shareNote = null
                    val connection = app.connection(leaf.nodeId)
                    val outcome = if (connection == null) ShareOutcome.Unavailable else shareToAgent(app, drafts, connection, leaf, pending.text, pending.images)
                    sharing = false
                    delivering.value = null
                    when (outcome) {
                        ShareOutcome.Added -> if (pending.images.isNotEmpty()) openShared(leaf.nodeId, leaf.pane.id) else {
                            shared.value = afterDelivered(shared.value, pending)
                            val shown = snackbar.showSnackbar(
                                app.getString(R.string.transfer_added, leaf.title), app.getString(R.string.transfer_open), duration = SnackbarDuration.Long,
                            )
                            if (shown == SnackbarResult.ActionPerformed) openPane(leaf.nodeId, leaf.pane.id)
                        }
                        ShareOutcome.Held -> shareNote = app.getString(R.string.transfer_held)
                        ShareOutcome.TooMany -> shareNote = app.getString(R.string.transfer_too_long)
                        ShareOutcome.Changed -> shareNote = app.getString(R.string.transfer_agent_changed)
                        ShareOutcome.OtherDraft -> shareNote = app.getString(R.string.transfer_other_draft)
                        ShareOutcome.Unavailable -> shareNote = app.getString(R.string.transfer_unavailable)
                    }
                }
            },
            onNewChat = newChat@{ host ->
                val space = host.newChat ?: return@newChat
                val connection = app.connection(host.node.id)
                if (sharing || connection == null) return@newChat
                sharing = true
                delivering.value = pending
                starting = true
                shareNote = null
                scope.launch {
                    try {
                        val created = startSharedChat(app, connection, space.id, host.programs, pending.images.isNotEmpty()).getOrElse {
                            shareNote = startFailureText(app, it)
                            return@launch
                        }
                        // The draft binds to the running agent, so it is written once Chat can read the new pane.
                        val outcome = kotlinx.coroutines.withTimeoutOrNull(NEW_CHAT_READY_MS) {
                            var done = ShareOutcome.Unavailable
                            var started: io.github.erikfrish.herdline.core.TranscriptIdentity? = null
                            while (done == ShareOutcome.Unavailable) {
                                val leaf = places.value.leaves.firstOrNull {
                                    it.nodeId == host.node.id && it.boot == created.boot && it.tabId == created.tab && it.pane.id == created.pane && it.isAgent
                                }
                                if (leaf != null && chatReadable(connection.view.value, created.pane)) {
                                    done = shareToAgent(app, drafts, connection, leaf, pending.text, pending.images, expected = started) { started = it }
                                }
                                if (done == ShareOutcome.Unavailable) delay(250)
                            }
                            done
                        }
                        // Not ready in time: the share stays here, and the new agent is in the list to pick.
                        when (outcome) {
                            ShareOutcome.Added -> openShared(host.node.id, created.pane)
                            ShareOutcome.Held -> shareNote = app.getString(R.string.transfer_held)
                            ShareOutcome.TooMany -> shareNote = app.getString(R.string.transfer_too_long)
                            ShareOutcome.Changed -> shareNote = app.getString(R.string.transfer_agent_changed)
                            ShareOutcome.OtherDraft -> shareNote = app.getString(R.string.transfer_other_draft)
                            else -> shareNote = app.getString(R.string.transfer_new_chat_late)
                        }
                    } finally {
                        sharing = false
                        delivering.value = null
                        starting = false
                    }
                }
            },
            onConnect = { node ->
                if (!sharing) {
                    shareNote = null
                    connecting = node.id
                    replace(listOf(MAIN))
                    closeDrawer()
                    connect(node)
                }
            },
            onDismiss = {
                if (!sharing) {
                    shared.value = null
                    if (pending.images.isNotEmpty()) scope.launch { dropSharedImages(app, pending.images) }
                }
            },
        )
    }

    PromptHost(app, promptFor, snackbar, onDone = { promptFor = null }, onOpen = { node, pane -> openPane(node, pane) })
    discoveredOffer?.let { (source, offered) ->
        HostBackendsSheet(
            source = source,
            offered = offered,
            onAdd = { selected, connectRunning ->
                discoveredOffer = null
                val picked = selected.mapTo(HashSet()) { it.backend }
                val skipped = offered.map { it.backend }.filter { it !in picked }
                app.hostDiscovery.dismiss(hostKey(source), skipped)
                val created = mutableListOf<Pair<Node, Boolean>>()
                val pool = app.nodes.nodes.value.toMutableList()
                for (item in selected) {
                    val clone = cloneNodeForBackend(source, item.backend, pool)
                    pool += clone
                    created += clone to item.running
                }
                app.nodes.upsertAll(created.map { it.first })
                scope.launch(Dispatchers.IO) {
                    val savedPw = app.keychain.password(source.id)
                    if (savedPw != null) {
                        created.forEach { (node, _) -> app.keychain.savePassword(node.id, savedPw) }
                    }
                    if (connectRunning) {
                        withContext(Dispatchers.Main) {
                            created.filter { it.second }.forEach { (node, _) ->
                                if (app.passwordsToAsk(node).isEmpty()) app.connect(node, emptyMap(), dark)
                            }
                        }
                    }
                }
            },
            onSkip = { all ->
                discoveredOffer = null
                app.hostDiscovery.dismiss(hostKey(source), all.map { it.backend })
            },
            onDismissTemporary = { discoveredOffer = null },
        )
    }
    askPasswords?.let { nodeId ->
        val node = app.nodes.get(nodeId)
        val hops = node?.let(app::passwordsToAsk)
        if (node == null || hops.isNullOrEmpty()) {
            askPasswords = null
        } else {
            PasswordsDialog(
                hops = hops,
                onConnect = { secrets, remember ->
                    askPasswords = null
                    app.connect(node, secrets, dark, remember)
                    if (current == null) current = nodeId
                },
                onDismiss = { askPasswords = null; opened.value = null; app.targets.setDisconnected(nodeId, true) },
            )
        }
    }
}

/** The narrowest the drawer's swipe zone may be, 24 dp, beside the system's own back gesture zone. */
internal const val EDGE_SWIPE_DP = 24

/** How far under the status bar the edge band starts: the header's own swipes keep the header. */
private const val EDGE_TOP_DP = 64

/** The session screen of a saved host that has no connection: ☰ for the drawer, and Connect. */
@Composable
private fun IdleSession(node: Node?, needsYou: () -> Int, connecting: Boolean, look: SessionPlace?, settings: Settings, dark: Boolean, onMenu: () -> Unit, onConnect: () -> Unit, firstRun: NodesNavigation? = null) {
    // A terminal last shown: its page colour and key row stand from the first frame, as the live screen will have them.
    val terminalLook = connecting && node != null && look?.title != null && look.chat == false
    val page = if (terminalLook) androidx.compose.ui.graphics.Color(0xff000000 or settings.terminalScheme(dark).background) else MaterialTheme.colorScheme.background
    Column(Modifier.fillMaxSize().background(page)) {
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).statusBarsPadding().heightIn(min = 48.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MenuButton(needsYou(), onMenu, if (connecting) Connection.State.Connecting else null)
            val saved = look?.takeIf { connecting && node != null && it.title != null && it.chat != null }
            if (saved != null && node != null) {
                // The header the session will wear, from how it last looked: nothing is revealed when the link comes up.
                PlaceButton(
                    tabName = saved.title.orEmpty(), workspace = node.title, marked = false, desktopElsewhere = false, desktop = null,
                    state = Connection.State.Connecting, halo = MaterialTheme.colorScheme.surfaceContainer, spoken = saved.title.orEmpty(),
                    marks = null, onClick = onMenu, onRename = null, onClose = null, modifier = Modifier.weight(1f),
                )
                if (saved.chatOk == true) ModeSwitch(chat = saved.chat == true, chatAvailable = true, onMode = {})
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Default.MoreVert, null, Modifier.width(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(
                    when {
                        node == null -> stringResource(R.string.app_name)
                        connecting -> stringResource(R.string.connecting)
                        else -> node.title
                    },
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
        if (firstRun != null) {
            io.github.erikfrish.herdline.ui.nodes.EmptyNodes(Modifier.navigationBarsPadding(), firstRun)
            return@Column
        }
        if (connecting && node != null) {
            // B2: a Chat last shown breathes its loading skeleton at the bottom, as the live screen's Loading
            // phase does, so the hand-over continues one picture instead of a blank body.
            if (look?.title != null && look.chat == true) {
                Box(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding()) {
                    io.github.erikfrish.herdline.ui.chat.ChatSkeleton(
                        io.github.erikfrish.herdline.ui.chat.chatColors(io.github.erikfrish.herdline.ui.theme.sessionAccent(settings.accent, node.color)),
                        motionAllowed(),
                        Modifier.align(Alignment.BottomCenter),
                    )
                }
                return@Column
            }
            if (terminalLook) {
                Spacer(Modifier.weight(1f))
                if (settings.showExtraKeys) {
                    Box(Modifier.navigationBarsPadding()) {
                        ExtraKeysRow(
                            keys = remember(settings.extraKeys) { extraKeysFrom(settings.extraKeys) },
                            latched = 0, locked = 0, onLatch = { _, _ -> }, onKey = { _, _ -> }, onText = {},
                            compact = LocalCompact.current,
                            rowsOf = extraKeyRowCount(
                                landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE,
                                imeVisible = false, windowHeightDp = LocalConfiguration.current.screenHeightDp,
                            ),
                            modifier = Modifier.alpha(0.5f),
                        )
                    }
                }
            } else {
                Column(
                    Modifier.weight(1f).fillMaxWidth().navigationBarsPadding().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    io.github.erikfrish.herdline.ui.components.CrookSpinner(Modifier.size(28.dp), color = MaterialTheme.colorScheme.primary)
                    Text(
                        stringResource(R.string.session_connecting_hint, node.title),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center, modifier = Modifier.padding(top = 14.dp),
                    )
                    Text(
                        stringResource(R.string.session_pick_tab_hint),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
            return@Column
        }
        Column(Modifier.fillMaxSize().navigationBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(
                look?.title ?: stringResource(if (node == null) R.string.session_pick_tab_title else R.string.disconnected),
                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Text(
                stringResource(if (node == null) R.string.session_pick_tab_hint else R.string.session_disconnected_hint),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp),
            )
            val description = node?.let { stringResource(R.string.session_return, it.title) }
            GlassButton(
                stringResource(if (node == null) R.string.session_open_sidebar else R.string.reconnect),
                onClick = onConnect, primary = true,
                modifier = Modifier.padding(top = 16.dp).testTag("session:connect").semantics {
                    if (description != null) contentDescription = description
                },
            )
        }
    }
}
