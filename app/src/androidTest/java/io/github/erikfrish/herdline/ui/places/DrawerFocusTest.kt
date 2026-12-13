package io.github.erikfrish.herdline.ui.places

import android.graphics.Bitmap
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.data.DrawerLayout
import io.github.erikfrish.herdline.data.DrawerView
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DrawerFocusTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as HerdlineApp

    @Test fun selectedSessionIsVisibleAndOpensItsOwnPaneInEveryLayout() {
        val node = Node(id = "design", name = "Workstation", address = "192.0.2.1", user = "dev")
        val leaves = (1..60).map { n ->
            val space = (n - 1) / 12 + 1
            val title = listOf("Review changes", "Fix slow queries", "Deploy staging", "Check migrations")[n % 4] + " #$n"
            val status = if (n % 3 == 0) PlaceStatus.Working else PlaceStatus.Done
            PlaceLeaf(node.id, node.title, "boot", "s$space", "Workspace $space", null, "t$n", title, title,
                PlacePane("p$n", title, "omp", status, true, null, n.toLong()), false)
        }
        val spaces = leaves.chunked(12).mapIndexed { index, group ->
            val tabs = group.mapIndexed { number, leaf ->
                PlaceTab(leaf.tabId, leaf.title, number + 1, leaf.title, leaf.pane.status, listOf(leaf.pane), number == 0, false)
            }
            PlaceSpace(group.first().spaceId, group.first().space, index + 1, null, PlaceStatus.Working, tabs, index == 0)
        }
        val model = PlacesModel(listOf(PlaceHost(node, node.title, false, false, "boot", PlaceStatus.Working, spaces)), leaves)
        var seq by mutableIntStateOf(1)
        var target: String? = null
        val actions = DrawerActions({ host, pane, _ -> target = "$host:$pane" }, { _, _ -> }, { _, _ -> }, {}, {}, {}, {}, {}, {})
        val previous = app.settings.settings.value
        try {
            compose.setContent {
                HerdlineTheme(dark = androidx.compose.foundation.isSystemInDarkTheme()) {
                    Surface(Modifier.width(320.dp)) {
                        DrawerContent(app, model, Here(node.id, "p60"), seq, node.id, actions)
                    }
                }
            }
            for (layout in DrawerLayout.entries) {
                compose.runOnIdle {
                    target = null
                    app.settings.update { it.withView(DrawerView(layout = layout)).copy(hostViews = emptyMap()) }
                    seq++
                }
                compose.waitForIdle()
                val current = compose.onNodeWithTag("tab-row:t60").assertIsDisplayed()
                val image = compose.onNodeWithTag("drawer").captureToImage().asAndroidBitmap()
                val file = File(app.getExternalFilesDir(null), "e2e/drawer-$layout.png")
                file.parentFile!!.mkdirs()
                file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                image.recycle()
                current.performClick()
                compose.runOnIdle { assertEquals(layout.name, "design:p60", target) }
            }
        } finally {
            instrumentation.runOnMainSync { app.settings.update { previous } }
        }
    }
}
