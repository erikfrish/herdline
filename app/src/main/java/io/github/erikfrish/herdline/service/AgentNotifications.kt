package io.github.erikfrish.herdline.service

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import androidx.annotation.RawRes
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.TranscriptBlock
import io.github.erikfrish.herdline.core.TranscriptKind
import io.github.erikfrish.herdline.core.TranscriptPage
import io.github.erikfrish.herdline.core.firstLine
import io.github.erikfrish.herdline.data.AppLanguages
import io.github.erikfrish.herdline.data.LockDetail
import io.github.erikfrish.herdline.ui.MainActivity
import io.github.erikfrish.herdline.core.Connection
import kotlinx.coroutines.withTimeoutOrNull

/** What the live card is doing, as far as the platform reports it. */
enum class Promotion {
    /** The live card setting is off. */
    Off,

    /** No live update is posted: the card is not showing, or shows the plain Attached content. */
    NoCard,

    /** The card is stale and is not offered for promotion. */
    Stale,

    /** A finished run's brief card: a past activity, so not offered for promotion. */
    Finished,

    /** Android before 16 has no promoted notifications: an ordinary ongoing card. */
    Unsupported,

    /** The user or the system does not allow Herdline promoted notifications. */
    NotAllowed,

    /** The posted card lacks what Android requires to promote it. */
    NotPromotable,

    /** Promotion requested and allowed; Android or the OEM has not promoted the posted card. */
    Requested,

    /** The system marked the posted card as promoted. */
    Promoted,
}

/** The first line of the newest assistant message of [page] that says anything; null when there is none. */
internal fun replyLine(page: TranscriptPage): String? =
    page.entries.asReversed().firstNotNullOfOrNull { entry ->
        if (entry.kind != TranscriptKind.Message || entry.role != "assistant") return@firstNotNullOfOrNull null
        entry.blocks.filterIsInstance<TranscriptBlock.Text>().firstNotNullOfOrNull { firstLine(it.text) }
    }

/**
 * Agent notifications: channels, one slot per (node, pane), the alert
 * policy, resolution, stale marking and the live card's promotion state.
 * Everything runs on the main thread.
 */
class AgentNotifications(private val context: Context) {
    companion object {
        const val CHANNEL_ATTENTION = "agent_attention_v2"
        const val CHANNEL_DONE = "agent_done_v2"
        const val CHANNEL_CONNECTION = "connection_status"
        const val CHANNEL_LIVE = "live_update"
        const val GROUP_LIVE = "herdline_live_update"

        /**
         * The foreground card while it has nothing to promote: plain Attached
         * content, or a dashboard with every agent idle. Minimum importance, so
         * it folds into the shade's silent group instead of holding its top.
         */
        const val CHANNEL_QUIET = "attached_quiet"

        /** Channel IDs of earlier versions, removed on upgrade. */
        private val OBSOLETE_CHANNELS = listOf("agents", "connection", "live_card", "agent_attention", "agent_done")

        /** ID shared by every per-(node, pane) agent notification; the tag tells them apart. */
        private const val AGENT_ID = 2
        private const val SUMMARY_ID = 3
        private const val AGENTS_REQUEST = 1

        /** How long after a burst of re-posts [reassert] checks what the shade shows. */
        private const val REASSERT_MS = 1_500L

        /** How long a shade answer waits for the host before it reads as not answered. */
        private const val ANSWER_WAIT_MS = 8_000L

        /** PUBLIC for Full; PRIVATE otherwise, with a publicVersion for the system's own redaction. */
        internal fun visibility(lock: LockDetail): Int =
            if (lock == LockDetail.Full) NotificationCompat.VISIBILITY_PUBLIC else NotificationCompat.VISIBILITY_PRIVATE
    }

    /** One posted agent notification, kept to re-post it as stale or current. */
    private data class Note(
        val key: AlertKey,
        val kind: AlertKind,
        val node: String,
        val agent: String?,
        val title: String,
        val body: String?,
        val at: Long,
        /** When the link went down while this note was shown; null while current. */
        val staleSince: Long? = null,
        /** The question the shade can answer for it; null for none or one no longer asked from the shade. */
        val ask: ShadeAsk? = null,
    )

