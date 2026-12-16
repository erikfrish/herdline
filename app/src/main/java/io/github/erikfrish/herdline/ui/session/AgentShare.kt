package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.core.isChatAgent
import io.github.erikfrish.herdline.data.Draft
import io.github.erikfrish.herdline.data.DraftKey
import io.github.erikfrish.herdline.data.DraftStore
import io.github.erikfrish.herdline.data.appendText
import io.github.erikfrish.herdline.ui.places.PlaceLeaf

/** What adding shared text to an agent's draft did. */
internal enum class ShareOutcome {
    /** The text is in that agent's draft, after what was there. */
    Added,

    /** Refused: that agent's last delivery is unconfirmed, so its draft is held. */
    Held,

    /** The agent could not be reached or read; nothing was written. */
    Unavailable,
}

/**
 * [draft] with [text] added after its own, or null when it is held by an unconfirmed delivery. Text already
 * there, files and the draft's binding stay as they are; an empty draft follows the pane as [boot], [agent]
 * and [instance] read it, as the first typed word would bind it.
 */
internal fun sharedOnto(draft: Draft?, text: String, boot: String?, agent: String?, instance: TranscriptIdentity?, now: Long): Draft? {
    val base = draft ?: Draft()
    if (base.unsettled) return null
    val joined = appendText(base.text, text)
    val atEnd = base.selectionStart == base.text.length && base.selectionEnd == base.text.length
    val start = if (atEnd) joined.length else base.selectionStart
    val end = if (atEnd) joined.length else base.selectionEnd
    val written = base.copy(text = joined, selectionStart = start, selectionEnd = end, updatedAt = now)
    if (!base.blank) return written
    return written.copy(boot = boot, agent = agent, instance = instance, awaitsSession = instance == null && isChatAgent(agent))
}

/**
 * Appends [text] to the draft of [leaf], on the main thread. A composer showing that pane takes it as typed text, so
 * its in-memory draft is never overwritten; otherwise the stored draft is written. Nothing is sent or connected.
 */
internal suspend fun shareToDraft(store: DraftStore, connection: Connection, leaf: PlaceLeaf, text: String): ShareOutcome {
    val pane = leaf.pane.id
    val key = DraftKey(connection.node.id, connection.node.session, pane)
    val check = connection.composerCheck(pane, null)
    if (check == null || !check.paneExists || check.boot != leaf.boot) return ShareOutcome.Unavailable
    // An empty draft binds to the agent instance now in the pane, read before anything is written.
    var instance: TranscriptIdentity? = null
    if (ComposerControllers.of(key) == null && store.get(key)?.blank != false && isChatAgent(check.agent)) {
        instance = connection.composerInstance(pane).getOrElse { return ShareOutcome.Unavailable }
    }
    // The pane may have got a composer meanwhile: it owns the draft then.
    val current = connection.view.value ?: return ShareOutcome.Unavailable
    if (!connection.isOpen || current.boot != leaf.boot || current.agentIn(pane)?.displayName != leaf.pane.program) return ShareOutcome.Unavailable
    ComposerControllers.of(key)?.let {
        if (it.connection !== connection) return ShareOutcome.Unavailable
        return if (it.receive(text)) ShareOutcome.Added else if (it.draftBusy) ShareOutcome.Held else ShareOutcome.Unavailable
    }
    val next = sharedOnto(store.get(key), text, check.boot, check.agent, instance, System.currentTimeMillis()) ?: return ShareOutcome.Held
    store.put(key, next)
    return ShareOutcome.Added
}
