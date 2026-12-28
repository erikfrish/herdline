package io.github.erikfrish.herdline.data

import android.content.Context
import android.content.SharedPreferences
import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.core.isChatAgent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONException
import org.json.JSONArray
import org.json.JSONObject

/** Exactly one destination: a pane of one Herdr session on one saved node. */
data class DraftKey(val nodeId: String, val session: String, val pane: String) {
    /** Unambiguous: node IDs, session names and pane IDs never hold a NUL. */
    fun encode(): String = "$nodeId\u0000$session\u0000$pane"
}

/**
 * What became of the last text handed to the pane. [Unlocked] is an
 * unconfirmed delivery the user released: it may have landed, the pane is
 * free again, and the record stays until the next delivery replaces it.
 * [InPane] (P1): Chat typed it into an agent's pane and the pane's read
 * receipt came, which proves only that the text reached the input box; it
 * holds the pane like [Uncertain] until the session's history shows the
 * turn ([Confirmed]) or the user unlocks it. [Handed] (TC-RCPT): a
 * delivery nothing watches (Terminal Send and Insert, Chat Insert) got its
 * receipt, which proves only that Herdr processed the input: Herdr 0.9.5
 * answers success even when it dropped the write. It holds nothing, like
 * [Confirmed], and differs only in what the composer says.
 */
enum class SentState { Queued, InPane, Confirmed, Uncertain, Unlocked, Handed }

/**
 * [acknowledged]: the user took in that an [SentState.Unlocked] attempt may
 * have landed, by editing or dismissing, so the composer stops saying so.
 * The record and its state stay as they were. [historyFrom]: for an
 * [SentState.InPane] record, where the bound session's history ended
 * before the text went; null when that could not be read, so the turn can
 * never be proven. [steer]: an OMP steer typed into the pane and entered
 * while the agent worked, not a typed send; [submit] says only that Enter went.
 * [to]: the destination's name as the composer showed it at the tap, so a
 * notice about this delivery still names it once the pane is gone; null for
 * records that never captured it (steers, ingress, older drafts).
 */
data class SentRecord(
    val text: String,
    val receipt: String,
    val submit: Boolean,
    val state: SentState,
    val at: Long,
    val acknowledged: Boolean = false,
    val historyFrom: Long? = null,
    val steer: Boolean = false,
    val to: String? = null,
    /** PTY body after file mentions, and image markers OMP inserts on submission. */
    val submittedText: String? = null,
    val submittedImages: Int? = null,
    /** Each sent image's SHA-256 in order, null for one OMP may re-encode: its record then names other bytes. */
    val submittedHashes: List<String?> = emptyList(),
)

/**
 * The composer text for one [DraftKey]. [boot] is the daemon run, [agent]
 * the program and [instance] the agent process and session the draft was
 * bound to: pane IDs are unique only within one run, and the program in a
 * pane, or its process and session, can change, so any of them changing
 * needs the user to confirm the pane again before anything is delivered.
 * [instance] is null for a plain terminal, for a draft just moved onto
 * another pane, and for one written before the instance could be read;
 * such a draft, once written, stays held for a chat agent until the user
 * rebinds it; an empty one follows the pane.
 */
