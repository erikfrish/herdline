package io.github.erikfrish.herdline.ui.places

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import io.github.erikfrish.herdline.ui.theme.ensureContrast

private val Named = mapOf(
    "ansi1" to 0xE5484D, "red" to 0xE5484D,
    "ansi2" to 0x30A46C, "green" to 0x30A46C,
    "ansi3" to 0xE5B800, "yellow" to 0xE5B800,
    "ansi4" to 0x3E63DD, "blue" to 0x3E63DD,
    "ansi5" to 0x8E4EC6, "purple" to 0x8E4EC6,
    "ansi6" to 0x12A594, "cyan" to 0x12A594,
    "orange" to 0xF76B15, "pink" to 0xD6409F,
)

/** A workspace/tab color token as a base color, or null for blank, "dim" or unknown tokens. */
fun resolvePlaceColor(token: String?, dark: Boolean = true): Color? {
    val t = token?.trim()?.lowercase().orEmpty()
    val rgb = if (t.length == 7 && t[0] == '#') t.substring(1).toIntOrNull(16) else Named[t]
    rgb ?: return null
    val c = Color(0xFF000000.toInt() or rgb)
    // Keep it readable: lighten on dark surfaces, darken on light ones.
    return when {
        dark && c.luminance() < 0.2f -> androidx.compose.ui.graphics.lerp(c, Color.White, 0.4f)
        !dark && c.luminance() > 0.4f -> androidx.compose.ui.graphics.lerp(c, Color.Black, 0.4f)
        else -> c
    }
}

/** [resolvePlaceColor] moved further toward the readable end until it holds 4.5:1 on the surfaces it is drawn on. */
@Composable
fun rememberPlaceColor(token: String?): Color? {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    val base = resolvePlaceColor(token, dark) ?: return null
    return ensureContrast(base, listOf(scheme.surface, scheme.secondaryContainer), 4.5f, if (dark) Color.White else Color.Black)
}

