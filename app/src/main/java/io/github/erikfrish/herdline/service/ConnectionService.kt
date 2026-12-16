/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.LocaleList
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.readableTitle
import io.github.erikfrish.herdline.data.AppLanguages
import io.github.erikfrish.herdline.data.LockDetail
import io.github.erikfrish.herdline.data.Settings
import io.github.erikfrish.herdline.ui.MainActivity
import io.github.erikfrish.herdline.core.TranscriptRead
import io.github.erikfrish.herdline.core.isChatAgent
import io.github.erikfrish.herdline.core.notificationBody
import io.github.erikfrish.herdline.core.transcriptRequest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Keeps attached connections alive while the app is in the background, and
 * turns the daemon's own agent notifications (an agent needs input or
 * finished) into Android notifications. The daemon keeps running regardless.
 *
 * The foreground notification is the counts dashboard of every connected
 * agent. It lives exactly as long as the service, so a killed
 * process never leaves a card behind that claims a status nobody is
 * watching anymore.
 */
class ConnectionService : Service() {
    private var watcher: Job? = null
    private var card: Job? = null

    /** One trailing current-state post, including after immediate dashboard transitions. */
    private val summaryUpdates = Channel<Unit>(Channel.CONFLATED)

    /** What the foreground notification shows now, rebuilt only when it changes. */
    private var shown: Shown? = null

    /** [lock] words the Attached content. */
    private data class Shown(
        val count: Int,
        val title: String?,
        val lock: LockDetail,
        val fields: List<String> = io.github.erikfrish.herdline.data.NotificationFields.DEFAULT,
        val agents: Int = 0,
        val needYou: Int = 0,
        val connection: AttachedState = AttachedState.Connecting,
        val summary: AgentSummary? = null,
    )

    /** Nodes whose connection-lost note is posted, to re-post it when the privacy setting changes. */
    private val lost = HashMap<String, Connection>()

    /** The lock-screen privacy last applied to the lost notes, to notice setting changes. */
    private var appliedLock: LockDetail? = null

    /** The locales this service's cards were last worded for, to skip other configuration changes. */
    private var locales: LocaleList? = null

    override fun onCreate() {
        super.onCreate()
        locales = resources.configuration.locales
    }

