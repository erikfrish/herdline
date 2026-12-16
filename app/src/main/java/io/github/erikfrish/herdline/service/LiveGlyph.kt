package io.github.erikfrish.herdline.service

import androidx.annotation.DrawableRes
import io.github.erikfrish.herdline.R

/** SystemUI may ignore the accent, so the centre of the crook carries the state. */
internal enum class LiveGlyph(@DrawableRes val icon: Int, val color: Int) {
    Working(R.drawable.ic_working, 0xFF4C8DF6.toInt()),
    NeedsInput(R.drawable.ic_crook_waiting, 0xFFF2A93B.toInt()),
    Done(R.drawable.ic_crook_quiet, 0xFF35AB78.toInt()),
    Partial(R.drawable.ic_session_crook, 0xFF8A8F98.toInt()),
    Disconnected(R.drawable.ic_disconnected, 0xFFE45858.toInt()),
}
