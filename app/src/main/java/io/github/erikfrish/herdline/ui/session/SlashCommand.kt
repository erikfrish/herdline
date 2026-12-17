package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.Contracts
import io.github.erikfrish.herdline.core.OmpCommand
import io.github.erikfrish.herdline.data.SentRecord
import io.github.erikfrish.herdline.data.SentState
import io.github.erikfrish.herdline.ui.chat.tsp.slashName

/** A slash command in the composer: [name] without the slash (`new`, `skill:tdd`) and its one-line [args]. */
internal data class SlashRun(val name: String, val args: String) {
    /** Arguments the terminal's one-line box cannot take: a newline would submit the line early. */
    val multiline: Boolean get() = args.any { it.isISOControl() }
}

/** The programs whose `/word` is a command dispatched via the control line: OMP, Pi, and OpenCode. */
private val COMMAND_AGENTS = setOf("omp", "pi", "opencode")

/** Whether a send from [agent]'s Chat composer may be a slash command at all. */
internal fun commandAgent(agent: String?): Boolean = agentNamed(agent, COMMAND_AGENTS)

/**
 * The command [text] runs, or null for a message. It is a command only when it starts with `/` (a leading
 * space sends it as text, as at the terminal) and names an OMP built-in or a command the extension lists;
 * any other `/path` or `/word` goes as the message it is.
 */
internal fun slashRun(text: String, listed: List<OmpCommand>, builtins: Collection<String> = Contracts.OMP_BUILTINS): SlashRun? {
    if (!text.startsWith("/")) return null
    val body = text.trimEnd()
    val split = body.indexOfFirst(Char::isWhitespace)
    val name = if (split < 0) body.drop(1) else body.substring(1, split)
    if (name.isEmpty()) return null
    if (name !in builtins && listed.none { slashName(it) == name }) return null
    return SlashRun(name, if (split < 0) "" else body.substring(split).trim())
}

/** The record of a command OMP took: a proven "Sent" for the notice slot, nothing held, no receipt to wait on. */
internal fun commandRan(text: String, now: Long): SentRecord = SentRecord(text, "", true, SentState.Confirmed, now)
