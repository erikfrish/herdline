package io.github.erikfrish.herdline.service

import io.github.erikfrish.herdline.R

/** The small icon: SystemUI draws it as a mask, so only its shape tells the state. */
enum class LiveGlyph { Working, NeedsInput, Done, Disconnected }

/** The drawable of [glyph]. */
internal fun glyphIcon(glyph: LiveGlyph): Int = when (glyph) {
    LiveGlyph.Working -> R.drawable.ic_working
    LiveGlyph.NeedsInput -> R.drawable.ic_needs_input
    LiveGlyph.Done -> R.drawable.ic_done
    LiveGlyph.Disconnected -> R.drawable.ic_disconnected
}