data class Draft(
    val text: String = "",
    val selectionStart: Int = 0,
    val selectionEnd: Int = 0,
    val boot: String? = null,
    val agent: String? = null,
    val updatedAt: Long = 0,
    val sent: SentRecord? = null,
    val instance: TranscriptIdentity? = null,
    /** Files picked for this draft (UR3), kept with it across navigation and restarts. */
    val attachments: List<DraftAttachment> = emptyList(),
    /**
     * Each send the agent's endpoint holds in its queue, by request id,
     * newest last: a withdrawal puts its text and files back into the draft
     * (PHOTO-STEER-W). The files stay staged on the host, since only
     * removing them from the draft discards them. Bounded to
     * [QUEUED_FILES_KEPT]. An entry the agent already took can no longer be
     * withdrawn, so an older record is simply never used.
     */
    val queued: Map<String, QueuedSend> = emptyMap(),
    /**
     * Chat's sends not yet confirmed delivered, as their bubbles show them: kept with the draft
     * across reconnects, tab switches, restarts and process death, and gone only once the history
     * shows the message or the user takes it back or discards it.
     */
    val pending: List<PendingSend> = emptyList(),
    /**
     * Written from empty while the pane, read at that moment, named no agent session yet (Herdr
     * had not learned it): the first session the pane then names is the one the user typed to,
     * so [followed] binds this draft to it. Never set for a draft whose read failed.
     */
    val awaitsSession: Boolean = false,
) {
    /** This draft with [send] among its sends not yet confirmed delivered, replacing one with its id. */
    fun withPending(send: PendingSend): Draft = copy(pending = pending.filterNot { it.id == send.id } + send)

    /** This draft with pending send [id] now standing at [state]; unchanged when it holds no such send. */
    fun pendingAt(id: String, state: PendingState): Draft =
        copy(pending = pending.map { if (it.id == id) it.copy(state = state) else it })

    /** This draft without the pending sends [ids]: delivered as the history shows, or taken back. */
    fun withoutPending(ids: Collection<String>): Draft = copy(pending = pending.filterNot { it.id in ids })

    /** Nothing written and nothing attached: the draft follows the pane as it is. */
    val blank: Boolean get() = text.isBlank() && attachments.isEmpty()

    /**
     * Whether a delivery may use this draft against daemon run [current]
     * running [currentAgent], whose agent instance reads as [now].
     */
    fun binding(current: String?, currentAgent: String?, now: InstanceRead): Binding = when {
        current == null -> Binding.Offline
        // Nothing written yet: follow the pane as it is.
        blank -> Binding.Bound
        boot != null && boot != current -> when {
            !canCheckReconnect(current) -> Binding.BootChanged
            !agent.equals(currentAgent, ignoreCase = true) -> Binding.AgentChanged
            // A host stand-in proves no start; another host in the pane is a real change.
            instance?.hostStandIn == true && now is InstanceRead.Read && now.identity != null &&
                (now.identity.terminalId != instance.terminalId || now.identity.paneId != instance.paneId) -> Binding.AgentRestarted
            // The same host, or the session its OMP wrote since: followed() rebinds it.
            instance?.hostStandIn == true -> Binding.InstanceUnknown
            now !is InstanceRead.Read || now.identity?.start == null -> Binding.InstanceUnknown
            now.identity != instance -> Binding.AgentRestarted
            // The old link cannot be used even after the identity matches. Wait for followed().
            else -> Binding.InstanceUnknown
        }
        !agent.equals(currentAgent, ignoreCase = true) -> Binding.AgentChanged
        // Written for a chat agent before its session could be read, so
        // no session vouches for it; held until the user rebinds it. A plain
        // terminal or a program without a session reader has no instance.
        instance == null -> if (isChatAgent(agent)) Binding.InstanceUnknown else Binding.Bound
        // Fail closed: the draft names an instance nobody can vouch for now.
        now !is InstanceRead.Read || now.identity == null -> Binding.InstanceUnknown
        now.identity != instance -> Binding.AgentRestarted
        else -> Binding.Bound
    }

    /**
     * Bound to the agent a restart the user asked for brought back, or null when this draft is
     * not to move: it names another instance, has a delivery in flight, or the pane came back
     * on another session than [old]'s, unless that one was never written ([fresh]: nothing was said in it).
     */
    fun afterRestart(current: String?, currentAgent: String?, old: TranscriptIdentity, now: TranscriptIdentity?, fresh: Boolean = false): Draft? =
        if (instance == old && !unsettled && now != null && now != old && (fresh || now.path == old.path)) rebound(current, currentAgent, now) else null

    /** Bound to what the pane is now. */
    fun rebound(current: String?, currentAgent: String?, currentInstance: TranscriptIdentity?) =
        copy(boot = current, agent = currentAgent, instance = currentInstance, awaitsSession = false)

    /**
     * This draft brought up to date with the pane as read now, or null when
     * nothing changes. An empty draft follows the pane, so the text written
     * next is bound to the agent the user saw. A written one can renew its
     * link only for the same proved instance; it never gains one it lacked,
     * except one written while the pane named no session ([awaitsSession]),
     * which takes the first session the same run and program name, and one
     * written to an omp-native host standing in for its OMP before that OMP
     * wrote a session ([TranscriptIdentity.hostStandIn]), which takes the first
     * session that very host terminal names.
     */
    fun followed(current: String?, currentAgent: String?, now: InstanceRead): Draft? {
        if (current == null) return null
        if (!blank) {
            if (awaitsSession) {
                if (instance != null || unsettled || boot != current || !agent.equals(currentAgent, ignoreCase = true)) return copy(awaitsSession = false)
                val first = (now as? InstanceRead.Read)?.identity ?: return null
                return copy(instance = first, awaitsSession = false)
            }
            val standIn = instance
            if (standIn != null && standIn.hostStandIn) {
                // A reconnect (an app restart) to the same core run: the core vouches for the stand-in only
                // over a live link to that very host, so the same stand-in read again is that host.
                val sameRun = boot == current || canCheckReconnect(current)
                if (unsettled || !sameRun || !agent.equals(currentAgent, ignoreCase = true)) return null
                val read = (now as? InstanceRead.Read)?.identity ?: return null
                if (read == standIn) return copy(boot = current).takeIf { it != this }
                val first = read.takeIf { !it.hostStandIn && it.terminalId == standIn.terminalId && it.paneId == standIn.paneId }
                    ?: return null
                return copy(boot = current, instance = first)
            }
            return if (canCheckReconnect(current) && agent.equals(currentAgent, ignoreCase = true) &&
                now is InstanceRead.Read && now.identity == instance
            ) copy(boot = current) else null
        }
        if (unsettled) return null
        val sameProgram = boot == current && agent.equals(currentAgent, ignoreCase = true)
        val known = when (now) {
            is InstanceRead.Read -> now.identity
            // Not read yet: what this draft knew holds only for the same program.
            InstanceRead.Unread -> instance.takeIf { sameProgram }
        }
        return rebound(current, currentAgent, known).takeIf { it != this }
    }

    /**
     * This draft, just written from empty, bound to the instance [now] read in the pane at that
     * moment: the read the first keystroke triggered, not a later one, so it vouches for the agent
     * the user typed to. A pane that read as naming no session yet marks it [awaitsSession]: the
     * first session it names later is that agent's. Null when it is not such a draft (older text,
     * a delivery on record, another run or program) or the read failed. A draft written earlier
     * never gains an instance.
     */
    fun boundAtFirstWrite(current: String?, currentAgent: String?, now: InstanceRead): Draft? {
        if (current == null || blank || instance != null || sent != null || unsettled) return null
        if (boot != current || !agent.equals(currentAgent, ignoreCase = true)) return null
        val read = now as? InstanceRead.Read ?: return null
        return read.identity?.let { copy(instance = it) } ?: copy(awaitsSession = true)
    }

    /** Never mask the link on a delivery. Renew it only after matching the host-proved run and instance. */
    private fun canCheckReconnect(current: String): Boolean {
        val saved = boot ?: return false
        val identity = instance ?: return false
        // A host stand-in has no OMP pid or start: its host terminal, unique in the core run checked
        // below, is what the core vouches for again over its link to that host.
        val proved = identity.hostStandIn || identity.pid != null && identity.start != null && identity.start > 0
        if (unsettled || saved == current || !proved || identity.source != "herdline-core:$agent") return false
        val run = modeRun(saved) ?: return false
        if (run == saved || run == current || run != modeRun(current) || !run.startsWith("core-")) return false
        val proof = run.substringAfterLast('+', "").split(':')
        return proof.size == 3 && proof[0].length == 32 && proof[0].all { it in '0'..'9' || it in 'a'..'f' } &&
            proof[1].toULongOrNull()?.let { it > 0u } == true && proof[2].toULongOrNull()?.let { it > 0u } == true
    }

    /** The last delivery's outcome is unknown: nothing may go to the pane until the user unlocks it. */
    val unsettled: Boolean get() = sent?.state == SentState.Queued || sent?.state == SentState.InPane || sent?.state == SentState.Uncertain

    /** Whether this draft may be delivered under [binding], before the native checks. */
    fun mayDeliver(binding: Binding): Boolean = binding == Binding.Bound && !blank && !unsettled

    /**
     * This draft remembering what send [requestId] carried into the agent's queue: its [text] and
     * [files], and [after], where the session's history ended as it left (null when unread).
     */
    fun queuedWith(requestId: String, text: String, files: List<DraftAttachment>, after: Long? = null): Draft =
        copy(queued = (queued - requestId + (requestId to QueuedSend(text, files, after = after))).entries.toList().takeLast(QUEUED_FILES_KEPT).associate { it.toPair() })

    /** This draft with send [requestId] waiting in session [session], as a steer its server lists nowhere (Kilo) took it. */
    fun waitingSteer(requestId: String, session: String): Draft =
        queued[requestId]?.let { copy(queued = queued + (requestId to it.copy(waitingIn = session))) } ?: this

    /** This draft's steers waiting in session [session], oldest first: what Chat's queue shows for it. */
    fun waitingSteers(session: String): List<Pair<String, QueuedSend>> =
        queued.filter { it.value.waitingIn == session }.toList()

    /** This draft once the server said the steers [left] wait no more; their records stay, for a withdrawal's text. */
    fun steersLeft(left: Collection<String>): Draft {
        val ended = queued.filter { (id, send) -> send.waitingIn != null && id in left }
        return if (ended.isEmpty()) this else copy(queued = queued + ended.mapValues { it.value.copy(waitingIn = null) })
    }

    /**
     * The draft after the agent withdrew send [requestId]: the text that
     * send really carried after [editor] (typed meanwhile, kept first) and
     * its files back in the editor. Never the queue's display text, which
     * reads "[Image]" for a photo alone. Without a record of the send its
     * text is unknown and nothing is guessed: the editor keeps [editor].
     * The same staged files, so nothing is uploaded again; a file still in
     * the draft is not doubled.
     */
    fun withdrawn(requestId: String, editor: String): Draft {
        val send = queued[requestId]
        val text = withdrawnText(editor, send?.text ?: "")
        val files = send?.files.orEmpty().filter { file -> attachments.none { it.id == file.id } }
            .shifted(withdrawnOffset(editor, send?.text ?: ""))
        return copy(
            text = text,
            selectionStart = text.length,
            selectionEnd = text.length,
            attachments = attachments + files,
            queued = queued - requestId,
        )
    }

    /**
     * The draft after a withdraw of send [requestId] answered [answer]; null is no
     * answer, so that withdraw may have taken it. Taken: [withdrawn]'s text and files.
     * Not waiting, after an earlier withdraw without an answer: that one may be what took
     * it, so its text and files come back too, never lost and never sent. Not waiting
     * otherwise: it left the queue as sent and the editor keeps [editor].
     */
    fun afterWithdraw(requestId: String, answer: Boolean?, editor: String): Draft = when {
        answer == null -> queued[requestId]?.let { copy(queued = queued + (requestId to it.copy(withdrawDoubt = true))) } ?: this
        answer || queued[requestId]?.withdrawDoubt == true -> withdrawn(requestId, editor)
        else -> steersLeft(listOf(requestId))
    }

    /**
     * The draft once the agent's own editor took its waiting sends back, as omp does with
     * its queued steers on Stop. [returned] are the queue entries that left with their text
     * landing in the agent's editor, which now reads [agentEditor]. Each send of this draft
     * shown as one of them leaves the queue as never delivered and its files come back; the
     * field reads [agentEditor], which holds what [field] had mirrored into it, or, where it
     * lacks [field], [field] first and then it. Also the texts of those sends, for their
     * bubbles. Null when none of [returned] is a send of this draft.
     */
    fun returnedToEditor(returned: List<String>, agentEditor: String, field: String): Pair<Draft, List<String>>? {
        val ids = returned.mapNotNull { shown ->
            queued.entries.lastOrNull { (_, send) -> send.text?.let { shownAs(it, shown) } == true }?.key
        }.distinct()
        if (ids.isEmpty()) return null
        val back = ids.mapNotNull { queued[it] }
        // Where those files sat in the agent's editor is not known: they come back before the text.
        val files = back.flatMap { it.files }.filter { file -> attachments.none { it.id == file.id } }.distinctBy { it.id }.unplaced()
        val text = if (agentEditor.contains(field)) agentEditor else withdrawnText(field, agentEditor)
        return copy(
            text = text,
            selectionStart = text.length,
            selectionEnd = text.length,
            attachments = attachments + files,
            queued = queued - ids.toSet(),
        ) to back.mapNotNull { it.text }
    }

    /**
     * This draft's text written onto another pane, bound to that pane as it
     * is now ([current], [currentAgent]): moving is the user confirming the
     * new destination. Null when [target] already holds text or files,
     * which a move never overwrites. Attachments go along, to be uploaded
     * again: each staged copy is bound to the pane it was staged for.
     */
    fun movedOnto(target: Draft?, current: String?, currentAgent: String?, now: Long): Draft? =
        if (target?.blank == false) {
            null
        } else {
            Draft(text, selectionStart, selectionEnd, current, currentAgent, now, sent = target?.sent, attachments = attachments.unstaged())
        }

    /**
     * This draft's text written onto [target] which already holds text,
     * replacing it: [Replace][MoveKind] keeps only this draft, bound to the
     * pane as it is now ([current], [currentAgent]).
     */
    fun replacedOnto(target: Draft?, current: String?, currentAgent: String?, now: Long): Draft =
        Draft(text, selectionStart, selectionEnd, current, currentAgent, now, sent = target?.sent, attachments = attachments.unstaged())

    /**
     * This draft's text written after [target]'s own on that pane: the
     * target's text, then a newline, then this draft's, and the target's
     * files, then this draft's. Nothing is lost.
     */
    fun appendedOnto(target: Draft?, current: String?, currentAgent: String?, now: Long): Draft =
        Draft(
            appendText(target?.text ?: "", text), 0, 0, current, currentAgent, now, sent = target?.sent,
            attachments = (target?.attachments.orEmpty() + attachments.shifted(appendedOffset(target?.text ?: "", text))).unstaged(),
        )

    fun toJson(): JSONObject = JSONObject()
        .put("text", text)
        .put("start", selectionStart)
        .put("end", selectionEnd)
        .put("boot", boot ?: JSONObject.NULL)
        .put("agent", agent ?: JSONObject.NULL)
        .put("at", updatedAt)
        .put(
            "sent",
            sent?.let {
                JSONObject().put("text", it.text).put("receipt", it.receipt).put("submit", it.submit)
                    .put("state", it.state.name).put("at", it.at).put("acknowledged", it.acknowledged)
                    .put("historyFrom", it.historyFrom ?: JSONObject.NULL).put("steer", it.steer)
                    .put("to", it.to ?: JSONObject.NULL)
                    .put("submittedText", it.submittedText ?: JSONObject.NULL)
                    .put("submittedImages", it.submittedImages ?: JSONObject.NULL)
                    .put("submittedHashes", JSONArray(it.submittedHashes.map { hash -> hash ?: JSONObject.NULL }))
            } ?: JSONObject.NULL,
        )
        .put("instance", instance?.toJson() ?: JSONObject.NULL)
        .put("attachments", JSONArray(attachments.map { it.toJson() }))
        .put(
            "queuedFiles",
            JSONArray(
                queued.map { (id, send) ->
                    JSONObject().put("id", id).put("text", send.text ?: JSONObject.NULL).put("files", JSONArray(send.files.map { it.toJson() }))
                        .put("waitingIn", send.waitingIn ?: JSONObject.NULL).put("withdrawDoubt", send.withdrawDoubt)
                        .put("after", send.after ?: JSONObject.NULL)
                },
            ),
        )
        .put(
            "pending",
            JSONArray(
                pending.map { p ->
                    JSONObject().put("id", p.id).put("text", p.text).put("files", JSONArray(p.files.map { it.toJson() }))
                        .put("at", p.at).put("state", p.state.name).put("session", p.session ?: JSONObject.NULL)
                },
            ),
        )
        .put("awaitsSession", awaitsSession)

    companion object {
        fun fromJson(o: JSONObject): Draft {
            val text = o.optString("text")
            val sent = o.optJSONObject("sent")?.let {
                SentRecord(
                    text = it.optString("text"),
                    receipt = it.optString("receipt"),
                    submit = it.optBoolean("submit"),
                    // A queued delivery read back after the app restarted never got its answer here.
                    state = runCatching { SentState.valueOf(it.optString("state")) }.getOrDefault(SentState.Uncertain)
                        .let { s -> if (s == SentState.Queued) SentState.Uncertain else s },
                    at = it.optLong("at"),
                    acknowledged = it.optBoolean("acknowledged"),
                    historyFrom = if (it.has("historyFrom") && !it.isNull("historyFrom")) it.getLong("historyFrom") else null,
                    to = if (it.has("to") && !it.isNull("to")) it.getString("to") else null,
                    steer = it.optBoolean("steer"),
                    submittedText = if (it.isNull("submittedText")) null else it.optString("submittedText"),
                    submittedImages = if (it.isNull("submittedImages")) null else it.getInt("submittedImages").takeIf { count -> count >= 0 && count <= MAX_ATTACHMENTS },
                    submittedHashes = it.optJSONArray("submittedHashes")?.let { array ->
                        (0 until array.length()).map { i -> if (array.isNull(i)) null else array.getString(i) }
                    }.orEmpty(),
                )
            }
            return Draft(
                text = text,
                selectionStart = o.optInt("start").coerceIn(0, text.length),
                selectionEnd = o.optInt("end").coerceIn(0, text.length),
                boot = if (o.isNull("boot")) null else o.optString("boot"),
                agent = if (o.isNull("agent")) null else o.optString("agent"),
                updatedAt = o.optLong("at"),
                sent = sent,
                instance = o.optJSONObject("instance")?.let { runCatching { TranscriptIdentity.parse(it) }.getOrNull() },
                attachments = o.optJSONArray("attachments")?.let { array ->
                    (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let(DraftAttachment::fromJson) }
                }.orEmpty(),
                queued = o.optJSONArray("queuedFiles")?.let { array ->
                    (0 until array.length()).mapNotNull { i ->
                        val entry = array.optJSONObject(i) ?: return@mapNotNull null
                        val files = entry.optJSONArray("files") ?: return@mapNotNull null
                        // A record from before 10064 holds no text: unknown, not empty.
                        val text = if (entry.has("text") && !entry.isNull("text")) entry.getString("text") else null
                        entry.optString("id").takeIf { it.isNotEmpty() }?.let { id ->
                            id to QueuedSend(
                                text,
                                (0 until files.length()).mapNotNull { j -> files.optJSONObject(j)?.let(DraftAttachment::fromJson) },
                                waitingIn = if (entry.has("waitingIn") && !entry.isNull("waitingIn")) entry.getString("waitingIn") else null,
                                withdrawDoubt = entry.optBoolean("withdrawDoubt"),
                                after = if (entry.has("after") && !entry.isNull("after")) entry.getLong("after") else null,
                            )
                        }
                    }.toMap()
                }.orEmpty(),
                pending = o.optJSONArray("pending")?.let { array ->
                    (0 until array.length()).mapNotNull { i ->
                        val entry = array.optJSONObject(i) ?: return@mapNotNull null
                        val id = entry.optString("id").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                        val files = entry.optJSONArray("files")
                        PendingSend(
                            id,
                            entry.optString("text"),
                            (0 until (files?.length() ?: 0)).mapNotNull { j -> files?.optJSONObject(j)?.let(DraftAttachment::fromJson) },
                            entry.optLong("at"),
                            session = if (entry.has("session") && !entry.isNull("session")) entry.getString("session") else null,
                            // One still on its way when the app went never got its answer here.
                            state = runCatching { PendingState.valueOf(entry.optString("state")) }.getOrDefault(PendingState.Unconfirmed)
                                .let { s -> if (s == PendingState.Sending) PendingState.Unconfirmed else s },
                        )
                    }
                }.orEmpty(),
                awaitsSession = o.optBoolean("awaitsSession"),
            )
        }
    }
}

