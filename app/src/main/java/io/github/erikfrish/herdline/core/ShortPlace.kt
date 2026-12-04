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

/**
 * The second line of an agent row: [title] (when the program leads the row), [host] and the [place] parts, each
 * said once. A part that repeats an earlier one ignoring case ("work · lab · work · work") is dropped; the host is
 * kept even when a workspace shares its name.
 */
fun rowContext(title: String?, host: String, place: String): String {
    val seen = HashSet<String>()
    host.lowercase().takeIf { it.isNotEmpty() }?.let { seen += it }
    val parts = ArrayList<String>()
    title?.takeIf { it.isNotEmpty() && seen.add(it.lowercase()) }?.let { parts += it }
    if (host.isNotEmpty()) parts += host
    for (part in place.split(" › ", " · ")) if (part.isNotEmpty() && seen.add(part.lowercase())) parts += part
    return parts.joinToString(" · ")
}
