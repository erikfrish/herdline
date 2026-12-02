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
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.readableTitle
import io.github.erikfrish.herdline.data.AppLanguages
import io.github.erikfrish.herdline.data.LockDetail
import io.github.erikfrish.herdline.data.Settings
import io.github.erikfrish.herdline.ui.MainActivity
import io.github.erikfrish.herdline.ui.session.notificationBody
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * Keeps attached connections alive while the app is in the background, and
 * turns the daemon's own agent notifications (an agent needs input or
 * finished) into Android notifications. The daemon keeps running regardless.
 *
 * The foreground notification doubles as the live update of pinned agents
 *. It lives exactly as long as the service, so a killed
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

    /** Agents swiped off a card that followed them unpinned. */
    private val muted = java.util.Collections.synchronizedSet(HashSet<MonitorKey>())

    /**
     * [lock] words the Attached content and [live] the live update; [minute]
     * changes once a minute while a shown row has a time, so "N min" refreshes.
     */
    private data class Shown(
        val count: Int,
        val title: String?,
        val card: LiveCard?,
        val lock: LockDetail,
        val live: LockDetail,
        val promote: Boolean,
        val fields: List<String> = io.github.erikfrish.herdline.data.NotificationFields.DEFAULT,
        val agents: Int = 0,
        val needYou: Int = 0,
        val connection: AttachedState = AttachedState.Connecting,
        val minute: Long = 0,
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
        if (!AgentNotifications.canNotify(this)) return
        shown?.let {
            NotificationPostTime.mark()
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, build(it))
            if (it.summary != null) summaryUpdates.trySend(Unit)
        }
        repostLost((application as HerdlineApp).settings.settings.value.lockDetail)
    }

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
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_HIDE_SUMMARY || (intent?.action == ACTION_CARD_DISMISSED && shown?.summary != null)) {
            app.settings.update { it.copy(liveSummary = false) }
            return START_STICKY
        }
        if (intent?.action == ACTION_CARD_DISMISSED || intent?.action == ACTION_UNPIN) {
            // Swipe and Unpin both unpin what the live update showed, never
            // pins the plain Attached content left unnamed (NB-C2). The
            // pin change updates the foreground notification in place to the
            // unpromoted Attached content; a swiped one is not raised again.
            // Agents the card followed on its own are muted until their episode ends.
            val dismissed = dismissedPins(shown?.card)
            if (app.monitor.monitored.value.isEmpty()) muted += dismissed else app.monitor.unpin(dismissed)
            return START_STICKY
        }
        val settings = app.settings.settings.value
        if (LockGate.held) {
            LockGate.held = false
            AgentNotifications.republish(this, settings.lockDetail)
        }
        val live = liveLevel(app.settings.liveLockDetail.value, settings.lockDetail)
        val state = (shown ?: Shown(count, null, null, settings.lockDetail, live, settings.liveActivity))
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
                app.connections.collectLatest { connections ->
                    connections.values.forEach { connection -> launch { forward(app, connection) } }
                }
            }
        }
        if (card == null) card = watchCard(app)
        return START_STICKY
    }

    private suspend fun forward(app: HerdlineApp, connection: Connection) {
        connection.events.collect { event ->
            if (event is Connection.Event.Notification) {
                val settings = app.settings.settings.value
                // Before any switch: a pane notification nothing shows still makes its pane-less copy an echo.
                AgentNotifications.received(this, connection.node.id, event.pane)
                // Unless this host's session screen is resumed and unlocked, whose banner shows it
                // instead: also on Hosts, Settings or another host, where nothing showed it (BN-1 §2).
                val route = routeNote(
                    viewing = app.viewingSession == connection.node.id,
                    locked = LockGate.isDeviceLocked(this),
                    enabled = if (event.attention) settings.notifyAttention else settings.notifyDone,
                )
                if (route == NoteSurface.System) {
                    val view = connection.view.value
                    AgentNotifications.post(
                        this,
                        nodeId = connection.node.id,
                        node = connection.node.title,
                        pane = event.pane,
                        agent = view?.agents?.firstOrNull { it.pane == event.pane }?.displayName,
                        title = readableTitle(event.title) ?: connection.node.title,
                        // Herdr's body names tabs by number, so two agents read the
                        // same (lab.3 D6); the Herdr path and the pane's task tell them apart.
                        body = event.pane?.let { pane -> view?.let { notificationBody(it, pane) } } ?: event.body,
                        attention = event.attention,
                        lock = settings.lockDetail,
                    )
                }
            }
        }
    }

    /** Follows every attached node's state and view, the pinned agents and the settings. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun watchCard(app: HerdlineApp): Job = app.scope.launch {
        val lastSeen = HashMap<String, Long>()
        val connected = HashMap<String, Boolean>()
        val clock = StatusClock()
        val done = DoneCards()
        var followed = emptySet<MonitorKey>()
        val expiryTick = MutableStateFlow(0L)
        var expiry: Job? = null
        // Android may discard an update above its per-package enqueue rate.
        // Keep one trailing dashboard update, rather than posting every agent event.
        launch {
            for (ignored in summaryUpdates) {
                delay(1_000)
                NotificationPostTime.awaitQuiet()
                while (summaryUpdates.tryReceive().isSuccess) { /* Keep only the latest snapshot. */ }
                val latest = shown ?: continue
                if (AgentNotifications.canNotify(this@ConnectionService)) {
                    NotificationPostTime.mark()
                    NotificationManagerCompat.from(this@ConnectionService).notify(NOTIFICATION_ID, build(latest))
                }
            }
        }
        /** Pinned agents whose current Blocked episode was handed to an attention notification. */
        val handedOff = HashSet<MonitorKey>()
        val minutes = flow {
            while (true) {
                emit(System.currentTimeMillis() / 60_000)
                delay(60_000 - System.currentTimeMillis() % 60_000)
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
                if (AgentNotifications.canNotify(service)) {
                    NotificationPostTime.mark()
                    NotificationManagerCompat.from(service).notify(NOTIFICATION_ID, build(latest))
                    if (latest.summary != null) summaryUpdates.trySend(Unit)
                }
            }
        }
        // Below Android 13 an in-app language change reaches no configuration callback.
        launch { AppLanguages.changes.drop(1).collect { relocalize() } }
        val choices = combine(app.monitor.monitored, app.settings.settings, app.settings.liveLockDetail) { monitored, settings, live ->
            Triple(monitored, settings, liveLevel(live, settings.lockDetail))
        }
        val ticks = combine(minutes, expiryTick) { minute, _ -> minute }
        combine(nodes, choices, ticks) { list, (monitored, settings, level), minute -> Choice(list, monitored, settings, level, minute) }
            .collect { (list, monitored, settings, level, minute) ->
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
                    AgentNotifications.linkChanged(context, gone, up = false, at = lastSeen[gone] ?: now, lock = settings.lockDetail)
                    clock.forget(gone)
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
                        if (was != null) AgentNotifications.linkChanged(context, id, up, lastSeen[id] ?: now, settings.lockDetail)
                        if (!up) clock.forget(id)
                        connected[id] = up
                    }
                    if (up && view != null) {
                        AgentNotifications.resolve(context, id, view)
                        view.agents.forEach { clock.observe(MonitorKey(id, it.pane), it.status, now) }
                    }
                    NodeSnapshot(id, connection.node.title, up, view, lastSeen[id] ?: now)
                }
                muted.retainAll(stillMuted(snapshots, muted))
                // Unpinned, the card follows what is going on, but only where the user's lock level lets it say
                // something: at Hidden it would read "Unlock for details" and nothing else.
                followed = if (monitored.isEmpty() && level == LockDetail.Hidden) emptySet() else followedAgents(snapshots, monitored, followed, muted)
                val raw = if (settings.liveActivity) liveCard(snapshots, followed, clock::since, clock::worked) else null
                val live = done.visible(raw, followed, now)
                expiry?.cancel()
                expiry = done.nextExpiry(now)?.let { deadline ->
                    launch {
                        delay(deadline - now)
                        expiryTick.value++
                    }
                }
                if (raw?.staleSince == null) {
                    handOff(app, raw?.rows.orEmpty(), list, settings, handedOff)
                }
                val next = Shown(
                    count = list.size,
                    title = list.firstOrNull()?.first?.node?.title,
                    card = live,
                    lock = settings.lockDetail,
                    live = level,
                    promote = settings.liveActivity,
                    fields = settings.notificationFields,
                    agents = snapshots.sumOf { it.view?.agents?.size ?: 0 },
                    needYou = snapshots.sumOf { snapshot -> snapshot.view?.agents?.count { it.status == AgentStatus.Blocked } ?: 0 },
                    connection = attachedState(list.map { it.second }),
                    minute = if (!settings.liveSummary && live?.rows?.any { it.since != null || it.worked != null } == true) minute else 0,
                    summary = if (settings.liveSummary) agentSummary(snapshots) else null,
                )
                AgentNotifications.card = next.summary?.let {
                    when {
                        !it.available -> Promotion.Stale
                        it.active -> Promotion.Requested
                        else -> Promotion.NoCard
                    }
                } ?: cardPromotion(live?.let(::liveState))
                if (next != shown && next.count > 0) {
                    val previous = shown
                    shown = next
                    // Mode/privacy and connection-loss transitions are never delayed.
                    if (next.summary != null && previous?.summary != null &&
                        next.summary.unavailable == previous.summary.unavailable && next.summary.available == previous.summary.available) {
                        summaryUpdates.trySend(Unit)
                    } else if (AgentNotifications.canNotify(context)) {
                        NotificationPostTime.mark()
                        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, build(next))
                        if (next.summary != null || previous?.summary != null) summaryUpdates.trySend(Unit)
                    }
                }
            }
    }

    private data class Choice(
        val list: List<Triple<Connection, Connection.State, ShellView?>>,
        val monitored: Set<MonitorKey>,
        val settings: Settings,
        val level: LockDetail,
        val minute: Long,
    )


    /**
     * A pinned agent turned Blocked: the live update drops it, and one
     * attention notification takes over, deduplicated with Herdr's own
     *. An episode counts as handed off only once a note could
     * be posted: one that begins in the foreground is handed off when the app
     * goes to the background (NB-C1), on the card's next update, at the
     * latest the minute tick.
     */
    private fun handOff(
        app: HerdlineApp,
        rows: List<LiveRow>,
        list: List<Triple<Connection, Connection.State, ShellView?>>,
        settings: Settings,
        handedOff: HashSet<MonitorKey>,
    ) {
        val blocked = rows.filter { it.status == AgentStatus.Blocked }
        handedOff.retainAll(blocked.map { it.key }.toSet())
        blocked.forEach { row ->
            if (app.foreground || !handedOff.add(row.key) || !settings.notifyAttention) return@forEach
            val view = list.firstOrNull { it.first.node.id == row.nodeId }?.third
            AgentNotifications.handoff(
                this,
                nodeId = row.nodeId,
                node = row.node,
                pane = row.pane,
                agent = row.name,
                title = row.title ?: row.node,
                body = view?.let { notificationBody(it, row.pane) },
                lock = settings.lockDetail,
            )
        }
    }

    /** A quiet note that the SSH link dropped while the app was away; the daemon is unaffected. */
    private fun noticeLost(connection: Connection, settings: Settings) {
        val app = application as HerdlineApp
        if (app.foreground || !settings.notifyConnection || !AgentNotifications.canNotify(this)) return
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
            .setContentIntent(AgentNotifications.open(this, connection.node.id, null, tag))
            .setVisibility(AgentNotifications.visibility(lock))
            .setPublicVersion(AgentNotifications.publicOf(this, AgentNotifications.CHANNEL_CONNECTION, words.public).build())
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
        val time = DateFormat.getTimeFormat(local)
        shown.summary?.let { return buildSummary(it, local) }
        val fields = liveFields(ResourceLiveTexts(local), shown.card, shown.live, locked, System.currentTimeMillis(), shown.fields) { time.format(it) }
        val requestPromotion = shown.promote && fields?.promote == true
        AgentNotifications.promotionRequested = requestPromotion
        preview.value = NotificationCardPreview(shown.card, shown.count, shown.title, shown.agents, shown.needYou, if (fields == null) shown.lock else shown.live, shown.connection)
        val top = fields?.top ?: shown.card?.rows?.firstOrNull()
        val content = if (top != null) {
            AgentNotifications.open(this, top.nodeId, top.pane, "live")
        } else {
            PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        // Android 14+ lets the user swipe the foreground notification away: that unpins.
        val dismiss = PendingIntent.getService(
            this, 2, Intent(this, ConnectionService::class.java).setAction(ACTION_CARD_DISMISSED), PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, AgentNotifications.CHANNEL_LIVE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(content)
            .setDeleteIntent(dismiss)
        if (fields == null) {
            val disconnect = PendingIntent.getService(
                this, 1, Intent(this, ConnectionService::class.java).setAction(ACTION_DISCONNECT_ALL), PendingIntent.FLAG_IMMUTABLE,
            )
            val words = attachedContent(ResourceTexts(local), shown.count, shown.title, shown.lock, locked, shown.fields, shown.agents, shown.needYou, shown.connection, attachedTitle(local, shown.connection))
            return builder
                .setChannelId(AgentNotifications.CHANNEL_QUIET)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(words.main.title)
                .setContentText(words.main.text)
                .setShowWhen(false)
                .addAction(0, local.getString(R.string.disconnect), disconnect)
                .setVisibility(AgentNotifications.visibility(shown.lock))
                .setPublicVersion(AgentNotifications.publicOf(this, AgentNotifications.CHANNEL_QUIET, words.public).setOngoing(true).setShowWhen(false).build())
                .build()
        }
        val main = fields.main
        builder
            .setSmallIcon(glyphIcon(main.glyph))
            .setContentTitle(main.title)
            .setContentText(main.text)
            .setTicker(main.spoken)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(AgentNotifications.visibility(shown.live))
        main.liveTime(builder)
        main.big?.let { builder.setStyle(NotificationCompat.BigTextStyle().bigText(it)) }
        builder.setRequestPromotedOngoing(requestPromotion)
        if (fields.unpin) {
            val unpin = PendingIntent.getService(
                this, 3, Intent(this, ConnectionService::class.java).setAction(ACTION_UNPIN), PendingIntent.FLAG_IMMUTABLE,
            )
            // A card that follows agents on its own has no pin to remove: it hides them until their episode ends.
            val pinned = (application as HerdlineApp).monitor.monitored.value.isNotEmpty()
            builder.addAction(0, local.getString(if (pinned) R.string.live_unpin else R.string.live_hide), unpin)
        }
        val public = fields.public
        val publicBuilder = AgentNotifications.publicOf(this, AgentNotifications.CHANNEL_LIVE, NoteContent(public.title, public.text), glyphIcon(public.glyph))
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setRequestPromotedOngoing(requestPromotion)
        // The lock screen's own time and chip, as its level permits (NB-C4).
        public.liveTime(publicBuilder)
        public.big?.let { publicBuilder.setStyle(NotificationCompat.BigTextStyle().bigText(it)) }
        builder.setPublicVersion(publicBuilder.build())
        return builder.build()
    }

    /** Explicit dashboard opt-in permits counts, never names, on both notification faces. */
    private fun buildSummary(summary: AgentSummary, local: Context): Notification {
        val working = local.getString(R.string.live_summary_working)
        val waiting = local.getString(R.string.live_summary_waiting)
        val idle = local.getString(R.string.live_summary_idle)
        val counts = local.getString(R.string.live_summary_counts, summary.working, summary.waiting, summary.idle)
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
        val detail = if (summary.available) "$counts\n$scope" else scope
        val chip = when {
            !summary.available -> ""
            summary.partial -> local.getString(R.string.live_summary_chip_partial)
            summary.waiting > 0 -> local.getString(R.string.live_summary_chip_waiting, summary.waiting)
            summary.working > 0 -> local.getString(R.string.live_summary_chip_working, summary.working)
            else -> local.getString(R.string.live_summary_chip_idle, summary.idle)
        }
        val spoken = "$title, $detail"
        val glyph = when {
            !summary.available -> LiveGlyph.Disconnected
            summary.waiting > 0 -> LiveGlyph.NeedsInput
            summary.working > 0 -> LiveGlyph.Working
            else -> LiveGlyph.Done
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val hide = PendingIntent.getService(this, 4, Intent(this, ConnectionService::class.java).setAction(ACTION_HIDE_SUMMARY), PendingIntent.FLAG_IMMUTABLE)
        val promote = summary.available && summary.active
        AgentNotifications.promotionRequested = promote
        // The pinned-agent preview must not pretend this aggregate is its pinned face.
        preview.value = null
        fun face() = NotificationCompat.Builder(this, if (promote) AgentNotifications.CHANNEL_LIVE else AgentNotifications.CHANNEL_QUIET)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSmallIcon(glyphIcon(glyph))
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setShowWhen(false)
            .setRequestPromotedOngoing(promote)
        fun render(builder: NotificationCompat.Builder) = AgentSummaryNotification.build(
            this, builder, summary, title, scope, working, waiting, idle, detail, chip, spoken,
        )
        val public = render(face())
        return render(face().setPublicVersion(public).setDeleteIntent(hide)
            .addAction(0, local.getString(R.string.live_summary_stop), hide))
    }

    /**
     * This face's time: the status-bar chip text where the system shows one
     * (Android 16; null lets the chronometer show, "" the icon alone), and a
     * chronometer only from a time Herdline saw begin, never while the link
     * is down.
     */
    private fun LiveFace.liveTime(builder: NotificationCompat.Builder) {
        chip?.let { builder.setShortCriticalText(it) }
        since?.let { builder.setWhen(it).setShowWhen(true).setUsesChronometer(true) } ?: builder.setShowWhen(false)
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
        AgentNotifications.card = Promotion.NoCard
        AgentNotifications.promotionRequested = false
        // The lost notes belong to connections that are gone.
        lost.values.toList().forEach(::cancelLost)
        // Nothing keeps the process alive now: the notes left in the shade
        // take their locked words for good, until a connection starts again.
        AgentNotifications.hold(this, (application as HerdlineApp).settings.settings.value.lockDetail)
        super.onDestroy()
    }

    companion object {
        internal const val NOTIFICATION_ID = 1
        private const val LOST_ID = 4
        private const val ACTION_DISCONNECT_ALL = "io.github.erikfrish.herdline.DISCONNECT_ALL"
        private const val ACTION_CARD_DISMISSED = "io.github.erikfrish.herdline.CARD_DISMISSED"
        private const val ACTION_UNPIN = "io.github.erikfrish.herdline.UNPIN"
        private const val ACTION_HIDE_SUMMARY = "io.github.erikfrish.herdline.HIDE_SUMMARY"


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