/** How many queued sends a draft remembers for a withdrawal. */
const val QUEUED_FILES_KEPT = 16

/** Where a Chat send not yet confirmed delivered stands, as its bubble says it. */
enum class PendingState { Sending, Unconfirmed, Failed }

/**
 * A Chat send not yet confirmed delivered ([Draft.pending]): its own [id], its text and files, when it left,
 * and the agent [session] (its session file) it was written for.
 */
data class PendingSend(
    val id: String,
    val text: String,
    val files: List<DraftAttachment>,
    val at: Long,
    val state: PendingState,
    val session: String? = null,
)

/**
 * What one queued send carried: its [text] as sent (null when not recorded) and its [files].
 * [waitingIn]: the session whose server took it as a steer and lists it nowhere (Kilo), until
 * that server says it waits no more; null for every other send.
 * [withdrawDoubt]: a withdraw of it got no answer, so it may already have been taken back.
 * [after]: where the session's history ended when it left; only a user message past it can be
 * this send arriving in the history.
 */
data class QueuedSend(
    val text: String?,
    val files: List<DraftAttachment>,
    val waitingIn: String? = null,
    val withdrawDoubt: Boolean = false,
    val after: Long? = null,
)

/**
 * The editor's text once a withdrawn request's [withdrawn] text comes back.
 * Text typed while the withdraw was on its way stays first; nothing is lost.
 */
