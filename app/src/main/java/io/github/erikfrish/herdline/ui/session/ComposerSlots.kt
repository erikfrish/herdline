package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.ui.components.NoticeAction

/**
 * What the composer's one primary action (the right end of its second row) is. Send, Queue and Steer are
 * the slot's [SlotFace]; Stop takes the slot while a turn can be stopped and nothing is typed, so the
 * button never goes away and never changes place.
 */
internal enum class PrimaryAction { Send, Queue, Steer, Stop }

/** The primary action for the slot's [face]: Stop while the turn can be [canStop]ped and the field is empty. */
internal fun primaryAction(face: SlotFace, canStop: Boolean, hasText: Boolean): PrimaryAction = when {
    canStop && !hasText -> PrimaryAction.Stop
    face == SlotFace.Steer -> PrimaryAction.Steer
    face == SlotFace.Queue -> PrimaryAction.Queue
    else -> PrimaryAction.Send
}

/** What the empty field says about the state it is in. */
internal enum class FieldHint { Message, WorkingQueue, Offline }

/**
 * The placeholder's state: offline outranks working, since a draft typed offline is kept, not queued;
 * while the agent [working], typing steers or queues behind it.
 */
internal fun fieldHint(offline: Boolean, working: Boolean): FieldHint = when {
    offline -> FieldHint.Offline
    working -> FieldHint.WorkingQueue
    else -> FieldHint.Message
}

/**
 * The composer's one muted notice line: the sentence, at most one [action] beside it, and the rest of the
 * notice's actions in [overflow], which the + menu offers so none is lost. [warning] only tints the sentence.
 */
internal data class NoticeLine(
    val text: String,
    val action: NoticeAction?,
    val overflow: List<NoticeAction>,
    val warning: Boolean,
)

/** [notice] as the composer's line; null for no notice. The first action stays beside the sentence. */
internal fun noticeLine(notice: Notice?): NoticeLine? {
    notice ?: return null
    val actions = listOfNotNull(notice.first, notice.second)
    return NoticeLine(notice.text, actions.firstOrNull(), actions.drop(1), notice.warning)
}
