package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.CommandRun
import io.github.erikfrish.herdline.core.OmpCommand
import io.github.erikfrish.herdline.core.commandOutcome
import io.github.erikfrish.herdline.data.Draft
import io.github.erikfrish.herdline.data.SentState
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlashCommandTest {
    private val listed = listOf(
        OmpCommand("deploy", "Ship it", "extension", null),
        OmpCommand("review", "", "prompt", "<files>"),
        OmpCommand("tdd", "", "skill", null),
    )

    @Test
    fun aBuiltinOrAListedCommandIsACommandWithItsOneLineOfArguments() {
        assertEquals(SlashRun("new", ""), slashRun("/new", listed))
        assertEquals(SlashRun("compact", "keep the plan"), slashRun("/compact   keep the plan  \n", listed))
        assertEquals(SlashRun("deploy", "prod --dry"), slashRun("/deploy prod --dry", listed))
        assertEquals(SlashRun("review", "a.kt"), slashRun("/review a.kt", listed))
        // A skill is typed as skill:<name>, as OMP's own list names it.
        assertEquals(SlashRun("skill:tdd", "go"), slashRun("/skill:tdd go", listed))
        assertNull(slashRun("/tdd go", listed))
    }

    @Test
    fun anythingElseThatStartsWithASlashIsAMessage() {
        // A path, an unknown word and a leading space are text at the terminal too: they must reach the model, not a command line.
        for (text in listOf("/etc/hosts is wrong", "/nope", "/", "//", " /new", "new", "please /new", "")) {
            assertNull(text, slashRun(text, listed))
        }
    }

    @Test
    fun anArgumentOnTwoLinesIsFlaggedForRefusalNotSentAsAMessage() {
        val run = slashRun("/compact first\nsecond", listed)
        assertEquals("compact", run?.name)
        assertTrue(run?.multiline == true)
        assertFalse(slashRun("/compact one line", listed)?.multiline == true)
    }

    @Test
    fun onlyOmpAndPiTypeCommands() {
        assertTrue(commandAgent("omp"))
        assertTrue(commandAgent("OMP"))
        assertTrue(commandAgent("pi"))
        assertFalse(commandAgent("claude"))
        assertFalse(commandAgent(null))
    }

    @Test
    fun theExtensionsAnswerIsRanOrTheReasonOrTheFallbackOrDoubt() {
        assertEquals(CommandRun.Ran, commandOutcome { """{"ok":true}""" })
        assertEquals(CommandRun.Refused("terminal_only"), commandOutcome { """{"ok":false,"reason":"terminal_only"}""" })
        assertEquals(CommandRun.Refused("composer_busy"), commandOutcome { """{"ok":false,"reason":"composer_busy"}""" })
        assertEquals(CommandRun.Refused("unavailable"), commandOutcome { """{"ok":false,"reason":"unavailable"}""" })
        // An older extension, no endpoint, a pane with no composer to press: the pane route takes it, as a command.
        assertEquals(CommandRun.Unsupported, commandOutcome { """{"ok":false,"reason":"unsupported"}""" })
        // It may have run: never taken for refused, never run again.
        assertEquals(CommandRun.Uncertain, commandOutcome { """{"ok":false,"reason":"uncertain"}""" })
        assertEquals(CommandRun.Uncertain, commandOutcome { """{"ok":false,"reason":"no_answer"}""" })
        assertEquals(CommandRun.Uncertain, commandOutcome { throw IOException("link down") })
        assertEquals(CommandRun.Uncertain, commandOutcome { "not json" })
    }

    @Test
    fun aCommandOmpTookLeavesNothingHeldAndNothingToWaitFor() {
        val ran = commandRan("/new", 5)
        assertEquals(SentState.Confirmed, ran.state)
        // Settled at once: no receipt to answer and no user message to look for in the history.
        assertEquals("", ran.receipt)
        assertFalse(Draft(sent = ran).unsettled)
    }

    @Test
    fun everyCommandRefusalHasItsOwnWords() {
        for (code in listOf("terminal_only", "composer_busy", "not_submitted", "unknown_command", "bad_args", "command_attachments", "command_uncertain")) {
            assertNotEquals(code, R.string.reason_unknown, reasonRes(code))
        }
        assertEquals(R.string.reason_dialog_open, reasonRes("dialog_open"))
        assertEquals(R.string.reason_agent_working, reasonRes("agent_working"))
    }
}