fun withdrawnText(editor: String, withdrawn: String): String = when {
    editor.isEmpty() -> withdrawn
    withdrawn.isEmpty() -> editor
    else -> editor + "\n\n" + withdrawn
}

/** Where [withdrawn] starts in [withdrawnText]`(editor, withdrawn)`, in units. */
fun withdrawnOffset(editor: String, withdrawn: String): Int = if (editor.isEmpty() || withdrawn.isEmpty()) 0 else editor.length + 2

/** Where [ours] starts in [appendText]`(theirs, ours)`, in units. */
fun appendedOffset(theirs: String, ours: String): Int = if (theirs.isEmpty() || ours.isEmpty()) 0 else theirs.length + 1

/** Whether a queue entry [shown] is the send of [text]: the same text, or its first line where the queue shows one. */
private fun shownAs(text: String, shown: String): Boolean {
    val entry = shown.trim()
    return entry.isNotEmpty() && (text.trim() == entry || text.trim().lineSequence().first().trim() == entry)
}

/** [ours] added after [theirs] on one pane: theirs, a newline, then ours. */
fun appendText(theirs: String, ours: String): String = when {
    theirs.isEmpty() -> ours
    ours.isEmpty() -> theirs
    else -> "$theirs\n$ours"
}

enum class Binding {
    /** The draft belongs to the daemon run attached now. */
    Bound,

