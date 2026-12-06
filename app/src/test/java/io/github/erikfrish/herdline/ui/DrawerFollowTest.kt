package io.github.erikfrish.herdline.ui

import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The edge swipe on Material's own drawer state. [DrawerDrag.of] reaches Material's internal accessor, so a
 * Compose BOM bump that renames it fails here by name instead of at the first edge swipe on a phone.
 */
class DrawerFollowTest {
    private val drawer = DrawerState(DrawerValue.Closed)
    private val state = DrawerDrag.of(drawer).also {
        it.updateAnchors(DraggableAnchors { DrawerValue.Closed at -300f; DrawerValue.Open at 0f }, DrawerValue.Closed)
    }
    private val settled = mutableListOf<Boolean>()

    private fun follow(block: suspend CoroutineScope.(DrawerFollow) -> Unit) = runBlocking {
        val follow = DrawerFollow(this, { state }) { settled += it }
        block(follow)
    }

    @Test fun theDrawerFollowsEachStepAndSettlesByDistance() {
        follow {
            it.start()
            it.drag(100f)
            it.drag(100f)
            it.end(0f)
        }
        assertEquals(-100f, state.offset, 0.01f)
        assertEquals(listOf(true), settled)
    }

    @Test fun aShortSlowDragClosesAgainAndAFlingOpens() {
        follow {
            it.start()
            it.drag(50f)
            it.end(0f)
            it.start()
            it.drag(10f)
            it.end(DRAWER_FLING_DP)
        }
        assertEquals(listOf(false, true), settled)
    }

    @Test fun theFingerTakesOverFromAnAnimationStillRunning() {
        var animationEnded = false
        follow {
            val animation = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    state.anchoredDrag { awaitCancellation() }
                } finally {
                    animationEnded = true
                }
            }
            it.start()
            it.drag(120f)
            it.end(0f)
            yield()
            animation.join()
        }
        assertTrue(animationEnded)
        assertEquals(-180f, state.offset, 0.01f)
        assertEquals(listOf(false), settled)
    }
}
