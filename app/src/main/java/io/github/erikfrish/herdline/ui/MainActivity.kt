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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.runtime.IntState
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import io.github.erikfrish.herdline.ui.nodes.Opening
import kotlinx.coroutines.delay
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.Badge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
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
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.data.AppLanguages
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.data.IconVariants
import io.github.erikfrish.herdline.data.drawableRes
import io.github.erikfrish.herdline.data.Density as UiDensity
import io.github.erikfrish.herdline.ui.components.PasswordsDialog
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
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import io.github.erikfrish.herdline.ui.places.rememberPlaces
import io.github.erikfrish.herdline.ui.session.MenuButton
import io.github.erikfrish.herdline.ui.session.PaneRequest
import io.github.erikfrish.herdline.ui.session.Prompt

class MainActivity : ComponentActivity() {
    private val opened = mutableStateOf<OpenTarget?>(null)
    private val drawerRequested = mutableStateOf(false)
    // Bumped when a notification opens a place: Root lets go of the focused field, so no keyboard is left up.
    private val imeDismissals = mutableIntStateOf(0)

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguages.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) fadeSplash()
        handle(intent)
        val app = application as HerdlineApp
        // A cold start brings the host it will show up now, before the first frame, so the link opens
        // while the screen composes instead of after it (Root's launch effect then finds it attached).
        if (savedInstanceState == null) preconnect(app)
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
                CompositionLocalProvider(LocalDensity provides Density(base.density * settings.uiScale, base.fontScale)) {
                    // Test tags double as resource ids, so UiAutomator end-to-end tests can find them.
                    Box(Modifier.semantics { testTagsAsResourceId = true }) {
                        Root(app, dark, opened, drawerRequested, imeDismissals)
                    }
                }
            }
        }
    }

    private fun preconnect(app: HerdlineApp) {
        val start = startRoute(app.nodes.nodes.value, app.targets.last.value)
        val node = coldStartHost(opened.value?.node, start)?.let(app.nodes::get) ?: return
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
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
        when (val target = launchTarget(
            intent.getStringExtra(EXTRA_NODE), intent.getStringExtra(EXTRA_PANE),
            intent.getBooleanExtra(EXTRA_CHAT, false), intent.getBooleanExtra(EXTRA_AGENTS, false),
        )) {
            is LaunchTarget.Session -> opened.value = OpenTarget(target.node, target.pane, target.chat)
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

/** A session to open: [pane] focused in it, and Chat on that pane when [chat] and the pane has Chat. */
internal data class OpenTarget(val node: String, val pane: String?, val chat: Boolean = false)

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

/** The root route: the session (or the add-host onboarding while there is no host). Every other route is a page pushed on it. */
internal const val MAIN = "main"

/** The Hosts list: a page pushed on the session, or the root once Back left the session. */
internal const val HOSTS = "hosts"

/** The page the root shows while it has no host to show: the Hosts list, which [MAIN] holds then. Never in the stack. */
internal const val HOSTS_ROOT = "main:hosts"

/** The longest a Hosts list stays over the session it opened: a slow link then shows its own progress there. */
internal const val OPEN_HOLD_MS = 3_000L

/**
 * The navigation shell: the session is the one main screen, and a modal drawer is the switcher for hosts, workspaces,
 * tabs and agents. Settings, Hosts, the host editor and import are pages pushed on it, each with ← back to the session.
 * History is a small saveable stack of route strings; a notification or deep link opens its pane on the session with
 * the drawer closed. A notification intent is applied once.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Root(app: HerdlineApp, dark: Boolean, opened: MutableState<OpenTarget?>, drawerRequested: MutableState<Boolean>, imeDismissals: IntState) {
    var stack by rememberSaveable(
        stateSaver = Saver(save = { routes -> routes.joinToString(" ") }, restore = { saved -> saved.split(" ") }),
    ) { mutableStateOf(listOf(MAIN)) }
    val saved = rememberSaveableStateHolder()
    var askPasswords by rememberSaveable { mutableStateOf<String?>(null) }
    val connections by app.connections.collectAsState()
    val nodes by app.nodes.nodes.collectAsState()
    val last by app.targets.last.collectAsState()
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val windowClass = rememberWindowClass()
    val scope = rememberCoroutineScope()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val places = rememberPlaces(app)
    var drawerSeq by rememberSaveable { mutableIntStateOf(0) }
    var drawerHost by rememberSaveable { mutableStateOf<String?>(null) }
    var promptFor by remember { mutableStateOf<Pair<String, Prompt>?>(null) }
    val snackbar = remember { SnackbarHostState() }
    var request by remember { mutableStateOf<PaneRequest?>(null) }
    var requests by remember { mutableIntStateOf(0) }
    // Hosts the user disconnected: a launch connects the host last viewed, but never one the user left.
    val left = remember { mutableSetOf<String>() }
    // The host a Hosts list just opened: the list stays up, as it stood at the tap, over its session until the
    // session shows content (or OPEN_HOLD_MS pass), then fades once to it. No blank body, no rows moving on the way.
    var opening by remember { mutableStateOf<Opening?>(null) }
    var openingShown by remember { mutableStateOf(false) }
    LaunchedEffect(opening) {
        if (opening == null) return@LaunchedEffect
        delay(OPEN_HOLD_MS)
        openingShown = true
    }
    // A notification opened a place: the field that had the keyboard lets go of it (MainActivity.onNewIntent).
    val focus = LocalFocusManager.current
    LaunchedEffect(imeDismissals.intValue) {
        if (imeDismissals.intValue > 0) focus.clearFocus(force = true)
    }

    // Where the session is: the host the user picked, else the one last viewed (or used last).
    var current by rememberSaveable { mutableStateOf<String?>(null) }
    val start = remember(nodes, last) { startRoute(nodes, last) }
    val here = current?.takeIf { id -> nodes.any { it.id == id } } ?: (start as? Start.Session)?.nodeId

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
        if (drawer.currentValue == DrawerValue.Open || drawer.targetValue == DrawerValue.Open) scope.launch { drawer.close() }
    }
    fun openDrawer(host: String?) {
        drawerHost = host
        drawerSeq++
        scope.launch { drawer.open() }
    }

    fun connect(node: Node, thenShow: Boolean = true) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        left -= node.id
        if (thenShow) current = node.id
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

    /** The user disconnected [nodeId] (drawer or Hosts card): it stays down, the session showing it with no link. */
    fun disconnectHost(nodeId: String) {
        left += nodeId
        app.disconnect(nodeId)
        if (current == nodeId || here == nodeId) current = app.connections.value.keys.firstOrNull() ?: nodeId
    }

    // A cold launch brings the host last viewed up; its session screen shows the progress, or the offline state.
    LaunchedEffect(here, connections.containsKey(here)) {
        val id = here ?: return@LaunchedEffect
        if (!launchConnects(id, connections.containsKey(id), left)) return@LaunchedEffect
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
                left -= nodeId
                if (app.passwordsToAsk(node).isEmpty()) app.connect(node, emptyMap(), dark) else askPasswords = nodeId
            }
            return@LaunchedEffect
        }
        if (here != nodeId || stack.size > 1 || drawer.currentValue == DrawerValue.Open) {
            replace(listOf(MAIN))
            closeDrawer()
            current = nodeId
        }
        if (pane == null) opened.value = null
    }

    val navigation = object : NodesNavigation {
        override fun open(node: Node) {
            val link = app.connection(node.id)
            // A password to ask first shows its dialog over the list; the session then comes up as before.
            opening = if (link?.isOpen == true || app.passwordsToAsk(node).isEmpty()) {
                Opening(node.id, app.connections.value.filterValues { it.isOpen }.keys, link?.state?.value)
            } else {
                null
            }
            openingShown = false
            replace(listOf(MAIN))
            connect(node)
        }
        override fun edit(node: Node?) { push("edit:${node?.id.orEmpty()}") }
        override fun importConfig() { push("import") }
        override fun openFocused(node: Node, pane: String) = openPane(node.id, pane)
        override fun settings() { push("settings") }
        override fun disconnect(node: Node) = disconnectHost(node.id)
    }

    val latestActions = rememberUpdatedState(
        DrawerActions(
            openPane = { node, pane, key -> key?.let { app.targets.visited(node, it) }; openPane(node, pane, key) },
            prompt = { node, p -> promptFor = node to p },
            pin = { node, key -> app.targets.togglePin(node, key) },
            connect = { node -> closeDrawer(); replace(listOf(MAIN)); connect(node) },
            disconnect = { node -> disconnectHost(node.id) },
            edit = { node -> closeDrawer(); push("edit:${node.id}") },
            hosts = { closeDrawer(); push(HOSTS) },
            addHost = { closeDrawer(); push("edit:") },
            settings = { closeDrawer(); push("settings") },
        )
    )
    // One stable set for the drawer that runs this composition's lambdas: they read `here`, which a set made once would keep stale.
    val actions: DrawerActions = remember(app) { DrawerActions.following { latestActions.value } }

    val route = stack.last()
    val onMain = route == MAIN
    val showSession = onMain && here != null
    // Back pops a page; on the session it goes to the Hosts list, then the root, where Back leaves the app (rootBack).
    // Declared before the drawer's own, which so takes Back first while the drawer is open; a screen's own handlers outrank both.
    val back = rootBack(stack, showSession, drawerOpen = drawer.currentValue == DrawerValue.Open)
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

    @Composable
    fun Screen(target: String) {
        when {
            target == "settings" -> SettingsScreen(app, onBack = { pop() })
            target == HOSTS -> NodesScreen(app, navigation, onBack = if (stack.size > 1) ({ pop() }) else null, opening = opening)
            target == HOSTS_ROOT -> NodesScreen(app, navigation, opening = opening)
            target == "import" -> ImportConfigScreen(app, onDone = { pop() })
            target.startsWith("edit:") -> NodeEditor(app, app.nodes.get(target.removePrefix("edit:").ifEmpty { null }), onDone = { pop() })
            here == null -> NodesScreen(app, navigation, opening = opening)
            else -> {
                val nodeId = here
                val connection = connections[nodeId]
                if (connection == null) {
                    IdleSession(
                        node = app.nodes.get(nodeId), needsYou = { places.value.needsYou },
                        // Not left by the user: the launch effect above connects it at once, so no Connect screen flashes by.
                        connecting = launchConnects(nodeId, attached = false, left = left),
                        look = app.targets.places.collectAsState().value[SessionKey(nodeId, app.nodes.get(nodeId)?.session ?: "default")],
                        settings = app.settings.settings.collectAsState().value, dark = dark,
                        onMenu = { openDrawer(nodeId) }, onConnect = { app.nodes.get(nodeId)?.let(::connect) },
                    )
                } else {
                    androidx.compose.runtime.key(connection.node.session) {
                        val requested = opened.value?.takeIf { it.node == nodeId }
                        SessionScreen(
                            app = app,
                            connection = connection,
                            focusPane = requested?.pane,
                            focusChat = requested?.chat == true,
                            onFocusPaneRead = { if (opened.value == requested) opened.value = null },
                            request = request,
                            onRequestHandled = { handled -> if (request == handled) request = null },
                            dark = dark,
                            onLeave = {
                                left += nodeId
                                opened.value = null
                                current = app.connections.value.keys.firstOrNull { it != nodeId } ?: nodeId
                            },
                            onMenu = { host -> openDrawer(if (host) nodeId else null) },
                            needsYou = { places.value.needsYou },
                            onContent = { if (opening?.nodeId == nodeId) openingShown = true },
                        )
                    }
                }
            }
        }
    }

    val width = LocalConfiguration.current.screenWidthDp.dp
    val density = LocalDensity.current
    val drawerFollow = remember(drawer, scope) {
        DrawerFollow(scope, { DrawerDrag.of(drawer) }) { open -> if (open) drawer.open() else drawer.close() }
    }
    val direction = LocalLayoutDirection.current
    // The edge swipe starts where the system's back gesture zone ends, so the two never fight over the same touch.
    val systemEdge = with(density) { WindowInsets.systemGestures.getLeft(this, direction).toDp() }
    val edgeTop = with(density) { WindowInsets.statusBars.getTop(this).toDp() } + EDGE_TOP_DP.dp
    val edgeActive by rememberUpdatedState(showSession && drawer.currentValue == DrawerValue.Closed && direction == LayoutDirection.Ltr)
    // The sheet stays composed while closed: its working glyphs stand still there and ask for no frames (LocalShown).
    val drawerShown by remember(drawer) {
        androidx.compose.runtime.derivedStateOf {
            drawer.currentValue == DrawerValue.Open || DrawerDrag.of(drawer).progress(DrawerValue.Closed, DrawerValue.Open) > 0f
        }
    }
    ModalNavigationDrawer(
        drawerState = drawer,
        // Closed, the drawer is opened by the edge swipe alone, never from mid-screen.
        gesturesEnabled = onMain && drawer.currentValue == DrawerValue.Open,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier.width(minOf(width * 0.85f, 360.dp)),
                drawerContainerColor = menuColor(),
                windowInsets = WindowInsets(0),
            ) {
                androidx.compose.runtime.CompositionLocalProvider(io.github.erikfrish.herdline.ui.components.LocalShown provides drawerShown) {
                    DrawerContent(
                        app = app,
                        places = places.value,
                        here = here?.let { id -> last?.takeIf { it.nodeId == id }?.pane?.let { Here(id, it) } },
                        openSeq = drawerSeq,
                        scrollHost = drawerHost,
                        actions = actions,
                    )
                }
            }
        },
    ) {
        Box(
            Modifier.fillMaxSize().testTag("drawer:edge").drawerEdge(
                active = { edgeActive },
                edge = systemEdge, band = EDGE_SWIPE_DP.dp, top = edgeTop,
                onStart = { drawerHost = null; drawerSeq++; drawerFollow.start() },
                onDrag = drawerFollow::drag,
                onEnd = { velocity -> drawerFollow.end(velocity / density.density) },
            ),
        ) {
            // B6: no wait before a page shows. A push comes 24 dp from the end over 200 ms while the old page
            // fades in 150; a pop is its mirror in 150 ms. Motion off cuts. A session opened from a Hosts list
            // is composed under the list at once and revealed by the list fading out (opening above).
            val pageMotion = motionAllowed()
            val lastStack = remember { mutableStateOf(stack) }
            val pops = pagePops(lastStack.value, stack)
            androidx.compose.runtime.SideEffect { lastStack.value = stack }
            val travel = with(density) { 24.dp.roundToPx() } * if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
            // The root with no host to show is the Hosts list: its own page, so leaving it for a session is a transition too.
            val page = if (route == MAIN && here == null) HOSTS_ROOT else route
            val held = page == MAIN && !openingShown && opening?.nodeId == here
            val pages = remember { SeekableTransitionState(page) }
            LaunchedEffect(page, held) {
                if (held) {
                    pages.seekTo(0f, page)
                } else {
                    pages.animateTo(page)
                    opening = null
                }
            }
            rememberTransition(pages, label = "screen").AnimatedContent(
                transitionSpec = {
                    when {
                        // The session is drawn whole under the list from the start; the list on top fades away. Without
                        // motion every duration is zero, so a fade would be gone at the seek: the list holds, then cuts.
                        opening != null && targetState == MAIN && (initialState == HOSTS || initialState == HOSTS_ROOT) ->
                            (EnterTransition.None togetherWith if (pageMotion) fadeOut(tween(150)) else ExitTransition.None).apply { targetContentZIndex = -1f }
                        !pageMotion -> fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                        pops -> (fadeIn(tween(150)) + slideInHorizontally(tween(150)) { -travel }) togetherWith
                            (fadeOut(tween(150)) + slideOutHorizontally(tween(150)) { travel })
                        else -> (fadeIn(tween(200)) + slideInHorizontally(tween(200)) { travel }) togetherWith
                            (fadeOut(tween(150)) + slideOutHorizontally(tween(150)) { -travel })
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
                // Under the list it is a picture still to come: TalkBack reads the list alone.
                Box(Modifier.fillMaxSize().then(if (target == MAIN && held) Modifier.clearAndSetSemantics {} else Modifier)) {
                    saved.SaveableStateProvider(if (target == MAIN) "main:$here" else target) {
                        CompositionLocalProvider(LocalWindowClass provides windowClass) { Screen(target) }
                    }
                }
            }
            GlassSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
        }
    }

    PromptHost(app, promptFor, snackbar, onDone = { promptFor = null }, onOpen = { node, pane -> openPane(node, pane) })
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
                onDismiss = { askPasswords = null; opened.value = null; left += nodeId },
            )
        }
    }
}

