package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.core.isChatAgent
import io.github.erikfrish.herdline.data.Draft
import io.github.erikfrish.herdline.data.DraftKey
import io.github.erikfrish.herdline.data.DraftStore
import android.content.Context
import android.net.Uri
import io.github.erikfrish.herdline.core.AttachmentKind
import io.github.erikfrish.herdline.core.StartRefused
import io.github.erikfrish.herdline.core.agentLaunchers
import io.github.erikfrish.herdline.core.createTab
import io.github.erikfrish.herdline.core.startAgent
import io.github.erikfrish.herdline.data.DraftAttachment
import io.github.erikfrish.herdline.data.MAX_ATTACHMENTS
import io.github.erikfrish.herdline.data.NewTabMemory
import io.github.erikfrish.herdline.data.appendText
import io.github.erikfrish.herdline.ui.places.PlaceLeaf
import io.github.erikfrish.herdline.ui.shareProgram
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Shared files placed after a draft's text of [end] units where its route pastes images in place ([inline]). */
internal fun List<DraftAttachment>.sharedAt(end: Int, inline: Boolean): List<DraftAttachment> =
    if (!inline) this else map { if (it.kind == AttachmentKind.IMAGE) it.copy(at = end) else it }

/** Whether images picked for [instance] may join this draft: an empty one binds to it, a written one must be its own already. */
internal fun Draft?.takesImagesFor(instance: TranscriptIdentity?): Boolean = this == null || blank || this.instance == instance

/** What adding a share to an agent's draft did. */
internal enum class ShareOutcome {
    /** The share is in that agent's draft, after what was there. */
    Added,

    /** Refused: that agent's last delivery is unconfirmed, so its draft is held. */
    Held,

    /** Refused: that draft's files and the shared ones pass [MAX_ATTACHMENTS]. */
    TooMany,

    /** Refused: another agent took the pane since the pick. */
    Changed,

    /** Refused: the draft there was written for another agent, and images must not follow its binding. */
    OtherDraft,

    /** The agent could not be reached or read; nothing was written. */
    Unavailable,
}

/**
 * [draft] with [text] and [files] added after its own, or null when it is held by an unconfirmed delivery. Text already
 * there, files and the draft's binding stay as they are; an empty draft follows the pane as [boot], [agent]
 * and [instance] read it, as the first typed word would bind it.
 */
internal fun sharedOnto(
    draft: Draft?, text: String, boot: String?, agent: String?, instance: TranscriptIdentity?, now: Long,
    files: List<DraftAttachment> = emptyList(), inline: Boolean = false,
): Draft? {
    val base = draft ?: Draft()
    if (base.unsettled) return null
    val joined = if (text.isEmpty()) base.text else appendText(base.text, text)
    val atEnd = base.selectionStart == base.text.length && base.selectionEnd == base.text.length
    val start = if (atEnd) joined.length else base.selectionStart
    val end = if (atEnd) joined.length else base.selectionEnd
    val written = base.copy(
        text = joined, selectionStart = start, selectionEnd = end, updatedAt = now,
        attachments = base.attachments + files.sharedAt(joined.length, inline),
    )
    if (!base.blank) return written
    return written.copy(boot = boot, agent = agent, instance = instance, awaitsSession = instance == null && isChatAgent(agent))
}

/**
 * Makes a tab in [workspace] and starts its agent for a share ([shareProgram]); where the backend starts no
 * [programs], the tab is its own conversation. Nothing is created when no program fits.
 */
internal suspend fun startSharedChat(context: Context, connection: Connection, workspace: String, programs: Boolean, images: Boolean): Result<Connection.CreatedTab> {
    val kind = if (!programs) null else {
        val memory = NewTabMemory.get(context)
        val host = connection.node.id
        val listed = memory.launchers(host).ifEmpty {
            connection.agentLaunchers().getOrElse { return Result.failure(it) }.also { memory.listed(host, it) }
        }
        shareProgram(memory.lastKind(host), listed.map { it.kind }, images) ?: return Result.failure(StartRefused("not_found"))
    }
    val created = connection.createTab(workspace).getOrElse { return Result.failure(it) }
    if (kind != null) connection.startAgent(created, kind).onFailure { return Result.failure(it) }
    return Result.success(created)
}

