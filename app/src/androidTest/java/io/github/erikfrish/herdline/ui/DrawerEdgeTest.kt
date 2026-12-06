package io.github.erikfrish.herdline.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The drawer's edge band over real touches, with gesture navigation's 24 dp Back zone: a tap on a control whose
 * centre lies in the band (the composer's +, Esc) still reaches it, and a rightward drag from the band moves the
 * drawer step by step and takes the press from the control.
 */
class DrawerEdgeTest {
    @get:Rule val compose = createComposeRule()

    private var taps = 0
    private var starts = 0
    private var travelled = 0f
    private var ends = mutableListOf<Float>()

    private var top by mutableStateOf(64.dp)

    private fun host() = compose.setContent {
        Box(
            Modifier.size(360.dp, 640.dp).testTag("screen").drawerEdge(
                active = { true }, edge = 24.dp, band = 24.dp, top = top,
                onStart = { starts++ }, onDrag = { travelled += it }, onEnd = { ends += it },
            ),
        ) {
            // The composer's +: 48 dp wide from 12 dp, its centre at 36 dp, inside the band.
            Box(Modifier.offset(12.dp, 560.dp).size(48.dp).testTag("plus").clickable { taps++ })
            Box(Modifier.fillMaxSize())
        }
    }

    @Test fun aTapInTheBandReachesTheControlUnderIt() {
        host()
        compose.onNodeWithTag("plus").performClick()
        compose.runOnIdle {
            assertEquals(1, taps)
            assertEquals(0, starts)
        }
    }

    @Test fun aRightDragFromTheBandFollowsTheFingerAndCancelsTheTap() {
        host()
        compose.onNodeWithTag("screen").performTouchInput {
            val from = Offset(36.dp.toPx(), 584.dp.toPx())
            down(from)
            for (step in 1..10) moveTo(from + Offset(step * 12.dp.toPx(), 0f))
            up()
        }
        compose.runOnIdle {
            assertEquals(0, taps)
            assertEquals(1, starts)
            assertTrue("drawer moved $travelled px", travelled > 60f)
            assertEquals(1, ends.size)
        }
    }

    @Test fun aDragFromTheBackZoneOrAboveTheBandIsNotTheDrawers() {
        host()
        compose.onNodeWithTag("screen").performTouchInput {
            for (from in listOf(Offset(8.dp.toPx(), 400.dp.toPx()), Offset(36.dp.toPx(), 30.dp.toPx()))) {
                down(from)
                for (step in 1..10) moveTo(from + Offset(step * 12.dp.toPx(), 0f))
                up()
            }
        }
        compose.runOnIdle { assertEquals(0, starts) }
    }

    @Test fun aDragWhoseDetectorIsReplacedMidwayStillEnds() {
        host()
        compose.onNodeWithTag("screen").performTouchInput {
            val from = Offset(36.dp.toPx(), 584.dp.toPx())
            down(from)
            for (step in 1..6) moveTo(from + Offset(step * 12.dp.toPx(), 0f))
        }
        compose.runOnIdle { assertEquals(1, starts) }
        // A rotation or an inset change moves the band while the finger is still down.
        compose.runOnIdle { top = 80.dp }
        compose.runOnIdle { assertEquals(listOf(0f), ends.toList()) }
        compose.onNodeWithTag("screen").performTouchInput { up() }
        compose.runOnIdle { assertEquals(1, ends.size) }
    }
}
