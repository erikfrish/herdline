package io.github.erikfrish.herdline.ui.session

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Capabilities
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.data.Backend
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.ui.places.HostOps
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SessionActionsTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private var prompt: Prompt? = null

    private fun menu(backend: Backend) {
        val node = Node(name = "Test", user = "test", address = "localhost", backendKey = backend.key)
        val connection = Connection(node)
        // A server advertising close must not be enough to offer a destructive OpenCode action.
        val caps = if (backend == Backend.Herdr) Capabilities.HERDR else Capabilities.parse(
            JSONObject("""{"tab.close":null,"tab.rename":null,"tab.create":null}"""), backend,
        )
        val ops = HostOps(backend, caps)
        compose.setContent {
            HerdlineTheme(dark = true) {
                SessionMenu(true, {}, connection, "workspace", "tab", "Review", "pane", split = false,
                    wide = false, settingsFirst = false, ops = ops, onPrompt = { prompt = it },
                    onDisconnect = { error("Unexpected disconnect") }, onReconnect = null)
            }
        }
    }

    @Test fun openCodeOffersRenameWithoutClosingOrCreatingAWorkspace() {
        menu(Backend.OpenCode)
        compose.onNodeWithText(context.getString(R.string.session_close_tab)).assertDoesNotExist()
        compose.onNodeWithTag("session:menu:new_workspace").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.rename_tab)).performClick()
        assertEquals(Prompt.RenameTab("tab", "Review"), prompt)
    }

    @Test fun herdrStillAsksBeforeClosing() {
        menu(Backend.Herdr)
        compose.onNodeWithText(context.getString(R.string.session_close_tab)).performScrollTo().performClick()
        assertEquals(Prompt.CloseTab("tab", "Review"), prompt)
    }

    @Test fun t3ShowsArchiveRatherThanClose() {
        menu(Backend.T3Code)
        compose.onNodeWithText(context.getString(R.string.session_close_tab)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.session_archive_tab)).assertIsDisplayed()
    }

    @Test fun orcaNamesTheSessionRatherThanATab() {
        menu(Backend.Orca)
        compose.onNodeWithText(context.getString(R.string.session_close_tab)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.session_close_session)).assertIsDisplayed()
    }
}