/**
 * Appends [text] and [images] to the draft of [leaf], on the main thread. A composer showing that pane takes them as
 * typed and picked, so its in-memory draft is never overwritten; otherwise the stored draft is written. Nothing is
 * sent or connected: the images upload from the pane's composer, only to the agent instance the draft is bound to.
 */
internal suspend fun shareToAgent(
    context: Context, store: DraftStore, connection: Connection, leaf: PlaceLeaf, text: String, images: List<String>,
    // For a caller that tries again: the agent an earlier try read, and where to keep the one this try reads.
    expected: TranscriptIdentity? = null, onPicked: (TranscriptIdentity) -> Unit = {},
): ShareOutcome {
    val pane = leaf.pane.id
    val key = DraftKey(connection.node.id, connection.node.session, pane)
    val check = connection.composerCheck(pane, null)
    if (check == null || !check.paneExists || check.boot != leaf.boot) return ShareOutcome.Unavailable
    // The agent the user picked, read before the files are: whoever is in the pane after that must still be it.
    val picked = if (images.isEmpty()) null else connection.composerInstance(pane).getOrNull() ?: return ShareOutcome.Unavailable
    if (picked != null) {
        if (expected != null && picked != expected) return ShareOutcome.Changed
        onPicked(picked)
    }
    val files = if (images.isEmpty()) emptyList() else withContext(Dispatchers.IO) {
        images.map { pickedAttachment(context.contentResolver, Uri.parse(it)).copy(awaitsUpload = true) }
    }
    // An empty draft binds to the agent instance now in the pane, read before anything is written. Images always name
    // theirs, also for a live composer: they upload by themselves, so never to an agent that took the pane meanwhile.
    // Nothing suspends between this read and the write.
    var instance: TranscriptIdentity? = null
    if (images.isNotEmpty() || ComposerControllers.of(key) == null && store.get(key)?.blank != false && isChatAgent(check.agent)) {
        instance = connection.composerInstance(pane).getOrElse { return ShareOutcome.Unavailable }
        if (picked != null && instance != picked) return if (instance == null) ShareOutcome.Unavailable else ShareOutcome.Changed
    }
    // The pane may have got a composer meanwhile: it owns the draft then.
    val current = connection.view.value ?: return ShareOutcome.Unavailable
    if (!connection.isOpen || current.boot != leaf.boot || current.agentIn(pane)?.displayName != leaf.pane.program) return ShareOutcome.Unavailable
    ComposerControllers.of(key)?.let {
        if (it.connection !== connection) return ShareOutcome.Unavailable
        if (files.isNotEmpty() && !it.draft.takesImagesFor(instance)) return ShareOutcome.OtherDraft
        if (files.isNotEmpty() && it.draft.attachments.size + files.size > MAX_ATTACHMENTS) return ShareOutcome.TooMany
        val target = Connection.ComposerTarget(key.nodeId, key.session, leaf.boot, pane, check.agent, instance)
        return if (it.receive(text, files, target)) ShareOutcome.Added else if (it.draftBusy) ShareOutcome.Held else ShareOutcome.Unavailable
    }
    val stored = store.get(key)
    if (files.isNotEmpty() && !stored.takesImagesFor(instance)) return ShareOutcome.OtherDraft
    if (files.isNotEmpty() && stored?.attachments.orEmpty().size + files.size > MAX_ATTACHMENTS) return ShareOutcome.TooMany
    val next = sharedOnto(
        stored, text, check.boot, check.agent, instance, System.currentTimeMillis(),
        files, inlineImages(connection.node.backend, check.agent),
    ) ?: return ShareOutcome.Held
    store.put(key, next)
    return ShareOutcome.Added
}
