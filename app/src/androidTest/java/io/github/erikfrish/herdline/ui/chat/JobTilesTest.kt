package io.github.erikfrish.herdline.ui.chat

import android.graphics.Bitmap
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import io.github.erikfrish.herdline.core.tsp.TspView
import io.github.erikfrish.herdline.ui.chat.tsp.JobTiles
import io.github.erikfrish.herdline.ui.chat.tsp.rememberTspColors
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import java.io.File
import org.junit.Rule
import org.junit.Test

class JobTilesTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aPassiveJobUpdatesWithoutOpeningAQuestion() {
        fun frame(rate: Int) = TspView.parse("""{"open":true,"available":true,"jobs":[{"k":"row","p":{"role":"omp.job.tiles"},"c":[
            {"k":"col","p":{"role":"omp.job.tile","tone":"accent"},"c":[
                {"k":"row","c":[{"k":"text","p":{"role":"omp.job.tile.title","text":"Billing · batch 32k","grow":1}},{"k":"elapsed","p":{"age":643000,"stopped":643000}}]},
                {"k":"text","p":{"role":"omp.job.tile.figure","spans":[{"t":"$rate k/s"}]}},
                {"k":"chart","p":{"kind":"bars","series":[{"value":15},{"value":34},{"value":23},{"value":$rate}],"summary":"Rate: $rate"}},
                {"k":"row","c":[{"k":"text","p":{"role":"omp.job.tile.key","text":"staging"}},{"k":"meter","p":{"grow":1,"value":0.78}},{"k":"text","p":{"text":"78k"}}]},
                {"k":"text","p":{"role":"omp.job.tile.note","text":"Retrying after timeout"}}
            ]}]}]}""")
        var view by mutableStateOf(frame(41))
        compose.setContent {
            HerdlineTheme(dark = androidx.compose.foundation.isSystemInDarkTheme()) {
                val colors = rememberTspColors(Color(0xFF57C6BC))
                Surface(Modifier.width(320.dp)) { ChatActivity(null, emptyList(), colors.chat) { JobTiles(view.jobs, colors) } }
            }
        }
        compose.onNodeWithText("41 k/s").assertIsDisplayed()
        view = frame(51)
        compose.onNodeWithContentDescription("Rate: 51").assertIsDisplayed()
        compose.onNodeWithText("10:43").assertIsDisplayed()
        compose.onNodeWithText("Retrying after timeout").assertIsDisplayed()
        val ins = InstrumentationRegistry.getInstrumentation()
        val image = requireNotNull(UiDevice.getInstance(ins).takeScreenshot())
        File(ins.targetContext.getExternalFilesDir(null), "jobs.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
        compose.onNodeWithTag("chat:jobs").performClick()
        compose.onNodeWithText("51 k/s").assertDoesNotExist()
    }
}
