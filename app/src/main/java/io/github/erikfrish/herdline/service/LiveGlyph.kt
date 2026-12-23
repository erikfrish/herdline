package io.github.erikfrish.herdline.service

import androidx.annotation.DrawableRes
import io.github.erikfrish.herdline.R

/**
 * SystemUI may ignore the accent, so the centre of the crook carries the state. The collapsed
 * card and the status chip show no bar: there the [ebbIcon] and [ebbColor] of every other beat
 * are what moves. A state at rest has none.
 */
internal enum class LiveGlyph(
    @DrawableRes val icon: Int,
    val color: Int,
    @DrawableRes val ebbIcon: Int = icon,
    val ebbColor: Int = color,
) {
    Working(R.drawable.ic_working, 0xFFE86B2B.toInt(), R.drawable.ic_working_ebb, 0xFFF08A3C.toInt()),
    NeedsInput(R.drawable.ic_crook_waiting, 0xFFE5A530.toInt(), R.drawable.ic_crook_waiting_ebb, 0xFFF7C65B.toInt()),
    Done(R.drawable.ic_crook_quiet, 0xFF35AB78.toInt()),
    Partial(R.drawable.ic_session_crook, 0xFF8A8F98.toInt()),
    Disconnected(R.drawable.ic_disconnected, 0xFFE45858.toInt()),
}

/** The bar's inks. The system moves any of them that falls under 3:1 on the card. */
internal object NowBarInk {
    val Track = 0xFF2D3138.toInt()
    val Tail = 0xFF9E471B.toInt()
    val Core = LiveGlyph.Working.color
    val Ember = 0xFFFFB067.toInt()
    val Amber = LiveGlyph.NeedsInput.color
    val Gold = LiveGlyph.NeedsInput.ebbColor
    val Sage = 0xFF6F9A82.toInt()
}
