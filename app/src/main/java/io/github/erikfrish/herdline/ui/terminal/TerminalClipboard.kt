package io.github.erikfrish.herdline.ui.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import io.github.erikfrish.herdline.R

/**
 * The terminal's clipboard, shared by the selection menu, TalkBack's actions and the session's paste. Terminal output
 * may hold secrets, so what is copied is marked sensitive (the keyboard's clipboard strip and Android's copy preview
 * hide it), and what is pasted is only text the clip carries itself, never a file a provider would be read for.
 */
internal object TerminalClipboard {
    /** `ClipDescription.EXTRA_IS_SENSITIVE`, a plain extra that older systems ignore. */
    private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"

    /** Puts [text] on the clipboard; false (and a note) when it is blank. Android 13 and later confirm a copy themselves. */
    fun copy(context: Context, text: String): Boolean {
        if (text.isBlank()) {
            Toast.makeText(context, R.string.terminal_nothing_to_copy, Toast.LENGTH_SHORT).show()
            return false
        }
        val clip = ClipData.newPlainText("Herdline", text)
        clip.description.extras = PersistableBundle().apply { putBoolean(SENSITIVE, true) }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(context, R.string.terminal_copied, Toast.LENGTH_SHORT).show()
        return true
    }

    /** Whether the clipboard holds anything text-like to paste; reads no content. */
    fun hasText(context: Context): Boolean {
        val description = context.getSystemService(ClipboardManager::class.java).primaryClipDescription ?: return false
        return description.hasMimeType("text/*")
    }

    /** The clipboard's text: each item's own text or web link, joined by line breaks; "" when there is none. */
    fun text(context: Context): String {
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip ?: return ""
        return clipText(clip)
    }

    internal fun clipText(clip: ClipData): String = buildString {
        for (i in 0 until clip.itemCount) {
            val item = clip.getItemAt(i)
            val part = item.text?.toString() ?: item.uri?.takeIf { it.scheme == "https" || it.scheme == "http" }?.toString() ?: continue
            if (isNotEmpty()) append('\n')
            append(part)
        }
    }
}
