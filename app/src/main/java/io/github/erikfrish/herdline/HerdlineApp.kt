/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.data.AppLanguages
import io.github.erikfrish.herdline.data.HostDiscoveryPrefs
import io.github.erikfrish.herdline.data.Keychain
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.data.NodeStore
import io.github.erikfrish.herdline.data.IconVariants
import io.github.erikfrish.herdline.data.SettingsStore
import io.github.erikfrish.herdline.data.TargetStore
import io.github.erikfrish.herdline.data.PageCache
import io.github.erikfrish.herdline.data.UpdateChecker
import io.github.erikfrish.herdline.service.AgentNotifications
import io.github.erikfrish.herdline.ui.terminal.FontManager
import io.github.erikfrish.herdline.ui.theme.sessionAccent
import io.github.erikfrish.herdline.ui.theme.terminalScheme
import io.github.erikfrish.herdline.ui.theme.withCursor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    lateinit var targets: TargetStore
        private set
    lateinit var hostDiscovery: HostDiscoveryPrefs
        private set

    /** The last history page per pane, for Chat's first frame (B1). */
    lateinit var pages: PageCache
        private set

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    lateinit var notifications: AgentNotifications
        private set
    private lateinit var connectionManager: ConnectionManager

    /** The attached hosts, by node ID. */
    val connections: StateFlow<Map<String, Connection>> get() = connectionManager.connections

    /**
     * Whether an activity is showing, so notifications only go out when not. Every connection's terminal
     * frames are published only while it is ([Connection.showFrames]): a busy pane costs nothing in the background.
     */
    @Volatile
    var foreground = false
        set(value) {
            field = value
            connectionManager.connections.value.values.forEach { it.showFrames(value) }
        }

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
        notifications.createChannels()
        notifications.republish(settings.settings.value.lockDetail)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        nodes = NodeStore(this)
        keychain = Keychain(this)
        settings = SettingsStore(this)
        fonts = FontManager(this)
        updates = UpdateChecker(this)
        targets = TargetStore(this)
        hostDiscovery = HostDiscoveryPrefs(getSharedPreferences("host_discovery", Context.MODE_PRIVATE))
        pages = PageCache(java.io.File(noBackupFilesDir, "chat"))
        notifications = AgentNotifications(this)
        connectionManager = ConnectionManager(this, scope, nodes, keychain, settings, notifications) { node, dark ->
            val current = settings.settings.value
            current.terminalScheme(dark).withCursor(sessionAccent(current.accent, node.color))
        }
        // A connection made while no activity shows (a reconnect in the background) holds its frames too.
        scope.launch { connectionManager.connections.collect { all -> all.values.forEach { it.showFrames(foreground) } } }
        scope.launch {
            settings.settings.map { it.iconVariant }.distinctUntilChanged().collect { variant ->
                withContext(Dispatchers.IO) { IconVariants.apply(this@HerdlineApp, variant) }
            }
        }
        // The privacy setting re-words the agent notes even with no service
        // running: notes held after a disconnect take the new setting's
        // locked words too (lab.7.3 J1b).
        scope.launch {
            settings.settings.map { it.lockDetail }.distinctUntilChanged().collect { notifications.republish(it) }
        }
        notifications.createChannels()
        notifications.dropOrphans()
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

    fun connection(nodeId: String): Connection? = connectionManager.connection(nodeId)

    fun connect(node: Node, passwords: Map<String, String>, dark: Boolean, remember: Boolean = false): Connection =
        connectionManager.connect(node, passwords, dark, remember).also { targets.setDisconnected(node.id, false) }

    fun reconnect(node: Node, passwords: Map<String, String>, dark: Boolean, remember: Boolean = false): Connection =
        connectionManager.reconnect(node, passwords, dark, remember).also { targets.setDisconnected(node.id, false) }

    fun disconnect(nodeId: String) {
        targets.setDisconnected(nodeId, true)
        connectionManager.disconnect(nodeId)
    }

    fun disconnectAll() {
        connections.value.keys.forEach { targets.setDisconnected(it, true) }
        connectionManager.disconnectAll()
    }

    fun checkLinks() = connectionManager.checkLinks()

    fun claimPasswordFallback(nodeId: String, hopId: String): Boolean = connectionManager.claimPasswordFallback(nodeId, hopId)

    fun usedPassword(rootNodeId: String, hopNodeId: String): Boolean = connectionManager.usedPassword(rootNodeId, hopNodeId)

    fun fallbackWithSavedPassword(node: Node, hop: Node, dark: Boolean): Boolean =
        connectionManager.fallbackWithSavedPassword(node, hop, dark)

    fun setupHerdr(node: Node, passwords: Map<String, String>, dark: Boolean, remember: Boolean = false) =
        connectionManager.setupHerdr(node, passwords, dark, remember)

    fun startServer(node: Node, passwords: Map<String, String>, dark: Boolean, remember: Boolean = false) =
        connectionManager.startServer(node, passwords, dark, remember)

    fun passwordsToAsk(node: Node): List<Node> = connectionManager.passwordsToAsk(node)

    companion object {
        lateinit var instance: HerdlineApp
            private set
    }
}
