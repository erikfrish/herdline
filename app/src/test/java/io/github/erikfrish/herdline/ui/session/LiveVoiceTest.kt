package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.OmpLiveState
import io.github.erikfrish.herdline.core.OmpLiveTranscript
import io.github.erikfrish.herdline.core.live.AudioRoute
import io.github.erikfrish.herdline.core.live.AudioRouteKind
import io.github.erikfrish.herdline.core.live.LiveCommand
import io.github.erikfrish.herdline.core.live.LiveLevels
import io.github.erikfrish.herdline.core.live.LiveStatus
import io.github.erikfrish.herdline.core.live.LiveUi
import io.github.erikfrish.herdline.core.live.SPEAKING_HOLD_MS
import io.github.erikfrish.herdline.core.live.SpeakingState
import io.github.erikfrish.herdline.core.live.applyHost
import io.github.erikfrish.herdline.core.live.isLiveVoice
import io.github.erikfrish.herdline.core.live.speakingStep
import io.github.erikfrish.herdline.core.live.boostLevel
import io.github.erikfrish.herdline.core.live.defaultRoute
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

    @Test fun voiceButtonShowsWhenAvailableAndUnlocked() {
        assertTrue(voiceButtonShown(hasDictate = true, hasLive = false, locked = false, inFlight = false))
        assertTrue(voiceButtonShown(hasDictate = false, hasLive = true, locked = false, inFlight = false))
        assertFalse(voiceButtonShown(hasDictate = false, hasLive = false, locked = false, inFlight = false))
        assertFalse(voiceButtonShown(hasDictate = true, hasLive = true, locked = true, inFlight = false))
        assertFalse(voiceButtonShown(hasDictate = true, hasLive = true, locked = false, inFlight = true))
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

    @Test fun speakingHoldsThroughShortPauses() {
        var st = speakingStep(SpeakingState(), 0.2f, 0)
        assertTrue(st.on)
        // Between the thresholds nothing changes; below the off level it waits out the hold.
        st = speakingStep(st, 0.07f, 100)
        assertTrue(st.on)
        st = speakingStep(st, 0.01f, 200)
        st = speakingStep(st, 0.01f, 200 + SPEAKING_HOLD_MS - 1)
        assertTrue(st.on)
        assertFalse(speakingStep(st, 0.01f, 200 + SPEAKING_HOLD_MS).on)
        // A burst during the hold restarts it; a quiet level never turns speaking on.
        assertEquals(SpeakingState(true), speakingStep(st, 0.3f, 400))
        assertFalse(speakingStep(SpeakingState(), 0.09f, 0).on)
    }

    @Test fun hostErrorPhaseEndsTheBarAndKeepsBufferedTurns() {
        val active = LiveUi(status = LiveStatus.Active, phase = "listening")
        val a = OmpLiveTranscript("user", "a", 1, true)
        val b = OmpLiveTranscript("assistant", "b", 1, false)
        val ok = applyHost(active, OmpLiveState(true, "listening", null, null, null, listOf(a, b), 2))
        assertEquals(listOf(a, b), ok.transcripts)
        assertEquals(b, ok.transcript)
        val err = applyHost(ok, OmpLiveState(true, "error", null, null, null))
        assertEquals(LiveStatus.Error, err.status)
        assertEquals("error", err.error)
        assertEquals(b, err.transcript)
    }

    @Test fun voiceIsAsciiOnly() {
        assertTrue(isLiveVoice("cedar_1-x"))
        assertFalse(isLiveVoice(""))
        assertFalse(isLiveVoice("v".repeat(65)))
        assertFalse(isLiveVoice("голос"))
        assertFalse(isLiveVoice("é"))
        assertNull(parseLiveCommand("/live é"))
    }

    @Test fun levelsAreBoostedOnceAndClamped() {
        assertEquals(0f, boostLevel(null), 0f)
        assertEquals(Math.sqrt(0.05).toFloat(), boostLevel(0.01), 1e-6f)
        assertEquals(1f, boostLevel(0.9), 0f)
    }

    @Test fun speakingBeatsMuteOnlyWhileTheVoiceIsAudible() {
        val active = LiveUi(status = LiveStatus.Active, phase = "listening", muted = true)
        assertEquals(LivePhase.Muted, livePhase(active))
        assertEquals(LivePhase.Speaking, livePhase(active.copy(speaking = true)))
        assertEquals(LivePhase.Working, livePhase(active.copy(muted = false, phase = "working")))
        assertEquals(LivePhase.Error, livePhase(active.copy(status = LiveStatus.Error, speaking = true)))
        assertEquals(LivePhase.Connecting, livePhase(LiveUi(status = LiveStatus.Connecting)))
    }

    @Test fun waveformFollowsTheSpeakerWhoIsTalking() {
        val levels = LiveLevels(input = 0.2f, output = 0.7f)
        assertEquals(0.7f, waveTarget(LivePhase.Speaking, levels), 0f)
        assertEquals(0.2f, waveTarget(LivePhase.Listening, levels), 0f)
        assertEquals(0f, waveTarget(LivePhase.Muted, levels), 0f)
        // Attack outruns decay.
        assertTrue(waveStep(0f, 1f, 60f) > 1f - waveStep(1f, 0f, 60f) )
    }

    @Test fun speakerIsDefaultedOnlyWhenNothingBetterIsConnected() {
        val speaker = AudioRoute(1, AudioRouteKind.Speaker, "Speaker")
        val earpiece = AudioRoute(2, AudioRouteKind.Earpiece, "Earpiece")
        val buds = AudioRoute(3, AudioRouteKind.Bluetooth, "Buds")
        assertEquals(speaker, defaultRoute(listOf(speaker, earpiece), null))
        assertEquals(speaker, defaultRoute(listOf(speaker, earpiece), 2))
        assertNull(defaultRoute(listOf(speaker, earpiece, buds), 2))
        assertNull(defaultRoute(listOf(speaker, earpiece), 1))
        assertNull(defaultRoute(emptyList(), null))
    }
}
