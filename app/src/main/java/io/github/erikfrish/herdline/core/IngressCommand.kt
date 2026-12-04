package io.github.erikfrish.herdline.core

import io.github.erikfrish.herdline.core.json.jsonReply
import io.github.erikfrish.herdline.core.json.stringOrNull

/**
 * What OMP's `run_command` made of a slash command from Chat: the extension
 * types it into OMP's own submit path (host/omp/ingress-control.ts), so a
 * built-in, an extension command and a skill all run as they do at the
 * terminal. The answer is about the command, never about a user message:
 * nothing waits for the history to show it.
 */
sealed interface CommandRun {
    /** OMP's submit path took it. */
    data object Ran : CommandRun

    /**
     * No endpoint here can run commands (none at all, an older extension without
     * `run_command`, or this pane's program has no composer to press): nothing
     * was typed anywhere, and the pane route may type it, as a command.
     */
    data object Unsupported : CommandRun

    /** Nothing ran; [reason] is the extension's or the native core's word. */
    data class Refused(val reason: String) : CommandRun

    /** It may have run and no answer said so: never run again on a guess. */
    data object Uncertain : CommandRun
}

/** The control line's answer to `run_command`, read as a [CommandRun]; a [call] that fails or says nothing is uncertain. */
internal fun commandOutcome(call: () -> String): CommandRun {
    val reply = jsonReply(call) ?: return CommandRun.Uncertain
    if (reply.optBoolean("ok")) return CommandRun.Ran
    return when (val reason = reply.stringOrNull("reason") ?: "refused") {
        "unsupported", "tsp" -> CommandRun.Unsupported
        "uncertain", "no_answer", "bad_answer" -> CommandRun.Uncertain
        else -> CommandRun.Refused(reason)
    }
}