    /**
     * A system language change, and from Android 13 the per-app language,
     * arrives here: this service's cards are re-posted in the new language
     * (HerdlineApp re-words the channels and agent notes). Rotation, night
     * mode and the like re-post nothing.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.locales == locales) return
        locales = newConfig.locales
        relocalize()
    }

    /**
     * Re-posts this service's cards in place and silently, with the text of
     * the language in effect now ([AppLanguages.localized]): the live or
     * Attached card and the lost-connection notes. Same IDs, tags, privacy,
     * promotion request and tap targets; nothing reconnects.
     */
    private fun relocalize() {
        if (!notes.canNotify()) return
        shown?.let {
            NotificationPostTime.mark()
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, build(it))
            if (it.summary != null) summaryUpdates.trySend(Unit)
        }
        repostLost((application as HerdlineApp).settings.settings.value.lockDetail)
    }

    /** The process's agent notifications, owned by [HerdlineApp]. */
    private val notes: AgentNotifications get() = (application as HerdlineApp).notifications

    /** When the Now Bar's running clock started (K2). */
    private val workClock = WorkClock()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as HerdlineApp
        if (intent?.action == ACTION_DISCONNECT_ALL) {
            app.disconnectAll()
            stopSelf()
            return START_NOT_STICKY
        }
        val count = app.connections.value.size
        if (count == 0) {
            // Started with startForegroundService: Android requires the promotion even when stopping at once.
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                build(Shown(0, null, app.settings.settings.value.lockDetail)),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
            )
            stopSelf()
            return START_NOT_STICKY
        }
        val settings = app.settings.settings.value
        if (LockGate.held) {
            LockGate.held = false
            notes.republish(settings.lockDetail)
        }
        val state = (shown ?: Shown(count, null, settings.lockDetail))
            .copy(count = count, title = app.connections.value.values.firstOrNull()?.node?.title, fields = settings.notificationFields, connection = attachedState(app.connections.value.values.map { it.state.value }))
        shown = state
        NotificationPostTime.mark()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            build(state),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            },
        )
        if (state.summary != null) summaryUpdates.trySend(Unit)
        if (watcher == null) {
            watcher = app.scope.launch {
                forwardEach(app.connections) { connection -> forward(app, connection) }
            }
        }
        if (card == null) card = watchCard(app)
        return START_STICKY
    }

    private suspend fun forward(app: HerdlineApp, connection: Connection): Unit = coroutineScope {
        connection.events.collect { event ->
            if (event is Connection.Event.Notification) {
                val settings = app.settings.settings.value
                // Before any switch: a pane notification nothing shows still makes its pane-less copy an echo.
                notes.received(connection.node.id, event.pane)
                // Unless this host's session screen is resumed and unlocked, whose banner shows it
                // instead: also on Hosts, Settings or another host, where nothing showed it (BN-1 §2).
                val route = routeNote(
                    viewing = app.viewingSession == connection.node.id,
                    locked = LockGate.isDeviceLocked(this@ConnectionService),
                    enabled = if (event.attention) settings.notifyAttention else settings.notifyDone,
                )
                if (route == NoteSurface.System) launch {
                    val view = connection.view.value
                    // A finished agent says what it did: its reply's first line, when the transcript can be read in time.
                    val reply = if (!event.attention && event.pane != null && isChatAgent(view?.agentIn(event.pane)?.agent)) {
                        withTimeoutOrNull(REPLY_WAIT_MS) {
                            connection.transcript(transcriptRequest(event.pane, null, TranscriptRead.Tail)).getOrNull()
                        }?.let(::replyLine)
                    } else null
                    // A question the agent waits on: answerable from the shade when its host lists it in time (K1).
                    val boot = view?.boot
                    val ask = if (event.attention && event.pane != null && boot != null) {
                        withTimeoutOrNull(REPLY_WAIT_MS) { readShadeAsk(connection, boot, event.pane) }
                    } else null
                    notes.post(
                        nodeId = connection.node.id,
                        node = connection.node.title,
                        pane = event.pane,
                        agent = view?.agents?.firstOrNull { it.pane == event.pane }?.displayName,
                        title = readableTitle(event.title) ?: connection.node.title,
                        // Herdr's body names tabs by number, so two agents read the
                        // same (lab.3 D6); the Herdr path and the pane's task tell them apart.
                        body = reply ?: event.pane?.let { pane -> view?.let { notificationBody(it, pane) } } ?: event.body,
                        attention = event.attention,
                        lock = settings.lockDetail,
                        ask = ask,
                    )
                }
            }
        }
    }

    /** Follows every attached node's state and view, and the settings. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun watchCard(app: HerdlineApp): Job = app.scope.launch {
        val lastSeen = HashMap<String, Long>()
        val connected = HashMap<String, Boolean>()
        // Android may discard an update above its per-package enqueue rate.
        // Keep one trailing dashboard update, rather than posting every agent event.
        launch {
            for (ignored in summaryUpdates) {
                delay(1_000)
                NotificationPostTime.awaitQuiet()
                while (summaryUpdates.tryReceive().isSuccess) { /* Keep only the latest snapshot. */ }
                val latest = shown ?: continue
                if (notes.canNotify()) {
                    NotificationPostTime.mark()
                    NotificationManagerCompat.from(this@ConnectionService).notify(NOTIFICATION_ID, build(latest))
                }
            }
        }
        val nodes = app.connections.flatMapLatest { connections ->
            if (connections.isEmpty()) {
                flowOf(emptyList())
            } else {
                combine(connections.values.map { c -> combine(c.state, c.view) { state, view -> Triple(c, state, view) } }) { it.toList() }
            }
        }
        // The lock edge (screen off / on / unlock) re-posts the card so the
        // lock screen shows only the permitted content, however the system's
        // own redaction is set (lab.3 finding D10).
        val service = this@ConnectionService
        LockGate.onLockChange = {
            shown?.let { latest ->
                if (notes.canNotify()) {
                    NotificationPostTime.mark()
                    NotificationManagerCompat.from(service).notify(NOTIFICATION_ID, build(latest))
                    if (latest.summary != null) summaryUpdates.trySend(Unit)
                }
            }
        }
        // Below Android 13 an in-app language change reaches no configuration callback.
        launch { AppLanguages.changes.drop(1).collect { relocalize() } }
        combine(nodes, app.settings.settings) { list, settings -> list to settings }
            .collect { (list, settings) ->
                val now = System.currentTimeMillis()
                val context = this@ConnectionService
                // A privacy-setting change re-posts the lost note: it is not re-posted
                // on the lock edge, so a note posted under Names would keep the host
                // under Hidden (P8). HerdlineApp re-posts the agent notes.
                if (appliedLock != settings.lockDetail) {
                    appliedLock = settings.lockDetail
                    repostLost(settings.lockDetail)
                }
                // A node detached by the user: its notifications are no longer current either.
                val present = list.map { it.first.node.id }.toSet()
                (connected.keys - present).forEach { gone ->
                    notes.linkChanged(gone, up = false, at = lastSeen[gone] ?: now, lock = settings.lockDetail)
                    lost[gone]?.let(::cancelLost)
                    connected.remove(gone)
                    lastSeen.remove(gone)
                }
                val snapshots = list.map { (connection, state, view) ->
                    val id = connection.node.id
                    val up = state is Connection.State.Connected
                    if (up) lastSeen[id] = now
                    val was = connected[id]
                    if (was != up) {
                        if (was == true && !connection.isClosed) noticeLost(connection, settings) else if (up) cancelLost(connection)
                        if (was != null) notes.linkChanged(id, up, lastSeen[id] ?: now, settings.lockDetail)
                        connected[id] = up
                    }
                    if (up && view != null) {
                        notes.resolve(id, view)
                    }
                    NodeSnapshot(up, view)
                }
                val next = Shown(
                    count = list.size,
                    title = list.firstOrNull()?.first?.node?.title,
                    lock = settings.lockDetail,
                    fields = settings.notificationFields,
                    agents = snapshots.sumOf { it.view?.agents?.size ?: 0 },
                    needYou = snapshots.sumOf { snapshot -> snapshot.view?.agents?.count { it.status == AgentStatus.Blocked } ?: 0 },
                    connection = attachedState(list.map { it.second }),
                    // Every connected agent's counts, all the time: the live update carries what is going on
                    // without a switch. Live updates off leaves the plain Attached content.
                    summary = if (settings.liveActivity) agentSummary(snapshots) else null,
                )
                notes.card = next.summary?.let { if (it.available) Promotion.Requested else Promotion.Stale }
                    ?: Promotion.NoCard
                if (next != shown && next.count > 0) {
                    val previous = shown
                    shown = next
                    // Mode/privacy and connection-loss transitions are never delayed.
                    if (next.summary != null && previous?.summary != null &&
                        next.summary.unavailable == previous.summary.unavailable && next.summary.available == previous.summary.available) {
                        summaryUpdates.trySend(Unit)
                    } else if (notes.canNotify()) {
                        NotificationPostTime.mark()
                        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, build(next))
                        if (next.summary != null || previous?.summary != null) summaryUpdates.trySend(Unit)
                    }
                }
            }
    }

    /** A quiet note that the SSH link dropped while the app was away; the daemon is unaffected. */
    private fun noticeLost(connection: Connection, settings: Settings) {
        val app = application as HerdlineApp
        if (app.foreground || !settings.notifyConnection || !notes.canNotify()) return
        lost[connection.node.id] = connection
        postLost(connection, settings.lockDetail)
    }

    /** Re-posts the lost notes still shown, with [lock]'s words; forgets the ones the user swiped. */
    private fun repostLost(lock: LockDetail) {
        val active = getSystemService(NotificationManager::class.java).activeNotifications
        lost.values.toList().forEach { connection ->
            if (active.any { it.id == LOST_ID && it.tag == lostTag(connection) }) {
                postLost(connection, lock)
            } else {
                lost.remove(connection.node.id)
            }
        }
    }

    private fun postLost(connection: Connection, lock: LockDetail) {
        val tag = lostTag(connection)
        val words = lostContent(ResourceTexts(AppLanguages.localized(this)), connection.node.title, lock)
        val notification = NotificationCompat.Builder(this, AgentNotifications.CHANNEL_CONNECTION)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(words.main.title)
            .setContentText(words.main.text)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(notes.open(connection.node.id, null, tag))
            .setVisibility(AgentNotifications.visibility(lock))
            .setPublicVersion(notes.publicOf(AgentNotifications.CHANNEL_CONNECTION, words.public).build())
        NotificationPostTime.mark()
        NotificationManagerCompat.from(this).notify(tag, LOST_ID, notification.build())
    }

    private fun cancelLost(connection: Connection) {
        lost.remove(connection.node.id)
        NotificationManagerCompat.from(this).cancel(lostTag(connection), LOST_ID)
    }

    private fun lostTag(connection: Connection) = "lost\n" + connection.node.id

    private fun build(shown: Shown): Notification {
        // Chosen per lock state; LockGate re-posts this card on the lock and
        // unlock edges (onLockChange), so the lock screen shows only the
        // permitted words whatever Android's own redaction is (D10, lab.6 I1).
        val locked = LockGate.isDeviceLocked(this)
        val local = AppLanguages.localized(this)
        shown.summary?.let { return buildSummary(it, local) }
        notes.promotionRequested = false
        preview.value = NotificationCardPreview(shown.count, shown.title, shown.agents, shown.needYou, shown.lock, shown.connection)
        val content = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val disconnect = PendingIntent.getService(
            this, 1, Intent(this, ConnectionService::class.java).setAction(ACTION_DISCONNECT_ALL), PendingIntent.FLAG_IMMUTABLE,
        )
        val words = attachedContent(ResourceTexts(local), shown.count, shown.title, shown.lock, locked, shown.fields, shown.agents, shown.needYou, shown.connection, attachedTitle(local, shown.connection))
        return NotificationCompat.Builder(this, AgentNotifications.CHANNEL_QUIET)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(content)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(words.main.title)
            .setContentText(words.main.text)
            .setShowWhen(false)
            .addAction(0, local.getString(R.string.disconnect), disconnect)
            .setVisibility(AgentNotifications.visibility(shown.lock))
            .setPublicVersion(notes.publicOf(AgentNotifications.CHANNEL_QUIET, words.public).setOngoing(true).setShowWhen(false).build())
            .build()
    }

    /** Counts, never names, on both faces: the lock screen and the Now Bar show the same. */
    private fun buildSummary(summary: AgentSummary, local: Context): Notification {
        val working = local.getString(R.string.live_summary_working)
        val waiting = local.getString(R.string.live_summary_waiting)
        val idle = local.getString(R.string.live_summary_idle)
        // A state nobody is in is left out; with none left the line is the scope alone.
        val counts = AgentSummaryNotification.countsLine(summary, working, waiting, idle) { label, n -> local.getString(R.string.live_summary_count, label, n) }
        val scope = buildList {
            if (summary.unavailable > 0) add(local.resources.getQuantityString(R.plurals.live_summary_unavailable, summary.unavailable, summary.unavailable))
            add(local.getString(when {
                !summary.available -> R.string.live_summary_scope_offline
                summary.partial -> R.string.live_summary_scope_partial
                else -> R.string.live_summary_scope
            }))
            if (summary.done > 0) add(local.getString(R.string.live_summary_done, summary.done))
            if (summary.unknown > 0) add(local.getString(R.string.live_summary_unknown, summary.unknown))
        }.joinToString(" · ")
        val title = local.getString(when {
            !summary.available -> R.string.live_summary_offline
            summary.partial -> R.string.live_summary_partial
            else -> R.string.live_summary_title
        })
        val detail = if (summary.available && counts.isNotEmpty()) "$counts\n$scope" else scope
        val chip = when {
            !summary.available -> ""
            summary.partial -> local.getString(R.string.live_summary_chip_partial)
            summary.waiting > 0 -> local.getString(R.string.live_summary_chip_waiting, summary.waiting)
            summary.working > 0 -> local.getString(R.string.live_summary_chip_working, summary.working)
            else -> local.getString(R.string.live_summary_chip_idle, summary.atRest)
        }
        val spoken = "$title, $detail"
        val glyph = when {
            !summary.available -> LiveGlyph.Disconnected
            summary.waiting > 0 -> LiveGlyph.NeedsInput
            summary.working > 0 -> LiveGlyph.Working
            else -> LiveGlyph.Done
        }
        val open = notes.openAgents()
        // Promoted the whole time it is current, idle included, so the Now Bar always holds it.
        val promote = summary.available
        notes.promotionRequested = promote
        // The Settings preview shows the Attached content, never this dashboard.
        preview.value = null
        // K2: one agent working and none waiting: the system ticks its working time between updates.
        val since = workClock.since(summary, System.currentTimeMillis())
        fun face() = NotificationCompat.Builder(this, if (promote) AgentNotifications.CHANNEL_LIVE else AgentNotifications.CHANNEL_QUIET)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSmallIcon(glyphIcon(glyph))
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .apply { if (since != null) setWhen(since).setUsesChronometer(true).setShowWhen(true) else setShowWhen(false) }
            .setRequestPromotedOngoing(promote)
        fun render(builder: NotificationCompat.Builder) = AgentSummaryNotification.build(
            this, builder, summary, title, scope, working, waiting, idle, detail, chip, spoken,
        )
        val public = render(face())
        return render(face().setPublicVersion(public))
    }

    override fun onDestroy() {
        watcher?.cancel()
        watcher = null
        card?.cancel()
        card = null
        summaryUpdates.close()
        shown = null
        preview.value = null
        LockGate.onLockChange = null
        notes.card = Promotion.NoCard
        notes.promotionRequested = false
        // The lost notes belong to connections that are gone.
        lost.values.toList().forEach(::cancelLost)
        // Nothing keeps the process alive now: the notes left in the shade
        // take their locked words for good, until a connection starts again.
        notes.hold((application as HerdlineApp).settings.settings.value.lockDetail)
        super.onDestroy()
    }

    companion object {
        /** How long a finished agent's notification waits for its reply's first line. */
        private const val REPLY_WAIT_MS = 1500L
        internal const val NOTIFICATION_ID = 1
        private const val LOST_ID = 4
        private const val ACTION_DISCONNECT_ALL = "io.github.erikfrish.herdline.DISCONNECT_ALL"

        internal val preview = MutableStateFlow<NotificationCardPreview?>(null)

        fun update(context: Context) {
            val app = context.applicationContext as HerdlineApp
            val intent = Intent(context, ConnectionService::class.java)
            if (app.connections.value.isEmpty()) {
                context.stopService(intent)
            } else {
                ContextCompat.startForegroundService(context, intent)
            }
        }
    }
}

/**
 * Runs [forward] for every value of each emitted map, and ends all of them
 * when the map changes: the next map's collectors replace the last one's
 * instead of piling up beside them.
 */
internal suspend fun <T> forwardEach(maps: Flow<Map<String, T>>, forward: suspend (T) -> Unit) {
    maps.collectLatest { items ->
        coroutineScope { items.values.forEach { item -> launch { forward(item) } } }
    }
}
