package io.github.erikfrish.herdline.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RunCommandTest {
    @Test
    fun oneCommandIsEnteredAsWritten() {
        assertEquals("sudo pacman -Syu", shellCommand("sh", "sudo pacman -Syu\n"))
    }

    @Test
    fun aScriptReachesTheShellWhole() {
        val script = "# it's a comment\nprintf '%s\\n' \"a b\"\nread -r x\necho \"got:\$x\""
        val process = ProcessBuilder("sh", "-c", shellCommand("bash", script)!!).redirectErrorStream(true).start()
        process.outputStream.use { it.write("secret\n".toByteArray()) }
        assertEquals("a b\ngot:secret\n", process.inputStream.bufferedReader().readText())
    }

    @Test
    fun onlyShellScriptsWithoutControlCharactersRun() {
        assertNull(shellCommand("python", "print(1)"))
        assertNull(shellCommand("", "ls"))
        assertNull(shellCommand("console", "$ ls"))
        assertNull(shellCommand("sh", "  \n"))
        assertNull(shellCommand("sh", "echo a\u001b[201~\u0003"))
    }

    @Test
    fun onlyWhatDeletesOrOverwritesAsksFirst() {
        assertFalse(runAsksFirst("sudo systemctl restart nginx"))
        assertTrue(runAsksFirst("cd /srv\nsudo rm -rf build"))
    }
}