    /** Not attached: nothing can be delivered, the draft waits. */
    Offline,

    /** The daemon restarted since: the user must confirm the pane again. */
    BootChanged,

    /** Another program runs in the pane now: the user must confirm the pane again. */
    AgentChanged,

    /** The same program runs as a new process or session: the user must confirm the pane again. */
    AgentRestarted,

    /** The draft names an agent instance and the one in the pane could not be read: nothing goes. */
    InstanceUnknown,
}

/** What the host said of the agent instance in a pane. */
sealed interface InstanceRead {
    /** Not read yet, or the last read failed. */
    data object Unread : InstanceRead

    /** Read; [identity] is null when the pane names no OMP session. */
    data class Read(val identity: TranscriptIdentity?) : InstanceRead
}

/**
 * The pane the composer writes to once the user views [viewed]: the viewed
 * one, each pane with its own draft, so a draft written for one session is
 * never offered on another and comes back when its pane is viewed again.
 * Only a delivery still in flight ([boundFlying]) keeps the composer on
 * [bound]: its receipt and steer steps live in that pane's editor until
 * they settle ([DraftStore.inFlight]). Nothing viewed, as while
 * reconnecting, keeps [bound].
 */
fun composerDestination(bound: String?, viewed: String?, boundFlying: Boolean): String? = when {
    bound == null -> viewed
    boundFlying -> bound
    else -> viewed ?: bound
}