/** The width of the drawer's edge band, 24 dp, beside the system's own back gesture zone. */
internal const val EDGE_SWIPE_DP = 24

/** How far under the status bar the edge band starts: the header's own swipes keep the header. */
private const val EDGE_TOP_DP = 64

/** The session screen of a saved host that has no connection: ☰ for the drawer, and Connect. */
@Composable
private fun IdleSession(node: Node?, needsYou: () -> Int, connecting: Boolean, look: SessionPlace?, settings: Settings, dark: Boolean, onMenu: () -> Unit, onConnect: () -> Unit) {
    // A terminal last shown: its page colour and key row stand from the first frame, as the live screen will have them.
    val terminalLook = connecting && node != null && look?.title != null && look.chat == false
    val page = if (terminalLook) androidx.compose.ui.graphics.Color(0xff000000 or settings.terminalScheme(dark).background) else MaterialTheme.colorScheme.background
    Column(Modifier.fillMaxSize().background(page)) {
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).statusBarsPadding().height(56.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MenuButton(needsYou(), onMenu)
            val saved = look?.takeIf { connecting && node != null && it.title != null && it.chat != null }
            if (saved != null && node != null) {
                // The header the session will wear, from how it last looked: nothing is revealed when the link comes up.
                PlaceButton(
                    tabName = saved.title.orEmpty(), workspace = node.title, marked = false, desktopElsewhere = false, desktop = null,
                    state = Connection.State.Connecting, halo = MaterialTheme.colorScheme.surfaceContainer, spoken = saved.title.orEmpty(),
                    marks = null, onClick = {}, onRename = null, onClose = null, modifier = Modifier.weight(1f),
                )
                ModeSwitch(chat = saved.chat == true, chatAvailable = saved.chatOk == true || saved.chat == true, onMode = {})
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Default.MoreVert, null, Modifier.width(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(
                    if (connecting && node != null) stringResource(R.string.connecting) else node?.title.orEmpty(),
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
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
            Spacer(Modifier.weight(1f))
            if (terminalLook && settings.showExtraKeys) {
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
            return@Column
        }
        Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(stringResource(R.string.session_none), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            if (node != null) GlassButton(stringResource(R.string.connect), onClick = onConnect, primary = true, modifier = Modifier.padding(top = 16.dp).testTag("session:connect"))
        }
    }
}