    /** What a child notification carries beyond its constant fields. */
    private data class ChildPost(val words: Redacted, val lock: LockDetail, val at: Long)
    private data class SummaryPost(val words: Redacted, val lock: LockDetail)

    private val alerts = AgentAlerts()

    /** Herdr's pane notifications as received, shared by the system notifications and the session banner. */
    internal val echoes = HerdrEcho()
    private val notes = HashMap<String, Note>()
    private val children = Posted<ChildPost>()
    private val summaries = Posted<SummaryPost>()

    private val main = Handler(Looper.getMainLooper())
    private var reassertLock: LockDetail? = null
    private val reassertNow = Runnable {
        val lock = reassertLock ?: return@Runnable
        reassertLock = null
        reassert(lock)
    }

    /** What the service last did with the live card, for [promotion]. */
    @Volatile
    internal var card: Promotion = Promotion.NoCard
    @Volatile
    internal var promotionRequested: Boolean = false

    internal data class PromotionDetails(val requested: Boolean, val allowed: Boolean?, val eligible: Boolean?, val shown: Boolean?)

    internal fun promotionDetails(): PromotionDetails {
        val requested = promotionRequested
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return PromotionDetails(requested, null, null, null)
        val manager = context.getSystemService(NotificationManager::class.java)
        val posted = manager.activeNotifications.firstOrNull { it.id == ConnectionService.NOTIFICATION_ID && it.tag == null }?.notification
        return PromotionDetails(requested, manager.canPostPromotedNotifications(), posted?.hasPromotableCharacteristics(), posted?.let { it.flags and Notification.FLAG_PROMOTED_ONGOING != 0 } ?: false)
    }

    private fun soundUri(@RawRes res: Int): Uri =
        Uri.parse("${ContentResolver.SCHEME_ANDROID_RESOURCE}://${context.packageName}/$res")

