package io.github.erikfrish.herdline.ui

import androidx.compose.runtime.compositionLocalOf

/**
 * Hands text to the shared agent picker: the user picks one agent and the text is appended to that agent's draft.
 * Nothing is sent. Null where no picker is hosted (previews, tests).
 */
val LocalAgentTransfer = compositionLocalOf<((String) -> Unit)?> { null }

/**
 * Text waiting for the user to pick the agent that gets it. [external] is text another app shared in: it may target
 * any pane, where text moved from inside the app leaves out the pane it came from.
 */
internal data class PendingShare(val text: String, val external: Boolean = false)

/** The most text one transfer adds to a draft; more is refused and said, never cut. */
internal const val SHARE_MAX_CHARS = 100_000

/** Whether [intent] is another app sharing plain text: the only share Herdline takes. */
internal fun isTextShare(action: String?, type: String?): Boolean =
    action == android.content.Intent.ACTION_SEND && type?.substringBefore(';')?.trim().equals("text/plain", ignoreCase = true)

/**
 * [current] with [text] after it, so a second share arriving before the user picked an agent loses nothing; null when
 * the two together pass [SHARE_MAX_CHARS], which the caller says and [current] stays as it was.
 */
internal fun mergedShare(current: PendingShare?, text: String, external: Boolean): PendingShare? {
    val joined = if (current == null) text else current.text + "\n\n" + text
    return if (joined.length > SHARE_MAX_CHARS) null else PendingShare(joined, external || current?.external == true)
}

/** [now] without the text [done], which went into a draft while a newer share was appended to it; null when nothing is left. */
internal fun afterDelivered(now: PendingShare?, done: PendingShare): PendingShare? = when {
    now == null || now == done -> null
    else -> PendingShare(now.text.removePrefix(done.text + "\n\n"), now.external)
}
