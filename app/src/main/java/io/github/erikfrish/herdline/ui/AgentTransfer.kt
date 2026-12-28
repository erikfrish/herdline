package io.github.erikfrish.herdline.ui

import androidx.compose.runtime.compositionLocalOf
import io.github.erikfrish.herdline.core.Harness
import io.github.erikfrish.herdline.data.MAX_ATTACHMENTS
import io.github.erikfrish.herdline.data.newTabChoice
import io.github.erikfrish.herdline.ui.session.HERDLINE_OMP
import io.github.erikfrish.herdline.ui.session.OMP_NATIVE

/**
 * Hands text to the shared agent picker: the user picks one agent and the text is appended to that agent's draft.
 * Nothing is sent. Null where no picker is hosted (previews, tests).
 */
val LocalAgentTransfer = compositionLocalOf<((String) -> Unit)?> { null }

/**
 * Text and [images] (content URIs of the app's own copies) waiting for the user to pick the agent that gets them.
 * [external] is a share from another app: it may target any pane, where text moved from inside the app leaves out the
 * pane it came from.
 */
internal data class PendingShare(val text: String, val external: Boolean = false, val images: List<String> = emptyList())

/**
 * The program a new chat for a share starts, of the host's [listed] launchers: the one New tab would open on, among
 * those Chat can write to and, with [images], that take files. Null when none can.
 */
internal fun shareProgram(last: String?, listed: List<String>, images: Boolean): String? {
    val able = listed.filter { kind ->
        val harness = Harness.of(if (kind == HERDLINE_OMP || kind == OMP_NATIVE) "omp" else kind)
        harness.chat && !harness.readOnlyHistory && (!images || harness.files)
    }
    return newTabChoice(null, last?.takeIf { it in able }, able) ?: able.firstOrNull()
}

/** The most text one transfer adds to a draft; more is refused and said, never cut. */
internal const val SHARE_MAX_CHARS = 100_000

/** Whether another app is sharing plain text. */
internal fun isTextShare(action: String?, type: String?): Boolean =
    action == android.content.Intent.ACTION_SEND && type?.substringBefore(';')?.trim().equals("text/plain", ignoreCase = true)

/**
 * [current] with [text] and [images] after it, so a second share arriving before the user picked an agent loses
 * nothing; null when the two together pass [SHARE_MAX_CHARS] or [MAX_ATTACHMENTS], which the caller says and [current]
 * stays as it was.
 */
internal fun mergedShare(current: PendingShare?, text: String, external: Boolean, images: List<String> = emptyList()): PendingShare? {
    val joined = listOf(current?.text.orEmpty(), text).filter { it.isNotEmpty() }.joinToString("\n\n")
    val files = current?.images.orEmpty() + images
    if (joined.length > SHARE_MAX_CHARS || files.size > MAX_ATTACHMENTS) return null
    return PendingShare(joined, external || current?.external == true, files)
}

/**
 * [saved] as it stands after a recreation, when its first [sendingChars] of text and [sendingImages] images were on their
 * way into a draft as it was saved: without them if a draft has [taken] those images, whole otherwise. Newer shares are
 * only ever appended, so the part under way is always the beginning.
 */
internal fun restoredShare(saved: PendingShare, sendingChars: Int, sendingImages: Int, taken: (List<String>) -> Boolean): PendingShare? {
    val sending = PendingShare(saved.text.take(sendingChars), saved.external, saved.images.take(sendingImages))
    return if (sending.images.isNotEmpty() && taken(sending.images)) afterDelivered(saved, sending) else saved
}

/** [now] without [done], which went into a draft while a newer share was appended to it; null when nothing is left. */
internal fun afterDelivered(now: PendingShare?, done: PendingShare): PendingShare? {
    if (now == null || now == done) return null
    val text = when {
        done.text.isEmpty() -> now.text
        now.text == done.text -> ""
        else -> now.text.removePrefix(done.text + "\n\n")
    }
    val images = now.images - done.images.toSet()
    return if (text.isEmpty() && images.isEmpty()) null else PendingShare(text, now.external, images)
}
