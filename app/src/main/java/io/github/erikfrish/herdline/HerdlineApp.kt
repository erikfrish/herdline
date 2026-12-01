/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.HerdrSetup
import io.github.erikfrish.herdline.core.Native
import io.github.erikfrish.herdline.core.Routes
import io.github.erikfrish.herdline.data.AppLanguages
import io.github.erikfrish.herdline.data.Keychain
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.data.NodeStore
import io.github.erikfrish.herdline.data.RouteException
import io.github.erikfrish.herdline.data.RouteProblem
import io.github.erikfrish.herdline.data.IconVariants
import io.github.erikfrish.herdline.data.SettingsStore
import io.github.erikfrish.herdline.data.TargetStore
import io.github.erikfrish.herdline.data.UpdateChecker
import io.github.erikfrish.herdline.service.AgentMonitor
import io.github.erikfrish.herdline.service.AgentNotifications
import io.github.erikfrish.herdline.service.ConnectionService
import io.github.erikfrish.herdline.ui.terminal.FontManager
import io.github.erikfrish.herdline.ui.theme.sessionAccent
import io.github.erikfrish.herdline.ui.theme.terminalScheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Process-wide state. Connections outlive activities, as Herdr sessions
 * outlive clients: leaving the screen keeps the attachment, and only an
 * explicit disconnect ends it. Disconnecting never stops the daemon.
 */
class HerdlineApp : Application() {
    lateinit var nodes: NodeStore
        private set
    lateinit var keychain: Keychain
        private set
    lateinit var settings: SettingsStore
        private set
    lateinit var fonts: FontManager
        private set
    lateinit var updates: UpdateChecker
        private set
    lateinit var monitor: AgentMonitor
        private set
    lateinit var targets: TargetStore
        private set

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _connections = MutableStateFlow<Map<String, Connection>>(emptyMap())
    val connections: StateFlow<Map<String, Connection>> = _connections

    /** Whether an activity is showing, so notifications only go out when not. */
    @Volatile
    var foreground = false

