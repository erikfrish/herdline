package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AnsiStyle
import io.github.erikfrish.herdline.core.ShellRun
import io.github.erikfrish.herdline.ui.theme.LocalThemeTokens
import io.github.erikfrish.herdline.ui.theme.ensureContrast
import kotlinx.coroutines.delay

/**
 * Run on the shell blocks of one chat. [runs] are its commands by [shellCommand], still running or with their output
 * not yet put away; each shows under its block. [run] starts a block's, by its fence's language and its code; null
 * while nothing can be run (not connected, or a block still being written). [palette]: the terminal's 16 colours.
 */
internal class RunCommands(
    val runs: Map<String, ShellRun>,
    val palette: List<Long>,
    val run: ((language: String, code: String) -> Unit)?,
    val answer: (ShellRun) -> Unit,
    val stop: (ShellRun) -> Unit,
    val close: (ShellRun) -> Unit,
) {
    /** The same, starting nothing. */
    fun shownOnly() = if (run == null) this else RunCommands(runs, palette, null, answer, stop, close)
}

/** Null where a chat runs nothing. */
internal val LocalRunCommand = compositionLocalOf<RunCommands?> { null }

/**
 * The command that runs [code], a block fenced as [language], in the user's own shell; null when it is not a shell
 * script or holds control characters. A single command goes as written, so it finds the user's aliases. Anything
 * longer goes to the shell its fence names, as one quoted script: an interactive zsh takes `#` for a command.
 */
internal fun shellCommand(language: String, code: String): String? {
    val shell = when (language.trim().substringBefore(' ').lowercase()) {
        "sh", "shell" -> "sh"
        "bash" -> "bash"
        "zsh" -> "zsh"
        else -> return null
    }
    val script = code.replace("\r\n", "\n").trim()
    if (script.isEmpty() || script.any { it.isISOControl() && it != '\n' && it != '\t' }) return null
    if ('\n' !in script && '#' !in script) return script
    return "$shell -c '" + script.replace("'", "'\\''") + "'"
}

private val SUDO = Regex("""\bsudo\b""")

/** Whether running [command] asks first: it deletes or overwrites for good. `sudo` alone asks for its password anyway. */
internal fun runAsksFirst(command: String): Boolean = destructiveCommand(command.replace(SUDO, ""))

/** How long a running command must be silent before it is offered an answer: it may be waiting for one. */
internal const val RUN_SILENT_MS = 1_000L

/** Under a shell block: what its [run] prints, as it comes and in the command's own colours, and how it stands. */
@Composable
internal fun RunResult(run: ShellRun, commands: RunCommands, colors: ChatColors) {
    val output by run.output.collectAsState()
    var silent by remember(run) { mutableStateOf(false) }
    LaunchedEffect(run, output.rev) {
        silent = false
        delay(RUN_SILENT_MS)
        silent = true
    }
    Column(Modifier.fillMaxWidth().testTag("run:result")) {
        HorizontalDivider(color = colors.border)
        if (output.text.isNotBlank()) {
            val language = toolOutputLanguage("", null, output.text)
            FullOutput(output.text, language, colors, inset = 12.dp) {
                val dark = LocalThemeTokens.current.dark
                val styles = remember(output.styles, commands.palette, colors, dark) {
                    output.styles.map { Triple(it.start, it.end, ansiSpan(it.style, commands.palette, colors, dark)) }
                }
                ToolOutput(output.text, colors, follow = true, language = if (styles.isEmpty()) language else "", styles = styles, framed = false)
            }
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val exit = output.exit
            if (!output.ended) WorkingDots(colors)
            Text(
                when {
                    !output.ended -> stringResource(R.string.run_running)
                    exit == null -> stringResource(R.string.run_cut)
                    exit == 0 -> stringResource(R.string.run_done)
                    else -> stringResource(R.string.run_exit, exit)
                },
                Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }.testTag("run:status"),
                style = ChatType.meta.copy(color = if (output.ended && exit != 0) colors.err else colors.muted),
            )
            if (output.ended) {
                // Not at once: it takes the place of Stop, whose tap may still be on its way.
                if (silent) RunAction(stringResource(R.string.run_hide), colors, "run:close") { commands.close(run) }
            } else {
                if (silent && output.rev > 0) RunAction(stringResource(R.string.run_reply), colors, "run:reply") { commands.answer(run) }
                RunAction(stringResource(R.string.run_stop), colors, "run:stop") { commands.stop(run) }
            }
        }
    }
}

@Composable
private fun RunAction(label: String, colors: ChatColors, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = ChatType.action.copy(color = colors.accentText)) }
}

/** The channel steps of the 6x6x6 colour cube at 16..231. */
private val CUBE = intArrayOf(0, 95, 135, 175, 215, 255)

/** Colour [code] of [AnsiStyle], its first 16 from [palette]. */
internal fun ansiColor(code: Int, palette: List<Long>): Color = when {
    code >= AnsiStyle.RGB -> Color(0xff000000 or (code - AnsiStyle.RGB).toLong())
    code < 16 -> Color(0xff000000 or palette[code])
    code < 232 -> (code - 16).let { Color(CUBE[it / 36], CUBE[it / 6 % 6], CUBE[it % 6]) }
    else -> (8 + (code - 232) * 10).let { Color(it, it, it) }
}

/** [style] on the chat's code ground, its ink kept legible there: the command chose it for some terminal's. */
internal fun ansiSpan(style: AnsiStyle, palette: List<Long>, colors: ChatColors, dark: Boolean): SpanStyle {
    val fg = style.fg?.let { ansiColor(it, palette) }
    val bg = style.bg?.let { ansiColor(it, palette) }
    val ground = if (style.inverse) fg ?: colors.text else bg
    val ink = if (style.inverse) bg ?: colors.codeBg else fg ?: if (style.faint) colors.muted else colors.text
    val decoration = listOfNotNull(TextDecoration.Underline.takeIf { style.underline }, TextDecoration.LineThrough.takeIf { style.strike })
    return SpanStyle(
        color = if (ground == null) ensureContrast(ink, listOf(colors.codeBg), 4.5f, if (dark) Color.White else Color.Black) else ink,
        background = ground ?: Color.Unspecified,
        fontWeight = if (style.bold) FontWeight.Bold else null,
        fontStyle = if (style.italic) FontStyle.Italic else null,
        textDecoration = if (decoration.isEmpty()) null else TextDecoration.combine(decoration),
    )
}
