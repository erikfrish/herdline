package io.github.erikfrish.herdline.ui.terminal

import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The key panel's TalkBack surface: the lock action on Ctrl and a page switch 48 dp tall that overlaps no key. */
class ExtraKeysSemanticsTest {
    @get:Rule
    val compose = createComposeRule()

    private var latched by mutableIntStateOf(0)
    private var locked by mutableIntStateOf(0)

    private fun panel() = compose.setContent {
        HerdlineTheme(dark = false) {
            Box(Modifier.size(393.dp, 400.dp)) {
                ExtraKeysRow(
                    keys = extraKeysFrom(io.github.erikfrish.herdline.data.DEFAULT_EXTRA_KEY_IDS),
                    latched = latched,
                    locked = locked,
                    onLatch = { l, k -> latched = l; locked = k },
                    onKey = { _, _ -> },
                    onText = {},
                )
            }
        }
    }

    @Test
    fun ctrlExposesLockAndUnlockAsAnAction() {
        panel()
        val ctrl = compose.onNodeWithTag("key:Ctrl")
        ctrl.fetchSemanticsNode().config[SemanticsActions.CustomActions].single().let { action ->
            compose.runOnUiThread { action.action() }
        }
        compose.runOnIdle {
            assertEquals(KeyEvent.META_CTRL_ON, locked)
            assertEquals(KeyEvent.META_CTRL_ON, latched)
        }
        ctrl.fetchSemanticsNode().config[SemanticsActions.CustomActions].single().let { action ->
            compose.runOnUiThread { action.action() }
        }
        compose.runOnIdle { assertEquals(0, locked or latched) }
    }

    @Test
    fun pageSwitchIsTallerThan20dpAndClearOfTheKeys() {
        panel()
        compose.onNodeWithTag("extra_keys:pages").assertHeightIsAtLeast(48.dp)
        val pages = compose.onNodeWithTag("extra_keys:pages").getBoundsInRoot()
        val key = compose.onNodeWithTag("key:Esc").getBoundsInRoot()
        assertTrue("page switch overlaps a key", pages.top >= key.bottom)
    }
}