    /** The node whose session screen is resumed, if any: its notifications are its banner, not the system's (BN-1). */
    @Volatile
    var viewingSession: String? = null

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguages.wrap(base))

    /** The locales the channels and agent notes were last worded for. */
    private var locales: LocaleList? = null

    /**
     * A system language change, and from Android 13 the per-app language,
     * re-words the channel names and every shown agent note with its group
     * summary, service or not; ConnectionService re-words its own live and
     * lost cards. Other configuration changes re-post nothing.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.locales == locales) return
        locales = newConfig.locales
        relocalize()
    }

    private fun relocalize() {
        AgentNotifications.createChannels(this)
        AgentNotifications.republish(this, settings.settings.value.lockDetail)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        nodes = NodeStore(this)
        keychain = Keychain(this)
        settings = SettingsStore(this)
        fonts = FontManager(this)
        updates = UpdateChecker(this)
        monitor = AgentMonitor(this)
        targets = TargetStore(this)
        scope.launch {
            settings.settings.map { it.iconVariant }.distinctUntilChanged().collect { variant ->
                withContext(Dispatchers.IO) { IconVariants.apply(this@HerdlineApp, variant) }
            }
        }
        // The privacy setting re-words the agent notes even with no service
        // running: notes held after a disconnect take the new setting's
        // locked words too (lab.7.3 J1b).
        scope.launch {
            settings.settings.map { it.lockDetail }.distinctUntilChanged().collect { AgentNotifications.republish(this@HerdlineApp, it) }
        }
        AgentNotifications.createChannels(this)
        AgentNotifications.dropOrphans(this)
        // Below Android 13 the wrapped resources keep the stored language, so
        // the configuration's own locales are the system's.
        locales = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) resources else Resources.getSystem()).configuration.locales
        // Below Android 13 an in-app language change reaches no configuration callback.
        scope.launch { AppLanguages.changes.drop(1).collect { relocalize() } }
        scope.launch(Dispatchers.IO) { keychain.device(getString(R.string.device_key_name)) }
        // The network back: every lost link tries again now, not at the end of its wait.
        getSystemService(android.net.ConnectivityManager::class.java)?.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                scope.launch { checkLinks() }
            }
        })
    }

    fun connection(nodeId: String): Connection? = _connections.value[nodeId]

    /**
     * Attach to [node] along its jump hosts, reusing a live connection.
     * [passwords] maps node IDs on the route to passwords typed for this
     * connection (and for a password fallback on an implicit device-key
     * hop); [remember] saves them to the keychain, else any saved password
     * for those hops is forgotten. Hops without one use their saved
     * password. Typed secrets ride along on retries of this attach until
     * it resolves or a later [reconnect] takes over.
     */
    fun connect(node: Node, passwords: Map<String, String>, dark: Boolean, remember: Boolean = false): Connection {
        _connections.value[node.id]?.takeIf { it.isOpen }?.let { return it }
        return attach(node, passwords, dark, remember)
    }

    private fun attach(node: Node, passwords: Map<String, String>, dark: Boolean, remember: Boolean): Connection {
        _connections.value[node.id]?.close()
        val connection = Connection(node)
        _connections.value = _connections.value + (node.id to connection)
        nodes.touch(node)
        // Retry attempts during one attach keep the secrets typed for it,
        // so a jump chain never loses a hop's password on the way through.
        // Merged here on the main thread only; the map is never touched off it.
        if (passwords.isNotEmpty()) attemptSecrets[node.id] = attemptSecrets[node.id].orEmpty() + passwords
        val attempt = attemptSecrets[node.id].orEmpty()
        lastDark[node.id] = dark
        watchLoss(node.id, connection)
        scope.launch(Dispatchers.IO) {
            routeDocument(node, attempt, dark, remember, typed = passwords)
                .fold(connection::start) { connection.fail(it.message.orEmpty()) }
        }
        ConnectionService.update(this)
        return connection
    }

    /** The theme each node last attached with, so an automatic reconnect draws the same. */
    private val lastDark = mutableMapOf<String, Boolean>()
    /** Automatic tries in a row since each node last connected. */
    private val lossRetries = mutableMapOf<String, Int>()
    /** One watcher per node, on its current connection only. */
    private val lossWatchers = mutableMapOf<String, kotlinx.coroutines.Job>()

    /**
     * A link lost without the user asking reconnects on its own after
     * [reconnectDelayMs]: the screen only says it is reconnecting. A loss
     * that needs a decision (a sign-in, a host key, setup) is not one.
     */
    private fun watchLoss(nodeId: String, connection: Connection) {
        lossWatchers.remove(nodeId)?.cancel()
        lossWatchers[nodeId] = scope.launch {
            connection.state.collectLatest { state ->
                if (state is Connection.State.Connected) lossRetries.remove(nodeId)
                if (!reconnectsByItself(state)) return@collectLatest
                val tries = lossRetries[nodeId] ?: 0
                kotlinx.coroutines.delay(reconnectDelayMs(tries))
                if (_connections.value[nodeId] !== connection) return@collectLatest
                lossRetries[nodeId] = tries + 1
                reconnect(nodes.get(nodeId) ?: return@collectLatest, emptyMap(), lastDark[nodeId] ?: false)
            }
        }
    }

    /**
     * After a network change or a return to the front: a connected link
     * proves itself alive (a silent death then ends and reconnects), and
     * every link lost on its own reconnects now, from a fresh wait.
     */
    fun checkLinks() {
        _connections.value.forEach { (nodeId, connection) ->
            connection.checkLiveness()
            if (!reconnectsByItself(connection.state.value)) return@forEach
            lossRetries.remove(nodeId)
            reconnect(nodes.get(nodeId) ?: return@forEach, emptyMap(), lastDark[nodeId] ?: false)
        }
    }

    /** Passwords typed for the attach under way per node ID; cleared when that node is dropped. */
    private val attemptSecrets = mutableMapOf<String, Map<String, String>>()

    /**
     * Hops whose implicit device key already had its one automatic
     * password-fallback try per attachment; cleared with the node.
     */
    private val fallbackTried = mutableMapOf<String, MutableSet<String>>()

    /**
     * Claims [hopId]'s one automatic password-fallback try on [nodeId]'s
     * attachment; false when one was already made, so a cancel or wrong
     * password never reopens the dialog on its own.
     */
    fun claimPasswordFallback(nodeId: String, hopId: String): Boolean =
        fallbackTried.getOrPut(nodeId) { mutableSetOf() }.add(hopId)

    /** Saves or drops the passwords typed for one call, as the user chose. */
    private fun saveSecrets(passwords: Map<String, String>, remember: Boolean) {
        if (passwords.isEmpty()) return
        // A password typed but not remembered also clears any saved one,
        // which is how a rejected saved password is replaced or dropped.
        if (remember) passwords.forEach(keychain::savePassword) else passwords.keys.forEach(keychain::forgetPassword)
    }

    /** The route document for [node], or a failure whose message says why not. Call off the main thread. */
    private fun routeDocument(
        node: Node,
        passwords: Map<String, String>,
        dark: Boolean,
        remember: Boolean,
        typed: Map<String, String> = passwords,
    ): Result<String> {
        val route = nodes.route(node).getOrElse {
            return Result.failure(IllegalStateException(routeMessage((it as? RouteException)?.problem)))
        }
        keychain.device(getString(R.string.device_key_name))
        // Only ones typed this call touch the keychain; carried secrets
        // were merged on the main thread in connect.
        saveSecrets(typed, remember)
        val settings = settings.settings.value
        val scheme = settings.terminalScheme(dark)
            .withCursor(sessionAccent(settings.accent, node.color))
        return runCatching { Routes.document(route, nodes, keychain, passwords, this.settings.lastGrid, scheme) }
            .recoverCatching { throw IllegalStateException(getString(R.string.key_unreadable)) }
    }

    /**
     * Whether a password is the carried credential for [hopNodeId]'s
     * sign-in on [rootNodeId]'s route right now.
     */
    fun usedPassword(rootNodeId: String, hopNodeId: String): Boolean =
        attemptSecrets[rootNodeId]?.containsKey(hopNodeId) == true

    /**
     * Automatic password fallback for [hop], whose implicit device key the
     * host rejected: retry [node] at once with [hop]'s saved password, none
     * of it shown. False when none is saved, so the caller asks for one.
     */
    fun fallbackWithSavedPassword(node: Node, hop: Node, dark: Boolean): Boolean {
        val secret = keychain.password(hop.id) ?: return false
        reconnect(node, mapOf(hop.id to secret), dark, remember = true)
        return true
    }

    /**
     * Install or update Herdr on [node]'s host, only because the user asked,
     * then reconnect. The node's connection shows the progress and any failure.
     */
    fun setupHerdr(node: Node, passwords: Map<String, String>, dark: Boolean, remember: Boolean = false) {
        val connection = _connections.value[node.id] ?: return
        val current = nodes.get(node.id) ?: node
        connection.settingUp()
        scope.launch(Dispatchers.IO) {
            val document = routeDocument(current, passwords, dark, remember).getOrElse {
                return@launch connection.setupFailed(HerdrSetup(null, it.message.orEmpty()))
            }
            val setup = try {
                HerdrSetup.parse(Native.setupHerdr(document))
            } catch (e: IOException) {
                HerdrSetup(null, e.message.orEmpty())
            }
            if (!setup.succeeded) return@launch connection.setupFailed(setup)
            withContext(Dispatchers.Main) {
                // Leaving the screen meanwhile disconnects; then there is nothing to resume.
                if (_connections.value[node.id] === connection) reconnect(current, passwords, dark, remember)
            }
        }
    }

    /** Nodes on [node]'s route that sign in with a password and have none saved. */
    fun passwordsToAsk(node: Node): List<Node> =
        nodes.route(node).getOrNull()?.let { route -> Routes.unsavedPasswordHops(route) { keychain.hasPassword(it.id) } }.orEmpty()

    private fun routeMessage(problem: RouteProblem?): String = when (problem) {
        is RouteProblem.MissingJump -> getString(R.string.route_missing_jump, problem.node.title)
        is RouteProblem.Loop -> getString(R.string.route_loop, problem.node.title)
        RouteProblem.TooLong, null -> getString(R.string.route_too_long, Node.MAX_HOPS)
    }

    /**
     * Retry after the user trusted a host key or changed credentials.
     * Empty [passwords] keep the secrets typed for [node]'s attach; new
     * ones replace them for the retries that follow.
     */
    fun reconnect(node: Node, passwords: Map<String, String>, dark: Boolean, remember: Boolean = false): Connection {
        // Keep the route mounted while replacing the transport, never publish an absent session.
        return attach(nodes.get(node.id) ?: node, passwords, dark, remember)
    }

    fun disconnect(nodeId: String) {
        if ((_connections.value - nodeId).isEmpty()) holdNotes()
        drop(nodeId)
    }

    fun disconnectAll() {
        holdNotes()
        lossWatchers.values.forEach { it.cancel() }
        lossWatchers.clear()
        lossRetries.clear()
        _connections.value.values.forEach { it.close() }
        _connections.value = emptyMap()
        attemptSecrets.clear()
        fallbackTried.clear()
        ConnectionService.update(this)
    }

    private fun drop(nodeId: String, keepSecrets: Boolean = false) {
        lossWatchers.remove(nodeId)?.cancel()
        lossRetries.remove(nodeId)
        _connections.value[nodeId]?.close()
        _connections.value = _connections.value - nodeId
        if (!keepSecrets) {
            attemptSecrets.remove(nodeId)
            fallbackTried.remove(nodeId)
        }
        ConnectionService.update(this)
    }

    /**
     * The last connection is going: the notes take their locked words before
     * the link closes, so no re-post that follows can carry the full ones
     * (lab.7.3 J1).
     */
    private fun holdNotes() = AgentNotifications.hold(this, settings.settings.value.lockDetail)

    companion object {
        lateinit var instance: HerdlineApp
            private set
    }
}
