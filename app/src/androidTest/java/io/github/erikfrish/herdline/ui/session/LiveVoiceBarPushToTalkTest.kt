package io.github.erikfrish.herdline.ui.session

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import io.github.erikfrish.herdline.core.live.LiveLevels
import io.github.erikfrish.herdline.core.live.LiveStatus
import io.github.erikfrish.herdline.core.live.LiveUi
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Push-to-talk on the real mute control: a hold opens the mic, release or cancel closes it, a tap toggles. */
class LiveVoiceBarPushToTalkTest {
    @get:Rule
    val compose = createComposeRule()

    private val muteCalls = mutableListOf<Boolean>()
    private var toggles = 0

    @Test fun temporaryTalkRestoresMuteWhenTheControlLeavesTheScreen() {
        val shown = androidx.compose.runtime.mutableStateOf(true)
        compose.setContent {
            if (shown.value) LiveVoiceBar(
                ui = LiveUi(status = LiveStatus.Active, muted = true), levelsFlow = MutableStateFlow(LiveLevels()),
                accent = Color.Blue, onMute = {}, onSetMuted = { muteCalls += it }, onSelectRoute = {},
                onClearRouteError = {}, onEnd = {}, onRetry = {},
            )
        }
        val action = compose.onNodeWithTag("live:mute").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].single()
        compose.runOnIdle { action.action(); shown.value = false }
        compose.runOnIdle { assertEquals(listOf(false, true), muteCalls) }
    }

    private fun show(muted: Boolean = true) {
        compose.setContent {
            LiveVoiceBar(
                ui = LiveUi(status = LiveStatus.Active, muted = muted),
                levelsFlow = MutableStateFlow(LiveLevels()),
                accent = Color(0xFF3366CC),
                onMute = { toggles++ },
                onSetMuted = { muteCalls += it },
                onSelectRoute = {},
                onClearRouteError = {},
                onEnd = {},
                onRetry = {},
            )
        }
    }

    @Test
    fun holdOpensTheMicAndReleaseClosesIt() {
        show()
        compose.onNodeWithTag("live:mute").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(400)
        compose.runOnIdle { assertEquals(listOf(false), muteCalls.toList()) }
        compose.onNodeWithTag("live:mute").performTouchInput { up() }
        compose.runOnIdle {
            assertEquals(listOf(false, true), muteCalls.toList())
            assertEquals(0, toggles)
        }
    }

    @Test
    fun aQuickTapTogglesWithoutTalking() {
        show()
        compose.onNodeWithTag("live:mute").performTouchInput { down(center); up() }
        compose.runOnIdle {
            assertEquals(1, toggles)
            assertEquals(emptyList<Boolean>(), muteCalls.toList())
        }
    }

    @Test
    fun draggingAwayCancelsAndStillClosesTheMic() {
        show()
        compose.onNodeWithTag("live:mute").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithTag("live:mute").performTouchInput {
            moveTo(center + Offset(200f, 0f))
            up()
        }
        compose.runOnIdle {
            assertEquals(listOf(false, true), muteCalls.toList())
            assertEquals(0, toggles)
        }
    }

    @Test
    fun movingAwayBeforeTheHoldNeitherTalksNorToggles() {
        show()
        compose.onNodeWithTag("live:mute").performTouchInput {
            down(center)
            moveTo(center + Offset(0f, 200f))
            up()
        }
        compose.runOnIdle {
            assertEquals(emptyList<Boolean>(), muteCalls.toList())
            assertEquals(0, toggles)
        }
    }
}
