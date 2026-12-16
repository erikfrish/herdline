package io.github.erikfrish.herdline.ui.nodes

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ImportRouteTest {
    @get:Rule val compose = createComposeRule()

    @Test fun missingHopUserBlocksImportAndUndoRemovesOnlyTheNewRoute() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HerdlineApp
        val before = app.nodes.nodes.value
        val disconnected = app.targets.disconnected.value
        val alias = "route-test-${java.util.UUID.randomUUID()}"
        val config = "Host $alias\n  HostName office.invalid\n  User developer\n  ProxyJump "
        compose.setContent { HerdlineTheme(dark = false) { ImportConfigScreen(app) {} } }
        val source = compose.onNodeWithTag("import:source")
        fun row(tag: String) = compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag(tag))
            .let { compose.onNodeWithTag(tag) }
        try {
            source.performTextInput(config + "gateway.invalid")
            row("import:apply").assertIsNotEnabled()
            row("import:source").performTextClearance()
            source.performTextInput(config + "admin@gateway.invalid")
            row("import:apply").assertIsEnabled().performClick()
            compose.onNodeWithTag("import:done").assertExists()
            val node = app.nodes.nodes.value.single { it.name == alias }
            assertEquals("admin", app.nodes.get(node.jumpId)?.user)
            assertEquals(disconnected + setOfNotNull(node.id, node.jumpId), app.targets.disconnected.value)
            compose.onNodeWithTag("import:undo").performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(before, app.nodes.nodes.value)
                assertEquals(disconnected, app.targets.disconnected.value)
            }
        } finally {
            val added = app.nodes.nodes.value.firstOrNull { it.name == alias }
            if (added != null) {
                val ids = setOfNotNull(added.id, added.jumpId) - before.map { it.id }.toSet()
                app.nodes.deleteAll(ids)
                app.targets.imported(ids, added = false)
            }
        }
    }
}
