package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.ui.components.NoticeAction

/**
 * What the composer's one primary action (the right end of its second row) is. Send, Queue and Steer are
 * the slot's [SlotFace]; Stop takes the slot while a turn can be stopped and there's no draft, so the
 * button never goes away and never changes place.
 */
internal enum class PrimaryAction { Send, Queue, Steer, Stop, None }

/** Text and files each give Steer and Queue something to deliver. */
internal fun primaryAction(face: SlotFace, canStop: Boolean, hasText: Boolean, hasAttachments: Boolean = false): PrimaryAction {
    if (!hasText && !hasAttachments) {
        if (canStop) return PrimaryAction.Stop
        if (face != SlotFace.Send) return PrimaryAction.None
    }
    return when (face) {
        SlotFace.Send -> PrimaryAction.Send
        SlotFace.Steer -> PrimaryAction.Steer
        SlotFace.Queue -> PrimaryAction.Queue
    }
}

/**
 * Whether the dedicated Mic button beside Send is shown: at least one voice feature ([hasDictate] or
 * [hasLive]) is available and the draft is not [locked] or [inFlight].
 */
internal fun voiceButtonShown(hasDictate: Boolean, hasLive: Boolean, locked: Boolean, inFlight: Boolean): Boolean =
    (hasDictate || hasLive) && !locked && !inFlight

/** What the empty field says about the state it is in. */
internal enum class FieldHint { Message, WorkingSteer, WorkingQueue, Answer, Offline }

/**
 * The placeholder's state: offline outranks working, since a draft typed offline is kept, not queued.
 * While the agent works, the words follow what the slot's tap really does: [queues] only where the verb is
 * Queue; otherwise typing steers the running turn. An agent [asking] waits for its answer, so nothing is steered.
 */
internal fun fieldHint(offline: Boolean, working: Boolean, queues: Boolean, asking: Boolean = false): FieldHint = when {
    offline -> FieldHint.Offline
    asking -> FieldHint.Answer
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
