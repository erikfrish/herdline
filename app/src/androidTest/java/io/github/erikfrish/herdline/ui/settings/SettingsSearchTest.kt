package io.github.erikfrish.herdline.ui.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import org.junit.Rule
import org.junit.Test

class SettingsSearchTest {
    @get:Rule val compose = createComposeRule()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HerdlineApp

    private fun search(label: Int): String {
        compose.setContent { HerdlineTheme(dark = true) { SettingsScreen(app, onBack = {}) } }
        val query = app.getString(label)
        compose.onNodeWithTag("settings:query").performTextInput(query)
        compose.onNodeWithTag("settings:query").assertTextContains(query)
        compose.onAllNodesWithText(query).onLast().performClick()
        return query
    }

    @Test fun deepTerminalSettingAndBackKeepTheSearch() {
        val query = search(R.string.terminal_suggestions)
        compose.onNodeWithText(query).assertIsDisplayed()
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("settings:query").assertTextContains(query)
    }

    @Test fun composerMenuOpensWithoutAnotherSelection() {
        search(R.string.controls_title)
        compose.onNodeWithTag("settings:controls").assertIsDisplayed()
    }
}