/**
 * Composer drafts, one per destination, kept across navigation, reconnects
 * and restarts. Writes go through [SharedPreferences.Editor.apply], so the
 * UI thread never waits on disk; only [writeAhead] waits for it.
 *
 * Each destination has a generation that [writeAhead] advances. A [put]
 * carrying an earlier generation, such as a debounced save scheduled before
 * the tap, is dropped, so it can never land over the write-ahead record.
 */
class DraftStore internal constructor(private val prefs: SharedPreferences) {
    private val generations = HashMap<DraftKey, Long>()

    /** Hosts deleted in this process: a controller still holding one's draft must not write it back. Node IDs are never reused. */
    private val forgotten = HashSet<String>()
    private val flying = MutableStateFlow<Set<DraftKey>>(emptySet())
    private val heldKeys = MutableStateFlow(prefs.all.keys.mapNotNull { encoded ->
        val parts = encoded.split('\u0000')
        if (parts.size != 3) null else DraftKey(parts[0], parts[1], parts[2]).takeIf { get(it)?.unsettled == true }
    }.toSet())

    /** Stored unconfirmed drafts; Unlock and confirmation update their badges without a host event. */
    val unconfirmed: StateFlow<Set<DraftKey>> = heldKeys.asStateFlow()

    private fun recordHeld(key: DraftKey, draft: Draft) = heldKeys.update { keys ->
        when {
            draft.unsettled && key !in keys -> keys + key
            !draft.unsettled && key in keys -> keys - key
            else -> keys
        }
    }

