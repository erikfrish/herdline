package io.github.erikfrish.herdline.core

/** A look of terminal text. A colour is a palette index (0..255) or, from [RGB] up, [RGB] + 0xRRGGBB; null is the default. */
data class AnsiStyle(
    val fg: Int? = null,
    val bg: Int? = null,
    val bold: Boolean = false,
    val faint: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val inverse: Boolean = false,
) {
    companion object {
        const val RGB = 1 shl 24
    }
}

/** [style] over the characters from [start] up to [end]. */
data class AnsiSpan(val start: Int, val end: Int, val style: AnsiStyle)

private const val ESC = '\u001b'

/** [text] without its escape sequences and carriage returns, and the styles its SGR sequences gave it. */
fun ansiText(text: String): Pair<String, List<AnsiSpan>> {
    if (ESC !in text) return text.replace("\r", "") to emptyList()
    val plain = StringBuilder(text.length)
    val spans = mutableListOf<AnsiSpan>()
    var style = AnsiStyle()
    var from = 0
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '\r') { i++; continue }
        if (c != ESC) { plain.append(c); i++; continue }
        when (text.getOrNull(i + 1)) {
            '[' -> {
                var end = i + 2
                while (end < text.length && text[end] !in '@'..'~') end++
                if (text.getOrNull(end) == 'm') {
                    val next = style.after(text.substring(i + 2, end))
                    if (next != style) {
                        if (plain.length > from && style != AnsiStyle()) spans += AnsiSpan(from, plain.length, style)
                        from = plain.length
                        style = next
                    }
                }
                i = end + 1
            }
            // OSC (a hyperlink): up to BEL or ESC \.
            ']' -> {
                var end = i + 2
                while (end < text.length && text[end] != '\u0007' && text[end] != ESC) end++
                i = if (text.getOrNull(end) == ESC) end + 2 else end + 1
            }
            else -> i += 2
        }
    }
    if (plain.length > from && style != AnsiStyle()) spans += AnsiSpan(from, plain.length, style)
    return plain.toString() to spans
}

private fun AnsiStyle.after(params: String): AnsiStyle {
    val codes = params.split(';').map { it.substringBefore(':').toIntOrNull() ?: 0 }
    var s = this
    var i = 0
    /** The colour after a 38 or 48 at [i], leaving [i] on its last parameter. */
    fun extended(): Int? = when (codes.getOrNull(i + 1)) {
        5 -> codes.getOrNull(i + 2)?.coerceIn(0, 255).also { i += 2 }
        2 -> if (i + 4 < codes.size) {
            (AnsiStyle.RGB + (codes[i + 2].coerceIn(0, 255) shl 16) + (codes[i + 3].coerceIn(0, 255) shl 8) + codes[i + 4].coerceIn(0, 255)).also { i += 4 }
        } else null
        else -> null
    }
    while (i < codes.size) {
        when (val code = codes[i]) {
            0 -> s = AnsiStyle()
            1 -> s = s.copy(bold = true)
            2 -> s = s.copy(faint = true)
            3 -> s = s.copy(italic = true)
            4 -> s = s.copy(underline = true)
            7 -> s = s.copy(inverse = true)
            9 -> s = s.copy(strike = true)
            22 -> s = s.copy(bold = false, faint = false)
            23 -> s = s.copy(italic = false)
            24 -> s = s.copy(underline = false)
            27 -> s = s.copy(inverse = false)
            29 -> s = s.copy(strike = false)
            in 30..37 -> s = s.copy(fg = code - 30)
            38 -> s = s.copy(fg = extended())
            39 -> s = s.copy(fg = null)
            in 40..47 -> s = s.copy(bg = code - 40)
            48 -> s = s.copy(bg = extended())
            49 -> s = s.copy(bg = null)
            in 90..97 -> s = s.copy(fg = code - 90 + 8)
            in 100..107 -> s = s.copy(bg = code - 100 + 8)
        }
        i++
    }
    return s
}
