package io.github.erikfrish.herdline.ui.chat

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ZoomReadingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pinchPanResetAndDoubleTap() {
        val bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.RED)
        Canvas(bitmap).drawRect(120f, 0f, 280f, 400f, Paint().apply { color = android.graphics.Color.BLUE })
        compose.setContent { Box(Modifier.size(220.dp).testTag("photo")) { ZoomableImage(bitmap) } }
        val photo = compose.onNodeWithTag("photo")
        fun blue(): Boolean {
            val image = photo.captureToImage().toPixelMap()
            return image[image.width / 4, image.height / 2].blue > 0.8f
        }
        assertTrue(!blue())
        photo.performTouchInput {
            down(0, centerLeft + Offset(width * .4f, 0f))
            down(1, centerRight - Offset(width * .4f, 0f))
            for (i in 1..6) {
                val span = Offset(width * (.1f + .04f * i), 0f)
                updatePointerTo(0, center - span)
                updatePointerTo(1, center + span)
                move()
            }
            up(0)
            up(1)
        }
        assertTrue(blue())
        photo.performTouchInput { swipeLeft() }
        assertTrue(!blue())
        photo.performTouchInput { doubleClick() }
        assertTrue(!blue())
        photo.performTouchInput { advanceEventTime(500); doubleClick() }
        assertTrue(blue())
    }
}
