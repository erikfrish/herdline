package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal data class ThoughtStep(val title: String, val body: String, val count: Int = 1)

private val boldStep = Regex("""\*\*(.+?)\*\*(.*)""")

/** A title-less first step preserves introductory prose. Empty means use the original text verbatim. */
internal fun thoughtSteps(text: String): List<ThoughtStep> {
    if ("**" !in text && "Still " !in text) return emptyList()
    val steps = mutableListOf<ThoughtStep>()
    var title = ""
    var count = 1
    val body = StringBuilder()
    fun finish() {
        val detail = body.toString().trim()
        if (title.isNotEmpty() || detail.isNotEmpty()) steps += ThoughtStep(title, detail, count)
        body.clear()
    }
    var paragraph = true
    for (line in text.lineSequence()) {
        val trimmed = line.trim()
        val bold = boldStep.matchEntire(trimmed)
        val still = paragraph && trimmed.startsWith("Still ")
        paragraph = trimmed.isEmpty()
        if (bold == null && !still) {
            body.appendLine(line)
            continue
        }
        val next = (bold?.groupValues?.get(1) ?: trimmed).trim().removePrefix("Still ").trim()
        if (title.isNotEmpty() && title.trimEnd('.', '…') == next.trimEnd('.', '…')) {
            count++
        } else {
            finish()
            title = next
            count = 1
        }
        bold?.groupValues?.get(2)?.trim()?.takeIf { it.isNotEmpty() }?.let { body.appendLine(it) }
    }
    if (title.isEmpty()) return emptyList()
    finish()
    return steps
}

@Composable
internal fun ThoughtRail(text: String, steps: List<ThoughtStep>, colors: ChatColors) {
    val style = ChatType.aside.copy(color = colors.muted)
    Column(Modifier.widthIn(max = LocalProseMaxWidth.current), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (steps.isEmpty()) Text(text, style = style)
        for (step in steps) Column {
            if (step.title.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(step.title, Modifier.weight(1f, fill = false).semantics { heading() },
                    style = style.copy(fontWeight = FontWeight.SemiBold, color = colors.text))
                if (step.count > 1) Text("×${step.count}", style = ChatType.meta.copy(color = colors.muted))
            }
            if (step.body.isNotEmpty()) Text(step.body, style = style)
        }
    }
}
