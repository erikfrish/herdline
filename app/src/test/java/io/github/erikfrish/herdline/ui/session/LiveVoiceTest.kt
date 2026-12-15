package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.OmpLiveState
import io.github.erikfrish.herdline.core.OmpLiveTranscript
import io.github.erikfrish.herdline.core.live.LiveCommand
import io.github.erikfrish.herdline.core.live.LiveStatus
import io.github.erikfrish.herdline.core.live.LiveUi
import io.github.erikfrish.herdline.core.live.applyHost
import io.github.erikfrish.herdline.core.live.micEnabled
import io.github.erikfrish.herdline.core.live.parseLiveCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveVoiceTest {
    @Test fun liveCommandTakesOneOptionalVoice() {
        assertEquals(LiveCommand(null), parseLiveCommand("/live"))
        assertEquals(LiveCommand(null), parseLiveCommand("  /live  "))
        assertEquals(LiveCommand("sol"), parseLiveCommand("/live sol"))
        assertNull(parseLiveCommand("/live foo bar"))
        assertNull(parseLiveCommand("/liver"))
        assertNull(parseLiveCommand("hello /live"))
        assertNull(parseLiveCommand("/live bad;voice"))
    }

    @Test fun micOnlyAfterLongPressOnEmptySend() {
        assertTrue(micToggles(true, false, PrimaryAction.Send))
        assertFalse(micToggles(false, false, PrimaryAction.Send))
        assertFalse(micToggles(true, true, PrimaryAction.Send))
        assertFalse(micToggles(true, false, PrimaryAction.Stop))
        assertTrue(micShown(true, true, false, PrimaryAction.Send))
        assertFalse(micShown(true, true, true, PrimaryAction.Send))
        assertFalse(micShown(true, true, false, PrimaryAction.Stop))
        assertFalse(micShown(false, true, false, PrimaryAction.Send))
    }

    @Test fun micFollowsUserMuteAndHostMutedPhase() {
        assertTrue(micEnabled(false, "listening"))
        assertFalse(micEnabled(true, "listening"))
        assertFalse(micEnabled(false, "muted"))
    }

    @Test fun hostStateDrivesTheBar() {
        val active = LiveUi(status = LiveStatus.Active, phase = "listening")
        val say = OmpLiveTranscript("assistant", "hi", 1, false)
        val working = applyHost(active, OmpLiveState(true, "working", "sol", say, null))
        assertEquals("working", working.phase)
        assertEquals(say, working.transcript)
        // A host that stopped ends the session; one that stopped with an error shows it.
        assertEquals(LiveStatus.Idle, applyHost(working, OmpLiveState(false, null, null, null, null)).status)
        val failed = applyHost(working, OmpLiveState(false, null, null, null, "No Codex OAuth credential"))
        assertEquals(LiveStatus.Error, failed.status)
        assertEquals("No Codex OAuth credential", failed.error)
        // An error bar is not revived by a later poll.
        assertEquals(failed, applyHost(failed, OmpLiveState(true, "listening", null, null, null)))
    }
}
