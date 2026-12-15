package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.ui.components.NoticeAction

/**
 * What the composer's one primary action (the right end of its second row) is. Send, Queue and Steer are
 * the slot's [SlotFace]; Stop takes the slot while a turn can be stopped and nothing is typed, so the
 * button never goes away and never changes place.
 */
internal enum class PrimaryAction { Send, Queue, Steer, Stop, None }

/**
 * The primary action for the slot's [face]: Stop while the turn can be [canStop]ped and the field is empty;
 * with nothing typed, Steer and Queue have nothing to deliver, so the slot shows nothing rather than a dead button.
 */
internal fun primaryAction(face: SlotFace, canStop: Boolean, hasText: Boolean): PrimaryAction = when {
    canStop && !hasText -> PrimaryAction.Stop
    face == SlotFace.Steer -> if (hasText) PrimaryAction.Steer else PrimaryAction.None
    face == SlotFace.Queue -> if (hasText) PrimaryAction.Queue else PrimaryAction.None
    else -> PrimaryAction.Send
}

/**
 * Whether the primary slot shows the Mic that starts Live voice: it was long-pressed into it ([armed]), Live
 * is [available], nothing is typed and the slot is Send (never Stop, Steer or Queue).
 */
internal fun micShown(armed: Boolean, available: Boolean, hasText: Boolean, action: PrimaryAction): Boolean =
    armed && available && !hasText && action == PrimaryAction.Send

/** Whether a long press on the slot may toggle Send into Mic and back: Live is [available], the field empty, the slot Send. */
internal fun micToggles(available: Boolean, hasText: Boolean, action: PrimaryAction): Boolean =
    available && !hasText && action == PrimaryAction.Send

/** What the empty field says about the state it is in. */
internal enum class FieldHint { Message, WorkingSteer, WorkingQueue, Offline }

/**
 * The placeholder's state: offline outranks working, since a draft typed offline is kept, not queued.
 * While the agent works, the words follow what the slot's tap really does: [queues] only where the verb is
 * Queue; otherwise typing steers the running turn.
 */
internal fun fieldHint(offline: Boolean, working: Boolean, queues: Boolean): FieldHint = when {
    offline -> FieldHint.Offline
    working && queues -> FieldHint.WorkingQueue
    working -> FieldHint.WorkingSteer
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

/**
 * Whether the field draws its caret: not under an open card, and only while something can type
 * into it, the on-screen keyboard or a hardware one. A hidden caret also stops its blink.
 */
internal fun caretShown(cardOpen: Boolean, imeVisible: Boolean, hardKeyboard: Boolean): Boolean =
    !cardOpen && (imeVisible || hardKeyboard)
