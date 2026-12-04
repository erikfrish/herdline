package io.github.erikfrish.herdline.core

/**
 * A place line without raw directories: each part of "a › b" or "a · b" that
 * is a path keeps only its last segment ("P1QA/home/me/work" becomes "work").
 * The full text belongs behind a details affordance, never on the surface.
 */
fun shortPlace(text: String): String {
    if ('/' !in text) return text
    return text.split(" › ", " · ").joinToString(" · ") { part ->
        if ('/' in part) part.trimEnd('/').substringAfterLast('/').ifEmpty { part } else part
    }
}

/** The first non-blank line of [reply], cut to [max] characters; null when there is none. */
fun firstLine(reply: String, max: Int = 120): String? {
    val line = reply.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
    return if (line.length <= max) line else line.take(max - 1).trimEnd() + "…"
}
