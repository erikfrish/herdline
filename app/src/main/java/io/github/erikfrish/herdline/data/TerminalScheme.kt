package io.github.erikfrish.herdline.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * A terminal colour scheme: default colours and the 16 ANSI colours Herdr's
 * named colours index. [selection] is ARGB and app-side only: Herdr never sees it.
 */
data class TerminalScheme(
    val id: String,
    val name: String,
    val dark: Boolean,
    val foreground: Long,
    val background: Long,
    val cursor: Long,
    val selection: Long,
    val ansi: List<Long>,
) {
    /** The document `theme.rs` reads. */
    fun toJson(): JSONObject = JSONObject()
        .put("dark", dark)
        .put("foreground", hex(foreground))
        .put("background", hex(background))
        .put("cursor", hex(cursor))
        .put("ansi", JSONArray(ansi.map(::hex)))

    private fun hex(color: Long) = "%06x".format(color and 0xffffff)
}