    /**
     * Destinations whose delivery or steer a live editor is still waiting on,
     * in this process only: a stored Queued record reads back as Uncertain,
     * so the disk cannot tell a delivery in flight from one never answered.
     */
    val inFlight: StateFlow<Set<DraftKey>> = flying.asStateFlow()

    /** Set by [key]'s editor while it waits on a receipt or a steer step, cleared when it settles or goes. */
    fun markInFlight(key: DraftKey, waiting: Boolean) = flying.update { if (waiting) it + key else it - key }

    /** The current generation of [key]; a deferred [put] takes it when it is scheduled. */
    fun generation(key: DraftKey): Long = synchronized(generations) { generations[key] ?: 0L }

    fun get(key: DraftKey): Draft? = prefs.getString(key.encode(), null)?.let {
        try {
            Draft.fromJson(JSONObject(it))
        } catch (e: JSONException) {
            null
        }
    }

    /**
     * Stores [draft] unless a [writeAhead] for [key] came after [generation]
     * was read; then it is dropped and the stored draft stays as it was.
     */
    fun put(key: DraftKey, draft: Draft, generation: Long = generation(key)) = synchronized(generations) {
        if ((generations[key] ?: 0L) != generation || key.nodeId in forgotten) return@synchronized
        if (draft.text.isEmpty() && draft.attachments.isEmpty() && draft.sent == null && draft.queued.isEmpty() && draft.pending.isEmpty()) {
            prefs.edit().remove(key.encode()).apply()
        } else {
            prefs.edit().putString(key.encode(), draft.toJson().toString()).apply()
        }
        recordHeld(key, draft)
    }

