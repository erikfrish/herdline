package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.data.Node
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionDialogsTest {
    private val hop = Node(id = "h1", name = "jump", address = "jump.example", user = "me")

    @Test
    fun passwordsAskedForAHostJobRunThatJobNotAReconnect() {
        val dialogs = SessionDialogs()
        assertFalse(dialogs.askIfNeeded(listOf(hop), HostJob.StartServer))
        assertEquals(listOf(hop), dialogs.askPasswords)
        assertEquals(HostJob.StartServer, dialogs.passwordsGiven())
        assertNull(dialogs.askPasswords)
        // The next sign-in, for a Retry, is a reconnect again.
        assertFalse(dialogs.askIfNeeded(listOf(hop)))
        assertNull(dialogs.passwordsGiven())
    }

    @Test
    fun aCancelledJobSignInLeavesTheNextOneAReconnect() {
        val dialogs = SessionDialogs()
        dialogs.askIfNeeded(listOf(hop), HostJob.SetupHerdr)
        dialogs.passwordsDismissed()
        assertNull(dialogs.askPasswords)
        dialogs.askAfterRejection(listOf(hop), "jump.example")
        assertEquals("jump.example", dialogs.askKeyRejectedBy)
        assertNull(dialogs.passwordsGiven())
        assertNull(dialogs.askKeyRejectedBy)
    }

    @Test
    fun nothingIsAskedWhenNoPasswordIsNeeded() {
        val dialogs = SessionDialogs()
        assertTrue(dialogs.askIfNeeded(emptyList(), HostJob.StartServer))
        assertNull(dialogs.askPasswords)
        assertNull(dialogs.jobAfterPasswords)
    }
}
