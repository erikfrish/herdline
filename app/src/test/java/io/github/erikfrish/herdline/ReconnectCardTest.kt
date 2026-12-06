package io.github.erikfrish.herdline

import io.github.erikfrish.herdline.core.Connection
import org.junit.Assert.assertEquals
import org.junit.Test

class ReconnectCardTest {
    private val lost = Connection.State.Disconnected("timeout")

    @Test
    fun `a tapped reconnect holds the card through connecting and dissolves on connected`() {
        var face = cardTapped(lost, 0)
        // The old state seen once more right after the tap is not the attempt's failure.
        assertEquals(CardStep(face), cardStep(face, lost, 10))
        val connecting = cardStep(face, Connection.State.Connecting, 50)
        assertEquals(null, connecting.cue)
        face = connecting.face
        assertEquals(lost, cardState(face, Connection.State.Connecting))
        val done = cardStep(face, Connection.State.Connected("1.0"), 900)
        assertEquals(CardStep(CardFace.Dissolving, CardCue.Dissolve), done)
        assertEquals(null, cardState(done.face, Connection.State.Connected("1.0")))
    }

    @Test
    fun `a failed attempt shakes and shows the new reason`() {
        val failed = Connection.State.Failed("no route to host")
        val face = cardStep(cardTapped(lost, 0), Connection.State.Connecting, 50).face
        val step = cardStep(face, failed, 3_000)
        assertEquals(CardStep(CardFace.Idle, CardCue.Shake), step)
        assertEquals(failed, cardState(step.face, failed))
        // The same reason as before, after the link tried, is still a failure.
        assertEquals(CardCue.Shake, cardStep(face, lost, 3_000).cue)
    }

    @Test
    fun `the waiting face lasts at most thirty seconds and auto reconnects never wait`() {
        val face = cardStep(cardTapped(lost, 0), Connection.State.Connecting, 50).face
        assertEquals(CardStep(CardFace.Idle), cardStep(face, Connection.State.Connecting, CARD_WAIT_MS + 1))
        assertEquals(CardStep(CardFace.Idle), cardStep(CardFace.Idle, Connection.State.Connecting, 0))
        assertEquals(Connection.State.Connecting, cardState(CardFace.Idle, Connection.State.Connecting))
        // A later drop brings the card back from its dissolved face.
        assertEquals(CardFace.Idle, cardStep(CardFace.Dissolving, lost, 0).face)
    }
}