    /** Creates the channels, or renames them to the language in effect now. */
    fun createChannels() {
        val manager = context.getSystemService(NotificationManager::class.java)
        val texts = AppLanguages.localized(context)
        val soundAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        OBSOLETE_CHANNELS.forEach(manager::deleteNotificationChannel)
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_ATTENTION, texts.getString(R.string.channel_attention), NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(soundUri(R.raw.harp_ask), soundAttrs)
                },
                NotificationChannel(CHANNEL_DONE, texts.getString(R.string.channel_done), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    setSound(soundUri(R.raw.harp_done), soundAttrs)
                },
                NotificationChannel(CHANNEL_CONNECTION, texts.getString(R.string.channel_connection), NotificationManager.IMPORTANCE_LOW).apply { description = texts.getString(R.string.attached_detail) },
                // Android 16 promoted Live Updates / Now Bar require IMPORTANCE_DEFAULT or higher;
                // silence sound/vibration on the channel and post with GROUP_ALERT_SUMMARY.
                NotificationChannel(CHANNEL_LIVE, texts.getString(R.string.channel_live), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                },
                NotificationChannel(CHANNEL_QUIET, texts.getString(R.string.channel_quiet), NotificationManager.IMPORTANCE_MIN),
            ),
        )
    }

    /**
     * Removes every notification an earlier process left behind. Their words
     * and redaction lived in that process's memory, so nothing would re-post
     * them on the next lock or privacy-setting change, and one posted while
     * unlocked would show its full content on the lock screen (lab.7.1 S2).
     * Called once at process start, before anything is posted.
     */
    fun dropOrphans() {
        context.getSystemService(NotificationManager::class.java).cancelAll()
        children.clear()
        summaries.clear()
    }

    fun channelOf(kind: AlertKind): String = when (kind) {
        AlertKind.NeedsInput -> CHANNEL_ATTENTION
        AlertKind.Done -> CHANNEL_DONE
    }

    internal fun canNotify(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /**
     * The tap target of a notification: [pane] of [nodeId]. [identity] makes
     * the PendingIntent unique to its notification, so extras of one never
     * replace another's.
     */
    internal fun open(nodeId: String, pane: String?, identity: String): PendingIntent = PendingIntent.getActivity(
        context,
        identity.hashCode(),
        MainActivity.intent(context, nodeId, pane).setIdentifier(identity),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** The tap target of a summary or group notification: the Agents list. */
    internal fun openAgents(): PendingIntent = PendingIntent.getActivity(
        context,
        AGENTS_REQUEST,
        MainActivity.agentsIntent(context),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /**
     * Herdr's notification for [pane] of [nodeId] arrived, before its switch decides
     * whether anything shows it. A pane notification takes back the pane-less copy
     * posted just before it: Herdr's echo, come first.
     */
    fun received(nodeId: String, pane: String?) {
        val key = AlertKey(nodeId, pane)
        val now = System.currentTimeMillis()
        echoes.received(key, now)
        val bare = HerdrEcho.echoBefore(key, now, notes.values.associate { it.key to it.at }) ?: return
        val manager = context.getSystemService(NotificationManager::class.java)
        cancel(manager, bare)
        tidy(manager, nodeId)
    }

    /** A daemon notification for [pane] of [nodeId] arrived while Herdline is in the background; [received] saw it first. */
    internal fun post(
        nodeId: String,
        node: String,
        pane: String?,
        agent: String?,
        title: String,
        body: String?,
        attention: Boolean,
        lock: LockDetail,
        ask: ShadeAsk? = null,
    ) {
        if (!canNotify()) return
        val key = AlertKey(nodeId, pane)
        val now = System.currentTimeMillis()
        if (echoes.isEcho(key, now)) return
        val kind = if (attention) AlertKind.NeedsInput else AlertKind.Done
        val manager = context.getSystemService(NotificationManager::class.java)
        val alert = alerts.onEvent(key, kind, showing(manager, key.tag))
        if (alert == Alert.Skip) return
        val note = Note(key, kind, node, agent, title, body, now, ask = ask.takeIf { attention })
        notes[key.tag] = note
        publish(manager, note, lock, silent = alert == Alert.Silent, force = true)
    }

    /**
     * The user is looking at [pane] of [nodeId]: its notification goes away.
     * A repeat of the same state does not bring it back; the next new
     * Needs input or Done does.
     */
    fun clear(nodeId: String, pane: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        cancel(manager, AlertKey(nodeId, pane))
        tidy(manager, nodeId)
    }

    /** The daemon's [view] of [nodeId]: notifications whose state has passed are withdrawn. */
    fun resolve(nodeId: String, view: ShellView) {
        val manager = context.getSystemService(NotificationManager::class.java)
        var changed = false
        for (agent in view.agents) {
            val key = AlertKey(nodeId, agent.pane)
            if (alerts.onStatus(key, agent.status) && key.tag in notes) {
                cancel(manager, key)
                changed = true
            }
        }
        if (changed) tidy(manager, nodeId)
    }

    /**
     * The link to [nodeId] went down at [at], or came back ([up]). Posted
     * notifications of that node are re-posted silently, marked as not
     * current while the link is down.
     */
    fun linkChanged(nodeId: String, up: Boolean, at: Long, lock: LockDetail) {
        if (!canNotify()) return
        val manager = context.getSystemService(NotificationManager::class.java)
        val prefix = AlertKey.prefix(nodeId)
        for (note in notes.values.filter { it.key.nodeId == nodeId }) {
            if (showing(manager, note.key.tag)) {
                val next = note.copy(staleSince = if (up) null else at)
                notes[note.key.tag] = next
                publish(manager, next, lock, silent = true, force = false)
            } else {
                forget(note.key.tag)
            }
        }
        // D13: a summary without children is never left behind, on any path
        // that removes a node's last notification.
        if (notes.keys.none { it.startsWith(prefix) }) cancelSummary(manager, nodeId)
        scheduleReassert(lock)
    }

    /**
     * The last connection is going: nothing keeps this process alive after
     * it, so no lock edge may re-post a note again. Every shown note takes
     * its locked words now, before the link-down re-posts, whatever order
     * those come in (lab.7.3 J1). A connection starting the service again
     * releases [LockGate.held].
     */
    fun hold(lock: LockDetail) {
        LockGate.held = true
        republish(lock)
    }

    /**
     * Re-posts every shown notification on its own tag, silently. Called on
     * the lock and unlock edges, when the privacy setting changes and when
     * the language does: while the device is locked the permitted content
     * stands as the main content (see [publish]), and when it unlocks the
     * full content must return without a second sound. A re-post of
     * unchanged words is skipped.
     */
    fun republish(lock: LockDetail, force: Boolean = false) {
        if (!canNotify()) return
        val manager = context.getSystemService(NotificationManager::class.java)
        for (note in notes.values.filter { showing(manager, it.key.tag) }.sortedBy { it.at }) {
            publish(manager, note, lock, silent = true, force = force)
        }
        scheduleReassert(lock)
    }

    /** Checks the shade once the burst is over; a later burst moves the check. */
    private fun scheduleReassert(lock: LockDetail) {
        reassertLock = lock
        main.removeCallbacks(reassertNow)
        main.postDelayed(reassertNow, REASSERT_MS)
    }

    /**
     * Re-posts every shown note whose title or text in the shade differs from
     * the words last posted for it, or whose summary does: the platform drops
     * updates past its rate limit without telling the app.
     */
    private fun reassert(lock: LockDetail) {
        if (!canNotify()) return
        val manager = context.getSystemService(NotificationManager::class.java)
        val active = manager.activeNotifications
        fun differs(id: Int, tag: String, want: NoteContent?): Boolean {
            val shown = active.firstOrNull { it.id == id && it.tag == tag }?.notification ?: return false
            if (want == null) return false
            val extras = shown.extras
            return extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() != want.title ||
                extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() != want.text
        }
        for (note in notes.values.sortedBy { it.at }) {
            val tag = note.key.tag
            val nodeId = note.key.nodeId
            if (differs(AGENT_ID, tag, children[tag]?.words?.main) || differs(SUMMARY_ID, summaryTag(nodeId), summaries[summaryTag(nodeId)]?.words?.main)) {
                publish(manager, note, lock, silent = true, force = true)
            }
        }
    }

    /** The live card's state: what Herdline did with it, then what the platform says about promotion. */
    fun promotion(liveActivity: Boolean): Promotion {
        if (!liveActivity) return Promotion.Off
        val state = card
        if (state != Promotion.Requested) return state
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return Promotion.Unsupported
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.canPostPromotedNotifications()) return Promotion.NotAllowed
        val posted = manager.activeNotifications.firstOrNull { it.id == ConnectionService.NOTIFICATION_ID && it.tag == null }?.notification
            ?: return Promotion.NoCard
        if (posted.flags and Notification.FLAG_PROMOTED_ONGOING != 0) return Promotion.Promoted
        return if (posted.hasPromotableCharacteristics()) Promotion.Requested else Promotion.NotPromotable
    }

    /**
     * Opens the system page where the user allows or stops Herdline's
     * promoted notifications. Where this Android has no such page (API 36.0
     * answers -91, not resolved, without throwing: QA m43 C5), the app's
     * notification settings open instead; where neither opens, a message
     * says so. Never a silent no-op.
     */
    fun openSettings() {
        val pages = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) add(android.provider.Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
            add(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        }
        val opened = pages.any { action ->
            val intent = Intent(action).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            intent.resolveActivity(context.packageManager) != null &&
                runCatching { context.startActivity(intent) }.isSuccess
        }
        if (!opened) Toast.makeText(context, R.string.live_promotion_settings_missing, Toast.LENGTH_LONG).show()
    }

    /** The publicVersion carrying [content]. */
    internal fun publicOf(channel: String, content: NoteContent, icon: Int = R.drawable.ic_notification): NotificationCompat.Builder =
        NotificationCompat.Builder(context, channel)
            .setSmallIcon(icon)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setSubText(content.subText)

    private fun showing(manager: NotificationManager, tag: String): Boolean =
        manager.activeNotifications.any { it.id == AGENT_ID && it.tag == tag }

    private fun cancel(manager: NotificationManager, key: AlertKey) {
        manager.cancel(key.tag, AGENT_ID)
        forget(key.tag)
    }

    private fun forget(tag: String) {
        notes.remove(tag)
        children.forget(tag)
    }

    private fun cancelSummary(manager: NotificationManager, nodeId: String) {
        manager.cancel(summaryTag(nodeId), SUMMARY_ID)
        summaries.forget(summaryTag(nodeId))
    }

    /**
     * The user tapped [action] on [tag]'s notification, for question [dialogId] (K1): the answer
     * goes through the same dialog submit the Chat card uses, on the service's [connections]. The
     * notification then reads the result with a check and goes after [SHADE_DONE_MS], or says it
     * could not answer and stays, tapping into the app at the question.
     */
    suspend fun answer(fallback: AlertKey, dialogId: String, action: String, connections: Map<String, Connection>, lock: LockDetail) {
        val tag = fallback.tag
        val manager = context.getSystemService(NotificationManager::class.java)
        val note = notes[tag]
        val ask = note?.ask?.takeIf { it.question.dialogId == dialogId }
        val body = ask?.let { shadeAnswer(it.question, action) }
        val connection = note?.let { connections[it.key.nodeId] }
        // Below Android 12 the action cannot ask for unlock itself: approving waits for the app.
        val unlocked = action == ACTION_DENY || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S || !LockGate.isDeviceLocked(context)
        // A second tap on the same question while this one is in flight finds no ask and is refused.
        if (ask != null && note != null) notes[tag] = note.copy(ask = null)
        val code = if (ask != null && body != null && connection != null && unlocked) {
            withTimeoutOrNull(ANSWER_WAIT_MS) { connection.ingressSubmitDialog(ask.target, dialogId, body).getOrNull() }
        } else null
        val texts = AppLanguages.localized(context)
        val result = ask?.let { shadeResult(it.question, action, code, lock, ResourceShadeTexts(texts)) } ?: ShadeResult.Refused
        // A note this process never posted (it was restarted for the tap): the earlier one is gone, so say so.
        val key = note?.key ?: fallback
        val words = when (result) {
            is ShadeResult.Done -> "✓ " + result.words
            ShadeResult.Refused -> texts.getString(R.string.shade_answer_failed)
        }
        val child = NotificationCompat.Builder(context, CHANNEL_ATTENTION)
            .setSmallIcon(if (result is ShadeResult.Done) R.drawable.ic_done else R.drawable.ic_needs_input)
            .setWhen(note?.at ?: System.currentTimeMillis())
            .setShowWhen(true)
            .setContentTitle(words)
            .setContentIntent(open(key.nodeId, key.pane, key.tag))
            .setAutoCancel(true)
            .setGroup(group(key.nodeId))
            .setSilent(true)
            .setVisibility(visibility(lock))
        if (result is ShadeResult.Done) child.setTimeoutAfter(SHADE_DONE_MS)
        NotificationPostTime.mark()
        manager.notify(key.tag, AGENT_ID, child.build())
        children.forget(key.tag)
        if (result is ShadeResult.Done) {
            // Answered: nothing re-posts the question, and the summary goes with it.
            notes.remove(key.tag)
            main.postDelayed({ tidy(manager, key.nodeId) }, SHADE_DONE_MS + 100)
        } else if (note != null) {
            // Refused: it stays, to be answered in the app.
            notes[key.tag] = note.copy(ask = null)
        }
    }

    private fun answerIntent(key: AlertKey, dialogId: String, action: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        (key.tag + "\n" + dialogId + "\n" + action).hashCode(),
        Intent(context, ShadeAnswerReceiver::class.java)
            .setAction(ShadeAnswerReceiver.ACTION)
            .putExtra(ShadeAnswerReceiver.EXTRA_NODE, key.nodeId)
            .putExtra(ShadeAnswerReceiver.EXTRA_PANE, key.pane)
            .putExtra(ShadeAnswerReceiver.EXTRA_DIALOG, dialogId)
            .putExtra(ShadeAnswerReceiver.EXTRA_ACTION, action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /**
     * Drops the node's group summary once none of its agent notifications is
     * left (lab.3 finding D13): a summary alone in the shade reads as a
     * notification that goes nowhere. [cancel] forgets a note at once, while
     * the system still lists the cancelled notification for a moment, so only
     * notes still known here count, and of those only the ones still showing
     * (the user may have swiped one away).
     */
    private fun tidy(manager: NotificationManager, nodeId: String) {
        val prefix = AlertKey.prefix(nodeId)
        val left = notes.keys.any { it.startsWith(prefix) && showing(manager, it) }
        if (!left) cancelSummary(manager, nodeId)
    }

    private fun summaryTag(nodeId: String) = "agents\n$nodeId"

    private fun group(nodeId: String) = "agents:$nodeId"

    /**
     * Posts one agent notification and its group summary, with the words
     * [agentContent] and [summaryContent] choose for the lock state now.
     * [LockGate] re-posts both silently on the lock and unlock edges
     * ([republish]), so a notification posted unlocked is redacted when the
     * device locks and full again when it unlocks (D10, D11). Unless
     * [force], either is skipped when its content is the one already posted.
     */
    private fun publish(manager: NotificationManager, note: Note, lock: LockDetail, silent: Boolean, force: Boolean) {
        val nodeId = note.key.nodeId
        val attention = note.kind == AlertKind.NeedsInput
        val local = AppLanguages.localized(context)
        val stale = note.staleSince?.let { local.getString(R.string.live_stale, DateFormat.getTimeFormat(local).format(it)) }
        val locked = LockGate.isDeviceLocked(context)
        val texts = ResourceTexts(local)
        val channel = channelOf(note.kind)
        // The Needs input glyph: the same shape as the in-app Blocked diamond.
        val icon = if (attention) R.drawable.ic_needs_input else R.drawable.ic_notification
        val words = agentContent(texts, attention, note.node, note.agent, note.title, note.body, stale, lock, locked)
        if (children.put(note.key.tag, ChildPost(words, lock, note.at)) || force) {
            val child = NotificationCompat.Builder(context, channel)
                .setSmallIcon(icon)
                .setWhen(note.at)
                .setShowWhen(true)
                .setCategory(if (attention) NotificationCompat.CATEGORY_REMINDER else NotificationCompat.CATEGORY_STATUS)
                .setPriority(if (attention) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(open(nodeId, note.key.pane, note.key.tag))
                .setAutoCancel(true)
                .setGroup(group(nodeId))
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                // Still a fresh alert while locked: a Done on a locked phone is the main case.
                .setSilent(silent)
                .setContentTitle(words.main.title)
                .setContentText(words.main.text)
                .setSubText(words.main.subText)
                .setVisibility(visibility(lock))
                .setPublicVersion(publicOf(channel, words.public, icon).setWhen(note.at).setShowWhen(true).build())
            words.main.big?.let { child.setStyle(NotificationCompat.BigTextStyle().bigText(it)) }
            note.ask?.let { ask ->
                val showsWords = !locked || lock == LockDetail.Full
                val question = ask.question
                // The command approved shows above the buttons, the same text as the card.
                if (question is ShadeQuestion.Approval && showsWords) child.setStyle(NotificationCompat.BigTextStyle().bigText(question.prompt))
                val actions = shadeActions(question, local.getString(R.string.shade_deny), local.getString(R.string.shade_approve), showsWords)
                if (actions.isEmpty()) {
                    child.addAction(NotificationCompat.Action.Builder(0, local.getString(R.string.shade_answer), open(nodeId, note.key.pane, note.key.tag)).build())
                }
                actions.forEach { action ->
                    child.addAction(
                        NotificationCompat.Action.Builder(0, action.label, answerIntent(note.key, question.dialogId, action.id))
                            .setAuthenticationRequired(action.unlock)
                            .build(),
                    )
                }
            }
            NotificationPostTime.mark()
            manager.notify(note.key.tag, AGENT_ID, child.build())
        }

        val sum = summaryContent(texts, note.node, lock, locked)
        if (summaries.put(summaryTag(nodeId), SummaryPost(sum, lock)) || force) {
            val summary = NotificationCompat.Builder(context, CHANNEL_DONE)
                .setSmallIcon(R.drawable.ic_notification)
                .setGroup(group(nodeId))
                .setGroupSummary(true)
                .setContentIntent(openAgents())
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                .setSilent(true)
                .setAutoCancel(true)
                .setContentTitle(sum.main.title)
                .setVisibility(visibility(lock))
                .setPublicVersion(publicOf(CHANNEL_DONE, sum.public).build())
            NotificationPostTime.mark()
            manager.notify(summaryTag(nodeId), SUMMARY_ID, summary.build())
        }
    }
}

/**
 * Answers "is the screen locked" for the notification redaction (lab.3
 * finding D10), and drives the re-posts on the lock and unlock edges.
 *
 * Android shows publicVersion only when the system itself redacts, so with
 * the user's "show all notification content" on, VISIBILITY_PRIVATE plus
 * publicVersion leaks everything onto the lock screen. Instead, while the
 * screen is off or the keyguard holds, the permitted content is posted as the
 * main content. This object watches ACTION_SCREEN_OFF, ACTION_SCREEN_ON and
 * ACTION_USER_PRESENT (a runtime receiver, registered on the first locked
 * check), so the redaction is applied when the screen goes off and the full
 * content returns, silently, when the user is back.
 *
 * The screen going off counts as locked: with a lock delay ("lock after N
 * seconds") the keyguard engages later, on an alarm that sends no broadcast,
 * so checking the keyguard on SCREEN_OFF alone left the full content on the
 * lock screen (lab.7.1 S1). Waking inside the delay finds no keyguard on
 * SCREEN_ON, and the full content returns then.
 */
internal object LockGate {
    private var registered: Boolean = false

    /**
     * The user unlocked since the screen last went off. On the
     * ACTION_USER_PRESENT edge the keyguard can still report locked while it
     * animates away, which re-posted the redacted content instead of the full.
     */
    @Volatile
    private var present: Boolean = false

    /**
     * No connection service runs, so nothing keeps this process alive and it
     * may be killed at any moment; after that nothing re-posts a note on the
     * lock edge. Notes left in the shade then keep their locked words even
     * unlocked (lab.7.1 S2).
     */
    @Volatile
    internal var held: Boolean = false

    /** Re-posts the service's live card; set by [ConnectionService.watchCard]. */
    internal var onLockChange: (() -> Unit)? = null

    fun isDeviceLocked(context: Context): Boolean {
        // Registered on the first check, locked or not: content posted while
        // unlocked must be redacted on the next lock edge too.
        if (!registered) register(context.applicationContext)
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        return lockedNow(
            held = held,
            present = present,
            interactive = power?.isInteractive ?: true,
            keyguard = km != null && (km.isKeyguardLocked || km.isDeviceLocked),
        )
    }

    /**
     * Locked for redaction: notes are [held], the screen is off, or the
     * keyguard holds and the user has not unlocked since.
     */
    internal fun lockedNow(held: Boolean, present: Boolean, interactive: Boolean, keyguard: Boolean): Boolean =
        held || !interactive || (!present && keyguard)

    private fun register(context: Context) {
        registered = true
        ContextCompat.registerReceiver(
            context,
            object : BroadcastReceiver() {
                override fun onReceive(receiveContext: Context, intent: Intent) {
                    when (intent.action) {
                        Intent.ACTION_USER_PRESENT -> present = true
                        Intent.ACTION_SCREEN_OFF -> present = false
                    }
                    val app = receiveContext.applicationContext as? io.github.erikfrish.herdline.HerdlineApp ?: return
                    val lock = app.settings.settings.value.lockDetail
                    app.notifications.republish(lock)
                    onLockChange?.invoke()
                }
            },
            IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            // SystemUI, not the system uid, sends USER_PRESENT, so a
            // not-exported receiver never hears the unlock. All three actions
            // are protected broadcasts that no app can send.
            ContextCompat.RECEIVER_EXPORTED,
        )
    }
}