    /**
     * Stores [draft], whose sent record is about to leave, on disk before
     * returning, so a force-stop or crash during the delivery still reads it
     * back. Every [put] scheduled before this call is dropped from now on;
     * one that ran before it is overwritten by it. False when the write
     * failed. Blocks on disk: never call it on the main thread.
     */
    fun writeAhead(key: DraftKey, draft: Draft): Boolean {
        synchronized(generations) {
            if (key.nodeId in forgotten) return false
            generations[key] = (generations[key] ?: 0L) + 1
        }
        val stored = prefs.edit().putString(key.encode(), draft.toJson().toString()).commit()
        return synchronized(generations) {
            // Deletion can race the blocking commit. Don't hold up the UI on disk I/O.
            if (key.nodeId in forgotten) {
                prefs.edit().remove(key.encode()).apply()
                false
            } else {
                if (stored) recordHeld(key, draft)
                stored
            }
        }
    }

    /** Whether any stored draft, or a send it still keeps, names one of [ids], each a kept file's own directory. */
    fun mentions(vararg ids: String): Boolean = prefs.all.values.any { stored -> stored is String && ids.any { it in stored } }

    /** Destinations on [nodeId] holding unsent text or files, for showing where drafts wait. */
    fun withText(nodeId: String): List<DraftKey> = keysOn(nodeId).filter { get(it)?.blank == false }

    /**
     * Panes of [session] on [nodeId] whose last delivery is unconfirmed
     * ([Draft.unsettled]: Queued or Uncertain, never Unlocked), for the held
     * badge (AUDIT R7). Read only.
     */
    fun held(nodeId: String, session: String): Set<String> =
        heldKeys.value.filter { it.nodeId == nodeId && it.session == session }.mapTo(HashSet()) { it.pane }

    /** Drops every draft of a deleted host. */
    fun forgetNode(nodeId: String) = synchronized(generations) {
        forgotten += nodeId
        keysOn(nodeId).forEach { key ->
            generations[key] = (generations[key] ?: 0L) + 1
            prefs.edit().remove(key.encode()).apply()
            heldKeys.update { it - key }
        }
    }

    private fun keysOn(nodeId: String): List<DraftKey> = prefs.all.keys.mapNotNull { encoded ->
        val parts = encoded.split('\u0000')
        if (parts.size != 3 || parts[0] != nodeId) null else DraftKey(parts[0], parts[1], parts[2])
    }

    companion object {
        @Volatile
        private var instance: DraftStore? = null

        fun get(context: Context): DraftStore = instance ?: synchronized(this) {
            instance ?: DraftStore(context.applicationContext.getSharedPreferences("drafts", Context.MODE_PRIVATE))
                .also { instance = it }
        }
    }
}
