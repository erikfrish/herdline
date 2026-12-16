package io.github.erikfrish.herdline.ui.session

import androidx.compose.ui.test.assertIsDisplayed
import android.content.ClipboardManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import io.github.erikfrish.herdline.core.Connection.State
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import org.junit.Rule
import org.junit.Test

/** The technical details stay folded until asked for, then show and offer a copy. */
class ConnectionDetailsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun showError(state: State, onEdit: () -> Unit = {}) {
        compose.setContent {
            HerdlineTheme(dark = false) {
                StateCard(
                    state, Color.Blue, passwordUsed = false, signIn = false,
                    onRetry = { error("Unexpected retry") }, onSignIn = { error("Unexpected sign-in") },
                    onTrust = { error("Unexpected trust") }, onHostJob = { error("Unexpected host job") },
                    backend = null, onLeave = {}, onEditHost = onEdit,
                )
            }
        }
    }

    @Test fun addressProblemOpensSettingsWithoutRetrying() {
        var edits = 0
        showError(State.Failed("Network unreachable")) { edits++ }
        compose.onNodeWithText("Network unreachable", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("session:host_settings").performScrollTo().performClick()
        assertEquals(1, edits)
    }

    @Test fun changedKeyIsVisibleBeforeOpeningDetails() {
        showError(State.UntrustedHostKey(0, "work:22", "SHA256:test-key", true))
        compose.onNodeWithText("SHA256:test-key", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("session:details_text").assertDoesNotExist()
    }

    @Test
    fun detailsOpenOnTapAndOfferCopy() {
        compose.setContent { HerdlineTheme(dark = true) { ConnectionDetails("failed: timed out") } }
        compose.onNodeWithTag("session:details_text").assertDoesNotExist()
        compose.onNodeWithTag("session:details_toggle").performClick()
        compose.onNodeWithTag("session:details_text").assertIsDisplayed()
        compose.onNodeWithTag("session:details_copy").assertIsDisplayed().performClick()
        compose.runOnIdle {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
            assertEquals("failed: timed out", clip?.getItemAt(0)?.text?.toString())
        }
        compose.onNodeWithTag("session:details_toggle").performClick()
        compose.onNodeWithTag("session:details_text").assertDoesNotExist()
    }
}
