package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.RunOutput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RunPromptTest {
    private fun output(text: String, midLine: Boolean = true, ended: Boolean = false) = RunOutput(1, text, midLine, ended, null)

    @Test
    fun aCommandWaitingForAPasswordIsRecognised() {
        for (line in listOf(
            "[sudo] password for erikfrish:", "[sudo] пароль для erikfrish:", "пароль для erikfrish:", "[sudo: authenticate] Password:", "Password:",
            "deploy@build-1's password:", "(deploy@build-1) Password:", "Enter passphrase for key '/home/a/.ssh/id':",
        )) assertEquals(line, passwordPrompt(output("Sorry, try again.\n$line")))
    }

    @Test
    fun outputNamingAPasswordIsNot() {
        assertNull(passwordPrompt(output("reset the password:")))
        assertNull(passwordPrompt(output("Password: abc")))
        // Answered: the cursor went to the next line.
        assertNull(passwordPrompt(output("Password:", midLine = false)))
        assertNull(passwordPrompt(output("Password:", ended = true)))
    }

    @Test
    fun aYesOrNoIsAQuestionAndProgressIsNot() {
        for (line in listOf("Continue? [Y/n]", ":: Proceed with installation? [Y/n]", "Overwrite (y/N)?", "Are you sure?")) assertEquals(line, runQuestion(output("a\n$line")))
        for (line in listOf("Downloading: 40%", "Compiling foo [12/40]", "")) assertNull(line, runQuestion(output(line)))
        assertNull(runQuestion(output("Continue? [Y/n]", midLine = false)))
    }
}
